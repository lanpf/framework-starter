package com.cloud.framework.starter.outbox;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelopePersistenceRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.publisher.NoopIntegrationEventPublisher;
import com.cloud.framework.starter.outbox.publisher.PartitionedIntegrationEventPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class IntegrationEventOutboxAutoConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(IntegrationEventOutboxAutoConfiguration.class));

    private final ApplicationContextRunner reliable = contextRunner
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withPropertyValues("framework.outbox.integration-event.mode=reliable");

    @Test
    void shouldFailReliableStartupWithoutRealPublisher() {
        reliable.withBean(OutboxClaimRepository.class, () -> mock(OutboxClaimRepository.class))
                .run(context -> assertThat(context.getStartupFailure())
                        .hasStackTraceContaining("requires PartitionedOperations"));
    }

    @Test
    void shouldRejectLegacyRepositoryBeforeProcessingSignals() {
        reliable.withBean(IntegrationEventOutboxEnvelopePersistenceRepository.class,
                        () -> mock(IntegrationEventOutboxEnvelopePersistenceRepository.class))
                .withBean(IntegrationEventPublisher.class, () -> mock(IntegrationEventPublisher.class))
                .run(context -> assertThat(context.getStartupFailure())
                        .hasStackTraceContaining("requires an OutboxClaimRepository"));
    }

    @Test
    void shouldAcceptCustomReliablePublisher() {
        reliable.withBean(OutboxClaimRepository.class, () -> mock(OutboxClaimRepository.class))
                .withBean(IntegrationEventPublisher.class, () -> mock(IntegrationEventPublisher.class))
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void shouldUsePartitionedPublisherWhenOperationsIsAvailable() {
        this.contextRunner
                .withBean(PartitionedOperations.class, () -> mock(PartitionedOperations.class))
                .run(context -> assertThat(context.getBean(IntegrationEventPublisher.class))
                        .isInstanceOf(PartitionedIntegrationEventPublisher.class));
    }

    @Test
    void shouldUseNoopPublisherWhenOperationsIsMissing() {
        this.contextRunner.run(context -> assertThat(context.getBean(IntegrationEventPublisher.class))
                .isInstanceOf(NoopIntegrationEventPublisher.class));
    }

    @Test
    void shouldFailFastWhenOperationsIsAmbiguous() {
        this.contextRunner
                .withBean("firstPartitionedOperations", PartitionedOperations.class, () -> mock(PartitionedOperations.class))
                .withBean("secondPartitionedOperations", PartitionedOperations.class, () -> mock(PartitionedOperations.class))
                .run(context -> assertThat(context).hasFailed());
    }
}
