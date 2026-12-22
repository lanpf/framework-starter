package com.cloud.framework.starter.message.rabbitmq.reliability;

import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

@Slf4j
final class RabbitFailureWindow {
    private long start = System.nanoTime();
    private long count;
    private boolean first = true;

    synchronized void report(String outcome, int replyCode) {
        count++;
        long now = System.nanoTime();
        long elapsed = now - start;
        if (!first && elapsed < TimeUnit.MINUTES.toNanos(1)) {
            return;
        }
        log.warn("Rabbit publisher failure. outcome={} replyCode={} count={} windowMs={}",
                outcome, replyCode, count, TimeUnit.NANOSECONDS.toMillis(elapsed));
        first = false;
        count = 0;
        start = now;
    }
}
