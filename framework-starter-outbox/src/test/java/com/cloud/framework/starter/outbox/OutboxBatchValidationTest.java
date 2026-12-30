package com.cloud.framework.starter.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cloud.framework.message.integration.DefaultIntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventOutbox;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolationException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class OutboxBatchValidationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(
            AutoConfigurations.of(ValidationAutoConfiguration.class, IntegrationEventOutboxAutoConfiguration.class));
    private final IntegrationEvent<?> first = new TestIntegrationEvent("e1", Instant.EPOCH, "person", "1");

    @Test
    void shouldValidateBeforeDirectPublication() {
        TestPartitionedOperations operations = new TestPartitionedOperations();
        runner.withBean(TestPartitionedOperations.class, () -> operations).run(context -> {
            assertInvalidBatches(context.getBean(IntegrationEventOutbox.class)::appendAll);
            assertPublisher(context.getBean(IntegrationEventPublisher.class));
            assertThat(operations.sends).isZero();
        });
    }

    @Test
    void shouldValidateEvenWhenPublicationIsDisabled() {
        runner.run(context -> assertPublisher(context.getBean(IntegrationEventPublisher.class)));
    }

    @Test
    void shouldValidateBeforeReliableTransactionChecks() {
        IntegrationEventOutboxRepository repository = mock(IntegrationEventOutboxRepository.class);
        TestPartitionedOperations sender = new TestPartitionedOperations();
        runner.withPropertyValues("framework.outbox.integration-event.mode=reliable")
                .withBean(Clock.class, Clock::systemUTC)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(IntegrationEventOutboxRepository.class, () -> repository)
                .withBean(TestPartitionedOperations.class, () -> sender)
                .run(context -> {
                    assertInvalidBatches(context.getBean(IntegrationEventOutbox.class)::appendAll);
                    verifyNoInteractions(repository);
                    assertThat(sender.sends).isZero();
                });
    }

    private void assertPublisher(IntegrationEventPublisher publisher) {
        assertThatThrownBy(() -> publisher.publish(null)).isInstanceOf(ConstraintViolationException.class);
        assertThatThrownBy(() -> publisher.publish(new TestIntegrationEvent("e2", null, "person", "2")))
                .isInstanceOf(ConstraintViolationException.class);
        assertInvalidBatches(publisher::publishAll);
    }

    private void assertInvalidBatches(Consumer<List<IntegrationEvent<?>>> publish) {
        assertThatThrownBy(() -> publish.accept(null)).isInstanceOf(ConstraintViolationException.class);
        assertThatThrownBy(() -> publish.accept(List.of())).isInstanceOf(ConstraintViolationException.class);
        for (IntegrationEvent<?> last : Arrays.asList(null,
                new TestIntegrationEvent(" ", Instant.EPOCH, "person", "1"),
                new TestIntegrationEvent("e2", " ", Instant.EPOCH, "person", "1"),
                new TestIntegrationEvent("e2", null, "person", "1"),
                new TestIntegrationEvent("e2", Instant.EPOCH, "", "1"),
                new TestIntegrationEvent("e2", Instant.EPOCH, "person", null),
                new DefaultIntegrationEvent<>("e2", "changed", Instant.EPOCH, "person", "2", null))) {
            assertThatThrownBy(() -> publish.accept(Arrays.asList(first, last)))
                    .isInstanceOf(ConstraintViolationException.class);
        }
    }
}
