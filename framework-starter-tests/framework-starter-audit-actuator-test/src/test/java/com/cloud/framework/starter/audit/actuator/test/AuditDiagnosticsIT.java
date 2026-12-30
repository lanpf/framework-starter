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
import com.cloud.framework.starter.web.flux.error.WebFluxExceptionHandler;
import com.cloud.framework.starter.web.mvc.error.WebMvcExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
            assertEquals(2, capture.count("Audit diagnostic failed"));
        }
    }

    @Test
    void shouldSeparateStagesSourcesErrorCodesAndInstances() {
        try (var capture = new Capture(DefaultAuditFailureHandler.class)) {
            var handler = new DefaultAuditFailureHandler(null);
            var first = new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, "a",
                    FrameworkException.illegalArgument("private-1"));
            handler.handle(first);
            handler.handle(new AuditFailure(first.policy(), first.stage(), first.source(),
                    FrameworkException.illegalArgument("private-2")));
            assertEquals(1, capture.count("Method audit failed"));
            handler.handle(new AuditFailure(first.policy(), first.stage(), first.source(), FrameworkException.illegalState()));
            handler.handle(new AuditFailure(first.policy(), first.stage(), "b", first.cause()));
            handler.handle(new AuditFailure(first.policy(), AuditFailure.Stage.AFTER_INVOKE, first.source(), first.cause()));
            handler.handle(new AuditFailure(AuditPolicy.BEST_EFFORT, first.stage(), first.source(), first.cause()));
            new DefaultAuditFailureHandler(null).handle(first);
            assertEquals(6, capture.count("Method audit failed"));
            for (var event : capture.appender.list) {
                assertFalse(event.getFormattedMessage().contains("private-"));
                assertTrue(event.getThrowableProxy() == null);
            }
        }
    }

    @Test
    void shouldKeepLoggingAndPropagatingWhenRegistryFails() {
        try (var capture = new Capture(DefaultAuditFailureHandler.class);
             var fallback = new Capture(AuditFailureFallback.class);
             var context = start(false, null, true)) {
            var attempts = new AtomicInteger();
            context.getBean(SimpleMeterRegistry.class).config().onMeterAdded(meter -> {
                attempts.incrementAndGet();
                throw new IllegalStateException("registry unavailable");
            });
            for (int i = 0; i < 3; i++) {
                assertEquals("done", context.getBean(Ordinary.class).run());
                var error = assertThrows(FrameworkException.class, context.getBean(Required.class)::run);
                assertEquals("storage unavailable", error.getCause().getMessage());
            }
            assertTrue(attempts.get() > 0);
            assertEquals(6, context.getBean(Writer.class).calls);
            assertEquals(2, capture.count("Method audit failed"));
            assertEquals(0, fallback.count("Audit diagnostic failed"));
        }
    }

    @Test
    void shouldIsolatePolicyCapacityAndCountConcurrentFailures() throws Exception {
        var meters = new SimpleMeterRegistry();
        try (var capture = new Capture(DefaultAuditFailureHandler.class)) {
            var handler = new DefaultAuditFailureHandler(meters);
            for (int i = 0; i < 40; i++) {
                handler.handle(new AuditFailure(AuditPolicy.BEST_EFFORT, AuditFailure.Stage.WRITE, "writer" + i, null));
            }
            assertEquals(32, capture.count("Method audit failed"));
            var failure = new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, "writer0",
                    FrameworkException.illegalArgument("private detail"));
            concurrently(() -> handler.handle(failure));
            assertEquals(40, meters.get("framework.audit.failures").tag("policy", "best_effort").counter().count());
            assertEquals(200, meters.get("framework.audit.failures").tag("policy", "required").counter().count());
            assertEquals(33, capture.count("Method audit failed"));
            var event = capture.appender.list.get(32);
            assertEquals("ERROR", event.getLevel().toString());
            assertTrue(event.getFormattedMessage().contains("type=100001 outcome=REPORTED"));
            assertFalse(event.getFormattedMessage().contains("private detail"));
        } finally {
            meters.close();
        }
    }

    @Test
    void shouldThrottleConcurrentFallbackByHandlerErrorWithoutSuppressingCalls() throws Exception {
        try (var capture = new Capture(AuditFailureFallback.class)) {
            var fallback = new AuditFailureFallback();
            var calls = new AtomicInteger();
            var failure = new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, "writer",
                    new IllegalStateException("private writer"));
            AuditFailureHandler broken = ignored -> {
                calls.incrementAndGet();
                throw new IllegalStateException("private handler");
            };
            concurrently(() -> fallback.report(broken, failure));
            assertEquals(200, calls.get());
            assertEquals(1, capture.count("Audit diagnostic failed"));
            fallback.report(ignored -> {
                throw new IllegalArgumentException("private handler");
            }, failure);
            assertEquals(2, capture.count("Audit diagnostic failed"));
            for (var event : capture.appender.list) {
                assertEquals("ERROR", event.getLevel().toString());
                assertTrue(event.getFormattedMessage().contains("outcome=HANDLER_FAILED"));
                assertFalse(event.getFormattedMessage().contains("private"));
            }
        }
    }

    private static void concurrently(Runnable action) throws Exception {
        var start = new CyclicBarrier(8);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                tasks.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    for (int j = 0; j < 25; j++) {
                        action.run();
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
    }

    @Test
    void shouldIsolateBrokenLogBackendWithoutRetryOrRecursion() {
        for (boolean broken : List.of(false, true)) {
            Logger logger = (Logger) LoggerFactory.getLogger(broken
                    ? AuditFailureFallback.class : DefaultAuditFailureHandler.class);
            var attempts = new AtomicInteger();
            var backend = new ListAppender<ILoggingEvent>() {
                @Override
                public void doAppend(ILoggingEvent event) {
                    attempts.incrementAndGet();
                    throw new IllegalStateException("backend offline");
                }
            };
            backend.start();
            logger.addAppender(backend);
            try (var context = start(broken, null, true)) {
                for (int i = 0; i < 2; i++) {
                    assertEquals("done", context.getBean(Ordinary.class).run());
                    var error = assertThrows(FrameworkException.class, context.getBean(Required.class)::run);
                    assertEquals("storage unavailable", error.getCause().getMessage());
                }
                assertEquals(2, attempts.get());
                assertEquals(4, context.getBean(Writer.class).calls);
                if (!broken) {
                    var meters = context.getBean(SimpleMeterRegistry.class);
                    assertEquals(2, meters.get("framework.audit.failures").tag("policy", "required").counter().count());
                    assertEquals(2, meters.get("framework.audit.failures").tag("policy", "best_effort").counter().count());
                }
            } finally {
                logger.detachAppender(backend);
                backend.stop();
            }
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
    void shouldCountWritesBeforeSamplingWithAndWithoutMetrics() {
        for (boolean enabled : List.of(true, false)) {
            try (var capture = new Capture(DefaultAuditFailureHandler.class);
                 var context = start(false, null, enabled)) {
                for (int i = 0; i < 20; i++) {
                    assertEquals("done", context.getBean(Ordinary.class).run());
                    assertThrows(FrameworkException.class, context.getBean(Required.class)::run);
                }
                assertEquals(40, context.getBean(Writer.class).calls);
                assertEquals(2, capture.count("Method audit failed"));
                assertEquals("WARN", capture.appender.list.get(0).getLevel().toString());
                assertTrue(capture.appender.list.get(0).getFormattedMessage().contains("outcome=DEGRADED"));
                if (enabled) {
                    var meters = context.getBean(SimpleMeterRegistry.class);
                    for (String policy : List.of("best_effort", "required")) {
                        assertEquals(20, meters.get("framework.audit.failures")
                                .tags("policy", policy, "stage", "write").counter().count());
                    }
                    assertTrue(meters.find("framework.audit.blocked").meters().isEmpty());
                }
            }
        }
    }

    @Test
    void shouldCountOnlyRequiredPreInvocationBlocks() {
        var calls = new AtomicInteger();
        try (var capture = new Capture(DefaultAuditFailureHandler.class);
             var context = start(false, fields -> "[]", true)) {
            for (int i = 0; i < 10; i++) {
                assertThrows(FrameworkException.class, () -> context.getBean(Required.class).change(calls::incrementAndGet));
                assertEquals("done", context.getBean(Ordinary.class).run());
            }
            assertEquals(0, calls.get());
            var meters = context.getBean(SimpleMeterRegistry.class);
            assertEquals(10, meters.get("framework.audit.blocked").tag("stage", "before_invoke").counter().count());
            assertEquals(1, capture.appender.list.stream()
                    .filter(event -> event.getFormattedMessage().contains("outcome=BLOCKED")).count());
        }
    }

    private AnnotationConfigApplicationContext start(boolean broken) {
        return start(broken, null);
    }

    private AnnotationConfigApplicationContext start(boolean broken, AuditSnapshotter custom) {
        return start(broken, custom, false);
    }

    private AnnotationConfigApplicationContext start(boolean broken, AuditSnapshotter custom, boolean metrics) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(ENABLED, "TRUE")));
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(AuditPrincipalResolver.class, () -> (method, type, args) -> "alice");
        if (metrics) {
            context.registerBean(SimpleMeterRegistry.class, () -> new SimpleMeterRegistry());
        }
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
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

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
