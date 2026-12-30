package com.cloud.framework.starter.outbox.rabbitmq.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.integration.DefaultIntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventMessageHeaders;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.message.support.MessageHeaders;
import com.cloud.framework.starter.outbox.direct.DirectIntegrationEventOutbox;
import com.cloud.framework.starter.outbox.publisher.PartitionedIntegrationEventPublisher;
import com.cloud.framework.starter.message.rabbitmq.partitioned.listener.PartitionedRabbitListener;
import com.cloud.framework.starter.message.rabbitmq.partitioned.support.PartitionedRabbitMessageSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import lombok.AllArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class EventOutboxRabbitMqIT {

    private static final String DESTINATION = "event-outbox-test";
    private static final String OTHER_DESTINATION = "event-outbox-other";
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
    void shouldPublishDirectOutboxWithConfirmAndConsumeByOneActiveConsumer() {
        ConfigurableApplicationContext firstContext = startContext("consumer-1");
        ConfigurableApplicationContext secondContext = startContext("consumer-2");
        assertScenarioWiring(firstContext);
        awaitTwoRegisteredConsumers(firstContext);

        IntegrationEventOutbox outbox = firstContext.getBean(IntegrationEventOutbox.class);
        outbox.appendAll(events());

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(CONSUMPTION_PROBE.invocationCount()).isEqualTo(EVENT_COUNT);
            assertThat(CONSUMPTION_PROBE.eventIds()).hasSize(EVENT_COUNT);
        });
        assertThat(CONSUMPTION_PROBE.consumerIds()).hasSize(1);
        assertThat(CONSUMPTION_PROBE.countByConsumer().values()).containsExactly(EVENT_COUNT);
        assertThat(secondContext.isActive()).isTrue();
    }

    @Test
    void shouldPreserveWireIdentityAcrossKeysAtOneDestination() throws Exception {
        ConfigurableApplicationContext context = startContext("single-destination");
        IntegrationEventPublisher publisher = context.getBean(IntegrationEventPublisher.class);
        Instant occurredAt = Instant.parse("2026-01-01T00:00:00.123Z");
        TestIntegrationEvent first = new TestIntegrationEvent("event-a", occurredAt, OTHER_DESTINATION, "a", "first");
        TestIntegrationEvent second = new TestIntegrationEvent("event-b", occurredAt, OTHER_DESTINATION, "b", "second");

        publisher.publishAll(List.of(first, second));

        String queue = PartitionedRabbitMessageSupport.queue(OTHER_DESTINATION, 0);
        RabbitTemplate template = context.getBean(RabbitTemplate.class);
        Message initial = template.receive(queue, 5000);
        assertThat(initial).isNotNull();
        assertThat(initial.getMessageProperties().getHeaders())
                .containsEntry(IntegrationEventMessageHeaders.EVENT_ID, first.eventId())
                .containsEntry(MessageHeaders.PARTITION_KEY, first.aggregateId());
        Message message = template.receive(queue, 5000);
        assertThat(message).isNotNull();
        assertThat(message.getMessageProperties().getHeaders())
                .containsEntry(IntegrationEventMessageHeaders.EVENT_ID, second.eventId())
                .containsEntry(IntegrationEventMessageHeaders.EVENT_TYPE, second.eventType())
                .containsEntry(IntegrationEventMessageHeaders.AGGREGATE_TYPE, OTHER_DESTINATION)
                .containsEntry(IntegrationEventMessageHeaders.AGGREGATE_ID, second.aggregateId())
                .containsEntry(MessageHeaders.PARTITION_KEY, second.aggregateId())
                .doesNotContainKeys("x-occurred-at", "occurredAt");
        ObjectMapper mapper = context.getBean(ObjectMapper.class);
        assertThat(mapper.readTree(message.getBody()).get("payload").asText()).isEqualTo(second.payload());
        assertThat(mapper.treeToValue(mapper.readTree(message.getBody()).get("occurredAt"), Instant.class))
                .isEqualTo(occurredAt);
    }

    @Test
    void shouldSendExtractedBytesAndUseSourceForHeadersAndRouting() {
        record Source(String id, String key, byte[] bytes) {}
        var context = startContext("extracted-body");
        var port = context.getBean(PartitionedOperations.class);
        var first = new Source("one", "a", new byte[]{0, 1, -1});
        byte[] json = " { \"name\": \"中文\", \"amount\": 1.00 } ".getBytes(StandardCharsets.UTF_8);
        var second = new Source("two", "b", json);
        var batch = List.of(first, second);
        port.convertAndSendBatch(OTHER_DESTINATION, batch, Source::bytes,
                source -> source == first ? Map.of("x-source", source.id())
                        : Map.of("x-source", source.id(), "content-type", "application/json", "content-encoding", "UTF-8"),
                Source::key);
        var rabbit = context.getBean(RabbitTemplate.class);
        for (Source source : batch) {
            Message received = rabbit.receive(PartitionedRabbitMessageSupport.queue(OTHER_DESTINATION, 0), 5000);
            assertThat(received).isNotNull();
            assertThat(received.getBody()).containsExactly(source.bytes());
            assertThat(received.getMessageProperties().getContentType())
                    .isEqualTo(source == first ? "application/octet-stream" : "application/json");
            assertThat(received.getMessageProperties().getContentEncoding()).isEqualTo(source == first ? null : "UTF-8");
            assertThat(received.getMessageProperties().getHeaders())
                    .doesNotContainKeys("content-type", "content-encoding", "__TypeId__", "__ContentTypeId__", "__KeyTypeId__")
                    .containsEntry("x-source", source.id()).containsEntry(MessageHeaders.PARTITION_KEY, source.key());
        }
    }

    @Test
    void shouldNotPublishFirstEventIfLastBodyCannotBeConverted() {
        var context = startContext("failed-conversion");
        var publisher = context.getBean(IntegrationEventPublisher.class);
        var first = new TestIntegrationEvent("first", Instant.EPOCH, OTHER_DESTINATION, "a", "first");
        var last = new DefaultIntegrationEvent<>("last", "changed", Instant.EPOCH, OTHER_DESTINATION, "b",
                new BrokenBody());

        assertThatThrownBy(() -> publisher.publishAll(List.of(first, last)))
                .hasRootCauseMessage("Cannot serialize test body");

        String queue = PartitionedRabbitMessageSupport.queue(OTHER_DESTINATION, 0);
        assertThat(context.getBean(RabbitTemplate.class).receive(queue, 300)).isNull();
    }

    public static class BrokenBody {
        public String getValue() {
            throw new IllegalStateException("Cannot serialize test body");
        }
    }

    @Test
    void shouldRejectUnconfirmedDirectPortInsteadOfUsingNoop() {
        var settings = properties("missing-confirm");
        settings.remove("framework.rabbitmq.producer.reliability-mode");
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
        properties.put("spring.application.name", "event-outbox-rabbitmq-test-" + consumerId);
        properties.put("spring.main.banner-mode", "off");
        properties.put("spring.jmx.enabled", false);
        properties.put("spring.rabbitmq.host", RABBITMQ.getHost());
        properties.put("spring.rabbitmq.port", RABBITMQ.getAmqpPort());
        properties.put("spring.rabbitmq.username", RABBITMQ.getAdminUsername());
        properties.put("spring.rabbitmq.password", RABBITMQ.getAdminPassword());
        properties.put("framework.outbox.integration-event.mode", "direct");
        properties.put("framework.rabbitmq.producer.reliability-mode", "publisher-confirm");
        properties.put("framework.rabbitmq.partitioned.routing-mode", "selector");
        properties.put("framework.rabbitmq.partitioned.selector.algorithm", "hash");
        properties.put("framework.rabbitmq.partitioned.destinations." + DESTINATION, 1);
        properties.put("framework.rabbitmq.partitioned.destinations." + OTHER_DESTINATION, 1);
        properties.put("framework.rabbitmq.partitioned.dead-letter.enabled", false);
        properties.put("test.consumer-id", consumerId);
        return properties;
    }

    private void assertScenarioWiring(ConfigurableApplicationContext context) {
        assertThat(context.getBean(IntegrationEventOutbox.class)).isInstanceOf(DirectIntegrationEventOutbox.class);
        assertThat(context.getBean(IntegrationEventPublisher.class))
                .isInstanceOf(PartitionedIntegrationEventPublisher.class);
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

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableConfigurationProperties(TestConsumerProperties.class)
    @EnableRabbit
    static class TestApplication {
        public static void main(String[] args) {
            SpringApplication.run(TestApplication.class, args);
        }

        @Bean
        TestIntegrationEventListener testIntegrationEventListener(
                TestConsumerProperties properties
        ) {
            return new TestIntegrationEventListener(properties.consumerId());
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

    @AllArgsConstructor
    static class TestIntegrationEventListener {
        private final String consumerId;

        @PartitionedRabbitListener(destination = DESTINATION)
        public void consume(TestIntegrationEvent event) {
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
