package io.github.pinpols.batch.console.application.audit;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.contract.request.auth.AiPageContextRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisActionResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisEvidenceResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.governance.application.contract.query.DeadLetterQueryRequest;
import io.github.pinpols.batch.console.domain.governance.application.contract.response.ConsoleDeadLetterTaskResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobExecutionLogQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobExecutionLogResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowExecutionQueryService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowExecutionProgressResponse;

/**
 * 服务端跨限界上下文 AI 对象级上下文解析器（位于 application.audit 协调层）：
 * 仅接受白名单对象类型（WORKFLOW_RUN / JOB_INSTANCE / DEAD_LETTER），严格使用当前认证租户通过只读服务
 * 二次校验并拉取实态快照；跨租户或不存在对象统一静默返回 empty，不泄露对象存在性。
 */
@Component
@RequiredArgsConstructor
public class ConsoleAiObjectContextResolver {

    private static final String OBJECT_WORKFLOW_RUN = "WORKFLOW_RUN";
    private static final String OBJECT_JOB_INSTANCE = "JOB_INSTANCE";
    private static final String OBJECT_DEAD_LETTER = "DEAD_LETTER";
    private static final String ACTION_NAVIGATE = "NAVIGATE";
    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final int MAX_LOG_SNIPPETS = 3;
    private static final int MAX_LOG_MESSAGE_CHARS = 280;
    private static final Set<String> FAILED_STATUSES =
            Set.of("FAILED", "FAILED_DRY_RUN", "RETRYING", "TERMINATED", "CANCELLED");
    private static final Set<String> WAIT_STATUSES = Set.of("WAITING", "WAITING_DEPENDENCY");
    private static final Set<String> PENDING_STATUSES = Set.of("PENDING", "NOT_EXECUTED");
    private static final Set<String> SUCCESS_STATUSES = Set.of("SUCCESS", "SUCCESS_DRY_RUN", "SKIPPED");

    private final ObjectProvider<WorkflowExecutionQueryService> workflowExecutionQueryServiceProvider;
    private final ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;

    public record ResolvedObjectContext(String promptSnapshot, AiDiagnosisSummaryResponse diagnosis) {}

