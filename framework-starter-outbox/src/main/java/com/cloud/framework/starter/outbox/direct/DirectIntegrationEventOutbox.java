package com.cloud.framework.starter.outbox.direct;

import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;

@Validated
@RequiredArgsConstructor
public class DirectIntegrationEventOutbox implements IntegrationEventOutbox {
    private final IntegrationEventPublisher integrationEventPublisher;

    @Override
    public void appendAll(List<? extends IntegrationEvent<?>> events) {
        integrationEventPublisher.publishAll(events);
    }
}
