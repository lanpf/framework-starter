package com.cloud.framework.starter.audit.actuator;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Only diagnostic messages are aggregated. Recording and counters remain per call. */
final class AuditFailureLog {
    private static final Logger LOG = LoggerFactory.getLogger(AuditInterceptor.class);
    private static final int MAX_TYPES = 32;
    private final Map<Key, Window> windows = new HashMap<>();

    synchronized void report(String stage, Class<? extends Exception> type, long now) {
        Key key = new Key(stage, type.getName());
        if (windows.size() >= MAX_TYPES && !windows.containsKey(key)) {
            key = new Key(stage, "other");
        }
        Window window = windows.computeIfAbsent(key, unused -> new Window());
        window.count++;
        long elapsed = window.first ? 0 : now - window.start;
        if (!window.first && elapsed < TimeUnit.MINUTES.toNanos(1)) {
            return;
        }
        long count = window.count;
        window.start = now;
        window.count = 0;
        window.first = false;
        LOG.error("Method audit failed. stage={} type={} outcome=failure count={} windowMs={}",
                stage, key.type(), count, TimeUnit.NANOSECONDS.toMillis(elapsed));
    }

    private record Key(String stage, String type) {}

    private static final class Window {
        private boolean first = true;
        private long start;
        private long count;
    }
}
