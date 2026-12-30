package com.cloud.framework.starter.audit.actuator.test;

import static com.cloud.framework.starter.audit.failure.AuditFailureHandler.AUDIT_FAILURE_EXECUTOR_BEAN_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.starter.audit.AuditAutoConfiguration;
import com.cloud.framework.starter.audit.actuator.AuditActuatorAutoConfiguration;
import com.cloud.framework.starter.audit.failure.AuditFailure;
import com.cloud.framework.starter.audit.failure.AuditFailureHandler;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;

class AuditAutoConfigurationIT {

    @Test
    void shouldKeepBootExecutorForUnqualifiedAsyncCalls() throws Exception {
        try (AnnotationConfigApplicationContext context = start()) {
            Executor business = context.getBean("applicationTaskExecutor", Executor.class);
            assertNotSame(business, context.getBean(AUDIT_FAILURE_EXECUTOR_BEAN_NAME));
            assertSame(business, context.getBean(Client.class).executor());
            String thread = context.getBean(Worker.class).thread().get(5, TimeUnit.SECONDS);
            assertTrue(thread.startsWith("business-"), thread);
        }
    }

    @Test
    void shouldKeepApplicationExecutorAsInjectionTarget() {
        try (AnnotationConfigApplicationContext context = start(BusinessExecutor.class)) {
            assertSame(context.getBean("businessExecutor"), context.getBean(Client.class).executor());
            assertNotSame(context.getBean("businessExecutor"), context.getBean(AUDIT_FAILURE_EXECUTOR_BEAN_NAME));
        }
    }

    @Test
    void shouldUseNamedReplacementForDiagnostics() {
        try (AnnotationConfigApplicationContext context = start(Replacement.class)) {
            context.getBean(AuditFailureHandler.class).handle(
                    new AuditFailure(AuditFailure.Stage.WRITE, new IllegalStateException()));
            assertEquals(1, context.getBean(Replacement.class).calls.get());
        }
    }

    @Test
    void shouldSkipDiagnosticExecutorForCustomHandler() {
        try (AnnotationConfigApplicationContext context = start(CustomHandler.class)) {
            assertFalse(context.containsBean(AUDIT_FAILURE_EXECUTOR_BEAN_NAME));
            assertTrue(context.containsBean("applicationTaskExecutor"));
        }
    }

    @Test
    void shouldKeepActuatorWriterAlongsideSpecializedWriter() {
        try (AnnotationConfigApplicationContext context = start(Specialized.class)) {
            context.getBean(Operation.class).run();
            assertEquals(1, context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).size());
            assertEquals(0, context.getBean(Specialized.class).calls.get());
        }
    }

    @Test
    void shouldPreferGeneralWriterAlongsideSpecializedWriter() {
        try (AnnotationConfigApplicationContext context = start(Specialized.class, General.class)) {
            context.getBean(Operation.class).run();
            assertEquals(1, context.getBean(General.class).calls.get());
            assertEquals(0, context.getBean(Specialized.class).calls.get());
            assertFalse(context.containsBean("actuatorAuditRecorder"));
            assertTrue(context.getBean(InMemoryAuditEventRepository.class).find(null, null, null).isEmpty());
        }
    }

    private AnnotationConfigApplicationContext start(Class<?>... extensions) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                Map.of("framework.audit.enabled", true, "spring.task.execution.thread-name-prefix", "business-")));
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(AuditPrincipalResolver.class, () -> (method, target, arguments) -> "alice");
        for (Class<?> extension : extensions) {
            context.register(extension);
        }
        context.register(Application.class, InMemoryAuditEventRepository.class, Client.class, Worker.class, Operation.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @ImportAutoConfiguration({AuditAutoConfiguration.class, AuditActuatorAutoConfiguration.class,
            TaskExecutionAutoConfiguration.class})
    static class Application {}

    record Client(Executor executor) {}

    public static class Worker {
        @Async
        public CompletableFuture<String> thread() {
            return CompletableFuture.completedFuture(Thread.currentThread().getName());
        }
    }

    public static class Operation {
        @Audit(resourceType = "config", action = "publish")
        public void run() {}
    }

    @Configuration(proxyBeanMethods = false)
    static class BusinessExecutor {
        @Bean
        Executor businessExecutor() {
            return Runnable::run;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Replacement {
        final AtomicInteger calls = new AtomicInteger();

        @Bean(name = AUDIT_FAILURE_EXECUTOR_BEAN_NAME, defaultCandidate = false)
        Executor replacement() {
            return task -> {
                calls.incrementAndGet();
                task.run();
            };
        }
    }

    static class CustomHandler implements AuditFailureHandler {
        @Override
        public void handle(AuditFailure failure) {}
    }

    interface SecurityRecord extends AuditRecord {}

    @Configuration(proxyBeanMethods = false)
    static class Specialized {
        final AtomicInteger calls = new AtomicInteger();

        @Bean
        AuditRecorder<SecurityRecord> securityWriter() {
            return record -> calls.incrementAndGet();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class General {
        final AtomicInteger calls = new AtomicInteger();

        @Bean
        AuditRecorder<AuditRecord> generalWriter() {
            return record -> calls.incrementAndGet();
        }
    }
}
