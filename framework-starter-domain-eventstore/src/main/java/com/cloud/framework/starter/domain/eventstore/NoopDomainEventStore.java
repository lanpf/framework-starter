package com.cloud.framework.starter.domain.eventstore;

import com.cloud.framework.domain.DomainEvent;
import com.cloud.framework.domain.DomainEventStore;
import com.cloud.framework.kernel.validation.Require;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class NoopDomainEventStore implements DomainEventStore {
    private static final long LOG_INTERVAL = TimeUnit.MINUTES.toNanos(1);
    private long windowStart = System.nanoTime();
    private long ignored;
    private boolean first = true;

    @Override
    public void appendAll(List<? extends DomainEvent> domainEvents) {
        if (domainEvents == null || domainEvents.isEmpty()) {
            return;
        }
        Require.noNulls(domainEvents, "Domain event batch must not contain null events.");
        recordIgnored(domainEvents.size());
    }

    private synchronized void recordIgnored(int count) {
        ignored += count;
        long now = System.nanoTime();
        long elapsed = now - windowStart;
        if (first || elapsed >= LOG_INTERVAL) {
            log.info("Noop domain event store. outcome=ignored count={} windowMs={}",
                    ignored, TimeUnit.NANOSECONDS.toMillis(elapsed));
            first = false;
            windowStart = now;
            ignored = 0;
        }
    }
}
