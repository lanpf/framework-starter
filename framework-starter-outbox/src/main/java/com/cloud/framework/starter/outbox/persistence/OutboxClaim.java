package com.cloud.framework.starter.outbox.persistence;

import com.cloud.framework.kernel.validation.Require;

/** One attempt on an immutable batch. Never reuse the token, even with a fixed clock. */
public record OutboxClaim(String batchId, String token, Long size, Integer retryCount) {
    public OutboxClaim {
        Require.notBlank(batchId, "Outbox claim batch ID must not be blank.");
        Require.notBlank(token, "Outbox claim token must not be blank.");
        Require.positive(size, "Outbox claim size must be positive.");
        Require.state(retryCount != null && retryCount >= 0, "Outbox retry count must be nonnegative.");
    }
}
