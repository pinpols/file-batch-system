package io.github.pinpols.batch.console.support.ratelimit;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 进程内滑动窗口限流存储（B2 端口第二实现）：用于单实例或无 Redis 测试场景。
 * 默认不启用（生产与多副本继续走 {@link RedisRateLimitStore}），仅在显式配置
 * {@code batch.console.rate-limit.store=memory} 时生效。
 */
@Component
@ConditionalOnProperty(name = "batch.console.rate-limit.store", havingValue = "memory")
public class InMemoryRateLimitStore implements RateLimitStore {

    private final ConcurrentHashMap<String, WindowBucket> buckets = new ConcurrentHashMap<>();

    @Override
    public boolean tryAcquire(String key, long now, long windowStart, int limit, String member, long ttlSeconds) {
        WindowBucket bucket = buckets.computeIfAbsent(key, ignored -> new WindowBucket());
        synchronized (bucket) {
            bucket.evictBefore(windowStart);
            if (bucket.size() >= limit) {
                return false;
            }
            bucket.add(now, member);
            return true;
        }
    }

    private static final class WindowBucket {
        private final ConcurrentSkipListMap<Long, Map<String, Boolean>> entries = new ConcurrentSkipListMap<>();

        void evictBefore(long windowStart) {
            entries.headMap(windowStart, true).clear();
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
