package com.cloud.framework.starter.logging.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cloud.framework.domain.DomainEvent;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.starter.domain.eventstore.NoopDomainEventStore;
import com.cloud.framework.starter.message.rabbitmq.reliability.LoggingConfirmCallback;
import com.cloud.framework.starter.message.rabbitmq.reliability.LoggingReturnsCallback;
import com.cloud.framework.starter.outbox.publisher.NoopIntegrationEventPublisher;
import com.cloud.framework.starter.webflux.error.WebFluxExceptionHandler;
import com.cloud.framework.starter.webmvc.error.WebMvcExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;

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
    void shouldOmitRabbitIdentifiersReasonsAndRoutingData() {
        assertFalse(logger.isDebugEnabled());
        LoggingConfirmCallback callback = new LoggingConfirmCallback();
        CorrelationData data = new CorrelationData(PRIVATE_VALUE);
        callback.confirm(data, true, PRIVATE_VALUE);
        assertTrue(output.list.isEmpty());
        LoggingReturnsCallback returns = new LoggingReturnsCallback();
        for (int i = 0; i < 100; i++) {
            callback.confirm(data, false, PRIVATE_VALUE);
            returns.returnedMessage(new ReturnedMessage(
                    new Message(new byte[0]), 312, PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE));
        }
        assertEquals(2, output.list.size());
        assertTrue(output.list.get(1).getFormattedMessage().contains("312"));
    }

    @Test
    void shouldLimitNoopSummariesWithoutLoggingEventFields() {
        NoopDomainEventStore store = new NoopDomainEventStore();
        NoopIntegrationEventPublisher publisher = new NoopIntegrationEventPublisher();
        DomainEvent domain = () -> Instant.EPOCH;
        IntegrationEvent event = new SampleEvent(PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE, PRIVATE_VALUE);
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

    private record SampleEvent(String getEventId, String getEventType, String getAggregateType,
            String getAggregateId) implements IntegrationEvent {
        @Override
        public Instant getOccurredAt() {
            return Instant.EPOCH;
        }
    }
}
