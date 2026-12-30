package com.cloud.framework.starter.message.rabbitmq.reliability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.cloud.framework.starter.message.rabbitmq.RabbitMessageAutoConfiguration;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.transaction.RabbitTransactionManager;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class RabbitReliabilityAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RabbitReliabilityAutoConfiguration.class))
            .withBean(ConnectionFactory.class, () -> mock(ConnectionFactory.class));

    @Test
    void shouldInjectTheOptionalMonitorIntoTheConfirmBean() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try {
            ObservationRegistry observations = ObservationRegistry.create();
            observations.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));
            contextRunner.withConfiguration(AutoConfigurations.of(RabbitMessageAutoConfiguration.class))
                    .withBean(ObservationRegistry.class, () -> observations)
                    .run(context -> {
                        context.getBean(RabbitPublisherConfirm.class).send(() -> {}, data -> {});
                        assertThat(meters.get("framework.rabbitmq.publish").timer().count()).isOne();
                    });
        } finally {
            meters.close();
        }
    }

    @Test
    void shouldPreserveNativeRabbitConfigurationWhenReliabilityModeIsMissing() {
        this.contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean("rabbitProducerReliabilityBeanPostProcessor");
            assertThat(context).doesNotHaveBean("rabbitReliabilityTemplateCustomizer");
            assertThat(context).doesNotHaveBean("rabbitConsumerTransactionBeanPostProcessor");
            assertThat(context).doesNotHaveBean(RabbitTransactionManager.class);
        });
    }

    @Test
    void shouldGroupProducerTransactionInfrastructure() {
        this.contextRunner
                .withPropertyValues("framework.rabbitmq.producer.reliability-mode=transaction")
                .run(context -> {
                    assertThat(context).hasBean("rabbitProducerReliabilityBeanPostProcessor");
                    assertThat(context).hasBean("rabbitReliabilityTemplateCustomizer");
                    assertThat(context).hasSingleBean(RabbitTransactionManager.class);
                    assertThat(context).doesNotHaveBean("rabbitConsumerTransactionBeanPostProcessor");
                });
    }

    @Test
    void shouldGroupPublisherConfirmInfrastructure() {
        this.contextRunner
                .withPropertyValues("framework.rabbitmq.producer.reliability-mode=publisher-confirm")
                .run(context -> {
                    assertThat(context).hasBean("rabbitProducerReliabilityBeanPostProcessor");
                    assertThat(context).hasBean("rabbitReliabilityTemplateCustomizer");
                    assertThat(context).doesNotHaveBean(RabbitTransactionManager.class);
                    assertThat(context).doesNotHaveBean("rabbitConsumerTransactionBeanPostProcessor");
                });
    }

    @Test
    void shouldGroupConsumerTransactionInfrastructureIndependently() {
        this.contextRunner
                .withPropertyValues("framework.rabbitmq.consumer.reliability-mode=transaction")
                .run(context -> {
                    assertThat(context).hasBean("rabbitConsumerTransactionBeanPostProcessor");
                    assertThat(context).doesNotHaveBean("rabbitProducerReliabilityBeanPostProcessor");
                    assertThat(context).doesNotHaveBean("rabbitReliabilityTemplateCustomizer");
                });
    }
}
