package io.github.pinpols.batch.console.domain.file.application.contract.response;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;

public record ConsoleFilePipelineStepProgressResponse(
        Long stepId,
        Long pipelineInstanceId,
        String stepCode,
        String stageCode,
        Long rowsProcessed,
        Long totalRowsHint,
        Long lastHeartbeatAt,
        String stepStatus,
        Integer runSeq,
        String errorCode,
        Long checkpointRows,
        Long checkpointUpdatedAt,
        Long lastAdvanceAt,
        Milestone milestone) {}
