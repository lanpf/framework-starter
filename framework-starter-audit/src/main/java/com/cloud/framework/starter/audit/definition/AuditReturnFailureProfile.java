package com.cloud.framework.starter.audit.definition;

import java.lang.reflect.Method;
import java.util.List;
import org.springframework.core.Ordered;

/**
 * 根据声明的返回类型补齐正常返回时的失败规则。按顺序选择首个匹配项。
 * 自定义规则默认顺序 0，可覆写 {@link #getOrder()} 排在内置 Result 规则（100）之前或之后。
 * 因继承 {@link Ordered}，请使用 {@code getOrder()} 而非 {@code @Order} 调整顺序。
 */
@FunctionalInterface
public interface AuditReturnFailureProfile extends Ordered {

    /** 未匹配任何规则时，正常返回视为成功，不提取默认失败字段。仅用于兜底，不注册为 Bean。 */
    AuditReturnFailureProfile DEFAULT = method -> true;

    String ERROR_CODE = "errorCode";
    String ERROR_MESSAGE = "errorMessage";

    boolean supports(Method method);

    @Override
    default int getOrder() {
        return 0;
    }

    default String returnFailureWhen() {
        return "";
    }

    default List<Field> onReturnFailure() {
        return List.of();
    }

    /** 与审计注解同义的字段名和返回值 SpEL 表达式。 */
    record Field(String name, String value) {}
}
