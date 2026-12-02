package io.github.pinpols.batch.console.shared.progress;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;

public record PipelineStepProgressSnapshot(
        Long stepId,
        Integer runSeq,
        String stepStatus,
        Long rowsProcessed,
        Long lastHeartbeatAt,
        Long lastAdvanceAt,
        Milestone milestone) {
    public PipelineStepProgressSnapshot(
            Long stepId, Integer runSeq, String stepStatus, Long rowsProcessed, Long lastHeartbeatAt) {
        this(stepId, runSeq, stepStatus, rowsProcessed, lastHeartbeatAt, null, null);
    }
}
