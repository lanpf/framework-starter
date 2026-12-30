package com.cloud.framework.starter.audit.invocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloud.framework.kernel.error.FrameworkException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class JacksonAuditSnapshotterTest {
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final AuditSnapshotter snapshotter = new JacksonAuditSnapshotter(mapper);

    @Test
    void shouldPreserveDeclaredNullAndIsolateMapperSettings() throws Exception {
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL).enable(SerializationFeature.WRAP_ROOT_VALUE);
        AuditSnapshotter custom = new JacksonAuditSnapshotter(mapper);
        assertEquals("{}", custom.snapshot(Map.of()));
        assertEquals("{\"value\":null}", custom.snapshot(Collections.singletonMap("value", null)));
        assertEquals("{\"LinkedHashMap\":{}}", mapper.writeValueAsString(new java.util.LinkedHashMap<>()));
    }

    private record Detail(LocalDate date, BigDecimal amount, int[] versions) {}

    @Test
    void shouldFreezeNestedValuesAtExtractionTime() throws Exception {
        int[] versions = {1};
        Detail detail = new Detail(LocalDate.of(2026, 1, 1), new BigDecimal("12.34567890123456789"), versions);
        String json = snapshotter.snapshot(Map.of("items", List.of(Map.of("detail", detail)), "tags", Set.of("a")));
        versions[0] = 2;
        assertEquals(1, mapper.readTree(json).at("/items/0/detail/versions/0").intValue());
        assertEquals("2026-01-01", mapper.readTree(json).at("/items/0/detail/date").textValue());
        assertEquals("a", mapper.readTree(json).at("/tags/0").textValue());
        assertEquals("{\"value\":12.34567890123456789}", snapshotter.snapshot(Map.of("value", detail.amount())));
    }

    @Test
    void shouldRejectCyclesAndUnsupportedValues() {
        List<Object> values = new ArrayList<>();
        values.add(values);
        assertThrows(FrameworkException.class, () -> snapshotter.snapshot(Map.of("items", values)));
        FrameworkException failure = assertThrows(FrameworkException.class,
                () -> snapshotter.snapshot(Map.of("value", new Object())));
        assertEquals("100005", failure.getErrorCode());
    }
}
