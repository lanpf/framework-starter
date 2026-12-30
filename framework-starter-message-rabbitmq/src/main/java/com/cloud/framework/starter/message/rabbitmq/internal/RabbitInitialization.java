package com.cloud.framework.starter.message.rabbitmq.internal;

import com.cloud.framework.kernel.error.FrameworkException;
import com.cloud.framework.kernel.validation.Require;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;

/** 同一轮调用共享完成结果，只有失败后才允许下一轮。初始化工作在锁外执行。 */
public final class RabbitInitialization {
    private final AtomicReference<FutureTask<Void>> current = new AtomicReference<>();
    private volatile Thread owner;

    public void run(Runnable action) {
        Require.notNull(action, "RabbitMQ initialization action must not be null.");
        Require.state(owner != Thread.currentThread(), "Recursive RabbitMQ initialization");
        FutureTask<Void> candidate = new FutureTask<>(() -> {
            owner = Thread.currentThread();
            try {
                action.run();
            } finally {
                owner = null;
            }
        }, null);
        FutureTask<Void> task = current.compareAndExchange(null, candidate);
        if (task == null) {
            task = candidate;
            task.run();
        }
        try {
            task.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw FrameworkException.illegalState("Interrupted during RabbitMQ initialization", interrupted);
        } catch (ExecutionException failure) {
            current.compareAndSet(task, null);
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw FrameworkException.internalError("Unexpected checked exception during RabbitMQ initialization", cause);
        }
    }
}
