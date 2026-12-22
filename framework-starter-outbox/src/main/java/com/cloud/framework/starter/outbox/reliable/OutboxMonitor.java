package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import java.time.Clock;
import java.util.EnumMap;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

@Slf4j
final class OutboxMonitor {
    enum Outcome {
        PUBLISHED, SIGNAL_RETRY, SIGNAL_EXHAUSTED, SIGNAL_REJECTED, RETRY_PENDING, RETRY_EXHAUSTED,
        LEASE_RECOVERED, LEASE_EXHAUSTED, CLAIM_LOST, UPDATE_FAILED, QUARANTINED, LIMIT_REACHED,
        RECOVERY_FAILED, INCONSISTENT_BATCH, SCAN_FAILED, SCAN_TIMEOUT, METRICS_FAILED
    }

    interface Sink {
        void count(Outcome outcome);
        void scan(OutboxClaimRepository repository, Clock clock, long elapsed);
    }

    static final class Scan {
        final int limit;
        int processed;
        int published;
        int failed;
        boolean limited;

        Scan(int limit) {
            this.limit = limit;
        }
    }

    private final Sink sink;
    private long windowStart = System.nanoTime();
    private long runs;
    private long processed;
    private long published;
    private long failures;
    private long limited;
    private boolean first = true;
    private final EnumMap<Outcome, Window> windows = new EnumMap<>(Outcome.class);

    OutboxMonitor(Sink sink) {
        this.sink = sink;
        for (Outcome outcome : Outcome.values()) {
            windows.put(outcome, new Window());
        }
    }

    void record(Outcome outcome) {
        if (sink != null) {
            try {
                sink.count(outcome);
            } catch (RuntimeException unavailable) {
                windows.get(Outcome.METRICS_FAILED).report(Outcome.METRICS_FAILED);
            }
        }
        switch (outcome) {
            case PUBLISHED, SIGNAL_RETRY, LEASE_RECOVERED -> { }
            default -> windows.get(outcome).report(outcome);
        }
    }

    private synchronized void summarize(Scan scan) {
        runs++;
        processed += scan.processed;
        published += scan.published;
        failures += scan.failed;
        limited += scan.limited ? 1 : 0;
        long now = System.nanoTime();
        long elapsed = now - windowStart;
        if (!first && elapsed < TimeUnit.MINUTES.toNanos(1)) {
            return;
        }
        String outcome = failures > 0 ? "failure" : limited > 0 ? "limited" : "completed";
        log.info("job=outboxRecovery executor=caller shard=all lastBatchLimit={} windowMs={} runs={} "
                        + "processed={} published={} failures={} limited={} outcome={}",
                scan.limit, TimeUnit.NANOSECONDS.toMillis(elapsed), runs, processed, published, failures, limited, outcome);
        first = false;
        windowStart = now;
        runs = processed = published = failures = limited = 0;
    }

    void scan(OutboxClaimRepository repository, Clock clock, long elapsed, Scan scan) {
        try {
            summarize(scan);
        } catch (RuntimeException unavailable) {
            // A logging failure must not suppress the original scan outcome.
        }
        if (sink != null) {
            try {
                sink.scan(repository, clock, elapsed);
            } catch (RuntimeException unavailable) {
                windows.get(Outcome.METRICS_FAILED).report(Outcome.METRICS_FAILED);
            }
        }
    }

    private static final class Window {
        private long start = System.nanoTime();
        private boolean first = true;
        private long count;

        synchronized void report(Outcome outcome) {
            count++;
            long now = System.nanoTime();
            long elapsed = now - start;
            if (!first && elapsed < TimeUnit.MINUTES.toNanos(1)) {
                return;
            }
            try {
                write(outcome, elapsed);
            } catch (RuntimeException unavailable) {
                // Preserve the publication result even if the logger fails.
            }
            first = false;
            start = now;
            count = 0;
        }

        private void write(Outcome outcome, long elapsed) {
            String format = "Outbox operation. outcome={} count={} windowMs={}";
            switch (outcome) {
                case INCONSISTENT_BATCH, UPDATE_FAILED, LEASE_EXHAUSTED, RETRY_EXHAUSTED, LIMIT_REACHED, QUARANTINED, SCAN_FAILED ->
                        log.error(format, outcome, count, TimeUnit.NANOSECONDS.toMillis(elapsed));
                default -> log.warn(format, outcome, count, TimeUnit.NANOSECONDS.toMillis(elapsed));
            }
        }
    }
}
