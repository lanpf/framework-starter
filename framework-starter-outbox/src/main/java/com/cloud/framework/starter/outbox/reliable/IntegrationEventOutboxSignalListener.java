package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.retry.RetryOperations;

@RequiredArgsConstructor
public class IntegrationEventOutboxSignalListener {
    private OutboxMonitor monitor = new OutboxMonitor(null);

    @Autowired(required = false)
    void setMonitor(OutboxMonitor monitor) {
        this.monitor = monitor;
    }

    private final IntegrationEventOutboxPublisher outboxPublisher;
    private final AsyncTaskExecutor taskExecutor;
    private final RetryOperations retryOperations;

    @EventListener
    public void on(IntegrationEventOutboxSignal signal) {
        taskExecutor.execute(() -> publish(signal));
    }

    private void publish(IntegrationEventOutboxSignal signal) {
        try {
            retryOperations.execute(context -> {
                if (context.getRetryCount() > 0) {
                    monitor.record(Outcome.SIGNAL_RETRY);
                }
                outboxPublisher.publish(signal.batchId());
                return null;
            });
        } catch (Exception ex) {
            monitor.record(Outcome.SIGNAL_EXHAUSTED);
        }
    }
}
