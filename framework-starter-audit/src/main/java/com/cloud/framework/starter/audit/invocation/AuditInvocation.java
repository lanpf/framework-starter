package com.cloud.framework.starter.audit.invocation;

import com.cloud.framework.starter.audit.definition.AuditDefinition;
import com.cloud.framework.starter.audit.definition.AuditReturnFailureProfile;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecord.Outcome;
import com.cloud.framework.kernel.error.BaseException;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.support.SimpleEvaluationContext;

/** 单次代理调用。仅保留调用前生成的入参 JSON 快照。 */
record AuditInvocation(AuditDefinition definition, String principal, String resourceType, String action,
                       String correlationId, String input) {
    private static final ParameterNameDiscoverer NAMES = new DefaultParameterNameDiscoverer();

    static AuditInvocation begin(AuditDefinition definition, String principal, Method method, Object[] arguments,
                                 AuditSnapshotter snapshotter) {
        Require.notNull(definition, "Audit definition must not be null");
        Require.state(principal != null && !principal.isBlank(), "Missing trusted audit principal");
        SimpleEvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding().build();
        String[] names = NAMES.getParameterNames(method);
        if (names != null) {
            for (int i = 0; i < names.length; i++) {
                context.setVariable(names[i], arguments[i]);
            }
        }
        String resourceType = identifier(definition.resourceType(), context, "resourceType");
        String action = identifier(definition.action(), context, "action");
        String correlationId = correlation(definition.correlationId(), context, "correlationId");
        Map<String, Object> input = fields(definition.input(), context, null);
        return new AuditInvocation(definition, principal, resourceType, action, correlationId,
                snapshot(snapshotter, input));
    }

    static String snapshot(AuditSnapshotter snapshotter, Map<String, Object> values) {
        String json = snapshotter.snapshot(values);
        Require.state(json != null && !json.isBlank(), "Audit snapshot must not be blank");
        String object = json.strip();
        Require.state(object.startsWith("{") && object.endsWith("}"), "Audit snapshot must be a JSON object");
        return json;
    }

    private static String identifier(Expression expression, SimpleEvaluationContext context, String attribute) {
        Object value = expression.getValue(context);
        if (value instanceof String text && !text.isBlank()) {
            return text;
        }
        throw FrameworkException.illegalState("Audit '" + attribute + "' must evaluate to a non-blank string");
    }

    private static String correlation(Expression expression, SimpleEvaluationContext context, String attribute) {
        if (expression == null) {
            return null;
        }
        Object value = expression.getValue(context);
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text.isBlank() ? null : text;
        }
        if (value instanceof Number || value instanceof Character || value instanceof Boolean
                || value instanceof UUID || value instanceof Enum<?>) {
            return String.valueOf(value);
        }
        throw FrameworkException.illegalState("Audit '" + attribute + "' must evaluate to a string");
    }

    private static Map<String, Object> fields(Map<String, Expression> selections, SimpleEvaluationContext context, Object root) {
        Map<String, Object> values = new LinkedHashMap<>();
        selections.forEach((name, expression) -> values.put(name, expression.getValue(context, root)));
        return values;
    }

    Outcome classify(Object result) {
        Object failed = definition.returnFailureWhen() == null
                ? Boolean.FALSE
                : definition.returnFailureWhen().getValue(SimpleEvaluationContext.forReadOnlyDataBinding().build(), result);
        Require.state(failed instanceof Boolean, "Audit 'returnFailureWhen' must evaluate to boolean");
        return Boolean.TRUE.equals(failed) ? Outcome.FAILURE : Outcome.SUCCESS;
    }

    Map<String, Object> returned(Object result, Outcome outcome) {
        return fields(outcome == Outcome.FAILURE ? definition.onReturnFailure() : definition.onReturnSuccess(),
                SimpleEvaluationContext.forReadOnlyDataBinding().build(), result);
    }

    Map<String, Object> thrown(Throwable e) {
        BaseException error = e instanceof BaseException known ? known : new FrameworkException(FrameworkError.INTERNAL_ERROR);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put(AuditReturnFailureProfile.ERROR_CODE, error.getErrorCode());
        output.put(AuditReturnFailureProfile.ERROR_MESSAGE, error.getErrorMessage());
        return output;
    }

    AuditRecord complete(Outcome outcome, String output, Instant timestamp) {
        return new DefaultAuditRecord(principal, timestamp, resourceType, action, definition.policy(), outcome,
                correlationId, input, output);
    }
}
