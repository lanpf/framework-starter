package com.cloud.framework.starter.outbox;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.direct.DirectIntegrationEventOutbox;
import com.cloud.framework.starter.outbox.error.OutboxError;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceMapper;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceRepository;
import com.cloud.framework.starter.outbox.publisher.NoopIntegrationEventPublisher;
import com.cloud.framework.starter.outbox.reliable.ReliableIntegrationEventOutbox;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class OutboxBatchValidationTest {
    private final IntegrationEventPublisher publisher = mock(IntegrationEventPublisher.class);
    private final IntegrationEventOutboxEnvelopePersistenceRepository repository =
            mock(IntegrationEventOutboxEnvelopePersistenceRepository.class);
    private final IntegrationEventOutboxEnvelopePersistenceMapper mapper =
            mock(IntegrationEventOutboxEnvelopePersistenceMapper.class);
    private final ApplicationEventPublisher signals = mock(ApplicationEventPublisher.class);
    private final IntegrationEventOutbox direct = new DirectIntegrationEventOutbox(publisher);
    private final IntegrationEventOutbox reliable =
            new ReliableIntegrationEventOutbox(repository, mapper, signals, Clock.systemUTC());
    private final IntegrationEvent first = new TestIntegrationEvent("e1", Instant.EPOCH, "person", "1");

    @Test
    void shouldRejectIncompleteBatchesBeforeAnySideEffect() {
        String invalid = FrameworkError.ILLEGAL_ARGUMENT.errorCode();
        assertRejected(null, invalid);
        assertRejected(List.of(), invalid);
        assertRejected(Arrays.asList(first, null), invalid);
        assertRejected(List.of(first, new TestIntegrationEvent(" ", Instant.EPOCH, "person", "1")), invalid);
        assertRejected(List.of(first, new TestIntegrationEvent("e2", " ", Instant.EPOCH, "person", "1")), invalid);
        assertRejected(List.of(first, new TestIntegrationEvent("e2", null, "person", "1")), invalid);
        assertRejected(List.of(first, new TestIntegrationEvent("e2", Instant.EPOCH, "", "1")), invalid);
        assertRejected(List.of(first, new TestIntegrationEvent("e2", Instant.EPOCH, "person", null)), invalid);
    }

    @Test
    void shouldRejectDifferentAggregateTypesOrIdsInBothModes() {
        String mismatch = OutboxError.BATCH_AGGREGATE_MISMATCH.errorCode();
        assertRejected(List.of(first, new TestIntegrationEvent("e2", Instant.EPOCH, "team", "1")), mismatch);
        assertRejected(List.of(first, new TestIntegrationEvent("e2", Instant.EPOCH, "person", "2")), mismatch);
    }

    @Test
    void shouldForwardValidDirectBatchInInputOrder() {
        List<IntegrationEvent> events = List.of(first, new TestIntegrationEvent("e2", Instant.EPOCH, "person", "1"));
        direct.appendAll(events);
        verify(publisher).publishAll(events);
    }

    @Test
    void shouldValidateEvenWhenPublicationIsDisabled() {
        IntegrationEventPublisher noop = new NoopIntegrationEventPublisher();
        IntegrationEvent invalid = new TestIntegrationEvent("e2", null, "person", "1");
        assertThatThrownBy(() -> noop.publish(invalid))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", FrameworkError.ILLEGAL_ARGUMENT.errorCode());
    }

    private void assertRejected(List<IntegrationEvent> events, String code) {
        for (IntegrationEventOutbox outbox : List.of(direct, reliable)) {
            assertThatThrownBy(() -> outbox.appendAll(events))
                    .isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", code);
        }
        verifyNoInteractions(publisher, repository, mapper, signals);
    }
}
