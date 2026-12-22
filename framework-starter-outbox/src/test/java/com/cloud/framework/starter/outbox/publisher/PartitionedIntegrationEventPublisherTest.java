package com.cloud.framework.starter.outbox.publisher;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.starter.outbox.TestIntegrationEvent;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class PartitionedIntegrationEventPublisherTest {
    @Test
    void shouldSendInInputOrderAcrossDestinationsWithoutRegrouping() {
        PartitionedOperations operations = mock(PartitionedOperations.class);
        PartitionedIntegrationEventPublisher publisher = new PartitionedIntegrationEventPublisher(operations);
        IntegrationEvent first = event("person", "1");
        IntegrationEvent second = event("team", "2");
        IntegrationEvent third = event("person", "3");

        publisher.publishAll(List.of(first, second, third));

        InOrder order = inOrder(operations);
        order.verify(operations).convertAndSendBatch(eq("person"), eq(List.of(first)), any(), any());
        order.verify(operations).convertAndSendBatch(eq("team"), eq(List.of(second)), any(), any());
        order.verify(operations).convertAndSendBatch(eq("person"), eq(List.of(third)), any(), any());
        verifyNoMoreInteractions(operations);
    }

    @Test
    void shouldPropagateTheFirstSendFailureAndReplayWithOriginalIdentities() {
        PartitionedOperations operations = mock(PartitionedOperations.class);
        PartitionedIntegrationEventPublisher publisher = new PartitionedIntegrationEventPublisher(operations);
        IntegrationEvent first = event("person", "1");
        IntegrationEvent second = event("person", "2");
        IntegrationEvent third = event("team", "3");
        List<IntegrationEvent> events = List.of(first, second, third);
        IllegalStateException failure = new IllegalStateException("Confirm failed");
        doThrow(failure).doNothing().when(operations)
                .convertAndSendBatch(eq("person"), eq(List.of(second)), any(), any());

        assertThatThrownBy(() -> publisher.publishAll(events)).isSameAs(failure);

        InOrder order = inOrder(operations);
        order.verify(operations).convertAndSendBatch(eq("person"), eq(List.of(first)), any(), any());
        order.verify(operations).convertAndSendBatch(eq("person"), eq(List.of(second)), any(), any());
        verifyNoMoreInteractions(operations);

        publisher.publishAll(events);
        order.verify(operations).convertAndSendBatch(eq("person"), eq(List.of(first)), any(), any());
        order.verify(operations).convertAndSendBatch(eq("person"), eq(List.of(second)), any(), any());
        order.verify(operations).convertAndSendBatch(eq("team"), eq(List.of(third)), any(), any());
        verifyNoMoreInteractions(operations);
    }

    @Test
    void shouldRejectInvalidEventsBeforeCallingTheMessagePort() {
        PartitionedOperations operations = mock(PartitionedOperations.class);
        PartitionedIntegrationEventPublisher publisher = new PartitionedIntegrationEventPublisher(operations);

        assertThatThrownBy(() -> publisher.publish(null))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", FrameworkError.ILLEGAL_ARGUMENT.errorCode());
        assertThatThrownBy(() -> publisher.publishAll(List.of()))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", FrameworkError.ILLEGAL_ARGUMENT.errorCode());
        assertThatThrownBy(() -> publisher.publishAll(Arrays.asList(event("person", "1"), null)))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", FrameworkError.ILLEGAL_ARGUMENT.errorCode());

        IntegrationEvent invalid = new TestIntegrationEvent("e2", null, "person", "2");
        assertThatThrownBy(() -> publisher.publish(invalid)).isInstanceOf(FrameworkException.class);
        assertThatThrownBy(() -> publisher.publishAll(List.of(event("person", "1"), invalid)))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", FrameworkError.ILLEGAL_ARGUMENT.errorCode());

        verifyNoInteractions(operations);
    }

    private IntegrationEvent event(String aggregateType, String aggregateId) {
        return new TestIntegrationEvent("event-" + aggregateId, Instant.EPOCH, aggregateType, aggregateId);
    }
}
