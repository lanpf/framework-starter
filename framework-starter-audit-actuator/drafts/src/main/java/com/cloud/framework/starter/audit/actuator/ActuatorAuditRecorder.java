package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.audit.AuditRecorder;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.audit.listener.AuditApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

@RequiredArgsConstructor
public final class ActuatorAuditRecorder implements AuditRecorder<ActuatorAuditEvent> {
    private final ApplicationEventPublisher events;

    @Override
    public void record(ActuatorAuditEvent event) {
        events.publishEvent(new AuditApplicationEvent(event));
    }
}
