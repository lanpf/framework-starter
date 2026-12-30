package com.cloud.framework.starter.audit.invocation;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.starter.audit.definition.AuditDefinition;
import com.cloud.framework.starter.audit.definition.AuditDefinitionRegistry;
import com.cloud.framework.starter.audit.failure.AuditError;
import com.cloud.framework.starter.audit.failure.AuditFailure;
import com.cloud.framework.starter.audit.failure.AuditFailureFallback;
import com.cloud.framework.starter.audit.failure.AuditFailureHandler;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;

@RequiredArgsConstructor
public final class AuditInterceptor implements MethodInterceptor, AutoCloseable {
    private final AuditDefinitionRegistry definitionRegistry;
    private final AuditPrincipalResolver principalResolver;
    private final AuditSnapshotter snapshotter;
    private final AuditRecorder<AuditRecord> recorder;
    private final Clock clock;
    private final AuditFailureHandler failureHandler;
    private final AuditFailureFallback fallback = new AuditFailureFallback();

    @Override
    public void close() {
        fallback.close();
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Class<?> targetClass = ClassUtils.getUserClass(invocation.getThis());
        Method method = AopUtils.getMostSpecificMethod(invocation.getMethod(), targetClass);
        Object[] arguments = invocation.getArguments();

        AuditDefinition definition = definitionRegistry.get(method, targetClass);
        if (definition == null) {
            AuditPolicy policy = AuditPolicy.REQUIRED;
            try {
                Audit audit = AnnotatedElementUtils.findMergedAnnotation(method, Audit.class);
                Require.state(audit != null, "Cannot determine audit policy for " + method);
                policy = audit.policy();
                definition = definitionRegistry.resolve(targetClass, method, audit);
            } catch (Exception failure) {
                report(policy, method.toGenericString(), AuditFailure.Stage.BEFORE_INVOKE, failure, null);
                return invocation.proceed();
            }
        }
        AuditInvocation call;
        try {
            String principal = principalResolver.resolve(method, targetClass, arguments);
            call = AuditInvocation.begin(definition, principal, method, arguments, snapshotter);
        } catch (Exception failure) {
            report(definition, AuditFailure.Stage.BEFORE_INVOKE, failure, null);
            return invocation.proceed();
        }

        Object result;
        try {
            result = invocation.proceed();
        } catch (Throwable e) {
            finish(call, null, e);
            throw e;
        }
        finish(call, result, null);
        return result;
    }

    private void finish(AuditInvocation call, Object result, Throwable e) {
        AuditRecord record;
        try {
            Instant timestamp = clock.instant();
            AuditRecord.Outcome outcome = e == null ? call.classify(result) : AuditRecord.Outcome.FAILURE;
            Map<String, Object> output = e == null ? call.returned(result, outcome) : call.thrown(e);
            record = call.complete(outcome, AuditInvocation.snapshot(snapshotter, output), timestamp);
        } catch (Exception failure) {
            report(call.definition(), AuditFailure.Stage.AFTER_INVOKE, failure, e);
            return;
        }
        try {
            recorder.record(record);
        } catch (Exception failure) {
            report(call.definition(), AuditFailure.Stage.WRITE, failure, e);
        }
    }

    private void report(AuditDefinition definition, AuditFailure.Stage stage, Exception failure, Throwable original) {
        String source = stage == AuditFailure.Stage.WRITE
                ? ClassUtils.getUserClass(recorder).getName() : definition.source();
        report(definition.policy(), source, stage, failure, original);
    }

    private void report(AuditPolicy policy, String source, AuditFailure.Stage stage, Exception failure, Throwable original) {
        fallback.report(failureHandler, new AuditFailure(policy, stage, source, failure));
        if (policy == AuditPolicy.BEST_EFFORT) {
            return;
        }
        // 同一异常实例不能再经附加故障的 cause 指回业务异常。
        FrameworkException auditFailure = new FrameworkException(AuditError.REQUIRED_AUDIT_FAILED,
                "Required audit failed at " + stage, original == failure ? null : failure);
        if (original == null) {
            throw auditFailure;
        }
        original.addSuppressed(auditFailure);
    }
}
