package com.cloud.framework.starter.domain.eventstore.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DomainEventStoreErrorTest {
    @Test
    void shouldKeepPublishedErrorCodesStableAndUnique() {
        assertThat(DomainEventStoreError.SERIALIZATION_FAILED.getErrorCode()).isEqualTo("100520");
        assertThat(DomainEventStoreError.SERIALIZATION_FAILED.getErrorMessage()).isEqualTo("FRAMEWORK: Domain event serialization failed");
        assertThat(DomainEventStoreError.values()).extracting(DomainEventStoreError::getErrorCode).doesNotHaveDuplicates();
    }
}
