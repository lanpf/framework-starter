package com.cloud.framework.starter.logging.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cloud.framework.core.response.Result;
import com.cloud.framework.domain.DomainEvent;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.starter.domain.eventstore.NoopDomainEventStore;
import com.cloud.framework.starter.message.rabbitmq.reliability.LoggingConfirmCallback;
import com.cloud.framework.starter.message.rabbitmq.reliability.LoggingReturnsCallback;
import com.cloud.framework.starter.outbox.publisher.NoopIntegrationEventPublisher;
import com.cloud.framework.starter.web.flux.error.WebFluxExceptionHandler;
import com.cloud.framework.starter.web.mvc.error.WebMvcExceptionHandler;
import io.netty.channel.EventLoop;
import io.netty.channel.nio.NioEventLoopGroup;
import jakarta.validation.ConstraintViolationException;
import java.lang.invoke.MethodHandles;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.http.ResponseEntity;

class StarterLoggingIT {
    private static final String PRIVATE_VALUE = "private-test-marker";
    private final Logger logger = (Logger) LoggerFactory.getLogger("com.cloud.framework.starter");
    private final ListAppender<ILoggingEvent> output = new ListAppender<>();

    @BeforeEach
    void capture() {
        output.start();
        logger.addAppender(output);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(output);
        output.stop();
        for (ILoggingEvent event : output.list) {
            assertFalse(event.getFormattedMessage().contains(PRIVATE_VALUE));
            assertFalse(event.getMDCPropertyMap().containsValue(PRIVATE_VALUE));
            assertNull(event.getThrowableProxy());
        }
    }

    @Test
    void shouldKeepControllerDiagnosticsAndCausesOutOfLogs() {
        FrameworkException failure = new FrameworkException(FrameworkError.ILLEGAL_STATE, PRIVATE_VALUE,
                new IllegalArgumentException(PRIVATE_VALUE));
        WebMvcExceptionHandler mvc = new WebMvcExceptionHandler();
        WebFluxExceptionHandler flux = new WebFluxExceptionHandler();
        mvc.failure(failure);
        flux.failure(failure);
        mvc.failure(new IllegalStateException(PRIVATE_VALUE));
        flux.failure(new IllegalStateException(PRIVATE_VALUE));
        assertEquals(List.of(Level.WARN, Level.WARN, Level.ERROR, Level.ERROR),
                output.list.stream().map(ILoggingEvent::getLevel).toList());
        assertTrue(output.list.get(0).getFormattedMessage().contains(failure.getErrorCode()));
    }

    @Test
    void shouldSampleUnattributedViolationsWithoutDisclosingRejectedValues() {
        WebMvcExceptionHandler mvc = new WebMvcExceptionHandler();
        WebFluxExceptionHandler flux = new WebFluxExceptionHandler();
        for (int i = 0; i < 2; i++) {
            var violation = new ConstraintViolationException(PRIVATE_VALUE + i, Set.of());
            for (var response : List.of(mvc.validationFailure(violation), flux.validationFailure(violation))) {
                assertEquals(500, response.getStatusCode().value());
                assertEquals(FrameworkError.INTERNAL_ERROR.errorCode(), response.getBody().code());
                assertEquals(FrameworkError.INTERNAL_ERROR.errorMessage(), response.getBody().message());
                assertNull(response.getBody().data());
            }
        }
        assertEquals(List.of(Level.ERROR, Level.ERROR), output.list.stream().map(ILoggingEvent::getLevel).toList());
        assertTrue(output.list.stream().allMatch(event ->
                event.getFormattedMessage().endsWith("code=100000 type=jakarta.validation.ConstraintViolationException")));
    }

    @Test
    void shouldSampleConcurrentFailuresPerHandlerCodeAndExceptionType() throws Exception {
        verifySampling(new WebMvcExceptionHandler()::failure);
        verifySampling(new WebFluxExceptionHandler()::failure);
    }

