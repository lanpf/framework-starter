package com.cloud.framework.starter.message.rabbitmq.reliability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.message.rabbitmq.RabbitMessageProperties;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

class RabbitPublisherConfirmTest {
    @Test
    void shouldClassifyCancelledSingleAndBatchConfirmationsAsFailed() {
        RabbitPublisherConfirm confirm = new RabbitPublisherConfirm(confirmProperties());
        assertThatThrownBy(() -> confirm.sendConfirmed(data -> data.getFuture().cancel(false)))
                .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100402")
                .hasCauseInstanceOf(CancellationException.class);
        CorrelationData cancelled = new CorrelationData();
        cancelled.getFuture().cancel(false);
        RabbitTemplate template = scopedRabbitTemplate();
        assertThatThrownBy(() -> confirm.sendBatch(template, operations -> List.of(confirmed(true, null), cancelled)))
                .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100402")
                .hasRootCauseInstanceOf(CancellationException.class);
    }

    @Test
    void shouldRejectOverflowBeforeSendingEvenWithoutPropertyBinding() {
        RabbitMessageProperties properties = confirmProperties();
        properties.getProducer().setConfirmTimeout(Duration.ofMillis(Long.MAX_VALUE).plusMillis(1));
        assertThatThrownBy(() -> new RabbitPublisherConfirm(properties))
                .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100004")
                .hasMessageContaining("framework.rabbitmq.producer.confirm-timeout")
                .hasCauseInstanceOf(ArithmeticException.class);
    }

    @Test
    void shouldPreserveNativeSendingWhenReliabilityModeIsMissing() {
        RabbitMessageProperties properties = new RabbitMessageProperties();
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(properties);
        AtomicBoolean nativeSenderCalled = new AtomicBoolean();
        AtomicBoolean confirmSenderCalled = new AtomicBoolean();

        publisherConfirm.send(
                () -> nativeSenderCalled.set(true),
                correlationData -> confirmSenderCalled.set(true)
        );

        assertThat(nativeSenderCalled).isTrue();
        assertThat(confirmSenderCalled).isFalse();
    }

    @Test
    void shouldCheckBothSenderArgumentsBeforeSelectingAnExecutionPath() {
        var confirm = new RabbitPublisherConfirm(new RabbitMessageProperties());
        assertThatThrownBy(() -> confirm.send(() -> { throw new AssertionError("Unexpected send"); }, null))
                .hasFieldOrPropertyWithValue("errorCode", "100001");
        assertThatThrownBy(() -> confirm.send(null, data -> {}))
                .hasFieldOrPropertyWithValue("errorCode", "100001");
    }

    @Test
    void shouldWaitForPublisherAck() {
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(confirmProperties());

        publisherConfirm.send(
                () -> {
                },
                correlationData -> correlationData.getFuture()
                        .complete(new CorrelationData.Confirm(true, null))
        );
    }

    @Test
    void shouldRejectPublisherNack() {
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(confirmProperties());

        assertThatThrownBy(() -> publisherConfirm.send(
                () -> {
                },
                correlationData -> correlationData.getFuture()
                        .complete(new CorrelationData.Confirm(false, "private broker reason"))
        )).isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100402")
                .hasMessageContaining("nack").hasMessageNotContaining("private broker reason");
    }

    @Test
    void shouldRejectReturnedMessage() {
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(confirmProperties());

        assertThatThrownBy(() -> publisherConfirm.send(
                () -> {
                },
                correlationData -> {
                    correlationData.setReturned(new ReturnedMessage(
                            new Message(new byte[0], new MessageProperties()),
                            312,
                            "NO_ROUTE",
                            "exchange",
                            "routing-key"
                    ));
                    correlationData.getFuture().complete(new CorrelationData.Confirm(true, null));
                }
        )).isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100403")
                .hasMessageContaining("replyCode=312").hasMessageNotContaining("NO_ROUTE");
    }

    @Test
    void shouldRejectPublisherConfirmTimeout() {
        RabbitMessageProperties properties = confirmProperties();
        properties.getProducer().setConfirmTimeout(Duration.ofMillis(1));
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(properties);

        assertThatThrownBy(() -> publisherConfirm.send(
                () -> {
                },
                correlationData -> {
                }
        )).isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100401")
                .hasMessageContaining("timed out");
    }

