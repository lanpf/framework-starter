package com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence;

import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IntegrationEventOutboxJpaRepository extends JpaRepository<IntegrationEventOutboxDO, String> {
    List<IntegrationEventOutboxDO> findByBatchIdOrderByBatchSequenceAsc(String batchId);

    @Query("""
            select o.batchId
              from IntegrationEventOutboxDO o
             where o.status = :status and o.claimToken is null
             group by o.batchId
            having count(o) = (select count(b) from IntegrationEventOutboxDO b where b.batchId = o.batchId)
               and count(o.retryCount) = count(o) and min(o.retryCount) >= 0
               and min(o.retryCount) = max(o.retryCount) and max(o.retryCount) < :retryCount
             order by min(o.updatedAt), o.batchId
            """)
    List<String> findBatchIdsByStatusAndRetryCountLessThan(
            @Param("status") OutboxStatus status,
            @Param("retryCount") Integer retryCount,
            Pageable pageable
    );

    @Query("""
            select new com.cloud.framework.starter.outbox.persistence.OutboxClaim(
                o.batchId, :token, count(o), min(o.retryCount))
            from IntegrationEventOutboxDO o
            where o.batchId = :batchId
            group by o.batchId
            having count(o) = sum(case when o.status = :pending and o.claimToken is null then 1 else 0 end)
               and count(o.retryCount) = count(o) and min(o.retryCount) >= 0
               and min(o.retryCount) = max(o.retryCount)
            """)
    Optional<OutboxClaim> prepareClaim(@Param("batchId") String batchId, @Param("token") String token,
            @Param("pending") OutboxStatus pending);

    @Query("select count(distinct o.batchId) from IntegrationEventOutboxDO o where o.status = :status")
    long countBatches(@Param("status") OutboxStatus status);

    @Query("select min(o.createdAt) from IntegrationEventOutboxDO o where o.status = :status")
    Instant oldest(@Param("status") OutboxStatus status);

    long countByBatchId(String batchId);

    @Query("""
            select new com.cloud.framework.starter.outbox.persistence.OutboxClaim(
                    o.batchId, min(o.claimToken), count(o), min(o.retryCount))
              from IntegrationEventOutboxDO o
             where o.status = :status and o.updatedAt < :cutoff and o.retryCount < :maxRetries
             group by o.batchId
            having count(o) = (select count(b) from IntegrationEventOutboxDO b where b.batchId = o.batchId)
               and count(o.claimToken) = count(o) and min(o.claimToken) = max(o.claimToken)
               and length(trim(min(o.claimToken))) > 0
               and count(o.retryCount) = count(o) and min(o.retryCount) >= 0
               and min(o.retryCount) = max(o.retryCount)
             order by min(o.updatedAt), o.batchId
            """)
    List<OutboxClaim> findExpiredClaims(@Param("status") OutboxStatus status,
            @Param("cutoff") Instant cutoff, @Param("maxRetries") int maxRetries, Pageable page);

    @Query("""
            select o.batchId from IntegrationEventOutboxDO o
             where o.status in (:pending, :publishing)
               and (o.retryCount is null or o.retryCount < 0 or o.retryCount = :maxRetries
                or (o.status = :pending and o.claimToken is not null)
                or (o.status = :publishing and (o.claimToken is null or trim(o.claimToken) = '' or o.updatedAt is null))
                or exists (select 1 from IntegrationEventOutboxDO b where b.batchId = o.batchId
                    and (b.status is null or b.status <> o.status or b.retryCount <> o.retryCount
                         or b.claimToken <> o.claimToken)))
             order by o.batchId
            """)
    List<String> findInconsistentBatchIds(@Param("pending") OutboxStatus pending,
            @Param("publishing") OutboxStatus publishing, @Param("maxRetries") int maxRetries, Pageable page);

    @Modifying
    @Query("""
            update IntegrationEventOutboxDO o
               set o.status = :publishing, o.claimToken = :token, o.updatedAt = :now
             where o.batchId = :batchId and o.status = :pending
               and o.claimToken is null and o.retryCount = :retries
            """)
    int claim(@Param("batchId") String batchId, @Param("token") String token,
            @Param("retries") int retries, @Param("now") Instant now,
            @Param("pending") OutboxStatus pending, @Param("publishing") OutboxStatus publishing);

    @Modifying
    @Query("""
            update IntegrationEventOutboxDO o
               set o.status = :result, o.claimToken = null, o.updatedAt = :now,
                   o.publishedAt = :publishedAt, o.failedAt = :failedAt,
                   o.retryCount = :nextRetries, o.lastError = :reason
             where o.batchId = :batchId and o.status = :publishing
               and o.claimToken = :token and o.retryCount = :retries
            """)
    int finish(@Param("batchId") String batchId, @Param("token") String token,
            @Param("retries") int retries, @Param("publishing") OutboxStatus publishing,
            @Param("result") OutboxStatus result, @Param("now") Instant now,
            @Param("publishedAt") Instant publishedAt, @Param("failedAt") Instant failedAt,
            @Param("nextRetries") int nextRetries, @Param("reason") String reason);
}
