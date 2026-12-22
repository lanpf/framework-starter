package com.cloud.framework.starter.outbox.publisher;

import com.cloud.framework.message.integration.IntegrationEvent;
import com.cloud.framework.message.integration.IntegrationEventPublisher;
import com.cloud.framework.message.integration.IntegrationEventValidator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class NoopIntegrationEventPublisher implements IntegrationEventPublisher {
    private static final long LOG_INTERVAL = TimeUnit.MINUTES.toNanos(1);
    private long windowStart = System.nanoTime();
    private long ignored;
    private boolean first = true;

    @Override
    public void publish(IntegrationEvent event) {
        IntegrationEventValidator.validate(event);
        recordIgnored(1);
    }

    @Override
    public void publishAll(List<? extends IntegrationEvent> events) {
        IntegrationEventValidator.validateBatch(events);
        recordIgnored(events.size());
    }

    private synchronized void recordIgnored(int count) {
        ignored += count;
        long now = System.nanoTime();
        long elapsed = now - windowStart;
        if (first || elapsed >= LOG_INTERVAL) {
            log.info("Noop integration event publisher. outcome=ignored count={} windowMs={}",
                    ignored, TimeUnit.NANOSECONDS.toMillis(elapsed));
            first = false;
            windowStart = now;
            ignored = 0;
        }
    }
}
