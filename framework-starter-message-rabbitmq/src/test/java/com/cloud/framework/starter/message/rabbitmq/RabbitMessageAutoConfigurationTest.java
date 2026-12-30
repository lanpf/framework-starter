package com.cloud.framework.starter.message.rabbitmq;

import com.cloud.framework.starter.message.rabbitmq.delayed.DelayedRabbitAutoConfiguration;
import com.cloud.framework.starter.message.rabbitmq.delayed.DelayedRabbitProperties;
import com.cloud.framework.starter.message.rabbitmq.reliability.RabbitPublisherConfirm;
import com.cloud.framework.starter.message.rabbitmq.reliability.RabbitReliabilityAutoConfiguration;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListenerConfigurer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistrar;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.messaging.converter.SimpleMessageConverter;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class RabbitMessageAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RabbitMessageAutoConfiguration.class));

    @Test
    void shouldPublishWithoutMicrometerCore() {
        this.contextRunner.withClassLoader(new FilteredClassLoader("io.micrometer.core"))
                .withConfiguration(AutoConfigurations.of(RabbitReliabilityAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean("rabbitMonitor");
                    StringBuilder sent = new StringBuilder();
                    context.getBean(RabbitPublisherConfirm.class).send(() -> sent.append("sent"), data -> {});
                    assertThat(sent.toString()).isEqualTo("sent");
                });
    }

    @Test
    void shouldConvertPayloadWithoutDefaultSpringMessageConverter() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean("defaultMessageConverter");
            assertThat(invoke(context.getBean(RabbitListenerConfigurer.class))).isEqualTo(42);
        });
    }

    @Test
    void shouldUseTheUniqueConversionServiceForFallbackConversion() {
        contextRunner.withBean(DefaultConversionService.class, () -> {
            var service = new DefaultConversionService();
            service.addConverter(String.class, Integer.class, value -> Integer.parseInt(value) + 1);
            return service;
        }).run(context -> assertThat(invoke(context.getBean(RabbitListenerConfigurer.class))).isEqualTo(43));
    }

    @Test
    void shouldPreferNamedSpringMessageConverter() {
        contextRunner.withBean("defaultMessageConverter", SimpleMessageConverter.class,
                () -> new SimpleMessageConverter() {
                    @Override
                    public Object fromMessage(org.springframework.messaging.Message<?> message, Class<?> targetClass) {
                        return 81;
                    }
                }).run(context -> assertThat(invoke(context.getBean(RabbitListenerConfigurer.class))).isEqualTo(81));
    }

    private Object invoke(RabbitListenerConfigurer configurer) throws Exception {
        var registrar = new RabbitListenerEndpointRegistrar();
        configurer.configureRabbitListeners(registrar);
        return registrar.getMessageHandlerMethodFactory()
                .createInvocableHandlerMethod(this, getClass().getMethod("receive", Integer.class))
                .invoke(new GenericMessage<>("42"));
    }

    public Integer receive(Integer value) {
        return value;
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
    void shouldCheckConfirmTimeoutAtTheMillisecondConversionBoundary() {
        String property = "framework.rabbitmq.producer.confirm-timeout=";
        Duration limit = Duration.ofMillis(Long.MAX_VALUE).plusNanos(999_999);
        contextRunner.withPropertyValues(property + limit).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(RabbitMessageProperties.class).getProducer().getConfirmTimeout()).isEqualTo(limit);
        });
        contextRunner.withPropertyValues(property + limit.plusNanos(1)).run(context ->
                assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class)
                        .hasStackTraceContaining("producer.confirmTimeout")
                        .hasStackTraceContaining("must fit in milliseconds"));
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
        contextRunner.run(context -> {
            MessageConverter converter = context.getBean(MessageConverter.class);
            Message message = converter.toMessage(Map.of("eventId", "event-1"), new MessageProperties());
            assertThat(message.getMessageProperties().getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
        });
    }
}
