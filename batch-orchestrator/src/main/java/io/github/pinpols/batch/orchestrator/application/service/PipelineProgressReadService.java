package io.github.pinpols.batch.orchestrator.application.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineBatchClaimView;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineBatchStageView;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressClaimView;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressStageView;
import io.github.pinpols.batch.orchestrator.infrastructure.progress.PipelineStageProgressCache;
import io.github.pinpols.batch.orchestrator.mapper.PipelineProgressClaimMapper;

/** 在同一租户事务快照中核对认领与阶段，禁止跨认领复用缓存。 */
@Service
@RequiredArgsConstructor
public class PipelineProgressReadService {
    private static final int MAX_BATCH_IDS = 100;

    private final PipelineProgressClaimMapper mapper;
    private final PipelineStageProgressCache cache;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<PipelineProgressItem> snapshot(String tenantId, Long pipelineInstanceId) {
        mapper.setTenantContext(tenantId);
        List<PipelineProgressClaimView> claims = mapper.selectLiveClaims(tenantId, pipelineInstanceId);
        if (EmptyValues.isEmpty(claims)) {
            return List.of();
        }
        List<PipelineProgressStageView> stages = mapper.selectRunningStages(tenantId, pipelineInstanceId);
        return toItems(cache.snapshotByPipeline(tenantId, pipelineInstanceId, claims, stages));
    }

    /** 批量读取多条 Pipeline 的实时阶段进度（最多 100 条），减少跨服务与数据库往返。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<Long, List<PipelineProgressItem>> snapshotBatch(String tenantId, List<Long> pipelineInstanceIds) {
        if (!EmptyValues.hasText(tenantId) || EmptyValues.isEmpty(pipelineInstanceIds)) {
            return Map.of();
        }
        List<Long> normalized = pipelineInstanceIds.stream()
                .filter(Objects::nonNull)
                .filter(id -> id > 0)
                .distinct()
                .limit(MAX_BATCH_IDS)
                .toList();
        if (EmptyValues.isEmpty(normalized)) {
            return Map.of();
        }
        mapper.setTenantContext(tenantId);
        List<PipelineBatchClaimView> claimRows = mapper.selectLiveClaimsByPipelines(tenantId, normalized);
        Map<Long, List<PipelineProgressClaimView>> claimsByPipeline = new LinkedHashMap<>();
        for (PipelineBatchClaimView row : claimRows) {
            claimsByPipeline
                    .computeIfAbsent(row.pipelineInstanceId(), ignored -> new ArrayList<>())
                    .add(row.toClaimView());
        }
        if (EmptyValues.isEmpty(claimsByPipeline)) {
            return Map.of();
        }
        List<Long> claimedIds =
                normalized.stream().filter(claimsByPipeline::containsKey).toList();
        List<PipelineBatchStageView> stageRows = mapper.selectRunningStagesByPipelines(tenantId, claimedIds);
        Map<Long, List<PipelineProgressStageView>> stagesByPipeline = new LinkedHashMap<>();
        for (PipelineBatchStageView row : stageRows) {
            stagesByPipeline
                    .computeIfAbsent(row.pipelineInstanceId(), ignored -> new ArrayList<>())
                    .add(row.toStageView());
        }
        Map<Long, List<PipelineStageProgressCache.PipelineSnapshot>> snapshots =
                cache.snapshotByPipelines(tenantId, claimedIds, claimsByPipeline, stagesByPipeline);
        Map<Long, List<PipelineProgressItem>> result = new LinkedHashMap<>(snapshots.size());
        for (Map.Entry<Long, List<PipelineStageProgressCache.PipelineSnapshot>> entry : snapshots.entrySet()) {
            List<PipelineProgressItem> items = toItems(entry.getValue());
            if (!EmptyValues.isEmpty(items)) {
                result.put(entry.getKey(), items);
            }
        }
        return result;
    }

    private static List<PipelineProgressItem> toItems(List<PipelineStageProgressCache.PipelineSnapshot> snapshots) {
        return snapshots.stream()
                .map(snapshot -> new PipelineProgressItem(
                        snapshot.stageCode(),
                        snapshot.rowsProcessed(),
                        snapshot.totalRowsHint(),
                        snapshot.heartbeatAt(),
                        snapshot.stepRunIds(),
                        snapshot.lastAdvanceAt(),
                        snapshot.milestone()))
                .toList();
    }

    public record PipelineProgressItem(
            String stageCode,
            Long rowsProcessed,
            Long totalRowsHint,
            Instant heartbeatAt,
            List<Long> stepRunIds,
            Instant lastAdvanceAt,
            Milestone milestone) {}
}
