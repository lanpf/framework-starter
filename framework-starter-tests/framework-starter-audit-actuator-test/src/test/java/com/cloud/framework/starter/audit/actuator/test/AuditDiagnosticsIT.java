package com.cloud.framework.starter.audit.actuator.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cloud.framework.audit.Audit;
import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.audit.AuditAutoConfiguration;
import com.cloud.framework.starter.audit.actuator.AuditActuatorAutoConfiguration;
import com.cloud.framework.starter.audit.failure.AuditFailure;
import com.cloud.framework.starter.audit.failure.AuditFailureFallback;
import com.cloud.framework.starter.audit.failure.AuditFailureHandler;
import com.cloud.framework.starter.audit.failure.DefaultAuditFailureHandler;
import com.cloud.framework.starter.audit.invocation.AuditSnapshotter;
import com.cloud.framework.starter.audit.resolver.AuditPrincipalResolver;
import com.cloud.framework.starter.webflux.error.WebFluxExceptionHandler;
import com.cloud.framework.starter.webmvc.error.WebMvcExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class AuditDiagnosticsIT {
    private static final String ENABLED = "framework.audit.enabled";

    @Test
    void shouldRejectInvalidSwitchForEitherStarter() {
        for (Class<?> type : List.of(AuditAutoConfiguration.class,
                AuditActuatorAutoConfiguration.class)) {
            for (String value : List.of("ture", "1", "0", "off", "", " true ", "false ")) {
                try (var context = new AnnotationConfigApplicationContext()) {
                    context.getEnvironment().getPropertySources().addFirst(
                            new MapPropertySource("test", Map.of(ENABLED, value)));
                    RuntimeException error = assertThrows(RuntimeException.class, () -> {
                        context.register(type);
                        context.refresh();
                    });
                    Throwable cause = NestedExceptionUtils.getMostSpecificCause(error);
                    FrameworkException invalid = assertInstanceOf(FrameworkException.class, cause);
                    assertEquals("100004", invalid.getErrorCode());
                    assertEquals(ENABLED + " must be true or false", cause.getMessage());
                }
            }
        }
    }

    @Test
    void shouldAllowDisabledOrdinaryDeclarationsAndBlockRequiredOnes() {
        for (Class<?> action : List.of(Ordinary.class, Required.class)) {
            try (var context = new AnnotationConfigApplicationContext()) {
                context.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("test", Map.of(ENABLED, "FALSE")));
                context.register(AuditAutoConfiguration.class, action);
                if (action == Ordinary.class) {
                    context.refresh();
                    assertTrue(context.containsBean("requiredAuditDeclarationCheck"));
                    assertFalse(context.containsBean("methodAuditAdvisor"));
                    assertFalse(context.containsBean("auditInterceptor"));
                    assertTrue(context.getBeansOfType(AuditRecorder.class).isEmpty());
                } else {
                    BeanInitializationException error = assertThrows(BeanInitializationException.class,
                            context::refresh);
                    assertTrue(error.getMessage().contains("Required audit is disabled"));
                }
            }
        }
    }

    @Test
    void shouldSampleWebMvcWithoutSkippingRequiredWrites() throws Exception {
        try (var capture = new Capture(WebMvcExceptionHandler.class);
             AnnotationConfigApplicationContext context = start(false)) {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new Endpoint(context.getBean(Required.class)))
                    .setControllerAdvice(new WebMvcExceptionHandler()).build();
            for (int i = 0; i < 20; i++) {
                assertEquals(500, mvc.perform(get("/write")).andReturn().getResponse().getStatus());
            }
            assertEquals(20, context.getBean(Writer.class).calls);
            assertEquals(1, capture.count("Controller technical failure"));
        }
    }

    @Test
    void shouldSampleWebFluxWithoutSkippingRequiredWrites() {
        try (var capture = new Capture(WebFluxExceptionHandler.class);
             AnnotationConfigApplicationContext context = start(false)) {
            WebTestClient client = WebTestClient.bindToController(new Endpoint(context.getBean(Required.class)))
                    .controllerAdvice(new WebFluxExceptionHandler()).build();
            for (int i = 0; i < 20; i++) {
                client.get().uri("/write").exchange().expectStatus().isEqualTo(500);
            }
            assertEquals(20, context.getBean(Writer.class).calls);
            assertEquals(1, capture.count("Controller technical failure"));
        }
    }

    @Test
    void shouldIsolateBrokenDiagnosticsAndRateLimitFallback() {
        try (var capture = new Capture(AuditFailureFallback.class)) {
            try (AnnotationConfigApplicationContext context = start(true)) {
                for (int i = 0; i < 50; i++) {
                    assertEquals("done", context.getBean(Ordinary.class).run());
                    FrameworkException failure = assertThrows(FrameworkException.class,
                            context.getBean(Required.class)::run);
                    assertEquals("storage unavailable", failure.getCause().getMessage());
                }
                assertEquals(100, context.getBean(Writer.class).calls);
                assertEquals(2, capture.count("Audit diagnostic failed"));
            }
            assertEquals(4, capture.count("Audit diagnostic failed"));
            assertEquals(2, capture.appender.list.stream()
                    .filter(event -> event.getFormattedMessage().contains("count=49 ")).count());
        }
    }

    @Test
    void shouldRestoreRejectedOverflowAndDrainEachPolicyOnceOnClose() throws Exception {
        var rejected = new AtomicInteger();
        try (var capture = new Capture(DefaultAuditFailureHandler.class)) {
            var handler = new DefaultAuditFailureHandler(null, task -> {
                rejected.incrementAndGet();
                throw new RejectedExecutionException("full");
            });
            try (handler) {
                for (int i = 0; i < 32; i++) {
                    handler.handle(new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, "writer" + i, null));
                }
                var start = new CyclicBarrier(8);
                ExecutorService pool = Executors.newFixedThreadPool(8);
                try {
                    List<Future<?>> tasks = new ArrayList<>();
                    for (int i = 0; i < 8; i++) {
                        AuditPolicy policy = i % 2 == 0 ? AuditPolicy.REQUIRED : AuditPolicy.BEST_EFFORT;
                        tasks.add(pool.submit(() -> {
                            start.await(10, TimeUnit.SECONDS);
                            for (int j = 0; j < 25; j++) {
                                handler.handle(new AuditFailure(policy, AuditFailure.Stage.WRITE, "late" + j, null));
                            }
                            return null;
                        }));
                    }
                    for (Future<?> task : tasks) {
                        task.get(10, TimeUnit.SECONDS);
                    }
                } finally {
                    pool.shutdownNow();
                    assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
                }
                assertEquals(34, rejected.get());
                assertEquals(0, capture.count("Method audit failed"));
            }
            handler.close();
            assertEquals(34, capture.count("Method audit failed"));
            List<String> messages = capture.appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertEquals(32, messages.stream().filter(message -> message.contains("source=writer")
                    && message.contains("count=1 ")).count());
            for (AuditPolicy policy : AuditPolicy.values()) {
                assertEquals(1, messages.stream().filter(message -> message.contains("policy=" + policy + " ")
                        && message.contains("source=other type=other ") && message.contains("count=100 ")).count());
            }
        }
    }

    @Test
    void shouldClaimBlockedSubmissionBeforeLateRejectionAndIgnoreStaleTask() throws Exception {
        verifyBlockedSubmission(true);
    }

    @Test
    void shouldRestoreLateRejectionBeforeCloseAndIgnoreStaleTask() throws Exception {
        verifyBlockedSubmission(false);
    }

    private void verifyBlockedSubmission(boolean closeFirst) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var submitted = new AtomicReference<Runnable>();
        try (var capture = new Capture(DefaultAuditFailureHandler.class)) {
            var handler = new DefaultAuditFailureHandler(null, task -> {
                submitted.set(task);
                entered.countDown();
                try {
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                throw new RejectedExecutionException("late rejection");
            });
            var failure = new AuditFailure(AuditFailure.Stage.WRITE, null);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<?> submitting = pool.submit(() -> handler.handle(failure));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                pool.submit(() -> {
                    for (int i = 0; i < 100; i++) {
                        handler.handle(failure);
                    }
                    if (closeFirst) {
                        handler.close();
                    }
                }).get(5, TimeUnit.SECONDS);
                assertEquals(closeFirst ? 2 : 0, capture.count("Method audit failed"));
                release.countDown();
                submitting.get(5, TimeUnit.SECONDS);
                submitted.get().run();
                assertEquals(closeFirst ? 2 : 0, capture.count("Method audit failed"));
                handler.close();
                submitted.get().run();
                handler.handle(failure);
                handler.close();
                assertEquals(closeFirst ? 2 : 1, capture.count("Method audit failed"));
                List<String> messages = capture.appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
                if (closeFirst) {
                    assertEquals(1, messages.stream().filter(message -> message.contains("count=1 ")).count());
                    assertEquals(1, messages.stream().filter(message -> message.contains("count=100 ")).count());
                } else {
                    assertEquals(1, messages.stream().filter(message -> message.contains("count=101 ")).count());
                }
            } finally {
                release.countDown();
                handler.close();
                pool.shutdownNow();
                assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void shouldEmitEverySummaryExactlyOnceWhenWorkersAndCloseCompete() throws Exception {
        try (var capture = new Capture(DefaultAuditFailureHandler.class)) {
            List<Runnable> queue = new ArrayList<>();
            var handler = new DefaultAuditFailureHandler(null, queue::add);
            for (int i = 0; i < 32; i++) {
                var failure = new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, "writer" + i, null);
                handler.handle(failure);
                handler.handle(failure);
                handler.handle(failure);
            }
            assertEquals(32, queue.size());
            var start = new CyclicBarrier(6);
            ExecutorService pool = Executors.newFixedThreadPool(6);
            try {
                List<Future<?>> workers = new ArrayList<>();
                for (int i = 0; i < 6; i++) {
                    boolean closing = i < 2;
                    workers.add(pool.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        if (closing) {
                            handler.close();
                        } else {
                            queue.forEach(Runnable::run);
                        }
                        return null;
                    }));
                }
                for (Future<?> worker : workers) {
                    worker.get(10, TimeUnit.SECONDS);
                }
            } finally {
                handler.close();
                pool.shutdownNow();
                assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            }
            assertEquals(64, capture.count("Method audit failed"));
            List<String> messages = capture.appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            for (int i = 0; i < 32; i++) {
                String source = "source=writer" + i + " ";
                for (int count = 1; count <= 2; count++) {
                    String value = "count=" + count + " ";
                    assertEquals(1, messages.stream().filter(log -> log.contains(source) && log.contains(value)).count());
                }
            }
        }
    }

    @Test
    void shouldIsolateBackendFailuresForClaimedQueuedAndRemainingSummaries() {
        Logger logger = (Logger) LoggerFactory.getLogger(DefaultAuditFailureHandler.class);
        List<String> attempts = new ArrayList<>();
        var backend = new ListAppender<ILoggingEvent>() {
            @Override
            public void doAppend(ILoggingEvent event) {
                if (!event.getMessage().startsWith("Method audit failed")) {
                    return;
                }
                attempts.add(event.getFormattedMessage());
                // 在 Logback 自身的 append 异常保护之外模拟后端失败。
                if (attempts.size() <= 3 || attempts.size() == 6) {
                    throw new IllegalStateException("backend offline");
                }
                super.doAppend(event);
            }
        };
        List<Runnable> queue = new ArrayList<>();
        var handler = new DefaultAuditFailureHandler(null, queue::add);
        backend.start();
        logger.addAppender(backend);
        try {
            for (int i = 0; i < 4; i++) {
                var failure = new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, "source" + i, null);
                handler.handle(failure);
                handler.handle(failure);
                handler.handle(failure);
            }
            assertEquals(4, queue.size());
            queue.get(0).run();
            handler.close();
            queue.forEach(Runnable::run);
            handler.close();
            assertEquals(8, attempts.size());
            assertEquals(4, backend.list.size());
            for (int i = 0; i < 4; i++) {
                String source = "source=source" + i + " ";
                for (int count = 1; count <= 2; count++) {
                    String value = "count=" + count + " ";
                    assertEquals(1, attempts.stream().filter(log -> log.contains(source) && log.contains(value)).count());
                }
            }
        } finally {
            logger.detachAppender(backend);
            backend.stop();
            handler.close();
        }
    }

    @Test
    void shouldClaimQueuedSummariesOnceOnClose() {
        try (var capture = new Capture(DefaultAuditFailureHandler.class)) {
            List<Runnable> queue = new ArrayList<>();
            var handler = new DefaultAuditFailureHandler(null, queue::add);
            try (handler) {
                var failure = new AuditFailure(AuditFailure.Stage.WRITE, new IllegalStateException());
                handler.handle(failure);
                handler.handle(failure);
                assertEquals(1, queue.size());
            }
            assertEquals(2, capture.count("Method audit failed"));
            queue.forEach(Runnable::run);
            handler.close();
            assertEquals(2, capture.count("Method audit failed"));
        }
    }

    @Test
    void shouldValidateCustomSnapshotsAtThePointOfExtraction() {
        for (String invalid : new String[] {null, "", "  ", "null", "[]", "{", "true"}) {
            for (boolean input : List.of(true, false)) {
                var snapshots = new AtomicInteger();
                AuditSnapshotter custom = fields -> input || snapshots.incrementAndGet() % 2 == 0 ? invalid : "{}";
                try (AnnotationConfigApplicationContext context = start(false, custom)) {
                    var calls = new AtomicInteger();
                    Required api = context.getBean(Required.class);
                    FrameworkException failure = assertThrows(FrameworkException.class,
                            () -> api.change(calls::incrementAndGet));
                    assertEquals("100540", failure.getErrorCode());
                    assertEquals(input ? 0 : 1, calls.get());
                    assertEquals("done", context.getBean(Ordinary.class).run());
                    assertEquals(0, context.getBean(Writer.class).calls);
                }
            }
        }
    }

    @Test
    void shouldLogOnExecutorAndDrainRemainingCountOnShutdown() throws InterruptedException {
        try (var capture = new Capture(DefaultAuditFailureHandler.class)) {
            try (AnnotationConfigApplicationContext context = start(false)) {
                Ordinary service = context.getBean(Ordinary.class);
                for (int i = 0; i < 20; i++) {
                    assertEquals("done", service.run());
                }
                assertTrue(capture.async.await(5, TimeUnit.SECONDS));
                assertEquals(20, context.getBean(Writer.class).calls);
            }
            assertEquals(2, capture.count("Method audit failed"));
            assertTrue(capture.appender.list.stream().anyMatch(event -> event.getFormattedMessage().contains("count=19 ")));
        }
    }

    private AnnotationConfigApplicationContext start(boolean broken) {
        return start(broken, null);
    }

    private AnnotationConfigApplicationContext start(boolean broken, AuditSnapshotter custom) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(ENABLED, "TRUE")));
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(AuditPrincipalResolver.class, () -> (method, type, args) -> "alice");
        if (custom != null) {
            context.registerBean(AuditSnapshotter.class, () -> custom);
        }
        if (broken) {
            context.register(BrokenDiagnostics.class);
        }
        context.register(AuditAutoConfiguration.class,
                Writer.class, Ordinary.class, Required.class);
        context.refresh();
        return context;
    }

    static class BrokenDiagnostics implements AuditFailureHandler {
        @Override
        public void handle(AuditFailure failure) {
            throw new IllegalStateException("diagnostic unavailable");
        }
    }

    static class Writer implements AuditRecorder<AuditRecord> {
        int calls;

        @Override
        public void record(AuditRecord record) {
            calls++;
            throw new IllegalStateException("storage unavailable");
        }
    }

    public static class Ordinary {
        @Audit(resourceType = "item", action = "update")
        public String run() {
            return "done";
        }
    }

    public static class Required {
        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "item", action = "change")
        public void change(Runnable mutation) {
            mutation.run();
        }

        @Audit(policy = AuditPolicy.REQUIRED, resourceType = "item", action = "update")
        public String run() {
            return "done";
        }
    }

    @RestController
    static class Endpoint {
        private final Required service;

        Endpoint(Required service) {
            this.service = service;
        }

        @GetMapping("/write")
        public String write() {
            return service.run();
        }
    }

    static class Capture implements AutoCloseable {
        private final Logger logger;
        private final CountDownLatch async = new CountDownLatch(1);
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                super.append(event);
                if (event.getThreadName().startsWith("audit-failure-")) {
                    async.countDown();
                }
            }
        };

        Capture(Class<?> type) {
            this(type.getName());
        }

        Capture(String name) {
            logger = (Logger) LoggerFactory.getLogger(name);
            appender.start();
            logger.addAppender(appender);
        }

        long count(String prefix) {
            return appender.list.stream().filter(event -> event.getMessage().startsWith(prefix)).count();
        }

        @Override
        public void close() {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
