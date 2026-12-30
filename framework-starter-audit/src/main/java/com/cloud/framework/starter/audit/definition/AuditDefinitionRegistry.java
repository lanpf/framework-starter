package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.kernel.validation.Require;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import org.springframework.aop.support.AopUtils;
import org.springframework.util.ClassUtils;

/** 启动时一次性发布审计定义，调用期间只读。 */
public final class AuditDefinitionRegistry {

    private volatile Map<Class<?>, Map<Method, AuditDefinition>> definitions;

    // 仅启动发布互斥。即使首轮没有审计方法，也不允许替换已发布的定义。
    synchronized void register(Map<Class<?>, Map<Method, AuditDefinition>> index) {
        Require.state(definitions == null, "Audit definitions have already been registered.");
        Map<Class<?>, Map<Method, AuditDefinition>> snapshot = new HashMap<>();
        index.forEach((type, methods) -> snapshot.put(type, Map.copyOf(methods)));
        definitions = Map.copyOf(snapshot);
    }

    public AuditDefinition get(Method method, Class<?> targetType) {
        var snapshot = definitions;
        if (snapshot == null) {
            return null;
        }
        Class<?> target = ClassUtils.getUserClass(targetType);
        var methods = snapshot.get(target);
        return methods == null ? null : methods.get(AopUtils.getMostSpecificMethod(method, target));
    }
}
