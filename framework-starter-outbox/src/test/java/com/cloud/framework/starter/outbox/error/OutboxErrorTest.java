package com.cloud.framework.starter.outbox.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OutboxErrorTest {
    @Test
    void shouldReserveTheFirstOutboxCodeForInvalidEnvelopes() {
        assertThat(OutboxError.values()).containsExactly(OutboxError.ENVELOPE_INVALID);
        assertThat(OutboxError.ENVELOPE_INVALID.getErrorCode()).isEqualTo("100500");
        assertThat(OutboxError.ENVELOPE_INVALID.getErrorMessage()).isEqualTo("FRAMEWORK: Outbox envelope is invalid");
    }
}
