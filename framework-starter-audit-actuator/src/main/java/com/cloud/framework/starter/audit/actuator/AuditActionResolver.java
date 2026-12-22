package com.cloud.framework.starter.audit.actuator;

import java.lang.reflect.Method;
import java.util.Optional;

/** 启动时补齐未显式声明的动作。返回值作为字面量使用。 */
@FunctionalInterface
public interface AuditActionResolver {

    Optional<String> resolve(Method method, Class<?> targetType);
}
