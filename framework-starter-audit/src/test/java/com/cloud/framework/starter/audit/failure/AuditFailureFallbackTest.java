package com.cloud.framework.starter.audit.failure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.starter.audit.failure.AuditFailureWindow.Summary;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AuditFailureFallbackTest {
    private static final AuditFailureHandler BROKEN = failure -> {
        throw new IllegalArgumentException("handler unavailable");
    };
    private final AtomicLong now = new AtomicLong();
    private final List<Summary> summaries = new CopyOnWriteArrayList<>();

    @Test
    void shouldFlushWithoutTrafficAndPreserveDiagnosticCategory() throws InterruptedException {
        var emitted = new CountDownLatch(2);
        try (var fallback = new AuditFailureFallback(now::get, summary -> {
            summaries.add(summary);
            emitted.countDown();
        })) {
            for (int i = 0; i < 100; i++) {
                fallback.report(BROKEN, failure("writer"));
            }
            now.set(TimeUnit.MINUTES.toNanos(1));
            assertTrue(emitted.await(5, TimeUnit.SECONDS));
        }
        assertEquals(2, summaries.size());
        assertEquals(99, summaries.get(1).count());
        assertEquals(60_000, summaries.get(1).windowMillis());
        assertEquals(IllegalArgumentException.class.getName(), summaries.get(1).key().handlerError());
        assertEquals(IllegalStateException.class.getName(), summaries.get(1).key().type());
    }

    @Test
    void shouldReleaseIdleCategoriesAndAcceptNewSources() {
        try (var fallback = new AuditFailureFallback(now::get, summaries::add)) {
            for (int i = 0; i < 32; i++) {
                fallback.report(BROKEN, failure("writer" + i));
            }
            now.set(TimeUnit.MINUTES.toNanos(1));
            fallback.flush();
            fallback.report(BROKEN, failure("new"));
            assertEquals("new", summaries.get(32).key().source());
        }
    }

    @Test
    void shouldCountFlushErrorsAndDrainOnlyOnce() {
        var fallback = new AuditFailureFallback(now::get, summaries::add);
        try (fallback) {
            for (int i = 0; i < 50; i++) {
                fallback.flushFailed(new IllegalStateException());
            }
            now.set(TimeUnit.SECONDS.toNanos(15));
        }
        fallback.close();
        assertEquals(2, summaries.size());
        assertEquals(49, summaries.get(1).count());
        assertEquals(15_000, summaries.get(1).windowMillis());
        assertEquals("audit-failure-flush", summaries.get(1).key().source());
    }

    @Test
    void shouldStopAtBrokenLogSink() {
        try (var fallback = new AuditFailureFallback(now::get, summary -> {
            summaries.add(summary);
            throw new IllegalStateException("backend offline");
        })) {
            fallback.report(BROKEN, failure("writer"));
            fallback.report(BROKEN, failure("writer"));
        }
        assertEquals(2, summaries.size());
    }

    @Test
    void shouldEmitEveryTailDespiteTimerShutdownAndIndividualSinkFailures() {
        var timer = new ScheduledThreadPoolExecutor(1) {
            @Override
            public void shutdown() {
                super.shutdown();
                throw new IllegalStateException("shutdown failed");
            }
        };
        var fallback = new AuditFailureFallback(now::get, summary -> {
            summaries.add(summary);
            throw new IllegalStateException("sink failed");
        }, () -> timer);
        try {
            for (int i = 0; i < 8; i++) {
                fallback.report(BROKEN, failure("writer" + i));
                fallback.report(BROKEN, failure("writer" + i));
            }
            assertEquals(8, summaries.size());
            assertThrows(IllegalStateException.class, fallback::close);
            fallback.close();
            assertEquals(16, summaries.size());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    void shouldDiscardFailedTimerAndIgnoreRetiredTicksAfterRestart() throws InterruptedException {
        var rejected = new TestTimer();
        rejected.shutdown();
        var first = new TestTimer();
        var second = new TestTimer();
        var timers = new ArrayDeque<>(List.of(rejected, first, second));
        try (var fallback = new AuditFailureFallback(now::get, summaries::add, timers::remove)) {
            fallback.report(BROKEN, failure("first"));
            fallback.report(BROKEN, failure("first"));
            now.addAndGet(TimeUnit.MINUTES.toNanos(1));
            first.tick.run();
            assertEquals(2, summaries.size());
            now.addAndGet(TimeUnit.MINUTES.toNanos(1));
            first.tick.run();
            assertTrue(first.awaitTermination(5, TimeUnit.SECONDS));
            fallback.report(BROKEN, failure("second"));
            fallback.report(BROKEN, failure("second"));
            now.addAndGet(TimeUnit.MINUTES.toNanos(1));
            first.tick.run();
            assertEquals(3, summaries.size());
            second.tick.run();
            assertEquals(4, summaries.size());
            assertEquals("second", summaries.get(3).key().source());
        } finally {
            first.shutdownNow();
            second.shutdownNow();
        }
        assertTrue(second.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void shouldStopLateTimerAndAccountForRequestsDuringStartup() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var starts = new AtomicInteger();
        var timer = new TestTimer();
        var fallback = new AuditFailureFallback(now::get, summaries::add, () -> {
            starts.incrementAndGet();
            entered.countDown();
            try {
                assertTrue(release.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return timer;
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> registering = pool.submit(() -> fallback.report(BROKEN, failure("writer")));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            pool.submit(() -> {
                for (int i = 0; i < 100; i++) {
                    fallback.report(BROKEN, failure("writer"));
                }
                fallback.close();
            }).get(5, TimeUnit.SECONDS);
            release.countDown();
            registering.get(5, TimeUnit.SECONDS);
            fallback.report(BROKEN, failure("writer"));
            assertEquals(1, starts.get());
            assertNull(timer.tick);
            assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(101, summaries.stream().mapToLong(Summary::count).sum());
        } finally {
            release.countDown();
            fallback.close();
            pool.shutdownNow();
            timer.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void shouldContinueAfterFailedTickWithoutWaitingForNewFailure() {
        var timer = new TestTimer();
        var failTick = new AtomicBoolean();
        try (var fallback = new AuditFailureFallback(() -> {
            if (failTick.getAndSet(false)) {
                throw new IllegalStateException("tick");
            }
            return now.get();
        }, summaries::add, () -> timer)) {
            fallback.report(BROKEN, failure("writer"));
            fallback.report(BROKEN, failure("writer"));
            now.set(TimeUnit.MINUTES.toNanos(1));
            failTick.set(true);
            timer.tick.run();
            assertEquals(1, summaries.size());
            timer.tick.run();
            assertEquals(2, summaries.size());
        }
        assertTrue(timer.isShutdown());
    }

    private static final class TestTimer extends ScheduledThreadPoolExecutor {
        private Runnable tick;

        TestTimer() {
            super(1);
        }

        @Override
        public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long delay, long period, TimeUnit unit) {
            tick = task;
            return super.scheduleWithFixedDelay(task, 1, 1, TimeUnit.DAYS);
        }
    }

    private AuditFailure failure(String source) {
        return new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, source, new IllegalStateException());
    }
}
