package com.cloud.framework.starter.outbox.reliable;

import com.cloud.framework.starter.outbox.reliable.OutboxMonitor.Outcome;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.retry.RetryOperations;

@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class IntegrationEventOutboxSignalListener {
    private final IntegrationEventOutboxPublisher outboxPublisher;
    private final AsyncTaskExecutor taskExecutor;
    private final RetryOperations retryOperations;
    private final OutboxMonitor monitor;

    public IntegrationEventOutboxSignalListener(IntegrationEventOutboxPublisher outboxPublisher,
            AsyncTaskExecutor taskExecutor, RetryOperations retryOperations) {
        this(outboxPublisher, taskExecutor, retryOperations, new OutboxMonitor(null));
    }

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
