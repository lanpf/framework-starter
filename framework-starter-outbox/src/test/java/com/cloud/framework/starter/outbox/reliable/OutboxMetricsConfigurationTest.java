package com.cloud.framework.starter.outbox.reliable;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OutboxMetricsConfigurationTest {
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final OutboxMonitor.Sink sink = new OutboxMetricsConfiguration()
            .outboxMetrics(beans.getBeanProvider(MeterRegistry.class));

    @Test
    void shouldKeepLatestHeartbeatAndTimeBothOverlappingScans() throws Exception {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        beans.registerSingleton("meters", meters);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Clock slow = mock(Clock.class);
        when(slow.instant()).thenAnswer(invocation -> {
            started.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return Instant.ofEpochSecond(10);
        });
        var worker = Executors.newSingleThreadExecutor();
        try {
            var earlier = worker.submit(() -> sink.scan(slow, 10));
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            sink.scan(Clock.fixed(Instant.ofEpochSecond(20), ZoneOffset.UTC), 20);
            release.countDown();
            earlier.get(5, TimeUnit.SECONDS);
            assertThat(meters.get("framework.outbox.scan").timer().count()).isEqualTo(2);
            assertThat(meters.get("framework.outbox.scan").timer().totalTime(TimeUnit.NANOSECONDS)).isEqualTo(30);
            assertThat(meters.get("framework.outbox.scan.last.seconds").gauge().value()).isEqualTo(20);
        } finally {
            release.countDown();
            worker.shutdownNow();
            meters.close();
        }
    }

    @Test
    void shouldIsolateClockFailureAndResumeMetrics() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try {
            beans.registerSingleton("meters", meters);
            OutboxMonitor monitor = new OutboxMonitor(sink);
            Clock broken = mock(Clock.class);
            when(broken.instant()).thenThrow(new IllegalStateException());
            monitor.scan(broken, 1, new OutboxMonitor.Scan(1));
            monitor.scan(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), 1, new OutboxMonitor.Scan(1));
            assertThat(meters.get("framework.outbox.scan.last.seconds").gauge().value()).isZero();
        } finally {
            meters.close();
        }
    }
}
