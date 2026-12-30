package com.cloud.framework.starter.outbox.reliable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class OutboxLoggingIT {
    @Test
    void shouldSeparateOutcomeWindowsAndEmitOnlyOneScanSummary() {
        Logger logger = (Logger) LoggerFactory.getLogger(OutboxMonitor.class);
        var output = new ListAppender<ILoggingEvent>();
        output.start();
        logger.addAppender(output);
        try {
            var monitor = new OutboxMonitor(null);
            var scan = new OutboxMonitor.Scan(10);
            scan.processed = 5;
            scan.published = 3;
            scan.failed = 2;
            scan.limited = true;
            for (int i = 0; i < 100; i++) {
                monitor.record(Outcome.PUBLISHED);
                monitor.record(Outcome.SIGNAL_RETRY);
                monitor.record(Outcome.LEASE_RECOVERED);
                monitor.record(Outcome.UPDATE_FAILED);
                monitor.record(Outcome.CLAIM_LOST);
                monitor.scan(Clock.systemUTC(), 1, scan);
            }
            assertEquals(3, output.list.size());
            assertEquals(Level.ERROR, output.list.get(0).getLevel());
            assertTrue(output.list.get(0).getFormattedMessage().contains("outcome=UPDATE_FAILED count=1 "));
            assertEquals(Level.WARN, output.list.get(1).getLevel());
            assertTrue(output.list.get(1).getFormattedMessage().contains("outcome=CLAIM_LOST count=1 "));
            assertEquals(Level.INFO, output.list.get(2).getLevel());
            String message = output.list.get(2).getFormattedMessage();
            assertTrue(message.contains("lastBatchLimit=10 windowMs="));
            assertTrue(message.endsWith("runs=1 processed=5 published=3 failures=2 limited=1 outcome=failure"));
        } finally {
            logger.detachAppender(output);
            output.stop();
        }
    }
}
