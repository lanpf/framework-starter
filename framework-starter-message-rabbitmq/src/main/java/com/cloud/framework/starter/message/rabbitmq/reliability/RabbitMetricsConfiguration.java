package com.cloud.framework.starter.message.rabbitmq.reliability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.amqp.RabbitTemplateCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass({MeterRegistry.class, ObservationRegistry.class})
class RabbitMetricsConfiguration {
    @Bean
    RabbitMonitor rabbitMonitor(ObjectProvider<MeterRegistry> meters,
                                ObjectProvider<ObservationRegistry> observations) {
        return new RabbitMonitor(meters, observations);
    }

    @Bean
    RabbitTemplateCustomizer rabbitObservationCustomizer(RabbitMonitor monitor) {
        return template -> template.addBeforePublishPostProcessors(monitor);
    }
}
