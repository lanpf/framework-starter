package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.kernel.validation.Require;
import org.springframework.expression.Expression;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

/** 一个方法的审计定义。未声明的关联标识、未配置的失败条件均为 null。 */
public record AuditDefinition(
        String methodSignature,
        AuditPolicy policy,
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

    /** 使用声明类和擦除后的参数类型，避免代理类、泛型和返回类型影响诊断来源。 */
    public static String formatMethodSignature(Method method) {
        Require.notNull(method, "Audit method must not be null.");
        String prefix = method.getDeclaringClass().getName() + "#" + method.getName() + "(";
        StringJoiner signature = new StringJoiner(",", prefix, ")");
        for (Class<?> parameter : method.getParameterTypes()) {
            signature.add(parameter.getTypeName());
        }
        return signature.toString();
    }

    private static Map<String, Expression> snapshot(Map<String, Expression> fields) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }
}
