package com.cloud.framework.starter.outbox;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.direct.DirectIntegrationEventOutbox;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.cloud.framework.starter.outbox.publisher.NoopIntegrationEventPublisher;
import com.cloud.framework.starter.outbox.publisher.PartitionedIntegrationEventPublisher;
import com.cloud.framework.starter.outbox.reliable.ReliableIntegrationEventOutbox;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.AsyncTaskExecutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class IntegrationEventOutboxAutoConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(IntegrationEventOutboxAutoConfiguration.class,
                    ValidationAutoConfiguration.class));

    private final ApplicationContextRunner reliable = contextRunner
            .withBean(Clock.class, Clock::systemUTC)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withPropertyValues("framework.outbox.integration-event.mode=reliable");

    private final ApplicationContextRunner withExecutor = reliable
            .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class))
            .withBean(IntegrationEventOutboxRepository.class, () -> mock(IntegrationEventOutboxRepository.class))
            .withBean(TestPartitionedOperations.class);

    @Test
    void shouldStartDirectWithoutReliableInfrastructureAndRespectCustomPublisher() {
        contextRunner.withClassLoader(new FilteredClassLoader("com.fasterxml.jackson", "org.springframework.retry",
                        "org.springframework.transaction", "io.micrometer.core"))
                .withBean(CustomPublisher.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(IntegrationEventOutbox.class)
                            .doesNotHaveBean("integrationEventOutboxTaskExecutor")
                            .doesNotHaveBean("integrationEventOutboxRetryOperations")
                            .doesNotHaveBean("outboxMonitor");
                    assertThat(context.getBean(IntegrationEventOutbox.class)).isInstanceOf(DirectIntegrationEventOutbox.class);
                    assertThat(context.getBean(IntegrationEventPublisher.class)).isInstanceOf(CustomPublisher.class);
                });
    }

    @Test
    void shouldMatchExplicitModeCaseInsensitively() {
        contextRunner.withPropertyValues("framework.outbox.integration-event.mode=DIRECT")
                .run(context -> assertThat(context).hasSingleBean(IntegrationEventOutbox.class)
                        .hasSingleBean(IntegrationEventPublisher.class));
        withExecutor.withPropertyValues("framework.outbox.integration-event.mode=RELIABLE")
                .run(context -> assertThat(context).hasSingleBean(IntegrationEventOutbox.class)
                        .doesNotHaveBean(IntegrationEventPublisher.class));
    }

    @Test
    void shouldRejectInvalidModeAtStartup() {
        for (String mode : List.of("unknown", "di-rect", "")) {
            contextRunner.withPropertyValues("framework.outbox.integration-event.mode=" + mode)
                    .run(context -> assertThat(context).hasFailed());
        }
    }

    @Test
    void shouldRequireClockAndJsonMapperForReliableMode() {
        var runner = contextRunner.withPropertyValues("framework.outbox.integration-event.mode=reliable")
                .withBean(IntegrationEventOutboxRepository.class, () -> mock(IntegrationEventOutboxRepository.class))
                .withBean(TestPartitionedOperations.class);
        runner.withBean(Clock.class, Clock::systemUTC).run(context ->
                assertThat(context.getStartupFailure()).hasStackTraceContaining(ObjectMapper.class.getName()));
        runner.withBean(ObjectMapper.class, ObjectMapper::new).run(context ->
                assertThat(context.getStartupFailure()).hasStackTraceContaining(Clock.class.getName()));
    }

    @Test
    void shouldKeepBootExecutorAndStartWithoutMicrometerCore() {
        withExecutor.withClassLoader(new FilteredClassLoader("io.micrometer.core"))
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean("outboxMetrics");
                    assertThat(context.getBean(Executor.class)).isSameAs(context.getBean("applicationTaskExecutor"))
                            .isNotSameAs(context.getBean("integrationEventOutboxTaskExecutor"));
                });
    }

    @Test
    void shouldKeepBusinessExecutorAsDefaultCandidate() {
        Executor business = Runnable::run;
        withExecutor.withBean("businessExecutor", Executor.class, () -> business)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Executor.class)).isSameAs(business);
                    assertThat(context.getBean("integrationEventOutboxTaskExecutor")).isInstanceOf(AsyncTaskExecutor.class);
                });
    }

    @Test
    void shouldRespectNamedOutboxExecutorOverride() {
        AsyncTaskExecutor custom = mock(AsyncTaskExecutor.class);
        withExecutor.withBean("integrationEventOutboxTaskExecutor", AsyncTaskExecutor.class, () -> custom)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean("integrationEventOutboxTaskExecutor")).isSameAs(custom);
                });
    }

    @Test
    void shouldRequireRepositoryForReliableMode() {
        reliable.withBean(TestPartitionedOperations.class)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasStackTraceContaining(IntegrationEventOutboxRepository.class.getName()));
    }

    @Test
    void shouldRejectObjectPublisherAloneForReliableMode() {
        reliable.withBean(IntegrationEventPublisher.class, () -> mock(IntegrationEventPublisher.class))
                .withBean(IntegrationEventOutboxRepository.class, () -> mock(IntegrationEventOutboxRepository.class))
                .run(context -> assertThat(context.getStartupFailure())
                        .hasStackTraceContaining(PartitionedOperations.class.getName()));
    }

    @Test
    void shouldAcceptPartitionedOperations() {
        reliable.withBean(IntegrationEventOutboxRepository.class, () -> mock(IntegrationEventOutboxRepository.class))
                .withBean(TestPartitionedOperations.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(IntegrationEventOutbox.class)
                            .doesNotHaveBean(IntegrationEventPublisher.class);
                    assertThat(context.getBean(IntegrationEventOutbox.class)).isInstanceOf(ReliableIntegrationEventOutbox.class);
                });
    }

    @Test
    void shouldUsePartitionedPublisherWhenOperationsIsAvailable() {
        this.contextRunner
                .withBean(TestPartitionedOperations.class)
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

    public static class CustomPublisher extends NoopIntegrationEventPublisher {
    }
}
