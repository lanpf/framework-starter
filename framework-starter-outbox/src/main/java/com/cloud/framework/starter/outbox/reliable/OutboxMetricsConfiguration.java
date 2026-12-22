package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.starter.outbox.persistence.OutboxBacklog;
import com.cloud.framework.starter.outbox.persistence.OutboxClaimRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.ToDoubleFunction;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(MeterRegistry.class)
class OutboxMetricsConfiguration {
    @Bean
    OutboxMonitor.Sink outboxMetrics(ObjectProvider<MeterRegistry> registries,
            @Value("${framework.outbox.integration-event.recovery.sample-max-age-millis:180000}") long maxAge) {
        return new Metrics(registries, Require.positive(maxAge, "Outbox sample age must be positive."));
    }

    private record Sample(OutboxBacklog backlog, Instant time, Clock clock) {}

    private static final class Metrics implements OutboxMonitor.Sink {
        private final ObjectProvider<MeterRegistry> registries;
        private final Duration maxAge;
        private volatile Sample sample;
        private volatile double lastSuccess = Double.NaN;
        private volatile double lastScan = Double.NaN;
        private boolean registered;

        Metrics(ObjectProvider<MeterRegistry> registries, long maxAge) {
            this.registries = registries;
            this.maxAge = Duration.ofMillis(maxAge);
        }

        @Override
        public void count(OutboxMonitor.Outcome outcome) {
            registries.ifUnique(meters -> meters.counter("framework.outbox.operations", "outcome",
                    outcome.name().toLowerCase(Locale.ROOT)).increment());
        }

        @Override
        public synchronized void scan(OutboxClaimRepository repository, Clock clock, long elapsed) {
            MeterRegistry meters = registries.getIfUnique();
            if (meters == null) {
                return;
            }
            try {
                register(meters);
                lastScan = clock.instant().getEpochSecond();
                meters.timer("framework.outbox.scan").record(elapsed, TimeUnit.NANOSECONDS);
                OutboxBacklog backlog = repository.backlog().orElse(null);
                if (backlog == null) {
                    sample = null;
                    return;
                }
                Instant now = clock.instant();
                sample = new Sample(backlog, now, clock);
                lastSuccess = now.getEpochSecond();
            } catch (RuntimeException failure) {
                sample = null;
                meters.counter("framework.outbox.sample.failures").increment();
                throw failure;
            }
        }

        private void register(MeterRegistry meters) {
            if (registered) {
                return;
            }
            meters.gauge("framework.outbox.scan.last.seconds", this, sink -> sink.lastScan);
            meters.gauge("framework.outbox.sample.last.success.seconds", this, sink -> sink.lastSuccess);
            meters.gauge("framework.outbox.sample.valid", this, sink -> sink.current() == null ? 0 : 1);
            meters.gauge("framework.outbox.pending", this, sink -> sink.read(OutboxBacklog::pending));
            meters.gauge("framework.outbox.publishing", this, sink -> sink.read(OutboxBacklog::publishing));
            meters.gauge("framework.outbox.failed", this, sink -> sink.read(OutboxBacklog::failed));
            meters.gauge("framework.outbox.oldest.pending.seconds", this, Metrics::age);
            registered = true;
        }

        private Sample current() {
            Sample value = sample;
            if (value == null) {
                return null;
            }
            Duration elapsed = Duration.between(value.time(), value.clock().instant());
            return elapsed.isNegative() || elapsed.compareTo(maxAge) >= 0 ? null : value;
        }

        private double read(ToDoubleFunction<OutboxBacklog> getter) {
            Sample value = current();
            return value == null ? Double.NaN : getter.applyAsDouble(value.backlog());
        }

        private double age() {
            Sample value = current();
            if (value == null) {
                return Double.NaN;
            }
            Instant oldest = value.backlog().oldestPending();
            return oldest == null ? 0 : Math.max(0, Duration.between(oldest, value.clock().instant()).toSeconds());
        }
    }
}
