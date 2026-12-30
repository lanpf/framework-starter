package com.cloud.framework.starter.audit.failure;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.kernel.error.BaseException;
import com.cloud.framework.starter.audit.failure.AuditFailure.Stage;
import com.cloud.framework.starter.audit.failure.AuditFailureWindow.Key;
import com.cloud.framework.starter.audit.failure.AuditFailureWindow.Summary;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;

/** 逐次计数，先聚合再异步打印。异步任务仅持有不可变摘要。 */
@Slf4j
public final class DefaultAuditFailureHandler implements AuditFailureHandler, AutoCloseable {
    private static final int MAX_PENDING = 1024;
    private static final String MESSAGE =
            "Method audit failed. policy={} stage={} source={} type={} outcome={} count={} windowMs={}";
    private final MeterRegistry meters;
    private final Executor executor;
    private final AuditFailureWindow window;
    private final AuditFailureFallback fallback = new AuditFailureFallback();
    private final Set<LogTask> pending = new HashSet<>();
    private final ScheduledExecutorService timer;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile boolean closed;

    public DefaultAuditFailureHandler(MeterRegistry meters, Executor executor) {
        this(meters, executor, new AuditFailureWindow(System::nanoTime), Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "audit-failure-flush");
            thread.setDaemon(true);
            return thread;
        }));
    }

    DefaultAuditFailureHandler(MeterRegistry meters, Executor executor, AuditFailureWindow window) {
        this(meters, executor, window, null);
    }

    DefaultAuditFailureHandler(MeterRegistry meters, Executor executor, AuditFailureWindow window,
                               ScheduledExecutorService timer) {
        this.meters = meters;
        this.executor = executor;
        this.window = window;
        this.timer = timer;
    }

    @Override
    public void handle(AuditFailure failure) {
        if (closed) {
            return;
        }
        if (meters != null) {
            String stage = failure.stage().name().toLowerCase(Locale.ROOT);
            String policy = failure.policy().name().toLowerCase(Locale.ROOT);
            increment("framework.audit.failures", "policy", policy, "stage", stage);
            if (failure.policy() == AuditPolicy.REQUIRED && failure.stage() == Stage.BEFORE_INVOKE) {
                increment("framework.audit.blocked", "stage", stage);
            }
        }
        Key key = new Key(failure.policy(), failure.stage(), failure.source(), type(failure.cause()));
        long now = window.now();
        if (window.tryRecord(key, now)) {
            startTimer();
            return;
        }

        LogTask task;
        synchronized (pending) {
            if (closed) {
                return;
            }
            Summary summary = window.recordMiss(key, now);
            task = summary == null ? null : reserve(summary);
        }
        startTimer();
        if (task != null) {
            submit(task);
        }
    }

    private void startTimer() {
        if (timer == null || started.get() || closed || !started.compareAndSet(false, true)) {
            return;
        }
        try {
            timer.scheduleWithFixedDelay(this::flushSafely, 1, 1, TimeUnit.SECONDS);
        } catch (RuntimeException failure) {
            started.set(false);
            if (!closed) {
                fallback.flushFailed(failure);
            }
        }
    }

    private void increment(String name, String... tags) {
        if (meters != null) {
            try {
                meters.counter(name, tags).increment();
            } catch (RuntimeException ignored) {
                // 指标后端异常不得干扰诊断或审计策略。
            }
        }
    }

    private void flushSafely() {
        try {
            flush();
        } catch (RuntimeException failure) {
            // 周期任务不能因单次刷新失败而永久停止。
            fallback.flushFailed(failure);
        }
    }

    void flush() {
        List<LogTask> tasks = new ArrayList<>();
        synchronized (pending) {
            if (closed) {
                return;
            }
            for (Summary summary : window.drain(false)) {
                tasks.add(reserve(summary));
            }
        }
        tasks.forEach(this::submit);
    }

    /** 在 pending 临界区内完成摘要领取、容量检查和归属转移。满额时先归还次数。 */
    private LogTask reserve(Summary summary) {
        boolean accepted = pending.size() < MAX_PENDING;
        LogTask task = new LogTask(summary, accepted);
        if (accepted) {
            pending.add(task);
        } else {
            window.restore(summary);
        }
        return task;
    }

    private void submit(LogTask task) {
        if (!task.accepted) {
            increment("framework.audit.failures.dropped");
            return;
        }
        if (closed) {
            return;
        }
        try {
            executor.execute(task);
        } catch (RuntimeException rejected) {
            synchronized (pending) {
                if (!pending.remove(task)) {
                    return;
                }
                window.restore(task.summary);
            }
            increment("framework.audit.failures.dropped");
        }
    }

    /** 任务、拒绝处理和关闭流程只有一方可以取得同一摘要。 */
    private final class LogTask implements Runnable {
        private final Summary summary;
        private final boolean accepted;

        private LogTask(Summary summary, boolean accepted) {
            this.summary = summary;
            this.accepted = accepted;
        }

        @Override
        public void run() {
            synchronized (pending) {
                if (!pending.remove(this)) {
                    return;
                }
            }
            writeSafely(summary);
        }
    }

    @Override
    public void close() {
        List<Summary> remaining = new ArrayList<>();
        synchronized (pending) {
            if (closed) {
                return;
            }
            closed = true;
            pending.forEach(task -> remaining.add(task.summary));
            pending.clear();
            remaining.addAll(window.drain(true));
        }
        try (fallback) {
            if (timer != null) {
                timer.shutdown();
            }
        } finally {
            remaining.forEach(DefaultAuditFailureHandler::writeSafely);
        }
    }

    private static void writeSafely(Summary summary) {
        try {
            write(summary);
        } catch (RuntimeException ignored) {
            // 已领取的摘要不再归还，避免递归诊断或重复输出。继续尝试其余摘要。
        }
    }

    private static void write(Summary summary) {
        Key key = summary.key();
        if (key.policy() == AuditPolicy.REQUIRED) {
            String outcome = key.stage() == Stage.BEFORE_INVOKE ? "BLOCKED" : "REPORTED";
            log.error(MESSAGE, key.policy(), key.stage(), key.source(), key.type(), outcome,
                    summary.count(), summary.windowMillis());
        } else {
            log.warn(MESSAGE, key.policy(), key.stage(), key.source(), key.type(), "DEGRADED",
                    summary.count(), summary.windowMillis());
        }
    }

    private static String type(Throwable cause) {
        if (cause instanceof BaseException error) {
            return error.getErrorCode();
        }
        return cause == null ? "unknown" : cause.getClass().getName();
    }
}
