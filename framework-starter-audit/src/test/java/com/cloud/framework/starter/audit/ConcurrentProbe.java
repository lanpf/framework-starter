package com.cloud.framework.starter.audit;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntToLongFunction;
import java.util.function.LongUnaryOperator;

/** 独立复验入口使用的定量负载。只统计工作线程，准备与最终清算不计时。 */
public final class ConcurrentProbe {
    public static final int OPERATIONS = 65_536;
    private static final int STRIDE = 127;

    private ConcurrentProbe() {}

    private record Sample(long sum, long[] latency, long bytes) {}

    public static void run(String name, int threads, int round, IntToLongFunction operation,
                           LongUnaryOperator verify) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        var ready = new CountDownLatch(threads);
        var start = new CountDownLatch(1);
        var tasks = new ArrayList<Future<Sample>>();
        int count = OPERATIONS / threads;
        com.sun.management.ThreadMXBean memory = ManagementFactory.getPlatformMXBean(com.sun.management.ThreadMXBean.class);
        boolean measureBytes = memory != null && memory.isThreadAllocatedMemorySupported()
                && memory.isThreadAllocatedMemoryEnabled();
        try {
            for (int worker = 0; worker < threads; worker++) {
                int offset = worker;
                tasks.add(pool.submit(() -> {
                    long[] latency = new long[(count + STRIDE - 1) / STRIDE];
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("start timeout");
                    }
                    long before = measureBytes ? memory.getCurrentThreadAllocatedBytes() : 0;
                    long sum = 0;
                    for (int i = 0; i < count; i++) {
                        int index = offset + i * threads;
                        if (i % STRIDE == 0) {
                            long begin = System.nanoTime();
                            sum += operation.applyAsLong(index);
                            latency[i / STRIDE] = System.nanoTime() - begin;
                        } else {
                            sum += operation.applyAsLong(index);
                        }
                    }
                    return new Sample(sum, latency, measureBytes ? memory.getCurrentThreadAllocatedBytes() - before : 0);
                }));
            }
            if (!ready.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("worker timeout");
            }
            long begin = System.nanoTime();
            start.countDown();
            var results = new ArrayList<Sample>();
            for (Future<Sample> task : tasks) {
                results.add(task.get(30, TimeUnit.SECONDS));
            }
            long elapsed = System.nanoTime() - begin;
            long observed = verify.applyAsLong(results.stream().mapToLong(Sample::sum).sum());
            if (round > 0) {
                long[] ns = results.stream().flatMapToLong(r -> Arrays.stream(r.latency())).sorted().toArray();
                long bytes = results.stream().mapToLong(Sample::bytes).sum();
                System.out.printf(Locale.ROOT, "%s,%d,%d,%.3f,%d,%d,%.2f,%d%n", name, threads, round,
                        OPERATIONS * 1e3 / elapsed, ns[ns.length / 2], ns[ns.length * 99 / 100],
                        measureBytes ? (double) bytes / OPERATIONS : -1, observed);
            }
        } finally {
            start.countDown();
            pool.shutdownNow();
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
                throw new AssertionError("worker shutdown timeout");
            }
        }
    }
}
