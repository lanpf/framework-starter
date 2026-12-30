package com.cloud.framework.starter.audit.failure;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.kernel.error.BaseException;
import com.cloud.framework.ratelimiter.RateLimiter;
import com.cloud.framework.ratelimiter.local.IntervalRateLimiter;
import com.cloud.framework.starter.audit.failure.AuditFailure.Stage;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 先逐次计量，再按策略独立限频。日志后端负责异步输出。 */
@Slf4j
@RequiredArgsConstructor
public final class DefaultAuditFailureHandler implements AuditFailureHandler {
    private static final Duration INTERVAL = Duration.ofMinutes(1);
    private static final int MAX_KEYS = 32;
    private static final String MESSAGE = "Method audit failed. policy={} stage={} source={} type={} outcome={}";

    private final MeterRegistry meters;
    private final RateLimiter<Key> bestEffort = new IntervalRateLimiter<>(INTERVAL, MAX_KEYS);
    private final RateLimiter<Key> required = new IntervalRateLimiter<>(INTERVAL, MAX_KEYS);

    @Override
    public void handle(AuditFailure failure) {
        boolean required = failure.policy() == AuditPolicy.REQUIRED;
        boolean blocked = required && failure.stage() == Stage.BEFORE_INVOKE;
        if (meters != null) {
            String stage = failure.stage().name().toLowerCase(Locale.ROOT);
            increment("framework.audit.failures", "policy", required ? "required" : "best_effort", "stage", stage);
            if (blocked) {
                increment("framework.audit.blocked", "stage", stage);
            }
        }

        Key key = new Key(failure.stage(), failure.source(), type(failure.cause()));
        RateLimiter<Key> limiter = required ? this.required : bestEffort;
        if (!limiter.tryAcquire(key)) {
            return;
        }
        try {
            if (required) {
                log.error(MESSAGE, failure.policy(), key.stage(), key.source(), key.type(), blocked ? "BLOCKED" : "REPORTED");
            } else {
                log.warn(MESSAGE, failure.policy(), key.stage(), key.source(), key.type(), "DEGRADED");
            }
        } catch (RuntimeException ignored) {
            // 不递归报告日志后端故障，也不退还许可。
        }
    }

    private void increment(String name, String... tags) {
        try {
            meters.counter(name, tags).increment();
        } catch (RuntimeException ignored) {
            // 单个指标异常不能中断其他计数或诊断。
        }
    }

    private static String type(Throwable cause) {
        if (cause instanceof BaseException error) {
            return error.getErrorCode();
        }
        return cause == null ? "unknown" : cause.getClass().getName();
    }

    private record Key(Stage stage, String source, String type) {}
}
