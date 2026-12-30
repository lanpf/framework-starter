package com.cloud.framework.starter.outbox;

import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.direct.DirectIntegrationEventOutboxConfiguration;
import com.cloud.framework.starter.outbox.reliable.ReliableIntegrationEventOutboxConfiguration;
import jakarta.validation.Validator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;

@AutoConfiguration
@EnableConfigurationProperties(IntegrationEventOutboxProperties.class)
@Import({
        DirectIntegrationEventOutboxConfiguration.class,
        ReliableIntegrationEventOutboxConfiguration.class
})
public class IntegrationEventOutboxAutoConfiguration {

    @Bean
    OutboxMethodValidation outboxMethodValidation(ObjectProvider<Validator> validators,
                                                  ObjectProvider<MethodValidationPostProcessor> processors) {
        return new OutboxMethodValidation(validators, processors);
    }

    @Bean
    @Lazy(false)
    SmartInitializingSingleton outboxMethodValidationGuard(
            IntegrationEventOutboxProperties properties,
            OutboxMethodValidation validation,
            ObjectProvider<IntegrationEventOutbox> outboxes,
            ObjectProvider<IntegrationEventPublisher> publishers) {
        return () -> {
            validation.check(IntegrationEventOutbox.class, outboxes.getObject());
            if (IntegrationEventOutboxProperties.DIRECT.equalsIgnoreCase(properties.getMode())) {
                validation.check(IntegrationEventPublisher.class, publishers.getObject());
            }
        };
    }
}
