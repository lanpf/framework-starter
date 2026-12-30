package com.cloud.framework.starter.audit.invocation;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.audit.AuditRecord;
import java.time.Instant;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
@Getter
final class DefaultAuditRecord implements AuditRecord {
    private final String principal;
    private final Instant timestamp;
    private final String resourceType;
    private final String action;
    private final AuditPolicy policy;
    private final Outcome outcome;
    private final String correlationId;
    private final String input;
    private final String output;
}
