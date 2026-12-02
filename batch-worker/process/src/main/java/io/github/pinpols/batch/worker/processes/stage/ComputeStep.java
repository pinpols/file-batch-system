package io.github.pinpols.batch.worker.processes.stage;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.service.DryRunGuard;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.support.StageProgress;
import io.github.pinpols.batch.worker.processes.domain.ProcessJobContext;
import io.github.pinpols.batch.worker.processes.domain.ProcessStage;
import io.github.pinpols.batch.worker.processes.domain.ProcessStageResult;

/** PROCESS COMPUTE 阶段:写 staging,委托到 plugin.compute()。 */
@Component
public class ComputeStep implements ProcessStageStep {

    /** Payload 中可选字段,允许业务通过 task params 临时指定 plugin 实现码(用于自定义插件按需 opt-in)。 */
    public static final String ATTR_PROCESS_IMPL_CODE = "processImplCode";

    private static final ObjectMapper ERROR_OBJECT_MAPPER = JsonUtils.newDefaultMapper();

    @Override
    public ProcessStage stage() {
        return ProcessStage.COMPUTE;
    }

    @Override
    public ProcessStageResult execute(ProcessJobContext context) {
        if (DryRunGuard.fromAttributes(context == null ? null : context.getAttributes())
                .isDryRun()) {
            context.getAttributes().put(ProcessRuntimeKeys.PROCESS_PROCESSED_COUNT, 0);
            context.getAttributes().put(PipelineRuntimeKeys.DRY_RUN_SKIPPED, "PROCESS_STAGING_WRITE");
            return ProcessStageResult.success(stage());
        }
        ProcessComputePlugin plugin = context.getResolvedPlugin();
        if (plugin == null) {
            // 没有 plugin 配置时仍允许走通(便于开箱跑通骨架),但写一个 0 行的 processedCount 占位。
            context.getAttributes().putIfAbsent(ProcessRuntimeKeys.PROCESS_PROCESSED_COUNT, 0);
            return ProcessStageResult.success(stage());
        }
        StageProgress.report(context, null, null, Milestone.COMPUTING);
        ProcessStageResult result = plugin.compute(context);
        return result == null
                ? ProcessStageResult.failure(
                        stage(),
                        "PROCESS_COMPUTE_EMPTY_RESULT",
                        "error.process.compute.empty_result",
                        new Object[0],
                        "process compute returned null",
                        ERROR_OBJECT_MAPPER)
                : result;
    }
}