    @Test
    void shouldPreserveInterruptWhenConfirmedSendCannotFinish() {
        var confirm = new RabbitPublisherConfirm(confirmProperties());
        try {
            assertThatThrownBy(() -> confirm.sendConfirmed(data -> Thread.currentThread().interrupt()))
                    .hasFieldOrPropertyWithValue("errorCode", "100400");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void shouldWaitForAllBatchPublisherAcks() {
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(confirmProperties());
        RabbitTemplate rabbitTemplate = scopedRabbitTemplate();

        publisherConfirm.sendBatch(rabbitTemplate, operations -> {
            CorrelationData first = confirmed(true, null);
            CorrelationData second = confirmed(true, null);
            return List.of(first, second);
        });
    }

    @Test
    void shouldRejectBatchWhenReliabilityModeIsMissingBeforeOpeningChannelScope() {
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(new RabbitMessageProperties());
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);

        assertThatThrownBy(() -> publisherConfirm.sendBatch(rabbitTemplate, operations -> List.of()))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100004")
                .hasMessageContaining("requires publisher-confirm");
        verifyNoInteractions(rabbitTemplate);
    }

    @Test
    void shouldRejectBatchWhenAnyPublisherConfirmIsNack() {
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(confirmProperties());
        RabbitTemplate rabbitTemplate = scopedRabbitTemplate();

        assertThatThrownBy(() -> publisherConfirm.sendBatch(
                rabbitTemplate,
                operations -> List.of(confirmed(true, null), confirmed(false, "private broker reason"))
        )).isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100402")
                .hasMessageContaining("nack").hasMessageNotContaining("private broker reason");
    }

    @Test
    void shouldRejectMissingBatchConfirmationsAsInvalidState() {
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(confirmProperties());
        RabbitTemplate rabbitTemplate = scopedRabbitTemplate();

        assertThatThrownBy(() -> publisherConfirm.sendBatch(rabbitTemplate, operations -> List.of()))
                .hasFieldOrPropertyWithValue("errorCode", "100002");
        assertThatThrownBy(() -> publisherConfirm.sendBatch(rabbitTemplate,
                operations -> java.util.Collections.singletonList(null)))
                .hasFieldOrPropertyWithValue("errorCode", "100002");
        assertThatThrownBy(() -> publisherConfirm.sendBatch(rabbitTemplate, operations -> null))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100002");
    }

    @Test
    void shouldPropagateExceptionsThrownByTheBatchSender() {
        RabbitPublisherConfirm publisherConfirm = new RabbitPublisherConfirm(confirmProperties());
        RabbitTemplate rabbitTemplate = scopedRabbitTemplate();
        IllegalStateException failure = new IllegalStateException("sender failed");

        assertThatThrownBy(() -> publisherConfirm.sendBatch(rabbitTemplate, operations -> {
            throw failure;
        })).isSameAs(failure);
    }

    @Test
    void shouldFailClosedOnBatchTimeoutAndPreserveInterruptStatus() {
        RabbitMessageProperties properties = confirmProperties();
        properties.getProducer().setConfirmTimeout(Duration.ofMillis(5));
        RabbitPublisherConfirm confirm = new RabbitPublisherConfirm(properties);
        RabbitTemplate template = scopedRabbitTemplate();
        assertThatThrownBy(() -> confirm.sendBatch(template, operations -> List.of(new CorrelationData())))
                .hasFieldOrPropertyWithValue("errorCode", "100401");
        try {
            assertThatThrownBy(() -> confirm.sendBatch(template, operations -> {
                Thread.currentThread().interrupt();
                return List.of(new CorrelationData());
            })).hasFieldOrPropertyWithValue("errorCode", "100400");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private RabbitTemplate scopedRabbitTemplate() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        RabbitOperations operations = mock(RabbitOperations.class);
        when(rabbitTemplate.invoke(any())).thenAnswer(invocation -> {
            RabbitOperations.OperationsCallback<?> callback = invocation.getArgument(0);
            return callback.doInRabbit(operations);
        });
        return rabbitTemplate;
    }

    private CorrelationData confirmed(boolean ack, String reason) {
        CorrelationData correlationData = new CorrelationData();
        correlationData.getFuture().complete(new CorrelationData.Confirm(ack, reason));
        return correlationData;
    }

    private RabbitMessageProperties confirmProperties() {
        RabbitMessageProperties properties = new RabbitMessageProperties();
        properties.getProducer().setReliabilityMode(
                RabbitMessageProperties.ProducerReliabilityMode.PUBLISHER_CONFIRM
        );
        return properties;
    }
}
