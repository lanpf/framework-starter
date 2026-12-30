package com.cloud.framework.starter.audit.failure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.starter.audit.failure.AuditFailure.Stage;
import com.cloud.framework.starter.audit.failure.AuditFailureWindow.Key;
import com.cloud.framework.starter.audit.failure.AuditFailureWindow.Summary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

class AuditFailureWindowTest {
    private static final long PERIOD = TimeUnit.MINUTES.toNanos(1);
    private static final Key KEY = new Key(AuditPolicy.BEST_EFFORT, Stage.WRITE, "writer", "timeout");
    private static final AuditFailure FAILURE =
            new AuditFailure(AuditPolicy.REQUIRED, Stage.BEFORE_INVOKE, "publish", new IllegalStateException());
    private final AtomicLong now = new AtomicLong();
    private final AuditFailureWindow window = new AuditFailureWindow(now::get);

    @Test
    void shouldSubmitOncePerBurstAndFlushWithoutFurtherTraffic() {
        AtomicInteger submitted = new AtomicInteger();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (DefaultAuditFailureHandler handler = new DefaultAuditFailureHandler(
                     meters, task -> submitted.incrementAndGet(), window)) {
            for (int i = 0; i < 100_000; i++) {
                handler.handle(FAILURE);
            }
            assertEquals(1, submitted.get());
            assertEquals(100_000, meters.get("framework.audit.failures").tag("policy", "required").counter().count());
            assertEquals(100_000, meters.get("framework.audit.blocked").counter().count());
            now.set(TimeUnit.MINUTES.toNanos(1));
            handler.flush();
            handler.flush();
            assertEquals(2, submitted.get());
        } finally {
            meters.close();
        }
    }

    @Test
    void shouldEmitOneFirstSummaryAndCountEveryConcurrentFailure() throws InterruptedException {
        AtomicInteger first = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < 8; i++) {
                pool.execute(() -> {
                    for (int j = 0; j < 1000; j++) {
                        if (window.record(KEY) != null) {
                            first.incrementAndGet();
                        }
                    }
                });
            }
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            assertEquals(1, first.get());
            assertEquals(List.of(new Summary(KEY, 7999, 0)), window.drain(true));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void shouldCarryRejectedCountsWithoutRetryingEveryFailure() {
        AtomicInteger attempts = new AtomicInteger();
        try (DefaultAuditFailureHandler handler = new DefaultAuditFailureHandler(null, task -> {
            attempts.incrementAndGet();
            throw new RejectedExecutionException();
        }, window)) {
            handler.handle(FAILURE);
            handler.handle(FAILURE);
            handler.flush();
            assertEquals(1, attempts.get());
            now.set(TimeUnit.MINUTES.toNanos(1));
            assertEquals(2, window.drain(false).get(0).count());
        }
    }

    @Test
    void shouldBoundOverflowAndKeepPoliciesSeparate() {
        assertNotNull(window.record(KEY));
        assertNotNull(window.record(new Key(AuditPolicy.REQUIRED, Stage.WRITE, "writer", "timeout")));
        for (int i = 0; i < 1000; i++) {
            window.record(new Key(AuditPolicy.REQUIRED, Stage.WRITE, "writer" + i, "timeout"));
        }
        List<Summary> summaries = window.drain(true);
        assertEquals(1, summaries.size());
        assertEquals("other", summaries.get(0).key().source());
        assertEquals(969, summaries.get(0).count());
    }

    @Test
    void shouldNotCountBoundaryTwice() {
        assertEquals(new Summary(KEY, 1, 0), window.record(KEY));
        assertNull(window.record(KEY));
        now.set(TimeUnit.MINUTES.toNanos(1));
        assertEquals(new Summary(KEY, 2, 60_000), window.record(KEY));
        assertTrue(window.drain(false).isEmpty());
    }