    private void verifySampling(Function<Exception, ResponseEntity<Result<Void>>> handle) throws Exception {
        int before = output.list.size();
        int workers = 12;
        var start = new CyclicBarrier(workers);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                tasks.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    verifyArgumentFailure(handle);
                    verifyUnexpected(handle);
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
        assertEquals(before + 2, output.list.size());
        for (int i = 0; i < 2; i++) {
            verifyResponse(handle, new IllegalStateException(PRIVATE_VALUE + i), "100000", "FRAMEWORK: Internal error");
            verifyResponse(handle, new IllegalArgumentException(PRIVATE_VALUE + i), "100000", "FRAMEWORK: Internal error");
            verifyResponse(handle, new FrameworkException(FrameworkError.ILLEGAL_STATE),
                    "100002", "FRAMEWORK: Illegal state");
            verifyResponse(handle, new FrameworkException(FrameworkError.ILLEGAL_ARGUMENT) { },
                    "100001", "FRAMEWORK: Illegal argument");
        }
        var events = output.list.subList(before, output.list.size());
        assertEquals(5, events.size());
        assertEquals(3, events.stream().filter(event -> event.getLevel() == Level.WARN).count());
        assertEquals(List.of("Unhandled controller failure. code=100000 type=java.lang.IllegalStateException",
                        "Unhandled controller failure. code=100000 type=java.lang.IllegalArgumentException"),
                events.stream().filter(event -> event.getLevel() == Level.ERROR)
                        .map(ILoggingEvent::getFormattedMessage).toList());
    }

    @Test
    void shouldShareOneSamplePerLevelAcrossWebFluxEventLoopsAndKeepTranslatingResponses() throws Exception {
        var handler = new WebFluxExceptionHandler();
        runOnEventLoops(worker -> {
            for (int request = 0; request < 64; request++) {
                verifyArgumentFailure(handler::failure);
                verifyUnexpected(handler::failure);
            }
        });
        assertEquals(2, output.list.size());
        assertEquals(1, output.list.stream().filter(event -> event.getLevel() == Level.WARN
                && event.getFormattedMessage().contains("code=100001")).count());
        assertEquals(1, output.list.stream().filter(event -> event.getLevel() == Level.ERROR
                && event.getFormattedMessage().contains("code=100000")).count());
    }

    @Test
    void shouldKeepAllAvailableWebFluxSamplesUnderConcurrentLoad() throws Exception {
        verifyConcurrentCapacity(new WebFluxExceptionHandler()::failure);
    }

    private void verifyConcurrentCapacity(Function<Exception, ResponseEntity<Result<Void>>> handle) throws Exception {
        int before = output.list.size();
        runOnEventLoops(worker -> {
            for (int i = 0; i < 16; i++) {
                int key = 64 + worker * 16 + i;
                verifyResponse(handle, new SampleFailure(key), Integer.toString(900000 + key), "FRAMEWORK: Illegal argument");
            }
        });
        assertEquals(before + 64, output.list.size());
        assertEquals(64, output.list.subList(before, before + 64).stream()
                .map(ILoggingEvent::getFormattedMessage).distinct().count());
        runOnEventLoops(worker -> {
            for (int i = 0; i < 256; i++) {
                int key = 128 + worker * 256 + i;
                verifyResponse(handle, new SampleFailure(key), Integer.toString(900000 + key), "FRAMEWORK: Illegal argument");
            }
        });
        assertEquals(before + 64, output.list.size());
    }

