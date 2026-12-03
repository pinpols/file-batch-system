package io.github.pinpols.batch.orchestrator.domain.view;

/** 批量进度查询的单个运行中阶段投影（附带所属 pipelineInstanceId）。 */
public record PipelineBatchStageView(Long pipelineInstanceId, Long stepRunId, String stageCode, Integer runSeq) {
    public PipelineProgressStageView toStageView() {
        return new PipelineProgressStageView(stepRunId, stageCode, runSeq);
    }
}
