package com.cloud.framework.starter.outbox.direct;

import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.OutboxBatchValidator;
import java.util.List;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class DirectIntegrationEventOutbox implements IntegrationEventOutbox {
    private final IntegrationEventPublisher integrationEventPublisher;

    @Override
    public void appendAll(List<? extends IntegrationEvent> events) {
        OutboxBatchValidator.validate(events);
        integrationEventPublisher.publishAll(events);
    }
}
