package com.cloud.framework.starter.outbox.jpa.rabbitmq.test.persistence;

import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
public class IntegrationEventOutboxDO {
    @Id
    private String eventId;

    private String eventType;

    private String batchId;

    private Integer batchSequence;

    private String aggregateType;

    private String aggregateId;

    @Column(columnDefinition = "timestamp(9) with time zone")
    private Instant occurredAt;

    @Lob
    private String payload;

    @Enumerated(EnumType.STRING)
    private OutboxStatus status;

    private Integer retryCount;

    private String claimToken;

    private Instant publishedAt;

    private Instant failedAt;

    private String lastError;

    private Instant createdAt;

    private Instant updatedAt;
}
