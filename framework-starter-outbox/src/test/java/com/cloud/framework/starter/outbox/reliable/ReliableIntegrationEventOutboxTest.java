package com.cloud.framework.starter.outbox.reliable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.TestIntegrationEvent;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.NullSerializer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class ReliableIntegrationEventOutboxTest {
    private static final Instant NOW = Instant.parse("2026-07-21T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final IntegrationEventOutboxRepository repository = mock(IntegrationEventOutboxRepository.class);
    private final ApplicationEventPublisher signals = mock(ApplicationEventPublisher.class);
    private final IntegrationEventOutboxProperties.Recovery limits = new IntegrationEventOutboxProperties.Recovery();
    private final ReliableIntegrationEventOutbox outbox = new ReliableIntegrationEventOutbox(
            repository, new ObjectMapper().findAndRegisterModules(), signals, CLOCK, limits);

    @AfterEach
    void clearTransaction() {
        TransactionSynchronizationManager.clear();
    }

    @Test
    void shouldRejectMissingReadOnlyOrUnsynchronizedTransactionsBeforeMapping() {
        List<IntegrationEvent<?>> events = List.of(event("event-1"));
        assertThatThrownBy(() -> outbox.appendAll(events)).isInstanceOf(FrameworkException.class);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThatThrownBy(() -> outbox.appendAll(events)).isInstanceOf(FrameworkException.class);
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.initSynchronization();
        assertThatThrownBy(() -> outbox.appendAll(events)).isInstanceOf(FrameworkException.class);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(true);
        assertThatThrownBy(() -> outbox.appendAll(events)).isInstanceOf(FrameworkException.class);
        verifyNoInteractions(repository, signals);
    }

    @Test
    void shouldKeepCommittedRowsRecoverableIfDispatchIsRejected() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        IntegrationEvent<?> event = event("event-1");
        IntegrationEventOutboxSignal signal = new IntegrationEventOutboxSignal("event-1");
        doThrow(new IllegalStateException("executor rejected task")).when(signals).publishEvent(signal);
        outbox.appendAll(List.of(event));
        TransactionSynchronizationManager.getSynchronizations().get(0).afterCommit();
        assertThat(savedRows()).extracting(IntegrationEventOutboxEnvelope::eventId).containsExactly("event-1");
        verify(signals).publishEvent(signal);
    }

    @Test
    void shouldAcceptBatchAtLimitAndPublishOneSignalOnlyAfterCommit() {
        limits.setMaxEventsPerBatch(2);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        IntegrationEvent<?> firstEvent = event("event-1");
        IntegrationEvent<?> secondEvent = new TestIntegrationEvent("event-2", NOW, "TestAggregate", "aggregate-2");
        outbox.appendAll(List.of(firstEvent, secondEvent));

        var rows = savedRows();
        assertThat(rows).extracting(IntegrationEventOutboxEnvelope::batchId).containsOnly("event-1");
        assertThat(rows).extracting(IntegrationEventOutboxEnvelope::eventId).containsExactly("event-1", "event-2");
        assertThat(rows).extracting(IntegrationEventOutboxEnvelope::aggregateId)
                .containsExactly("aggregate-1", "aggregate-2");
        assertThat(rows).extracting(IntegrationEventOutboxEnvelope::batchSequence).containsExactly(0, 1);
        verifyNoInteractions(signals);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        TransactionSynchronizationManager.getSynchronizations().get(0).afterCommit();
        ArgumentCaptor<IntegrationEventOutboxSignal> signal = ArgumentCaptor.forClass(IntegrationEventOutboxSignal.class);
        verify(signals).publishEvent(signal.capture());
        assertThat(signal.getValue().batchId()).isEqualTo("event-1");
    }

    @Test
    void shouldRejectOversizedBatchBeforeMappingOrWriting() {
        limits.setMaxEventsPerBatch(1);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        assertThatThrownBy(() -> outbox.appendAll(List.of(event("one"), event("two"))))
                .isInstanceOf(FrameworkException.class).hasMessageContaining("event limit")
                .hasFieldOrPropertyWithValue("errorCode", "100001");
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        verifyNoInteractions(repository, signals);
    }

    @Test
    void shouldRejectDuplicateMessagesBeforeWritingOrRegisteringAnySignal() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        assertThatThrownBy(() -> outbox.appendAll(List.of(event("one"), event("one"))))
                .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100500");
        verifyNoInteractions(repository, signals);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    @Test
    void shouldRejectMalformedSecondPayloadBeforeWritingAnyRow() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();

        IntegrationEvent<?> malformed = new TestIntegrationEvent("two", NOW, "TestAggregate", "aggregate-1") {
            @Override
            @JsonSerialize(using = NullSerializer.class)
            public String getEventType() {
                return super.getEventType();
            }
        };
        assertThatThrownBy(() -> outbox.appendAll(List.of(event("one"), malformed)))
                .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100500");
        verifyNoInteractions(repository, signals);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    @Test
    void shouldRejectSerializedNullPayloadBeforeAnyWriteOrSignal() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        var malformed = new TestIntegrationEvent("two", NOW, "TestAggregate", "aggregate-1") {
            @Override
            @JsonSerialize(using = NullSerializer.class)
            public String getPayload() {
                return payload();
            }
        };
        assertThatThrownBy(() -> outbox.appendAll(List.of(event("one"), malformed)))
                .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100500");
        verifyNoInteractions(repository, signals);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    private IntegrationEvent<?> event(String eventId) {
        return new TestIntegrationEvent(eventId, NOW, "TestAggregate", "aggregate-1");
    }

    private List<IntegrationEventOutboxEnvelope> savedRows() {
        ArgumentCaptor<List<IntegrationEventOutboxEnvelope>> rows = ArgumentCaptor.captor();
        verify(repository).saveAll(rows.capture());
        return rows.getValue();
    }
}
