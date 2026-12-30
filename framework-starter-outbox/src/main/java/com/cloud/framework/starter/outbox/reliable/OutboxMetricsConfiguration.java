package com.cloud.framework.starter.outbox.reliable;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(MeterRegistry.class)
class OutboxMetricsConfiguration {
    @Bean
    OutboxMonitor.Sink outboxMetrics(ObjectProvider<MeterRegistry> registries) {
        return new Metrics(registries);
    }

    private static final class Metrics implements OutboxMonitor.Sink {
        private final ObjectProvider<MeterRegistry> registries;
        private final AtomicReference<Instant> lastScan = new AtomicReference<>();
        private final AtomicBoolean registered = new AtomicBoolean();

        Metrics(ObjectProvider<MeterRegistry> registries) {
            this.registries = registries;
        }

        @Override
        public void count(OutboxMonitor.Outcome outcome) {
            registries.ifUnique(meters -> meters.counter("framework.outbox.operations", "outcome",
                    outcome.name().toLowerCase(Locale.ROOT)).increment());
        }

        @Override
        public void scan(Clock clock, long elapsed) {
            MeterRegistry meters = registries.getIfUnique();
            if (meters == null) {
                return;
            }
            meters.timer("framework.outbox.scan").record(elapsed, TimeUnit.NANOSECONDS);
            Instant now = clock.instant();
            lastScan.updateAndGet(previous -> previous == null || now.isAfter(previous) ? now : previous);
            if (registered.compareAndSet(false, true)) {
                try {
                    meters.gauge("framework.outbox.scan.last.seconds", lastScan,
                            time -> time.get().getEpochSecond());
                } catch (RuntimeException failure) {
                    registered.set(false);
                    throw failure;
                }
            }
        }
    }
}
