package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.validation.annotation.Validated;

@Validated
public class ReliableIntegrationEventOutbox implements IntegrationEventOutbox {
    private final OutboxMonitor monitor;
    private final IntegrationEventOutboxRepository repository;
    private final OutboxEnvelopeFactory envelopeFactory;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final IntegrationEventOutboxProperties.Recovery recovery;

    public ReliableIntegrationEventOutbox(IntegrationEventOutboxRepository repository,
            ObjectMapper objectMapper, ApplicationEventPublisher eventPublisher,
            Clock clock, IntegrationEventOutboxProperties.Recovery recovery) {
        this(repository, objectMapper, eventPublisher, clock, recovery, new OutboxMonitor(null));
    }

    ReliableIntegrationEventOutbox(IntegrationEventOutboxRepository repository,
            ObjectMapper objectMapper, ApplicationEventPublisher eventPublisher,
            Clock clock, IntegrationEventOutboxProperties.Recovery recovery,
            OutboxMonitor monitor) {
        this.monitor = monitor;
        this.repository = repository;
        this.envelopeFactory = new OutboxEnvelopeFactory(objectMapper);
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.recovery = recovery;
    }

    @Override
    public void appendAll(List<? extends IntegrationEvent<?>> events) {
        if (events.size() > recovery.getMaxEventsPerBatch()) {
            throw FrameworkException.illegalArgument("Outbox batch exceeds the event limit.");
        }
        Require.state(TransactionSynchronizationManager.isActualTransactionActive()
                        && TransactionSynchronizationManager.isSynchronizationActive()
                        && !TransactionSynchronizationManager.isCurrentTransactionReadOnly(),
                "Reliable Outbox requires an active writable transaction with synchronization.");
        Instant createdAt = clock.instant();
        String batchId = events.get(0).eventId();
        List<IntegrationEventOutboxEnvelope> envelopes = new ArrayList<>(events.size());
        for (int index = 0; index < events.size(); index++) {
            envelopes.add(envelopeFactory.pending(events.get(index), batchId, index, createdAt));
        }
        OutboxEnvelopeValidator.validateBatch(batchId, envelopes);
        repository.saveAll(envelopes);
        publishSignalAfterCommit(batchId);
    }

    private void publishSignalAfterCommit(String batchId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    eventPublisher.publishEvent(new IntegrationEventOutboxSignal(batchId));
                } catch (RuntimeException failure) {
                    // The write is committed. Retrying the business operation could duplicate it.
                    monitor.record(Outcome.SIGNAL_REJECTED);
                }
            }
        });
    }
}
