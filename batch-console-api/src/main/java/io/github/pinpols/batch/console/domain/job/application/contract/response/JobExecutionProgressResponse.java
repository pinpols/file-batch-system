package io.github.pinpols.batch.console.domain.job.application.contract.response;

import java.time.Instant;
import java.util.List;

import lombok.Builder;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;

@Builder
public record JobExecutionProgressResponse(
        String tenantId,
        Long jobInstanceId,
        String jobCode,
        String instanceStatus,
        Instant generatedAt,
        Instant startedAt,
        Instant finishedAt,
        Integer expectedPartitions,
        Long workflowRunId,
        String nodeCode,
        Long pipelineInstanceId,
        String pipelineStatus,
        String currentStage,
        String systemPipelineCode,
        Integer systemPipelineVersion,
        boolean stageGraphAvailable,
        List<StatusCount> counts,
        List<Stage> stages) {
    public record StatusCount(String scope, String status, Long count) {}

    public record Stage(
            String stageCode,
            String stageStatus,
            Long stepRunId,
            Integer runSeq,
            Long rowsProcessed,
            Instant lastHeartbeatAt,
            String errorCode,
            Long checkpointRows,
            Instant checkpointUpdatedAt,
            Instant lastAdvanceAt,
            Milestone milestone) {
        public Stage(
                String stageCode,
                String stageStatus,
                Long stepRunId,
                Integer runSeq,
                Long rowsProcessed,
                Instant lastHeartbeatAt,
                String errorCode) {
            this(
                    stageCode,
                    stageStatus,
                    stepRunId,
                    runSeq,
                    rowsProcessed,
                    lastHeartbeatAt,
                    errorCode,
                    null,
                    null,
                    null,
                    null);
        }

        public Stage(
                String stageCode,
                String stageStatus,
                Long stepRunId,
                Integer runSeq,
                Long rowsProcessed,
                String errorCode,
                Long checkpointRows,
                Instant checkpointUpdatedAt) {
            this(
                    stageCode,
                    stageStatus,
                    stepRunId,
                    runSeq,
                    rowsProcessed,
                    null,
                    errorCode,
                    checkpointRows,
                    checkpointUpdatedAt,
                    null,
                    null);
        }
    }
}
