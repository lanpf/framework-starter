package com.cloud.framework.starter.audit.actuator.aa;

import com.cloud.framework.audit.AuditRecord;

/**
 * 审计记录器。
 *
 * <p>实现可以抛异常：调用方会捕获并按 correlationId 记 error 日志，不影响业务结果。
 */
@FunctionalInterface
public interface AuditPublisher {

    void publish(AuditRecord record);
}
