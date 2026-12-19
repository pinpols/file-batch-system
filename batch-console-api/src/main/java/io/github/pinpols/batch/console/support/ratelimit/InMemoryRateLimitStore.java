package io.github.pinpols.batch.console.support.ratelimit;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 进程内滑动窗口限流存储（B2 端口第二实现）：用于单实例或无 Redis 测试场景。
 * 默认不启用（生产与多副本继续走 {@link RedisRateLimitStore}），仅在显式配置
 * {@code batch.console.rate-limit.store=memory} 时生效。
 *
 * <p>每个限流桶按 {@code ttlSeconds} 记录到期时间，并在访问周期与容量阈值触发时安全回收过期或空闲桶，避免高基数独立键导致堆内存持续增长。
 */
@Component
@ConditionalOnProperty(name = "batch.console.rate-limit.store", havingValue = "memory")
public class InMemoryRateLimitStore implements RateLimitStore {

    private static final int CLEANUP_INTERVAL_OPS = 256;
    private static final int CLEANUP_SIZE_THRESHOLD = 1024;

    private final ConcurrentHashMap<String, WindowBucket> buckets = new ConcurrentHashMap<>();
    private final AtomicInteger opsSinceCleanup = new AtomicInteger(0);

    @Override
    public boolean tryAcquire(String key, long now, long windowStart, int limit, String member, long ttlSeconds) {
        long ttlMillis = Math.max(1L, ttlSeconds) * 1000L;
        long expiresAt = now + ttlMillis;
        maybeCleanupExpired(now);

        while (true) {
            WindowBucket bucket = buckets.computeIfAbsent(key, ignored -> new WindowBucket(expiresAt));
            synchronized (bucket) {
                if (buckets.get(key) != bucket) {
                    continue;
                }
                bucket.evictBefore(windowStart);
                if (bucket.isExpired(now) && bucket.hasNoEntries()) {
                    bucket.refreshExpiry(expiresAt);
                }
                if (bucket.size() >= limit) {
                    bucket.refreshExpiry(expiresAt);
                    return false;
                }
                bucket.add(now, member);
                bucket.refreshExpiry(expiresAt);
                return true;
            }
        }
    }

    /** 主动清理全部已过期或空桶（供周期触发与单测验证）。 */
    public int evictExpiredBuckets(long now) {
        int removed = 0;
        for (Map.Entry<String, WindowBucket> entry : buckets.entrySet()) {
            String key = entry.getKey();
            WindowBucket bucket = entry.getValue();
            synchronized (bucket) {
                if (bucket.isExpired(now) || bucket.hasNoEntries()) {
                    if (buckets.remove(key, bucket)) {
                        removed++;
                    }
                }
            }
        }
        return removed;
    }

    int bucketCount() {
        return buckets.size();
    }

    private void maybeCleanupExpired(long now) {
        int count = opsSinceCleanup.incrementAndGet();
        if (count >= CLEANUP_INTERVAL_OPS || buckets.size() >= CLEANUP_SIZE_THRESHOLD) {
            opsSinceCleanup.set(0);
            evictExpiredBuckets(now);
        }
    }

    private static final class WindowBucket {
        private final ConcurrentSkipListMap<Long, Map<String, Boolean>> entries = new ConcurrentSkipListMap<>();
        private long expiresAt;

        private WindowBucket(long expiresAt) {
            this.expiresAt = expiresAt;
        }

        void evictBefore(long windowStart) {
            entries.headMap(windowStart, true).clear();
        }

        boolean hasNoEntries() {
            return EmptyValues.isEmpty(entries);
        }

        boolean isExpired(long now) {
            return now >= expiresAt;
        }

        void refreshExpiry(long nextExpiresAt) {
            if (nextExpiresAt > expiresAt) {
                expiresAt = nextExpiresAt;
            }
        }

        int size() {
            int total = 0;
            Iterator<Map<String, Boolean>> it = entries.values().iterator();
            while (it.hasNext()) {
                total += it.next().size();
            }
            return total;
        }

        void add(long timestamp, String member) {
            entries.computeIfAbsent(timestamp, ignored -> new ConcurrentHashMap<>())
                    .put(member, Boolean.TRUE);
        }
    }
}
