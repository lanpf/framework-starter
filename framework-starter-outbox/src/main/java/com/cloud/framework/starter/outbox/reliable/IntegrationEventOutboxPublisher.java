package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.OutboxBatchValidator;
import com.cloud.framework.starter.outbox.error.OutboxError;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import com.cloud.framework.starter.outbox.persistence.mapstruct.IntegrationEventOutboxPayloadConverter;
import com.cloud.framework.starter.outbox.publisher.NoopIntegrationEventPublisher;
import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.validation.annotation.Validated;

@Validated
public class IntegrationEventOutboxPublisher {
    private OutboxMonitor monitor = new OutboxMonitor(null);

    @Autowired(required = false)
    void setMonitor(OutboxMonitor monitor) {
        this.monitor = monitor;
    }

    private final OutboxClaimRepository repository;
    private final IntegrationEventOutboxPayloadConverter converter;
    private final IntegrationEventPublisher eventPublisher;
    private final Clock clock;
    private final IntegrationEventOutboxProperties.Recovery recovery;
    private final LongSupplier nanoTime;

    public IntegrationEventOutboxPublisher(IntegrationEventOutboxEnvelopePersistenceRepository repository,
            IntegrationEventOutboxPayloadConverter converter, IntegrationEventPublisher eventPublisher, Clock clock) {
        this(repository, converter, eventPublisher, clock, new IntegrationEventOutboxProperties.Recovery());
    }

    public IntegrationEventOutboxPublisher(IntegrationEventOutboxEnvelopePersistenceRepository repository,
            IntegrationEventOutboxPayloadConverter converter, IntegrationEventPublisher eventPublisher,
            Clock clock, IntegrationEventOutboxProperties.Recovery recovery) {
        this(repository, converter, eventPublisher, clock, recovery, System::nanoTime);
    }

