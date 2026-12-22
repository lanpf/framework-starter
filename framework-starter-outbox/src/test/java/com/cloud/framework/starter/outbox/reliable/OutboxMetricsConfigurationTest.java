package com.cloud.framework.starter.outbox.reliable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloud.framework.starter.outbox.persistence.OutboxBacklog;
import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class OutboxMetricsConfigurationTest {
    @Test
    void shouldExpireStaleSamplesInvalidateFailuresAndResumeWithoutResettingHeartbeat() {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        beans.registerSingleton("meters", meters);
        OutboxMonitor monitor = new OutboxMonitor(new OutboxMetricsConfiguration()
                .outboxMetrics(beans.getBeanProvider(MeterRegistry.class), 10000));
        Clock clock = mock(Clock.class);
        Instant start = Instant.ofEpochSecond(100);
        when(clock.instant()).thenReturn(start);
        OutboxClaimRepository repository = mock(OutboxClaimRepository.class);
        OutboxBacklog backlog = new OutboxBacklog(2, 1, 3, start.minusSeconds(7));
        when(repository.backlog()).thenReturn(Optional.of(backlog))
                .thenThrow(new IllegalStateException("query failed"))
                .thenReturn(Optional.of(backlog)).thenReturn(Optional.empty());
        monitor.scan(repository, clock, 1, new OutboxMonitor.Scan(1));
        assertThat(meters.get("framework.outbox.pending").gauge().value()).isEqualTo(2);
        when(clock.instant()).thenReturn(start.plusSeconds(3));
        assertThat(meters.get("framework.outbox.oldest.pending.seconds").gauge().value()).isEqualTo(10);
        monitor.scan(repository, clock, 1, new OutboxMonitor.Scan(1));
        assertThat(meters.get("framework.outbox.scan.last.seconds").gauge().value()).isEqualTo(103);
        assertThat(meters.get("framework.outbox.sample.last.success.seconds").gauge().value()).isEqualTo(100);
        assertThat(meters.get("framework.outbox.sample.failures").counter().count()).isOne();
        assertInvalid(meters);
        monitor.scan(repository, clock, 1, new OutboxMonitor.Scan(1));
        assertThat(meters.get("framework.outbox.sample.valid").gauge().value()).isOne();
        when(clock.instant()).thenReturn(start.plusSeconds(13));
        assertInvalid(meters);
        monitor.scan(repository, clock, 1, new OutboxMonitor.Scan(1));
        assertInvalid(meters);
        assertThat(meters.get("framework.outbox.scan").timer().count()).isEqualTo(4);
    }

    private void assertInvalid(SimpleMeterRegistry meters) {
        assertThat(meters.get("framework.outbox.sample.valid").gauge().value()).isZero();
        for (String key : new String[]{"pending", "publishing", "failed", "oldest.pending.seconds"}) {
            assertThat(meters.get("framework.outbox." + key).gauge().value()).isNaN();
        }
    }
}
