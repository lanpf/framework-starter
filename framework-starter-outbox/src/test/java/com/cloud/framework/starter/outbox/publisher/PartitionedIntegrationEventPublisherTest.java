package com.cloud.framework.starter.outbox.publisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.DefaultIntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventHeaders;
import com.cloud.framework.starter.outbox.TestIntegrationEvent;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class PartitionedIntegrationEventPublisherTest {
    private final IntegrationEvent<?> first = new TestIntegrationEvent("first", Instant.EPOCH, "person", "1");
    private final IntegrationEvent<?> second =
            new DefaultIntegrationEvent<>("second", "changed", Instant.EPOCH, "person", "2", 42);
    private final List<IntegrationEvent<?>> events = List.of(first, second);

    @Test
    void shouldExtractWholeEventsAndUseEachOriginalIdentity() {
        var operations = new CapturingOperations();
        var publisher = new PartitionedIntegrationEventPublisher(operations);
        publisher.publish(first);
        publisher.publishAll(events);
        assertThat(operations.singleCalls).isOne();
        assertThat(operations.batchCalls).isOne();
    }

    @Test
    void shouldPropagateBatchFailureAndAllowExplicitReplayOfTheWholeBatch() {
        PartitionedOperations operations = mock(PartitionedOperations.class);
        var publisher = new PartitionedIntegrationEventPublisher(operations);
        var failure = new IllegalStateException("Confirm failed");
        doThrow(failure).doNothing().when(operations)
                .convertAndSendBatch(eq("person"), same(events), any(), any(), any());

        assertThatThrownBy(() -> publisher.publishAll(events)).isSameAs(failure);
        verify(operations).convertAndSendBatch(eq("person"), same(events), any(), any(), any());
        verifyNoMoreInteractions(operations);

        publisher.publishAll(events);
        verify(operations, times(2)).convertAndSendBatch(eq("person"), same(events), any(), any(), any());
        verifyNoMoreInteractions(operations);
    }

    private class CapturingOperations implements PartitionedOperations {
        private int singleCalls;
        private int batchCalls;

        @Override
        public <T> void convertAndSend(String destination, T source, Function<? super T, ?> payloadSupplier,
                Function<? super T, Map<String, Object>> headersSupplier, Function<? super T, ?> partitionArgSupplier) {
            singleCalls++;
            assertThat(destination).isEqualTo("person");
            assertThat(payloadSupplier.apply(source)).isSameAs(first);
            assertThat(headersSupplier.apply(source)).isEqualTo(IntegrationEventHeaders.from(first));
            assertThat(partitionArgSupplier.apply(source)).isEqualTo(first.aggregateId());
        }

        @Override
        public <T> void convertAndSendBatch(String destination, List<T> sources, Function<? super T, ?> payloadSupplier,
                Function<? super T, Map<String, Object>> headersSupplier, Function<? super T, ?> partitionArgSupplier) {
            batchCalls++;
            assertThat(destination).isEqualTo("person");
            assertThat(sources).isSameAs(events);
            for (int index = 0; index < sources.size(); index++) {
                T source = sources.get(index);
                IntegrationEvent<?> expected = events.get(index);
                assertThat(payloadSupplier.apply(source)).isSameAs(expected);
                assertThat(headersSupplier.apply(source)).isEqualTo(IntegrationEventHeaders.from(expected));
                assertThat(partitionArgSupplier.apply(source)).isEqualTo(expected.aggregateId());
            }
        }
    }
}
