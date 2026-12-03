package io.github.pinpols.batch.orchestrator.infrastructure.progress;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto;
import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.redis.BatchRedisKeys;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressClaimView;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressStageView;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorRedisSupport;

/**
 * Pipeline stage 行级进度的共享缓存（Redis 优先，本地内存兜底）。
 *
 * <p>使用 task/pipeline/stage 精确键隔离并发任务；多副本下心跳写入共享 Redis Hash，任意副本均可读到实时样本，
 * Redis 不可用或单机测试未配置时自动回退进程内缓存。缓存仅用于实时展示，持久化续跑仍由 {@code pipeline_progress} 表承担。
 */
@Component
public class PipelineStageProgressCache {

    private static final Duration TTL = Duration.ofMinutes(5);

    private final Clock clock;
    private final OrchestratorRedisSupport redis;
    private Instant nextSweep = Instant.MIN;
    private final Map<TaskKey, Snapshot> taskStore = new ConcurrentHashMap<>();
    private final Map<TaskKey, WorkerKey> taskOwners = new ConcurrentHashMap<>();
    private final Map<WorkerKey, Set<TaskKey>> workerTasks = new ConcurrentHashMap<>();

    @Autowired
    public PipelineStageProgressCache(ObjectProvider<OrchestratorRedisSupport> redisProvider) {
        this(Clock.systemUTC(), redisProvider.getIfAvailable());
    }

    public PipelineStageProgressCache() {
        this(Clock.systemUTC(), null);
    }

    PipelineStageProgressCache(Clock clock) {
        this(clock, null);
    }

