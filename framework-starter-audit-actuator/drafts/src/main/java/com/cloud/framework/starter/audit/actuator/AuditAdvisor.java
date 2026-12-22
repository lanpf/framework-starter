package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditOperationResolver;
import com.cloud.framework.audit.AuditPrincipalResolver;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.kernel.error.FrameworkError;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;

final class AuditAdvisor extends StaticMethodMatcherPointcutAdvisor {
    private static final Logger FALLBACK = LoggerFactory.getLogger("AUDIT_FALLBACK");
    private static final String CORRELATION_ID = "correlationId";
    private static final String PAYLOAD_TRUNCATED = "payloadTruncated";
    private static final String OPERATION = "[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)*";

    private final transient ObjectProvider<AuditRecorder<AuditEvent>> recorder;
    private final transient ObjectProvider<AuditOperationResolver> operations;
    private final transient ObjectProvider<AuditPrincipalResolver> principals;
    private final transient ObjectProvider<ObjectMapper> mappers;
    private final transient ObjectProvider<MeterRegistry> meters;
    private final transient ObjectProvider<Clock> clocks;
    private final transient Map<MethodKey, Plan> plans = new ConcurrentHashMap<>();
    private final transient ThreadLocal<AuditEvent> currentEntry = new ThreadLocal<>();
    private final transient Set<String> activeCorrelations = ConcurrentHashMap.newKeySet();

    AuditAdvisor(ObjectProvider<AuditRecorder<AuditEvent>> recorder, ObjectProvider<AuditOperationResolver> operations,
            ObjectProvider<AuditPrincipalResolver> principals, ObjectProvider<ObjectMapper> mappers,
            ObjectProvider<MeterRegistry> meters, ObjectProvider<Clock> clocks) {
        this.recorder = recorder;
        this.operations = operations;
        this.principals = principals;
        this.mappers = mappers;
        this.meters = meters;
        this.clocks = clocks;
    }

    @Override
    public Advice getAdvice() {
        return (MethodInterceptor) this::invoke;
    }

    @Override
    public boolean matches(Method method, Class<?> targetClass) {
        return annotation(AopUtils.getMostSpecificMethod(method, targetClass)) != null;
    }

    void validate(Method method, Class<?> target) {
        plan(method, target);
    }

    static Audit annotation(Method method) {
        return AnnotatedElementUtils.findMergedAnnotation(method, Audit.class);
    }

    private Plan plan(Method method, Class<?> target) {
        return plans.computeIfAbsent(new MethodKey(method, target), key -> {
            Audit audit = annotation(method);
            if (Modifier.isStatic(method.getModifiers()) || Modifier.isFinal(method.getModifiers())
                    || Modifier.isPrivate(method.getModifiers()) || Modifier.isFinal(target.getModifiers())) {
                throw new IllegalStateException("Unproxyable audited method " + method.toGenericString());
            }
            if (audit.resourceType().isBlank() || !audit.correlationId().isBlank()) {
                throw new IllegalStateException("Audit requires resourceType and a default correlation ID for " + method);
            }
            String operation = audit.operation();
            if (operation.isBlank()) {
                List<String> resolved = operations.orderedStream().flatMap(resolver -> resolver.resolve(method, target).stream())
                        .filter(value -> !value.isBlank()).distinct().toList();
                if (resolved.size() != 1) {
                    throw new IllegalStateException("Expected one audit operation for " + method);
                }
                operation = resolved.get(0);
            }
            if (!operation.matches(OPERATION) || List.of("success", "failure").contains(
                    operation.substring(operation.lastIndexOf('.') + 1))) {
                throw new IllegalStateException("Invalid audit operation for " + method);
            }
            return new Plan(operation, audit.resourceType(), AuditPayloadMapping.input(method, target, audit.inputPayload()),
                    AuditPayloadMapping.output(method, target, audit.outputPayload()));
        });
    }

