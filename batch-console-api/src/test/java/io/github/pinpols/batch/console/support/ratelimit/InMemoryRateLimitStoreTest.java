package io.github.pinpols.batch.console.support.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("进程内限流存储: 窗口上限、超限拒绝与过期滑动释放")
class InMemoryRateLimitStoreTest {

    @Test
    @DisplayName("窗口内达上限后拒绝，旧记录滑出窗口后允许再次获取")
    void shouldEnforceWindowLimitAndEvictExpiredEntries() {
        InMemoryRateLimitStore store = new InMemoryRateLimitStore();

        assertThat(store.tryAcquire("k1", 1000L, 0L, 2, "m1", 60)).isTrue();
        assertThat(store.tryAcquire("k1", 1010L, 0L, 2, "m2", 60)).isTrue();
        assertThat(store.tryAcquire("k1", 1020L, 0L, 2, "m3", 60)).isFalse();

        // 窗口起点推进到 1005，m1(1000) 被淘汰，剩余 1 条 < limit=2，允许新请求通过
        assertThat(store.tryAcquire("k1", 2000L, 1005L, 2, "m4", 60)).isTrue();
    }

    @Test
    @DisplayName("R6: 大量独立限流键在 TTL 到期后被自动回收，避免内存持续增长")
    void shouldReclaimExpiredBucketsForHighCardinalityKeys() {
        InMemoryRateLimitStore store = new InMemoryRateLimitStore();
        long t0 = 10_000L;
        for (int i = 0; i < 10_000; i++) {
            assertThat(store.tryAcquire("user-key-" + i, t0, t0 - 1_000L, 5, "m-" + i, 1L))
                    .isTrue();
        }
        assertThat(store.bucketCount()).isEqualTo(10_000);

        // 超过 1 秒 TTL 后新增 1 个键，触发过期桶清理，仅保留当前活跃键
        long afterTtl = t0 + 1_200L;
        assertThat(store.tryAcquire("fresh-key", afterTtl, afterTtl - 1_000L, 5, "m-fresh", 1L))
                .isTrue();
        assertThat(store.bucketCount()).isEqualTo(1);
    }
}
