package com.cloud.framework.starter.audit.failure;

/** 报告审计故障。降级或传播由拦截器决定。 */
@FunctionalInterface
public interface AuditFailureHandler {

    void handle(AuditFailure failure);
}
