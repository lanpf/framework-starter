package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.OutboxBatchValidator;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceMapper;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceRepository;
import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class ReliableIntegrationEventOutbox implements IntegrationEventOutbox {
    private OutboxMonitor monitor = new OutboxMonitor(null);

    @Autowired(required = false)
    void setMonitor(OutboxMonitor monitor) {
        this.monitor = monitor;
    }

    private final IntegrationEventOutboxEnvelopePersistenceRepository repository;
    private final IntegrationEventOutboxEnvelopePersistenceMapper mapper;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final IntegrationEventOutboxProperties.Recovery recovery;

    public ReliableIntegrationEventOutbox(IntegrationEventOutboxEnvelopePersistenceRepository repository,
            IntegrationEventOutboxEnvelopePersistenceMapper mapper, ApplicationEventPublisher eventPublisher, Clock clock) {
        this(repository, mapper, eventPublisher, clock, new IntegrationEventOutboxProperties.Recovery());
    }

    public ReliableIntegrationEventOutbox(IntegrationEventOutboxEnvelopePersistenceRepository repository,
            IntegrationEventOutboxEnvelopePersistenceMapper mapper, ApplicationEventPublisher eventPublisher,
            Clock clock, IntegrationEventOutboxProperties.Recovery recovery) {
        this.repository = repository;
        this.mapper = mapper;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.recovery = recovery;
    }

    @Override
    public void appendAll(List<? extends IntegrationEvent> events) {
        Require.notEmpty(events, "Outbox batch must not be empty.");
        Require.state(events.size() <= recovery.getMaxEventsPerBatch(), "Outbox batch exceeds the event limit.");
        OutboxBatchValidator.validate(events);
        Require.state(TransactionSynchronizationManager.isActualTransactionActive()
                        && TransactionSynchronizationManager.isSynchronizationActive()
                        && !TransactionSynchronizationManager.isCurrentTransactionReadOnly(),
                "Reliable Outbox requires an active writable transaction with synchronization.");
        Instant createdAt = clock.instant();
        String batchId = events.get(0).getEventId();
        List<IntegrationEventOutboxEnvelope> envelopes = new ArrayList<>(events.size());
        for (int index = 0; index < events.size(); index++) {
            envelopes.add(this.mapper.toEnvelope(events.get(index), createdAt, batchId, index));
        }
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
