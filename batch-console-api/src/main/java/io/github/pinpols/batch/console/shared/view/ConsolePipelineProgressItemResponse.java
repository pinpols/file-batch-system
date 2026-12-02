package io.github.pinpols.batch.console.shared.view;

import java.time.Instant;
import java.util.List;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;

/** Orchestrator 按 pipeline 聚合的阶段进度；不再包含 workerCode 单槽身份。 */
public record ConsolePipelineProgressItemResponse(
        String stageCode,
        Long rowsProcessed,
        Long totalRowsHint,
        Instant heartbeatAt,
        List<Long> stepRunIds,
        Instant lastAdvanceAt,
        Milestone milestone) {
    public ConsolePipelineProgressItemResponse(
            String stageCode, Long rowsProcessed, Long totalRowsHint, Instant heartbeatAt, List<Long> stepRunIds) {
        this(stageCode, rowsProcessed, totalRowsHint, heartbeatAt, stepRunIds, null, null);
    }

    public ConsolePipelineProgressItemResponse(
            String stageCode, Long rowsProcessed, Long totalRowsHint, Instant heartbeatAt) {
        this(stageCode, rowsProcessed, totalRowsHint, heartbeatAt, List.of());
    }
}
