package com.cloud.framework.starter.outbox.reliable;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.LongSupplier;

/** 同一轮扫描的五个字段一起提交，由成功轮换窗口的调用方汇总。 */
final class OutboxScanWindow {
    private static final int STRIPES = 16;
    private static final int STRIDE = 32;
    private final long interval;
    private final LongSupplier ticker;
    private final long createdAt;
    private final AtomicReference<Window> current = new AtomicReference<>();

    OutboxScanWindow(Duration interval, LongSupplier ticker) {
        this.interval = interval.toNanos();
        this.ticker = ticker;
        createdAt = ticker.getAsLong();
    }

    Optional<Summary> record(OutboxMonitor.Scan scan) {
        while (true) {
            Window window = current.get();
            long now = ticker.getAsLong();
            long elapsed = now - (window == null ? createdAt : window.start());
            if (window == null || elapsed >= interval) {
                if (current.compareAndSet(window, new Window(now))) {
                    Totals pending = window == null ? Totals.ZERO : window.closeAndSum();
                    return Optional.of(new Summary(TimeUnit.NANOSECONDS.toMillis(elapsed), pending.append(scan)));
                }
            } else if (window.tryAppend(scan)) {
                return Optional.empty();
            }
        }
    }

    record Summary(long windowMillis, Totals totals) {}

    record Totals(long runs, long processed, long published, long failures, long limited) {
        private static final Totals ZERO = new Totals(0, 0, 0, 0, 0);
        private static final Totals CLOSED = new Totals(-1, 0, 0, 0, 0);

        Totals append(OutboxMonitor.Scan scan) {
            return plus(1, scan.processed, scan.published, scan.failed, scan.limited ? 1 : 0);
        }

        private Totals plus(long runs, long processed, long published, long failures, long limited) {
            return new Totals(add(this.runs, runs), add(this.processed, processed), add(this.published, published),
                    add(this.failures, failures), add(this.limited, limited));
        }

        private static long add(long count, long delta) {
            return delta > Long.MAX_VALUE - count ? Long.MAX_VALUE : count + delta;
        }
    }

    private record Window(long start, AtomicReferenceArray<Totals> slots) {
        Window(long start) {
            this(start, new AtomicReferenceArray<>(STRIPES * STRIDE));
        }

        boolean tryAppend(OutboxMonitor.Scan scan) {
            int index = (int) (Thread.currentThread().getId() & (STRIPES - 1)) * STRIDE;
            Totals value = slots.get(index);
            return value != Totals.CLOSED && slots.compareAndSet(index, value,
                    (value == null ? Totals.ZERO : value).append(scan));
        }

        Totals closeAndSum() {
            Totals total = Totals.ZERO;
            for (int i = 0; i < STRIPES; i++) {
                // 封存前提交的整轮数据在此领取，封存后的写入会重试当前窗口。
                Totals value = slots.getAndSet(i * STRIDE, Totals.CLOSED);
                if (value != null) {
                    total = total.plus(value.runs(), value.processed(), value.published(), value.failures(), value.limited());
                }
            }
            return total;
        }
    }
}
