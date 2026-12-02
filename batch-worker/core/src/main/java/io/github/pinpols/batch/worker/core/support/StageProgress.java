package io.github.pinpols.batch.worker.core.support;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineStageProgressRegistry;

/** 将阶段内的低频采样交给现有 Worker 心跳。绑定只在步骤执行期间有效。 */
public record StageProgress(PipelineStageProgressRegistry registry, String stageCode) {
    void bind(ExecutionContext context) {
        context.setStageProgress(this);
    }

    void clear(ExecutionContext context) {
        context.setStageProgress(null);
        registry.clear(context, stageCode);
    }

    public static void report(ExecutionContext context, Long rows, Long total, Milestone milestone) {
        StageProgress progress = context.getStageProgress();
        if (progress != null) {
            progress.registry.publish(context, progress.stageCode, rows, total, milestone);
        }
    }
}
