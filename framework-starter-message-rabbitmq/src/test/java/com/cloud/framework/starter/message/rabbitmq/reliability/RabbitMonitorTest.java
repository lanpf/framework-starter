package com.cloud.framework.starter.message.rabbitmq.reliability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class RabbitMonitorTest {
    @Test
    void shouldRecordPublisherOutcomesWithoutQueueInfrastructureOrClock() {
        new ApplicationContextRunner().withUserConfiguration(RabbitMetricsConfiguration.class)
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(RabbitMonitor.class)
                            .hasBean("rabbitObservationCustomizer");
                    RabbitMonitor monitor = context.getBean(RabbitMonitor.class);
                    SimpleMeterRegistry meters = context.getBean(SimpleMeterRegistry.class);
                    for (String outcome : new String[]{"ack", "nack", "returned"}) {
                        monitor.count(outcome);
                        assertThat(meters.get("framework.rabbitmq.publisher").tag("outcome", outcome)
                                .counter().count()).isOne();
                    }
                    assertThat(meters.getMeters()).hasSize(3);
                });
    }

    @Test
    void shouldAllowPublisherCallbacksWithoutMeterRegistry() {
        new ApplicationContextRunner().withUserConfiguration(RabbitMetricsConfiguration.class)
                .run(context -> context.getBean(RabbitMonitor.class).count("ack"));
    }
}
