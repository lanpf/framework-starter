package com.cloud.framework.starter.audit.actuator.aa;

import com.cloud.framework.audit.AuditRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.actuate.audit.listener.AbstractAuditListener;

@RequiredArgsConstructor
public final class ActuatorAuditListener extends AbstractAuditListener {
    private final AuditEventRepository repository;

    @Override
    protected void onAuditEvent(AuditEvent event) {
        if (event instanceof AuditRecord) {
            repository.add(event);
        }
    }

    @Override
    public boolean supportsAsyncExecution() {
        return false;
    }
}
