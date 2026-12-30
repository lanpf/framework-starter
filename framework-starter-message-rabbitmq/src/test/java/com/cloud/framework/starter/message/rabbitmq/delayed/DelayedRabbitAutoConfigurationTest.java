package com.cloud.framework.starter.message.rabbitmq.delayed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.cloud.framework.starter.message.rabbitmq.RabbitMessageProperties;
import com.cloud.framework.starter.message.rabbitmq.delayed.template.BinaryDelayedRabbitTemplate;
import com.cloud.framework.starter.message.rabbitmq.delayed.template.DelayedRabbitTemplate;
import com.cloud.framework.starter.message.rabbitmq.delayed.topology.DelayedRabbitTopologyDeclarer;
import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitAutoConfiguration;
import com.cloud.framework.starter.message.rabbitmq.reliability.RabbitPublisherConfirm;
import com.cloud.framework.starter.message.rabbitmq.topology.RabbitTopologyInitializer;
import jakarta.validation.ConstraintViolationException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Exchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.validation.annotation.Validated;

class DelayedRabbitAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DelayedRabbitAutoConfiguration.class, ValidationAutoConfiguration.class))
            .withBean(RabbitTemplate.class, TestRabbitTemplate::new)
            .withBean(AmqpAdmin.class, TestAmqpAdmin::new)
            .withBean(RabbitPublisherConfirm.class, () -> new RabbitPublisherConfirm(new RabbitMessageProperties()));

    @Test
    void shouldRejectFractionalMillisecondTickAtStartup() {
        this.contextRunner.withPropertyValues("framework.rabbitmq.delayed.tick-duration=PT0.0015S")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining(
                            "tick-duration must be a whole number of milliseconds");
                });
    }

    @Test
    void shouldConfigureDelayedRabbitCapability() {
        this.contextRunner.run(context -> {
            assertThat(context).hasSingleBean(DelayedRabbitProperties.class);
            assertThat(context).hasSingleBean(DelayedRabbitTopologyDeclarer.class);
            assertThat(context).hasSingleBean(RabbitTopologyInitializer.class);
            assertThat(context).hasSingleBean(DelayedRabbitTemplate.class);
        });
    }

    @Test
    void shouldRequireMethodValidationInfrastructureForInstantiatedSenders() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DelayedRabbitAutoConfiguration.class))
                .withBean(Validator.class, () -> mock(Validator.class))
                .withBean(DelayedRabbitTemplate.class, () -> mock(DelayedRabbitTemplate.class))
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasFieldOrPropertyWithValue("errorCode", "100003")
                        .hasMessageContaining("MethodValidationPostProcessor"));
    }

    @Test
    void shouldRejectAnUnvalidatedReplacement() {
        contextRunner.withBean(DelayedRabbitTemplate.class, () -> mock(DelayedRabbitTemplate.class))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .hasFieldOrPropertyWithValue("errorCode", "100004")
                            .hasMessageContaining("method validation proxy");
                });
    }

    @Test
    void shouldRejectAReplacementThatBypassesDefaultConstraints() {
        contextRunner.withBean(OtherGroupTemplate.class, OtherGroupTemplate::new).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                    .hasFieldOrPropertyWithValue("errorCode", "100004")
                    .hasMessageContaining("Default validation group");
        });
    }

    private interface OtherGroup {}

    @Validated(OtherGroup.class)
    static class OtherGroupTemplate extends BinaryDelayedRabbitTemplate {
        OtherGroupTemplate() {
            super(new TestRabbitTemplate(), new RabbitPublisherConfirm(new RabbitMessageProperties()),
                    new DelayedRabbitProperties());
        }
    }

    @Test
    void shouldValidateDelayedInputsBeforeRoutingOrExtraction() {
        contextRunner.run(context -> {
            DelayedRabbitTemplate template = context.getBean(DelayedRabbitTemplate.class);
            assertThatThrownBy(() -> template.convertAndSend("orders", "item", null))
                    .isInstanceOf(ConstraintViolationException.class);
            assertThatThrownBy(() -> template.convertAndSendBatch("orders", List.of(), item -> null))
                    .isInstanceOf(ConstraintViolationException.class);
            assertThatThrownBy(() -> template.convertAndSendBatch("orders", Arrays.asList("item", null),
                    item -> { throw new AssertionError("Unexpected extraction"); }))
                    .isInstanceOf(ConstraintViolationException.class).hasMessageContaining("[1]");
            assertThatThrownBy(() -> template.sendBatch("orders", Arrays.asList(new Message(new byte[0]), null),
                    Duration.ZERO))
                    .isInstanceOf(ConstraintViolationException.class).hasMessageContaining("[1]");
            assertThatThrownBy(() -> template.send("orders", new Message(new byte[0]), null))
                    .isInstanceOf(ConstraintViolationException.class);
        });
    }

    @Test
    void shouldConfigureIndependentTopologyInitializers() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ValidationAutoConfiguration.class,
                        DelayedRabbitAutoConfiguration.class,
                        PartitionedRabbitAutoConfiguration.class
                ))
                .withBean(RabbitTemplate.class, TestRabbitTemplate::new)
                .withBean(AmqpAdmin.class, TestAmqpAdmin::new)
                .withBean(
                        RabbitPublisherConfirm.class,
                        () -> new RabbitPublisherConfirm(new RabbitMessageProperties())
                )
                .run(context -> {
                    assertThat(context).hasBean("delayedRabbitTopologyInitializer");
                    assertThat(context).hasBean("partitionedRabbitTopologyInitializer");
                    assertThat(context).getBeans(RabbitTopologyInitializer.class).hasSize(2);
                });
    }

    static class TestRabbitTemplate extends RabbitTemplate {

        @Override
        public void afterPropertiesSet() {
        }
    }

    static class TestAmqpAdmin implements AmqpAdmin {

        @Override
        public void declareExchange(Exchange exchange) {
        }

        @Override
        public boolean deleteExchange(String exchangeName) {
            return false;
        }

        @Override
        public Queue declareQueue() {
            return null;
        }

        @Override
        public String declareQueue(Queue queue) {
            return null;
        }

        @Override
        public boolean deleteQueue(String queueName) {
            return false;
        }

        @Override
        public void deleteQueue(String queueName, boolean unused, boolean empty) {
        }

        @Override
        public void purgeQueue(String queueName, boolean noWait) {
        }

        @Override
        public int purgeQueue(String queueName) {
            return 0;
        }

        @Override
        public void declareBinding(Binding binding) {
        }

        @Override
        public void removeBinding(Binding binding) {
        }

        @Override
        public Properties getQueueProperties(String queueName) {
            return null;
        }

        @Override
        public QueueInformation getQueueInfo(String queueName) {
            return null;
        }
    }
}
