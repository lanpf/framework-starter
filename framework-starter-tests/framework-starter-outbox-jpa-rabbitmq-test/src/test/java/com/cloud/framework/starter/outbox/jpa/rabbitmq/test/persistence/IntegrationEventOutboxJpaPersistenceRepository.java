package com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence;

import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.OutboxBacklog;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
public class IntegrationEventOutboxJpaPersistenceRepository implements OutboxClaimRepository {
    private final IntegrationEventOutboxJpaRepository repository;
    private final IntegrationEventOutboxJpaPersistenceMapper mapper;

    private final EntityManager entityManager;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void saveAll(List<IntegrationEventOutboxEnvelope> events) {
        events.stream().map(mapper::toDataObject).forEach(entityManager::persist);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<OutboxBacklog> backlog() {
        return Optional.of(new OutboxBacklog(repository.countBatches(OutboxStatus.PENDING),
                repository.countBatches(OutboxStatus.PUBLISHING), repository.countBatches(OutboxStatus.FAILED),
                repository.oldest(OutboxStatus.PENDING)));
    }

    @Override
    public Optional<OutboxClaim> prepareClaim(String batchId, String token) {
        return repository.prepareClaim(batchId, token, OutboxStatus.PENDING);
    }

    @Override
    public List<IntegrationEventOutboxEnvelope> findByBatchId(String batchId) {
        return this.repository.findByBatchIdOrderByBatchSequenceAsc(batchId).stream()
                .map(this.mapper::toEnvelope)
                .toList();
    }

    @Override
    public List<String> findBatchIdsByStatusAndRetryCountLessThan(
            OutboxStatus status,
            Integer retryCount,
            Integer limit
    ) {
        return this.repository.findBatchIdsByStatusAndRetryCountLessThan(
                status,
                retryCount,
                PageRequest.of(0, limit)
        );
    }

    @Override
    public boolean hasInconsistentBatches() {
        return !repository.findInconsistentBatchIds(
                OutboxStatus.PENDING, OutboxStatus.PUBLISHING, Integer.MAX_VALUE, PageRequest.of(0, 1)).isEmpty();
    }

    @Override
    public List<OutboxClaim> findExpiredClaims(Instant before, int limit) {
        return repository.findExpiredClaims(OutboxStatus.PUBLISHING, before, Integer.MAX_VALUE,
                PageRequest.of(0, limit));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claim(OutboxClaim claim, Instant publishingAt) {
        int updated = repository.claim(claim.batchId(), claim.token(), claim.retryCount(), publishingAt,
                OutboxStatus.PENDING, OutboxStatus.PUBLISHING);
        return verifyBatch(claim, updated);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean complete(OutboxClaim claim, Instant publishedAt) {
        int updated = repository.finish(claim.batchId(), claim.token(), claim.retryCount(), OutboxStatus.PUBLISHING,
                OutboxStatus.PUBLISHED, publishedAt, publishedAt, null, claim.retryCount(), null);
        return verifyBatch(claim, updated);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean fail(OutboxClaim claim, Instant failedAt, OutboxFailure reason, int maxRetryCount) {
        OutboxStatus result = reason.nextStatus(claim, maxRetryCount);
        int updated = repository.finish(claim.batchId(), claim.token(), claim.retryCount(), OutboxStatus.PUBLISHING,
                result, failedAt, null, result == OutboxStatus.FAILED ? failedAt : null,
                reason.nextRetryCount(claim), reason.name());
        return verifyBatch(claim, updated);
    }

    private boolean verifyBatch(OutboxClaim claim, int updated) {
        if (updated == 0) {
            return false;
        }
        if (updated != claim.size() || updated != repository.countByBatchId(claim.batchId())) {
            throw new IllegalStateException("Outbox transition must affect the entire batch.");
        }
        return true;
    }
}
