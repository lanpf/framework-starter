package com.cloud.framework.starter.audit.failure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class DefaultAuditFailureHandlerTest {

    @Test
    void shouldCountEveryFailureWhenMeterRegistryPresent() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (DefaultAuditFailureHandler handler = new DefaultAuditFailureHandler(meters, Runnable::run)) {
            handler.handle(new AuditFailure(AuditFailure.Stage.BEFORE_INVOKE, new IllegalStateException("one")));
            handler.handle(new AuditFailure(AuditFailure.Stage.BEFORE_INVOKE, new IllegalStateException("two")));
            handler.handle(new AuditFailure(AuditFailure.Stage.WRITE, new IllegalArgumentException("three")));
            assertEquals(2.0, meters.get("framework.audit.failures").tag("stage", "before_invoke").counter().count());
            assertEquals(1.0, meters.get("framework.audit.failures").tag("stage", "write").counter().count());
        }
    }

    @Test
    void shouldCountDroppedFailureWhenExecutorRejects() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (DefaultAuditFailureHandler handler = new DefaultAuditFailureHandler(meters, task -> {
            throw new RejectedExecutionException("full");
        })) {
            handler.handle(new AuditFailure(AuditFailure.Stage.AFTER_INVOKE, new IllegalStateException("rejected")));
            assertEquals(1.0, meters.get("framework.audit.failures").tag("stage", "after_invoke").counter().count());
            assertEquals(1.0, meters.get("framework.audit.failures.dropped").counter().count());
        }
    }

    @Test
    void shouldKeepFlushingAfterOneFailedTickAndStopOnClose() throws InterruptedException {
        var timer = new ScheduledThreadPoolExecutor(1);
        var writes = new CountDownLatch(2);
        var firstTick = new AtomicBoolean(true);
        Thread caller = Thread.currentThread();
        var window = new AuditFailureWindow(() -> {
            if (Thread.currentThread() == caller) {
                return 0;
            }
            if (firstTick.getAndSet(false)) {
                throw new IllegalStateException("tick failed");
            }
            return TimeUnit.MINUTES.toNanos(1);
        });
        try (var handler = new DefaultAuditFailureHandler(null, task -> {
            task.run();
            writes.countDown();
        }, window, timer)) {
            assertTrue(timer.getQueue().isEmpty());
            var failure = new AuditFailure(AuditFailure.Stage.WRITE, new IllegalStateException());
            handler.handle(failure);
            handler.handle(failure);
            assertTrue(writes.await(6, TimeUnit.SECONDS));
        }
        assertTrue(timer.awaitTermination(2, TimeUnit.SECONDS));
    }

    @Test
    void shouldWorkWithoutMeterRegistry() {
        try (DefaultAuditFailureHandler handler = new DefaultAuditFailureHandler(null, Runnable::run)) {
            handler.handle(new AuditFailure(AuditFailure.Stage.AFTER_INVOKE, new IllegalStateException("no meter")));
        }
    }

    @Test
    void shouldRestoreWhenFullAndReuseOnlyClaimedSlots() {
        var now = new AtomicLong();
        var window = new AuditFailureWindow(now::get);
        var failure = new AuditFailure(AuditFailure.Stage.WRITE, new IllegalStateException());
        List<Runnable> queue = new ArrayList<>();
        var meters = new SimpleMeterRegistry();
        try (var handler = new DefaultAuditFailureHandler(meters, queue::add, window)) {
            for (int i = 0; i < 1025; i++) {
                handler.handle(failure);
                now.addAndGet(TimeUnit.MINUTES.toNanos(1));
            }
            assertEquals(1024, queue.size());
            assertEquals(1, meters.get("framework.audit.failures.dropped").counter().count());
            queue.get(0).run();
            queue.get(0).run();
            handler.flush();
            assertEquals(1025, queue.size());
            handler.handle(failure);
            now.addAndGet(TimeUnit.MINUTES.toNanos(1));
            handler.flush();
            assertEquals(1025, queue.size());
            assertEquals(2, meters.get("framework.audit.failures.dropped").counter().count());
            assertEquals(1, window.drain(true).get(0).count());
        } finally {
            meters.close();
        }
    }

    @Test
    void shouldNotRestoreOrCountRejectionAfterInlineExecution() {
        var window = new AuditFailureWindow(() -> 0);
        var meters = new SimpleMeterRegistry();
        try (var handler = new DefaultAuditFailureHandler(meters, task -> {
                 task.run();
                 throw new RejectedExecutionException("already ran");
             }, window)) {
            handler.handle(new AuditFailure(AuditFailure.Stage.WRITE, null));
            assertTrue(window.drain(true).isEmpty());
            assertNull(meters.find("framework.audit.failures.dropped").counter());
        } finally {
            meters.close();
        }
    }

    @Test
    void shouldAttemptPendingOutputEvenWhenTimerShutdownFails() {
        var timer = new ScheduledThreadPoolExecutor(1) {
            @Override
            public void shutdown() {
                super.shutdown();
                throw new IllegalStateException("shutdown failed");
            }
        };
        var window = new AuditFailureWindow(() -> 0);
        List<Runnable> queued = new ArrayList<>();
        var handler = new DefaultAuditFailureHandler(null, queued::add, window, timer);
        try {
            handler.handle(new AuditFailure(AuditFailure.Stage.WRITE, null));
            handler.handle(new AuditFailure(AuditFailure.Stage.WRITE, null));
            assertThrows(IllegalStateException.class, handler::close);
            assertTrue(timer.isShutdown());
            assertTrue(window.isEmpty());
            handler.close();
            queued.forEach(Runnable::run);
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    void shouldRetryTimerAfterStartupFailureWithoutLosingFirstSummary() throws InterruptedException {
        var attempts = new AtomicInteger();
        var timer = new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long delay, long period, TimeUnit unit) {
                if (attempts.incrementAndGet() == 1) {
                    throw new RejectedExecutionException("transient");
                }
                return super.scheduleWithFixedDelay(task, 1, 1, TimeUnit.DAYS);
            }
        };
        var submissions = new AtomicInteger();
        var failure = new AuditFailure(AuditFailure.Stage.WRITE, null);
        var handler = new DefaultAuditFailureHandler(null, task -> submissions.incrementAndGet(),
                new AuditFailureWindow(() -> 0), timer);
        try (handler) {
            handler.handle(failure);
            handler.handle(failure);
            handler.handle(failure);
            assertEquals(2, attempts.get());
            assertEquals(1, submissions.get());
            assertEquals(1, timer.getQueue().size());
        }
        assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
        handler.handle(failure);
        assertEquals(2, attempts.get());
    }
}
