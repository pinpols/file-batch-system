package io.github.pinpols.batch.orchestrator.domain.view;

/** 批量进度查询的单个任务认领投影（附带所属 pipelineInstanceId）。 */
public record PipelineBatchClaimView(
        Long pipelineInstanceId, Long taskId, String workerCode, String partitionInvocationId) {
    public PipelineProgressClaimView toClaimView() {
        return new PipelineProgressClaimView(taskId, workerCode, partitionInvocationId);
    }
}