    IntegrationEventOutboxPublisher(IntegrationEventOutboxEnvelopePersistenceRepository repository,
            IntegrationEventOutboxPayloadConverter converter, IntegrationEventPublisher eventPublisher,
            Clock clock, IntegrationEventOutboxProperties.Recovery recovery, LongSupplier nanoTime) {
        this.recovery = recovery;
        this.nanoTime = nanoTime;
        Require.state(!NoopIntegrationEventPublisher.class.isAssignableFrom(AopUtils.getTargetClass(eventPublisher)),
                "Reliable Outbox requires PartitionedOperations or a real IntegrationEventPublisher.");
        this.repository = OutboxClaimRepository.require(repository);
        this.converter = converter;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    public boolean publish(@NotBlank String batchId) {
        return publishBatch(batchId, OutboxFailure.SIGNAL_FAILED, Integer.MAX_VALUE, () -> Long.MAX_VALUE);
    }

    public boolean publishForRecovery(@NotBlank String batchId, int maxRetryCount) {
        long start = nanoTime.getAsLong();
        long budget = TimeUnit.MILLISECONDS.toNanos(recovery.getMaxRunMillis());
        return publishForRecovery(batchId, maxRetryCount, () -> budget - (nanoTime.getAsLong() - start));
    }

    boolean publishForRecovery(String batchId, int maxRetryCount, LongSupplier remainingNanos) {
        Require.positive(maxRetryCount, "Outbox recovery retry limit must be positive.");
        return publishBatch(batchId, OutboxFailure.FALLBACK_FAILED, maxRetryCount, remainingNanos);
    }

    private boolean publishBatch(String batchId, OutboxFailure failure, int maxRetryCount,
            LongSupplier remainingNanos) {
        Require.notBlank(batchId, "Outbox batch ID must not be blank.");
        Require.state(!TransactionSynchronizationManager.isActualTransactionActive(),
                "Outbox publication must run outside the caller transaction.");
        OutboxClaim claim = repository.prepareClaim(batchId, UUID.randomUUID().toString()).orElse(null);
        if (claim == null || (failure == OutboxFailure.SIGNAL_FAILED && claim.retryCount() > 0)) {
            return false;
        }
        long reserve = TimeUnit.MILLISECONDS.toNanos(recovery.getSendReserveMillis());
        long lease = TimeUnit.MILLISECONDS.toNanos(recovery.getPublishingTimeout());
        long start = nanoTime.getAsLong();
        if (remainingNanos.getAsLong() <= reserve || !repository.claim(claim, clock.instant())) {
            return false;
        }
        if (claim.retryCount() >= maxRetryCount || claim.size() > recovery.getMaxEventsPerBatch()) {
            OutboxFailure reason = claim.retryCount() >= maxRetryCount
                    ? OutboxFailure.RETRY_LIMIT_REACHED : OutboxFailure.BATCH_TOO_LARGE;
            if (repository.fail(claim, clock.instant(), reason, maxRetryCount)) {
                monitor.record(reason == OutboxFailure.RETRY_LIMIT_REACHED
                        ? Outcome.LIMIT_REACHED : Outcome.QUARANTINED);
            }
            return false;
        }

        try {
            LongSupplier timeLeft = () -> Math.min(lease - (nanoTime.getAsLong() - start), remainingNanos.getAsLong());
            Require.state(timeLeft.getAsLong() > reserve, "Outbox budget exhausted during claim.");
            List<IntegrationEventOutboxEnvelope> rows = repository.findByBatchId(batchId);
            Require.state(rows.size() == claim.size() && rows.stream().allMatch(row ->
                            row.status() == OutboxStatus.PUBLISHING && row.retryCount().equals(claim.retryCount())),
                    "Claimed Outbox batch changed before publication.");
            List<IntegrationEvent> events = restoreBatch(batchId, rows);
            for (IntegrationEvent event : events) {
                Require.state(timeLeft.getAsLong() > reserve,
                        "Outbox lease or recovery budget insufficient for the next send.");
                // Keep the batch-confirm contract even for one event. A retry replays the whole batch.
                eventPublisher.publishAll(List.of(event));
            }
            Require.state(repository.complete(claim, clock.instant()), () -> new FrameworkException(
                    OutboxError.STATE_UPDATE_FAILED, "Outbox publication no longer owns the batch."));
            monitor.record(Outcome.PUBLISHED);
            return true;
        } catch (RuntimeException original) {
            try {
                if (!repository.fail(claim, clock.instant(), failure, maxRetryCount)) {
                    monitor.record(Outcome.CLAIM_LOST);
                } else if (failure.nextStatus(claim, maxRetryCount) == OutboxStatus.FAILED) {
                    monitor.record(Outcome.RETRY_EXHAUSTED);
                } else {
                    monitor.record(Outcome.RETRY_PENDING);
                }
            } catch (RuntimeException updateFailure) {
                if (updateFailure != original) {
                    original.addSuppressed(updateFailure);
                }
                monitor.record(Outcome.UPDATE_FAILED);
            }
            throw original;
        }
    }

    private List<IntegrationEvent> restoreBatch(String batchId, List<IntegrationEventOutboxEnvelope> rows) {
        List<IntegrationEvent> events = new ArrayList<>(rows.size());
        Set<String> ids = new HashSet<>();
        for (IntegrationEventOutboxEnvelope row : rows) {
            Require.state(batchId.equals(row.batchId()) && Integer.valueOf(events.size()).equals(row.batchSequence())
                            && ids.add(row.eventId()),
                    () -> new FrameworkException(OutboxError.DESERIALIZATION_FAILED, "Invalid Outbox batch membership."));
            IntegrationEvent event = converter.deserialize(row);
            Require.state(event != null && Objects.equals(row.eventId(), event.getEventId())
                            && Objects.equals(row.eventType(), event.getEventType())
                            && Objects.equals(row.aggregateType(), event.getAggregateType())
                            && Objects.equals(row.aggregateId(), event.getAggregateId())
                            && Objects.equals(row.occurredAt(), event.getOccurredAt()),
                    () -> new FrameworkException(OutboxError.DESERIALIZATION_FAILED, "Outbox event identity mismatch."));
            events.add(event);
        }
        OutboxBatchValidator.validate(events);
        return events;
    }
}
