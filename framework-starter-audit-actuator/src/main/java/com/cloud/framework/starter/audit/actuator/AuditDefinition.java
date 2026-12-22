package com.cloud.framework.starter.audit.actuator;

import org.springframework.expression.Expression;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 一个方法的启动期审计定义。未声明的关联标识、未配置的失败条件均为 null。 */
record AuditDefinition(
        Expression resourceType,
        Expression action,
        Expression correlationId,
        Map<String, Expression> input,
        Expression returnFailureWhen,
        Map<String, Expression> onReturnSuccess,
        Map<String, Expression> onReturnFailure) {

    AuditDefinition {
        input = snapshot(input);
        onReturnSuccess = snapshot(onReturnSuccess);
        onReturnFailure = snapshot(onReturnFailure);
    }

    private static Map<String, Expression> snapshot(Map<String, Expression> fields) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }
}
