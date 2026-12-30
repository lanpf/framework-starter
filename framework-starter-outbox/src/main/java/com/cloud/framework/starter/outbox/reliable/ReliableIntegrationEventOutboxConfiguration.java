package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.OutboxMethodValidation;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.task.TaskExecutionProperties;
import org.springframework.boot.task.ThreadPoolTaskExecutorBuilder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.retry.RetryOperations;
import org.springframework.retry.RetryPolicy;
import org.springframework.retry.backoff.BackOffPolicy;
import org.springframework.retry.backoff.BackOffPolicyBuilder;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
@Import(OutboxMetricsConfiguration.class)
@ConditionalOnProperty(prefix = "framework.outbox.integration-event", name = "mode",
        havingValue = IntegrationEventOutboxProperties.RELIABLE)
public class ReliableIntegrationEventOutboxConfiguration {
    public static final String TASK_EXECUTOR_BEAN_NAME = "integrationEventOutboxTaskExecutor";
    public static final String RETRY_OPERATIONS_BEAN_NAME = "integrationEventOutboxRetryOperations";

    @Bean
    OutboxMonitor outboxMonitor(ObjectProvider<OutboxMonitor.Sink> sinks) {
        return new OutboxMonitor(sinks.getIfAvailable());
    }

    @Bean(name = TASK_EXECUTOR_BEAN_NAME, defaultCandidate = false)
    @ConditionalOnMissingBean(name = TASK_EXECUTOR_BEAN_NAME)
    public ThreadPoolTaskExecutor integrationEventOutboxTaskExecutor(
            IntegrationEventOutboxProperties properties,
            ObjectProvider<ThreadPoolTaskExecutorBuilder> taskExecutorBuilder
    ) {
        IntegrationEventOutboxProperties.Async async = properties.getAsync();
        TaskExecutionProperties.Pool pool = async.getPool();
        return taskExecutorBuilder.getIfUnique(ThreadPoolTaskExecutorBuilder::new)
                .queueCapacity(pool.getQueueCapacity())
                .corePoolSize(pool.getCoreSize())
                .maxPoolSize(pool.getMaxSize())
                .allowCoreThreadTimeOut(pool.isAllowCoreThreadTimeout())
                .keepAlive(pool.getKeepAlive())
                .acceptTasksAfterContextClose(pool.getShutdown().isAcceptTasksAfterContextClose())
                .threadNamePrefix(async.getThreadNamePrefix())
                .build();
    }

    @Bean(name = RETRY_OPERATIONS_BEAN_NAME)
    @ConditionalOnMissingBean(name = RETRY_OPERATIONS_BEAN_NAME)
    public RetryOperations integrationEventOutboxRetryOperations(IntegrationEventOutboxProperties properties) {
        IntegrationEventOutboxProperties.Retry retry = properties.getRetry();
        RetryTemplate retryTemplate = new RetryTemplate();
        retryTemplate.setRetryPolicy(createRetryPolicy(retry));
        retryTemplate.setBackOffPolicy(createBackOffPolicy(retry.getBackoff()));
        return retryTemplate;
    }

    private RetryPolicy createRetryPolicy(IntegrationEventOutboxProperties.Retry retry) {
        if (retry.getRetryFor().isEmpty() && retry.getNoRetryFor().isEmpty()) {
            return new SimpleRetryPolicy(retry.getMaxAttempts());
        }
        Map<Class<? extends Throwable>, Boolean> retryableExceptions = new LinkedHashMap<>();
        retry.getRetryFor().forEach(exceptionType -> retryableExceptions.put(exceptionType, true));
        retry.getNoRetryFor().forEach(exceptionType -> retryableExceptions.put(exceptionType, false));
        boolean retryNotExcluded = retry.getRetryFor().isEmpty();
        return new SimpleRetryPolicy(
                retry.getMaxAttempts(),
                retryableExceptions,
                true,
                retryNotExcluded
        );
    }

    private BackOffPolicy createBackOffPolicy(IntegrationEventOutboxProperties.Backoff backoff) {
        return BackOffPolicyBuilder.newBuilder()
                .delay(backoff.getDelay())
                .maxDelay(backoff.getMaxDelay())
                .multiplier(backoff.getMultiplier())
                .random(backoff.isRandom())
                .build();
    }

    @Bean
    @ConditionalOnMissingBean
    IntegrationEventOutbox reliableIntegrationEventOutbox(
            IntegrationEventOutboxRepository repository,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            IntegrationEventOutboxProperties properties,
            Clock clock,
            OutboxMonitor monitor
    ) {
        return new ReliableIntegrationEventOutbox(repository, objectMapper, eventPublisher, clock,
                properties.getRecovery(), monitor);
    }

    @Bean
    @Lazy(false)
    @ConditionalOnMissingBean
    IntegrationEventOutboxPublisher integrationEventOutboxPublisher(
            IntegrationEventOutboxRepository repository,
            PartitionedOperations operations,
            OutboxMethodValidation validation,
            IntegrationEventOutboxProperties properties,
            Clock clock,
            OutboxMonitor monitor
    ) {
        validation.checkPartitionedOperations(operations);
        return new IntegrationEventOutboxPublisher(
                repository,
                operations,
                clock,
                properties.getRecovery(),
                System::nanoTime,
                monitor
        );
    }

    @Bean
    @ConditionalOnMissingBean
    IntegrationEventOutboxSignalListener integrationEventOutboxSignalListener(
            IntegrationEventOutboxPublisher outboxPublisher,
            @Qualifier(TASK_EXECUTOR_BEAN_NAME) AsyncTaskExecutor taskExecutor,
            @Qualifier(RETRY_OPERATIONS_BEAN_NAME) RetryOperations retryOperations,
            OutboxMonitor monitor
    ) {
        return new IntegrationEventOutboxSignalListener(outboxPublisher, taskExecutor, retryOperations, monitor);
    }

    @Bean
    @ConditionalOnMissingBean
    IntegrationEventOutboxFallbackPublisher integrationEventOutboxFallbackPublisher(
            IntegrationEventOutboxRepository repository,
            IntegrationEventOutboxPublisher outboxPublisher,
            IntegrationEventOutboxProperties properties,
            Clock clock,
            OutboxMonitor monitor
    ) {
        return new IntegrationEventOutboxFallbackPublisher(
                repository,
                outboxPublisher,
                clock,
                properties,
                System::nanoTime,
                monitor
        );
    }
}
