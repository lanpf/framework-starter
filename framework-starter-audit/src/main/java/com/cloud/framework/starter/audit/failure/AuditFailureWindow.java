package com.cloud.framework.starter.audit.failure;

import com.cloud.framework.audit.AuditPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;
import lombok.RequiredArgsConstructor;

/** 常规分类独占槽位。溢出分类按策略和阶段隔离，不占用常规槽位。 */
@RequiredArgsConstructor
final class AuditFailureWindow {
    private static final int MAX_KEYS = 32;
    private static final long PERIOD = TimeUnit.MINUTES.toNanos(1);
    private static final String OTHER = "other";

    private final LongSupplier ticker;
    private final ConcurrentHashMap<Key, Bucket> buckets = new ConcurrentHashMap<>();
    private final Semaphore slots = new Semaphore(MAX_KEYS);
    // 预留名额时桶尚未发布。仅在全部常规桶发布后，未知分类才可直接写入溢出桶。
    private final AtomicInteger published = new AtomicInteger();

    record Key(AuditPolicy policy, AuditFailure.Stage stage, String source, String type, String handlerError) {
        Key(AuditPolicy policy, AuditFailure.Stage stage, String source, String type) {
            this(policy, stage, source, type, null);
        }

        private boolean overflow() {
            return OTHER.equals(handlerError) && OTHER.equals(source) && OTHER.equals(type);
        }

        // 只复用固定的策略和阶段组合，不保留超限来源、异常类型或处理器信息。
        private static final Key FLUSH = new Key(null, null, OTHER, OTHER, OTHER);
        private static final Key[][] OVERFLOW = overflowKeys();

        private static Key[][] overflowKeys() {
            AuditPolicy[] policies = AuditPolicy.values();
            AuditFailure.Stage[] stages = AuditFailure.Stage.values();
            Key[][] keys = new Key[policies.length][stages.length];
            for (AuditPolicy policy : policies) {
                for (AuditFailure.Stage stage : stages) {
                    keys[policy.ordinal()][stage.ordinal()] = new Key(policy, stage, OTHER, OTHER, OTHER);
                }
            }
            return keys;
        }

        private Key overflowKey() {
            if (policy == null || stage == null) {
                return policy == null && stage == null ? FLUSH : new Key(policy, stage, OTHER, OTHER, OTHER);
            }
            return OVERFLOW[policy.ordinal()][stage.ordinal()];
        }
    }

    record Summary(Key key, long count, long windowMillis) {}

    Summary record(Key key) {
        long now = ticker.getAsLong();
        return tryRecord(key, now) ? null : recordMiss(key, now);
    }

    long now() {
        return ticker.getAsLong();
    }

    /** 只更新已发布且未到期的桶。封存后 CAS 失败，调用方须在生命周期协调下复查关闭状态。 */
    boolean tryRecord(Key key, long now) {
        Bucket bucket = buckets.get(key);
        if (bucket == null) {
            bucket = buckets.get(key.overflowKey());
            // 先取得溢出桶，再复核满额和原键。名额回收或原键已登记时由慢路径重新分类。
            if (bucket == null || published.get() != MAX_KEYS || buckets.get(key) != null) {
                return false;
            }
        }
        return bucket != null && now - bucket.start < PERIOD && bucket.add(1);
    }

    Summary recordMiss(Key key, long now) {
        return update(key, now, 1, false);
    }

    void restore(Summary rejected) {
        Bucket bucket = buckets.get(rejected.key());
        if (bucket == null || !bucket.add(rejected.count())) {
            update(rejected.key(), ticker.getAsLong(), rejected.count(), true);
        }
    }

    private Summary update(Key key, long now, long count, boolean restoring) {
        Update update = new Update(now, count, restoring);
        if (buckets.compute(key, update) == null) {
            // 在常规键的原子更新结束后再访问溢出键，避免嵌套更新。
            Key overflow = key.overflowKey();
            Bucket bucket = buckets.get(overflow);
            if (bucket == null || (!restoring && now - bucket.start >= PERIOD) || !bucket.add(count)) {
                buckets.compute(overflow, update);
            }
        } else if (update.admitted) {
            published.incrementAndGet();
        }
        return update.summary;
    }

