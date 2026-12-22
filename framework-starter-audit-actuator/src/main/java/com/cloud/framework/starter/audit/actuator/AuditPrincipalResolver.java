package com.cloud.framework.starter.audit.actuator;

/** 从当前可信认证上下文获取稳定、可审计的主体标识。不得回退至请求字段。 */
@FunctionalInterface
public interface AuditPrincipalResolver {
    String resolve();
}
