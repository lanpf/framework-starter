package com.cloud.framework.starter.outbox;

import com.cloud.framework.message.integration.IntegrationEvent;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.experimental.Accessors;

@Getter
@Accessors(fluent = true)
@AllArgsConstructor
public class TestIntegrationEvent implements IntegrationEvent<String> {
    private final String eventId;
    private final String eventType;
    private final Instant occurredAt;
    private final String aggregateType;
    private final String aggregateId;

    @Override
    public String payload() {
        return "data";
    }

    public TestIntegrationEvent(String eventId, Instant occurredAt, String aggregateType, String aggregateId) {
        this(eventId, "TestEvent", occurredAt, aggregateType, aggregateId);
    }
}