    @RequiredArgsConstructor
    private final class Update implements BiFunction<Key, Bucket, Bucket> {
        private final long now;
        private final long count;
        private final boolean restoring;
        private Summary summary;
        private boolean admitted;

        @Override
        public Bucket apply(Key key, Bucket bucket) {
            if (bucket == null) {
                boolean regular = !key.overflow();
                if (regular && !slots.tryAcquire()) {
                    return null;
                }
                try {
                    Bucket first = new Bucket(now);
                    if (restoring) {
                        first.add(count);
                    } else {
                        summary = new Summary(key, count, 0);
                    }
                    admitted = regular;
                    return first;
                } catch (RuntimeException | Error failure) {
                    if (regular) {
                        slots.release();
                    }
                    throw failure;
                }
            }
            if (restoring || now - bucket.start < PERIOD) {
                if (bucket.single()) {
                    // 同键首次并发创建或单槽 CAS 冲突。保留窗口起点，整批转移已领取的计数。
                    Bucket expanded = new Bucket(bucket.start, Bucket.STRIPES * Bucket.STRIDE);
                    expanded.add(saturatedAdd(bucket.closeAndSum(), count));
                    return expanded;
                }
                bucket.add(count);
                return bucket;
            }
            long total = saturatedAdd(bucket.closeAndSum(), count);
            summary = new Summary(key, total, TimeUnit.NANOSECONDS.toMillis(now - bucket.start));
            return new Bucket(now);
        }
    }

    /** 关闭时由调用方先停止接收。普通刷新只领取到期计数，不阻塞其他分类的记录。 */
    List<Summary> drain(boolean closing) {
        Drain drain = new Drain(ticker.getAsLong(), closing);
        buckets.forEach((key, bucket) -> {
            if (closing || drain.now - bucket.start >= PERIOD) {
                buckets.computeIfPresent(key, drain);
            }
        });
        if (drain.removed > 0) {
            published.addAndGet(-drain.removed);
            slots.release(drain.removed);
        }
        return drain.summaries;
    }

    boolean isEmpty() {
        return buckets.isEmpty();
    }

    @RequiredArgsConstructor
    private static final class Drain implements BiFunction<Key, Bucket, Bucket> {
        private final long now;
        private final boolean closing;
        private final List<Summary> summaries = new ArrayList<>();
        private int removed;

        @Override
        public Bucket apply(Key key, Bucket bucket) {
            long elapsed = now - bucket.start;
            if (!closing && elapsed < PERIOD) {
                return bucket;
            }
            long count = bucket.closeAndSum();
            if (count > 0) {
                summaries.add(new Summary(key, count, TimeUnit.NANOSECONDS.toMillis(elapsed)));
                if (!closing) {
                    return new Bucket(now);
                }
            }
            if (!key.overflow()) {
                removed++;
            }
            return null;
        }
    }

    private static long saturatedAdd(long left, long right) {
        return right > Long.MAX_VALUE - left ? Long.MAX_VALUE : left + right;
    }

    private static final class Bucket {
        private static final int STRIPES = 16;
        private static final int STRIDE = 16;
        private static final long CLOSED = -1;
        private final long start;
        private final AtomicLongArray counts;

        Bucket(long start) {
            this(start, 1);
        }

        Bucket(long start, int length) {
            this.start = start;
            this.counts = new AtomicLongArray(length);
        }

        boolean single() {
            return counts.length() == 1;
        }

        boolean add(long count) {
            if (single()) {
                long value = counts.get(0);
                return value != CLOSED && counts.compareAndSet(0, value, saturatedAdd(value, count));
            }
            int index = (int) (Thread.currentThread().getId() & (STRIPES - 1)) * STRIDE;
            long previous;
            do {
                previous = counts.get(index);
                if (previous == CLOSED) {
                    return false;
                }
            } while (!counts.compareAndSet(index, previous, saturatedAdd(previous, count)));
            return true;
        }

        // 只有同键原子更新可以封存。封存前成功的写入纳入本次摘要，迟到的写入重查当前桶。
        long closeAndSum() {
            long total = 0;
            for (int i = 0; i < counts.length(); i += STRIDE) {
                total = saturatedAdd(total, counts.getAndSet(i, CLOSED));
            }
            return total;
        }
    }
}
