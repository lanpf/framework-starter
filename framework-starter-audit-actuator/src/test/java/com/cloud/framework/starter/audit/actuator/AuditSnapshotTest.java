package com.cloud.framework.starter.audit.actuator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloud.framework.kernel.error.FrameworkException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuditSnapshotTest {
    private final AuditSnapshot freezer = new AuditSnapshot((field, value) -> value);

    @Test
    void shouldDetachMutableElementsAndPreserveNullValues() {
        Date date = new Date(0);
        int[] numbers = {1, 2};
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("items", List.of(date, numbers));
        source.put("absent", null);
        Map<?, ?> snapshot = (Map<?, ?>) freezer.field("sample", source);
        date.setTime(100);
        numbers[0] = 42;
        source.clear();
        assertEquals(2, snapshot.size());
        List<?> items = (List<?>) snapshot.get("items");
        assertEquals(List.of(Instant.EPOCH, List.of(1, 2)), items);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertThrows(UnsupportedOperationException.class, items::clear);
    }

    @ParameterizedTest
    @ValueSource(strings = {"password", "access_token", "Authorization", "privateKey", "bankCard",
            "phoneNumber", "id_card", "email", "address", "cookie", "certificate", "fingerprint"})
    void shouldRedactNestedSensitiveFields(String key) {
        assertEquals(List.of(Map.of(key, "***")), freezer.field("sample", List.of(Map.of(key, "private-test-marker"))));
    }

    @Test
    void shouldRejectCyclesAndOpaqueObjects() {
        List<Object> cyclic = new ArrayList<>();
        cyclic.add(cyclic);
        assertThrows(FrameworkException.class, () -> freezer.field("sample", cyclic));
        assertThrows(FrameworkException.class, () -> freezer.field("sample", new Object()));
    }

    @Test
    void shouldMaskSecretsInFreeTextAndKeepOrdinaryNames() {
        assertEquals("call 138****1234 or ***@***", freezer.field("message", "call 13800001234 or a@example.org"));
        assertEquals("110***********001X", freezer.field("id", "11010119900101001X"));
        assertEquals("****1234", freezer.field("x", "6222 2222 2222 1234"));
        assertEquals("***", freezer.field("x", "Bearer private-test-marker"));
        assertEquals("***", freezer.field("x", "password=private-test-marker"));
        assertEquals("***", freezer.field("x", "private-test-marker".toCharArray()));
        assertEquals("safe", freezer.field("monkey", new StringBuilder("safe")));
        assertEquals("138****1234", freezer.field("id", 13800001234L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"accessKey=value", "privateKey=value", "credential=value", "ACCESS_KEY: value",
            "signing-key = value", "credentials：value", "身份证号为非标准格式", "详细地址：示例",
            "note: \"private_key\":\"value\"", "密钥=value"})
    void shouldProtectSensitiveAssignmentsInOrdinaryText(String value) {
        assertEquals("***", freezer.field("reason", value));
    }

    @Test
    void shouldApplyProtectionToNumericValuesWithoutChangingOrdinaryTypes() {
        assertEquals("138****1234", freezer.field("note", 13800001234.0));
        assertEquals("****1234", freezer.field("note", new java.math.BigDecimal("6.222222222221234E+15")));
        assertEquals(2.5f, freezer.field("value", 2.5f));
        assertEquals("monkey=fruit", freezer.field("note", "monkey=fruit"));
        AuditSnapshot custom = new AuditSnapshot((field, value) -> "hidden");
        assertEquals("hidden", custom.field("note", 1.5f));
    }

    @Test
    void shouldBoundAggregateSizeAndProtectMapKeys() {
        assertEquals(Map.of("138****1234", "***@***"), freezer.field("data", Map.of("13800001234", "a@example.org")));
        assertThrows(FrameworkException.class, () -> freezer.field("message", "a".repeat(16385)));
        assertThrows(FrameworkException.class, () -> freezer.field("items", new int[1025]));
    }
}
