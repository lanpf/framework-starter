package com.cloud.framework.starter.outbox.persistence;

import com.cloud.framework.kernel.validation.Require;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.aop.support.AopUtils;
import org.springframework.util.ClassUtils;

/**
 * Each transition commits in a separate short transaction. Match the entire batch and
 * retry count. Return false for zero matches and roll back any partial match.
 * saveAll joins the caller transaction and must never overwrite an existing event.
 */
public interface OutboxClaimRepository extends IntegrationEventOutboxEnvelopePersistenceRepository {
    /** Optional telemetry projection. Empty means unsupported, never a zero backlog. */
    default Optional<OutboxBacklog> backlog() {
        return Optional.empty();
    }

    /**
     * Project count and consistent retry count without loading payloads. Return empty unless
     * every row is PENDING with no owner. Claim still performs the atomic ownership check.
     */
    Optional<OutboxClaim> prepareClaim(String batchId, String token);

    /**
     * Exclude inconsistent batches before applying the limit. Sort by oldest update then
     * batch ID. A partially published batch must never be selected as a pending subset.
     */
    @Override
    List<String> findBatchIdsByStatusAndRetryCountLessThan(OutboxStatus status, Integer retryCount, Integer limit);

    /** Optional bounded diagnostic for inconsistent active batches excluded from recovery. */
    default boolean hasInconsistentBatches() {
        return false;
    }

    /** PENDING -> PUBLISHING. Persist the fresh token on every row. */
    boolean claim(OutboxClaim claim, Instant publishingAt);

    /** Only the matching PUBLISHING token may complete the batch. */
    boolean complete(OutboxClaim claim, Instant publishedAt);

    /** Match PUBLISHING and token. Clear ownership, apply reason and retry outcome atomically. */
    boolean fail(OutboxClaim claim, Instant failedAt, OutboxFailure reason, int maxRetryCount);

    /** Exclude mixed or ownerless claims before paging. Order whole expired claims by lease start and batch ID. */
    List<OutboxClaim> findExpiredClaims(Instant before, int limit);

    static OutboxClaimRepository require(IntegrationEventOutboxEnvelopePersistenceRepository repository) {
        Require.state(repository instanceof OutboxClaimRepository,
                "Reliable Outbox requires an OutboxClaimRepository with atomic token checks.");
        // Reject old adapters at assembly, before a committed batch depends on them.
        Class<?> target = AopUtils.getTargetClass(repository);
        Require.state(ClassUtils.getMethod(target, "prepareClaim", String.class, String.class)
                        .getDeclaringClass() != OutboxClaimRepository.class,
                "Reliable Outbox requires a metadata-only prepareClaim implementation.");
        return (OutboxClaimRepository) repository;
    }
}
