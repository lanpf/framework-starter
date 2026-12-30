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
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.MapPropertySource;

class AuditResolutionIT {

    @Test
    void shouldCompileConcreteLazyTargetBeforeInstantiationForBothProxyKinds() throws NoSuchMethodException {
        for (boolean classProxy : List.of(false, true)) {
            try (AnnotationConfigApplicationContext context = start(LazyConfig.class, classProxy)) {
                assertFalse(context.getBeanFactory().containsSingleton("operation"));
                AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
                Method method = Target.class.getMethod("run");
                AuditDefinition compiled = registry.get(method, Target.class);
                assertEquals(AuditPolicy.REQUIRED, compiled.policy());
                Operation operation = context.getBean(Operation.class);
                assertEquals(!classProxy, Proxy.isProxyClass(operation.getClass()));
                operation.run();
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
    void shouldShareStartupDefinitionAcrossConcurrentCallsForBothProxyKinds() throws Exception {
        for (boolean classProxy : List.of(false, true)) {
            try (AnnotationConfigApplicationContext context = start(LazyConfig.class, classProxy)) {
                Operation operation = context.getBean(Operation.class);
                assertEquals(!classProxy, Proxy.isProxyClass(operation.getClass()));
                AuditDefinitionRegistry registry = context.getBean(AuditDefinitionRegistry.class);
                Method method = Target.class.getMethod("run");
                AuditDefinition compiled = registry.get(method, Target.class);
                assertEquals(AuditPolicy.REQUIRED, compiled.policy());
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
    void shouldApplyInterfaceDeclarationToFactoryProduct() throws NoSuchMethodException {
        try (AnnotationConfigApplicationContext context = start(ProductFactory.class, false)) {
            var registry = context.getBean(AuditDefinitionRegistry.class);
            var method = Operation.class.getMethod("run");
            var definition = registry.get(method, Product.class);
            assertEquals(AuditPolicy.BEST_EFFORT, definition.policy());
            context.getBean(Operation.class).run();
            assertSame(definition, registry.get(method, Product.class));
            Probe probe = context.getBean(Probe.class);
            assertEquals(1, probe.records.size());
            assertEquals("contract", probe.records.get(0).action());
        }
    }

    @Test
    void shouldRejectKnownAuditedInterfaceWithoutPredictableImplementation() {
        var failure = assertThrows(BeanInitializationException.class,
                () -> start(InterfaceConfig.class, false));
        assertTrue(failure.getMessage().contains("concrete target type"));
    }

    @Test
    void shouldRespectActualPoliciesOnEveryMissingDefinitionWithoutPopulatingTheRegistry() throws Exception {
        for (boolean classProxy : List.of(false, true)) {
            try (var context = start(HiddenConfig.class, classProxy)) {
                Calls calls = context.getBean(Calls.class);
                assertEquals(!classProxy, Proxy.isProxyClass(calls.getClass()));
                Probe probe = context.getBean(Probe.class);
                for (int round = 0; round < 2; round++) {
                    verifyPreparationFailure(calls, probe);
                    probe.failures.clear();
                }
                var registry = context.getBean(AuditDefinitionRegistry.class);
                assertNull(registry.get(Valid.class.getMethod("optional", Runnable.class), Valid.class));
                assertNull(registry.get(Valid.class.getMethod("mandatory", Runnable.class), Valid.class));
            }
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
        assertEquals(List.of(Valid.class.getName() + "#optional(java.lang.Runnable)",
                        Valid.class.getName() + "#mandatory(java.lang.Runnable)"),
                probe.failures.stream().map(AuditFailure::source).toList());
    }

    @Test
    void shouldReportCompiledSignaturesForInputAndOutputFailures() {
        try (var context = start(InvalidFields.class, false)) {
            InvalidFields service = context.getBean(InvalidFields.class);
            assertEquals("ok", service.before("private-value"));
            assertEquals("ok", service.after());
            Probe probe = context.getBean(Probe.class);
            assertTrue(probe.records.isEmpty());
            assertEquals(List.of(AuditFailure.Stage.BEFORE_INVOKE, AuditFailure.Stage.AFTER_INVOKE),
                    probe.failures.stream().map(AuditFailure::stage).toList());
            assertEquals(List.of(InvalidFields.class.getName() + "#before(java.lang.String)",
                            InvalidFields.class.getName() + "#after()"),
                    probe.failures.stream().map(AuditFailure::source).toList());
        }
    }

    public static class InvalidFields {
        @Audit(resourceType = "item", action = "read", input = @Audit.Field(name = "id", value = "#value.missing"))
        public String before(String value) {
            return "ok";
        }

        @Audit(resourceType = "item", action = "read", onReturnSuccess = @Audit.Field(name = "id", value = "missing"))
        public String after() {
            return "ok";
        }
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
            assertEquals(Probe.class.getName(), probe.failures.get(0).source());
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
        try {
            context.refresh();
            return context;
        } catch (RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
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
        Target operation() {
            return new Target();
        }
    }

    public static class Product implements Operation {
        @Override
        public void run() {}
    }

    static class ProductFactory implements FactoryBean<Product> {
        @Override
        public Product getObject() {
            return new Product();
        }

        @Override
        public Class<?> getObjectType() {
            return Product.class;
        }
    }

    public interface Calls {
        void optional(Runnable change);
        void mandatory(Runnable change);
    }

    @Configuration(proxyBeanMethods = false)
    static class InterfaceConfig {
        @Bean
        @Lazy
        Operation operation() {
            return new Target();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class HiddenConfig {
        @Bean
        @Lazy
        Calls calls() {
            return new Valid();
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
