package com.cloud.framework.starter.audit.resolver;

/** 编译审计定义时补齐未显式声明的动作。返回 null 或空白表示无法解析，解析结果作为字面量使用。 */
@FunctionalInterface
public interface AuditActionResolver extends AuditResolver {
}
