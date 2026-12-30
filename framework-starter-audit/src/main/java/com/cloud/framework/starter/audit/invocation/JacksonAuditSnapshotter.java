package com.cloud.framework.starter.audit.invocation;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamWriteConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.Map;

/** 复用应用序列化模块，在独立副本上固定审计字段及嵌套约束。 */
public final class JacksonAuditSnapshotter implements AuditSnapshotter {
    private static final int MAX_DEPTH = 16;
    private final ObjectWriter writer;

    public JacksonAuditSnapshotter(ObjectMapper mapper) {
        ObjectMapper audit = mapper.copy().deactivateDefaultTyping();
        audit.getFactory().setStreamWriteConstraints(
                StreamWriteConstraints.builder().maxNestingDepth(MAX_DEPTH).build());
        audit.configOverride(Map.class).setInclude(
                JsonInclude.Value.construct(JsonInclude.Include.ALWAYS, JsonInclude.Include.ALWAYS));
        writer = audit.writerFor(Map.class).without(SerializationFeature.WRAP_ROOT_VALUE);
    }

    @Override
    public String snapshot(Map<String, Object> values) {
        Require.notNull(values, "values must not be null");
        if (values.isEmpty()) {
            return "{}";
        }
        try {
            return writer.writeValueAsString(values);
        } catch (JsonProcessingException e) {
            throw FrameworkException.serializationFailed("Failed to serialize audit snapshot.");
        }
    }
}
