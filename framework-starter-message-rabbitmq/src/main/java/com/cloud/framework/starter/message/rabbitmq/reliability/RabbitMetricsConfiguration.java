package com.cloud.framework.starter.message.rabbitmq.reliability;

import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.starter.message.rabbitmq.partitioned.PartitionedRabbitTopologyRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.amqp.RabbitTemplateCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass({MeterRegistry.class, ObservationRegistry.class})
class RabbitMetricsConfiguration {
    @Bean
    RabbitMonitor rabbitMonitor(ObjectProvider<MeterRegistry> meters, ObjectProvider<ObservationRegistry> observations,
                                ObjectProvider<AmqpAdmin> admins, ObjectProvider<PartitionedRabbitTopologyRegistry> topologies,
                                ObjectProvider<Clock> clocks,
                                @Value("${framework.rabbitmq.metrics.sample-max-age-millis:180000}") long maxAge) {
        return new RabbitMonitor(meters, observations, admins, topologies,
                clocks.getIfUnique(Clock::systemUTC), Duration.ofMillis(Require.positive(maxAge, "Rabbit sample age must be positive.")));
    }

    @Bean
    @ConditionalOnProperty(prefix = "framework.rabbitmq.metrics", name = "sampling-enabled", havingValue = "true")
    DisposableBean rabbitQueueSampling(RabbitMonitor monitor, TaskScheduler scheduler, MeterRegistry meters,
            @Value("${framework.rabbitmq.metrics.sample-interval-millis:60000}") long interval,
            @Value("${framework.rabbitmq.metrics.sample-max-age-millis:180000}") long maxAge) {
        Require.state(interval > 0 && interval < maxAge, "Rabbit sampling interval must be positive and below sample age.");
        ScheduledFuture<?> task = scheduler.scheduleWithFixedDelay(monitor::refresh,
                scheduler.getClock().instant().plusMillis(interval), Duration.ofMillis(interval));
        return () -> task.cancel(false);
    }

    @Bean
    RabbitTemplateCustomizer rabbitObservationCustomizer(RabbitMonitor monitor) {
        return template -> template.addBeforePublishPostProcessors(monitor);
    }
}
