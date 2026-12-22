package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.validation.annotation.Validated;

@Validated
public class IntegrationEventOutboxFallbackPublisher {
    private OutboxMonitor monitor = new OutboxMonitor(null);

    @Autowired(required = false)
    void setMonitor(OutboxMonitor monitor) {
        this.monitor = monitor;
    }

    private final OutboxClaimRepository repository;
    private final IntegrationEventOutboxPublisher publisher;
    private final Clock clock;
    private final IntegrationEventOutboxProperties.Recovery recovery;
    private final LongSupplier nanoTime;

    public IntegrationEventOutboxFallbackPublisher(IntegrationEventOutboxEnvelopePersistenceRepository repository,
            IntegrationEventOutboxPublisher publisher, Clock clock, IntegrationEventOutboxProperties properties) {
        this(repository, publisher, clock, properties, System::nanoTime);
    }

    IntegrationEventOutboxFallbackPublisher(IntegrationEventOutboxEnvelopePersistenceRepository repository,
            IntegrationEventOutboxPublisher publisher, Clock clock, IntegrationEventOutboxProperties properties,
            LongSupplier nanoTime) {
        this.repository = OutboxClaimRepository.require(repository);
        this.publisher = publisher;
        this.clock = clock;
        this.recovery = properties.getRecovery();
        this.nanoTime = nanoTime;
    }

    public void publish(@NotNull @Positive Integer batchSize, @NotNull @Positive Integer maxRetryCount) {
        Require.positive(batchSize, "Outbox recovery batch size must be positive.");
        Require.positive(maxRetryCount, "Outbox recovery retry limit must be positive.");
        Require.state(!TransactionSynchronizationManager.isActualTransactionActive(),
                "Outbox recovery must run outside the caller transaction.");
        int limit = Math.min(batchSize, recovery.getMaxBatchSize());
        long start = nanoTime.getAsLong();
        long budget = TimeUnit.MILLISECONDS.toNanos(recovery.getMaxRunMillis());
        OutboxMonitor.Scan scan = new OutboxMonitor.Scan(limit);
        try {
            scan(limit, maxRetryCount, budget, start, scan);
        } catch (RuntimeException failure) {
            scan.failed++;
            monitor.record(Outcome.SCAN_FAILED);
            throw failure;
        } finally {
            long elapsed = nanoTime.getAsLong() - start;
            if (elapsed >= budget) {
                scan.limited = true;
                monitor.record(Outcome.SCAN_TIMEOUT);
            }
            monitor.scan(repository, clock, elapsed, scan);
        }
    }

    private void scan(int limit, int maxRetryCount, long budget, long start, OutboxMonitor.Scan scan) {
        Instant cutoff = clock.instant().minusMillis(recovery.getPublishingTimeout());
        LongSupplier remaining = () -> budget - (nanoTime.getAsLong() - start);
        long reserve = TimeUnit.MILLISECONDS.toNanos(recovery.getSendReserveMillis());
        List<OutboxClaim> expired = repository.findExpiredClaims(cutoff, limit);
        for (OutboxClaim claim : expired) {
            if (nanoTime.getAsLong() - start >= budget) {
                break;
            }
            scan.processed++;
            try {
                if (!repository.fail(claim, clock.instant(), OutboxFailure.LEASE_EXPIRED, maxRetryCount)) {
                    monitor.record(Outcome.CLAIM_LOST);
                } else if (OutboxFailure.LEASE_EXPIRED.nextStatus(claim, maxRetryCount) == OutboxStatus.FAILED) {
                    monitor.record(Outcome.LEASE_EXHAUSTED);
                } else {
                    monitor.record(Outcome.LEASE_RECOVERED);
                }
            } catch (RuntimeException failure) {
                scan.failed++;
                monitor.record(Outcome.UPDATE_FAILED);
            }
        }
        if (remaining.getAsLong() > reserve) {
            // Include pending batches left above a newly lowered retry limit.
            List<String> pending = repository.findBatchIdsByStatusAndRetryCountLessThan(
                    OutboxStatus.PENDING, Integer.MAX_VALUE, limit);
            for (String batchId : pending) {
                if (remaining.getAsLong() <= reserve) {
                    scan.limited = true;
                    break;
                }
                scan.processed++;
                try {
                    if (publisher.publishForRecovery(batchId, maxRetryCount, remaining)) {
                        scan.published++;
                    }
                } catch (RuntimeException failure) {
                    scan.failed++;
                    monitor.record(Outcome.RECOVERY_FAILED);
                }
            }
        } else {
            scan.limited = true;
        }
        if (remaining.getAsLong() > 0) {
            checkExcludedBatches(scan);
        }
    }

    private void checkExcludedBatches(OutboxMonitor.Scan scan) {
        try {
            if (repository.hasInconsistentBatches()) {
                scan.failed++;
                monitor.record(Outcome.INCONSISTENT_BATCH);
            }
        } catch (RuntimeException unavailable) {
            // Diagnostics must never undo an independent recovery or hide a scan failure.
            monitor.record(Outcome.METRICS_FAILED);
        }
    }
}
