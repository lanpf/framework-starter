package com.cloud.framework.starter.message.rabbitmq.reliability;

import com.cloud.framework.ratelimiter.counter.IntervalCounter;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

@Slf4j
final class RabbitFailureWindow {
    private final IntervalCounter failures = new IntervalCounter(Duration.ofMinutes(1));

    void report(String outcome, int replyCode) {
        Optional<IntervalCounter.Summary> result = failures.record();
        if (result.isPresent()) {
            IntervalCounter.Summary summary = result.orElseThrow();
            log.warn("Rabbit publisher failure. outcome={} replyCode={} count={} windowMs={}",
                    outcome, replyCode, summary.count(), summary.elapsed().toMillis());
        }
    }
}
