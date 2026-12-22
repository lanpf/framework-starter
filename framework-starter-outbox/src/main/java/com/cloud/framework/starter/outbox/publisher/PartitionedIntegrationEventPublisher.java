package com.cloud.framework.starter.outbox.publisher;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventHeaders;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.message.integration.IntegrationEventValidator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;

@Validated
@RequiredArgsConstructor
public class PartitionedIntegrationEventPublisher implements IntegrationEventPublisher {
    private final PartitionedOperations partitionedOperations;

    @Override
    public void publish(IntegrationEvent event) {
        IntegrationEventValidator.validate(event);
        partitionedOperations.convertAndSend(
                event.getAggregateType(),
                event,
                IntegrationEventHeaders::from,
                IntegrationEvent::getAggregateId
        );
    }

    @Override
    public void publishAll(List<? extends IntegrationEvent> events) {
        IntegrationEventValidator.validateBatch(events);
        // 保留批量端口的确认要求。每条确认成功后才允许发送下一条。
        for (IntegrationEvent event : events) {
            partitionedOperations.convertAndSendBatch(
                    event.getAggregateType(),
                    List.of(event),
                    IntegrationEventHeaders::from,
                    IntegrationEvent::getAggregateId
            );
        }
    }
}