    private Object invoke(MethodInvocation invocation) throws Throwable {
        Class<?> target = ClassUtils.getUserClass(invocation.getThis());
        Method method = AopUtils.getMostSpecificMethod(invocation.getMethod(), target);
        Plan plan = plan(method, target);
        Object[] arguments = invocation.getArguments();
        String principal = principals.orderedStream().flatMap(resolver -> resolver.resolve(method, arguments).stream())
                .filter(value -> !value.isBlank()).findFirst()
                .orElseThrow(() -> new IllegalStateException("No trusted audit principal for " + method));
        ObjectMapper mapper = mappers.getObject();
        AuditPayloadSnapshot.Captured input = new AuditPayloadSnapshot(mapper).capture(plan.input().extract(arguments));
        String correlationId = UUID.randomUUID().toString();
        String traceId = MDC.get("traceId");
        Clock clock = clocks.getIfUnique(Clock::systemUTC);
        Map<String, Object> inputData = new LinkedHashMap<>();
        inputData.put(CORRELATION_ID, correlationId);
        inputData.put("resourceType", plan.resourceType());
        inputData.put("inputPayload", input.fields());
        if (traceId != null) {
            inputData.put("traceId", traceId);
        }
        if (input.truncated()) {
            inputData.put(PAYLOAD_TRUNCATED, true);
        }
        AuditEvent entry = new AuditEvent(clock.instant(), principal, plan.operation(), inputData);
        if (currentEntry.get() != null) {
            throw new IllegalStateException("Nested audited calls are unsupported");
        }
        String earlier = MDC.get(CORRELATION_ID);
        activeCorrelations.add(correlationId);
        currentEntry.set(entry);
        try {
            MDC.put(CORRELATION_ID, correlationId);
            Object returned;
            try {
                returned = invocation.proceed();
            } catch (Throwable failure) {
                complete(entry, plan, AuditResultNormalizer.failed(failure), mapper, clock);
                throw failure;
            }
            complete(entry, plan, AuditResultNormalizer.returned(returned), mapper, clock);
            return returned;
        } finally {
            currentEntry.remove();
            activeCorrelations.remove(correlationId);
            if (earlier == null) {
                MDC.remove(CORRELATION_ID);
            } else {
                MDC.put(CORRELATION_ID, earlier);
            }
        }
    }

    Optional<AuditEvent> currentInvocation() {
        return Optional.ofNullable(currentEntry.get());
    }

    boolean isActive(String correlationId) {
        return activeCorrelations.contains(correlationId);
    }

    private void complete(AuditEvent entry, Plan plan, Result<?> result, ObjectMapper mapper, Clock clock) {
        boolean successful = result.isSuccess();
        String outcome = successful ? "SUCCESS" : "FAILURE";
        AuditEvent record = null;
        try {
            Map<String, Object> selected = successful ? plan.output().extract(new Object[]{result.getData()})
                    : Map.of("errorCode", Objects.requireNonNullElse(result.getCode(), FrameworkError.INTERNAL_ERROR.errorCode()),
                            "errorMessage", Objects.requireNonNullElse(result.getMessage(), FrameworkError.INTERNAL_ERROR.errorMessage()));
            AuditPayloadSnapshot.Captured output = new AuditPayloadSnapshot(mapper).capture(selected);
            Map<String, Object> data = new LinkedHashMap<>(entry.getData());
            data.put("outputPayload", output.fields());
            if (output.truncated()) {
                data.put(PAYLOAD_TRUNCATED, true);
            }
            record = new AuditEvent(clock.instant(), entry.getPrincipal(), entry.getType() + "." + outcome, data);
            recorder.getObject().record(record);
        } catch (RuntimeException failure) {
            meters.ifUnique(meter -> meter.counter("framework.audit.record.failures", "phase", outcome).increment());
            fallback(entry, outcome, record, mapper, failure);
        }
    }

    private static void fallback(AuditEvent entry, String outcome, AuditEvent record, ObjectMapper mapper,
                                 RuntimeException failure) {
        if (record != null) {
            try {
                FALLBACK.error("{}", mapper.writeValueAsString(record));
                return;
            } catch (Exception ignored) {
                // Report the safe identifiers if the full record cannot be rendered.
            }
        }
        FALLBACK.error("Audit completion unavailable, operation={} auditData={} outcome={} failureType={}",
                entry.getType(), entry.getData(), outcome, failure.getClass().getSimpleName());
    }

    private record MethodKey(Method method, Class<?> target) { }

    private record Plan(String operation, String resourceType, AuditPayloadMapping input, AuditPayloadMapping output) { }
}
