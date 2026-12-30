package com.cloud.framework.starter.audit.resolver;

/**
 * 解析本次调用的操作者标识。实现必须只信任认证上下文或网关写入的可信请求头；
 * 业务入参可能由调用方控制，仅在确认来源可信时才作为回退。
 */
@FunctionalInterface
public interface AuditPrincipalResolver extends AuditResolver {
}