    private static void runOnEventLoops(IntConsumer operation) throws Exception {
        int workers = 4;
        var loops = new NioEventLoopGroup(workers);
        var start = new CompletableFuture<Void>();
        try {
            List<CompletableFuture<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                int worker = i;
                EventLoop loop = loops.next();
                tasks.add(start.thenRunAsync(() -> {
                    assertTrue(loop.inEventLoop());
                    operation.accept(worker);
                }, loop));
            }
            start.complete(null);
            CompletableFuture.allOf(tasks.toArray(CompletableFuture<?>[]::new)).get(10, TimeUnit.SECONDS);
        } finally {
            assertTrue(loops.shutdownGracefully(0, 5, TimeUnit.SECONDS).await(10, TimeUnit.SECONDS));
        }
    }

    private static void verifyArgumentFailure(Function<Exception, ResponseEntity<Result<Void>>> handle) {
        verifyResponse(handle, FrameworkException.illegalArgument(PRIVATE_VALUE),
                "100001", "FRAMEWORK: Illegal argument");
    }

    private static void verifyUnexpected(Function<Exception, ResponseEntity<Result<Void>>> handle) {
        verifyResponse(handle, new IllegalStateException(PRIVATE_VALUE, new RuntimeException(PRIVATE_VALUE)),
                "100000", "FRAMEWORK: Internal error");
    }

    @Test
    void shouldKeepResponsesAndConsumePermitsWhenBackendFails() {
        var attempts = new ArrayList<Level>();
        var backend = new ListAppender<ILoggingEvent>() {
            @Override
            public void doAppend(ILoggingEvent event) {
                attempts.add(event.getLevel());
                throw new IllegalStateException(PRIVATE_VALUE);
            }
        };
        backend.start();
        logger.addAppender(backend);
        try {
            var mvc = new WebMvcExceptionHandler();
            var flux = new WebFluxExceptionHandler();
            for (int i = 0; i < 2; i++) {
                verifyArgumentFailure(mvc::failure);
                verifyUnexpected(mvc::failure);
                verifyArgumentFailure(flux::failure);
                verifyUnexpected(flux::failure);
            }
            assertEquals(List.of(Level.WARN, Level.ERROR, Level.WARN, Level.ERROR), attempts);
            assertEquals(4, output.list.size());
        } finally {
            logger.detachAppender(backend);
            backend.stop();
        }
    }

    @Test
    void shouldPropagateBackendErrors() {
        var backend = new ListAppender<ILoggingEvent>() {
            @Override
            public void doAppend(ILoggingEvent event) {
                throw new LinkageError();
            }
        };
        backend.start();
        logger.addAppender(backend);
        try {
            var mvc = new WebMvcExceptionHandler();
            var flux = new WebFluxExceptionHandler();
            assertThrows(LinkageError.class, () -> verifyArgumentFailure(mvc::failure));
            assertThrows(LinkageError.class, () -> verifyUnexpected(mvc::failure));
            assertThrows(LinkageError.class, () -> verifyArgumentFailure(flux::failure));
            assertThrows(LinkageError.class, () -> verifyUnexpected(flux::failure));
        } finally {
            logger.detachAppender(backend);
            backend.stop();
        }
    }

    @Test
    void shouldReserveWarningCapacityWhenErrorsAreFull() throws Exception {
        var mvc = new WebMvcExceptionHandler();
        var flux = new WebFluxExceptionHandler();
        // 复用测试类字节生成 65 个不同的异常类型，直接覆盖生产容量。
        try (var input = SampleUnexpected.class.getResourceAsStream("StarterLoggingIT$SampleUnexpected.class")) {
            byte[] bytes = input.readAllBytes();
            for (int i = 0; i < 65; i++) {
                var type = MethodHandles.lookup().defineHiddenClass(bytes, true).lookupClass();
                var failure = (Exception) type.getDeclaredConstructor().newInstance();
                verifyResponse(mvc::failure, failure, "100000", "FRAMEWORK: Internal error");
                verifyResponse(flux::failure, failure, "100000", "FRAMEWORK: Internal error");
                assertEquals(2 * Math.min(i + 1, 64), output.list.size());
            }
        }
        assertTrue(output.list.stream().allMatch(event -> event.getLevel() == Level.ERROR));
        verifyArgumentFailure(mvc::failure);
        verifyArgumentFailure(flux::failure);
        assertEquals(List.of(Level.WARN, Level.WARN), output.list.stream().skip(128)
                .map(ILoggingEvent::getLevel).toList());
    }

    static final class SampleUnexpected extends RuntimeException {
    }

    @Test
    void shouldKeepActiveSamplesAndTranslateEveryFailureWhenFull() throws Exception {
        var mvc = new WebMvcExceptionHandler();
        var flux = new WebFluxExceptionHandler();
        verifyCapacity(mvc::failure);
        verifyCapacity(flux::failure);
        verifyErrorSample(mvc::failure);
        verifyErrorSample(flux::failure);
        if (Boolean.getBoolean("test.web.sampling.realTime")) {
            verifyRealWindow(mvc::failure, flux::failure);
        }
    }

    // 所有生产窗口共用一次真实时间等待。
    private void verifyRealWindow(Function<Exception, ResponseEntity<Result<Void>>> mvc,
                                  Function<Exception, ResponseEntity<Result<Void>>> flux) throws Exception {
        var store = new NoopDomainEventStore();
        var publisher = new NoopIntegrationEventPublisher();
        var confirm = new LoggingConfirmCallback();
        var returns = new LoggingReturnsCallback();
        DomainEvent domain = () -> Instant.EPOCH;
        IntegrationEvent<String> event = new SampleEvent(PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE);
        store.appendAll(List.of(domain));
        publisher.publish(event);
        confirm.confirm(null, false, PRIVATE_VALUE);
        returns.returnedMessage(returned(312));
        runOnEventLoops(worker -> {
            store.appendAll(List.of(domain, domain));
            publisher.publishAll(List.of(event, event, event));
            confirm.confirm(null, false, PRIVATE_VALUE);
            returns.returnedMessage(returned(312));
        });
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            timer.schedule(() -> {
                int offset = output.list.size();
                store.appendAll(List.of(domain));
                publisher.publish(event);
                confirm.confirm(null, false, PRIVATE_VALUE);
                returns.returnedMessage(returned(313));
                assertEquals(offset + 4, output.list.size());
                assertTrue(output.list.get(offset).getFormattedMessage().contains("ignored count=9 windowMs="));
                assertTrue(output.list.get(offset + 1).getFormattedMessage().contains("ignored count=13 windowMs="));
                assertTrue(output.list.get(offset + 2).getFormattedMessage().contains("nack replyCode=0 count=5 "));
                assertTrue(output.list.get(offset + 3).getFormattedMessage().contains("returned replyCode=313 count=5 "));
                verifyErrorSample(mvc);
                verifyErrorSample(flux);
                verifyRecoveredCapacity(mvc);
                verifyConcurrentCapacity(flux);
                return null;
            }, 60, TimeUnit.SECONDS).get(90, TimeUnit.SECONDS);
        } finally {
            timer.shutdownNow();
            assertTrue(timer.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private void verifyErrorSample(Function<Exception, ResponseEntity<Result<Void>>> handle) {
        int before = output.list.size();
        verifyUnexpected(handle);
        verifyUnexpected(handle);
        assertEquals(before + 1, output.list.size());
        assertEquals(Level.ERROR, output.list.get(before).getLevel());
    }

    private void verifyRecoveredCapacity(Function<Exception, ResponseEntity<Result<Void>>> handle) {
        int before = output.list.size();
        for (int i = 0; i < 2; i++) {
            verifyResponse(handle, new SampleFailure(64), "900064", "FRAMEWORK: Illegal argument");
            verifyResponse(handle, new SampleFailure(0), "900000", "FRAMEWORK: Illegal argument");
            assertEquals(before + 2, output.list.size());
        }
    }

    private void verifyCapacity(Function<Exception, ResponseEntity<Result<Void>>> handle) {
        int before = output.list.size();
        for (int i = 0; i < 65; i++) {
            verifyResponse(handle, new SampleFailure(i), Integer.toString(900000 + i), "FRAMEWORK: Illegal argument");
            assertEquals(before + Math.min(i + 1, 64), output.list.size());
        }
        verifyResponse(handle, new SampleFailure(0), "900000", "FRAMEWORK: Illegal argument");
        assertEquals(before + 64, output.list.size());
    }

    private static void verifyResponse(Function<Exception, ResponseEntity<Result<Void>>> handle,
                                       Exception failure, String code, String message) {
        ResponseEntity<Result<Void>> response = handle.apply(failure);
        assertEquals(500, response.getStatusCode().value());
        assertEquals(new Result<Void>(code, message, null), response.getBody());
    }

    private static final class SampleFailure extends FrameworkException {
        private final String code;

        private SampleFailure(int index) {
            super(FrameworkError.ILLEGAL_ARGUMENT, PRIVATE_VALUE);
            code = Integer.toString(900000 + index);
        }

        @Override
        public String getErrorCode() {
            return code;
        }
    }

    @Test
    void shouldOmitRabbitIdentifiersReasonsAndRoutingData() {
        assertFalse(logger.isDebugEnabled());
        LoggingConfirmCallback callback = new LoggingConfirmCallback();
        CorrelationData data = new CorrelationData(PRIVATE_VALUE);
        callback.confirm(data, true, PRIVATE_VALUE);
        assertTrue(output.list.isEmpty());
        LoggingReturnsCallback returns = new LoggingReturnsCallback();
        for (int i = 0; i < 100; i++) {
            callback.confirm(data, false, PRIVATE_VALUE);
            returns.returnedMessage(returned(312));
        }
        assertEquals(2, output.list.size());
        assertTrue(output.list.get(1).getFormattedMessage().contains("312"));
    }

    @Test
    void shouldLimitNoopSummariesWithoutLoggingEventFields() {
        NoopDomainEventStore store = new NoopDomainEventStore();
        NoopIntegrationEventPublisher publisher = new NoopIntegrationEventPublisher();
        DomainEvent domain = () -> Instant.EPOCH;
        IntegrationEvent<String> event = new SampleEvent(PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE);
        store.appendAll(List.of(domain, domain));
        publisher.publishAll(List.of(event, event));
        for (int index = 0; index < 100; index++) {
            store.appendAll(List.of(domain));
            publisher.publish(event);
        }
        assertEquals(2, output.list.size());
        for (ILoggingEvent entry : output.list) {
            assertTrue(entry.getFormattedMessage().contains("outcome=ignored count=2 windowMs="));
        }
    }

    private static ReturnedMessage returned(int code) {
        return new ReturnedMessage(new Message(new byte[0]), code, PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE);
    }

    @Test
    void shouldContinueCountingWhileFirstLogIsBlocked() throws Exception {
        var store = new NoopDomainEventStore();
        var publisher = new NoopIntegrationEventPublisher();
        var confirm = new LoggingConfirmCallback();
        var returns = new LoggingReturnsCallback();
        DomainEvent domain = () -> Instant.EPOCH;
        IntegrationEvent<String> event = new SampleEvent(PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE);
        verifyBlockedLog(() -> store.appendAll(List.of(domain)));
        verifyBlockedLog(() -> publisher.publish(event));
        verifyBlockedLog(() -> confirm.confirm(null, false, PRIVATE_VALUE));
        verifyBlockedLog(() -> returns.returnedMessage(returned(312)));
        assertEquals(4, output.list.size());
    }

    private void verifyBlockedLog(Runnable operation) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blocker = new ListAppender<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                entered.countDown();
                try {
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        blocker.start();
        logger.addAppender(blocker);
        try {
            Future<?> first = pool.submit(operation);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            pool.submit(operation).get(5, TimeUnit.SECONDS);
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            logger.detachAppender(blocker);
            blocker.stop();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private record SampleEvent(String eventId, String eventType, String aggregateType,
            String aggregateId) implements IntegrationEvent<String> {
        @Override
        public String payload() {
            return PRIVATE_VALUE;
        }

        @Override
        public Instant occurredAt() {
            return Instant.EPOCH;
        }
    }
}
