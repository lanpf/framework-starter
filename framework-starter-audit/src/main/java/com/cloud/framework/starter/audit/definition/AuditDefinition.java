package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.audit.AuditPolicy;
import org.springframework.expression.Expression;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 一个方法的审计定义。未声明的关联标识、未配置的失败条件均为 null。 */
public record AuditDefinition(
        AuditPolicy policy,
        String source,
        Expression resourceType,
        Expression action,
        Expression correlationId,
        Map<String, Expression> input,
        Expression returnFailureWhen,
        Map<String, Expression> onReturnSuccess,
        Map<String, Expression> onReturnFailure) {

    public AuditDefinition {
        input = snapshot(input);
        onReturnSuccess = snapshot(onReturnSuccess);
        onReturnFailure = snapshot(onReturnFailure);
    }

    private static Map<String, Expression> snapshot(Map<String, Expression> fields) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }
}
