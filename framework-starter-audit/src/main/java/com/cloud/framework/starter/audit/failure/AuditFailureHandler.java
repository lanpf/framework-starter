package com.cloud.framework.starter.audit.failure;

/** 报告审计故障。降级或传播由拦截器决定。 */
@FunctionalInterface
public interface AuditFailureHandler {

    String AUDIT_FAILURE_EXECUTOR_BEAN_NAME = "auditFailureTaskExecutor";

    void handle(AuditFailure failure);

    /** 供直接调用方使用的兼容入口，处理器异常由共享窗口限频报告。 */
    static void report(AuditFailureHandler handler, AuditFailure failure) {
        AuditFailureFallback.SHARED.report(handler, failure);
    }
}
