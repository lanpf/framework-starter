package com.cloud.framework.starter.outbox.reliable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.cloud.framework.message.PartitionedOperations;
import com.cloud.framework.message.error.MessageError;
import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.starter.outbox.IntegrationEventOutboxProperties;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxEnvelope;
import com.cloud.framework.starter.outbox.persistence.IntegrationEventOutboxRepository;
import com.cloud.framework.starter.outbox.persistence.OutboxClaim;
import com.cloud.framework.starter.outbox.persistence.OutboxFailure;
import com.cloud.framework.starter.outbox.persistence.OutboxStatus;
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

    private final IntegrationEventOutboxRepository repository = mock(IntegrationEventOutboxRepository.class);
    private final PartitionedOperations operations = mock(PartitionedOperations.class);

    private final IntegrationEventOutboxPublisher publisher =
            new IntegrationEventOutboxPublisher(repository, operations, CLOCK,
                    new IntegrationEventOutboxProperties.Recovery());
    private final ArgumentCaptor<OutboxClaim> claims = ArgumentCaptor.forClass(OutboxClaim.class);

    private String token;

    @Test
    void shouldKeepCompletionWhenMonitoringFails() {
        prepareBatch();
        when(repository.complete(any(), eq(NOW))).thenReturn(true);
        OutboxMonitor.Sink sink = mock(OutboxMonitor.Sink.class);
        doThrow(new IllegalStateException()).when(sink).count(any());
        IntegrationEventOutboxPublisher monitored = new IntegrationEventOutboxPublisher(
                repository, operations, CLOCK, new IntegrationEventOutboxProperties.Recovery(),
                System::nanoTime, new OutboxMonitor(sink));

        assertThat(monitored.publish("batch-1")).isTrue();
        verify(sink).count(OutboxMonitor.Outcome.PUBLISHED);
        verify(repository, never()).fail(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void shouldPublishAndMarkWholeBatchWithSameClaim() {
        prepareClaim(2);
        when(repository.findByBatchId("batch-1")).thenAnswer(call ->
                List.of(envelope("event-1", 0), envelope("event-2", 1)));
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        when(repository.complete(any(), eq(NOW))).thenReturn(true);

        assertThat(publisher.publish("batch-1")).isTrue();

        verify(repository).claim(claims.capture(), eq(NOW));
        assertThat(claims.getValue().size()).isEqualTo(2);
        verify(operations).convertAndSend(eq("TestAggregate"), eq(envelope("event-1", 0)), any(), any(), any());
        verify(operations).convertAndSend(eq("TestAggregate"), eq(envelope("event-2", 1)), any(), any(), any());
        verify(repository).complete(claims.getValue(), NOW);
    }

    @Test
    void shouldRestoreClaimWhenSendConfirmationTimesOut() {
        prepareBatch();
        var timeout = new FrameworkException(MessageError.SEND_CONFIRMATION_TIMEOUT, "Confirmation timed out");
        doThrow(timeout).when(operations).convertAndSend(any(), any(), any(), any(), any());
        assertThatThrownBy(() -> publisher.publish("batch-1")).isSameAs(timeout);
        verify(operations).convertAndSend(any(), any(), any(), any(), any());
        verify(repository).fail(any(), eq(NOW), eq(OutboxFailure.SIGNAL_FAILED), eq(Integer.MAX_VALUE));
        verify(repository, never()).complete(any(), any());
    }

    @Test
    void shouldRejectMismatchedClaimsBeforeSkippingRetriesOrTakingOwnership() {
        when(repository.prepareClaim(eq("batch-1"), any()))
                .thenAnswer(call -> Optional.of(new OutboxClaim("different", call.getArgument(1), 1L, 1)))
                .thenReturn(Optional.of(new OutboxClaim("batch-1", "stale-owner", 1L, 1)));
        assertThatThrownBy(() -> publisher.publish("batch-1")).isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100002").hasMessageContaining("another batch");
        for (Runnable attempt : List.<Runnable>of(() -> publisher.publish("batch-1"),
                () -> publisher.publishForRecovery("batch-1", 3))) {
            assertThatThrownBy(attempt::run).isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "100002")
                    .hasMessageContaining("token").hasMessageNotContaining("stale-owner");
        }
        verify(repository, times(3)).prepareClaim(eq("batch-1"), any());
        verifyNoMoreInteractions(repository, operations);
    }

    @Test
    void shouldUseFreshTokensForEveryAttemptWithFixedClock() {
        prepareClaim(1);
        assertThat(publisher.publish("batch-1")).isFalse();
        assertThat(publisher.publishForRecovery("batch-1", 3)).isFalse();
        verify(repository, times(2)).claim(claims.capture(), eq(NOW));
        assertThat(claims.getAllValues()).extracting(OutboxClaim::token).doesNotHaveDuplicates();
    }

    @Test
    void shouldRejectStaleTokenOnFirstAttemptWithoutAnySideEffects() {
        when(repository.prepareClaim(eq("batch-1"), any()))
                .thenReturn(Optional.of(new OutboxClaim("batch-1", "fixed-token", 1L, 0)));
        assertThatThrownBy(() -> publisher.publish("batch-1")).isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100002").hasMessageNotContaining("fixed-token");
        verify(repository).prepareClaim(eq("batch-1"), any());
        verifyNoMoreInteractions(repository, operations);
    }

    @Test
    void shouldSkipWhenAnotherWorkerClaimedTheBatch() {
        prepareClaim(1);
        assertThat(publisher.publish("batch-1")).isFalse();
        verify(operations, never()).convertAndSend(any(), any(), any(), any(), any());
    }

    @Test
    void shouldRejectAnyChangedIdentityBeforeSendingTheFirstEvent() {
        IntegrationEventOutboxEnvelope first = envelope("event-1", 0);
        prepareClaim(2);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        String original = snapshot("event-2");
        for (String broken : List.of(
                original.replace("payload", "missing"),
                original.replace("\"payload\":", "\"payload\":null,\"other\":"),
                original.replace("\"payload\":", "\"payload\":1,\"payload\":"),
                original.replace("event-2", "changed"),
                original.replace("TestEvent", "other"),
                original.replace(NOW.toString(), NOW.plusNanos(1).toString()),
                original.replace("TestAggregate", "other"),
                original.replace("aggregate-1", "other"),
                original.replace("\"eventId\"", "\"missing\""),
                original.replace("\"event-2\"", "null"),
                original.replace("\"event-2\"", "2"),
                original.replace("\"eventId\"", "\"eventId\":\"event-2\",\"eventId\""),
                original + "{}", "[]", "null", "private-marker", original.substring(0, original.length() - 3))) {
            when(repository.findByBatchId("batch-1")).thenReturn(List.of(first, envelope("event-2", 1, broken, "owner")));
            assertThatThrownBy(() -> publisher.publish("batch-1")).isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "100500")
                    .hasMessageNotContaining("private-marker").hasNoCause();
        }
        verify(operations, never()).convertAndSend(any(), any(), any(), any(), any());
        verify(repository, never()).complete(any(), any());
    }

    @Test
    void shouldRejectInvalidArgumentsWithoutMethodValidation() {
        assertThatThrownBy(() -> publisher.publish(" ")).hasFieldOrPropertyWithValue("errorCode", "100001");
        assertThatThrownBy(() -> publisher.publishForRecovery(null, 3))
                .hasFieldOrPropertyWithValue("errorCode", "100001");
        assertThatThrownBy(() -> publisher.publishForRecovery("batch-1", 0))
                .hasFieldOrPropertyWithValue("errorCode", "100001");
        verifyNoMoreInteractions(repository, operations);
    }

    @Test
    void shouldRejectIncompleteNullOrMixedEnvelopesBeforeFirstSend() {
        prepareClaim(2);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        IntegrationEventOutboxEnvelope first = envelope("event-1", 0);
        IntegrationEventOutboxEnvelope other = new IntegrationEventOutboxEnvelope(
                "event-2", "TestEvent", "batch-1", 1, "Other", "aggregate-2", NOW,
                snapshot("event-2").replace("TestAggregate", "Other").replace("aggregate-1", "aggregate-2"),
                OutboxStatus.PUBLISHING, 0, "owner", null, null, null, NOW, NOW);
        for (List<IntegrationEventOutboxEnvelope> rows : List.of(
                List.of(first), java.util.Arrays.asList(first, null), List.of(first, other))) {
            when(repository.findByBatchId("batch-1")).thenReturn(rows);
            assertThatThrownBy(() -> publisher.publishForRecovery("batch-1", 3))
                    .isInstanceOf(FrameworkException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "100500")
                    .hasFieldOrPropertyWithValue("errorMessage", "FRAMEWORK: Outbox envelope is invalid");
        }
        verifyNoMoreInteractions(operations);
        verify(repository, never()).complete(any(), any());
    }

    @Test
    void shouldPropagateDatabaseFailureDuringCompletionWithOriginalCause() {
        prepareBatch();
        IllegalStateException database = new IllegalStateException("database");
        when(repository.complete(any(), eq(NOW))).thenThrow(database);
        assertThatThrownBy(() -> publisher.publish("batch-1")).isSameAs(database);
        verify(repository).fail(any(), eq(NOW), eq(OutboxFailure.SIGNAL_FAILED), eq(Integer.MAX_VALUE));
    }

    @Test
    void shouldRejectRowsAlreadyReclaimedByAnotherOwner() {
        prepareClaim(1);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        when(repository.findByBatchId("batch-1")).thenReturn(List.of(
                envelope("event-1", 0, snapshot("event-1"), "other")));
        assertThatThrownBy(() -> publisher.publish("batch-1")).hasMessageContaining("changed")
                .hasFieldOrPropertyWithValue("errorCode", "100002");
        verify(operations, never()).convertAndSend(any(), any(), any(), any(), any());
    }

    @Test
    void shouldRejectDuplicateIdsAndSequenceGapsBeforeDelivery() {
        prepareClaim(2);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        IntegrationEventOutboxEnvelope first = envelope("event-1", 0);
        for (IntegrationEventOutboxEnvelope second : List.of(envelope("event-1", 1), envelope("event-2", 2))) {
            when(repository.findByBatchId("batch-1")).thenReturn(List.of(first, second));
            assertThatThrownBy(() -> publisher.publish("batch-1")).isInstanceOf(FrameworkException.class)
                    .hasMessageContaining("batch membership").hasFieldOrPropertyWithValue("errorCode", "100500");
        }
        verify(operations, never()).convertAndSend(any(), any(), any(), any(), any());
    }

    @Test
    void shouldRestorePendingBatchWhenMessagePublicationFails() {
        prepareBatch();
        IllegalStateException failure = new IllegalStateException("broker unavailable");
        doThrow(failure).when(operations).convertAndSend(any(), any(), any(), any(), any());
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
        doThrow(broker).when(operations).convertAndSend(any(), any(), any(), any(), any());
        when(repository.fail(any(), eq(NOW), eq(OutboxFailure.FALLBACK_FAILED), eq(3))).thenThrow(database);
        assertThatThrownBy(() -> publisher.publishForRecovery("batch-1", 3))
                .isSameAs(broker).hasSuppressedException(database);
    }

    @Test
    void shouldNeverReleaseAnotherClaimAfterCompletionConflict() {
        prepareBatch();
        OutboxMonitor.Sink sink = mock(OutboxMonitor.Sink.class);
        IntegrationEventOutboxPublisher monitored = new IntegrationEventOutboxPublisher(
                repository, operations, CLOCK, new IntegrationEventOutboxProperties.Recovery(),
                System::nanoTime, new OutboxMonitor(sink));
        assertThatThrownBy(() -> monitored.publish("batch-1"))
                .isInstanceOf(FrameworkException.class)
                .hasFieldOrPropertyWithValue("errorCode", "100002")
                .hasFieldOrPropertyWithValue("errorMessage", "FRAMEWORK: Illegal state");
        verify(sink).count(OutboxMonitor.Outcome.CLAIM_LOST);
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
                repository, operations, CLOCK, limits, elapsed::get, new OutboxMonitor(null));
        prepareClaim(2);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        when(repository.findByBatchId("batch-1")).thenAnswer(call ->
                List.of(envelope("event-1", 0), envelope("event-2", 1)));
        doAnswer(call -> {
            elapsed.set(15_000_000L);
            return null;
        }).when(operations).convertAndSend(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> bounded.publishForRecovery("batch-1", 3)).isInstanceOf(FrameworkException.class);
        verify(operations).convertAndSend(eq("TestAggregate"), eq(envelope("event-1", 0)), any(), any(), any());
        verifyNoMoreInteractions(operations);
        verify(repository).fail(any(), eq(NOW), eq(OutboxFailure.FALLBACK_FAILED), eq(3));
        verify(repository, never()).complete(any(), any());
    }

    @Test
    void shouldQuarantineOversizedBatchWithoutReadingPayload() {
        prepareClaim(101);
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
        assertThat(publisher.publishForRecovery("batch-1", 3)).isFalse();
        verify(repository).fail(claims.capture(), eq(NOW), eq(OutboxFailure.BATCH_TOO_LARGE), eq(3));
        assertThat(OutboxFailure.BATCH_TOO_LARGE.nextStatus(claims.getValue(), 3)).isEqualTo(OutboxStatus.FAILED);
        verify(repository, never()).findByBatchId(any());
        verify(operations, never()).convertAndSend(any(), any(), any(), any(), any());
    }

    @Test
    void shouldNotClaimWhenTheScanHasAlreadyUsedTheSendBudget() {
        prepareClaim(1);
        assertThat(publisher.publishForRecovery("batch-1", 3, () -> 1L)).isFalse();
        verify(repository, never()).claim(any(), any());
        verify(operations, never()).convertAndSend(any(), any(), any(), any(), any());
    }

    private String snapshot(String id) {
        return """
                { "eventId":"%s","eventType":"TestEvent","aggregateType":"TestAggregate",
                  "aggregateId":"aggregate-1","occurredAt":"%s","payload":{"eventId":"nested","amount":1.00} }
                """.formatted(id, NOW);
    }

    private void prepareClaim(long size) {
        when(repository.prepareClaim(eq("batch-1"), any())).thenAnswer(call -> {
            token = call.getArgument(1);
            return Optional.of(new OutboxClaim("batch-1", token, size, 0));
        });
    }

    private void prepareBatch() {
        prepareClaim(1);
        when(repository.findByBatchId("batch-1")).thenAnswer(call -> List.of(envelope("event-1", 0)));
        when(repository.claim(any(), eq(NOW))).thenReturn(true);
    }

    private IntegrationEventOutboxEnvelope envelope(String eventId, Integer batchSequence) {
        return envelope(eventId, batchSequence, snapshot(eventId), token);
    }

    private IntegrationEventOutboxEnvelope envelope(String id, int sequence, String json, String owner) {
        return new IntegrationEventOutboxEnvelope(id, "TestEvent", "batch-1", sequence, "TestAggregate",
                "aggregate-1", NOW, json, OutboxStatus.PUBLISHING, 0, owner, null, null, null, NOW, NOW);
    }
}
