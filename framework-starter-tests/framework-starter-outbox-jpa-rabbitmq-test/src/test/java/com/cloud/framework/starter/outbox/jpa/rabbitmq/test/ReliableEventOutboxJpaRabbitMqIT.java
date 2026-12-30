package com.cloud.framework.starter.outbox.jpa.rabbitmq.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.error.MessageError;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventMessageHeaders;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.starter.message.rabbitmq.partitioned.listener.PartitionedRabbitListener;
import com.cloud.framework.starter.message.rabbitmq.partitioned.support.PartitionedRabbitMessageSupport;
import com.cloud.framework.starter.message.rabbitmq.reliability.RabbitPublisherConfirm;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.jpa.rabbitmq.test.config.JpaOutboxTestAutoConfiguration;
import com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence.IntegrationEventOutboxDO;
import com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence.IntegrationEventOutboxJpaPersistenceRepository;
import com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence.IntegrationEventOutboxJpaRepository;
import com.cloud.framework.starter.outbox.jpa.rabbitmq.test.support.PausableAsyncTaskExecutor;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import com.cloud.framework.starter.outbox.reliable.IntegrationEventOutboxFallbackPublisher;
import com.cloud.framework.starter.outbox.reliable.IntegrationEventOutboxPublisher;
import com.cloud.framework.starter.outbox.reliable.ReliableIntegrationEventOutbox;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.IntStream;
import lombok.AllArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.support.micrometer.RabbitMessageReceiverContext;
import org.springframework.amqp.rabbit.support.micrometer.RabbitMessageSenderContext;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitRetryTemplateCustomizer;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class ReliableEventOutboxJpaRabbitMqIT {
    private static final String DESTINATION = "reliable-event-outbox-test";
    private static final Integer EVENT_COUNT = 20;
    private static final ConsumptionProbe CONSUMPTION_PROBE = new ConsumptionProbe();

    @Container
    private static final RabbitMQContainer RABBITMQ = new RabbitMQContainer(
            DockerImageName.parse(System.getProperty("test.rabbitmq.image"))
    );

    private final List<ConfigurableApplicationContext> contexts = new ArrayList<>();

    @BeforeEach
    void resetProbe() {
        CONSUMPTION_PROBE.reset();
    }

    @AfterEach
    void closeContexts() {
        for (int index = this.contexts.size() - 1; index >= 0; index--) {
            this.contexts.get(index).close();
        }
        this.contexts.clear();
    }

    @Test
    void shouldPersistReliableOutboxWithJpaAndPublishToOneActiveConsumerWithConfirm() {
        ConfigurableApplicationContext firstContext = startContext("consumer-1");
        ConfigurableApplicationContext secondContext = startContext("consumer-2");
        assertScenarioWiring(firstContext);
        awaitTwoRegisteredConsumers(firstContext);

        List<TestIntegrationEvent> events = events();
        appendInTransaction(firstContext, events);

        IntegrationEventOutboxJpaRepository jpaRepository = firstContext.getBean(
                IntegrationEventOutboxJpaRepository.class
        );
        PausableAsyncTaskExecutor taskExecutor = firstContext.getBean(PausableAsyncTaskExecutor.class);
        assertPendingBatch(jpaRepository, events);
        assertThat(taskExecutor.pendingTaskCount()).isOne();
        assertThat(CONSUMPTION_PROBE.invocationCount()).isZero();
        assertQueueMessageCount(firstContext, 0);

        taskExecutor.releaseAll();

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(CONSUMPTION_PROBE.invocationCount()).isEqualTo(EVENT_COUNT);
            assertThat(CONSUMPTION_PROBE.eventIds())
                    .containsExactlyInAnyOrderElementsOf(eventIds(events));
            assertPublishedBatch(jpaRepository);
        });
        EventObservations sent = firstContext.getBean(EventObservations.class);
        EventObservations other = secondContext.getBean(EventObservations.class);
        assertThat(sent.published).hasSize(EVENT_COUNT);
        assertThat(sent.received.size() + other.received.size()).isEqualTo(EVENT_COUNT);
        assertThat(sent.published).containsAll(sent.received).containsAll(other.received);
        assertThat(CONSUMPTION_PROBE.consumerIds()).hasSize(1);
        assertThat(CONSUMPTION_PROBE.countByConsumer().values()).containsExactly(EVENT_COUNT);
        assertThat(secondContext.isActive()).isTrue();
    }

    @Test
    void shouldRollBackWithoutDispatchAndRecoverCommittedBatchWithoutSignal() {
        ConfigurableApplicationContext context = startContext("rollback");
        IntegrationEventOutbox outbox = context.getBean(IntegrationEventOutbox.class);
        IntegrationEventOutboxJpaRepository rows = context.getBean(IntegrationEventOutboxJpaRepository.class);
        PausableAsyncTaskExecutor executor = context.getBean(PausableAsyncTaskExecutor.class);
        IntegrationEventOutboxFallbackPublisher fallback = context.getBean(IntegrationEventOutboxFallbackPublisher.class);
        List<TestIntegrationEvent> batch = events();
        TransactionTemplate tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> {
            outbox.appendAll(batch);
            assertThat(rows.count()).isEqualTo(EVENT_COUNT.longValue());
            assertThat(executor.pendingTaskCount()).isZero();
            status.setRollbackOnly();
        });
        assertThat(rows.count()).isZero();
        assertThat(executor.pendingTaskCount()).isZero();

        appendInTransaction(context, batch);
        assertThat(executor.pendingTaskCount()).isOne();
        IntegrationEventOutboxRepository claims = context.getBean(IntegrationEventOutboxRepository.class);
        OutboxClaim abandoned = new OutboxClaim("event-0", "abandoned", EVENT_COUNT.longValue(), 0);
        assertThat(claims.claim(abandoned, Instant.EPOCH)).isTrue();
        fallback.publish(1, 3);
        fallback.publish(1, 3);
        assertPublishedBatch(rows);
        assertThat(rows.findAll()).allSatisfy(row -> {
            assertThat(row.getRetryCount()).isOne();
            assertThat(row.getClaimToken()).isNull();
        });
        assertThat(context.getBean(IntegrationEventOutboxPublisher.class).publish("event-0")).isFalse();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(CONSUMPTION_PROBE.invocationCount()).isEqualTo(EVENT_COUNT));
    }

    @Test
    void shouldFenceConcurrentClaimsAndRollBackPartialUpdates() throws Exception {
        ConfigurableApplicationContext context = startContext("ownership");
        appendInTransaction(context, events());
        IntegrationEventOutboxRepository claims = context.getBean(IntegrationEventOutboxRepository.class);
        IntegrationEventOutboxJpaRepository rows = context.getBean(IntegrationEventOutboxJpaRepository.class);
        Instant sameTime = Instant.parse("2026-01-01T00:00:00Z");
        OutboxClaim a = new OutboxClaim("event-0", "a", EVENT_COUNT.longValue(), 0);
        OutboxClaim b = new OutboxClaim("event-0", "b", EVENT_COUNT.longValue(), 0);
        OutboxClaim wrongSize = new OutboxClaim("event-0", "partial", 1L, 0);
        assertThatThrownBy(() -> claims.claim(wrongSize, sameTime)).isInstanceOf(IllegalStateException.class);
        assertThat(rows.findAll()).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo(OutboxStatus.PENDING);
            assertThat(row.getClaimToken()).isNull();
        });
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        OutboxClaim owner;
        try {
            Future<Boolean> first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return claims.claim(a, sameTime);
            });
            Future<Boolean> second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return claims.claim(b, sameTime);
            });
            boolean won = first.get(10, TimeUnit.SECONDS);
            assertThat(second.get(10, TimeUnit.SECONDS)).isNotEqualTo(won);
            owner = won ? a : b;
        } finally {
            pool.shutdownNow();
        }
        assertThat(claims.findExpiredClaims(sameTime.plusSeconds(1), 1)).containsExactly(owner);
        assertThat(claims.fail(owner, sameTime, OutboxFailure.SIGNAL_FAILED, 3)).isTrue();
        OutboxClaim replacement = new OutboxClaim("event-0", "replacement", EVENT_COUNT.longValue(), 0);
        assertThat(claims.claim(replacement, sameTime)).isTrue();
        assertThat(claims.complete(owner, sameTime)).isFalse();
        assertThat(claims.fail(owner, sameTime, OutboxFailure.FALLBACK_FAILED, 1)).isFalse();
        assertThat(claims.fail(owner, sameTime, OutboxFailure.LEASE_EXPIRED, 1)).isFalse();
        OutboxClaim partial = new OutboxClaim("event-0", replacement.token(), 1L, 0);
        assertThatThrownBy(() -> claims.complete(partial, sameTime)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> claims.fail(partial, sameTime, OutboxFailure.FALLBACK_FAILED, 1))
                .isInstanceOf(IllegalStateException.class);
        assertThat(claims.complete(replacement, sameTime)).isTrue();
        assertPublishedBatch(rows);
    }

    @Test
    void shouldPersistOnlySafeFailureReasonsAndStopAtTheRetryLimit() {
        ConfigurableApplicationContext context = startContext("exhausted");
        appendInTransaction(context, events());
        IntegrationEventOutboxRepository claims = context.getBean(IntegrationEventOutboxRepository.class);
        IntegrationEventOutboxJpaRepository rows = context.getBean(IntegrationEventOutboxJpaRepository.class);
        AtomicInteger attempts = new AtomicInteger();
        PartitionedOperations unavailable = new AfterSend(null, () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("private broker diagnostic");
        });
        IntegrationEventOutboxPublisher publisher = new IntegrationEventOutboxPublisher(claims,
                unavailable, Clock.systemUTC(),
                context.getBean(IntegrationEventOutboxProperties.class).getRecovery());
        for (int attempt = 1; attempt <= 2; attempt++) {
            assertThatThrownBy(() -> publisher.publishForRecovery("event-0", 2))
                    .isInstanceOf(IllegalStateException.class).hasMessage("private broker diagnostic");
        }
        assertThat(publisher.publish("event-0")).isFalse();
        assertThat(attempts.get()).isEqualTo(2);
        assertThat(rows.findAll()).hasSize(EVENT_COUNT).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo(OutboxStatus.FAILED);
            assertThat(row.getRetryCount()).isEqualTo(2);
            assertThat(row.getFailedAt()).isNotNull();
            assertThat(row.getLastError()).isEqualTo("FALLBACK_FAILED");
            assertThat(row.getClaimToken()).isNull();
        });
    }

    @Test
    void shouldSurfaceBrokerNackWhenAQueueRejectsOverflow() {
        ConfigurableApplicationContext context = startContext("nack");
        RabbitAdmin admin = context.getBean(RabbitAdmin.class);
        RabbitTemplate template = context.getBean(RabbitTemplate.class);
        RabbitPublisherConfirm confirms = context.getBean(RabbitPublisherConfirm.class);
        String queue = "outbox-reject-overflow";
        admin.declareQueue(QueueBuilder.durable(queue)
                .withArgument("x-max-length", 1)
                .withArgument("x-overflow", "reject-publish")
                .build());
        try {
            Runnable send = () -> confirms.send(
                    () -> { throw new AssertionError("Confirm mode required"); },
                    correlation -> template.convertAndSend("", queue, "payload", correlation));
            send.run();
            assertThatThrownBy(send::run).isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", MessageError.SEND_CONFIRMATION_FAILED.errorCode());
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                SimpleMeterRegistry meters = context.getBean(SimpleMeterRegistry.class);
                assertThat(meters.get("framework.rabbitmq.publisher").tag("outcome", "ack").counter().count()).isOne();
                assertThat(meters.get("framework.rabbitmq.publisher").tag("outcome", "nack").counter().count()).isOne();
            });
            assertThat(context.getBean(EventObservations.class).confirmErrors.get()).isOne();
            assertThat(context.getBean(EventObservations.class).publisherErrors.get()).isOne();
            assertThat(admin.getQueueInfo(queue).getMessageCount()).isOne();
        } finally {
            admin.deleteQueue(queue);
        }
    }

    @Test
    void shouldSkipInconsistentBatchesBeforePagingAndResumeAfterRepair() {
        ConfigurableApplicationContext context = startContext("inconsistent");
        IntegrationEventOutboxJpaRepository rows = context.getBean(IntegrationEventOutboxJpaRepository.class);
        IntegrationEventOutboxRepository claims = context.getBean(IntegrationEventOutboxRepository.class);
        IntegrationEventOutboxFallbackPublisher fallback = context.getBean(IntegrationEventOutboxFallbackPublisher.class);
        List<TestIntegrationEvent> batch = events();
        for (int index = 0; index < 10; index += 2) {
            appendInTransaction(context, batch.subList(index, index + 2));
        }
        Instant old = Instant.now().minusSeconds(600);
        List<IntegrationEventOutboxDO> batches = rows.findAll();
        for (IntegrationEventOutboxDO row : batches) {
            row.setUpdatedAt(old);
            switch (row.getEventId()) {
                case "event-0" -> row.setStatus(OutboxStatus.PUBLISHED);
                case "event-2" -> row.setRetryCount(1);
                case "event-4", "event-5" -> {
                    row.setStatus(OutboxStatus.PUBLISHING);
                    row.setClaimToken(row.getEventId());
                }
                case "event-8", "event-9" -> {
                    row.setStatus(OutboxStatus.PUBLISHING);
                    row.setClaimToken("expired");
                }
                default -> { }
            }
        }
        rows.saveAllAndFlush(batches);
        assertThat(claims.prepareClaim("event-0", "owner")).isEmpty();
        assertThat(claims.prepareClaim("event-2", "owner")).isEmpty();
        assertThat(claims.findPendingBatchIds(1)).containsExactly("event-6");
        assertThat(claims.findExpiredClaims(Instant.now(), 1))
                .containsExactly(new OutboxClaim("event-8", "expired", 2L, 0));
        assertThat(claims.hasInconsistentBatches()).isTrue();
        fallback.publish(1, 3);
        assertThat(rows.findByBatchIdOrderByBatchSequenceAsc("event-6"))
                .extracting(IntegrationEventOutboxDO::getStatus).containsOnly(OutboxStatus.PUBLISHED);
        assertThat(rows.findById("event-8").orElseThrow().getRetryCount()).isOne();
        assertThat(rows.findById("event-1").orElseThrow().getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(rows.findById("event-4").orElseThrow().getClaimToken()).isEqualTo("event-4");
        assertThat(context.getBean(SimpleMeterRegistry.class).get("framework.outbox.operations")
                .tag("outcome", "inconsistent_batch").counter().count()).isOne();

        IntegrationEventOutboxDO repaired = rows.findById("event-3").orElseThrow();
        repaired.setRetryCount(1);
        rows.saveAndFlush(repaired);
        fallback.publish(1, 3);
        fallback.publish(1, 3);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(CONSUMPTION_PROBE.eventIds()).containsExactlyInAnyOrder(
                    "event-6", "event-7", "event-2", "event-3", "event-8", "event-9");
            assertThat(CONSUMPTION_PROBE.invocationCount()).isEqualTo(6);
        });
    }

    @Test
    void shouldStopOversizedBatchWithoutSplittingTheAggregate() {
        ConfigurableApplicationContext context = startContext("oversized");
        appendInTransaction(context, events());
        context.getBean(IntegrationEventOutboxProperties.class).getRecovery().setMaxEventsPerBatch(1);
        assertThatThrownBy(() -> appendInTransaction(context, events().subList(0, 2)))
                .isInstanceOf(FrameworkException.class).hasMessageContaining("event limit");
        context.getBean(IntegrationEventOutboxFallbackPublisher.class).publish(1, 3);
        assertThat(context.getBean(IntegrationEventOutboxJpaRepository.class).findAll()).hasSize(EVENT_COUNT)
                .allSatisfy(row -> {
                    assertThat(row.getStatus()).isEqualTo(OutboxStatus.FAILED);
                    assertThat(row.getLastError()).isEqualTo("BATCH_TOO_LARGE");
                    assertThat(row.getRetryCount()).isZero();
                    assertThat(row.getFailedAt()).isNotNull();
                    assertThat(row.getClaimToken()).isNull();
                });
        assertThat(CONSUMPTION_PROBE.invocationCount()).isZero();
    }

    @Test
    void shouldDrainCommittedBacklogAfterBrokerRestarts() throws Exception {
        ConfigurableApplicationContext context = startContext("outage");
        IntegrationEventOutboxJpaRepository rows = context.getBean(IntegrationEventOutboxJpaRepository.class);
        IntegrationEventOutboxFallbackPublisher fallback = context.getBean(IntegrationEventOutboxFallbackPublisher.class);
        RabbitListenerEndpointRegistry listeners = context.getBean(RabbitListenerEndpointRegistry.class);
        listeners.stop();
        try {
            assertThat(RABBITMQ.execInContainer("rabbitmqctl", "stop_app").getExitCode()).isZero();
            for (TestIntegrationEvent event : events().subList(0, 3)) {
                appendInTransaction(context, List.of(event));
            }
            assertThat(rows.count()).isEqualTo(3);
            context.getBean(PausableAsyncTaskExecutor.class).releaseAll();
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                    assertThat(rows.findAll()).hasSize(3).allSatisfy(row -> {
                        assertThat(row.getLastError()).isEqualTo("SIGNAL_FAILED");
                        assertThat(row.getStatus()).isEqualTo(OutboxStatus.PENDING);
                        assertThat(row.getClaimToken()).isNull();
                    }));
        } finally {
            assertThat(RABBITMQ.execInContainer("rabbitmqctl", "start_app").getExitCode()).isZero();
        }
        listeners.start();
        fallback.publish(2, 3);
        SimpleMeterRegistry meters = context.getBean(SimpleMeterRegistry.class);
        assertThat(rows.findAll()).filteredOn(row -> row.getStatus() == OutboxStatus.PUBLISHED).hasSize(2);
        fallback.publish(2, 3);
        fallback.publish(2, 3);
        assertThat(meters.get("framework.outbox.scan.last.seconds").gauge().value()).isPositive();
        assertThat(meters.get("framework.outbox.scan").timer().count()).isEqualTo(3);
        assertThat(meters.get("framework.outbox.operations").tag("outcome", "published").counter().count()).isEqualTo(3);
        assertThat(rows.findAll()).extracting(IntegrationEventOutboxDO::getStatus).containsOnly(OutboxStatus.PUBLISHED);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(CONSUMPTION_PROBE.eventIds()).containsExactlyInAnyOrder("event-0", "event-1", "event-2");
            assertThat(CONSUMPTION_PROBE.invocationCount()).isEqualTo(3);
        });
    }

    @Test
    void shouldReplayConfirmedPrefixAfterMandatoryReturnAndApplyEachEventOnce() throws Exception {
        ConfigurableApplicationContext context = startContext("partial");
        context.getBean(RabbitListenerEndpointRegistry.class).stop();
        String queue = PartitionedRabbitMessageSupport.queue(DESTINATION, 0);
        String exchange = PartitionedRabbitMessageSupport.exchange(DESTINATION);
        String key = PartitionedRabbitMessageSupport.indexBindingKey(0);
        PartitionedOperations real = context.getBean(PartitionedOperations.class);
        IntegrationEventOutboxJpaRepository rows = context.getBean(IntegrationEventOutboxJpaRepository.class);
        List<TestIntegrationEvent> batch = events();
        appendInTransaction(context, batch);
        try (Connection connection = connect(); Channel channel = connection.createChannel()) {
            AtomicInteger attempts = new AtomicInteger();
            PartitionedOperations interrupted = new AfterSend(real, () -> {
                if (attempts.incrementAndGet() == 1) {
                    try {
                        channel.queueUnbind(queue, exchange, key);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }
            });
            IntegrationEventOutboxPublisher publisher = new IntegrationEventOutboxPublisher(
                    context.getBean(IntegrationEventOutboxRepository.class),
                    interrupted, Clock.systemUTC(),
                    context.getBean(IntegrationEventOutboxProperties.class).getRecovery());
            try {
                assertThatThrownBy(() -> publisher.publish("event-0"))
                        .isInstanceOf(FrameworkException.class)
                        .hasFieldOrPropertyWithValue("errorCode", MessageError.MESSAGE_UNROUTABLE.errorCode());
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                        assertThat(context.getBean(SimpleMeterRegistry.class).get("framework.rabbitmq.publisher")
                                .tag("outcome", "returned").counter().count()).isOne());
                assertThat(attempts.get()).isOne();
                assertThat(channel.messageCount(queue)).isOne();
                assertPendingBatch(rows, batch);
            } finally {
                channel.queueBind(queue, exchange, key);
            }
            context.getBean(IntegrationEventOutboxFallbackPublisher.class).publish(1, 3);
            assertPublishedBatch(rows);
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            jdbc.execute("create table applied_event (event_id varchar(128) primary key)");
            jdbc.execute("create table effects (total integer)");
            jdbc.update("insert into effects values (0)");
            TransactionTemplate tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            List<String> delivered = new ArrayList<>();
            for (int index = 0; index <= EVENT_COUNT; index++) {
                GetResponse message = receive(channel, queue);
                String id = eventId(message);
                assertThat(message.getBody()).isEqualTo(rows.findById(id).orElseThrow().getPayload()
                        .getBytes(StandardCharsets.UTF_8));
                delivered.add(id);
                try {
                    tx.executeWithoutResult(status -> {
                        jdbc.update("insert into applied_event values (?)", id);
                        jdbc.update("update effects set total = total + 1");
                    });
                } catch (DuplicateKeyException duplicate) {
                    assertThat(id).isEqualTo("event-0");
                    assertThat(index).isOne();
                }
                channel.basicAck(message.getEnvelope().getDeliveryTag(), false);
            }
            assertThat(delivered.get(0)).isEqualTo("event-0");
            assertThat(delivered.subList(1, delivered.size())).containsExactlyElementsOf(eventIds(batch));
            assertThat(jdbc.queryForObject("select total from effects", Integer.class)).isEqualTo(EVENT_COUNT);
            assertThat(channel.messageCount(queue)).isZero();
        }
    }

    @Test
    void shouldPublishEntireBatchOnlyAfterIdentityIsRepaired() throws Exception {
        ConfigurableApplicationContext context = startContext("identity");
        context.getBean(RabbitListenerEndpointRegistry.class).stop();
        IntegrationEventOutboxJpaRepository rows = context.getBean(IntegrationEventOutboxJpaRepository.class);
        IntegrationEventOutboxFallbackPublisher fallback = context.getBean(IntegrationEventOutboxFallbackPublisher.class);
        Instant occurredAt = Instant.parse("2021-03-02T01:02:03.123456789Z");
        appendInTransaction(context, List.of(
                new TestIntegrationEvent("first", occurredAt, DESTINATION, "aggregate-1", "first"),
                new TestIntegrationEvent("second", occurredAt, DESTINATION, "aggregate-2", "original")));
        IntegrationEventOutboxDO secondRow = rows.findById("second").orElseThrow();
        // The additional field has no Java property. Rebinding or reformatting would change the bytes.
        String payload = secondRow.getPayload().replaceFirst("\\{", "{  \"detail\": [\"中文\", 1.00], ");
        secondRow.setPayload(payload.replace("second", "different"));
        rows.saveAndFlush(secondRow);
        IntegrationEventOutboxPublisher publisher = context.getBean(IntegrationEventOutboxPublisher.class);
        assertThatThrownBy(() -> publisher.publishForRecovery("first", 3))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100500")
                .hasFieldOrPropertyWithValue("errorMessage", "FRAMEWORK: Outbox envelope is invalid")
                .hasMessageNotContaining("original").hasNoCause();
        assertQueueMessageCount(context, 0);
        fallback.publish(1, 3);
        assertQueueMessageCount(context, 0);
        secondRow = rows.findById("second").orElseThrow();
        assertThat(secondRow.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(secondRow.getRetryCount()).isEqualTo(2);
        assertThat(secondRow.getLastError()).isEqualTo("FALLBACK_FAILED");
        secondRow.setPayload(payload);
        rows.saveAndFlush(secondRow);
        fallback.publish(1, 3);
        assertThat(rows.findById("second").orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        String queue = PartitionedRabbitMessageSupport.queue(DESTINATION, 0);
        try (Connection connection = connect(); Channel channel = connection.createChannel()) {
            assertThat(eventId(receive(channel, queue))).isEqualTo("first");
            GetResponse replay = receive(channel, queue);
            assertThat(eventId(replay)).isEqualTo("second");
            assertThat(replay.getBody()).isEqualTo(payload.getBytes(StandardCharsets.UTF_8));
            assertThat(replay.getProps().getContentType()).isEqualTo("application/json");
            assertThat(replay.getProps().getContentEncoding()).isEqualTo("UTF-8");
            assertThat(replay.getProps().getHeaders()).doesNotContainKeys("__TypeId__", "__ContentTypeId__", "__KeyTypeId__");
            assertThat(replay.getProps().getHeaders().get("x-partition-key").toString()).isEqualTo("aggregate-2");
            assertThat(replay.getProps().getHeaders().get(IntegrationEventMessageHeaders.EVENT_TYPE).toString())
                    .isEqualTo("order.created");
            var body = context.getBean(ObjectMapper.class).readTree(replay.getBody());
            assertThat(Instant.parse(body.get("occurredAt").textValue())).isEqualTo(occurredAt);
            assertThat(body.get("payload").textValue()).isEqualTo("original");
            assertThat(body.get("aggregateId").textValue()).isEqualTo("aggregate-2");
            channel.basicAck(replay.getEnvelope().getDeliveryTag(), true);
        }
    }

    @Test
    void shouldRetryClassifiedListenerFailuresThenDeadLetterAndContinue() throws Exception {
        ConfigurableApplicationContext context = startContext("classified");
        EventObservations probe = context.getBean(EventObservations.class);
        appendInTransaction(context, events().subList(0, 4));
        assertThat(context.getBean(IntegrationEventOutboxPublisher.class).publish("event-0")).isTrue();

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(CONSUMPTION_PROBE.eventIds()).containsExactlyInAnyOrder("event-0", "event-3");
            assertThat(probe.attemptFailures.get()).isEqualTo(6);
        });
        assertThat(probe.attempts.get("event-0")).hasSize(3);
        assertThat(probe.attempts.get("event-1")).hasSize(3);
        assertThat(probe.attempts.get("event-2")).hasSize(1);
        assertThat(probe.attempts.get("event-3")).hasSize(1);
        for (String id : List.of("event-0", "event-1")) {
            List<Long> times = probe.attempts.get(id);
            for (int i = 1; i < times.size(); i++) {
                assertThat(times.get(i) - times.get(i - 1)).isGreaterThanOrEqualTo(TimeUnit.MILLISECONDS.toNanos(70));
            }
        }
        assertThat(probe.propagated.get()).isEqualTo(4);
        assertThat(probe.scoped.get()).isEqualTo(8);
        assertThat(probe.confirmStops.get()).isEqualTo(4);
        assertThat(probe.publisherStops.get()).isEqualTo(4);
        String dlq = PartitionedRabbitMessageSupport.deadLetterQueue(DESTINATION, 0);
        try (Connection connection = connect(); Channel channel = connection.createChannel()) {
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(channel.messageCount(dlq)).isEqualTo(2));
            for (String id : List.of("event-1", "event-2")) {
                GetResponse dead = receive(channel, dlq);
                assertThat(eventId(dead)).isEqualTo(id);
                assertThat(dead.getProps().getHeaders()).containsKey("x-death");
                channel.basicAck(dead.getEnvelope().getDeliveryTag(), false);
            }
            assertThat(channel.messageCount(dlq)).isZero();
        }
        assertThat(CONSUMPTION_PROBE.invocationCount()).isEqualTo(2);
    }

    @Test
    void shouldRedeliverUnackedEventThenDeadLetterAndReplayWithOriginalIdentity() throws Exception {
        ConfigurableApplicationContext context = startContext("redelivery");
        context.getBean(RabbitListenerEndpointRegistry.class).stop();
        String queue = PartitionedRabbitMessageSupport.queue(DESTINATION, 0);
        String deadQueue = PartitionedRabbitMessageSupport.deadLetterQueue(DESTINATION, 0);
        appendInTransaction(context, List.of(events().get(0)));
        assertThat(context.getBean(IntegrationEventOutboxPublisher.class).publish("event-0")).isTrue();
        try (Connection connection = connect()) {
            try (Channel interrupted = connection.createChannel()) {
                assertThat(eventId(receive(interrupted, queue))).isEqualTo("event-0");
                // Closing without ACK simulates an interrupted consumer.
            }
            try (Channel retry = connection.createChannel()) {
                GetResponse redelivery = receive(retry, queue);
                assertThat(redelivery.getEnvelope().isRedeliver()).isTrue();
                assertThat(eventId(redelivery)).isEqualTo("event-0");
                retry.basicReject(redelivery.getEnvelope().getDeliveryTag(), false);
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                    assertThat(retry.messageCount(deadQueue)).isOne();
                    assertThat(retry.messageCount(queue)).isZero();
                });
                GetResponse dead = receive(retry, deadQueue);
                assertThat(eventId(dead)).isEqualTo("event-0");
                assertThat(dead.getProps().getHeaders()).containsKey("x-death");
                retry.confirmSelect();
                retry.basicPublish("", queue, true, dead.getProps(), dead.getBody());
                retry.waitForConfirmsOrDie(5000);
                GetResponse replay = receive(retry, queue);
                assertThat(replay.getBody()).containsExactly(redelivery.getBody());
                assertThat(eventId(replay)).isEqualTo("event-0");
                retry.basicAck(replay.getEnvelope().getDeliveryTag(), false);
                retry.basicAck(dead.getEnvelope().getDeliveryTag(), false);
                assertThat(retry.messageCount(deadQueue)).isZero();
                assertThat(retry.messageCount(queue)).isZero();
            }
        }
    }

    private Connection connect() throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(RABBITMQ.getHost());
        factory.setPort(RABBITMQ.getAmqpPort());
        factory.setUsername(RABBITMQ.getAdminUsername());
        factory.setPassword(RABBITMQ.getAdminPassword());
        return factory.newConnection();
    }

    private GetResponse receive(Channel channel, String queue) {
        return await().atMost(Duration.ofSeconds(10)).until(() -> channel.basicGet(queue, false), Objects::nonNull);
    }

    private String eventId(GetResponse delivery) {
        return delivery.getProps().getHeaders().get(IntegrationEventMessageHeaders.EVENT_ID).toString();
    }

    @Test
    void shouldQuarantinePendingBatchAfterRetryLimitIsLowered() {
        ConfigurableApplicationContext context = startContext("lowered");
        appendInTransaction(context, events());
        IntegrationEventOutboxRepository claims = context.getBean(IntegrationEventOutboxRepository.class);
        OutboxClaim claim = claims.prepareClaim("event-0", "previous").orElseThrow();
        assertThat(claims.claim(claim, Instant.now())).isTrue();
        assertThat(claims.fail(claim, Instant.now(), OutboxFailure.FALLBACK_FAILED, 3)).isTrue();
        assertThat(context.getBean(IntegrationEventOutboxPublisher.class).publish("event-0")).isFalse();
        IntegrationEventOutboxFallbackPublisher fallback = context.getBean(IntegrationEventOutboxFallbackPublisher.class);
        fallback.publish(1, 1);
        fallback.publish(1, 1);
        SimpleMeterRegistry meters = context.getBean(SimpleMeterRegistry.class);
        assertThat(meters.get("framework.outbox.operations").tag("outcome", "limit_reached").counter().count()).isOne();
        assertThat(context.getBean(IntegrationEventOutboxJpaRepository.class).findAll()).hasSize(EVENT_COUNT)
                .allSatisfy(row -> {
                    assertThat(row.getStatus()).isEqualTo(OutboxStatus.FAILED);
                    assertThat(row.getLastError()).isEqualTo("RETRY_LIMIT_REACHED");
                    assertThat(row.getRetryCount()).isOne();
                    assertThat(row.getFailedAt()).isNotNull();
                    assertThat(row.getClaimToken()).isNull();
                });
        assertThat(CONSUMPTION_PROBE.invocationCount()).isZero();
    }

    @Test
    void shouldRejectUnconfirmedReliablePortEvenWithLazyInitialization() {
        var settings = properties("missing-confirm");
        settings.remove("framework.rabbitmq.producer.reliability-mode");
        settings.put("spring.main.lazy-initialization", true);
        assertThatThrownBy(() -> {
            try (var context = new SpringApplicationBuilder(TestApplication.class)
                    .web(WebApplicationType.NONE).properties(settings).run()) {
                throw new AssertionError("Unexpected startup: " + context.getId());
            }
        }).hasStackTraceContaining("RabbitMQ confirmed sending requires publisher-confirm reliability mode");
    }

    private ConfigurableApplicationContext startContext(String consumerId) {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(TestApplication.class)
                .web(WebApplicationType.NONE)
                .properties(properties(consumerId))
                .run();
        this.contexts.add(context);
        return context;
    }

    private Map<String, Object> properties(String consumerId) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("spring.application.name", "reliable-event-outbox-test-" + consumerId);
        properties.put("spring.main.banner-mode", "off");
        properties.put("spring.jmx.enabled", false);
        properties.put("spring.datasource.url", "jdbc:h2:mem:reliable_outbox_" + consumerId.replace('-', '_'));
        properties.put("spring.datasource.username", "sa");
        properties.put("spring.datasource.password", "");
        properties.put("spring.jpa.hibernate.ddl-auto", "create-drop");
        properties.put("spring.jpa.open-in-view", false);
        properties.put("spring.rabbitmq.host", RABBITMQ.getHost());
        properties.put("spring.rabbitmq.port", RABBITMQ.getAmqpPort());
        properties.put("spring.rabbitmq.username", RABBITMQ.getAdminUsername());
        properties.put("spring.rabbitmq.password", RABBITMQ.getAdminPassword());
        properties.put("framework.outbox.integration-event.mode", "reliable");
        properties.put("framework.outbox.integration-event.retry.max-attempts", 1);
        properties.put("framework.outbox.integration-event.retry.backoff.delay", "1");
        properties.put("framework.rabbitmq.producer.reliability-mode", "publisher-confirm");
        properties.put("framework.rabbitmq.partitioned.routing-mode", "selector");
        properties.put("framework.rabbitmq.partitioned.selector.algorithm", "hash");
        properties.put("framework.rabbitmq.partitioned.destinations." + DESTINATION, 1);
        properties.put("framework.rabbitmq.partitioned.dead-letter.enabled", true);
        if ("classified".equals(consumerId)) {
            properties.put("spring.rabbitmq.listener.simple.retry.enabled", true);
            properties.put("spring.rabbitmq.listener.simple.retry.initial-interval", "80ms");
            properties.put("spring.rabbitmq.listener.simple.retry.multiplier", "1");
            properties.put("spring.rabbitmq.listener.simple.observation-enabled", true);
            properties.put("spring.rabbitmq.template.observation-enabled", true);
        }
        properties.put("test.consumer-id", consumerId);
        return properties;
    }

    private record AfterSend(PartitionedOperations delegate, Runnable action) implements PartitionedOperations {
        @Override
        public <T> void convertAndSend(String destination, T source, Function<? super T, ?> body,
                Function<? super T, Map<String, Object>> headers, Function<? super T, ?> key) {
            if (delegate != null) {
                delegate.convertAndSend(destination, source, body, headers, key);
            }
            action.run();
        }

        @Override
        public <T> void convertAndSendBatch(String destination, List<T> sources, Function<? super T, ?> body,
                Function<? super T, Map<String, Object>> headers, Function<? super T, ?> key) {
            throw new AssertionError("Must check the remaining lease between sends");
        }
    }

    private void assertScenarioWiring(ConfigurableApplicationContext context) {
        assertThat(context.getBean(IntegrationEventOutbox.class)).isInstanceOf(ReliableIntegrationEventOutbox.class);
        assertThat(context.getBean(PartitionedOperations.class)).isNotNull();
        assertThat(context.getBean(IntegrationEventOutboxRepository.class))
                .isInstanceOf(IntegrationEventOutboxJpaPersistenceRepository.class);
    }

    private void awaitTwoRegisteredConsumers(ConfigurableApplicationContext context) {
        RabbitAdmin rabbitAdmin = context.getBean(RabbitAdmin.class);
        String queue = PartitionedRabbitMessageSupport.queue(DESTINATION, 0);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            QueueInformation queueInformation = rabbitAdmin.getQueueInfo(queue);
            assertThat(queueInformation).isNotNull();
            assertThat(queueInformation.getConsumerCount()).isEqualTo(2);
        });
    }

    private void appendInTransaction(
            ConfigurableApplicationContext context,
            List<TestIntegrationEvent> events
    ) {
        IntegrationEventOutbox outbox = context.getBean(IntegrationEventOutbox.class);
        PlatformTransactionManager transactionManager = context.getBean(PlatformTransactionManager.class);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> outbox.appendAll(events));
    }

    private void assertPendingBatch(
            IntegrationEventOutboxJpaRepository repository,
            List<TestIntegrationEvent> events
    ) {
        List<IntegrationEventOutboxDO> outboxEvents = repository.findByBatchIdOrderByBatchSequenceAsc(
                events.get(0).eventId()
        );
        assertThat(outboxEvents).hasSize(EVENT_COUNT);
        assertThat(outboxEvents).extracting(IntegrationEventOutboxDO::getBatchId)
                .containsOnly(events.get(0).eventId());
        assertThat(outboxEvents).extracting(IntegrationEventOutboxDO::getBatchSequence)
                .containsExactlyElementsOf(IntStream.range(0, EVENT_COUNT).boxed().toList());
        assertThat(outboxEvents).extracting(IntegrationEventOutboxDO::getStatus)
                .containsOnly(OutboxStatus.PENDING);
        assertThat(outboxEvents).allSatisfy(outbox -> {
            assertThat(outbox.getPayload()).isNotBlank();
            assertThat(outbox.getRetryCount()).isZero();
            assertThat(outbox.getPublishedAt()).isNull();
        });
    }

    private void assertPublishedBatch(IntegrationEventOutboxJpaRepository repository) {
        List<IntegrationEventOutboxDO> outboxEvents = repository.findByBatchIdOrderByBatchSequenceAsc("event-0");
        assertThat(outboxEvents).hasSize(EVENT_COUNT);
        assertThat(outboxEvents).extracting(IntegrationEventOutboxDO::getStatus)
                .containsOnly(OutboxStatus.PUBLISHED);
        assertThat(outboxEvents).extracting(IntegrationEventOutboxDO::getPublishedAt)
                .doesNotContainNull();
    }

    private void assertQueueMessageCount(ConfigurableApplicationContext context, Integer expectedCount) {
        RabbitAdmin rabbitAdmin = context.getBean(RabbitAdmin.class);
        String queue = PartitionedRabbitMessageSupport.queue(DESTINATION, 0);
        QueueInformation queueInformation = rabbitAdmin.getQueueInfo(queue);
        assertThat(queueInformation).isNotNull();
        assertThat(queueInformation.getMessageCount()).isEqualTo(expectedCount);
    }

    private List<TestIntegrationEvent> events() {
        Instant occurredAt = Instant.now();
        return IntStream.range(0, EVENT_COUNT)
                .mapToObj(index -> new TestIntegrationEvent(
                        "event-" + index,
                        occurredAt,
                        DESTINATION,
                        "aggregate-1",
                        "payload-" + index
                ))
                .toList();
    }

    private List<String> eventIds(List<TestIntegrationEvent> events) {
        return events.stream().map(TestIntegrationEvent::eventId).toList();
    }

    static class EventObservations implements ObservationHandler<Observation.Context> {
        private final Map<String, List<Long>> attempts = new ConcurrentHashMap<>();
        private final AtomicInteger attemptFailures = new AtomicInteger();
        private final AtomicInteger publisherStops = new AtomicInteger();
        private final AtomicInteger confirmErrors = new AtomicInteger();
        private final AtomicInteger confirmStops = new AtomicInteger();
        private final AtomicInteger publisherErrors = new AtomicInteger();
        private final AtomicInteger propagated = new AtomicInteger();
        private final AtomicInteger scoped = new AtomicInteger();
        private final Set<String> published = ConcurrentHashMap.newKeySet();
        private final Set<String> received = ConcurrentHashMap.newKeySet();

        @Override
        public boolean supportsContext(Observation.Context context) {
            return context instanceof RabbitMessageSenderContext || context instanceof RabbitMessageReceiverContext
                    || "framework.rabbitmq.event".equals(context.getName())
                    || "framework.rabbitmq.confirm".equals(context.getName())
                    || "framework.rabbitmq.publish".equals(context.getName());
        }

        @Override
        public void onStart(Observation.Context context) {
            if (context instanceof RabbitMessageSenderContext sender) {
                sender.getSetter().set(sender.getCarrier(), "x-test-observation", "test-probe");
            } else if (context instanceof RabbitMessageReceiverContext receiver
                    && "test-probe".equals(receiver.getGetter().get(receiver.getCarrier(), "x-test-observation"))) {
                propagated.incrementAndGet();
            }
        }

        @Override
        public void onStop(Observation.Context context) {
            if ("framework.rabbitmq.confirm".equals(context.getName())) {
                confirmStops.incrementAndGet();
                if (context.getError() != null) {
                    confirmErrors.incrementAndGet();
                }
                return;
            }
            if ("framework.rabbitmq.publish".equals(context.getName())) {
                publisherStops.incrementAndGet();
                if (context.getError() != null) {
                    publisherErrors.incrementAndGet();
                }
                return;
            }
            if (!"framework.rabbitmq.event".equals(context.getName())) {
                return;
            }
            String direction = context.getLowCardinalityKeyValue("direction").getValue();
            if ("receive".equals(direction) && context.getError() != null) {
                attemptFailures.incrementAndGet();
            }
            String id = context.getHighCardinalityKeyValue("event.id").getValue();
            assertThat(id).matches("[a-f0-9]{64}");
            assertThat(context.getHighCardinalityKeyValue("aggregate.id").getValue()).matches("[a-f0-9]{64}");
            assertThat(context.getHighCardinalityKeyValue("exchange").getValue()).matches("[a-f0-9]{64}");
            ("send".equals(direction) ? published : received).add(id);
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableConfigurationProperties(TestConsumerProperties.class)
    @EnableRabbit
    @Import(JpaOutboxTestAutoConfiguration.class)
    static class TestApplication {
        @Bean
        SimpleMeterRegistry testMeters() {
            return new SimpleMeterRegistry();
        }

        @Bean
        EventObservations eventObservations() {
            return new EventObservations();
        }

        @Bean
        ObservationRegistry testObservations(EventObservations events) {
            ObservationRegistry registry = ObservationRegistry.create();
            registry.observationConfig().observationHandler(events);
            return registry;
        }

        public static void main(String[] args) {
            SpringApplication.run(TestApplication.class, args);
        }

        @Bean
        RabbitRetryTemplateCustomizer classifiedRetries() {
            return (target, template) -> {
                if (target == RabbitRetryTemplateCustomizer.Target.LISTENER) {
                    template.setRetryPolicy(new SimpleRetryPolicy(3, Map.of(TransientFailure.class, true), true, false));
                }
            };
        }

        @Bean
        TestIntegrationEventListener testIntegrationEventListener(
                TestConsumerProperties properties, EventObservations probe, ObservationRegistry registry
        ) {
            return new TestIntegrationEventListener(properties.consumerId(), probe, registry);
        }
    }

    public record TestIntegrationEvent(
            String eventId, Instant occurredAt, String aggregateType, String aggregateId,
            String payload
    ) implements IntegrationEvent<String> {
        @Override
        public String eventType() {
            return "order.created";
        }
    }

    static class TransientFailure extends RuntimeException {}

    @AllArgsConstructor
    static class TestIntegrationEventListener {
        private final String consumerId;
        private final EventObservations probe;
        private final ObservationRegistry registry;

        @PartitionedRabbitListener(destination = DESTINATION)
        public void consume(TestIntegrationEvent event) {
            if ("classified".equals(consumerId)) {
                Observation current = registry.getCurrentObservation();
                if (current != null && "framework.rabbitmq.event".equals(current.getContext().getName())) {
                    probe.scoped.incrementAndGet();
                }
                List<Long> attempts = probe.attempts.computeIfAbsent(event.eventId(), key -> new CopyOnWriteArrayList<>());
                attempts.add(System.nanoTime());
                if ("event-2".equals(event.eventId())) {
                    throw new IllegalArgumentException("Permanent test failure");
                }
                if ("event-1".equals(event.eventId()) || ("event-0".equals(event.eventId()) && attempts.size() < 3)) {
                    throw new TransientFailure();
                }
            }
            CONSUMPTION_PROBE.record(this.consumerId, event.eventId());
        }
    }

    private static class ConsumptionProbe {
        private final AtomicInteger invocationCount = new AtomicInteger();
        private final Set<String> eventIds = ConcurrentHashMap.newKeySet();
        private final Map<String, AtomicInteger> countByConsumer = new ConcurrentHashMap<>();

        void reset() {
            this.invocationCount.set(0);
            this.eventIds.clear();
            this.countByConsumer.clear();
        }

        void record(String consumerId, String eventId) {
            this.invocationCount.incrementAndGet();
            this.eventIds.add(eventId);
            this.countByConsumer.computeIfAbsent(consumerId, key -> new AtomicInteger()).incrementAndGet();
        }

        Integer invocationCount() {
            return this.invocationCount.get();
        }

        Set<String> eventIds() {
            return Set.copyOf(this.eventIds);
        }

        Set<String> consumerIds() {
            return Set.copyOf(this.countByConsumer.keySet());
        }

        Map<String, Integer> countByConsumer() {
            Map<String, Integer> counts = new LinkedHashMap<>();
            this.countByConsumer.forEach((consumerId, count) -> counts.put(consumerId, count.get()));
            return counts;
        }
    }
}
