package com.cloud.framework.starter.audit.actuator.aa;

import org.springframework.expression.Expression;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * 启动期由 {@code @Audit} 扫描生成的不可变定义：动作与失败规则已补全，表达式已预编译。
 */
record AuditDefinition(
        Expression resourceType,
        Expression action,
        Expression correlationId,                 // 可为 null
        Expression failureWhen,                   // 可为 null
        Map<String, Expression> input,
        Map<String, Expression> onSuccess,
        Map<String, Expression> onFailure,
        UnaryOperator<Throwable> exceptionNormalizer) {
}
