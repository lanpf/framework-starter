package com.cloud.framework.starter.audit.resolver;

import java.lang.reflect.Method;

/** 方法级审计元数据解析器基类。三参方法在调用期解析，二参方法在定义编译时解析且不带实参。 */
@FunctionalInterface
public interface AuditResolver {

    /**
     * 在调用期解析。
     *
     * @param method 被审计的目标方法
     * @param targetType 目标 Bean 类型
     * @param arguments 本次调用的实参，顺序与 {@code method.getParameters()} 一致
     * @return 解析结果，无法解析时返回 {@code null} 或空白
     */
    String resolve(Method method, Class<?> targetType, Object[] arguments);

    /**
     * 在定义编译时解析，等价于以 {@code null} 实参调用三参方法。
     *
     * @param method 被审计的目标方法
     * @param targetType 目标 Bean 类型
     * @return 解析结果，无法解析时返回 {@code null} 或空白
     */
    default String resolve(Method method, Class<?> targetType) {
        return resolve(method, targetType, null);
    }
}