    @Test
    void shouldAdmitExactly32RegularKeysAndReuseAllSlotsAfterConcurrentCleanup() throws Exception {
        for (int round = 0; round < 5; round++) {
            List<Summary> first = race(16, worker -> {
                List<Summary> results = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    collect(results, window.record(writer(worker * 8 + i)));
                }
                return results;
            });
            assertEquals(32, first.stream().filter(summary -> !"other".equals(summary.key().source())).count());
            assertEquals(1, first.stream().filter(summary -> "other".equals(summary.key().source())).count());
            now.addAndGet(PERIOD);
            List<Summary> drained = race(4, worker -> window.drain(false));
            assertEquals(1, drained.size());
            assertEquals("other", drained.get(0).key().source());
            assertEquals(95, drained.get(0).count());
            now.addAndGet(PERIOD);
            assertTrue(race(4, worker -> window.drain(false)).isEmpty());
            assertTrue(window.isEmpty());
        }
    }

    @Test
    void shouldKeepLastSlotForOneKeyUnderContention() throws Exception {
        for (int i = 0; i < 31; i++) {
            assertEquals(writer(i), window.record(writer(i)).key());
        }
        List<Summary> first = race(16, worker -> {
            List<Summary> results = new ArrayList<>();
            collect(results, window.record(KEY));
            return results;
        });
        assertEquals(List.of(new Summary(KEY, 1, 0)), first);
        assertEquals("other", window.record(writer(32)).key().source());
        assertEquals(List.of(new Summary(KEY, 15, 0)), window.drain(true));
        assertTrue(window.isEmpty());
    }

    @Test
    void shouldNotChargeOverflowOrRestoredOverflowToRegularSlots() {
        assertNotNull(window.record(KEY));
        now.incrementAndGet();
        for (int i = 0; i < 31; i++) {
            assertEquals(writer(i), window.record(writer(i)).key());
        }
        List<Summary> overflow = new ArrayList<>();
        for (AuditPolicy policy : AuditPolicy.values()) {
            for (Stage stage : Stage.values()) {
                Key key = new Key(policy, stage, "late", "error", "diagnostic");
                Summary first = window.record(key);
                assertEquals(new Key(policy, stage, "other", "other", "other"), first.key());
                assertNull(window.record(key));
                overflow.add(first);
            }
        }
        Summary flush = window.record(new Key(null, null, "audit-failure-flush", "flush-error"));
        assertEquals(new Key(null, null, "other", "other", "other"), flush.key());
        now.set(PERIOD);
        assertTrue(window.drain(false).isEmpty());
        assertEquals(writer(31), window.record(writer(31)).key());
        assertEquals(overflow.size(), window.drain(true).size());
        window.restore(flush);
        for (int i = 0; i < 32; i++) {
            assertEquals(writer(i), window.record(writer(i)).key());
        }
        assertEquals(List.of(flush), window.drain(true));
    }

    @Test
    void shouldUseLiveOverflowOnlyWhileFullAndPromoteAfterOneSlotIsReleased() {
        assertNotNull(window.record(writer(0)));
        now.incrementAndGet();
        for (int i = 1; i < 32; i++) {
            assertEquals(writer(i), window.record(writer(i)).key());
        }
        Key late = writer(32);
        assertFalse(window.tryRecord(late, now.get()));
        Summary overflow = window.record(late);
        assertEquals("other", overflow.key().source());
        assertTrue(window.tryRecord(late, now.get()));
        assertTrue(window.tryRecord(writer(33), now.get()));
        assertFalse(window.tryRecord(KEY, now.get()));

        now.set(PERIOD);
        assertTrue(window.drain(false).isEmpty());
        assertFalse(window.tryRecord(late, now.get()));
        assertEquals(late, window.record(late).key());
        assertTrue(window.tryRecord(late, now.get()));
        assertTrue(window.tryRecord(writer(33), now.get()));

        now.incrementAndGet();
        assertFalse(window.tryRecord(writer(33), now.get()));
        assertEquals(new Summary(overflow.key(), 4, 60_000), window.record(writer(33)));
        assertEquals(List.of(new Summary(late, 1, 0)), window.drain(true));
    }

    @Test
    void shouldKeepOverflowCountsSeparateDuringConcurrentRotation() throws Exception {
        for (int i = 0; i < 32; i++) {
            window.record(writer(i));
            window.record(writer(i));
        }
        List<Summary> totals = race(12, worker -> {
            AuditPolicy policy = AuditPolicy.values()[worker % 2];
            Stage stage = Stage.values()[worker / 2 % 3];
            List<Summary> emitted = new ArrayList<>();
            for (int i = 0; i < 1000; i++) {
                collect(emitted, window.record(new Key(policy, stage, "late" + i, "error")));
                if (worker == 0 && i == 500) {
                    now.set(PERIOD);
                    emitted.addAll(window.drain(false));
                }
            }
            return emitted;
        });
        totals.addAll(window.drain(true));
        for (AuditPolicy policy : AuditPolicy.values()) {
            for (Stage stage : Stage.values()) {
                Key overflow = new Key(policy, stage, "other", "other", "other");
                assertEquals(2000, totals.stream().filter(s -> overflow.equals(s.key())).mapToLong(Summary::count).sum());
            }
        }
        assertEquals(12_032, sum(totals));
    }

    @Test
    void shouldRotateOnceWhenTimerAndRequestsRaceAtExactBoundary() throws Exception {
        now.set(Long.MAX_VALUE - 1);
        assertNotNull(window.record(KEY));
        assertNull(window.record(KEY));
        now.addAndGet(PERIOD);
        List<Summary> emitted = race(12, worker -> {
            if (worker % 3 == 0) {
                return window.drain(false);
            }
            List<Summary> result = new ArrayList<>();
            collect(result, window.record(KEY));
            return result;
        });
        assertEquals(1, emitted.size());
        assertEquals(60_000, emitted.get(0).windowMillis());
        assertEquals(9, emitted.get(0).count() + sum(window.drain(true)));
    }

    @Test
    void shouldConserveRestoredAndRecordedCountsWhileDrainingAndReclaiming() throws Exception {
        int iterations = 500;
        List<Summary> emitted = race(12, worker -> {
            List<Summary> results = new ArrayList<>();
            for (int i = 0; i < iterations; i++) {
                Key key = writer(i % 48);
                switch (worker % 3) {
                    case 0 -> collect(results, window.record(key));
                    case 1 -> window.restore(new Summary(key, 3, 0));
                    default -> {
                        if (i % 20 == 0) {
                            now.addAndGet(PERIOD);
                        }
                        results.addAll(window.drain(false));
                    }
                }
            }
            return results;
        });
        assertEquals(4L * iterations * (1 + 3), sum(emitted) + sum(window.drain(true)));
        assertTrue(window.isEmpty());
        assertTrue(window.drain(true).isEmpty());
    }

    @Test
    void shouldSaturateRejectedCountsAndStartFreshAfterRotation() {
        window.restore(new Summary(KEY, Long.MAX_VALUE - 1, 0));
        window.restore(new Summary(KEY, 5, 0));
        assertNull(window.record(KEY));
        now.set(PERIOD);
        assertEquals(new Summary(KEY, Long.MAX_VALUE, 60_000), window.record(KEY));
        assertNull(window.record(KEY));
        assertEquals(List.of(new Summary(KEY, 1, 0)), window.drain(true));
    }

    private static Key writer(int index) {
        return new Key(AuditPolicy.REQUIRED, Stage.WRITE, "writer" + index, "timeout");
    }

    private static void collect(List<Summary> results, Summary summary) {
        if (summary != null) {
            results.add(summary);
        }
    }

    private static long sum(List<Summary> results) {
        return results.stream().mapToLong(Summary::count).sum();
    }

    private static List<Summary> race(int workers, IntFunction<List<Summary>> operation) throws Exception {
        var start = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<List<Summary>>> tasks = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                int worker = i;
                tasks.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return operation.apply(worker);
                }));
            }
            List<Summary> results = new ArrayList<>();
            for (Future<List<Summary>> task : tasks) {
                results.addAll(task.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}
