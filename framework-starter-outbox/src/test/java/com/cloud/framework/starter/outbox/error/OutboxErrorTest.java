package com.cloud.framework.starter.outbox.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OutboxErrorTest {
    @Test
    void shouldKeepPublishedErrorCodesStableAndUnique() {
        assertThat(OutboxError.SERIALIZATION_FAILED.getErrorCode()).isEqualTo("100500");
        assertThat(OutboxError.SERIALIZATION_FAILED.getErrorMessage()).isEqualTo("FRAMEWORK: Outbox event serialization failed");
        assertThat(OutboxError.DESERIALIZATION_FAILED.getErrorCode()).isEqualTo("100501");
        assertThat(OutboxError.DESERIALIZATION_FAILED.getErrorMessage()).isEqualTo("FRAMEWORK: Outbox event deserialization failed");
        assertThat(OutboxError.BATCH_AGGREGATE_MISMATCH.getErrorCode()).isEqualTo("100502");
        assertThat(OutboxError.BATCH_AGGREGATE_MISMATCH.getErrorMessage()).isEqualTo("FRAMEWORK: Outbox batch contains multiple aggregates");
        assertThat(OutboxError.STATE_UPDATE_FAILED.getErrorCode()).isEqualTo("100503");
        assertThat(OutboxError.STATE_UPDATE_FAILED.getErrorMessage()).isEqualTo("FRAMEWORK: Outbox state update failed");
        assertThat(OutboxError.values()).extracting(OutboxError::getErrorCode).doesNotHaveDuplicates();
    }
}
