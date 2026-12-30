package com.cloud.framework.starter.audit.actuator.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.audit.AuditAutoConfiguration;
import com.cloud.framework.starter.audit.definition.AuditDefinition;
import com.cloud.framework.starter.audit.definition.AuditDefinitionRegistry;
import com.cloud.framework.starter.audit.failure.AuditFailure;
import com.cloud.framework.starter.audit.failure.AuditFailureHandler;
import com.cloud.framework.starter.audit.resolver.AuditActionResolver;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.MapPropertySource;

class AuditResolutionIT {

    @Test
    void shouldCompileActualLazyTargetOnceForBothProxyKinds() throws NoSuchMethodException {
        for (boolean classProxy : List.of(false, true)) {
            try (AnnotationConfigApplicationContext context = start(LazyConfig.class, classProxy)) {
                assertFalse(context.getBeanFactory().containsSingleton("operation"));
                AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
                Method method = Target.class.getMethod("run");
                assertNull(registry.get(method, Target.class));
                Operation operation = context.getBean(Operation.class);
                assertEquals(!classProxy, Proxy.isProxyClass(operation.getClass()));
                operation.run();
                AuditDefinition compiled = registry.get(method, Target.class);
                assertEquals(AuditPolicy.REQUIRED, compiled.policy());
                operation.run();
                assertSame(compiled, registry.get(method, Target.class));
                Probe probe = context.getBean(Probe.class);
                assertEquals(2, probe.records.size());
                assertEquals("actual", probe.records.get(0).action());
                assertEquals(AuditPolicy.REQUIRED, probe.records.get(0).policy());
            }
        }
    }

    @Test
    void shouldRecordEveryConcurrentFirstInvocationForBothProxyKinds() throws Exception {
        for (boolean classProxy : List.of(false, true)) {
            try (AnnotationConfigApplicationContext context = start(LazyConfig.class, classProxy)) {
                Operation operation = context.getBean(Operation.class);
                assertEquals(!classProxy, Proxy.isProxyClass(operation.getClass()));
                AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
                Method method = Target.class.getMethod("run");
                assertNull(registry.get(method, Target.class));
                int workers = 8;
                var start = new CyclicBarrier(workers);
                ExecutorService pool = Executors.newFixedThreadPool(workers);
                try {
                    List<Future<AuditDefinition>> tasks = new ArrayList<>();
                    for (int i = 0; i < workers; i++) {
                        tasks.add(pool.submit(() -> {
                            start.await(10, TimeUnit.SECONDS);
                            operation.run();
                            return registry.get(method, Target.class);
                        }));
                    }
                    AuditDefinition compiled = tasks.get(0).get(10, TimeUnit.SECONDS);
                    assertEquals(AuditPolicy.REQUIRED, compiled.policy());
                    for (Future<AuditDefinition> task : tasks) {
                        assertSame(compiled, task.get(10, TimeUnit.SECONDS));
                    }
                } finally {
                    pool.shutdownNow();
                    assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
                }
                Probe probe = context.getBean(Probe.class);
                assertTrue(probe.failures.isEmpty());
                assertEquals(workers, probe.records.size());
                assertTrue(probe.records.stream().allMatch(record ->
                        record.policy() == AuditPolicy.REQUIRED && "actual".equals(record.action())));
            }
        }
    }

    @Test
    void shouldApplyInterfaceDeclarationToFactoryProduct() {
        try (AnnotationConfigApplicationContext context = start(ProductFactory.class, false)) {
            context.getBean(Operation.class).run();
            Probe probe = context.getBean(Probe.class);
            assertEquals(1, probe.records.size());
            assertEquals("contract", probe.records.get(0).action());
        }
    }

    @Test
    void shouldApplyPolicyOnInvalidLateDeclarations() {
        try (AnnotationConfigApplicationContext context = start(InvalidConfig.class, false)) {
            verifyPreparationFailure(context.getBean(Calls.class), context.getBean(Probe.class));
        }
    }

