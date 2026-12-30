package com.cloud.framework.starter.audit.failure;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.starter.audit.ConcurrentProbe;
import com.cloud.framework.starter.audit.definition.CompilationProbe;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.cloud.framework.starter.audit.ConcurrentProbe.OPERATIONS;

public final class AuditBenchmark {
    public static void main(String[] args) throws Exception {
        System.out.println("scenario,threads,round,Mops,p50_ns,p99_ns,bytes_per_op,observed");
        for (int threads : new int[]{1, 8, 32}) {
            for (int round = -1; round <= 5; round++) {
                for (int keys : new int[]{1, 32, 256}) {
                    var failures = new AuditFailure[keys];
                    for (int i = 0; i < keys; i++) {
                        failures[i] = new AuditFailure(AuditPolicy.REQUIRED, AuditFailure.Stage.WRITE, "writer" + i, null);
                    }
                    handler(threads, round, failures, false);
                    fallback(threads, round, failures);
                    if (keys == 256) {
                        handler(threads, round, failures, true);
                    }
                }
                CompilationProbe.failure(threads, round);
            }
        }
    }

    private static void handler(int threads, int round, AuditFailure[] failures, boolean reject) throws Exception {
        var now = new AtomicLong();
        var window = new AuditFailureWindow(now::get);
        var attempts = new AtomicLong();
        var rejected = new RejectedExecutionException("full");
        try (var handler = new DefaultAuditFailureHandler(null, task -> {
            attempts.incrementAndGet();
            if (reject) {
                throw rejected;
            }
            task.run();
        }, window)) {
            for (AuditFailure failure : failures) {
                handler.handle(failure);
            }
            long categories = Math.min(failures.length, 33);
            if (attempts.get() != categories) {
                throw new AssertionError("initial classification");
            }
            ConcurrentProbe.run(reject ? "reject-rotate" : "default-" + failures.length, threads, round, i -> {
                if (reject && i % 128 == 0) {
                    now.addAndGet(TimeUnit.MINUTES.toNanos(1));
                }
                handler.handle(failures[i % failures.length]);
                return 1;
            }, calls -> {
                // 冻结时间时只提交预填的首条。拒绝时所有摘要都必须归还到窗口。
                long pending = window.drain(true).stream().mapToLong(AuditFailureWindow.Summary::count).sum();
                long delivered = reject ? 0 : attempts.get();
                if (calls != OPERATIONS || pending + delivered != OPERATIONS + failures.length
                        || (reject ? attempts.get() <= categories : attempts.get() != categories)) {
                    throw new AssertionError("lost or duplicate summary");
                }
                return attempts.get();
            });
        }
    }

    private static void fallback(int threads, int round, AuditFailure[] failures) throws Exception {
        var delivered = new AtomicLong();
        var error = new IllegalStateException("diagnostic");
        AuditFailureHandler broken = failure -> {
            throw error;
        };
        try (var fallback = new AuditFailureFallback(() -> 0L, summary -> delivered.addAndGet(summary.count()))) {
            for (AuditFailure failure : failures) {
                fallback.report(broken, failure);
            }
            if (delivered.get() != Math.min(failures.length, 33)) {
                throw new AssertionError("fallback classification");
            }
            ConcurrentProbe.run("fallback-" + failures.length, threads, round, i -> {
                fallback.report(broken, failures[i % failures.length]);
                return 1;
            }, calls -> {
                fallback.close();
                if (calls != OPERATIONS || delivered.get() != OPERATIONS + failures.length) {
                    throw new AssertionError("fallback close count");
                }
                return delivered.get();
            });
        }
    }
}
