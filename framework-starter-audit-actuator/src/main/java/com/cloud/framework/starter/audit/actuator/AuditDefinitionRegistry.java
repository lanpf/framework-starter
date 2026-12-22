package com.cloud.framework.starter.audit.actuator;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import org.springframework.aop.support.AopUtils;
import org.springframework.util.ClassUtils;

/** 按目标类型和方法索引审计定义。读取时只定位方法，不触发扫描或表达式解析。 */
final class AuditDefinitionRegistry {

    private volatile Map<Class<?>, Map<Method, AuditDefinition>> definitions = Map.of();

    /** 完整复制两级索引后一次性发布，读者不会看到部分扫描结果。 */
    void publish(Map<Class<?>, Map<Method, AuditDefinition>> index) {
        Map<Class<?>, Map<Method, AuditDefinition>> snapshot = new HashMap<>();
        index.forEach((target, methods) -> snapshot.put(target, Map.copyOf(methods)));
        definitions = Map.copyOf(snapshot);
    }

    AuditDefinition get(Method method, Class<?> targetType) {
        Class<?> target = ClassUtils.getUserClass(targetType);
        Map<Method, AuditDefinition> entries = definitions.get(target);
        return entries == null ? null : entries.get(AopUtils.getMostSpecificMethod(method, target));
    }
}
