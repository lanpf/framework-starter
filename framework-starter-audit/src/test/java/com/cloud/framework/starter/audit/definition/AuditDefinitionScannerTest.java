package com.cloud.framework.starter.audit.definition;

import com.cloud.framework.starter.audit.AuditAutoConfiguration;
import com.cloud.framework.starter.audit.invocation.AuditSnapshotter;
import com.cloud.framework.starter.audit.resolver.AuditActionResolver;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import java.lang.reflect.Method;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Scope;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.core.env.MapPropertySource;

class AuditDefinitionScannerTest {

    private final AuditDefinitionRegistry registry = new AuditDefinitionRegistry();
    private final AtomicInteger resolutions = new AtomicInteger();
    private final AuditDefinitionFactory factory = new AuditDefinitionFactory((method, target, arguments) -> {
        resolutions.incrementAndGet();
        return method.getName();
    }, List.of(method -> true));

    @Test
    void shouldSkipUnresolvedOrdinaryBeanAndContinueScanning() throws Exception {
        DefaultListableBeanFactory beans = new UnpredictableFactory();
        beans.registerBeanDefinition("unknown", new RootBeanDefinition(Object.class));
        beans.registerSingleton("valid", new Service());
        new AuditDefinitionScanner(beans, factory, registry).afterSingletonsInstantiated();
        assertNotNull(registry.get(Service.class.getMethod("run"), Service.class));
    }

    @Test
    void shouldContinueWhenOrdinaryTargetTypeIsNullWithoutAnException() throws Exception {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory() {
            @Override
            public Class<?> getType(String name, boolean allowFactoryBeanInit) {
                return "unknown".equals(name) ? null : super.getType(name, allowFactoryBeanInit);
            }
        };
        beans.registerBeanDefinition("unknown", new RootBeanDefinition(Object.class));
        beans.registerSingleton("valid", new Service());
        new AuditDefinitionScanner(beans, factory, registry).afterSingletonsInstantiated();
        assertNotNull(registry.get(Service.class.getMethod("run"), Service.class));
    }

    @Test
    void shouldFailForUnresolvedTargetWithKnownAuditMetadata() {
        DefaultListableBeanFactory beans = new UnpredictableFactory();
        beans.registerBeanDefinition("unknown", new RootBeanDefinition(Service.class));
        AuditDefinitionScanner scanner = new AuditDefinitionScanner(beans, factory, registry);
        BeanInitializationException failure = assertThrows(BeanInitializationException.class,
                scanner::afterSingletonsInstantiated);
        assertTrue(failure.getMessage().contains("'unknown'"));
        assertTrue(failure.getCause() instanceof IllegalStateException);
    }

    @Test
    void shouldOnlyRejectUnresolvedMandatoryDeclarationsWhenDisabled() {
        DefaultListableBeanFactory beans = new UnpredictableFactory();
        beans.registerBeanDefinition("unknown", new RootBeanDefinition(Service.class));
        AuditDefinitionScanner.checkDisabled(beans);
        beans.registerBeanDefinition("unknown", new RootBeanDefinition(Mandatory.class));
        assertThrows(BeanInitializationException.class, () -> AuditDefinitionScanner.checkDisabled(beans));
    }

    static class Mandatory {
        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "order", action = "save")
        public void save() {}
    }

    static class UnpredictableFactory extends DefaultListableBeanFactory {
        @Override
        public Class<?> getType(String name, boolean allowFactoryBeanInit) {
            if ("unknown".equals(name)) {
                throw new IllegalStateException("Target type unavailable");
            }
            return super.getType(name, allowFactoryBeanInit);
        }
    }

    @Test
    void shouldScanScopedProxyWithoutAnActiveScope() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("test", Map.of("framework.audit.enabled", "true")));
            context.registerBean(AuditActionResolver.class, () -> (method, target, arguments) -> {
                resolutions.incrementAndGet();
                return target.getSimpleName();
            });
            context.registerBean(AuditSnapshotter.class, () -> values -> "{}");
            context.registerBean(Clock.class, Clock::systemUTC);
            context.register(ScopedService.class, AuditAutoConfiguration.class, NoopRecorder.class);
            context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> "test");
            context.refresh();
            AuditDefinition definition = context.getBean(AuditDefinitionRegistry.class)
                    .get(Operation.class.getMethod("run"), ScopedService.class);
            assertEquals("ScopedService", definition.action().getValue());
            assertEquals(1, resolutions.get());
        }
    }

    @Test
    void shouldCompileOnlyOnceForRepeatedTargetAndInterfaceMethods() throws Exception {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("one", new Service());
        beans.registerSingleton("two", new Service());
        new AuditDefinitionScanner(beans, factory, registry).afterSingletonsInstantiated();
        assertEquals(1, resolutions.get());
        assertSame(registry.get(Operation.class.getMethod("run"), Service.class),
                registry.get(Service.class.getMethod("run"), Service.class));
    }

    @Test
    void shouldAvoidInitializingFactoryBeans() {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerBeanDefinition("lazyFactory", new RootBeanDefinition(LazyFactory.class));
        new AuditDefinitionScanner(beans, factory, registry).afterSingletonsInstantiated();
        assertFalse(beans.containsSingleton("lazyFactory"));
    }

    @Test
    void shouldRejectKnownAuditTargetAndKeepPreviousSnapshotWhenScanFails() throws Exception {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("existing", new Service());
        AuditDefinitionScanner scanner = new AuditDefinitionScanner(beans, factory, registry);
        scanner.afterSingletonsInstantiated();
        Method method = Service.class.getMethod("run");
        AuditDefinition previous = registry.get(method, Service.class);
        assertNotNull(previous);
        beans.registerSingleton("broken", new Broken());
        BeanInitializationException error = assertThrows(BeanInitializationException.class,
                scanner::afterSingletonsInstantiated);
        assertTrue(error.getMessage().contains("'broken'"));
        assertTrue(error.getMessage().contains("Broken.run"));
        assertNotNull(error.getCause());
        assertSame(previous, registry.get(method, Service.class));
        assertNull(registry.get(Broken.class.getMethod("run"), Broken.class));
    }

    @Test
    void shouldIsolateBothIndexLevelsWhenPublished() throws Exception {
        Method method = Service.class.getMethod("run");
        AuditDefinition definition = factory.create(Service.class, method,
                Operation.class.getMethod("run").getAnnotation(Audit.class));
        Map<Class<?>, Map<Method, AuditDefinition>> index = new HashMap<>();
        Map<Method, AuditDefinition> entries = new HashMap<>();
        entries.put(method, definition);
        index.put(Service.class, entries);
        registry.register(index);
        entries.clear();
        index.clear();
        assertSame(definition, registry.get(method, Service.class));
    }

    interface Operation {
        @Audit(resourceType = "order")
        void run();
    }

    static class Service implements Operation {
        @Override
        public void run() {}
    }

    @Scope(value = "request", proxyMode = ScopedProxyMode.INTERFACES)
    static class ScopedService extends Service {
        ScopedService() { throw new AssertionError(); }
    }

    static class Broken {
        @Audit(resourceType = " ")
        public void run() {}
    }

    static class LazyFactory implements FactoryBean<Object> {
        LazyFactory() { throw new AssertionError(); }
        public Object getObject() { throw new AssertionError(); }
        public Class<?> getObjectType() { return null; }
    }

    static final class NoopRecorder implements AuditRecorder<AuditRecord> {
        @Override
        public void record(AuditRecord record) {
        }
    }
}
