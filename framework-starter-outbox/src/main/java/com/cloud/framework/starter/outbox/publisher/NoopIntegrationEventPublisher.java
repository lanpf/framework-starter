package com.cloud.framework.starter.outbox.publisher;

import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.ratelimiter.counter.IntervalCounter;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;

@Validated
@Slf4j
public class NoopIntegrationEventPublisher implements IntegrationEventPublisher {
    private final IntervalCounter ignored = new IntervalCounter(Duration.ofMinutes(1));

    @Override
    public void publish(IntegrationEvent<?> event) {
        recordIgnored(1);
    }

    @Override
    public void publishAll(List<? extends IntegrationEvent<?>> events) {
        recordIgnored(events.size());
    }

    private void recordIgnored(int count) {
        ignored.record(count).ifPresent(summary ->
                log.info("Noop integration event publisher. outcome=ignored count={} windowMs={}",
                        summary.count(), summary.elapsed().toMillis()));
    }
}
