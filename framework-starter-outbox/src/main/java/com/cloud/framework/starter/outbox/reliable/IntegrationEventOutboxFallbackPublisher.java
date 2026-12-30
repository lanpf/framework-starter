package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class IntegrationEventOutboxFallbackPublisher {
    private final OutboxMonitor monitor;
    private final IntegrationEventOutboxRepository repository;
    private final IntegrationEventOutboxPublisher publisher;
    private final Clock clock;
    private final IntegrationEventOutboxProperties.Recovery recovery;
    private final LongSupplier nanoTime;

    public IntegrationEventOutboxFallbackPublisher(IntegrationEventOutboxRepository repository,
            IntegrationEventOutboxPublisher publisher, Clock clock, IntegrationEventOutboxProperties properties) {
        this(repository, publisher, clock, properties, System::nanoTime, new OutboxMonitor(null));
    }

    IntegrationEventOutboxFallbackPublisher(IntegrationEventOutboxRepository repository,
            IntegrationEventOutboxPublisher publisher, Clock clock, IntegrationEventOutboxProperties properties,
            LongSupplier nanoTime,
            OutboxMonitor monitor) {
        this.monitor = monitor;
        this.repository = repository;
        this.publisher = publisher;
        this.clock = clock;
        this.recovery = properties.getRecovery();
        this.nanoTime = nanoTime;
    }

    public void publish(Integer batchSize, Integer maxRetryCount) {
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
            monitor.scan(clock, elapsed, scan);
        }
    }

    private void scan(int limit, int maxRetryCount, long budget, long start, OutboxMonitor.Scan scan) {
        Instant cutoff = clock.instant().minusMillis(recovery.getPublishingTimeout());
        LongSupplier remaining = () -> budget - (nanoTime.getAsLong() - start);
        long reserve = TimeUnit.MILLISECONDS.toNanos(recovery.getSendReserveMillis());
        List<OutboxClaim> expired = repository.findExpiredClaims(cutoff, limit);
        Require.state(expired != null, "Outbox repository must return a list of expired claims.");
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
            List<String> pending = repository.findPendingBatchIds(limit);
            Require.state(pending != null, "Outbox repository must return a list of pending batch IDs.");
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
