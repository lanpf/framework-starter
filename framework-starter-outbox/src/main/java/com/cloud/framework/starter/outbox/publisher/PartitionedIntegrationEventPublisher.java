package com.cloud.framework.starter.outbox.publisher;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventHeaders;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.error.OutboxError;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.util.ObjectUtils;
import org.springframework.validation.annotation.Validated;

@Validated
@RequiredArgsConstructor
public class PartitionedIntegrationEventPublisher implements IntegrationEventPublisher {
    private final PartitionedOperations partitionedOperations;

    @Override
    public void publish(IntegrationEvent event) {
        Require.notNull(event, "Integration event must not be null.");
        partitionedOperations.convertAndSend(
                event.getAggregateType(),
                event,
                IntegrationEventHeaders::from,
                IntegrationEvent::getAggregateId
        );
    }

    @Override
    public void publishAll(List<? extends IntegrationEvent> events) {
        Require.notEmpty(events, "Integration event batch must not be null or empty.");
        Require.noNulls(events, "Integration event batch must not contain null events.");
        partitionedOperations.convertAndSendBatch(
                resolveDestination(events),
                events,
                IntegrationEventHeaders::from,
                IntegrationEvent::getAggregateId
        );
    }

    private String resolveDestination(List<? extends IntegrationEvent> events) {
        String destination = events.get(0).getAggregateType();
        boolean sameDestination = events.stream()
                .allMatch(event -> ObjectUtils.nullSafeEquals(destination, event.getAggregateType()));
        if (!sameDestination) {
            throw new FrameworkException(
                    OutboxError.BATCH_AGGREGATE_MISMATCH,
                    "Integration event batch must use one aggregate type."
            );
        }
        return destination;
    }
}
