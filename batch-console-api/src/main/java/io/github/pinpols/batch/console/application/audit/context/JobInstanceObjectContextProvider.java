package io.github.pinpols.batch.console.application.audit.context;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver.ResolvedObjectContext;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisActionResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisEvidenceResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobExecutionLogQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobExecutionLogResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;

/** 作业实例（JOB_INSTANCE）对象上下文解析策略。 */
@Component
@RequiredArgsConstructor
public class JobInstanceObjectContextProvider implements AiObjectContextProvider {

    private final ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;

    @Override
    public String supportedObjectType() {
        return AiObjectContextSupport.OBJECT_JOB_INSTANCE;
    }

    @Override
    public Optional<ResolvedObjectContext> resolve(String tenantId, long jobInstanceId) {
        ConsoleQueryApplicationService queryService = queryServiceProvider.getIfAvailable();
        if (queryService == null) {
            return Optional.empty();
        }
        ConsoleJobInstanceResponse instance;
        try {
            instance = queryService.jobInstance(tenantId, jobInstanceId);
        } catch (BizException ex) {
            return Optional.empty();
        }
        if (instance == null || !tenantId.equals(instance.tenantId())) {
            return Optional.empty();
        }
        Instant collectedAt = Instant.now();
        String status = instance.instanceStatus() == null ? "UNKNOWN" : instance.instanceStatus();
        String category;
        String reason;
        if (AiObjectContextSupport.FAILED_STATUSES.contains(status)) {
            category = "STEP_FAILED";
            String failureClass = EmptyValues.hasText(instance.failureClass()) ? instance.failureClass() : "-";
            reason = "作业 " + instance.jobCode() + " 处于 " + status + "（failureClass=" + failureClass + "）";
        } else if (Boolean.TRUE.equals(instance.retryFlag())) {
            category = "RETRYING";
            reason = "作业 " + instance.jobCode() + " 已触发重试，当前状态 " + status;
        } else if (AiObjectContextSupport.WAIT_STATUSES.contains(status)
                || AiObjectContextSupport.PENDING_STATUSES.contains(status)
                || "READY".equals(status)) {
            category = "WAITING_OR_QUEUED";
            reason = "作业 " + instance.jobCode() + " 处于排队或等待状态（" + status + "）";
        } else if (AiObjectContextSupport.SUCCESS_STATUSES.contains(status)) {
            category = "COMPLETED";
            reason = "作业 " + instance.jobCode() + " 已结束（" + status + "）";
        } else {
            category = "RUNNING";
            reason = "作业 " + instance.jobCode() + " 正在执行中（" + status + "）";
        }

        String instanceIdText = String.valueOf(instance.id());
        String traceId = instance.traceId();
        List<AiDiagnosisEvidenceResponse> evidences = new ArrayList<>();
        evidences.add(new AiDiagnosisEvidenceResponse(
                AiObjectContextSupport.OBJECT_JOB_INSTANCE, instanceIdText, "作业实例 #" + instanceIdText, collectedAt));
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
        if ("STEP_FAILED".equals(category)) {
            actions.add(new AiDiagnosisActionResponse(
                    AiObjectContextSupport.ACTION_NAVIGATE,
                    AiObjectContextSupport.OBJECT_DEAD_LETTER,
                    null,
                    "核查关联死信/Outbox",
                    null,
                    AiObjectContextSupport.STATUS_CONFIRMED));
        }

        String bizDate = instance.bizDate() == null ? null : instance.bizDate().toString();
        AiDiagnosisSummaryResponse diagnosis = new AiDiagnosisSummaryResponse(
                category,
                AiObjectContextSupport.OBJECT_JOB_INSTANCE,
                instanceIdText,
                bizDate,
                status,
                List.of(instance.jobCode()),
                0,
                reason,
                collectedAt,
                List.copyOf(evidences),
                List.copyOf(actions));

        // 外发给模型的对象快照使用请求内代号与脱敏日志摘录，不暴露真实实例 ID、作业编码、队列编码与 Trace ID。
        String recentLogs = fetchRecentJobLogExcerpts(queryService, tenantId, jobInstanceId);
        String snapshot = """
                objectType=JOB_INSTANCE objectRef=JOB_INST_REF bizDate=%s status=%s failureClass=%s collectedAt=%s
                category=%s
                recentLogs=%s
                """.formatted(
                bizDate == null ? "-" : bizDate,
                status,
                EmptyValues.hasText(instance.failureClass()) ? instance.failureClass() : "-",
                collectedAt,
                category,
                recentLogs).stripTrailing();
        return Optional.of(new ResolvedObjectContext(snapshot, diagnosis));
    }

    private String fetchRecentJobLogExcerpts(
            ConsoleQueryApplicationService queryService, String tenantId, long jobInstanceId) {
        JobExecutionLogQueryRequest request = new JobExecutionLogQueryRequest();
        request.setTenantId(tenantId);
        request.setJobInstanceId(jobInstanceId);
        request.setPageNo(1);
        request.setPageSize(AiObjectContextSupport.MAX_LOG_SNIPPETS);
        try {
            PageResponse<ConsoleJobExecutionLogResponse> page = queryService.jobExecutionLogs(request);
            if (page == null || EmptyValues.isEmpty(page.items())) {
                return "-";
            }
            return page.items().stream()
                    .limit(AiObjectContextSupport.MAX_LOG_SNIPPETS)
                    .map(JobInstanceObjectContextProvider::formatLogExcerpt)
                    .reduce((a, b) -> a + " | " + b)
                    .orElse("-");
        } catch (RuntimeException ex) {
            return "-";
        }
    }

    private static String formatLogExcerpt(ConsoleJobExecutionLogResponse log) {
        String redactedMessage = ConsoleAiSensitiveDataRedactor.redact(log.message());
        String truncatedMessage =
                AiObjectContextSupport.truncate(redactedMessage, AiObjectContextSupport.MAX_LOG_MESSAGE_CHARS);
        return "[" + log.logLevel() + "] " + truncatedMessage;
    }
}
