package io.github.pinpols.batch.worker.core.infrastructure;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto;
import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.support.ExecutionContext;

/**
 * 保存当前 Worker 进程内所有并发 pipeline stage 的行级进度。
 *
 * <p>注册表按 task/pipeline/stage 隔离，而不是按 JVM 保存一个全局槽。Worker 默认允许并发多个 CLAIM，单槽会让最后更新的任务
 * 覆盖其他任务，并把错误的行数展示到同一 worker 上运行的其他 pipeline。
 */
@Component
public class PipelineStageProgressRegistry {

    private final Map<Key, WorkerPipelineProgressDto> snapshots = new ConcurrentHashMap<>();

    public void publish(ExecutionContext context, String stageCode, long rowsProcessed, Long totalRowsHint) {
        publish(context, stageCode, rowsProcessed, totalRowsHint, null);
    }

    public void publish(
            ExecutionContext context, String stageCode, Long rowsProcessed, Long totalRowsHint, Milestone milestone) {
        Key key = key(context, stageCode);
        if (key == null) {
            return;
        }
        snapshots.put(
                key,
                new WorkerPipelineProgressDto(
                        key.taskId(),
                        key.pipelineInstanceId(),
                        key.stageCode(),
                        rowsProcessed,
                        totalRowsHint,
                        key.invocationId(),
                        key.stepRunId(),
                        milestone));
    }

    public void clear(ExecutionContext context, String stageCode) {
        Key key = key(context, stageCode);
        if (key != null) {
            snapshots.remove(key);
        }
    }

    public List<WorkerPipelineProgressDto> snapshots() {
        return snapshots.values().stream()
                .sorted(Comparator.comparing(WorkerPipelineProgressDto::pipelineInstanceId)
                        .thenComparing(WorkerPipelineProgressDto::taskId)
                        .thenComparing(WorkerPipelineProgressDto::stageCode))
                .toList();
    }

    private static Key key(ExecutionContext context, String stageCode) {
        if (context == null || !EmptyValues.hasText(stageCode)) {
            return null;
        }
        Long taskId = longValue(context.getAttributes().get(PipelineRuntimeKeys.TASK_ID));
        Long pipelineInstanceId = longValue(context.getAttributes().get(PipelineRuntimeKeys.PIPELINE_INSTANCE_ID));
        if (taskId == null || pipelineInstanceId == null) {
            return null;
        }
        Object invocation = context.getAttributes().get(PipelineRuntimeKeys.PARTITION_INVOCATION_ID);
        Long stepRunId = longValue(context.getAttributes().get(PipelineRuntimeKeys.PIPELINE_STEP_RUN_ID));
        return new Key(
                taskId,
                pipelineInstanceId,
                stageCode,
                invocation == null ? null : String.valueOf(invocation),
                stepRunId);
    }

    private static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            String numericText = String.valueOf(value);
            return Long.valueOf(numericText);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private record Key(Long taskId, Long pipelineInstanceId, String stageCode, String invocationId, Long stepRunId) {}
}
