package com.cloud.framework.starter.outbox.reliable;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class IntegrationEventOutboxFallbackPublisherTest {
    private static final Instant NOW = Instant.parse("2026-07-21T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private final OutboxClaimRepository repository = mock(OutboxClaimRepository.class);
    private final IntegrationEventOutboxPublisher publisher = mock(IntegrationEventOutboxPublisher.class);
    private final IntegrationEventOutboxProperties properties = new IntegrationEventOutboxProperties();
    private final AtomicLong nanos = new AtomicLong();
    private final IntegrationEventOutboxFallbackPublisher fallback =
            new IntegrationEventOutboxFallbackPublisher(repository, publisher, CLOCK, properties, nanos::get);

    @Test
    void shouldRecoverBeforePublishingAndContinueAfterAnIndependentFailure() {
        OutboxClaim expired = new OutboxClaim("batch", "old", 2L, 0);
        Instant cutoff = NOW.minusSeconds(300);
        properties.getRecovery().setMaxBatchSize(2);
        when(repository.findExpiredClaims(cutoff, 2)).thenReturn(List.of(expired));
        when(repository.fail(expired, NOW, OutboxFailure.LEASE_EXPIRED, 3)).thenReturn(true);
        when(repository.findBatchIdsByStatusAndRetryCountLessThan(OutboxStatus.PENDING, Integer.MAX_VALUE, 2))
                .thenReturn(List.of("first", "batch"));
        when(publisher.publishForRecovery(eq("first"), eq(3), any())).thenThrow(new IllegalStateException("broker"));
        fallback.publish(10, 3);
        InOrder order = inOrder(repository, publisher);
        order.verify(repository).fail(expired, NOW, OutboxFailure.LEASE_EXPIRED, 3);
        order.verify(repository).findBatchIdsByStatusAndRetryCountLessThan(OutboxStatus.PENDING, Integer.MAX_VALUE, 2);
        order.verify(publisher).publishForRecovery(eq("first"), eq(3), any());
        order.verify(publisher).publishForRecovery(eq("batch"), eq(3), any());
    }

    @Test
    void shouldStopBeforeStartingAnotherBatchAndResumeOnNextInvocation() {
        properties.getRecovery().setMaxRunMillis(1L);
        properties.getRecovery().setSendReserveMillis(0L);
        when(repository.findBatchIdsByStatusAndRetryCountLessThan(OutboxStatus.PENDING, Integer.MAX_VALUE, 2))
                .thenReturn(List.of("first", "second")).thenReturn(List.of("second"));
        when(publisher.publishForRecovery(eq("first"), eq(3), any())).thenAnswer(invocation -> {
            nanos.set(1_000_000L);
            return true;
        });
        fallback.publish(2, 3);
        InOrder order = inOrder(publisher);
        order.verify(publisher).publishForRecovery(eq("first"), eq(3), any());
        order.verifyNoMoreInteractions();
        fallback.publish(2, 3);
        order.verify(publisher).publishForRecovery(eq("second"), eq(3), any());
    }

    @Test
    void shouldRejectInvalidArgumentsBeforeScanning() {
        assertThatThrownBy(() -> fallback.publish(null, 3)).isInstanceOf(FrameworkException.class);
        assertThatThrownBy(() -> fallback.publish(1, 0)).isInstanceOf(FrameworkException.class);
        verifyNoInteractions(repository, publisher);
    }

    @Test
    void shouldKeepRecoveredBatchesWhenInconsistencyProbeFails() {
        when(repository.findBatchIdsByStatusAndRetryCountLessThan(OutboxStatus.PENDING, Integer.MAX_VALUE, 1))
                .thenReturn(List.of("ready"));
        when(publisher.publishForRecovery(eq("ready"), eq(3), any())).thenReturn(true);
        when(repository.hasInconsistentBatches()).thenThrow(new IllegalStateException("unavailable"));
        fallback.publish(1, 3);
        InOrder order = inOrder(repository, publisher);
        order.verify(publisher).publishForRecovery(eq("ready"), eq(3), any());
        order.verify(repository).hasInconsistentBatches();
    }

    @Test
    void shouldSkipEmptyPages() {
        fallback.publish(2, 3);
        verifyNoInteractions(publisher);
    }
}
