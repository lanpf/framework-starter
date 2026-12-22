package com.cloud.framework.starter.outbox;

import com.cloud.framework.message.integration.IntegrationEvent;
import java.time.Instant;

public record TestIntegrationEvent(
        String getEventId, String getEventType, Instant getOccurredAt, String getAggregateType, String getAggregateId
) implements IntegrationEvent {
    public TestIntegrationEvent(String eventId, Instant occurredAt, String aggregateType, String aggregateId) {
        this(eventId, "TestEvent", occurredAt, aggregateType, aggregateId);
    }
}
