package com.cloud.framework.starter.audit.actuator;

import java.lang.reflect.Method;
import java.util.List;

/** 根据声明的返回类型补齐正常返回时的失败规则。按 Spring 顺序选择首个匹配项。 */
public interface AuditFailureProfile {

    boolean supports(Method method);

    default String returnFailureWhen() {
        return "";
    }

    default List<Field> onReturnFailure() {
        return List.of();
    }

    /** 与审计注解同义的字段名和返回值 SpEL 表达式。 */
    record Field(String name, String value) {}
}
