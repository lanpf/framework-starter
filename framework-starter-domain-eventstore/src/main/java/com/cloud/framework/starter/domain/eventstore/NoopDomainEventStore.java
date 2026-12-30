package com.cloud.framework.starter.domain.eventstore;

import com.cloud.framework.domain.DomainEvent;
import com.cloud.framework.domain.DomainEventStore;
import com.cloud.framework.kernel.validation.Require;
import com.cloud.framework.ratelimiter.counter.IntervalCounter;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class NoopDomainEventStore implements DomainEventStore {
    private final IntervalCounter ignored = new IntervalCounter(Duration.ofMinutes(1));

    @Override
    public void appendAll(List<? extends DomainEvent> domainEvents) {
        if (domainEvents == null || domainEvents.isEmpty()) {
            return;
        }
        Require.noNulls(domainEvents, "Domain event batch must not contain null events.");
        recordIgnored(domainEvents.size());
    }

    private void recordIgnored(int count) {
        ignored.record(count).ifPresent(summary ->
                log.info("Noop domain event store. outcome=ignored count={} windowMs={}",
                        summary.count(), summary.elapsed().toMillis()));
    }
}
