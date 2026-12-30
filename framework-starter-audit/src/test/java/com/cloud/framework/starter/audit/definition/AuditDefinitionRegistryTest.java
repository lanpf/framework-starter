package com.cloud.framework.starter.audit.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.kernel.error.FrameworkException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AuditDefinitionRegistryTest {
    private final AuditDefinitionRegistry registry = new AuditDefinitionRegistry();
    private final ExecutorService pool = Executors.newFixedThreadPool(8);

    @AfterEach
    void closePool() throws InterruptedException {
        pool.shutdownNow();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void shouldCompileOncePerRegistrationAcrossInterfaceAndImplementation() throws Exception {
        Method contract = Contract.class.getMethod("save");
        Method actual = Service.class.getMethod("save");
        var calls = new AtomicInteger();
        var factory = new AuditDefinitionFactory((method, type, args) -> {
            assertEquals(actual, method);
            calls.incrementAndGet();
            return "resolved";
        }, List.of());
        for (int round = 1; round <= 20; round++) {
            registry.register(Map.of(), factory);
            var start = new CyclicBarrier(8);
            List<Future<AuditDefinition>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Method entry = i % 2 == 0 ? contract : actual;
                tasks.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return resolve(entry);
                }));
            }
            AuditDefinition expected = tasks.get(0).get(5, TimeUnit.SECONDS);
            for (Future<AuditDefinition> task : tasks) {
                assertSame(expected, task.get(5, TimeUnit.SECONDS));
            }
            assertSame(expected, registry.get(contract, Service.class));
            assertEquals("resolved", expected.action().getValue());
            assertEquals(round, calls.get());
        }
    }

    @Test
    void shouldCompileOverloadsInParallelEvenWithTheSameMethodHash() throws Exception {
        Method first = Service.class.getMethod("save");
        Method second = Service.class.getMethod("save", String.class);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        registry.register(Map.of(), new AuditDefinitionFactory((method, type, args) -> {
            if (method.equals(first)) {
                entered.countDown();
                await(release);
            }
            return method.toGenericString();
        }, List.of()));
        Future<AuditDefinition> blocked = pool.submit(() -> resolve(first));
        try {
            await(entered);
            assertNull(registry.get(first, Service.class));
            AuditDefinition other = pool.submit(() -> resolve(second)).get(5, TimeUnit.SECONDS);
            assertSame(other, registry.get(second, Service.class));
        } finally {
            release.countDown();
        }
        assertSame(blocked.get(5, TimeUnit.SECONDS), registry.get(first, Service.class));
        assertEquals(second.toGenericString(), registry.get(second, Service.class).action().getValue());
    }

    @Test
    void shouldKeepIndependentDefinitionsForTheSameInheritedMethod() throws Exception {
        Method method = Service.class.getMethod("save");
        Audit audit = method.getAnnotation(Audit.class);
        var entered = new CountDownLatch(2);
        registry.register(Map.of(), new AuditDefinitionFactory((source, type, args) -> {
            entered.countDown();
            await(entered);
            return type.getSimpleName();
        }, List.of()));
        Future<AuditDefinition> first = pool.submit(() -> registry.resolve(Service.class, method, audit));
        Future<AuditDefinition> second = pool.submit(() -> registry.resolve(Child.class, method, audit));
        assertEquals("Service", first.get(5, TimeUnit.SECONDS).action().getValue());
        assertEquals("Child", second.get(5, TimeUnit.SECONDS).action().getValue());
        assertSame(first.get(5, TimeUnit.SECONDS), registry.get(method, Service.class));
        assertSame(second.get(5, TimeUnit.SECONDS), registry.get(method, Child.class));
    }

    @Test
    void shouldIsolateInFlightCompilationFromReplacementAndReadOnlyRegistration() throws Exception {
        Method method = Service.class.getMethod("save");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        registry.register(Map.of(), new AuditDefinitionFactory((source, type, args) -> {
            entered.countDown();
            await(release);
            return "old";
        }, List.of()));
        Future<AuditDefinition> old = pool.submit(() -> resolve(method));
        AuditDefinition replacement;
        try {
            await(entered);
            replacement = pool.submit(() -> {
                registry.register(Map.of(), new AuditDefinitionFactory((source, type, args) -> "new", List.of()));
                return resolve(method);
            }).get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        assertEquals("old", old.get(5, TimeUnit.SECONDS).action().getValue());
        assertEquals("new", replacement.action().getValue());
        assertNotSame(old.get(5, TimeUnit.SECONDS), replacement);
        assertSame(replacement, registry.get(method, Service.class));
        registry.register(Map.of());
        assertThrows(FrameworkException.class, () -> resolve(method));
    }

    @Test
    void shouldReleaseFailedCompilationAndAllowRetry() throws Exception {
        Method method = Service.class.getMethod("save");
        var calls = new AtomicInteger();
        var failure = new IllegalArgumentException("resolver");
        registry.register(Map.of(), new AuditDefinitionFactory((source, type, args) -> {
            if (calls.incrementAndGet() == 1) {
                throw failure;
            }
            return "recovered";
        }, List.of()));
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> resolve(method)));
        assertNull(registry.get(method, Service.class));
        AuditDefinition recovered = pool.submit(() -> resolve(method)).get(5, TimeUnit.SECONDS);
        assertSame(recovered, resolve(method));
        assertEquals(2, calls.get());
    }

    @Test
    void shouldShareOriginalFailureWithEveryWaiterAndRetryOnlyOnNextCall() throws Exception {
        Method actual = Service.class.getMethod("save");
        Method contract = Contract.class.getMethod("save");
        for (Throwable failure : List.of(new IllegalArgumentException("invalid"),
                new CompletionException(new IllegalStateException("resolver")),
                new CancellationException("cancelled"), new AssertionError("error"))) {
            var calls = new AtomicInteger();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            registry.register(Map.of(), new AuditDefinitionFactory((method, type, args) -> {
                if (calls.incrementAndGet() == 1) {
                    entered.countDown();
                    await(release);
                    if (failure instanceof Error error) {
                        throw error;
                    }
                    throw (RuntimeException) failure;
                }
                return "recovered";
            }, List.of()));

            List<Future<Throwable>> tasks = new ArrayList<>();
            tasks.add(pool.submit(() -> assertThrows(failure.getClass(), () -> resolve(actual))));
            try {
                await(entered);
                for (int i = 0; i < 7; i++) {
                    tasks.add(waitForFailure(i % 2 == 0 ? contract : actual, failure));
                }
                assertNull(registry.get(actual, Service.class));
            } finally {
                release.countDown();
            }
            for (Future<Throwable> task : tasks) {
                assertSame(failure, task.get(5, TimeUnit.SECONDS));
            }
            assertEquals(1, calls.get());
            assertNull(registry.get(actual, Service.class));
            AuditDefinition recovered = resolve(contract);
            assertSame(recovered, resolve(actual));
            assertEquals(2, calls.get());
        }
    }

    @Test
    void shouldKeepWaitersOnFailingVersionWhenNewRegistrationSucceeds() throws Exception {
        Method method = Service.class.getMethod("save");
        var failure = new IllegalStateException("old");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        registry.register(Map.of(), new AuditDefinitionFactory((source, type, args) -> {
            calls.incrementAndGet();
            entered.countDown();
            await(release);
            throw failure;
        }, List.of()));
        var owner = pool.submit(() -> assertThrows(IllegalStateException.class, () -> resolve(method)));
        Future<Throwable> waiter;
        AuditDefinition replacement;
        try {
            await(entered);
            waiter = waitForFailure(method, failure);
            registry.register(Map.of(), new AuditDefinitionFactory((source, type, args) -> "new", List.of()));
            replacement = resolve(method);
        } finally {
            release.countDown();
        }
        assertSame(failure, owner.get(5, TimeUnit.SECONDS));
        assertSame(failure, waiter.get(5, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
        assertSame(replacement, resolve(method));
    }

    // 确认工作线程已在本轮解析中等待，再释放编译者。仅提交任务不能保证它已加入本轮。
    private Future<Throwable> waitForFailure(Method method, Throwable failure) throws Exception {
        var worker = new CompletableFuture<Thread>();
        Future<Throwable> task = pool.submit(() -> {
            worker.complete(Thread.currentThread());
            return assertThrows(failure.getClass(), () -> resolve(method));
        });
        Thread thread = worker.get(5, TimeUnit.SECONDS);
        long start = System.nanoTime();
        while (thread.getState() != Thread.State.WAITING && !task.isDone()) {
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5), "waiter did not join");
            LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(100));
        }
        assertFalse(task.isDone(), "waiter returned before compilation finished");
        return task;
    }

    @Test
    void shouldRejectRecursiveWaitAndRecoverOnTheSameWorker() throws Exception {
        Method method = Service.class.getMethod("save");
        var calls = new AtomicInteger();
        registry.register(Map.of(), new AuditDefinitionFactory((source, type, args) -> {
            if (calls.incrementAndGet() == 1) {
                resolve(source);
            }
            return "ok";
        }, List.of()));
        Future<AuditDefinition> task = pool.submit(() -> {
            assertThrows(FrameworkException.class, () -> resolve(method));
            return resolve(method);
        });
        assertEquals("ok", task.get(5, TimeUnit.SECONDS).action().getValue());
    }

    private AuditDefinition resolve(Method method) {
        return registry.resolve(Service.class, method, method.getAnnotation(Audit.class));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    interface Contract {
        @Audit(resourceType = "order", action = "contract")
        void save();
    }

    static class Child extends Service {}

    static class Service implements Contract {
        @Override
        @Audit(resourceType = "order")
        public void save() {}

        @Audit(resourceType = "order")
        public void save(String value) {}
    }
}
