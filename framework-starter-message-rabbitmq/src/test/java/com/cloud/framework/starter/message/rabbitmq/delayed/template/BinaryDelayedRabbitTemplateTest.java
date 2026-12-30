package com.cloud.framework.starter.message.rabbitmq.delayed.template;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.message.rabbitmq.RabbitMessageProperties;
import com.cloud.framework.starter.message.rabbitmq.delayed.DelayedRabbitProperties;
import com.cloud.framework.starter.message.rabbitmq.reliability.RabbitPublisherConfirm;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class BinaryDelayedRabbitTemplateTest {

    @Test
    void shouldSendToBinaryEntryExchangeWithRoundedDelay() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        BinaryDelayedRabbitTemplate template = template(rabbitTemplate);
        ArgumentCaptor<MessagePostProcessor> postProcessor = ArgumentCaptor.forClass(MessagePostProcessor.class);

        template.convertAndSend(
                "orders",
                "order-1",
                payload -> Map.of("x-source", "test"),
                payload -> Duration.ofMillis(4001)
        );

        verify(rabbitTemplate).convertAndSend(
                eq("delayed.level.x.3"),
                eq("0.1.0.1.orders"),
                eq("order-1"),
                postProcessor.capture()
        );
        assertThat(postProcessor.getValue().postProcessMessage(new org.springframework.amqp.core.Message(new byte[0]))
                .getMessageProperties().getHeaders()).containsEntry("x-source", "test");
    }

    @Test
    void shouldSendZeroDelayToImmediateExchange() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        BinaryDelayedRabbitTemplate template = template(rabbitTemplate);

        template.convertAndSend("orders", "order-1", payload -> Duration.ZERO);

        verify(rabbitTemplate).convertAndSend(
                eq("delayed.immediate.x"),
                eq("orders"),
                eq("order-1"),
                any(MessagePostProcessor.class)
        );
    }

    @Test
    void shouldRejectUnknownDestinationAndExcessiveDelay() {
        BinaryDelayedRabbitTemplate template = template(mock(RabbitTemplate.class));

        assertThatThrownBy(() -> template.convertAndSend("unknown", "order-1", payload -> Duration.ZERO))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100004");
        assertThatThrownBy(() -> template.convertAndSend("orders", "order-1", payload -> Duration.ofSeconds(16)))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100001");
    }

    @Test
    void shouldRejectInvalidExtractedDelaysBeforeSending() {
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        BinaryDelayedRabbitTemplate template = template(rabbit);
        for (Duration delay : new Duration[]{null, Duration.ofNanos(-1), Duration.ofSeconds(Long.MAX_VALUE)}) {
            assertThatThrownBy(() -> template.convertAndSend("orders", "order-1", payload -> delay))
                    .isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "100001");
        }
        verifyNoInteractions(rabbit);
    }

    @Test
    void shouldRejectLateInvalidDelayBeforeOpeningBatchChannel() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        BinaryDelayedRabbitTemplate template = template(rabbitTemplate);

        assertThatThrownBy(() -> template.convertAndSendBatch(
                "orders", List.of(1, -1), seconds -> Duration.ofSeconds(seconds)))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100001");
        verifyNoInteractions(rabbitTemplate);
    }

    @Test
    void shouldPropagateLateHeaderFailureBeforeOpeningBatchChannel() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        BinaryDelayedRabbitTemplate template = template(rabbitTemplate);
        IllegalStateException failure = new IllegalStateException("header unavailable");

        assertThatThrownBy(() -> template.convertAndSendBatch("orders", List.of(1, 2), value -> {
            if (value == 2) {
                throw failure;
            }
            return Map.of();
        }, value -> Duration.ZERO)).isSameAs(failure);

        verifyNoInteractions(rabbitTemplate);
    }

    private BinaryDelayedRabbitTemplate template(RabbitTemplate rabbitTemplate) {
        DelayedRabbitProperties properties = new DelayedRabbitProperties();
        properties.setLevels(4);
        properties.setTickDuration(Duration.ofSeconds(1));
        properties.getDestinations().add("orders");
        return new BinaryDelayedRabbitTemplate(
                rabbitTemplate,
                new RabbitPublisherConfirm(new RabbitMessageProperties()),
                properties
        );
    }
}
