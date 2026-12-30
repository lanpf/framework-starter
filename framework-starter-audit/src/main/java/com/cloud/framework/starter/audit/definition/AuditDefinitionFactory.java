package com.cloud.framework.starter.audit.definition;

import static com.cloud.framework.starter.audit.definition.AuditExpressions.ExpressionSource.METHOD_ARGUMENTS;
import static com.cloud.framework.starter.audit.definition.AuditExpressions.ExpressionSource.RETURN_VALUE;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.starter.audit.resolver.AuditActionResolver;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;

import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.ReactiveAdapterRegistry;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.expression.Expression;
import org.springframework.scheduling.annotation.Async;
import org.springframework.expression.common.LiteralExpression;
import org.springframework.util.StringUtils;

/** 校验单个方法的审计声明，补齐默认规则并编译表达式。 */
public final class AuditDefinitionFactory {

    private final AuditActionResolver actionResolver;
    private final List<AuditReturnFailureProfile> returnFailureProfiles;
    private final ParameterNameDiscoverer names = new DefaultParameterNameDiscoverer();

    public AuditDefinitionFactory(AuditActionResolver actionResolver,
                                  List<AuditReturnFailureProfile> returnFailureProfiles) {
        this.actionResolver = actionResolver;
        this.returnFailureProfiles = List.copyOf(returnFailureProfiles);
    }

    public AuditDefinition create(Class<?> targetClass, Method method, Audit audit) {
        Require.notNull(targetClass, "Audit target class must not be null.");
        String methodSignature = AuditDefinition.formatMethodSignature(method);
        Require.notNull(audit, "Audit declaration must not be null.");
        String location = "@Audit " + methodSignature;
        validate(targetClass, method, audit, location);
        AuditExpressions expressions = new AuditExpressions(location, method, names);
        Expression resourceType = expressions.template(audit.resourceType(), "resourceType");
        Expression action = resolveAction(targetClass, method, audit, expressions, location);

        AuditReturnFailureProfile profile = returnFailureProfiles.stream().filter(item -> item.supports(method)).findFirst()
                .orElse(AuditReturnFailureProfile.DEFAULT);
        String condition = StringUtils.hasText(audit.returnFailureWhen())
                ? audit.returnFailureWhen() : profile.returnFailureWhen();
        List<AuditReturnFailureProfile.Field> failures = audit.onReturnFailure().length == 0
                ? profile.onReturnFailure() : fields(audit.onReturnFailure());
        return new AuditDefinition(methodSignature, audit.policy(), resourceType, action,
                expressions.optional(audit.correlationId(), "correlationId", METHOD_ARGUMENTS),
                expressions.fields(fields(audit.input()), "input", METHOD_ARGUMENTS),
                expressions.optional(condition, "returnFailureWhen", RETURN_VALUE),
                expressions.fields(fields(audit.onReturnSuccess()), "onReturnSuccess", RETURN_VALUE),
                expressions.fields(failures, "onReturnFailure", RETURN_VALUE));
    }

    private static void validate(Class<?> targetClass, Method method, Audit audit, String location) {
        int modifiers = method.getModifiers();
        Require.state(Modifier.isPublic(modifiers) && !Modifier.isStatic(modifiers)
                && !Modifier.isFinal(modifiers) && !Modifier.isFinal(targetClass.getModifiers()),
                () -> FrameworkException.configurationInvalid(location + " requires a proxyable public instance method"));
        Class<?> type = method.getReturnType();
        Require.state(!AnnotatedElementUtils.hasAnnotation(targetClass, Async.class)
                && !AnnotatedElementUtils.hasAnnotation(method, Async.class)
                && !Future.class.isAssignableFrom(type) && !CompletionStage.class.isAssignableFrom(type)
                && !Flow.Publisher.class.isAssignableFrom(type)
                && ReactiveAdapterRegistry.getSharedInstance().getAdapter(type) == null,
                () -> FrameworkException.configurationInvalid(location + " requires a synchronous return type"));
        Require.notBlank(audit.resourceType(),
                () -> FrameworkException.configurationInvalid(location + " requires resourceType"));
    }

    private Expression resolveAction(Class<?> targetClass, Method method, Audit audit, AuditExpressions expressions, String location) {
        if (StringUtils.hasText(audit.action())) {
            return expressions.template(audit.action(), "action");
        }
        String resolved = actionResolver == null ? null : actionResolver.resolve(method, targetClass);
        return new LiteralExpression(Require.notBlank(resolved,
                () -> FrameworkException.configurationInvalid(location + " cannot resolve action")));
    }

    private static List<AuditReturnFailureProfile.Field> fields(Audit.Field[] fields) {
        return Arrays.stream(fields).map(field -> new AuditReturnFailureProfile.Field(field.name(), field.value())).toList();
    }
}
