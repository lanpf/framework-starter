package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.kernel.validation.Require;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.support.AopUtils;
import org.springframework.util.ClassUtils;

final class AuditInterceptor implements MethodInterceptor {
    private final AuditFailureLog failures = new AuditFailureLog();
    private final AuditDefinitionRegistry definitions;
    private final AuditPrincipalResolver principals;
    private final AuditRecorder<AuditRecord> recorder;
    private final Clock clock;
    private final MeterRegistry meters;
    private final AuditValueProtector protector;
    private final AuditFailureHandoff handoff;

    AuditInterceptor(AuditDefinitionRegistry definitions, AuditPrincipalResolver principals,
            AuditRecorder<AuditRecord> recorder, Clock clock, MeterRegistry meters, AuditValueProtector protector,
            AuditFailureHandoff handoff) {
        this.handoff = handoff;
        this.protector = protector;
        this.definitions = definitions;
        this.principals = principals;
        this.recorder = recorder;
        this.clock = clock;
        this.meters = meters;
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Class<?> target = ClassUtils.getUserClass(invocation.getThis());
        Method method = AopUtils.getMostSpecificMethod(invocation.getMethod(), target);
        AuditDefinition definition = definitions.get(method, target);
        Require.state(definition != null, "Audit definition unavailable for " + method);
        AuditInvocation call = AuditInvocation.begin(definition, principals.resolve(), method, invocation.getArguments(), protector);
        String deliveryId = handoff == null ? null : UUID.randomUUID().toString();
        Object result;
        try {
            result = invocation.proceed();
        } catch (Throwable failure) {
            finish(call, deliveryId, null, failure);
            throw failure;
        }
        finish(call, deliveryId, result, null);
        return result;
    }

    private void finish(AuditInvocation call, String deliveryId, Object result, Throwable thrown) {
        AuditRecord.Outcome outcome = thrown == null ? null : AuditRecord.Outcome.FAILURE;
        AuditRecord record = null;
        Instant timestamp = null;
        try {
            timestamp = clock.instant();
            if (thrown == null) {
                outcome = call.classify(result);
            }
            Map<String, Object> output = thrown == null ? call.returned(result, outcome) : call.thrown(thrown);
            record = call.complete(outcome, output, timestamp, deliveryId);
            recorder.record(record);
        } catch (Exception failure) {
            if (handoff != null) {
                try {
                    handoff.accept(new AuditFailureHandoff.Failure(deliveryId,
                            record == null ? AuditFailureHandoff.Stage.COMPLETION : AuditFailureHandoff.Stage.WRITE,
                            timestamp == null ? Instant.now() : timestamp, call.principal(), call.resource(), call.action(),
                            outcome, record == null ? call.payload(null, deliveryId) : record.getPayload()));
                } catch (Exception unavailable) {
                    report("handoff", unavailable);
                }
            }
            report(record == null ? "completion" : "write", failure);
        }
    }

    private void report(String stage, Exception failure) {
        try {
            failures.report(stage, failure.getClass(), System.nanoTime());
        } catch (RuntimeException ignored) {
            // A logging outage must not prevent counting or handoff.
        }
        try {
            meters.counter("framework.audit.failures", "stage", stage).increment();
        } catch (RuntimeException ignored) {
            // Preserve the original business outcome even when telemetry is unavailable.
        }
    }
}
