package com.cloud.framework.starter.outbox.persistence;

import com.cloud.framework.kernel.error.FrameworkException;
import java.time.Instant;
import java.util.List;

public interface IntegrationEventOutboxEnvelopePersistenceRepository {
    /** Insert the whole immutable batch in the caller transaction. */
    void saveAll(List<IntegrationEventOutboxEnvelope> events);

    /** Return the complete batch in ascending batchSequence order. */
    List<IntegrationEventOutboxEnvelope> findByBatchId(String batchId);

    /** Stable order by oldest update, then batch ID. */
    List<String> findBatchIdsByStatusAndRetryCountLessThan(
            OutboxStatus status,
            Integer retryCount,
            Integer limit
    );

    /** @deprecated Use the token-checked transitions on {@link OutboxClaimRepository}. */
    @Deprecated
    default List<String> findBatchIdsByStatusAndUpdatedBeforeAndRetryCountLessThan(
            OutboxStatus status,
            Instant updatedBefore,
            Integer retryCount,
            Integer limit
    ) {
        throw FrameworkException.illegalState("Use OutboxClaimRepository for atomic batch transitions.");
    }

    /** @deprecated Use the token-checked transitions on {@link OutboxClaimRepository}. */
    @Deprecated
    default Integer markPublishingByBatchId(String batchId, Instant publishingAt) {
        throw FrameworkException.illegalState("Use OutboxClaimRepository for atomic batch transitions.");
    }

    /** @deprecated Use the token-checked transitions on {@link OutboxClaimRepository}. */
    @Deprecated
    default Integer markPublishedByBatchId(String batchId, Instant publishedAt) {
        throw FrameworkException.illegalState("Use OutboxClaimRepository for atomic batch transitions.");
    }

    /** @deprecated Use the token-checked transitions on {@link OutboxClaimRepository}. */
    @Deprecated
    default Integer restorePendingByBatchId(String batchId, Instant publishingAt, Instant pendingAt) {
        throw FrameworkException.illegalState("Use OutboxClaimRepository for atomic batch transitions.");
    }

    /** @deprecated Use the token-checked transitions on {@link OutboxClaimRepository}. */
    @Deprecated
    default Integer restoreExpiredPublishingByBatchId(String batchId, Instant publishingBefore, Instant pendingAt) {
        throw FrameworkException.illegalState("Use OutboxClaimRepository for atomic batch transitions.");
    }

    /** @deprecated Use the token-checked transitions on {@link OutboxClaimRepository}. */
    @Deprecated
    default void markPublishFailedByBatchId(
            String batchId,
            Instant failedAt,
            String lastError,
            Integer maxRetryCount
    ) {
        throw FrameworkException.illegalState("Use OutboxClaimRepository for atomic batch transitions.");
    }
}