    @Test
    void shouldApplyPolicyPerCallerWhenLazyCompilationFailsAndThenRecovers() throws Exception {
        for (boolean classProxy : List.of(false, true)) {
            for (AuditPolicy policy : AuditPolicy.values()) {
                try (var context = start(RetryConfig.class, classProxy)) {
                    Calls calls = context.getBean(Calls.class);
                    assertEquals(!classProxy, Proxy.isProxyClass(calls.getClass()));
                    var resolver = context.getBean(RetryResolver.class);
                    var probe = context.getBean(Probe.class);
                    var mutations = new AtomicInteger();
                    Runnable invoke = policy == AuditPolicy.REQUIRED
                            ? () -> calls.mandatory(mutations::incrementAndGet)
                            : () -> calls.optional(mutations::incrementAndGet);
                    Runnable attempt = () -> {
                        if (policy == AuditPolicy.REQUIRED) {
                            FrameworkException blocked = assertThrows(FrameworkException.class, invoke::run);
                            assertEquals("100540", blocked.getErrorCode());
                            assertSame(resolver.failure, blocked.getCause());
                        } else {
                            invoke.run();
                        }
                    };
                    runOverlapping(attempt, resolver);
                    int completed = policy == AuditPolicy.REQUIRED ? 0 : 2;
                    assertEquals(completed, mutations.get());
                    assertEquals(1, resolver.attempts.get());
                    assertEquals(2, probe.failures.size());
                    for (AuditFailure failure : probe.failures) {
                        assertSame(resolver.failure, failure.cause());
                        assertEquals(policy, failure.policy());
                        assertEquals(AuditFailure.Stage.BEFORE_INVOKE, failure.stage());
                    }
                    assertTrue(probe.records.isEmpty());
                    invoke.run();
                    invoke.run();
                    assertEquals(2, resolver.attempts.get());
                    assertEquals(completed + 2, mutations.get());
                    assertEquals(2, probe.records.size());
                    assertTrue(probe.records.stream().allMatch(record -> "recovered".equals(record.action())));
                }
            }
        }
    }

