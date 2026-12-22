package com.cloud.framework.starter.outbox.persistence;

/** Safe persisted reasons. Immediate retries have their own Spring Retry budget. */
public enum OutboxFailure {
    SIGNAL_FAILED,
    FALLBACK_FAILED,
    LEASE_EXPIRED,
    RETRY_LIMIT_REACHED,
    BATCH_TOO_LARGE;

    public int nextRetryCount(OutboxClaim claim) {
        return switch (this) {
            case FALLBACK_FAILED, LEASE_EXPIRED -> Math.incrementExact(claim.retryCount());
            default -> claim.retryCount();
        };
    }

    public OutboxStatus nextStatus(OutboxClaim claim, int maxRetryCount) {
        if (this == RETRY_LIMIT_REACHED || this == BATCH_TOO_LARGE) {
            return OutboxStatus.FAILED;
        }
        return nextRetryCount(claim) >= maxRetryCount ? OutboxStatus.FAILED : OutboxStatus.PENDING;
    }
}
