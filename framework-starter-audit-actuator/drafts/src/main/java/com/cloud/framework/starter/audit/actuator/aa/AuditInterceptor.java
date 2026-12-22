package com.cloud.framework.starter.audit.actuator.aa;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.cloud.framework.starter.audit.actuator.AuditDefinition;
import com.cloud.framework.starter.audit.actuator.AuditDefinitionRegistry;
import lombok.extern.slf4j.Slf4j;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.context.expression.BeanFactoryResolver;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.EvaluationException;
import org.springframework.util.StringUtils;

/**
 * 业务执行完（正常返回或抛异常）后，求值 SpEL、组装 {@link AuditRecord} 并发布。
 *
 * <p>求值的 root 因属性而异：input / correlationId 无 root；failureWhen / onSuccess 以返回值为 root；
 * onFailure 以失败主体为 root（抛了异常取归一化后的异常，否则取返回值）。
 *
 * <p>审计自身的任何失败都只记日志，绝不改变业务结果；业务异常原样重新抛出。
 */
@Slf4j
final class AuditInterceptor implements MethodInterceptor {

    private final AuditDefinitionRegistry registry;
    private final AuditPublisher publisher;
    private final AuditPrincipalResolver principalResolver;
    private final BeanFactory beanFactory;
    private final int maxCollectionSize;
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();

    AuditInterceptor(AuditDefinitionRegistry registry, AuditPublisher publisher,
                     AuditPrincipalResolver principalResolver, BeanFactory beanFactory, int maxCollectionSize) {
        this.registry = registry;
        this.publisher = publisher;
        this.principalResolver = principalResolver;
        this.beanFactory = beanFactory;
        this.maxCollectionSize = maxCollectionSize;
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Object result = null;
        Throwable exception = null;
        try {
            result = invocation.proceed();
            return result;
        } catch (Throwable t) {
            exception = t;
            throw t;
        } finally {
            audit(invocation, result, exception);
        }
    }

    private void audit(MethodInvocation invocation, Object result, Throwable exception) {
        String action = null;
        String correlationId = null;
        try {
            Method method = specificMethod(invocation);
            AuditDefinition definition = registry.get(method);
            action = definition.action();

            Throwable normalized = normalize(definition, exception);
            EvaluationContext context = context(method, invocation.getArguments(), result, normalized);
            Outcome outcome = outcome(definition, context, result, exception);
            correlationId = correlationId(definition, context);

            Map<String, Object> payload = new LinkedHashMap<>();
            collect(definition.input(), context, null, payload, action);
            if (outcome == Outcome.SUCCESS) {
                collect(definition.onSuccess(), context, result, payload, action);
            } else {
                // 失败主体：抛了异常取（归一化后的）异常，否则取“返回即失败”的返回值
                Object failure = normalized != null ? normalized : result;
                collect(definition.onFailure(), context, failure, payload, action);
            }

            publisher.publish(new AuditRecord(Instant.now(), principalResolver.resolve(),
                    definition.resourceType(), action, outcome, correlationId, payload));
        } catch (Exception e) {
            log.error("审计记录失败，业务结果不受影响 [action={}, correlationId={}]", action, correlationId, e);
        }
    }

    private static Method specificMethod(MethodInvocation invocation) {
        Object target = invocation.getThis();
        Class<?> targetClass = target != null ? AopUtils.getTargetClass(target)
                : invocation.getMethod().getDeclaringClass();
        return AopUtils.getMostSpecificMethod(invocation.getMethod(), targetClass);
    }

    /** 归一化只影响审计里看到的异常（#$ex 与 onFailure 的 root）；结果判定仍以真实异常为准。归一化自身失败则退回原异常。 */
    private Throwable normalize(AuditDefinition definition, Throwable exception) {
        if (exception == null) {
            return null;
        }
        try {
            Throwable normalized = definition.exceptionNormalizer().apply(exception);
            return normalized != null ? normalized : exception;
        } catch (RuntimeException e) {
            log.warn("异常归一化失败，使用原异常 [action={}]: {}", definition.action(), e.getMessage());
            return exception;
        }
    }

    private EvaluationContext context(Method method, Object[] args, Object result, Throwable exception) {
        MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(null, method, args, parameterNames);
        context.setBeanResolver(new BeanFactoryResolver(beanFactory));
        context.setVariable(AuditVariables.RETURN, result);
        context.setVariable(AuditVariables.EXCEPTION, exception);
        return context;
    }

    private Outcome outcome(AuditDefinition definition, EvaluationContext context, Object result, Throwable exception) {
        if (exception != null) {
            return Outcome.FAILURE;
        }
        if (definition.failureWhen() == null) {
            return Outcome.SUCCESS;
        }
        try {
            return Boolean.TRUE.equals(definition.failureWhen().getValue(context, result, Boolean.class))
                    ? Outcome.FAILURE : Outcome.SUCCESS;
        } catch (EvaluationException e) {
            // 审计宁可多报失败，也不把可能的失败记成成功
            log.warn("failureWhen 求值失败，按 FAILURE 记录 [action={}]: {}", definition.action(), e.getMessage());
            return Outcome.FAILURE;
        }
    }

    private String correlationId(AuditDefinition definition, EvaluationContext context) {
        if (definition.correlationId() == null) {
            return null;
        }
        try {
            String value = definition.correlationId().getValue(context, String.class);
            return StringUtils.hasText(value) ? value : null;
        } catch (EvaluationException e) {
            log.warn("correlationId 求值失败，置为 null [action={}]: {}", definition.action(), e.getMessage());
            return null;
        }
    }

    /** root 的静态类型必须是 Object，才会选中 getValue(context, Object root) 重载。 */
    private void collect(List<Item> items, EvaluationContext context, Object root,
                         Map<String, Object> payload, String action) {
        for (Item item : items) {
            Object value = null;
            try {
                value = truncate(item.expression().getValue(context, root));
            } catch (EvaluationException e) {
                log.warn("审计字段取值失败，置为 null [action={}, field={}]: {}", action, item.name(), e.getMessage());
            }
            payload.put(item.name(), value);
        }
    }

    /** 超限按大小截断，不报错。 */
    private Object truncate(Object value) {
        if (value instanceof Collection<?> collection && collection.size() > maxCollectionSize) {
            return collection.stream().limit(maxCollectionSize).toList();
        }
        return value;
    }
}
