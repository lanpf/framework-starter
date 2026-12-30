package com.cloud.framework.starter.domain.eventstore;

import com.cloud.framework.domain.DomainEvent;
import com.cloud.framework.domain.DomainEventStore;
import com.cloud.framework.id.LongIdGenerator;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.starter.domain.eventstore.persistence.DomainEventEnvelope;
import com.cloud.framework.starter.domain.eventstore.persistence.DomainEventEnvelopePersistenceMapper;
import com.cloud.framework.starter.domain.eventstore.persistence.DomainEventEnvelopePersistenceRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class DefaultDomainEventStore implements DomainEventStore {
    static final String ID_GENERATOR_NAME = "domain_event";

    private final DomainEventEnvelopePersistenceRepository repository;
    private final DomainEventEnvelopePersistenceMapper mapper;
    private final LongIdGenerator idGenerator;

    @Override
    public void appendAll(List<? extends DomainEvent> domainEvents) {
        if (domainEvents == null || domainEvents.isEmpty()) {
            return;
        }
        Require.noNulls(domainEvents, "Domain event batch must not contain null events.");
        repository.saveAll(domainEvents.stream()
                .map(this::toEnvelope)
                .toList());
    }

    private DomainEventEnvelope toEnvelope(DomainEvent event) {
        long id = idGenerator.nextLongId(ID_GENERATOR_NAME);
        DomainEventEnvelope envelope = mapper.toEnvelope(id, event);
        Require.state(envelope != null && Long.valueOf(id).equals(envelope.eventId()),
                "Domain event mapper must preserve the generated ID.");
        return envelope;
    }
}
