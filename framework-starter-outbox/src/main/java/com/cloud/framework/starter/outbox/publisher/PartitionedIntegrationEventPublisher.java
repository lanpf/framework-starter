package com.cloud.framework.starter.outbox.publisher;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventHeaders;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import java.util.List;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;

@Validated
@RequiredArgsConstructor
public class PartitionedIntegrationEventPublisher implements IntegrationEventPublisher {
    private final PartitionedOperations partitionedOperations;

    @Override
    public void publish(IntegrationEvent<?> event) {
        partitionedOperations.convertAndSend(
                event.aggregateType(),
                event,
                Function.identity(),
                IntegrationEventHeaders::from,
                IntegrationEvent::aggregateId
        );
    }

    @Override
    public void publishAll(List<? extends IntegrationEvent<?>> events) {
        partitionedOperations.convertAndSendBatch(
                events.get(0).aggregateType(),
                events,
                Function.identity(),
                IntegrationEventHeaders::from,
                IntegrationEvent::aggregateId
        );
    }
}
