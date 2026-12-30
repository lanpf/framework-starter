package com.cloud.framework.starter.audit.actuator.recorder;

import com.cloud.framework.audit.AuditRecord;
import com.cloud.framework.audit.AuditRecorder;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.actuate.audit.AuditEvent;
import org.springframework.boot.actuate.audit.AuditEventRepository;

/** 仅在 Actuator 边界还原结构化字段，两份快照均解析成功后同步写入一次。 */
public final class ActuatorAuditRecorder implements AuditRecorder<AuditRecord> {
    private static final String INPUT = "input";
    private static final String OUTPUT = "output";
    private static final String CORRELATION_ID = "correlationId";
    private final AuditEventRepository repository;
    private final ObjectReader reader;

    public ActuatorAuditRecorder(AuditEventRepository repository, ObjectMapper mapper) {
        this.repository = repository;
        this.reader = mapper.copy().deactivateDefaultTyping()
                .readerFor(new TypeReference<Map<String, Object>>() {})
                .without(DeserializationFeature.UNWRAP_ROOT_VALUE, DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS)
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Override
    public void record(AuditRecord record) {
        Require.notNull(record, "Audit record must not be null.");
        Require.notNull(record.policy(), "Audit policy must not be null.");
        String principal = Require.notBlank(record.principal(), "Audit principal must not be blank.");
        Instant timestamp = Require.notNull(record.timestamp(), "Audit timestamp must not be null.");
        String resourceType = Require.notBlank(record.resourceType(), "Audit resource type must not be blank.");
        String action = Require.notBlank(record.action(), "Audit action must not be blank.");
        AuditRecord.Outcome outcome = Require.notNull(record.outcome(), "Audit outcome must not be null.");
        String type = resourceType + "." + action + "." + outcome.name();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put(INPUT, read(record.input()));
        data.put(OUTPUT, read(record.output()));
        String correlationId = record.correlationId();
        if (correlationId != null && !correlationId.isBlank()) {
            data.put(CORRELATION_ID, correlationId);
        }
        repository.add(new AuditEvent(timestamp, principal, type, Collections.unmodifiableMap(data)));
    }

    private Map<String, Object> read(String json) {
        if (json == null || !json.stripLeading().startsWith("{")) {
            throw FrameworkException.deserializationFailed("Audit snapshot must be a JSON object.");
        }
        try {
            return reader.readValue(json);
        } catch (JsonProcessingException e) {
            throw FrameworkException.deserializationFailed("Failed to deserialize audit snapshot.");
        }
    }
}