    private static void runOverlapping(Runnable attempt, RetryResolver resolver) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> owner = pool.submit(attempt);
            assertTrue(resolver.entered.await(5, TimeUnit.SECONDS));
            var worker = new CompletableFuture<Thread>();
            Future<?> waiter = pool.submit(() -> {
                worker.complete(Thread.currentThread());
                attempt.run();
            });
            Thread thread = worker.get(5, TimeUnit.SECONDS);
            long start = System.nanoTime();
            while (thread.getState() != Thread.State.WAITING && !waiter.isDone()) {
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
                LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(100));
            }
            assertFalse(waiter.isDone());
            resolver.release.countDown();
            owner.get(5, TimeUnit.SECONDS);
            waiter.get(5, TimeUnit.SECONDS);
        } finally {
            resolver.release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void shouldRespectPolicyBeforePublicationAndWriteAfterStartup() {
        try (AnnotationConfigApplicationContext context = start(EarlyConfig.class, false)) {
            Probe probe = context.getBean(Probe.class);
            assertTrue(probe.earlyChecked);
            context.getBean(Calls.class).mandatory(() -> {});
            assertEquals(1, probe.records.size());
        }
    }

    private static void verifyPreparationFailure(Calls calls, Probe probe) {
        var mutations = new AtomicInteger();
        calls.optional(mutations::incrementAndGet);
        FrameworkException error = assertThrows(FrameworkException.class,
                () -> calls.mandatory(mutations::incrementAndGet));
        assertEquals("100540", error.getErrorCode());
        assertEquals(1, mutations.get());
        assertTrue(probe.records.isEmpty());
        assertEquals(List.of(AuditPolicy.BEST_EFFORT, AuditPolicy.REQUIRED),
                probe.failures.stream().map(AuditFailure::policy).toList());
        assertTrue(probe.failures.stream().allMatch(failure -> failure.stage() == AuditFailure.Stage.BEFORE_INVOKE));
    }

    @Test
    void shouldAttachCodeWithoutCycleWhenBothPathsThrowSameInstance() {
        try (AnnotationConfigApplicationContext context = start(Throwing.class, false)) {
            Probe probe = context.getBean(Probe.class);
            probe.shared = new IllegalStateException("shared");
            Throwing operation = context.getBean(Throwing.class);
            assertSame(probe.shared, assertThrows(IllegalStateException.class, () -> operation.fail(probe.shared)));
            assertEquals(1, probe.shared.getSuppressed().length);
            FrameworkException attached = (FrameworkException) probe.shared.getSuppressed()[0];
            assertEquals("100540", attached.getErrorCode());
            assertNull(attached.getCause());
            assertSame(probe.shared, probe.failures.get(0).cause());
            assertEquals(AuditFailure.Stage.WRITE, probe.failures.get(0).stage());
        }
    }

    private AnnotationConfigApplicationContext start(Class<?> type, boolean classProxy) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("test", Map.of("framework.audit.enabled", true)));
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(AuditPrincipalResolver.class, () -> (method, target, args) -> "alice");
        context.register(Probe.class, type, AuditAutoConfiguration.class);
        if (classProxy) {
            context.addBeanFactoryPostProcessor(beans -> beans
                    .getBeanDefinition("org.springframework.aop.config.internalAutoProxyCreator")
                    .getPropertyValues().add("proxyTargetClass", true));
        }
        context.refresh();
        return context;
    }

    static class Probe implements AuditRecorder<AuditRecord>, AuditFailureHandler {
        final List<AuditRecord> records = new CopyOnWriteArrayList<>();
        final List<AuditFailure> failures = new CopyOnWriteArrayList<>();
        IllegalStateException shared;
        boolean earlyChecked;

        @Override
        public void record(AuditRecord record) {
            if (shared != null) {
                throw shared;
            }
            records.add(record);
        }

        @Override
        public void handle(AuditFailure failure) {
            failures.add(failure);
        }
    }

    public interface Operation {
        @Audit(resourceType = "item", action = "contract")
        void run();
    }

    public static class Target implements Operation {
        @Override
        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "item", action = "actual")
        public void run() {}
    }

    @Configuration(proxyBeanMethods = false)
    static class LazyConfig {
        @Bean
        @Lazy
        Operation operation() {
            return new Target();
        }
    }

    public static class Product implements Operation {
        @Override
        public void run() {}
    }

    static class ProductFactory implements FactoryBean<Operation> {
        @Override
        public Operation getObject() {
            return new Product();
        }

        @Override
        public Class<?> getObjectType() {
            return Operation.class;
        }
    }

    public interface Calls {
        void optional(Runnable change);
        void mandatory(Runnable change);
    }

    public static class RetryTarget implements Calls {
        @Override
        @Audit(resourceType = "item")
        public void optional(Runnable change) {
            change.run();
        }

        @Override
        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "item")
        public void mandatory(Runnable change) {
            change.run();
        }
    }

    static class RetryResolver implements AuditActionResolver {
        final AtomicInteger attempts = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final IllegalStateException failure = new IllegalStateException("resolver unavailable");

        @Override
        public String resolve(Method method, Class<?> targetType, Object[] arguments) {
            if (attempts.incrementAndGet() == 1) {
                entered.countDown();
                try {
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                throw failure;
            }
            return "recovered";
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class RetryConfig {
        @Bean
        @Lazy
        Calls calls() {
            return new RetryTarget();
        }

        @Bean
        RetryResolver resolver() {
            return new RetryResolver();
        }
    }

    public static class Invalid implements Calls {
        @Override
        @Audit(resourceType = " ", action = "change")
        public void optional(Runnable change) {
            change.run();
        }

        @Override
        @Audit(policy = AuditPolicy.REQUIRED, resourceType = " ", action = "change")
        public void mandatory(Runnable change) {
            change.run();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class InvalidConfig {
        @Bean
        @Lazy
        Calls calls() {
            return new Invalid();
        }
    }

    public static class Valid implements Calls {
        @Override
        @Audit(resourceType = "item", action = "change")
        public void optional(Runnable change) {
            change.run();
        }

        @Override
        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "item", action = "change")
        public void mandatory(Runnable change) {
            change.run();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class EarlyConfig {
        @Bean
        Valid calls() {
            return new Valid();
        }

        @Bean
        String initializer(Calls calls, Probe probe) {
            verifyPreparationFailure(calls, probe);
            probe.earlyChecked = true;
            return "ready";
        }
    }

    public static class Throwing {
        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "item", action = "change")
        public void fail(IllegalStateException shared) {
            throw shared;
        }
    }
}
