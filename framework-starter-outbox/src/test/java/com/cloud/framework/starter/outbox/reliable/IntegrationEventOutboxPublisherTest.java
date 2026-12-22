package com.cloud.framework.starter.outbox.reliable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.TestIntegrationEvent;
import com.cloud.framework.starter.outbox.error.OutboxError;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
import com.cloud.framework.starter.outbox.persistence.mapstruct.IntegrationEventOutboxPayloadConverter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class IntegrationEventOutboxPublisherTest {
    private static final Instant NOW = Instant.parse("2026-07-21T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final OutboxClaimRepository repository = mock(OutboxClaimRepository.class);
    private final IntegrationEventOutboxPayloadConverter converter = mock(IntegrationEventOutboxPayloadConverter.class);
    private final IntegrationEventPublisher eventPublisher = mock(IntegrationEventPublisher.class);
    private final IntegrationEventOutboxPublisher publisher =
            new IntegrationEventOutboxPublisher(repository, converter, eventPublisher, CLOCK);
    private final ArgumentCaptor<OutboxClaim> claims = ArgumentCaptor.forClass(OutboxClaim.class);

    @Test
    void shouldKeepCompletionWhenMonitoringFails() {
        prepareBatch();
        when(repository.complete(any(), eq(NOW))).thenReturn(true);
        OutboxMonitor.Sink sink = mock(OutboxMonitor.Sink.class);
        doThrow(new IllegalStateException()).when(sink).count(any());
        publisher.setMonitor(new OutboxMonitor(sink));

        assertThat(publisher.publish("batch-1")).isTrue();
        verify(repository, never()).fail(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void shouldPublishAndMarkWholeBatchWithSameClaim() {
        IntegrationEventOutboxEnvelope first = envelope("event-1", 0);
        IntegrationEventOutboxEnvelope second = envelope("event-2", 1);
        IntegrationEvent firstEvent = event("event-1");
        IntegrationEvent secondEvent = event("event-2");
        prepareClaim(2);
        when(repository.findByBatchId("batch-1")).thenReturn(List.of(first, second));
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        when(repository.complete(any(), eq(NOW))).thenReturn(true);
        when(converter.deserialize(first)).thenReturn(firstEvent);
        when(converter.deserialize(second)).thenReturn(secondEvent);

        assertThat(publisher.publish("batch-1")).isTrue();

        verify(repository).claim(claims.capture(), eq(NOW));
        assertThat(claims.getValue().size()).isEqualTo(2);
        verify(eventPublisher).publishAll(List.of(firstEvent));
        verify(eventPublisher).publishAll(List.of(secondEvent));
        verify(repository).complete(claims.getValue(), NOW);
    }

    @Test
    void shouldSkipWhenAnotherWorkerClaimedTheBatch() {
        prepareClaim(1);
        assertThat(publisher.publish("batch-1")).isFalse();
        verifyNoInteractions(converter, eventPublisher);
    }

    @Test
    void shouldRejectAnyChangedIdentityBeforeSendingTheFirstEvent() {
        IntegrationEventOutboxEnvelope first = envelope("event-1", 0);
        IntegrationEventOutboxEnvelope second = envelope("event-2", 1);
        prepareClaim(2);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        when(repository.findByBatchId("batch-1")).thenReturn(List.of(first, second));
        when(converter.deserialize(first)).thenReturn(event("event-1"));
        for (IntegrationEvent mismatch : List.of(
                event("changed"),
                new TestIntegrationEvent("event-2", "Other", NOW, "TestAggregate", "aggregate-1"),
                new TestIntegrationEvent("event-2", NOW.plusNanos(1), "TestAggregate", "aggregate-1"),
                new TestIntegrationEvent("event-2", NOW, "Other", "aggregate-1"),
                new TestIntegrationEvent("event-2", NOW, "TestAggregate", "changed"))) {
            when(converter.deserialize(second)).thenReturn(mismatch);
            assertThatThrownBy(() -> publisher.publish("batch-1")).isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", OutboxError.DESERIALIZATION_FAILED.errorCode());
        }
        verifyNoInteractions(eventPublisher);
        verify(repository, never()).complete(any(), any());
    }

    @Test
    void shouldRejectDuplicateIdsAndSequenceGapsBeforeDelivery() {
        prepareClaim(2);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        IntegrationEventOutboxEnvelope first = envelope("event-1", 0);
        when(converter.deserialize(first)).thenReturn(event("event-1"));
        for (IntegrationEventOutboxEnvelope second : List.of(envelope("event-1", 1), envelope("event-2", 2))) {
            when(repository.findByBatchId("batch-1")).thenReturn(List.of(first, second));
            assertThatThrownBy(() -> publisher.publish("batch-1")).isInstanceOf(FrameworkException.class)
                    .hasMessageContaining("batch membership");
        }
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void shouldRestorePendingBatchWhenMessagePublicationFails() {
        prepareBatch();
        IllegalStateException failure = new IllegalStateException("broker unavailable");
        doThrow(failure).when(eventPublisher).publishAll(any());
        when(repository.fail(any(), eq(NOW), eq(OutboxFailure.SIGNAL_FAILED), eq(Integer.MAX_VALUE)))
                .thenReturn(true);
        assertThatThrownBy(() -> publisher.publish("batch-1")).isSameAs(failure);
        verify(repository).claim(claims.capture(), eq(NOW));
        verify(repository).fail(claims.getValue(), NOW, OutboxFailure.SIGNAL_FAILED, Integer.MAX_VALUE);
    }

    @Test
    void shouldPreserveOriginalFailureWhenAtomicRecoveryFails() {
        prepareBatch();
        IllegalStateException broker = new IllegalStateException("broker");
        IllegalStateException database = new IllegalStateException("database");
        doThrow(broker).when(eventPublisher).publishAll(any());
        when(repository.fail(any(), eq(NOW), eq(OutboxFailure.FALLBACK_FAILED), eq(3))).thenThrow(database);
        assertThatThrownBy(() -> publisher.publishForRecovery("batch-1", 3))
                .isSameAs(broker).hasSuppressedException(database);
    }

    @Test
    void shouldNeverReleaseAnotherClaimAfterCompletionConflict() {
        prepareBatch();
        assertThatThrownBy(() -> publisher.publish("batch-1"))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", OutboxError.STATE_UPDATE_FAILED.errorCode());
        verify(repository).claim(claims.capture(), eq(NOW));
        verify(repository).complete(claims.getValue(), NOW);
        verify(repository).fail(claims.getValue(), NOW, OutboxFailure.SIGNAL_FAILED, Integer.MAX_VALUE);
    }

    @Test
    void shouldStopBeforeNextConfirmAtLeaseReserve() {
        assertStopsBetweenConfirms(20L, 100L);
    }

    @Test
    void shouldStopBeforeNextConfirmAtRecoveryReserve() {
        assertStopsBetweenConfirms(100L, 20L);
    }

    private void assertStopsBetweenConfirms(long leaseMillis, long budgetMillis) {
        AtomicLong elapsed = new AtomicLong();
        IntegrationEventOutboxProperties.Recovery limits = new IntegrationEventOutboxProperties.Recovery();
        limits.setMaxEventsPerBatch(2);
        limits.setPublishingTimeout(leaseMillis);
        limits.setMaxRunMillis(budgetMillis);
        limits.setSendReserveMillis(5L);
        IntegrationEventOutboxPublisher bounded = new IntegrationEventOutboxPublisher(
                repository, converter, eventPublisher, CLOCK, limits, elapsed::get);
        prepareClaim(2);
        IntegrationEventOutboxEnvelope first = envelope("event-1", 0);
        IntegrationEventOutboxEnvelope second = envelope("event-2", 1);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        when(repository.findByBatchId("batch-1")).thenReturn(List.of(first, second));
        when(converter.deserialize(first)).thenReturn(event("event-1"));
        when(converter.deserialize(second)).thenReturn(event("event-2"));
        doAnswer(call -> {
            elapsed.set(15_000_000L);
            return null;
        }).when(eventPublisher).publishAll(any());

        assertThatThrownBy(() -> bounded.publishForRecovery("batch-1", 3)).isInstanceOf(FrameworkException.class);
        verify(eventPublisher).publishAll(List.of(event("event-1")));
        verifyNoMoreInteractions(eventPublisher);
        verify(repository).fail(any(), eq(NOW), eq(OutboxFailure.FALLBACK_FAILED), eq(3));
        verify(repository, never()).complete(any(), any());
    }

    @Test
    void shouldQuarantineOversizedHistoryWithoutReadingPayload() {
        prepareClaim(101);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        assertThat(publisher.publishForRecovery("batch-1", 3)).isFalse();
        verify(repository).fail(claims.capture(), eq(NOW), eq(OutboxFailure.BATCH_TOO_LARGE), eq(3));
        assertThat(OutboxFailure.BATCH_TOO_LARGE.nextStatus(claims.getValue(), 3)).isEqualTo(OutboxStatus.FAILED);
        verify(repository, never()).findByBatchId(any());
        verifyNoInteractions(eventPublisher, converter);
    }

    @Test
    void shouldNotClaimWhenTheScanHasAlreadyUsedTheSendBudget() {
        prepareClaim(1);
        assertThat(publisher.publishForRecovery("batch-1", 3, () -> 1L)).isFalse();
        verify(repository, never()).claim(any(), any());
        verifyNoInteractions(eventPublisher, converter);
    }

    private TestIntegrationEvent event(String id) {
        return new TestIntegrationEvent(id, NOW, "TestAggregate", "aggregate-1");
    }

    private void prepareClaim(long size) {
        when(repository.prepareClaim(eq("batch-1"), any())).thenAnswer(call ->
                Optional.of(new OutboxClaim("batch-1", call.getArgument(1), size, 0)));
    }

    private void prepareBatch() {
        prepareClaim(1);
        IntegrationEventOutboxEnvelope row = envelope("event-1", 0);
        when(repository.findByBatchId("batch-1")).thenReturn(List.of(row));
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        when(converter.deserialize(row)).thenReturn(event("event-1"));
    }

    private IntegrationEventOutboxEnvelope envelope(String eventId, Integer batchSequence) {
        return new IntegrationEventOutboxEnvelope(
                eventId,
                "TestEvent",
                null,
                "batch-1",
                batchSequence,
                "TestAggregate",
                "aggregate-1",
                NOW,
                "payload",
                OutboxStatus.PUBLISHING,
                0,
                null,
                null,
                null,
                NOW,
                NOW
        );
    }
}
