package com.cloud.framework.starter.audit.failure;

import com.cloud.framework.starter.audit.failure.AuditFailureWindow.Key;
import com.cloud.framework.starter.audit.failure.AuditFailureWindow.Summary;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;

/** 诊断处理器或刷新任务失败时的独立窗口，不重入处理器、指标或业务执行器。 */
@Slf4j
public final class AuditFailureFallback implements AutoCloseable {
    // 兼容直接调用静态 report 的使用者。自动配置的拦截器单独持有并关闭自己的窗口。
    static final AuditFailureFallback SHARED = new AuditFailureFallback();

    private final AuditFailureWindow window;
    private final Consumer<Summary> sink;
    private final Supplier<ScheduledExecutorService> timers;
    private volatile ScheduledExecutorService timer;
    private boolean starting;
    private volatile boolean closed;

    public AuditFailureFallback() {
        this(System::nanoTime, AuditFailureFallback::write);
    }

    AuditFailureFallback(LongSupplier ticker, Consumer<Summary> sink) {
        this(ticker, sink, () -> Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "audit-diagnostic-fallback");
            thread.setDaemon(true);
            return thread;
        }));
    }

    AuditFailureFallback(LongSupplier ticker, Consumer<Summary> sink, Supplier<ScheduledExecutorService> timers) {
        this.timers = timers;
        this.window = new AuditFailureWindow(ticker);
        this.sink = sink;
    }

    public void report(AuditFailureHandler handler, AuditFailure failure) {
        try {
            handler.handle(failure);
        } catch (RuntimeException diagnostic) {
            String type = failure.cause() == null ? "unknown" : failure.cause().getClass().getName();
            record(new Key(failure.policy(), failure.stage(), failure.source(), type, diagnostic.getClass().getName()));
        }
    }

    void flushFailed(RuntimeException failure) {
        record(new Key(null, null, "audit-failure-flush", failure.getClass().getName()));
    }

    private void record(Key key) {
        if (closed) {
            return;
        }
        long now = window.now();
        boolean counted = window.tryRecord(key, now);
        if (counted && timer != null) {
            return;
        }
        Summary summary;
        boolean start;
        synchronized (window) {
            if (closed) {
                return;
            }
            summary = counted ? null : window.recordMiss(key, now);
            start = timer == null && !starting;
            if (start) {
                starting = true;
            }
        }
        if (start) {
            startTimer();
        }
        if (summary != null) {
            emit(summary);
        }
    }

    private void startTimer() {
        ScheduledExecutorService candidate = null;
        boolean scheduled = false;
        try {
            ScheduledExecutorService scheduler = timers.get();
            candidate = scheduler;
            if (!closed) {
                scheduler.scheduleWithFixedDelay(() -> tick(scheduler), 1, 1, TimeUnit.SECONDS);
                scheduled = true;
            }
        } catch (RuntimeException unavailable) {
            // 保留请求触发的汇总和关闭清算，后续故障可重试启动。
        } finally {
            boolean publish;
            synchronized (window) {
                starting = false;
                publish = scheduled && !closed && !window.isEmpty();
                if (publish) {
                    timer = candidate;
                }
            }
            if (!publish && candidate != null) {
                candidate.shutdown();
            }
        }
    }

    private void tick(ScheduledExecutorService owner) {
        try {
            drain(false, owner);
        } catch (RuntimeException ignored) {
            // 不递归报告诊断故障，也不让一次刷新失败终止整个周期任务。
        }
    }

    void flush() {
        drain(false, null);
    }

    @Override
    public void close() {
        drain(true, null);
    }

    private void drain(boolean closing, ScheduledExecutorService owner) {
        List<Summary> summaries;
        ScheduledExecutorService retired = null;
        synchronized (window) {
            if (closed || (owner != null && timer != owner)) {
                return;
            }
            closed = closing;
            summaries = window.drain(closing);
            if (closing || window.isEmpty()) {
                retired = timer;
                timer = null;
            }
        }
        try {
            if (retired != null) {
                retired.shutdown();
            }
        } finally {
            summaries.forEach(this::emit);
        }
    }

    private void emit(Summary summary) {
        try {
            sink.accept(summary);
        } catch (RuntimeException ignored) {
            // 最后一道日志后端不可用时终止诊断，避免递归或改变业务结果。
        }
    }

    private static void write(Summary summary) {
        Key key = summary.key();
        if (key.stage() == null) {
            log.error("Audit diagnostic flush failed. stage=FLUSH type={} outcome=FLUSH_FAILED count={} windowMs={}",
                    key.type(), summary.count(), summary.windowMillis());
        } else {
            log.error("Audit diagnostic failed. policy={} stage={} source={} type={} handlerError={} outcome=HANDLER_FAILED count={} windowMs={}",
                    key.policy(), key.stage(), key.source(), key.type(), key.handlerError(),
                    summary.count(), summary.windowMillis());
        }
    }
}
