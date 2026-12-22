package com.cloud.framework.starter.message.rabbitmq;

import com.cloud.framework.starter.message.rabbitmq.delayed.DelayedRabbitAutoConfiguration;
import com.cloud.framework.starter.message.rabbitmq.delayed.DelayedRabbitProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class RabbitMessageAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RabbitMessageAutoConfiguration.class));

    @Test
    void shouldStartWithoutDefaultSpringMessageConverter() {
        this.contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasBean("customRabbitListenerConfigurer");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"producer.confirm-timeout", "delayed.tick-duration"})
    void shouldRejectDurationsBelowOneMillisecondDuringBinding(String property) {
        for (String value : new String[]{"-1ms", "0ms", "999999ns"}) {
            this.contextRunner
                    .withConfiguration(AutoConfigurations.of(DelayedRabbitAutoConfiguration.class))
                    .withPropertyValues("framework.rabbitmq." + property + "=" + value)
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class)
                                .hasStackTraceContaining("must be at least one millisecond");
                    });
        }
    }

    @Test
    void shouldBindOneMillisecondAtBothLowerBounds() {
        this.contextRunner
                .withConfiguration(AutoConfigurations.of(DelayedRabbitAutoConfiguration.class))
                .withPropertyValues("framework.rabbitmq.producer.confirm-timeout=1ms",
                        "framework.rabbitmq.delayed.tick-duration=1ms")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(RabbitMessageProperties.class).getProducer().getConfirmTimeout())
                            .isEqualTo(Duration.ofMillis(1));
                    assertThat(context.getBean(DelayedRabbitProperties.class).getTickDuration())
                            .isEqualTo(Duration.ofMillis(1));
                });
    }

    @Test
    void shouldSetJsonContentTypeWhenConvertingPayload() {
        MessageConverter converter = new RabbitMessageAutoConfiguration().rabbitMessageConverter(
                new StaticListableBeanFactory().getBeanProvider(ObjectMapper.class)
        );

        Message message = converter.toMessage(Map.of("eventId", "event-1"), new MessageProperties());

        assertThat(message.getMessageProperties().getContentType())
                .isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
    }
}
