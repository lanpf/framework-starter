package com.cloud.framework.starter.audit.failure;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.ratelimiter.RateLimiter;
import com.cloud.framework.ratelimiter.local.IntervalRateLimiter;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;

/** 隔离诊断处理器故障。兜底不重入处理器或指标后端。 */
@Slf4j
public final class AuditFailureFallback {
    private final RateLimiter<Key> limiter = new IntervalRateLimiter<>(Duration.ofMinutes(1), 32);

    public void report(AuditFailureHandler handler, AuditFailure failure) {
        try {
            handler.handle(failure);
        } catch (RuntimeException diagnostic) {
            reportSafely(failure, diagnostic);
        }
    }

    private void reportSafely(AuditFailure failure, RuntimeException diagnostic) {
        try {
            String type = failure.cause() == null ? "unknown" : failure.cause().getClass().getName();
            Key key = new Key(failure.policy(), failure.stage(), failure.source(), type, diagnostic.getClass().getName());
            if (limiter.tryAcquire(key)) {
                log.error("Audit diagnostic failed. policy={} stage={} source={} type={} handlerError={} outcome=HANDLER_FAILED",
                        key.policy(), key.stage(), key.source(), key.type(), key.handlerError());
            }
        } catch (RuntimeException ignored) {
            // 最后一道诊断失败时保留原始业务结果及审计失败策略。
        }
    }

    private record Key(AuditPolicy policy, AuditFailure.Stage stage, String source, String type, String handlerError) {}
}
