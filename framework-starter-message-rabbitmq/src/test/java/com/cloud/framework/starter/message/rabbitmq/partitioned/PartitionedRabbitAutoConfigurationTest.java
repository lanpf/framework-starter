package com.cloud.framework.starter.message.rabbitmq.partitioned;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.support.ConsistentHashMessageQueueSelector;
import com.cloud.framework.message.support.HashMessageQueueSelector;
import com.cloud.framework.message.support.MessageQueueSelector;
import com.cloud.framework.starter.message.rabbitmq.RabbitMessageProperties;
import com.cloud.framework.starter.message.rabbitmq.partitioned.template.PartitionedRabbitTemplate;
import com.cloud.framework.starter.message.rabbitmq.partitioned.topology.PartitionedRabbitTopologyDeclarer;
import com.cloud.framework.starter.message.rabbitmq.reliability.RabbitPublisherConfirm;
import com.cloud.framework.starter.message.rabbitmq.topology.RabbitTopologyInitializer;
import jakarta.validation.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class PartitionedRabbitAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PartitionedRabbitAutoConfiguration.class, ValidationAutoConfiguration.class));

    @Test
    void shouldUseHashSelectorByDefault() {
        this.contextRunner.run(context -> assertThat(context.getBean(MessageQueueSelector.class))
                .isInstanceOf(HashMessageQueueSelector.class));
    }

    @Test
    void shouldUseConsistentHashSelectorWhenConfigured() {
        this.contextRunner
                .withPropertyValues("framework.rabbitmq.partitioned.selector.algorithm=consistent-hash")
                .run(context -> {
                    MessageQueueSelector selector = context.getBean(MessageQueueSelector.class);

                    assertThat(selector).isInstanceOf(ConsistentHashMessageQueueSelector.class);
                    assertThat(selector.select(4, "aggregate-1")).isBetween(0, 3);
                });
    }

    @Test
    void shouldFailClearlyWhenConsistentHashDependencyIsMissing() {
        this.contextRunner
                .withClassLoader(new FilteredClassLoader("com.google.common.hash"))
                .withPropertyValues("framework.rabbitmq.partitioned.selector.algorithm=consistent-hash")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100003");
                    assertThat(context.getStartupFailure())
                            .hasRootCauseMessage(
                                    "Rabbit partitioned consistent-hash selector requires Guava "
                                            + "on the application classpath."
                            );
                });
    }

    @Test
    void shouldBackOffToCustomSelectorWithoutGuava() {
        this.contextRunner
                .withClassLoader(new FilteredClassLoader("com.google.common.hash"))
                .withUserConfiguration(CustomSelectorConfiguration.class)
                .withPropertyValues("framework.rabbitmq.partitioned.selector.algorithm=consistent-hash")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(MessageQueueSelector.class))
                            .isSameAs(context.getBean("customMessageQueueSelector"));
                });
    }

    @Test
    void shouldNotConfigureSelectorForConsistentHashPluginRouting() {
        this.contextRunner
                .withPropertyValues("framework.rabbitmq.partitioned.routing-mode=consistent-hash-plugin")
                .run(context -> assertThat(context).doesNotHaveBean(MessageQueueSelector.class));
    }

    private ApplicationContextRunner producer(RabbitMessageProperties.ProducerReliabilityMode mode) {
        var properties = new RabbitMessageProperties();
        properties.getProducer().setReliabilityMode(mode);
        return contextRunner.withBean(RabbitPublisherConfirm.class, () -> new RabbitPublisherConfirm(properties));
    }

    private static RabbitTemplate template(boolean returns) {
        ConnectionFactory factory = mock(ConnectionFactory.class);
        when(factory.isPublisherConfirms()).thenReturn(true);
        when(factory.isPublisherReturns()).thenReturn(returns);
        RabbitTemplate rabbit = new RabbitTemplate(factory);
        rabbit.setMandatory(true);
        return rabbit;
    }

    @Test
    void shouldSkipTemplatesWhenSendDependenciesAreMissing() {
        producer(null).run(context -> assertThat(context).doesNotHaveBean(PartitionedRabbitTemplate.class));
        contextRunner.withBean(RabbitTemplate.class, () -> template(true))
                .run(context -> assertThat(context).doesNotHaveBean(PartitionedRabbitTemplate.class));
    }

    private static void assertRejectedOnDemand(ApplicationContextRunner runner, String reason) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            String[] names = context.getBeanNamesForType(PartitionedRabbitTemplate.class);
            assertThat(names).hasSize(1);
            assertThat(context.getBeanFactory().containsSingleton(names[0])).isFalse();
            assertThatThrownBy(() -> context.getBean(PartitionedRabbitTemplate.class))
                    .hasStackTraceContaining(reason).rootCause()
                    .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100004");
        });
    }

    @Test
    void shouldCheckValidationOnlyWhenResolvingTheLazySender() {
        var properties = new RabbitMessageProperties();
        properties.getProducer().setReliabilityMode(RabbitMessageProperties.ProducerReliabilityMode.PUBLISHER_CONFIRM);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PartitionedRabbitAutoConfiguration.class))
                .withBean(RabbitPublisherConfirm.class, () -> new RabbitPublisherConfirm(properties))
                .withBean(RabbitTemplate.class, () -> template(true))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThatThrownBy(() -> context.getBean(PartitionedRabbitTemplate.class))
                            .rootCause().isInstanceOf(FrameworkException.class)
                            .hasFieldOrPropertyWithValue("errorCode", "100003");
                });
    }

    @Test
    void shouldRejectInvalidSelectorResultsBeforeSending() {
        for (Integer index : new Integer[]{null, -1, 2}) {
            producer(RabbitMessageProperties.ProducerReliabilityMode.PUBLISHER_CONFIRM)
                    .withPropertyValues("framework.rabbitmq.partitioned.destinations.orders=2")
                    .withBean(RabbitTemplate.class, () -> template(true))
                    .withBean(MessageQueueSelector.class, () -> (count, key) -> index)
                    .run(context -> {
                        PartitionedRabbitTemplate sender = context.getBean(PartitionedRabbitTemplate.class);
                        assertThatThrownBy(() -> sender.convertAndSend("orders", "item", item -> item))
                                .isInstanceOf(FrameworkException.class).hasFieldOrPropertyWithValue("errorCode", "100002");
                    });
        }
    }

    @Test
    void shouldRejectIncompatiblePublisherConnectionAndTransactedTemplate() {
        var runner = producer(RabbitMessageProperties.ProducerReliabilityMode.PUBLISHER_CONFIRM);
        RabbitTemplate transacted = template(true);
        transacted.setChannelTransacted(true);
        assertRejectedOnDemand(runner.withBean(RabbitTemplate.class, () -> transacted), "non-transactional");
        RabbitTemplate dedicated = template(true);
        dedicated.setUsePublisherConnection(true);
        when(dedicated.getConnectionFactory().getPublisherConnectionFactory()).thenReturn(mock(ConnectionFactory.class));
        assertRejectedOnDemand(runner.withBean(RabbitTemplate.class, () -> dedicated), "correlated confirms");
    }

    @Test
    void shouldRequireConfirmedModeOnDemandForBothRoutingStrategies() {
        for (String route : new String[]{"selector", "consistent-hash-plugin"}) {
            String setting = "framework.rabbitmq.partitioned.routing-mode=" + route;
            for (var mode : new RabbitMessageProperties.ProducerReliabilityMode[]{
                    null, RabbitMessageProperties.ProducerReliabilityMode.TRANSACTION}) {
                assertRejectedOnDemand(producer(mode).withPropertyValues(setting)
                        .withBean(RabbitTemplate.class, () -> template(true)), "publisher-confirm");
            }
            var runner = producer(RabbitMessageProperties.ProducerReliabilityMode.PUBLISHER_CONFIRM)
                    .withPropertyValues(setting);
            assertRejectedOnDemand(runner.withBean(RabbitTemplate.class, () -> template(false)), "correlated confirms");
            runner.withBean(RabbitTemplate.class, () -> template(true)).run(context -> {
                String[] names = context.getBeanNamesForType(PartitionedRabbitTemplate.class);
                assertThat(names).hasSize(1);
                assertThat(context.getBeanFactory().containsSingleton(names[0])).isFalse();
                PartitionedRabbitTemplate sender = context.getBean(PartitionedRabbitTemplate.class);
                assertThat(sender).isSameAs(context.getBean(names[0]));
                assertThatThrownBy(() -> sender.convertAndSend(" ", "item", item -> item))
                        .isInstanceOf(ConstraintViolationException.class);
            });
        }
    }

    @Test
    void shouldConfigureInitializerForCustomDeclarerWithoutAmqpAdmin() {
        this.contextRunner
                .withUserConfiguration(CustomTopologyDeclarerConfiguration.class)
                .run(context -> assertThat(context)
                        .hasBean("partitionedRabbitTopologyInitializer")
                        .hasSingleBean(RabbitTopologyInitializer.class));
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomSelectorConfiguration {

        @Bean
        MessageQueueSelector customMessageQueueSelector() {
            return (partitions, partitionArg) -> 0;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomTopologyDeclarerConfiguration {

        @Bean
        PartitionedRabbitTopologyDeclarer customPartitionedRabbitTopologyDeclarer() {
            return destination -> {
            };
        }
    }
}
