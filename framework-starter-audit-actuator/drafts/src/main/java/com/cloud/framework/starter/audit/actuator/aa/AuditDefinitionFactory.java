package com.cloud.framework.starter.audit.actuator.aa;

import com.cloud.framework.audit.Audit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * 把方法上的 {@code @Audit} 变成 {@link AuditDefinition}：补全 action、按返回类型套用 {@link AuditFailureProfile}、
 * 预编译 SpEL。所有声明错误在这里抛出，使应用启动失败。
 */
@Slf4j
final class AuditDefinitionFactory {

    private static final boolean WEB_PRESENT = ClassUtils.isPresent(
            "org.springframework.web.bind.annotation.RequestMapping",
            AuditDefinitionFactory.class.getClassLoader());

    private final ExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();
    private final Supplier<List<AuditFailureProfile>> profileSupplier;
    private volatile List<AuditFailureProfile> profiles;

    /** profile 在第一次需要时才从容器取，避免在 BeanPostProcessor 阶段提前实例化。 */
    AuditDefinitionFactory(Supplier<List<AuditFailureProfile>> profileSupplier) {
        this.profileSupplier = profileSupplier;
    }

    AuditDefinition create(Method method) {

        Audit audit = AnnotatedElementUtils.findMergedAnnotation(method, Audit.class);
        if (audit == null) {
            throw fail(where, "方法上没有 @Audit");
        }
        checkParameterNames(method);

        if (!StringUtils.hasText(audit.resourceType())) {
            throw fail(where, "resourceType 不能为空");
        }
        String action = audit.action();
        if (!StringUtils.hasText(action) && WEB_PRESENT) {
            action = WebActions.mappingName(method);
        }
        if (!StringUtils.hasText(action)) {
            throw fail(where, "action 未声明，且无法从 @RequestMapping 的 name 补全");
        }

        AuditFailureProfile profile = profileFor(method);
        if (profile != null) {
            log.debug("@Audit {} 匹配 profile: {}", where, profile.getClass().getName());
        }

        // 注解显式声明的优先；failureWhen 与 onFailure 各自独立判断，onFailure 整体替换不合并
        String failureWhen = StringUtils.hasText(audit.failureWhen()) ? audit.failureWhen()
                : profile != null ? profile.failureWhen() : "";
        List<Decl> onFailureDecls = audit.onFailure().length > 0 ? decls(audit.onFailure())
                : profile != null ? profile.onFailure().stream().map(f -> new Decl(f.name(), f.value())).toList()
                : List.of();

        List<Item> input = items(decls(audit.input()), "input", where);
        List<Item> onSuccess = items(decls(audit.onSuccess()), "onSuccess", where);
        List<Item> onFailure = items(onFailureDecls, "onFailure", where);
        checkNoOverlap(input, onSuccess, "onSuccess", where);
        checkNoOverlap(input, onFailure, "onFailure", where);

        UnaryOperator<Throwable> normalizer = profile != null ? profile::normalize : UnaryOperator.identity();
        return new AuditDefinition(
                audit.resourceType(), action,
                optional(audit.correlationId(), "correlationId", where),
                optional(failureWhen, "failureWhen", where),
                input, onSuccess, onFailure, normalizer);
    }

    private AuditFailureProfile profileFor(Method method) {
        List<AuditFailureProfile> available = profiles;
        if (available == null) {
            available = List.copyOf(profileSupplier.get());
            profiles = available;
        }
        for (AuditFailureProfile profile : available) {
            if (profile.supports(method)) {
                return profile;
            }
        }
        return null;
    }

    private void checkParameterNames(Method method) {
        String where = method.getDeclaringClass().getSimpleName() + "#" + method.getName();
        if (method.getParameterCount() == 0) {
            return;
        }
        String[] names = parameterNames.getParameterNames(method);
        if (names == null) {
            throw fail(where, "无法获取参数名，请使用 -parameters 编译");
        }
    }

    private static List<Decl> decls(Audit.Field[] fields) {
        return Arrays.stream(fields).map(f -> new Decl(f.name(), f.value())).toList();
    }

    private List<Item> items(List<Decl> decls, String attribute, String where) {
        Set<String> seen = new HashSet<>();
        List<Item> items = new java.util.ArrayList<>(decls.size());
        for (Decl decl : decls) {
            if (!StringUtils.hasText(decl.name()) || !StringUtils.hasText(decl.value())) {
                throw fail(where, attribute + " 中的 Field 必须同时声明 name 和 value");
            }
            if (!seen.add(decl.name())) {
                throw fail(where, attribute + " 中 name 重复: " + decl.name());
            }
            items.add(new Item(decl.name(), parse(decl.value(), attribute + "." + decl.name(), where)));
        }
        return List.copyOf(items);
    }

    private void checkNoOverlap(List<Item> input, List<Item> other, String attribute, String where) {
        Set<String> inputNames = new HashSet<>();
        input.forEach(item -> inputNames.add(item.name()));
        for (Item item : other) {
            if (inputNames.contains(item.name())) {
                throw fail(where, "input 与 " + attribute + " 的 name 重复: " + item.name());
            }
        }
    }

    private Expression optional(String text, String attribute, String where) {
        return StringUtils.hasText(text) ? parse(text, attribute, where) : null;
    }

    private Expression parse(String text, String attribute, String where) {
        try {
            return parser.parseExpression(text);
        } catch (ParseException e) {
            throw new IllegalStateException("@Audit " + where + ": " + attribute + " SpEL 语法错误: " + text, e);
        }
    }

    private static IllegalStateException fail(String where, String message) {
        return new IllegalStateException("@Audit " + where + ": " + message);
    }

    private record Decl(String name, String value) {
    }

    /** 独立的内部类：仅在 spring-web 存在时才会被加载。 */
    private static final class WebActions {

        static String mappingName(Method method) {
            org.springframework.web.bind.annotation.RequestMapping mapping = AnnotatedElementUtils
                    .findMergedAnnotation(method, org.springframework.web.bind.annotation.RequestMapping.class);
            return mapping == null ? null : mapping.name();
        }
    }
}
