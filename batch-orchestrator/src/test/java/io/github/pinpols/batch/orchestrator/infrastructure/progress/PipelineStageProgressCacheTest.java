package io.github.pinpols.batch.orchestrator.infrastructure.progress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto;
import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressClaimView;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressStageView;
import io.github.pinpols.batch.orchestrator.infrastructure.progress.PipelineStageProgressCache.PipelineSnapshot;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorRedisSupport;

@DisplayName("流水线阶段进度缓存,验证多租户与多流水线之间的进度隔离,同阶段并行任务的聚合口径以及心跳缺失与过期任务的清理行为")
class PipelineStageProgressCacheTest {

    private PipelineStageProgressCache cache;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-10-04T00:00:00Z"));
        cache = new PipelineStageProgressCache(clock);
    }

    @Test
    @DisplayName("不同租户上报相同流水线与阶段时进度互不串扰,未上报的租户查询为空")
    void shouldNotMixTenants() {
        cache.publish("ta", "w1", List.of(new WorkerPipelineProgressDto(1L, 99L, "LOAD", 1L, null)));
        cache.publish("tb", "w1", List.of(new WorkerPipelineProgressDto(1L, 99L, "LOAD", 2L, null)));
        assertThat(cache.snapshotByPipeline("ta", 99L))
                .extracting(PipelineSnapshot::rowsProcessed)
                .containsExactly(1L);
        assertThat(cache.snapshotByPipeline("tb", 99L))
                .extracting(PipelineSnapshot::rowsProcessed)
                .containsExactly(2L);
        assertThat(cache.snapshotByPipeline("tc", 99L)).isEmpty();
    }

    @Test
    @DisplayName("心跳负载缺失或任务标识缺失时清空既有进度,且流水线标识缺失时查询为空")
    void shouldClearPreviousProgress_whenHeartbeatMissingOrTaskIdAbsent() {
        cache.publish("ta", "w1", List.of(new WorkerPipelineProgressDto(1L, 99L, "LOAD", 1L, null)));
        cache.publish("ta", "w1", null);
        assertThat(cache.snapshotByPipeline("ta", 99L)).isEmpty();
        cache.publish("ta", "w1", List.of(new WorkerPipelineProgressDto(null, 99L, "LOAD", 1L, null)));
        assertThat(cache.snapshotByPipeline("ta", 99L)).isEmpty();
        assertThat(cache.snapshotByPipeline("ta", null)).isEmpty();
    }

    @Test
    @DisplayName("同一流水线同一阶段由多个任务并行上报时进度累加,总量在各方都给出时才汇总")
    void shouldAggregateConcurrentTasksByPipelineAndStage() {
        cache.publish(
                "ta",
                "worker-node-1",
                List.of(
                        new WorkerPipelineProgressDto(11L, 99L, "LOAD", 40L, 100L),
                        new WorkerPipelineProgressDto(12L, 99L, "LOAD", 30L, 100L),
                        new WorkerPipelineProgressDto(13L, 99L, "VALIDATE", 10L, null)));

        Map<String, PipelineSnapshot> result = cache.snapshotByPipeline("ta", 99L).stream()
                .collect(Collectors.toMap(PipelineSnapshot::stageCode, item -> item));

        assertThat(result.get("LOAD").rowsProcessed()).isEqualTo(70L);
        assertThat(result.get("LOAD").totalRowsHint()).isEqualTo(200L);
        assertThat(result.get("VALIDATE").rowsProcessed()).isEqualTo(10L);
        assertThat(result.get("VALIDATE").totalRowsHint()).isNull();
    }

    @Test
    @DisplayName("执行节点下一次心跳不再上报某任务时移除该任务进度,避免陈旧数据长期残留")
    void shouldRemoveTaskMissingFromNextWorkerHeartbeat() {
        cache.publish("ta", "worker-node-1", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 40L, null)));
        cache.publish("ta", "worker-node-1", List.of());

        assertThat(cache.snapshotByPipeline("ta", 99L)).isEmpty();
    }

    @Test
    @DisplayName("同一执行节点上报多个流水线的进度时按流水线标识隔离,互不串扰")
    void shouldNotMixPipelinesRunningOnSameWorker() {
        cache.publish(
                "ta",
                "worker-node-1",
                List.of(
                        new WorkerPipelineProgressDto(11L, 99L, "LOAD", 40L, null),
                        new WorkerPipelineProgressDto(12L, 100L, "LOAD", 900L, null)));

        assertThat(cache.snapshotByPipeline("ta", 99L))
                .extracting(PipelineSnapshot::rowsProcessed)
                .containsExactly(40L);
        assertThat(cache.snapshotByPipeline("ta", 100L))
                .extracting(PipelineSnapshot::rowsProcessed)
                .containsExactly(900L);
    }

    @Test
    @DisplayName("旧执行节点上报空心跳时只清理自身任务,不影响新节点已上报的进度")
    void shouldKeepNewNodeSnapshot_whenOldNodeReportsEmptyHeartbeat() {
        cache.publish("ta", "old-worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 1L, 100L)));
        cache.publish("ta", "new-worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 2L, 100L)));
        cache.publish("ta", "old-worker", List.of());

        assertThat(cache.snapshotByPipeline("ta", 99L))
                .extracting(PipelineSnapshot::rowsProcessed)
                .containsExactly(2L);
    }

    @Test
    @DisplayName("任一分片缺少总量提示时不汇总总量,避免给出不完整的进度占比")
    void shouldWithholdAggregatedTotal_whenAnyShardTotalMissing() {
        cache.publish("ta", "w1", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 40L, 100L)));
        cache.publish("ta", "w2", List.of(new WorkerPipelineProgressDto(12L, 99L, "LOAD", 30L, null)));

        assertThat(cache.snapshotByPipeline("ta", 99L)).singleElement().satisfies(snapshot -> {
            assertThat(snapshot.rowsProcessed()).isEqualTo(70L);
            assertThat(snapshot.totalRowsHint()).isNull();
        });
    }

    @Test
    @DisplayName("任务超过心跳有效期后自动过期移除,查询结果为空")
    void shouldRemoveExpiredTaskFromPipeline() {
        cache.publish("ta", "worker-node-1", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 40L, null)));
        clock.advance(Duration.ofMinutes(6));

        assertThat(cache.snapshotByPipeline("ta", 99L)).isEmpty();
    }

    @Test
    @DisplayName("旧执行迟到心跳不能覆盖同任务新认领的进度")
    void shouldKeepCurrentInvocationWhenOldWorkerPublishesLate() {
        cache.publish("ta", "worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 2L, 100L, "new", 700L)));
        cache.publish(
                "ta", "worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 999L, 100L, "old", 699L)));
        var claims = List.of(new PipelineProgressClaimView(11L, "worker", "new"));
        assertThat(cache.snapshotByPipeline("ta", 99L, claims, List.of(new PipelineProgressStageView(700L, "LOAD", 2))))
                .extracting(PipelineSnapshot::rowsProcessed)
                .containsExactly(2L);
    }

    @Test
    @DisplayName("无有效认领或认领身份不匹配时不返回缓存进度")
    void shouldWithholdProgressWithoutCurrentClaim() {
        cache.publish(
                "ta", "worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 999L, 100L, "old", 699L)));
        assertThat(cache.snapshotByPipeline("ta", 99L, List.of(), List.of())).isEmpty();
        var claims = List.of(new PipelineProgressClaimView(11L, "other", "old"));
        assertThat(cache.snapshotByPipeline("ta", 99L, claims, List.of(new PipelineProgressStageView(700L, "LOAD", 2))))
                .isEmpty();
    }

    @Test
    @DisplayName("同名旧进程空心跳和计数回退不污染当前阶段，并行分片分别累加")
    void shouldKeepCurrentSamplesAcrossEmptyHeartbeatAndRegressiveCounters() {
        cache.publish(
                "ta",
                "worker",
                List.of(
                        new WorkerPipelineProgressDto(11L, 99L, "LOAD", 20L, 100L, "a", 700L),
                        new WorkerPipelineProgressDto(12L, 99L, "LOAD", 30L, 100L, "b", 701L)));
        cache.publish("ta", "worker", List.of());
        cache.publish("ta", "worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 2L, 100L, "a", 700L)));
        var claims = List.of(
                new PipelineProgressClaimView(11L, "worker", "a"), new PipelineProgressClaimView(12L, "worker", "b"));
        var stages =
                List.of(new PipelineProgressStageView(700L, "LOAD", 1), new PipelineProgressStageView(701L, "LOAD", 1));
        assertThat(cache.snapshotByPipeline("ta", 99L, claims, stages))
                .extracting(PipelineSnapshot::rowsProcessed)
                .containsExactly(50L);
        assertThat(cache.snapshotByPipeline("ta", 99L, claims, List.of())).isEmpty();
        clock.advance(Duration.ofMinutes(6));
        assertThat(cache.snapshotByPipeline("ta", 99L, claims, stages)).isEmpty();
    }

    @Test
    @DisplayName("相同里程碑重复心跳只刷新接收时间，未知行数保持为空")
    void shouldRefreshOnlyHeartbeat_whenMilestoneUnchanged() {
        var claims = List.of(new PipelineProgressClaimView(11L, "worker", "a"));
        var stages = List.of(new PipelineProgressStageView(700L, "COMMIT", 1));
        var publishing = new WorkerPipelineProgressDto(11L, 99L, "COMMIT", null, null, "a", 700L, Milestone.PUBLISHING);
        Instant firstAdvance = clock.instant();
        cache.publish("ta", "worker", List.of(publishing));
        clock.advance(Duration.ofSeconds(30));
        cache.publish("ta", "worker", List.of(publishing));

        var unchanged = cache.snapshotByPipeline("ta", 99L, claims, stages).getFirst();
        assertThat(unchanged.rowsProcessed()).isNull();
        assertThat(unchanged.lastAdvanceAt()).isEqualTo(firstAdvance);
        assertThat(unchanged.heartbeatAt()).isEqualTo(clock.instant());

        clock.advance(Duration.ofSeconds(30));
        cache.publish(
                "ta",
                "worker",
                List.of(new WorkerPipelineProgressDto(
                        11L, 99L, "COMMIT", null, null, "a", 700L, Milestone.CLEANING_STAGING)));
        var advanced = cache.snapshotByPipeline("ta", 99L, claims, stages).getFirst();
        assertThat(advanced.milestone()).isEqualTo(Milestone.CLEANING_STAGING);
        assertThat(advanced.lastAdvanceAt()).isEqualTo(clock.instant());
    }

    @Test
    @DisplayName("双副本通过共享 Redis 读写实时进度，滚动重启后仍可读且跨副本保留 lastAdvanceAt")
    void shouldShareSamplesAcrossReplicasAndSurviveRestart_whenRedisBacked() {
        Map<String, Map<String, String>> backing = new HashMap<>();
        OrchestratorRedisSupport sharedRedis = inMemoryRedis(backing);
        PipelineStageProgressCache replicaA = new PipelineStageProgressCache(clock, sharedRedis);
        PipelineStageProgressCache replicaB = new PipelineStageProgressCache(clock, sharedRedis);

        var claims = List.of(new PipelineProgressClaimView(11L, "worker", "inv-1"));
        var stages = List.of(new PipelineProgressStageView(700L, "LOAD", 1));
        Instant firstAt = clock.instant();
        replicaA.publish(
                "ta", "worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 120L, 500L, "inv-1", 700L)));

        // 心跳写 A，Console 读 B
        List<PipelineSnapshot> readFromB = replicaB.snapshotByPipeline("ta", 99L, claims, stages);
        assertThat(readFromB).singleElement().satisfies(snap -> {
            assertThat(snap.rowsProcessed()).isEqualTo(120L);
            assertThat(snap.totalRowsHint()).isEqualTo(500L);
            assertThat(snap.lastAdvanceAt()).isEqualTo(firstAt);
        });

        // 相同行数心跳落到 B，lastAdvanceAt 保留 A 的推进时刻
        clock.advance(Duration.ofSeconds(20));
        replicaB.publish(
                "ta", "worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 120L, 500L, "inv-1", 700L)));

        // 模拟滚动重启：全新实例 C 本地内存为空，仍可从 Redis 读到并支持批量查询
        PipelineStageProgressCache replicaC = new PipelineStageProgressCache(clock, sharedRedis);
        Map<Long, List<PipelineSnapshot>> batch =
                replicaC.snapshotByPipelines("ta", List.of(99L, 100L), Map.of(99L, claims), Map.of(99L, stages));
        assertThat(batch.get(99L)).singleElement().satisfies(snap -> {
            assertThat(snap.rowsProcessed()).isEqualTo(120L);
            assertThat(snap.lastAdvanceAt()).isEqualTo(firstAt);
            assertThat(snap.heartbeatAt()).isEqualTo(clock.instant());
        });
        assertThat(batch.get(100L)).isEmpty();
    }

    @Test
    @DisplayName("Redis 不可用时自动降级本地缓存读写")
    void shouldFallbackToLocalCache_whenRedisUnavailable() {
        OrchestratorRedisSupport downRedis = mock(OrchestratorRedisSupport.class);
        when(downRedis.entriesOrNull(anyString())).thenReturn(null);
        when(downRedis.entriesBatchOrNull(anyList())).thenReturn(null);
        when(downRedis.getHashField(anyString(), anyString())).thenReturn(null);
        when(downRedis.serializeJson(any())).thenReturn("{}");

        PipelineStageProgressCache fallbackCache = new PipelineStageProgressCache(clock, downRedis);
        var claims = List.of(new PipelineProgressClaimView(11L, "worker", "inv-1"));
        var stages = List.of(new PipelineProgressStageView(700L, "LOAD", 1));
        fallbackCache.publish(
                "ta", "worker", List.of(new WorkerPipelineProgressDto(11L, 99L, "LOAD", 55L, 200L, "inv-1", 700L)));

        assertThat(fallbackCache.snapshotByPipeline("ta", 99L, claims, stages))
                .singleElement()
                .satisfies(snap -> assertThat(snap.rowsProcessed()).isEqualTo(55L));
        assertThat(fallbackCache
                        .snapshotByPipelines("ta", List.of(99L), Map.of(99L, claims), Map.of(99L, stages))
                        .get(99L))
                .singleElement()
                .satisfies(snap -> assertThat(snap.rowsProcessed()).isEqualTo(55L));
    }

    @SuppressWarnings("unchecked")
    private static OrchestratorRedisSupport inMemoryRedis(Map<String, Map<String, String>> backing) {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        OrchestratorRedisSupport redis = mock(OrchestratorRedisSupport.class);
        when(redis.serializeJson(any())).thenAnswer(inv -> mapper.writeValueAsString(inv.getArgument(0)));
        when(redis.deserializeJson(any(), any())).thenAnswer(inv -> {
            String raw = inv.getArgument(0);
            Class<?> type = inv.getArgument(1);
            return raw == null ? null : mapper.readValue(raw, type);
        });
        doAnswer(inv -> {
                    String key = inv.getArgument(0);
                    Map<String, String> fields = inv.getArgument(1);
                    backing.computeIfAbsent(key, ignored -> new HashMap<>()).putAll(fields);
                    return null;
                })
                .when(redis)
                .putHashAll(anyString(), anyMap(), any(Duration.class));
        when(redis.getHashField(anyString(), anyString())).thenAnswer(inv -> {
            Map<String, String> map = backing.get(inv.getArgument(0));
            return map == null ? null : map.get(inv.getArgument(1));
        });
        when(redis.entriesOrNull(anyString())).thenAnswer(inv -> {
            Map<String, String> map = backing.get(inv.getArgument(0));
            return map == null ? Map.of() : new HashMap<Object, Object>(map);
        });
        when(redis.entriesBatchOrNull(anyList())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(0);
            return keys.stream()
                    .map(k -> {
                        Map<String, String> map = backing.get(k);
                        return map == null ? Map.<Object, Object>of() : new HashMap<Object, Object>(map);
                    })
                    .toList();
        });
        return redis;
    }

    private static final class MutableClock extends Clock {

        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(current, zone);
        }

        @Override
        public Instant instant() {
            return current;
        }

        private void advance(Duration duration) {
            current = current.plus(duration);
        }
    }
}
