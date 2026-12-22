package com.cloud.framework.starter.audit.actuator;

import static com.cloud.framework.starter.audit.actuator.AuditExpressions.ExpressionSource.METHOD_ARGUMENTS;
import static com.cloud.framework.starter.audit.actuator.AuditExpressions.ExpressionSource.RETURN_VALUE;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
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
final class AuditDefinitionFactory {

    private final AuditActionResolver actions;
    private final List<AuditFailureProfile> profiles;
    private final ParameterNameDiscoverer names = new DefaultParameterNameDiscoverer();

    AuditDefinitionFactory(AuditActionResolver actions, List<AuditFailureProfile> profiles) {
        this.actions = actions;
        this.profiles = List.copyOf(profiles);
    }

    AuditDefinition create(Class<?> target, Method method, Audit audit) {
        String location = "@Audit " + method.toGenericString();
        validate(target, method, audit, location);
        AuditExpressions expressions = new AuditExpressions(method, names);
        Expression resource = expressions.template(audit.resourceType(), "resourceType");
        Expression action = resolveAction(target, method, audit, expressions, location);

        AuditFailureProfile profile = profiles.stream().filter(item -> item.supports(method)).findFirst()
                .orElseThrow(() -> FrameworkException.illegalState(location + " missing default failure profile"));
        String condition = StringUtils.hasText(audit.returnFailureWhen())
                ? audit.returnFailureWhen() : profile.returnFailureWhen();
        List<AuditFailureProfile.Field> failures = audit.onReturnFailure().length == 0
                ? profile.onReturnFailure() : fields(audit.onReturnFailure());
        return new AuditDefinition(resource, action,
                expressions.optional(audit.correlationId(), "correlationId", METHOD_ARGUMENTS),
                expressions.fields(fields(audit.input()), "input", METHOD_ARGUMENTS),
                expressions.optional(condition, "returnFailureWhen", RETURN_VALUE),
                expressions.fields(fields(audit.onReturnSuccess()), "onReturnSuccess", RETURN_VALUE),
                expressions.fields(failures, "onReturnFailure", RETURN_VALUE));
    }

    private static void validate(Class<?> target, Method method, Audit audit, String location) {
        int modifiers = method.getModifiers();
        Require.state(Modifier.isPublic(modifiers) && !Modifier.isStatic(modifiers)
                && !Modifier.isFinal(modifiers) && !Modifier.isFinal(target.getModifiers()),
                location + " requires a proxyable public instance method");
        Class<?> type = method.getReturnType();
        Require.state(!AnnotatedElementUtils.hasAnnotation(target, Async.class)
                && !AnnotatedElementUtils.hasAnnotation(method, Async.class)
                && !Future.class.isAssignableFrom(type) && !CompletionStage.class.isAssignableFrom(type)
                && !Flow.Publisher.class.isAssignableFrom(type)
                && ReactiveAdapterRegistry.getSharedInstance().getAdapter(type) == null,
                location + " requires a synchronous return type");
        Require.state(StringUtils.hasText(audit.resourceType()), location + " requires resourceType");
    }

    private Expression resolveAction(Class<?> target, Method method, Audit audit,
            AuditExpressions expressions, String location) {
        if (StringUtils.hasText(audit.action())) {
            return expressions.template(audit.action(), "action");
        }
        String resolved = actions == null ? null : actions.resolve(method, target).orElse(null);
        Require.state(StringUtils.hasText(resolved), location + " cannot resolve action");
        return new LiteralExpression(resolved);
    }

    private static List<AuditFailureProfile.Field> fields(Audit.Field[] fields) {
        return Arrays.stream(fields).map(field -> new AuditFailureProfile.Field(field.name(), field.value())).toList();
    }
}
