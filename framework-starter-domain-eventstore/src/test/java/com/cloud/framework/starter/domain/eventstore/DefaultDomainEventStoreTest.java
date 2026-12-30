package com.cloud.framework.starter.domain.eventstore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import com.cloud.framework.domain.AbstractDomainEvent;
import com.cloud.framework.domain.DomainEvent;
import com.cloud.framework.domain.DomainEventStore;
import com.cloud.framework.id.LongIdGenerator;
import com.cloud.framework.kernel.error.FrameworkError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.domain.eventstore.persistence.DomainEventEnvelope;
import com.cloud.framework.starter.domain.eventstore.persistence.DomainEventEnvelopePersistenceMapper;
import com.cloud.framework.starter.domain.eventstore.persistence.DomainEventEnvelopePersistenceRepository;
import com.cloud.framework.starter.domain.eventstore.persistence.mapstruct.DomainEventPayloadConverter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class DefaultDomainEventStoreTest {

    @Test
    void shouldAssignPersistenceEnvelopeIdsWhenAppendingDomainEvents() {
        List<DomainEventEnvelope> storedEvents = new ArrayList<>();
        DomainEventEnvelopePersistenceRepository repository = storedEvents::addAll;
        DomainEventEnvelopePersistenceMapper mapper = (eventId, domainEvent) -> new DomainEventEnvelope(
                eventId,
                domainEvent.eventType(),
                domainEvent.occurredAt(),
                "payload");
        AtomicLong sequence = new AtomicLong(100L);
        LongIdGenerator idGenerator = name -> {
            assertEquals("domain_event", name);
            return sequence.incrementAndGet();
        };
        DefaultDomainEventStore store = new DefaultDomainEventStore(repository, mapper, idGenerator);
        Instant occurredAt = Instant.parse("2026-08-31T00:00:00Z");

        store.appendAll(List.of(new TestDomainEvent(occurredAt), new TestDomainEvent(occurredAt)));

        assertEquals(List.of(101L, 102L), storedEvents.stream().map(DomainEventEnvelope::eventId).toList());
        assertEquals(List.of(occurredAt, occurredAt), storedEvents.stream().map(DomainEventEnvelope::occurredAt).toList());
        assertEquals(List.of("TestDomainEvent", "TestDomainEvent"),
                storedEvents.stream().map(DomainEventEnvelope::eventType).toList());
    }

    @Test
    void shouldRejectNullEventsBeforeTakingAnIdOrPersisting() {
        DefaultDomainEventStore store = new DefaultDomainEventStore(
                events -> fail("Invalid batch must not be persisted"),
                (id, event) -> fail("Invalid batch must not reach the mapper"),
                name -> fail("Invalid batch must not allocate an ID")
        );
        DomainEvent first = new TestDomainEvent(Instant.EPOCH);

        store.appendAll(null);
        store.appendAll(List.of());
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> store.appendAll(Arrays.asList(first, null)));

        assertEquals(FrameworkError.ILLEGAL_ARGUMENT.errorCode(), failure.getErrorCode());
    }

    @Test
    void shouldRejectInvalidGeneratorAndMapperResultsBeforeWriting() {
        DomainEventEnvelopePersistenceRepository repository = events -> fail("Unexpected save");
        List<DomainEvent> batch = List.of(new TestDomainEvent(Instant.EPOCH));
        DefaultDomainEventStore noId = new DefaultDomainEventStore(repository,
                (id, event) -> fail("Unexpected mapping"), name -> null);
        DefaultDomainEventStore noEnvelope = new DefaultDomainEventStore(repository,
                (id, event) -> null, name -> 1L);
        for (DomainEventStore store : List.of(noId, noEnvelope)) {
            assertEquals("100002", assertThrows(FrameworkException.class, () -> store.appendAll(batch)).getErrorCode());
        }
    }

    @Test
    void shouldReportSerializationFailureWithoutExposingEventData() {
        DomainEventPayloadConverter converter = new DomainEventPayloadConverter(new ObjectMapper().findAndRegisterModules());
        DomainEvent broken = new DomainEvent() {
            @Override
            public Instant getOccurredAt() {
                return Instant.EPOCH;
            }

            public String getValue() {
                throw new IllegalStateException("private marker");
            }
        };
        FrameworkException failure = assertThrows(FrameworkException.class, () -> converter.serialize(broken));
        assertEquals("100005", failure.getErrorCode());
        assertEquals("Failed to serialize domain event.", failure.getMessage());
    }

    private static final class TestDomainEvent extends AbstractDomainEvent {
        private TestDomainEvent(Instant occurredAt) {
            super(occurredAt);
        }
    }
}
