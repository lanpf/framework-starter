package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.boot.actuate.audit.AuditEventRepository;

/** 只有仓库同步确认后才返回。直接写入，避免再经事件监听器重复落库。 */
final class ActuatorAuditRecorder implements AuditRecorder<AuditRecord> {
    private final AuditEventRepository repository;

    ActuatorAuditRecorder(AuditEventRepository repository) {
        this.repository = repository;
    }

    @Override
    public void record(AuditRecord record) {
        String type = record.getResourceType() + "." + record.getAction() + "." + record.getOutcome().name();
        repository.add(new AuditEvent(record.getTimestamp(), record.getPrincipal(), type, record.getPayload()));
    }
}
