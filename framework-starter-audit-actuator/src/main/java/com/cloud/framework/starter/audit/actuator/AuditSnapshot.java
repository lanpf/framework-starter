package com.cloud.framework.starter.audit.actuator;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 仅复制声明字段中的数据值。不反射遍历业务对象，也不调用未知类型的 toString。 */
final class AuditSnapshot {
    private static final int MAX_DEPTH = 32;
    private static final int MAX_VALUES = 1024;
    private static final int MAX_CHARS = 16384;

    private final AuditValueProtector protector;
    private int remainingValues = MAX_VALUES;
    private int remainingChars = MAX_CHARS;

    AuditSnapshot(AuditValueProtector protector) {
        this.protector = protector;
    }

    String text(String field, String value) {
        Require.state(value != null && value.length() <= remainingChars, "Audit text exceeds snapshot limit");
        String safe = protector.protect(field, value);
        Require.state(safe != null && safe.length() <= remainingChars, "Invalid protected audit text");
        safe = AuditText.mask(safe);
        remainingChars -= Math.max(value.length(), safe.length());
        Require.state(remainingChars >= 0, "Audit text exceeds snapshot limit");
        return safe;
    }

    Object field(String name, Object value) {
        return copy(name, value, 0);
    }

    private static String numericText(Number number) {
        String raw = number.toString();
        if (number instanceof Double || number instanceof Float || number instanceof BigDecimal) {
            if (Double.isFinite(number.doubleValue())) {
                BigDecimal decimal = new BigDecimal(raw);
                // Expand only plausible identifier lengths, never an arbitrary exponent.
                long digits = (long) decimal.precision() - decimal.scale();
                if (digits >= 11 && digits <= 19) {
                    return decimal.toPlainString();
                }
            }
        }
        return raw;
    }

    private Object copy(String field, Object value, int depth) {
        Require.state(--remainingValues >= 0, "Audit snapshot exceeds value limit");
        if (AuditText.sensitive(field)) {
            return "***";
        }
        if (value instanceof CharSequence chars) {
            Require.state(chars.length() <= remainingChars, "Audit text exceeds snapshot limit");
            return text(field, chars.toString());
        }
        if (value instanceof Number number && (number instanceof Long || number instanceof Integer
                || number instanceof Short || number instanceof Byte || number instanceof Double || number instanceof Float
                || number.getClass() == BigInteger.class || number.getClass() == BigDecimal.class)) {
            String raw = numericText(number);
            String masked = text(field, raw);
            return raw.equals(masked) ? number : masked;
        }
        Require.state(depth <= MAX_DEPTH, "Audit value is cyclic or exceeds nesting limit");
        if (value == null || value instanceof Boolean || value instanceof Character
                || value instanceof UUID
                || value.getClass().getPackageName().equals("java.time")) {
            return value;
        }
        if (value instanceof Enum<?> constant) {
            return text(field, constant.name());
        }
        if (value instanceof Date date) {
            return date.toInstant();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> fields = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                Require.state(key instanceof String, "Audit map requires string keys");
                String name = (String) key;
                String safeKey = text("mapKey", name);
                Require.state(!fields.containsKey(safeKey), "Duplicate protected audit key");
                fields.put(safeKey, copy(name, item, depth + 1));
            });
            return Collections.unmodifiableMap(fields);
        }
        if (value instanceof char[] || value instanceof byte[]) {
            return "***";
        }
        List<Object> elements = new ArrayList<>();
        if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                elements.add(copy(field, item, depth + 1));
            }
        } else if (value.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(value); i++) {
                elements.add(copy(field, Array.get(value, i), depth + 1));
            }
        } else {
            throw FrameworkException.illegalArgument("Select individual audit fields instead of a whole object");
        }
        return Collections.unmodifiableList(elements);
    }
}
