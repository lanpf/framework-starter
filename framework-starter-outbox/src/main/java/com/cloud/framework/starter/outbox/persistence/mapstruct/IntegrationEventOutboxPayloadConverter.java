package com.cloud.framework.starter.outbox.persistence.mapstruct;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.starter.outbox.persistence.HistoricalEventReader;
import com.cloud.framework.starter.outbox.error.OutboxError;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

public class IntegrationEventOutboxPayloadConverter {
    private final ObjectMapper objectMapper;
    private final Map<String, HistoricalEventReader> readers;

    public IntegrationEventOutboxPayloadConverter(ObjectMapper objectMapper) {
        this(objectMapper, List.of());
    }

    public IntegrationEventOutboxPayloadConverter(ObjectMapper objectMapper, List<HistoricalEventReader> readers) {
        this.objectMapper = objectMapper;
        Map<String, HistoricalEventReader> mapping = new HashMap<>();
        for (HistoricalEventReader reader : readers) {
            String name = Require.notBlank(reader.eventClassName(), "Historical event class name must not be blank.");
            Require.state(mapping.putIfAbsent(name, reader) == null, "Duplicate historical event reader.");
        }
        this.readers = Map.copyOf(mapping);
    }

    public String serialize(IntegrationEvent event) {
        if (event == null) {
            return null;
        }
        try {
            return objectMapper.writerFor(event.getClass()).writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            throw new FrameworkException(
                    OutboxError.SERIALIZATION_FAILED,
                    "Failed to serialize " + event.getClass().getSimpleName() + ".",
                    ex
            );
        }
    }

    public IntegrationEvent deserialize(IntegrationEventOutboxEnvelope envelope) {
        if (envelope == null || envelope.payload() == null) {
            return null;
        }
        String name = envelope.eventClassName();
        if (!StringUtils.hasText(name)) {
            throw new FrameworkException(OutboxError.DESERIALIZATION_FAILED, "Missing Outbox event class name.");
        }
        try {
            HistoricalEventReader reader = readers.get(name);
            if (reader != null) {
                return reader.read(envelope.payload());
            }
            Class<? extends IntegrationEvent> type = Class.forName(name, false, ClassUtils.getDefaultClassLoader())
                    .asSubclass(IntegrationEvent.class);
            return objectMapper.readValue(envelope.payload(), type);
        } catch (ClassNotFoundException | IOException | RuntimeException failure) {
            throw new FrameworkException(OutboxError.DESERIALIZATION_FAILED,
                    "Failed to restore persisted Outbox event.", failure);
        }
    }
}
