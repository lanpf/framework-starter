package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.IntegrationEventHeaders;
import com.cloud.framework.message.support.MessageHeaders;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class IntegrationEventOutboxPublisher {
    private final OutboxMonitor monitor;
    private final IntegrationEventOutboxRepository repository;
    private final PartitionedOperations operations;
    private final Clock clock;
    private final IntegrationEventOutboxProperties.Recovery recovery;
    private final LongSupplier nanoTime;

    public IntegrationEventOutboxPublisher(IntegrationEventOutboxRepository repository,
            PartitionedOperations operations,
            Clock clock, IntegrationEventOutboxProperties.Recovery recovery) {
        this(repository, operations, clock, recovery, System::nanoTime, new OutboxMonitor(null));
    }

    IntegrationEventOutboxPublisher(IntegrationEventOutboxRepository repository,
            PartitionedOperations operations,
            Clock clock, IntegrationEventOutboxProperties.Recovery recovery, LongSupplier nanoTime,
            OutboxMonitor monitor) {
        this.monitor = monitor;
        this.recovery = recovery;
        this.nanoTime = nanoTime;
        this.repository = repository;
        this.operations = operations;
        this.clock = clock;
    }

    private static Map<String, Object> headers(IntegrationEventOutboxEnvelope row) {
        Map<String, Object> headers = IntegrationEventHeaders.from(
                row.eventId(), row.eventType(), row.aggregateType(), row.aggregateId());
        headers.put(MessageHeaders.CONTENT_TYPE, "application/json");
        headers.put(MessageHeaders.CONTENT_ENCODING, StandardCharsets.UTF_8.name());
        return headers;
    }

    public boolean publish(String batchId) {
        return publishBatch(batchId, OutboxFailure.SIGNAL_FAILED, Integer.MAX_VALUE, () -> Long.MAX_VALUE);
    }

    public boolean publishForRecovery(String batchId, int maxRetryCount) {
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
        String token = UUID.randomUUID().toString();
        Optional<OutboxClaim> prepared = repository.prepareClaim(batchId, token);
        Require.state(prepared != null, "Outbox repository must return an Optional claim.");
        if (prepared.isEmpty()) {
            return false;
        }
        OutboxClaim claim = prepared.get();
        Require.state(batchId.equals(claim.batchId()), "Outbox repository returned a claim for another batch.");
        Require.state(token.equals(claim.token()), "Outbox repository must preserve the claim token.");
        if (failure == OutboxFailure.SIGNAL_FAILED && claim.retryCount() > 0) {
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
            } else {
                monitor.record(Outcome.CLAIM_LOST);
            }
            return false;
        }

        try {
            LongSupplier timeLeft = () -> Math.min(lease - (nanoTime.getAsLong() - start), remainingNanos.getAsLong());
            Require.state(timeLeft.getAsLong() > reserve, "Outbox budget exhausted during claim.");
            List<IntegrationEventOutboxEnvelope> loaded = repository.findByBatchId(batchId);
            Require.state(loaded != null, "Outbox repository must return a batch list.");
            List<IntegrationEventOutboxEnvelope> rows = new ArrayList<>(loaded);
            OutboxEnvelopeValidator.validateClaimedBatch(claim, rows);
            // Recheck both budgets between confirmations. A batch send cannot enforce this boundary.
            for (IntegrationEventOutboxEnvelope row : rows) {
                Require.state(timeLeft.getAsLong() > reserve,
                        "Outbox lease or recovery budget insufficient for the next send.");
                operations.convertAndSend(row.aggregateType(), row,
                        source -> source.payload().getBytes(StandardCharsets.UTF_8),
                        IntegrationEventOutboxPublisher::headers, IntegrationEventOutboxEnvelope::aggregateId);
            }
            Require.state(repository.complete(claim, clock.instant()), "Outbox publication no longer owns the batch.");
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
}
