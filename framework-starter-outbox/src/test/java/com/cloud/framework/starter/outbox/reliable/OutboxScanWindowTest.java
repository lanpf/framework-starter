package com.cloud.framework.starter.outbox.reliable;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class OutboxScanWindowTest {
    @Test
    void shouldIncludeTriggerAndResetAllFieldsAcrossTickerWrap() {
        var now = new AtomicLong(Long.MAX_VALUE - 1);
        var window = new OutboxScanWindow(Duration.ofMillis(1), now::get);
        var batch = scan(5, 3, 2, true);
        assertThat(window.record(batch)).contains(new OutboxScanWindow.Summary(0,
                new OutboxScanWindow.Totals(1, 5, 3, 2, 1)));
        now.addAndGet(999_999);
        assertThat(window.record(batch)).isEmpty();
        now.incrementAndGet();
        assertThat(window.record(scan(4, 4, 0, false))).contains(new OutboxScanWindow.Summary(1,
                new OutboxScanWindow.Totals(2, 9, 7, 2, 1)));
        now.addAndGet(5_000_000);
        assertThat(window.record(scan(1, 1, 0, false))).contains(new OutboxScanWindow.Summary(5,
                new OutboxScanWindow.Totals(1, 1, 1, 0, 0)));
    }

    @Test
    void shouldSaturateFieldsIndependently() {
        var totals = new OutboxScanWindow.Totals(Long.MAX_VALUE, Long.MAX_VALUE - 1, 2, 1, Long.MAX_VALUE);
        assertThat(totals.append(scan(5, 3, 2, true)))
                .isEqualTo(new OutboxScanWindow.Totals(Long.MAX_VALUE, Long.MAX_VALUE, 5, 3, Long.MAX_VALUE));
    }

    @Test
    void shouldConserveWholeScansAcrossConcurrentRotations() throws Exception {
        int workers = 20;
        int repeats = 1000;
        var now = new AtomicLong();
        var window = new OutboxScanWindow(Duration.ofNanos(25), now::get);
        var start = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        List<Future<Long>> results = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                results.add(pool.submit(() -> {
                    var batch = scan(5, 3, 2, true);
                    start.await(10, TimeUnit.SECONDS);
                    long runs = 0;
                    for (int j = 0; j < repeats; j++) {
                        now.incrementAndGet();
                        Optional<OutboxScanWindow.Summary> summary = window.record(batch);
                        if (summary.isPresent()) {
                            runs += verifyTotals(summary.orElseThrow());
                        }
                    }
                    return runs;
                }));
            }
            long runs = 0;
            for (Future<Long> result : results) {
                runs += result.get(10, TimeUnit.SECONDS);
            }
            now.addAndGet(25);
            runs += verifyTotals(window.record(scan(5, 3, 2, true)).orElseThrow());
            assertThat(runs).isEqualTo(workers * repeats + 1L);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static long verifyTotals(OutboxScanWindow.Summary summary) {
        long runs = summary.totals().runs();
        assertThat(runs).isPositive();
        assertThat(summary.totals()).isEqualTo(new OutboxScanWindow.Totals(runs, runs * 5, runs * 3, runs * 2, runs));
        return runs;
    }

    private static OutboxMonitor.Scan scan(int processed, int published, int failed, boolean limited) {
        var scan = new OutboxMonitor.Scan(10);
        scan.processed = processed;
        scan.published = published;
        scan.failed = failed;
        scan.limited = limited;
        return scan;
    }
}
