package io.github.pinpols.batch.console.application.audit.context;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver.ResolvedObjectContext;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisActionResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisEvidenceResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.governance.application.contract.response.ConsoleDeadLetterTaskResponse;

/** 死信任务（DEAD_LETTER）对象上下文解析策略。 */
@Component
@RequiredArgsConstructor
public class DeadLetterObjectContextProvider implements AiObjectContextProvider {

    private final ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;

    @Override
    public String supportedObjectType() {
        return AiObjectContextSupport.OBJECT_DEAD_LETTER;
    }

    @Override
    public Optional<ResolvedObjectContext> resolve(String tenantId, long deadLetterId) {
        ConsoleQueryApplicationService queryService = queryServiceProvider.getIfAvailable();
        if (queryService == null) {
            return Optional.empty();
        }
        ConsoleDeadLetterTaskResponse task;
        try {
            task = queryService.deadLetter(tenantId, deadLetterId);
        } catch (BizException ex) {
            return Optional.empty();
        }
        if (task == null || !Long.valueOf(deadLetterId).equals(task.id()) || !tenantId.equals(task.tenantId())) {
            return Optional.empty();
        }
        Instant collectedAt = Instant.now();
        String taskIdText = String.valueOf(task.id());
        String status = EmptyValues.hasText(task.replayStatus()) ? task.replayStatus() : "PENDING";
        String errorClass = EmptyValues.hasText(task.errorClass()) ? task.errorClass() : "-";
        String redactedReason = ConsoleAiSensitiveDataRedactor.redact(task.deadLetterReason());
        String deadLetterReason =
                AiObjectContextSupport.truncate(redactedReason, AiObjectContextSupport.MAX_LOG_MESSAGE_CHARS);
        String reason = "死信任务 #" + taskIdText + "（" + task.sourceType() + "）错误类=" + errorClass + "：" + deadLetterReason;

        String traceId = task.traceId();
        List<AiDiagnosisEvidenceResponse> evidences = new ArrayList<>();
        evidences.add(new AiDiagnosisEvidenceResponse(
                AiObjectContextSupport.OBJECT_DEAD_LETTER, taskIdText, "死信任务 #" + taskIdText, collectedAt));
        if (EmptyValues.hasText(traceId)) {
            evidences.add(new AiDiagnosisEvidenceResponse("TRACE", traceId, "链路 " + traceId, collectedAt));
        }

        List<AiDiagnosisActionResponse> actions = new ArrayList<>();
        if (EmptyValues.hasText(traceId)) {
            actions.add(new AiDiagnosisActionResponse(
                    AiObjectContextSupport.ACTION_NAVIGATE,
                    "TRACE",
                    traceId,
                    "查看执行链路/日志",
                    null,
                    AiObjectContextSupport.STATUS_CONFIRMED));
        }
        actions.add(new AiDiagnosisActionResponse(
                AiObjectContextSupport.ACTION_NAVIGATE,
                AiObjectContextSupport.OBJECT_DEAD_LETTER,
                taskIdText,
                "打开死信详情与重放",
                null,
                AiObjectContextSupport.STATUS_CONFIRMED));

        AiDiagnosisSummaryResponse diagnosis = new AiDiagnosisSummaryResponse(
                "DEAD_LETTER_TASK",
                AiObjectContextSupport.OBJECT_DEAD_LETTER,
                taskIdText,
                null,
                status,
                List.of(task.sourceType() + "#" + task.sourceId()),
                0,
                reason,
                collectedAt,
                List.copyOf(evidences),
                List.copyOf(actions));

        // 外发给模型的死信快照使用请求内代号与脱敏原因，不暴露真实死信 ID、来源对象 ID 与 Trace ID。
        String snapshot = """
                objectType=DEAD_LETTER objectRef=DLQ_REF sourceType=%s replayStatus=%s replayCount=%s errorClass=%s collectedAt=%s
                deadLetterReason=%s
                """.formatted(
                task.sourceType(),
                status,
                task.replayCount() == null ? 0 : task.replayCount(),
                errorClass,
                collectedAt,
                deadLetterReason).stripTrailing();
        return Optional.of(new ResolvedObjectContext(snapshot, diagnosis));
    }
}
