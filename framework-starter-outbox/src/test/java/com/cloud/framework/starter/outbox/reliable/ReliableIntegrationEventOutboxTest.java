package com.cloud.framework.starter.outbox.reliable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.TestIntegrationEvent;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceMapper;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class ReliableIntegrationEventOutboxTest {
    private static final Instant NOW = Instant.parse("2026-07-21T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @AfterEach
    void clearTransaction() {
        TransactionSynchronizationManager.clear();
    }

    @Test
    void shouldRejectMissingReadOnlyOrUnsynchronizedTransactionsBeforeMapping() {
        IntegrationEventOutboxEnvelopePersistenceRepository repository = mock(IntegrationEventOutboxEnvelopePersistenceRepository.class);
        IntegrationEventOutboxEnvelopePersistenceMapper mapper = mock(IntegrationEventOutboxEnvelopePersistenceMapper.class);
        ApplicationEventPublisher signals = mock(ApplicationEventPublisher.class);
        ReliableIntegrationEventOutbox outbox = new ReliableIntegrationEventOutbox(repository, mapper, signals, CLOCK);
        List<IntegrationEvent> events = List.of(event("event-1"));
        assertThatThrownBy(() -> outbox.appendAll(events)).isInstanceOf(FrameworkException.class);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThatThrownBy(() -> outbox.appendAll(events)).isInstanceOf(FrameworkException.class);
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.initSynchronization();
        assertThatThrownBy(() -> outbox.appendAll(events)).isInstanceOf(FrameworkException.class);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(true);
        assertThatThrownBy(() -> outbox.appendAll(events)).isInstanceOf(FrameworkException.class);
        verifyNoInteractions(repository, mapper, signals);
    }

    @Test
    void shouldKeepCommittedRowsRecoverableIfDispatchIsRejected() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        IntegrationEventOutboxEnvelopePersistenceRepository repository = mock(IntegrationEventOutboxEnvelopePersistenceRepository.class);
        IntegrationEventOutboxEnvelopePersistenceMapper mapper = mock(IntegrationEventOutboxEnvelopePersistenceMapper.class);
        ApplicationEventPublisher signals = mock(ApplicationEventPublisher.class);
        IntegrationEvent event = event("event-1");
        IntegrationEventOutboxEnvelope row = envelope("event-1", "event-1", 0);
        when(mapper.toEnvelope(event, NOW, "event-1", 0)).thenReturn(row);
        IntegrationEventOutboxSignal signal = new IntegrationEventOutboxSignal("event-1");
        doThrow(new IllegalStateException("executor rejected task")).when(signals).publishEvent(signal);
        new ReliableIntegrationEventOutbox(repository, mapper, signals, CLOCK).appendAll(List.of(event));
        TransactionSynchronizationManager.getSynchronizations().get(0).afterCommit();
        verify(repository).saveAll(List.of(row));
        verify(signals).publishEvent(signal);
    }

    @Test
    void shouldPublishOneBatchSignalOnlyAfterCommit() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        IntegrationEventOutboxEnvelopePersistenceRepository repository = mock(IntegrationEventOutboxEnvelopePersistenceRepository.class);
        IntegrationEventOutboxEnvelopePersistenceMapper mapper = mock(IntegrationEventOutboxEnvelopePersistenceMapper.class);
        ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
        IntegrationEvent firstEvent = event("event-1");
        IntegrationEvent secondEvent = event("event-2");
        IntegrationEventOutboxEnvelope firstEnvelope = envelope("event-1", "event-1", 0);
        IntegrationEventOutboxEnvelope secondEnvelope = envelope("event-2", "event-1", 1);
        when(mapper.toEnvelope(firstEvent, NOW, "event-1", 0)).thenReturn(firstEnvelope);
        when(mapper.toEnvelope(secondEvent, NOW, "event-1", 1)).thenReturn(secondEnvelope);
        ReliableIntegrationEventOutbox outbox =
                new ReliableIntegrationEventOutbox(repository, mapper, eventPublisher, CLOCK);

        outbox.appendAll(List.of(firstEvent, secondEvent));

        verify(repository).saveAll(List.of(firstEnvelope, secondEnvelope));
        verifyNoInteractions(eventPublisher);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        TransactionSynchronizationManager.getSynchronizations().get(0).afterCommit();
        ArgumentCaptor<IntegrationEventOutboxSignal> signal = ArgumentCaptor.forClass(IntegrationEventOutboxSignal.class);
        verify(eventPublisher).publishEvent(signal.capture());
        assertThat(signal.getValue().batchId()).isEqualTo("event-1");
    }

    @Test
    void shouldRejectOversizedBatchBeforeMappingOrWriting() {
        IntegrationEventOutboxEnvelopePersistenceRepository repository =
                mock(IntegrationEventOutboxEnvelopePersistenceRepository.class);
        IntegrationEventOutboxEnvelopePersistenceMapper mapper = mock(IntegrationEventOutboxEnvelopePersistenceMapper.class);
        ApplicationEventPublisher signals = mock(ApplicationEventPublisher.class);
        IntegrationEventOutboxProperties.Recovery limits = new IntegrationEventOutboxProperties.Recovery();
        limits.setMaxEventsPerBatch(1);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        ReliableIntegrationEventOutbox outbox = new ReliableIntegrationEventOutbox(repository, mapper, signals, CLOCK, limits);
        assertThatThrownBy(() -> outbox.appendAll(List.of(event("one"), event("two"))))
                .isInstanceOf(FrameworkException.class).hasMessageContaining("event limit");
        verifyNoInteractions(repository, mapper, signals);
    }

    private IntegrationEvent event(String eventId) {
        return new TestIntegrationEvent(eventId, NOW, "TestAggregate", "aggregate-1");
    }

    private IntegrationEventOutboxEnvelope envelope(String eventId, String batchId, int batchSequence) {
        return new IntegrationEventOutboxEnvelope(
                eventId,
                "TestEvent",
                null,
                batchId,
                batchSequence,
                "TestAggregate",
                "aggregate-1",
                NOW,
                "payload",
                OutboxStatus.PENDING,
                0,
                null,
                null,
                null,
                NOW,
                NOW
        );
    }
}
