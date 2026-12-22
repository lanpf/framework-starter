package com.cloud.framework.starter.audit.actuator;

/** Protect application-specific text before storage. The built-in rules still apply. */
@FunctionalInterface
public interface AuditValueProtector {
    String protect(String field, String value);
}
