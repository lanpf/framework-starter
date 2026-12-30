package com.cloud.framework.starter.audit.failure;

import com.cloud.framework.audit.AuditPolicy;
import com.cloud.framework.starter.audit.ConcurrentProbe;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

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
                    var meters = new SimpleMeterRegistry();
                    try {
                        var handler = new DefaultAuditFailureHandler(meters);
                        measure("default", threads, round, failures, handler);
                        long counted = (long) meters.get("framework.audit.failures").counter().count();
                        if (counted != OPERATIONS + keys) {
                            throw new AssertionError("lost failure metrics");
                        }
                    } finally {
                        meters.close();
                    }
                    var fallback = new AuditFailureFallback();
                    var error = new IllegalStateException("unavailable");
                    AuditFailureHandler broken = failure -> {
                        throw error;
                    };
                    measure("fallback", threads, round, failures, failure -> fallback.report(broken, failure));
                }
            }
        }
    }

    private static void measure(String name, int threads, int round, AuditFailure[] failures,
                                AuditFailureHandler handler) throws Exception {
        for (AuditFailure failure : failures) {
            handler.handle(failure);
        }
        ConcurrentProbe.run(name + "-" + failures.length, threads, round, i -> {
            handler.handle(failures[i % failures.length]);
            return 1;
        }, calls -> {
            if (calls != OPERATIONS) {
                throw new AssertionError("incomplete workload");
            }
            return calls;
        });
    }
}
