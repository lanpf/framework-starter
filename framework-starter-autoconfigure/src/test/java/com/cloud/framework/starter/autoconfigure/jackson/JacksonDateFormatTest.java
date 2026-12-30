package com.cloud.framework.starter.autoconfigure.jackson;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.util.StdDateFormat;
import java.io.Serial;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class JacksonDateFormatTest {
    private static final String FORMAT = "spring.jackson.date-format";
    private static final String ZONE = "spring.jackson.time-zone";
    private static final Date MIDNIGHT = Date.from(Instant.parse("2024-06-02T16:00:00Z"));

    @Test
    void shouldHonorCompactPatternAndTimeZoneInBothDirections() throws Exception {
        ObjectMapper mapper = mapper(Map.of(FORMAT, "yyyyMMdd", ZONE, "Asia/Shanghai"));
        assertEquals("\"20240603\"", mapper.writeValueAsString(MIDNIGHT));
        assertEquals(MIDNIGHT, mapper.readValue("\"20240603\"", Date.class));
        assertEquals(MIDNIGHT, mapper.readValue("\"2024/6/3\"", Date.class));
        assertEquals(MIDNIGHT, mapper.readValue("\"2024-06-02T16:00:00Z\"", Date.class));
        assertThrows(JsonMappingException.class, () -> mapper.readValue("\"20240603junk\"", Date.class));
    }

    @Test
    void shouldPreferExplicitFieldOrderAndKeepTimeWhenDatePatternMatchesOnlyPrefix() throws Exception {
        ObjectMapper mapper = mapper(Map.of(FORMAT, "yyyy-dd-MM"));
        assertEquals(Date.from(Instant.parse("2024-06-03T00:00:00Z")),
                mapper.readValue("\"2024-03-06\"", Date.class));
        assertEquals(Date.from(Instant.parse("2024-03-06T12:34:56Z")),
                mapper.readValue("\"2024-03-06 12:34:56\"", Date.class));
    }

    @Test
    void shouldInterpretOneToThreeFractionDigitsAsDecimalSeconds() throws Exception {
        for (String pattern : new String[]{"yyyyMMdd", "yyyy-MM-dd HH:mm:ss.SSS"}) {
            ObjectMapper mapper = mapper(Map.of(FORMAT, pattern, ZONE, "Asia/Shanghai"));
            for (String fraction : new String[]{"1", "12", "123", "001"}) {
                String json = "\"2024-06-03 00:00:00." + fraction + "\"";
                Instant expected = Instant.parse("2024-06-02T16:00:00." + fraction + "Z");
                assertEquals(expected, mapper.readValue(json, Date.class).toInstant());
                LocalDateTime local = mapper.readValue(json, LocalDateTime.class);
                assertEquals(expected, local.toInstant(ZoneOffset.ofHours(8)));
                assertEquals(local, mapper.readValue(mapper.writeValueAsString(local), LocalDateTime.class));
            }
        }
    }

    @Test
    void shouldKeepOffsetsAndUseUtcByDefault() throws Exception {
        ObjectMapper mapper = mapper(Map.of(FORMAT, "yyyy-MM-dd'T'HH:mm:ss.SSSXXX"));
        Date value = Date.from(Instant.parse("2024-06-02T16:00:00.120Z"));
        assertEquals(value, mapper.readValue("\"2024-06-03T00:00:00.12+08:00\"", Date.class));
        assertEquals("\"2024-06-02T16:00:00.120Z\"", mapper.writeValueAsString(value));
        assertEquals(value, mapper.readValue(mapper.writeValueAsString(value), Date.class));
    }

    @Test
    void shouldKeepBootDefaultsAndCustomDateFormatClass() throws Exception {
        ObjectMapper defaults = mapper(Map.of());
        assertInstanceOf(StdDateFormat.class, defaults.getDateFormat());
        assertEquals(MIDNIGHT, defaults.readValue(defaults.writeValueAsString(MIDNIGHT), Date.class));
        ObjectMapper custom = mapper(Map.of(FORMAT, CustomFormat.class.getName(), ZONE, "Asia/Shanghai"));
        assertInstanceOf(CustomFormat.class, custom.getDateFormat());
        assertEquals("\"03.06.2024\"", custom.writeValueAsString(MIDNIGHT));
        assertEquals(MIDNIGHT, custom.readValue(custom.writeValueAsString(MIDNIGHT), Date.class));
    }

    @Test
    void shouldLeaveApplicationMapperUntouched() {
        ObjectMapper application = new ObjectMapper();
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ObjectMapper.class, () -> application);
            configure(context, Map.of(FORMAT, "yyyyMMdd"));
            assertSame(application, context.getBean(ObjectMapper.class));
            assertInstanceOf(StdDateFormat.class, application.getDateFormat());
        }
    }

    @Test
    void shouldReadConfiguredJavaTimeOutputAndRetainIsoInput() throws Exception {
        ObjectMapper mapper = mapper(Map.of(
                "spring.jackson.module.java-time.local-date-pattern", "dd.MM.yyyy",
                "spring.jackson.module.java-time.local-date-time-pattern", "dd.MM.yyyy HH:mm:ss",
                "spring.jackson.module.java-time.local-time-pattern", "HHmmss"));
        LocalDateTime value = LocalDateTime.of(2024, 6, 3, 12, 34, 56);
        assertEquals("\"03.06.2024 12:34:56\"", mapper.writeValueAsString(value));
        assertEquals(value, mapper.readValue(mapper.writeValueAsString(value), LocalDateTime.class));
        assertEquals(value.toLocalDate(), mapper.readValue(mapper.writeValueAsString(value.toLocalDate()), LocalDate.class));
        assertEquals(value.toLocalTime(), mapper.readValue(mapper.writeValueAsString(value.toLocalTime()), LocalTime.class));
        assertEquals(value, mapper.readValue("\"2024-06-03T12:34:56\"", LocalDateTime.class));
    }

    private record Dated(@JsonFormat(pattern = "yyyyMMdd") LocalDate date) {
    }

    @Test
    void shouldKeepFieldFormatAheadOfModulePattern() throws Exception {
        ObjectMapper mapper = mapper(Map.of("spring.jackson.module.java-time.local-date-pattern", "dd.MM.yyyy"));
        Dated value = new Dated(LocalDate.of(2024, 6, 3));
        assertEquals("{\"date\":\"20240603\"}", mapper.writeValueAsString(value));
        assertEquals(value, mapper.readValue("{\"date\":\"20240603\"}", Dated.class));
    }

    private ObjectMapper mapper(Map<String, Object> properties) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            configure(context, properties);
            return context.getBean(ObjectMapper.class);
        }
    }

    private void configure(AnnotationConfigApplicationContext context, Map<String, Object> properties) {
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
        context.register(JacksonModuleAutoConfiguration.class, Jackson2ObjectMapperBuilderCustomizerAutoConfiguration.class,
                JacksonAutoConfiguration.class);
        context.refresh();
    }

    public static class CustomFormat extends SimpleDateFormat {
        @Serial
        private static final long serialVersionUID = 1L;

        public CustomFormat() {
            super("dd.MM.yyyy");
        }
    }
}
