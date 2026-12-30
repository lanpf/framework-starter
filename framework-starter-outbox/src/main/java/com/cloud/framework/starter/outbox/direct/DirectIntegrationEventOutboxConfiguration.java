package com.cloud.framework.starter.outbox.direct;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.OutboxMethodValidation;
import com.cloud.framework.starter.outbox.publisher.NoopIntegrationEventPublisher;
import com.cloud.framework.starter.outbox.publisher.PartitionedIntegrationEventPublisher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "framework.outbox.integration-event", name = "mode",
        havingValue = IntegrationEventOutboxProperties.DIRECT, matchIfMissing = true)
public class DirectIntegrationEventOutboxConfiguration {
    @Bean
    @ConditionalOnMissingBean
    public IntegrationEventPublisher integrationEventPublisher(
            ObjectProvider<PartitionedOperations> partitionedOperations, OutboxMethodValidation validation) {
        PartitionedOperations operations = partitionedOperations.getIfAvailable();
        if (operations == null) {
            return new NoopIntegrationEventPublisher();
        }
        validation.checkPartitionedOperations(operations);
        return new PartitionedIntegrationEventPublisher(operations);
    }

    @Bean
    @ConditionalOnMissingBean
    public IntegrationEventOutbox directIntegrationEventOutbox(
            IntegrationEventPublisher integrationEventPublisher
    ) {
        return new DirectIntegrationEventOutbox(integrationEventPublisher);
    }
}
