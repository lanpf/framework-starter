package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.ratelimiter.counter.IntervalCounter;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Optional;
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
        void scan(Clock clock, long elapsed);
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

    private static final Duration INTERVAL = Duration.ofMinutes(1);
    private final Sink sink;
    private final OutboxScanWindow scans = new OutboxScanWindow(INTERVAL, System::nanoTime);
    private final EnumMap<Outcome, IntervalCounter> windows = new EnumMap<>(Outcome.class);

    OutboxMonitor(Sink sink) {
        this.sink = sink;
        for (Outcome outcome : Outcome.values()) {
            windows.put(outcome, new IntervalCounter(INTERVAL));
        }
    }

    void record(Outcome outcome) {
        if (sink != null) {
            try {
                sink.count(outcome);
            } catch (RuntimeException unavailable) {
                report(Outcome.METRICS_FAILED);
            }
        }
        switch (outcome) {
            case PUBLISHED, SIGNAL_RETRY, LEASE_RECOVERED -> { }
            default -> report(outcome);
        }
    }

    private void summarize(Scan scan) {
        Optional<OutboxScanWindow.Summary> result = scans.record(scan);
        if (result.isPresent()) {
            OutboxScanWindow.Summary summary = result.orElseThrow();
            OutboxScanWindow.Totals totals = summary.totals();
            String outcome = totals.failures() > 0 ? "failure" : totals.limited() > 0 ? "limited" : "completed";
            log.info("job=outboxRecovery executor=caller shard=all lastBatchLimit={} windowMs={} runs={} "
                            + "processed={} published={} failures={} limited={} outcome={}",
                    scan.limit, summary.windowMillis(), totals.runs(), totals.processed(), totals.published(),
                    totals.failures(), totals.limited(), outcome);
        }
    }

    void scan(Clock clock, long elapsed, Scan scan) {
        try {
            summarize(scan);
        } catch (RuntimeException unavailable) {
            // A logging failure must not suppress the original scan outcome.
        }
        if (sink != null) {
            try {
                sink.scan(clock, elapsed);
            } catch (RuntimeException unavailable) {
                report(Outcome.METRICS_FAILED);
            }
        }
    }

    private void report(Outcome outcome) {
        Optional<IntervalCounter.Summary> result = windows.get(outcome).record();
        if (result.isPresent()) {
            IntervalCounter.Summary summary = result.orElseThrow();
            String format = "Outbox operation. outcome={} count={} windowMs={}";
            try {
                switch (outcome) {
                    case INCONSISTENT_BATCH, UPDATE_FAILED, LEASE_EXHAUSTED, RETRY_EXHAUSTED,
                            LIMIT_REACHED, QUARANTINED, SCAN_FAILED ->
                            log.error(format, outcome, summary.count(), summary.elapsed().toMillis());
                    default -> log.warn(format, outcome, summary.count(), summary.elapsed().toMillis());
                }
            } catch (RuntimeException unavailable) {
                // Preserve the publication result even if the logger fails.
            }
        }
    }
}
