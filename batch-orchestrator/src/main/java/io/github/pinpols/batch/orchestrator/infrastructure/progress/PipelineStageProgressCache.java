package io.github.pinpols.batch.orchestrator.infrastructure.progress;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto;
import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressClaimView;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressStageView;

/**
 * Pipeline stage 行级进度的 orchestrator 节点本地缓存。
 *
 * <p>使用 task/pipeline/stage 精确键隔离并发任务；不再接收进程级标量进度。
 * 缓存仅用于实时展示，持久化续跑仍由 {@code pipeline_progress} 表承担。
 */
@Component
public class PipelineStageProgressCache {

    private static final Duration TTL = Duration.ofMinutes(5);

    private final Clock clock;
    private Instant nextSweep = Instant.MIN;
    private final Map<TaskKey, Snapshot> taskStore = new ConcurrentHashMap<>();
    private final Map<TaskKey, WorkerKey> taskOwners = new ConcurrentHashMap<>();
    private final Map<WorkerKey, Set<TaskKey>> workerTasks = new ConcurrentHashMap<>();

    public PipelineStageProgressCache() {
        this(Clock.systemUTC());
    }

    PipelineStageProgressCache(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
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
                    taskStore.compute(
                            key, (ignored, old) -> updateSample(old, item, heartbeatAt, key.stepRunId() != null));
                    taskOwners.put(key, workerKey);
                    return key;
                })
                .collect(Collectors.toUnmodifiableSet());
        Set<TaskKey> previousKeys = workerTasks.put(workerKey, currentKeys);
        if (previousKeys != null) {
            previousKeys.stream()
                    .filter(previous -> !currentKeys.contains(previous))
                    .filter(previous -> previous.stepRunId() == null || !EmptyValues.hasText(previous.invocationId()))
                    .forEach(previous -> removeIfOwnedBy(previous, workerKey));
        }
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
        Instant cutoff = clock.instant().minus(TTL);
        Comparator<TaskKey> attemptOrder = Comparator.comparing((TaskKey key) -> stages.stream()
                        .filter(stage -> Objects.equals(stage.stepRunId(), key.stepRunId()))
                        .map(PipelineProgressStageView::runSeq)
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(0))
                .thenComparing(TaskKey::stepRunId);
        Map<String, TaskKey> latest = new HashMap<>();
        for (Map.Entry<TaskKey, Snapshot> entry : taskStore.entrySet()) {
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
                            entry.getValue().stream().map(taskStore::get).toList();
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
