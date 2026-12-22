package com.cloud.framework.starter.audit.actuator.aa;

/** 解析当前操作者。Actuator 的 AuditEvent 要求 principal 非空，因此实现不得返回 null。 */
@FunctionalInterface
public interface AuditPrincipalResolver {

    String resolve();
}