    PipelineStageProgressCache(Clock clock, OrchestratorRedisSupport redis) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.redis = redis;
    }

    /** 兼容旧心跳清理；带认领身份的样本由数据库有效性和 TTL 淘汰，防止旧进程空心跳删除新认领。 */
    public synchronized void publish(
            String tenantId, String workerCode, List<WorkerPipelineProgressDto> pipelineProgress) {
        if (!EmptyValues.hasText(tenantId) || !EmptyValues.hasText(workerCode)) {
            return;
        }
        WorkerKey workerKey = new WorkerKey(tenantId, workerCode);
        if (pipelineProgress == null) {
            pipelineProgress = List.of();
        }

        Instant heartbeatAt = clock.instant();
        Instant cutoff = heartbeatAt.minus(TTL);
        if (!heartbeatAt.isBefore(nextSweep)) {
            taskStore.entrySet().stream()
                    .filter(entry -> entry.getValue().heartbeatAt().isBefore(cutoff))
                    .toList()
                    .forEach(entry -> removeExpiredTask(entry.getKey(), entry.getValue()));
            nextSweep = heartbeatAt.plus(Duration.ofMinutes(1));
        }

        Map<Long, Map<String, String>> redisUpdates = redis == null ? Map.of() : new LinkedHashMap<>();
        Set<TaskKey> currentKeys = pipelineProgress.stream()
                .filter(Objects::nonNull)
                .filter(PipelineStageProgressCache::isValid)
                .map(item -> {
                    TaskKey key = new TaskKey(
                            tenantId,
                            item.pipelineInstanceId(),
                            item.taskId(),
                            item.stageCode(),
                            workerCode,
                            item.partitionInvocationId(),
                            item.pipelineStepRunId());
                    Snapshot existing = resolveExistingSnapshot(key);
                    Snapshot updated = updateSample(existing, item, heartbeatAt, key.stepRunId() != null);
                    taskStore.put(key, updated);
                    taskOwners.put(key, workerKey);
                    if (redis != null) {
                        redisUpdates
                                .computeIfAbsent(key.pipelineInstanceId(), ignored -> new LinkedHashMap<>())
                                .put(fieldKey(key), redis.serializeJson(new StoredSample(key, updated)));
                    }
                    return key;
                })
                .collect(Collectors.toUnmodifiableSet());
        if (redis != null) {
            for (Map.Entry<Long, Map<String, String>> batch : redisUpdates.entrySet()) {
                redis.putHashAll(BatchRedisKeys.pipelineStageProgress(tenantId, batch.getKey()), batch.getValue(), TTL);
            }
        }
        Set<TaskKey> previousKeys = workerTasks.put(workerKey, currentKeys);
        if (previousKeys != null) {
            previousKeys.stream()
                    .filter(previous -> !currentKeys.contains(previous))
                    .filter(previous -> previous.stepRunId() == null || !EmptyValues.hasText(previous.invocationId()))
                    .forEach(previous -> {
                        removeIfOwnedBy(previous, workerKey);
                        if (redis != null) {
                            redis.deleteHashField(
                                    BatchRedisKeys.pipelineStageProgress(tenantId, previous.pipelineInstanceId()),
                                    fieldKey(previous));
                        }
                    });
        }
    }

    private Snapshot resolveExistingSnapshot(TaskKey key) {
        if (redis != null) {
            String redisKey = BatchRedisKeys.pipelineStageProgress(key.tenantId(), key.pipelineInstanceId());
            String raw = redis.getHashField(redisKey, fieldKey(key));
            StoredSample stored = redis.deserializeJson(raw, StoredSample.class);
            if (stored != null && stored.snapshot() != null) {
                return stored.snapshot();
            }
        }
        return taskStore.get(key);
    }

    /** 同一步骤尝试内行数单调不退；已上报行数的阶段不应在同一尝试内回退为纯里程碑空行数样本。 */
    private static Snapshot updateSample(
            Snapshot old, WorkerPipelineProgressDto item, Instant receivedAt, boolean identified) {
        Long rows = item.rowsProcessed();
        if (identified && old != null && old.rowsProcessed() != null && (rows == null || old.rowsProcessed() > rows)) {
            return old;
        }
        boolean advanced =
                old == null || !Objects.equals(rows, old.rowsProcessed()) || item.milestone() != old.milestone();
        return new Snapshot(
                rows, item.totalRowsHint(), receivedAt, advanced ? receivedAt : old.lastAdvanceAt(), item.milestone());
    }

    /** 旧协议缓存行为的包内测试入口；生产查询必须传入数据库有效认领和阶段。 */
    synchronized List<PipelineSnapshot> snapshotByPipeline(String tenantId, Long pipelineInstanceId) {
        if (!EmptyValues.hasText(tenantId) || pipelineInstanceId == null) {
            return List.of();
        }
        Instant cutoff = clock.instant().minus(TTL);
        Map<String, List<Snapshot>> grouped = taskStore.entrySet().stream()
                .filter(entry -> tenantId.equals(entry.getKey().tenantId()))
                .filter(entry -> pipelineInstanceId.equals(entry.getKey().pipelineInstanceId()))
                .filter(entry -> {
                    if (entry.getValue().heartbeatAt().isBefore(cutoff)) {
                        removeExpiredTask(entry.getKey(), entry.getValue());
                        return false;
                    }
                    return true;
                })
                .collect(Collectors.groupingBy(
                        entry -> entry.getKey().stageCode(),
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        return grouped.entrySet().stream()
                .map(entry -> aggregate(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(PipelineSnapshot::stageCode))
                .toList();
    }

    /** 只汇总当前有效认领和仍在执行的阶段尝试；重试旧心跳不能覆盖新认领。 */
    public synchronized List<PipelineSnapshot> snapshotByPipeline(
            String tenantId,
            Long pipelineInstanceId,
            List<PipelineProgressClaimView> claims,
            List<PipelineProgressStageView> stages) {
        Map<TaskKey, Snapshot> source = loadEntriesForPipeline(tenantId, pipelineInstanceId);
        return buildPipelineSnapshots(tenantId, pipelineInstanceId, claims, stages, source);
    }

    /** 批量读取多个 Pipeline 的实时阶段进度（单次 Redis pipeline，Redis 不可用时降级本地缓存）。 */
    public synchronized Map<Long, List<PipelineSnapshot>> snapshotByPipelines(
            String tenantId,
            List<Long> pipelineInstanceIds,
            Map<Long, List<PipelineProgressClaimView>> claimsByPipeline,
            Map<Long, List<PipelineProgressStageView>> stagesByPipeline) {
        if (!EmptyValues.hasText(tenantId) || EmptyValues.isEmpty(pipelineInstanceIds)) {
            return Map.of();
        }
        List<Map<Object, Object>> redisBatch = null;
        if (redis != null) {
            List<String> keys = pipelineInstanceIds.stream()
                    .map(id -> BatchRedisKeys.pipelineStageProgress(tenantId, id))
                    .toList();
            redisBatch = redis.entriesBatchOrNull(keys);
        }
        Map<Long, List<PipelineSnapshot>> result = new LinkedHashMap<>();
        for (int i = 0; i < pipelineInstanceIds.size(); i++) {
            Long pipelineId = pipelineInstanceIds.get(i);
            List<PipelineProgressClaimView> claims = claimsByPipeline.getOrDefault(pipelineId, List.of());
            List<PipelineProgressStageView> stages = stagesByPipeline.getOrDefault(pipelineId, List.of());
            if (EmptyValues.isEmpty(claims) || EmptyValues.isEmpty(stages)) {
                result.put(pipelineId, List.of());
                continue;
            }
            Map<TaskKey, Snapshot> source =
                    redisBatch != null && i < redisBatch.size() ? decodeRedisHash(redisBatch.get(i)) : taskStore;
            result.put(pipelineId, buildPipelineSnapshots(tenantId, pipelineId, claims, stages, source));
        }
        return result;
    }

    private Map<TaskKey, Snapshot> loadEntriesForPipeline(String tenantId, Long pipelineInstanceId) {
        if (redis == null) {
            return taskStore;
        }
        Map<Object, Object> raw =
                redis.entriesOrNull(BatchRedisKeys.pipelineStageProgress(tenantId, pipelineInstanceId));
        if (raw == null) {
            return taskStore;
        }
        return decodeRedisHash(raw);
    }

    private Map<TaskKey, Snapshot> decodeRedisHash(Map<Object, Object> raw) {
        if (EmptyValues.isEmpty(raw)) {
            return Map.of();
        }
        Map<TaskKey, Snapshot> decoded = new HashMap<>(raw.size());
        for (Object value : raw.values()) {
            if (value == null) {
                continue;
            }
            StoredSample sample = redis.deserializeJson(value.toString(), StoredSample.class);
            if (sample != null && sample.key() != null && sample.snapshot() != null) {
                decoded.put(sample.key(), sample.snapshot());
            }
        }
        return decoded;
    }

    private List<PipelineSnapshot> buildPipelineSnapshots(
            String tenantId,
            Long pipelineInstanceId,
            List<PipelineProgressClaimView> claims,
            List<PipelineProgressStageView> stages,
            Map<TaskKey, Snapshot> source) {
        Instant cutoff = clock.instant().minus(TTL);
        Comparator<TaskKey> attemptOrder = Comparator.comparing((TaskKey key) -> stages.stream()
                        .filter(stage -> Objects.equals(stage.stepRunId(), key.stepRunId()))
                        .map(PipelineProgressStageView::runSeq)
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(0))
                .thenComparing(TaskKey::stepRunId);
        Map<String, TaskKey> latest = new HashMap<>();
        for (Map.Entry<TaskKey, Snapshot> entry : source.entrySet()) {
            TaskKey key = entry.getKey();
            if (!Objects.equals(tenantId, key.tenantId())
                    || !Objects.equals(pipelineInstanceId, key.pipelineInstanceId())
                    || entry.getValue().heartbeatAt().isBefore(cutoff)
                    || !EmptyValues.hasText(key.invocationId())
                    || key.stepRunId() == null) {
                continue;
            }
            boolean claimed = claims.stream()
                    .anyMatch(claim -> Objects.equals(claim.taskId(), key.taskId())
                            && Objects.equals(claim.workerCode(), key.workerCode())
                            && Objects.equals(claim.partitionInvocationId(), key.invocationId()));
            boolean running = stages.stream()
                    .anyMatch(stage -> Objects.equals(stage.stepRunId(), key.stepRunId())
                            && Objects.equals(stage.stageCode(), key.stageCode()));
            if (claimed && running) {
                String taskStage = key.taskId() + ":" + key.stageCode();
                latest.merge(taskStage, key, (left, right) -> attemptOrder.compare(left, right) >= 0 ? left : right);
            }
        }
        return latest.values().stream().collect(Collectors.groupingBy(TaskKey::stageCode)).entrySet().stream()
                .map(entry -> {
                    List<Snapshot> samples =
                            entry.getValue().stream().map(source::get).toList();
                    Snapshot aggregate = aggregateSnapshots(samples);
                    List<Long> ids = entry.getValue().stream()
                            .map(TaskKey::stepRunId)
                            .distinct()
                            .sorted()
                            .toList();
                    return new PipelineSnapshot(
                            entry.getKey(),
                            aggregate.rowsProcessed(),
                            aggregate.totalRowsHint(),
                            aggregate.heartbeatAt(),
                            ids,
                            aggregate.lastAdvanceAt(),
                            aggregate.milestone());
                })
                .sorted(Comparator.comparing(PipelineSnapshot::stageCode))
                .toList();
    }

    public synchronized void clearAllForTesting() {
        taskStore.clear();
        taskOwners.clear();
        workerTasks.clear();
    }

    private static String fieldKey(TaskKey key) {
        String invocation = key.invocationId() == null ? "" : key.invocationId();
        String stepRun = key.stepRunId() == null ? "" : String.valueOf(key.stepRunId());
        return key.taskId() + "|" + key.stageCode() + "|" + key.workerCode() + "|" + invocation + "|" + stepRun;
    }

    private void removeIfOwnedBy(TaskKey taskKey, WorkerKey workerKey) {
        if (taskOwners.remove(taskKey, workerKey)) {
            taskStore.remove(taskKey);
        }
    }

    private void removeExpiredTask(TaskKey taskKey, Snapshot snapshot) {
        if (!taskStore.remove(taskKey, snapshot)) {
            return;
        }
        WorkerKey owner = taskOwners.remove(taskKey);
        if (owner == null) {
            return;
        }
        Set<TaskKey> indexedTasks = workerTasks.get(owner);
        if (indexedTasks != null && indexedTasks.stream().noneMatch(taskStore::containsKey)) {
            workerTasks.remove(owner, indexedTasks);
        }
    }

    private static boolean isValid(WorkerPipelineProgressDto item) {
        return item.taskId() != null
                && item.pipelineInstanceId() != null
                && EmptyValues.hasText(item.stageCode())
                && (item.rowsProcessed() != null && item.rowsProcessed() >= 0
                        || item.rowsProcessed() == null && item.milestone() != null);
    }

    private static PipelineSnapshot aggregate(String stageCode, List<Snapshot> snapshots) {
        Snapshot aggregate = aggregateSnapshots(snapshots);
        return new PipelineSnapshot(
                stageCode,
                aggregate.rowsProcessed(),
                aggregate.totalRowsHint(),
                aggregate.heartbeatAt(),
                List.of(),
                aggregate.lastAdvanceAt(),
                aggregate.milestone());
    }

    private static Snapshot aggregateSnapshots(List<Snapshot> snapshots) {
        if (snapshots.size() == 1) {
            return snapshots.getFirst();
        }
        Long rowsProcessed = snapshots.stream().allMatch(item -> item.rowsProcessed() != null)
                ? snapshots.stream().mapToLong(Snapshot::rowsProcessed).sum()
                : null;
        boolean allTotalsKnown = snapshots.stream().allMatch(item -> item.totalRowsHint() != null);
        Long totalRowsHint = allTotalsKnown
                ? snapshots.stream().mapToLong(Snapshot::totalRowsHint).sum()
                : null;
        Instant heartbeatAt = snapshots.stream()
                .map(Snapshot::heartbeatAt)
                .max(Instant::compareTo)
                .orElse(null);
        Instant lastAdvanceAt = snapshots.stream()
                .map(Snapshot::lastAdvanceAt)
                .max(Instant::compareTo)
                .orElse(null);
        Milestone firstMilestone = snapshots.getFirst().milestone();
        Milestone milestone =
                snapshots.stream().allMatch(item -> firstMilestone == item.milestone()) ? firstMilestone : null;
        return new Snapshot(rowsProcessed, totalRowsHint, heartbeatAt, lastAdvanceAt, milestone);
    }

    private record WorkerKey(String tenantId, String workerCode) {}

    private record StoredSample(TaskKey key, Snapshot snapshot) {}

    private record TaskKey(
            String tenantId,
            Long pipelineInstanceId,
            Long taskId,
            String stageCode,
            String workerCode,
            String invocationId,
            Long stepRunId) {}

    public record Snapshot(
            Long rowsProcessed, Long totalRowsHint, Instant heartbeatAt, Instant lastAdvanceAt, Milestone milestone) {}

    public record PipelineSnapshot(
            String stageCode,
            Long rowsProcessed,
            Long totalRowsHint,
            Instant heartbeatAt,
            List<Long> stepRunIds,
            Instant lastAdvanceAt,
            Milestone milestone) {}
}
