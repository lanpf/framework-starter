package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecord.Outcome;
import com.cloud.framework.kernel.error.BaseException;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.util.StringUtils;

/** 单次代理调用。只持有冻结后的输入，不跨越调用保存实参上下文。 */
record AuditInvocation(AuditDefinition definition, AuditSnapshot snapshot, String principal, String resource, String action,
        Object correlation, Map<String, Object> input) {
    private static final DefaultParameterNameDiscoverer NAMES = new DefaultParameterNameDiscoverer();

    static AuditInvocation begin(AuditDefinition definition, String principal, Method method, Object[] arguments,
            AuditValueProtector protector) {
        AuditSnapshot snapshot = new AuditSnapshot(protector);
        Require.state(StringUtils.hasText(principal), "Missing trusted audit principal");
        SimpleEvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().build();
        String[] names = NAMES.getParameterNames(method);
        if (names != null) {
            for (int i = 0; i < names.length; i++) {
                context.setVariable(names[i], arguments[i]);
            }
        }
        String resource = identifier(snapshot, "resourceType", definition.resourceType(), context);
        String action = identifier(snapshot, "action", definition.action(), context);
        Expression correlationId = definition.correlationId();
        Object correlation = correlationId == null || AuditText.sensitive(correlationId.getExpressionString())
                ? null : correlationId.getValue(context);
        String actor = snapshot.text("principal", principal);
        Require.state(StringUtils.hasText(actor), "Invalid protected audit principal");
        return new AuditInvocation(definition, snapshot, actor, resource, action,
                snapshot.field(AuditRecord.CORRELATION_ID, correlation), fields(snapshot, definition.input(), context, null));
    }

    private static String identifier(AuditSnapshot snapshot, String field, Expression expression,
            SimpleEvaluationContext context) {
        Object value = expression.getValue(context);
        Require.state(value instanceof String text && StringUtils.hasText(text), "Invalid audit resource or action");
        String safe = expression.getExpressionString().contains("#") && AuditText.sensitive(expression.getExpressionString())
                ? "***" : snapshot.text(field, (String) value);
        Require.state(StringUtils.hasText(safe), "Invalid protected audit identifier");
        return safe;
    }

    Outcome classify(Object result) {
        SimpleEvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().build();
        Expression condition = definition.returnFailureWhen();
        Object failed = condition == null ? Boolean.FALSE : condition.getValue(context, result);
        Require.state(failed instanceof Boolean, "Audit returnFailureWhen must evaluate to boolean");
        return Boolean.TRUE.equals(failed) ? Outcome.FAILURE : Outcome.SUCCESS;
    }

    Map<String, Object> returned(Object result, Outcome outcome) {
        return fields(snapshot, outcome == Outcome.FAILURE ? definition.onReturnFailure() : definition.onReturnSuccess(),
                SimpleEvaluationContext.forReadOnlyDataBinding().build(), result);
    }

    Map<String, Object> thrown(Throwable failure) {
        BaseException error = failure instanceof BaseException known
                ? known : new FrameworkException(FrameworkError.INTERNAL_ERROR);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("errorCode", snapshot.field("errorCode", error.getErrorCode()));
        output.put("errorMessage", snapshot.field("errorMessage", error.getErrorMessage()));
        return Collections.unmodifiableMap(output);
    }

    private static Map<String, Object> fields(AuditSnapshot snapshot, Map<String, Expression> selections,
            SimpleEvaluationContext context, Object root) {
        Map<String, Object> values = new LinkedHashMap<>();
        selections.forEach((name, expression) -> {
            String key = snapshot.text("fieldName", name);
            Require.state(!values.containsKey(key), "Duplicate protected audit field");
            Object value = AuditText.sensitive(name) || AuditText.sensitive(expression.getExpressionString())
                    ? "***" : expression.getValue(context, root);
            values.put(key, snapshot.field(name, value));
        });
        return Collections.unmodifiableMap(values);
    }

    AuditRecord complete(Outcome outcome, Map<String, Object> output, Instant timestamp, String deliveryId) {
        return new Completed(principal, timestamp, resource, action, outcome, payload(output, deliveryId));
    }

    Map<String, Object> payload(Map<String, Object> output, String deliveryId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(AuditRecord.INPUT, input);
        if (output != null) {
            payload.put(AuditRecord.OUTPUT, output);
        }
        if (deliveryId != null) {
            payload.put(AuditFailureHandoff.DELIVERY_ID, deliveryId);
        }
        if (correlation != null && (!(correlation instanceof String text) || StringUtils.hasText(text))) {
            payload.put(AuditRecord.CORRELATION_ID, correlation);
        }
        return Collections.unmodifiableMap(payload);
    }

    private record Completed(String getPrincipal, Instant getTimestamp, String getResourceType, String getAction,
            Outcome getOutcome, Map<String, Object> getPayload) implements AuditRecord {}
}