    /** 在应用协调层装配租户绑定工具集，避免 audit 领域层直接引用 workflow 上下文。 */
    public ConsoleAiTools createTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            int maxRows) {
        return createTools(tenantId, queryService, diagnosticService, maxRows, false);
    }

    /** 在应用协调层装配租户绑定工具集，并显式透传实时管理员角色判定（默认 fail-closed）。 */
    public ConsoleAiTools createTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            int maxRows,
            boolean adminAuthorized) {
        WorkflowExecutionQueryService workflowService = workflowExecutionQueryServiceProvider.getIfAvailable();
        return new ConsoleAiTools(tenantId, queryService, diagnosticService, workflowService, maxRows, adminAuthorized);
    }

    public Optional<ResolvedObjectContext> resolve(
            String tenantId, AiPageContextRequest pageContext, Map<String, Object> legacyContext) {
        if (EmptyValues.isBlank(tenantId)) {
            return Optional.empty();
        }
        String objectType = extractField(pageContext, legacyContext, true);
        String objectIdRaw = extractField(pageContext, legacyContext, false);
        if (EmptyValues.isBlank(objectType) || EmptyValues.isBlank(objectIdRaw)) {
            return Optional.empty();
        }
        Long id = parsePositiveLong(objectIdRaw);
        if (id == null) {
            return Optional.empty();
        }
        String normalizedType = objectType.trim().toUpperCase(Locale.ROOT);
        if (OBJECT_WORKFLOW_RUN.equals(normalizedType)) {
            return resolveWorkflowRun(tenantId, id);
        }
        if (OBJECT_JOB_INSTANCE.equals(normalizedType)) {
            return resolveJobInstance(tenantId, id);
        }
        if (OBJECT_DEAD_LETTER.equals(normalizedType)) {
            return resolveDeadLetter(tenantId, id);
        }
        return Optional.empty();
    }

    private Optional<ResolvedObjectContext> resolveWorkflowRun(String tenantId, long runId) {
        WorkflowExecutionQueryService service = workflowExecutionQueryServiceProvider.getIfAvailable();
        if (service == null) {
            return Optional.empty();
        }
        WorkflowExecutionProgressResponse progress;
        try {
            progress = service.progress(tenantId, runId);
        } catch (BizException ex) {
            return Optional.empty();
        }
        if (progress == null || !tenantId.equals(progress.tenantId())) {
            return Optional.empty();
        }
        Instant collectedAt = progress.generatedAt() != null ? progress.generatedAt() : Instant.now();
        List<WorkflowExecutionProgressResponse.NodeProgress> nodes =
                progress.nodes() == null ? List.of() : progress.nodes();
        List<WorkflowExecutionProgressResponse.Edge> edges = progress.edges() == null ? List.of() : progress.edges();

        WorkflowClassification classified = classifyWorkflow(progress, nodes);
        int impactedCount = countDownstreamNodes(classified.blockedCodes(), edges);
        List<AiDiagnosisEvidenceResponse> evidences = buildWorkflowEvidences(progress, classified, collectedAt);
        List<AiDiagnosisActionResponse> actions = buildWorkflowActions(progress, classified, impactedCount);

        String runIdText = String.valueOf(progress.workflowRunId());
        String bizDate = progress.bizDate() == null ? null : progress.bizDate().toString();
        AiDiagnosisSummaryResponse diagnosis = new AiDiagnosisSummaryResponse(
                classified.category(),
                OBJECT_WORKFLOW_RUN,
                runIdText,
                bizDate,
                progress.runStatus(),
                classified.blockedLabels(),
                impactedCount,
                classified.reason(),
                collectedAt,
                evidences,
                actions);

        String blockedText =
                EmptyValues.isEmpty(classified.blockedLabels()) ? "-" : String.join(", ", classified.blockedLabels());
        String snapshot = """
                objectType=WORKFLOW_RUN workflowRunId=%s workflowDefinitionId=%s bizDate=%s runStatus=%s collectedAt=%s
                category=%s blockedNodes=%s impactedDownstreamCount=%s
                confirmedReason=%s
                """.formatted(
                progress.workflowRunId(),
                progress.workflowDefinitionId(),
                bizDate == null ? "-" : bizDate,
                progress.runStatus(),
                collectedAt,
                classified.category(),
                blockedText,
                impactedCount,
                classified.reason()).stripTrailing();
        return Optional.of(new ResolvedObjectContext(snapshot, diagnosis));
    }

    private Optional<ResolvedObjectContext> resolveJobInstance(String tenantId, long jobInstanceId) {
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
        if (FAILED_STATUSES.contains(status)) {
            category = "STEP_FAILED";
            String failureClass = EmptyValues.hasText(instance.failureClass()) ? instance.failureClass() : "-";
            reason = "作业 " + instance.jobCode() + " 处于 " + status + "（failureClass=" + failureClass + "）";
        } else if (Boolean.TRUE.equals(instance.retryFlag())) {
            category = "RETRYING";
            reason = "作业 " + instance.jobCode() + " 已触发重试，当前状态 " + status;
        } else if (WAIT_STATUSES.contains(status) || PENDING_STATUSES.contains(status) || "READY".equals(status)) {
            category = "WAITING_OR_QUEUED";
            reason = "作业 " + instance.jobCode() + " 处于排队或等待状态（" + status + "）";
        } else if (SUCCESS_STATUSES.contains(status)) {
            category = "COMPLETED";
            reason = "作业 " + instance.jobCode() + " 已结束（" + status + "）";
        } else {
            category = "RUNNING";
            reason = "作业 " + instance.jobCode() + " 正在执行中（" + status + "）";
        }

        String instanceIdText = String.valueOf(instance.id());
        String traceId = instance.traceId();
        List<AiDiagnosisEvidenceResponse> evidences = new ArrayList<>();
        AiDiagnosisEvidenceResponse jobEvidence = new AiDiagnosisEvidenceResponse(
                OBJECT_JOB_INSTANCE, instanceIdText, "作业实例 #" + instanceIdText, collectedAt);
        evidences.add(jobEvidence);
        if (EmptyValues.hasText(traceId)) {
            AiDiagnosisEvidenceResponse traceEvidence =
                    new AiDiagnosisEvidenceResponse("TRACE", traceId, "链路 " + traceId, collectedAt);
            evidences.add(traceEvidence);
        }

        List<AiDiagnosisActionResponse> actions = new ArrayList<>();
        if (EmptyValues.hasText(traceId)) {
            AiDiagnosisActionResponse traceAction = new AiDiagnosisActionResponse(
                    ACTION_NAVIGATE, "TRACE", traceId, "查看执行链路/日志", null, STATUS_CONFIRMED);
            actions.add(traceAction);
        }
        if ("STEP_FAILED".equals(category)) {
            AiDiagnosisActionResponse dlqAction = new AiDiagnosisActionResponse(
                    ACTION_NAVIGATE, OBJECT_DEAD_LETTER, null, "核查关联死信/Outbox", null, STATUS_CONFIRMED);
            actions.add(dlqAction);
        }

        String bizDate = instance.bizDate() == null ? null : instance.bizDate().toString();
        AiDiagnosisSummaryResponse diagnosis = new AiDiagnosisSummaryResponse(
                category,
                OBJECT_JOB_INSTANCE,
                instanceIdText,
                bizDate,
                status,
                List.of(instance.jobCode()),
                0,
                reason,
                collectedAt,
                List.copyOf(evidences),
                List.copyOf(actions));

        String recentLogs = fetchRecentJobLogExcerpts(queryService, tenantId, jobInstanceId);
        String snapshot = """
                objectType=JOB_INSTANCE jobInstanceId=%s jobCode=%s bizDate=%s status=%s failureClass=%s queue=%s traceId=%s collectedAt=%s
                category=%s confirmedReason=%s
                recentLogs=%s
                """.formatted(
                instance.id(),
                instance.jobCode(),
                bizDate == null ? "-" : bizDate,
                status,
                EmptyValues.hasText(instance.failureClass()) ? instance.failureClass() : "-",
                EmptyValues.hasText(instance.queueCode()) ? instance.queueCode() : "-",
                EmptyValues.hasText(traceId) ? traceId : "-",
                collectedAt,
                category,
                reason,
                recentLogs).stripTrailing();
        return Optional.of(new ResolvedObjectContext(snapshot, diagnosis));
    }

    private Optional<ResolvedObjectContext> resolveDeadLetter(String tenantId, long deadLetterId) {
        ConsoleQueryApplicationService queryService = queryServiceProvider.getIfAvailable();
        if (queryService == null) {
            return Optional.empty();
        }
        DeadLetterQueryRequest query = new DeadLetterQueryRequest();
        query.setTenantId(tenantId);
        query.setPageNo(1);
        query.setPageSize(50);
        PageResponse<ConsoleDeadLetterTaskResponse> page;
        try {
            page = queryService.deadLetters(query);
        } catch (BizException ex) {
            return Optional.empty();
        }
        if (page == null || EmptyValues.isEmpty(page.items())) {
            return Optional.empty();
        }
        Long targetId = Long.valueOf(deadLetterId);
        ConsoleDeadLetterTaskResponse task = page.items().stream()
                .filter(item -> item != null && targetId.equals(item.id()) && tenantId.equals(item.tenantId()))
                .findFirst()
                .orElse(null);
        if (task == null) {
            return Optional.empty();
        }
        Instant collectedAt = Instant.now();
        String taskIdText = String.valueOf(task.id());
        String status = EmptyValues.hasText(task.replayStatus()) ? task.replayStatus() : "PENDING";
        String errorClass = EmptyValues.hasText(task.errorClass()) ? task.errorClass() : "-";
        String redactedReason = ConsoleAiSensitiveDataRedactor.redact(task.deadLetterReason());
        String deadLetterReason = truncate(redactedReason, MAX_LOG_MESSAGE_CHARS);
        String reason = "死信任务 #" + taskIdText + "（" + task.sourceType() + "）错误类=" + errorClass + "：" + deadLetterReason;

        String traceId = task.traceId();
        List<AiDiagnosisEvidenceResponse> evidences = new ArrayList<>();
        AiDiagnosisEvidenceResponse dlqEvidence =
                new AiDiagnosisEvidenceResponse(OBJECT_DEAD_LETTER, taskIdText, "死信任务 #" + taskIdText, collectedAt);
        evidences.add(dlqEvidence);
        if (EmptyValues.hasText(traceId)) {
            AiDiagnosisEvidenceResponse traceEvidence =
                    new AiDiagnosisEvidenceResponse("TRACE", traceId, "链路 " + traceId, collectedAt);
            evidences.add(traceEvidence);
        }

        List<AiDiagnosisActionResponse> actions = new ArrayList<>();
        if (EmptyValues.hasText(traceId)) {
            AiDiagnosisActionResponse traceAction = new AiDiagnosisActionResponse(
                    ACTION_NAVIGATE, "TRACE", traceId, "查看执行链路/日志", null, STATUS_CONFIRMED);
            actions.add(traceAction);
        }
        AiDiagnosisActionResponse replayAction = new AiDiagnosisActionResponse(
                ACTION_NAVIGATE, OBJECT_DEAD_LETTER, taskIdText, "打开死信详情与重放", null, STATUS_CONFIRMED);
        actions.add(replayAction);

        AiDiagnosisSummaryResponse diagnosis = new AiDiagnosisSummaryResponse(
                "DEAD_LETTER_TASK",
                OBJECT_DEAD_LETTER,
                taskIdText,
                null,
                status,
                List.of(task.sourceType() + "#" + task.sourceId()),
                0,
                reason,
                collectedAt,
                List.copyOf(evidences),
                List.copyOf(actions));

        String snapshot = """
                objectType=DEAD_LETTER deadLetterId=%s sourceType=%s sourceId=%s replayStatus=%s replayCount=%s errorClass=%s traceId=%s collectedAt=%s
                deadLetterReason=%s
                """.formatted(
                task.id(),
                task.sourceType(),
                task.sourceId(),
                status,
                task.replayCount() == null ? 0 : task.replayCount(),
                errorClass,
                EmptyValues.hasText(traceId) ? traceId : "-",
                collectedAt,
                deadLetterReason).stripTrailing();
        return Optional.of(new ResolvedObjectContext(snapshot, diagnosis));
    }

    private String fetchRecentJobLogExcerpts(
            ConsoleQueryApplicationService queryService, String tenantId, long jobInstanceId) {
        JobExecutionLogQueryRequest request = new JobExecutionLogQueryRequest();
        request.setTenantId(tenantId);
        request.setJobInstanceId(jobInstanceId);
        request.setPageNo(1);
        request.setPageSize(MAX_LOG_SNIPPETS);
        try {
            PageResponse<ConsoleJobExecutionLogResponse> page = queryService.jobExecutionLogs(request);
            if (page == null || EmptyValues.isEmpty(page.items())) {
                return "-";
            }
            return page.items().stream()
                    .limit(MAX_LOG_SNIPPETS)
                    .map(ConsoleAiObjectContextResolver::formatLogExcerpt)
                    .reduce((a, b) -> a + " | " + b)
                    .orElse("-");
        } catch (RuntimeException ex) {
            return "-";
        }
    }

    private static String formatLogExcerpt(ConsoleJobExecutionLogResponse log) {
        String redactedMessage = ConsoleAiSensitiveDataRedactor.redact(log.message());
        String truncatedMessage = truncate(redactedMessage, MAX_LOG_MESSAGE_CHARS);
        return "[" + log.logLevel() + "] " + truncatedMessage;
    }

    private WorkflowClassification classifyWorkflow(
            WorkflowExecutionProgressResponse progress, List<WorkflowExecutionProgressResponse.NodeProgress> nodes) {
        List<WorkflowExecutionProgressResponse.NodeProgress> failed = new ArrayList<>();
        List<WorkflowExecutionProgressResponse.NodeProgress> unconfirmed = new ArrayList<>();
        List<WorkflowExecutionProgressResponse.NodeProgress> waiting = new ArrayList<>();
        List<WorkflowExecutionProgressResponse.NodeProgress> pending = new ArrayList<>();
        for (WorkflowExecutionProgressResponse.NodeProgress node : nodes) {
            String status = effectiveNodeStatus(node);
            if (FAILED_STATUSES.contains(status)) {
                failed.add(node);
            } else if (isResultUnconfirmed(node)) {
                unconfirmed.add(node);
            } else if (WAIT_STATUSES.contains(status)) {
                waiting.add(node);
            } else if (PENDING_STATUSES.contains(status)
                    || ("READY".equals(node.nodeStatus()) && node.jobInstanceId() == null)) {
                pending.add(node);
            }
        }
        if (EmptyValues.isNotEmpty(failed)) {
            WorkflowExecutionProgressResponse.NodeProgress first = failed.get(0);
            String codeSuffix = EmptyValues.hasText(first.errorCode()) ? "（错误码 " + first.errorCode() + "）" : "";
            return new WorkflowClassification(
                    "NODE_FAILED",
                    nodeCodes(failed),
                    nodeLabels(failed),
                    first.jobInstanceId(),
                    "节点 " + displayName(first) + " 执行失败" + codeSuffix);
        }
        if (EmptyValues.isNotEmpty(unconfirmed)) {
            WorkflowExecutionProgressResponse.NodeProgress first = unconfirmed.get(0);
            return new WorkflowClassification(
                    "RESULT_UNCONFIRMED",
                    nodeCodes(unconfirmed),
                    nodeLabels(unconfirmed),
                    first.jobInstanceId(),
                    "节点 " + displayName(first) + " 仍为 READY，但子作业已变为 " + first.jobInstanceStatus());
        }
        if (EmptyValues.isNotEmpty(waiting)) {
            WorkflowExecutionProgressResponse.NodeProgress first = waiting.get(0);
            return new WorkflowClassification(
                    "UPSTREAM_DEPENDENCY",
                    nodeCodes(waiting),
                    nodeLabels(waiting),
                    first.jobInstanceId(),
                    "节点 " + displayName(first) + " 正在等待上游或跨日依赖满足");
        }
        if (EmptyValues.isNotEmpty(pending) && !SUCCESS_STATUSES.contains(progress.runStatus())) {
            int maxCount = Math.min(2, pending.size());
            List<WorkflowExecutionProgressResponse.NodeProgress> focus = pending.subList(0, maxCount);
            String firstName = displayName(focus.get(0));
            return new WorkflowClassification(
                    "NOT_STARTED",
                    nodeCodes(focus),
                    nodeLabels(focus),
                    null,
                    "节点 " + firstName + " 尚未产生执行尝试，需核查文件、依赖或队列");
        }
        if (SUCCESS_STATUSES.contains(progress.runStatus())) {
            return new WorkflowClassification(
                    "COMPLETED", List.of(), List.of(), null, "工作流运行已完成（" + progress.runStatus() + "）");
        }
        return new WorkflowClassification(
                "RUNNING_NORMAL", List.of(), List.of(), null, "工作流运行正在推进中（" + progress.runStatus() + "）");
    }

    private List<AiDiagnosisEvidenceResponse> buildWorkflowEvidences(
            WorkflowExecutionProgressResponse progress, WorkflowClassification classified, Instant collectedAt) {
        List<AiDiagnosisEvidenceResponse> list = new ArrayList<>();
        String runIdText = String.valueOf(progress.workflowRunId());
        AiDiagnosisEvidenceResponse runEvidence =
                new AiDiagnosisEvidenceResponse(OBJECT_WORKFLOW_RUN, runIdText, "工作流运行 #" + runIdText, collectedAt);
        list.add(runEvidence);

        Long primaryJobId = classified.primaryJobInstanceId();
        if (primaryJobId != null) {
            String jobIdText = String.valueOf(primaryJobId);
            AiDiagnosisEvidenceResponse jobEvidence = new AiDiagnosisEvidenceResponse(
                    OBJECT_JOB_INSTANCE, jobIdText, "关联作业实例 #" + jobIdText, collectedAt);
            list.add(jobEvidence);
        }

        Long defId = progress.workflowDefinitionId();
        if (defId != null) {
            String defIdText = String.valueOf(defId);
            AiDiagnosisEvidenceResponse dagEvidence =
                    new AiDiagnosisEvidenceResponse("WORKFLOW_DAG", defIdText, "完整工作流 DAG", collectedAt);
            list.add(dagEvidence);
        }
        return List.copyOf(list);
    }

    private List<AiDiagnosisActionResponse> buildWorkflowActions(
            WorkflowExecutionProgressResponse progress, WorkflowClassification classified, int impactedCount) {
        List<AiDiagnosisActionResponse> actions = new ArrayList<>();
        Long primaryJobId = classified.primaryJobInstanceId();
        if ("NODE_FAILED".equals(classified.category()) && primaryJobId != null) {
            String jobIdText = String.valueOf(primaryJobId);
            AiDiagnosisActionResponse openJob = new AiDiagnosisActionResponse(
                    ACTION_NAVIGATE, OBJECT_JOB_INSTANCE, jobIdText, "打开失败作业实例 #" + jobIdText, null, STATUS_CONFIRMED);
            actions.add(openJob);
            AiDiagnosisActionResponse openDlq = new AiDiagnosisActionResponse(
                    ACTION_NAVIGATE, OBJECT_DEAD_LETTER, null, "核查关联死信/Outbox", null, STATUS_CONFIRMED);
            actions.add(openDlq);
        } else if ("UPSTREAM_DEPENDENCY".equals(classified.category())) {
            AiDiagnosisActionResponse depWait = new AiDiagnosisActionResponse(
                    ACTION_NAVIGATE, "DEPENDENCY_WAIT", null, "核查依赖等待与调度快照", null, STATUS_CONFIRMED);
            actions.add(depWait);
        } else if ("RESULT_UNCONFIRMED".equals(classified.category())) {
            AiDiagnosisActionResponse outbox = new AiDiagnosisActionResponse(
                    ACTION_NAVIGATE, "OUTBOX", null, "核查 Outbox 结果回报队列", null, STATUS_CONFIRMED);
            actions.add(outbox);
        } else if ("NOT_STARTED".equals(classified.category())) {
            AiDiagnosisActionResponse files =
                    new AiDiagnosisActionResponse(ACTION_NAVIGATE, "FILES", null, "检查批次文件到达状态", null, "UNVERIFIED");
            actions.add(files);
        }
        if (EmptyValues.isNotEmpty(classified.blockedLabels())) {
            String focus = classified.blockedLabels().get(0);
            String promptText = "基于工作流运行 #"
                    + progress.workflowRunId()
                    + " 中节点「"
                    + focus
                    + "」的当前状态（影响 "
                    + impactedCount
                    + " 个下游节点），给出安全核查与恢复步骤。";
            AiDiagnosisActionResponse askImpact = new AiDiagnosisActionResponse(
                    "PROMPT", null, null, "分析「" + focus + "」影响面与恢复顺序", promptText, STATUS_CONFIRMED);
            actions.add(askImpact);
        }
        return List.copyOf(actions);
    }

    private static int countDownstreamNodes(
            List<String> startCodes, List<WorkflowExecutionProgressResponse.Edge> edges) {
        if (EmptyValues.isEmpty(startCodes) || EmptyValues.isEmpty(edges)) {
            return 0;
        }
        Map<String, List<String>> graph = new HashMap<>();
        for (WorkflowExecutionProgressResponse.Edge edge : edges) {
            graph.computeIfAbsent(edge.fromNodeCode(), k -> new ArrayList<>()).add(edge.toNodeCode());
        }
        Set<String> visited = new HashSet<>(startCodes);
        Queue<String> queue = new ArrayDeque<>(startCodes);
        int count = 0;
        while (EmptyValues.isNotEmpty(queue)) {
            String current = queue.poll();
            for (String next : graph.getOrDefault(current, List.of())) {
                if (visited.add(next)) {
                    count++;
                    queue.add(next);
                }
            }
        }
        return count;
    }

    private static String effectiveNodeStatus(WorkflowExecutionProgressResponse.NodeProgress node) {
        if ("READY".equals(node.nodeStatus())
                && ("RUNNING".equals(node.jobInstanceStatus()) || "PAUSED".equals(node.jobInstanceStatus()))) {
            return node.jobInstanceStatus();
        }
        return node.nodeStatus() == null ? "" : node.nodeStatus();
    }

    private static boolean isResultUnconfirmed(WorkflowExecutionProgressResponse.NodeProgress node) {
        if (!"READY".equals(node.nodeStatus())) {
            return false;
        }
        return "SUCCESS".equals(node.jobInstanceStatus()) || "FAILED".equals(node.jobInstanceStatus());
    }

    private static String displayName(WorkflowExecutionProgressResponse.NodeProgress node) {
        return EmptyValues.hasText(node.nodeName()) ? node.nodeName() : node.nodeCode();
    }

    private static List<String> nodeCodes(List<WorkflowExecutionProgressResponse.NodeProgress> nodes) {
        return nodes.stream()
                .map(WorkflowExecutionProgressResponse.NodeProgress::nodeCode)
                .toList();
    }

    private static List<String> nodeLabels(List<WorkflowExecutionProgressResponse.NodeProgress> nodes) {
        return nodes.stream().map(ConsoleAiObjectContextResolver::displayName).toList();
    }

    private static String extractField(
            AiPageContextRequest pageContext, Map<String, Object> legacyContext, boolean wantType) {
        if (pageContext != null) {
            return wantType ? pageContext.getObjectType() : pageContext.getObjectId();
        }
        if (EmptyValues.isEmpty(legacyContext)) {
            return null;
        }
        Object value = legacyContext.get(wantType ? "objectType" : "objectId");
        return value instanceof String text ? text : null;
    }

    private static Long parsePositiveLong(String raw) {
        try {
            long parsed = Long.parseLong(raw.trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String truncate(String value, int maxChars) {
        if (!EmptyValues.hasText(value)) {
            return "-";
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxChars ? trimmed : trimmed.substring(0, maxChars) + "...";
    }

    private record WorkflowClassification(
            String category,
            List<String> blockedCodes,
            List<String> blockedLabels,
            Long primaryJobInstanceId,
            String reason) {}
}
