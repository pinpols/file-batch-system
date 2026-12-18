package io.github.pinpols.batch.console.application.audit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayWindowQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobExecutionLogQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobInstanceQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayWindowResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobExecutionLogResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.notification.application.contract.query.AlertEventQueryRequest;
import io.github.pinpols.batch.console.domain.notification.application.contract.response.ConsoleAlertEventResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleClusterDiagnosticResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleOutboxHealthResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleShedLockStatusResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleTerminalChildrenHealthResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleWorkerConsistencyResponse;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowExecutionQueryService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowExecutionProgressResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleTraceSnapshotResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleTraceTimelineItem;

/**
 * Console AI 的只读诊断工具(L3 function-calling):让模型在需要时拉取「实时系统状态」回答, 把「讲概念」升级成「诊断你眼前这次失败」。
 *
 * <p><b>租户安全</b>:本对象按请求构造，{@code tenantId} 在构造时从请求上下文绑定、<b>不暴露给模型</b>; 模型只能传业务 id(如
 * jobInstanceId),所有查询强制限定在当前租户内,杜绝跨租户读取。
 *
 * <p>只读:仅调用 {@link ConsoleQueryApplicationService} 的查询方法,不改任何状态。返回值压缩成精简文本, 控制 token 与噪声。
 */
public class ConsoleAiTools {

    /** AI 工具输出中告警标题的截断长度，控制交给模型的上下文篇幅；不对应数据库列。 */
    private static final int ALERT_TITLE_MAX_LENGTH = 200;

    /** AI 工具输出中作业实例结果摘要的截断长度；不对应数据库列。 */
    private static final int RESULT_SUMMARY_MAX_LENGTH = 500;

    /** AI 工具输出中单条日志消息的截断长度；不对应数据库列。 */
    private static final int LOG_MESSAGE_MAX_LENGTH = 500;

    private static final String PHASE_TOOL_CALL = "TOOL_CALL";
    private static final String TARGET_WORKFLOW_RUN = "WORKFLOW_RUN";
    private static final String TARGET_JOB_INSTANCE = "JOB_INSTANCE";
    private static final String TARGET_TRACE = "TRACE";
    private static final String DEFAULT_CALENDAR_CODE = "DEFAULT";
    private static final int BATCH_DAY_SNAPSHOT_LIMIT = 5;
    static final int DEFAULT_MAX_OUTPUT_CHARS = 2400;
    private static final String ADMIN_DIAGNOSTIC_DENIED_MESSAGE = "无权访问集群或实例深度诊断工具：仅管理员（ROLE_ADMIN）可调用该能力。";

    /**
     * 按类内所有 {@link Tool} 与 {@link ToolParam} 声明自动生成的 JSON Schema 近似文本，
     * 供预算遥测统一估算注册工具定义带来的基础 prompt Token 开销，随工具增减自动同步。
     */
    private static final String DECLARED_TOOL_SCHEMA_DESCRIPTOR =
            ConsoleAiToolSchemaBuilder.build(ConsoleAiTools.class);

    private final String tenantId;
    private final ConsoleQueryApplicationService queryService;
    private final ConsoleClusterDiagnosticService diagnosticService;
    private final WorkflowExecutionQueryService workflowExecutionQueryService;
    private final int maxRows;
    private final boolean adminAuthorized;
    private final AtomicInteger maxOutputChars;
    private final AtomicInteger invokedToolCount = new AtomicInteger();
    private final Queue<String> recordedToolOutputs = new ConcurrentLinkedQueue<>();
    private final AtomicReference<Consumer<ConsoleAiApplicationService.StreamStatus>> statusListener =
            new AtomicReference<>();

    public ConsoleAiTools(AiToolExecutionConfig config) {
        this.tenantId = config.getTenantId();
        this.queryService = config.getQueryService();
        this.diagnosticService = config.getDiagnosticService();
        this.workflowExecutionQueryService = config.getWorkflowExecutionQueryService();
        this.maxRows = Math.max(config.getMaxRows(), 1);
        this.adminAuthorized = config.isAdminAuthorized();
        this.maxOutputChars = new AtomicInteger(Math.max(config.getMaxOutputChars(), 1));
    }

    public ConsoleAiTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            int maxRows) {
        this(AiToolExecutionConfig.builder()
                .tenantId(tenantId)
                .queryService(queryService)
                .diagnosticService(diagnosticService)
                .maxRows(maxRows)
                .adminAuthorized(true)
                .build());
    }

    public ConsoleAiTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            int maxRows,
            boolean adminAuthorized) {
        this(AiToolExecutionConfig.builder()
                .tenantId(tenantId)
                .queryService(queryService)
                .diagnosticService(diagnosticService)
                .maxRows(maxRows)
                .adminAuthorized(adminAuthorized)
                .build());
    }

    public ConsoleAiTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            WorkflowExecutionQueryService workflowExecutionQueryService,
            int maxRows) {
        this(AiToolExecutionConfig.builder()
                .tenantId(tenantId)
                .queryService(queryService)
                .diagnosticService(diagnosticService)
                .workflowExecutionQueryService(workflowExecutionQueryService)
                .maxRows(maxRows)
                .adminAuthorized(true)
                .build());
    }

    public ConsoleAiTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            WorkflowExecutionQueryService workflowExecutionQueryService,
            int maxRows,
            boolean adminAuthorized) {
        this(AiToolExecutionConfig.builder()
                .tenantId(tenantId)
                .queryService(queryService)
                .diagnosticService(diagnosticService)
                .workflowExecutionQueryService(workflowExecutionQueryService)
                .maxRows(maxRows)
                .adminAuthorized(adminAuthorized)
                .build());
    }

    public ConsoleAiTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            WorkflowExecutionQueryService workflowExecutionQueryService,
            int maxRows,
            boolean adminAuthorized,
            int maxOutputChars) {
        this(AiToolExecutionConfig.builder()
                .tenantId(tenantId)
                .queryService(queryService)
                .diagnosticService(diagnosticService)
                .workflowExecutionQueryService(workflowExecutionQueryService)
                .maxRows(maxRows)
                .adminAuthorized(adminAuthorized)
                .maxOutputChars(maxOutputChars)
                .build());
    }

    /** 配置单次工具调用返回文本的最大字符预算。 */
    public void configureMaxOutputChars(int maxOutputChars) {
        this.maxOutputChars.set(Math.max(maxOutputChars, 1));
    }

    /** 返回全部已声明只读工具的 JSON Schema 描述近似文本（供 Token 预算遥测使用）。 */
    public static String declaredToolSchemaDescriptor() {
        return DECLARED_TOOL_SCHEMA_DESCRIPTOR;
    }

    /** 本次请求期间模型实际触发的只读工具次数。 */
    public int invokedToolCount() {
        return invokedToolCount.get();
    }

    /** 本次请求期间返回给模型的脱敏/截断后工具结果快照（仅用于估算回环输入 Token，不落日志）。 */
    public List<String> recordedToolOutputs() {
        return List.copyOf(recordedToolOutputs);
    }

    /** 重置本轮工具调用计数与输出快照（用于主 Provider 失败切换 fallback 前隔离遥测状态）。 */
    public void resetTelemetry() {
        invokedToolCount.set(0);
        recordedToolOutputs.clear();
    }

    private String boundOutput(String output) {
        String bounded = ConsoleAiRetrievalPolicy.boundToolSummary(output, maxOutputChars.get());
        invokedToolCount.incrementAndGet();
        if (bounded != null) {
            recordedToolOutputs.add(bounded);
        }
        return bounded;
    }

    /** 统一只读工具执行模板：上报流式阶段 → 执行业务查询 → 字符预算截断并记录遥测。 */
    private String executeTool(String step, String targetType, String targetId, Supplier<String> action) {
        emitToolStatus(step, targetType, targetId);
        return boundOutput(action.get());
    }

    /** 管理员深度诊断工具执行模板：统一校验 ROLE_ADMIN 与诊断服务装配状态。 */
    private String executeAdminDiagnosticTool(
            String step, String targetType, String targetId, String unavailableMessage, Supplier<String> action) {
        return executeTool(step, targetType, targetId, () -> {
            if (!adminAuthorized) {
                return ADMIN_DIAGNOSTIC_DENIED_MESSAGE;
            }
            if (diagnosticService == null) {
                return unavailableMessage;
            }
            return action.get();
        });
    }

    /** 绑定流式阶段监听器，工具被模型触发时实时上报查询阶段供前端可视化展示。 */
    public void attachStatusListener(Consumer<ConsoleAiApplicationService.StreamStatus> listener) {
        statusListener.set(listener);
    }

    private void emitToolStatus(String step, String targetType, String targetId) {
        Consumer<ConsoleAiApplicationService.StreamStatus> listener = statusListener.get();
        if (listener != null) {
            listener.accept(new ConsoleAiApplicationService.StreamStatus(PHASE_TOOL_CALL, step, targetType, targetId));
        }
    }

    @Tool(
            description =
                    "查询指定工作流运行实例（workflowRunId）的实时节点状态、阻塞/失败节点、关联作业状态与采集时间。" + "用户询问「这次工作流为什么没跑完 / 卡在哪个节点 / 下游影响」时调用。")
    public String getWorkflowRunProgress(@ToolParam(description = "工作流运行实例 id(数字)") long workflowRunId) {
        emitToolStatus("getWorkflowRunProgress", TARGET_WORKFLOW_RUN, String.valueOf(workflowRunId));
        if (workflowExecutionQueryService == null) {
            return boundOutput("工作流运行进度查询服务当前不可用。");
        }
        WorkflowExecutionProgressResponse progress;
        try {
            progress = workflowExecutionQueryService.progress(tenantId, workflowRunId);
        } catch (BizException ex) {
            if (ex.getCode() == ResultCode.NOT_FOUND) {
                return boundOutput("未找到工作流运行实例:id=" + workflowRunId + "(当前租户内不存在)");
            }
            throw ex;
        }
        if (progress == null) {
            return boundOutput("未找到工作流运行实例:id=" + workflowRunId + "(当前租户内不存在)");
        }
        List<WorkflowExecutionProgressResponse.NodeProgress> nodes =
                progress.nodes() == null ? List.of() : progress.nodes();
        String nodeLines = nodes.stream()
                .limit(maxRows)
                .map(node -> "nodeRef=NODE_REF status=%s jobStatus=%s jobRef=%s err=%s"
                        .formatted(
                                nullToDash(node.nodeStatus()),
                                nullToDash(node.jobInstanceStatus()),
                                node.jobInstanceId() == null ? "-" : "JOB_INST_REF",
                                nullToDash(node.errorCode())))
                .collect(Collectors.joining("\n"));
        String rendered = """
                [工作流运行进度] objectRef=WF_RUN_REF bizDate=%s runStatus=%s generatedAt=%s
                %s
                """.formatted(
                value(progress.bizDate()),
                nullToDash(progress.runStatus()),
                value(progress.generatedAt()),
                EmptyValues.isEmpty(nodeLines) ? "(无节点记录)" : nodeLines).stripTrailing();
        return boundOutput(rendered);
    }

    @Tool(description = "查询指定 job 实例的当前状态、jobCode、失败分类(failureClass)、起止时间与结果摘要。" + "用户提到某个具体实例 id 或问「某次执行为什么失败」时调用。")
    public String getJobInstance(@ToolParam(description = "job 实例 id(数字)") long jobInstanceId) {
        emitToolStatus("getJobInstance", TARGET_JOB_INSTANCE, String.valueOf(jobInstanceId));
        ConsoleJobInstanceResponse instance;
        try {
            instance = queryService.jobInstance(tenantId, jobInstanceId);
        } catch (BizException ex) {
            if (ex.getCode() == ResultCode.NOT_FOUND) {
                return boundOutput("未找到 job 实例:id=" + jobInstanceId + "(当前租户内不存在)");
            }
            throw ex;
        }
        if (instance == null) {
            return boundOutput("未找到 job 实例:id=" + jobInstanceId + "(当前租户内不存在)");
        }
        String rendered = renderInstance(instance);
        return boundOutput(rendered);
    }

    @Tool(description = "查询指定 job 实例的执行日志(按时间倒序、最多若干条),用于定位失败的具体原因 / 报错信息。")
    public String getJobExecutionLogs(@ToolParam(description = "job 实例 id(数字)") long jobInstanceId) {
        emitToolStatus("getJobExecutionLogs", TARGET_JOB_INSTANCE, String.valueOf(jobInstanceId));
        JobExecutionLogQueryRequest request = new JobExecutionLogQueryRequest();
        request.setTenantId(tenantId);
        request.setJobInstanceId(jobInstanceId);
        request.setPageNo(1);
        request.setPageSize(maxRows);
        PageResponse<ConsoleJobExecutionLogResponse> page = queryService.jobExecutionLogs(request);
        if (page.items().isEmpty()) {
            return boundOutput("无执行日志:jobInstanceId=" + jobInstanceId);
        }
        String rendered = page.items().stream().map(this::renderLog).collect(Collectors.joining("\n"));
        return boundOutput(rendered);
    }

    @Tool(description = "列出当前租户最近的失败(FAILED)job 实例,用于发现近期问题或找出要进一步排查的实例 id。")
    public String listRecentFailedJobInstances() {
        emitToolStatus("listRecentFailedJobInstances", null, null);
        JobInstanceQueryRequest request = new JobInstanceQueryRequest();
        request.setTenantId(tenantId);
        request.setInstanceStatus(JobInstanceStatus.FAILED.code());
        request.setPageNo(1);
        request.setPageSize(maxRows);
        PageResponse<ConsoleJobInstanceResponse> page = queryService.jobInstances(request);
        if (page.items().isEmpty()) {
            return boundOutput("当前租户近期无 FAILED 实例。");
        }
        List<ConsoleJobInstanceResponse> items = page.items();
        StringBuilder rendered = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            ConsoleJobInstanceResponse instance = items.get(i);
            if (i > 0) {
                rendered.append('\n');
            }
            rendered.append("ref=JOB_INST_REF_")
                    .append(i + 1)
                    .append(" status=")
                    .append(nullToDash(instance.instanceStatus()))
                    .append(" failureClass=")
                    .append(nullToDash(instance.failureClass()))
                    .append(" finishedAt=")
                    .append(instance.finishedAt());
        }
        return boundOutput(rendered.toString());
    }

    @Tool(
            description = "返回当前租户的集群健康诊断快照(只读,固定阈值):ShedLock 定时任务租约、Worker 注册一致性、"
                    + "Outbox 投递健康、终态实例遗留活跃子项。用于解读『任务卡住 / stuck / 不推进 / 定时任务不跑 / "
                    + "worker 失联 / 事件积压』等集群面问题,判断卡点在哪一层并给处置建议。无需任何参数。")
    public String getClusterDiagnostics() {
        return executeAdminDiagnosticTool("getClusterDiagnostics", null, null, "集群诊断服务当前不可用(诊断能力未装配)。", () -> {
            ConsoleClusterDiagnosticResponse diagnostics = diagnosticService.diagnose(tenantId);
            if (diagnostics == null) {
                return "集群诊断当前无数据(可能诊断服务未就绪或该租户无相关记录)。";
            }
            ConsoleShedLockStatusResponse shedLock = diagnostics.shedLock();
            ConsoleWorkerConsistencyResponse workers = diagnostics.workers();
            ConsoleOutboxHealthResponse outbox = diagnostics.outbox();
            ConsoleTerminalChildrenHealthResponse terminal = diagnostics.terminalChildren();
            return "[集群诊断] 当前租户只读快照(固定阈值,超阈即判不健康)\n"
                    + "ShedLock 定时任务租约: totalLocks="
                    + value(shedLock.totalLocks())
                    + " activeLocks="
                    + value(shedLock.activeLocks())
                    + "\nWorker 一致性: healthy="
                    + value(workers.healthy())
                    + " onlineWorkers="
                    + value(workers.onlineWorkers())
                    + " drainingWorkers="
                    + value(workers.drainingWorkers())
                    + " offlineWorkers="
                    + value(workers.offlineWorkers())
                    + " staleOnlineWorkers="
                    + value(workers.staleOnlineWorkers())
                    + " drainingPastDeadlineWorkers="
                    + value(workers.drainingPastDeadlineWorkers())
                    + " decommissionedWorkersWithActiveTasks="
                    + value(workers.decommissionedWorkersWithActiveTasks())
                    + " invalidCapabilityTags="
                    + value(workers.invalidCapabilityTags())
                    + " runningInstances="
                    + value(workers.runningInstances())
                    + "\nOutbox 投递: healthy="
                    + value(outbox.healthy())
                    + " pendingEvents="
                    + value(outbox.pendingEvents())
                    + " activeEvents="
                    + value(outbox.activeEvents())
                    + " stalePublishingEvents="
                    + value(outbox.stalePublishingEvents())
                    + "\n终态子项 (terminalChildren): healthy="
                    + value(terminal.healthy())
                    + " terminalInstancesWithActiveChildren="
                    + value(terminal.terminalInstancesWithActiveChildren());
        });
    }

    @Tool(description = "深度诊断指定 job 实例的分区、任务、Outbox、Worker 容量和异常发现项。" + "用户询问某个实例卡住、长时间运行或失败根因时调用；只读，不执行重跑或修复。")
    public String diagnoseJobInstance(@ToolParam(description = "job 实例 id(数字)") long jobInstanceId) {
        return executeAdminDiagnosticTool(
                "diagnoseJobInstance", TARGET_JOB_INSTANCE, String.valueOf(jobInstanceId), "实例诊断服务当前不可用。", () -> {
                    ConsoleInstanceDiagnosisResponse diagnosis;
                    try {
                        diagnosis = diagnosticService.instanceDiagnosis(tenantId, jobInstanceId);
                    } catch (BizException ex) {
                        if (ex.getCode() == ResultCode.NOT_FOUND) {
                            return "未找到实例诊断数据:objectRef=JOB_INST_REF";
                        }
                        throw ex;
                    }
                    if (diagnosis == null) {
                        return "未找到实例诊断数据:objectRef=JOB_INST_REF";
                    }
                    String findings = EmptyValues.isEmpty(diagnosis.findings())
                            ? "无异常发现"
                            : diagnosis.findings().stream()
                                    .map(finding -> finding.severity()
                                            + ":"
                                            + finding.reasonCode()
                                            + " "
                                            + ConsoleAiSensitiveDataRedactor.redact(finding.message())
                                            + " 建议="
                                            + formatRedactedSuggestedActions(finding.suggestedActions()))
                                    .collect(Collectors.joining("\n"));
                    String status = diagnosis.instance() == null
                            ? "-"
                            : String.valueOf(diagnosis.instance().instanceStatus());
                    String onlineWorkersForGroup = diagnosis.summary() == null
                            ? "-"
                            : String.valueOf(diagnosis.summary().onlineWorkersForGroup());
                    return """
                            [实例诊断] objectRef=JOB_INST_REF healthy=%s status=%s onlineWorkersForGroup=%s
                            %s
                            """.formatted(diagnosis.healthy(), status, onlineWorkersForGroup, findings)
                            .stripTrailing();
                });
    }

    private static String formatRedactedSuggestedActions(List<String> suggestedActions) {
        if (EmptyValues.isEmpty(suggestedActions)) {
            return "-";
        }
        return suggestedActions.stream()
                .map(ConsoleAiSensitiveDataRedactor::redact)
                .collect(Collectors.joining(";"));
    }

    @Tool(
            description = "列出当前租户当前未决(status=OPEN)的告警事件,用于告警分诊:按 severity(CRITICAL/ERROR/WARN/INFO)与"
                    + "影响排序、对同类反复告警(看 occurrenceCount 去重归并)、概括当前告警态势并给处置/升级建议。"
                    + "用户问『现在有哪些告警 / 该先处理哪个 / 告警态势 / 要不要升级』这类问题时调用。无需参数。")
    public String getOpenAlerts() {
        emitToolStatus("getOpenAlerts", null, null);
        List<ConsoleAlertEventResponse> alerts = queryAlerts("OPEN");
        String rendered = renderAlerts(alerts, "当前租户暂无未决(OPEN)告警。");
        return boundOutput(rendered);
    }

    @Tool(
            description = "列出当前租户最近的告警事件(不限状态,含 OPEN/ACKED/SUPPRESSED/CLOSED),用于回顾近期告警态势、"
                    + "识别反复出现(occurrenceCount 高)或已处置的告警。用户问『最近有哪些告警 / 告警历史 / 某类告警是不是反复出现』时调用。无需参数。")
    public String getRecentAlerts() {
        emitToolStatus("getRecentAlerts", null, null);
        List<ConsoleAlertEventResponse> alerts = queryAlerts(null);
        String rendered = renderAlerts(alerts, "当前租户近期无告警记录。");
        return boundOutput(rendered);
    }

    @Tool(
            description = "按链路 ID (traceId) 聚合检索当前租户的全链路排障快照（只读），涵盖文件到达/流水线、工作流运行与节点、作业实例、Outbox 投递、执行日志、告警、死信与统一时间线。"
                    + "当用户给出具体 traceId 或链路 ID 询问卡在哪一阶段时优先调用。")
    public String searchByTraceId(@ToolParam(description = "链路 ID (traceId)") String traceId) {
        String normalized = traceId == null ? "" : traceId.trim();
        emitToolStatus("searchByTraceId", TARGET_TRACE, normalized);
        if (EmptyValues.isBlank(normalized)) {
            return boundOutput("traceId 不能为空，请提供具体的链路 ID。");
        }
        ConsoleTraceSnapshotResponse snapshot;
        try {
            snapshot = queryService.traceSnapshot(tenantId, normalized);
        } catch (BizException ex) {
            if (ex.getCode() == ResultCode.NOT_FOUND) {
                return boundOutput("未在当前租户下检索到 traceId=" + normalized + " 的关联记录（请确认链路 ID 或当前租户）。");
            }
            throw ex;
        }
        if (snapshot == null || isTraceSnapshotEmpty(snapshot)) {
            return boundOutput("未在当前租户下检索到 traceId=" + normalized + " 的关联记录（请确认链路 ID 或当前租户）。");
        }
        String rendered = renderTraceSnapshot(snapshot);
        return boundOutput(rendered);
    }

    @Tool(
            description = "查询当前租户的批次日窗口状态与队列排队/运行水位快照（只读）：返回近期批次日 dayStatus/开窗/cutoff/SLA/是否冻结、"
                    + "各队列 WAITING/READY/RUNNING 实例分布以及在线 Worker 概览。用户询问『作业长时间等待/排队、批次日窗口、日批为什么没跑完、队列并发阻塞』时调用。")
    public String getBatchDayAndQueueSnapshot(
            @ToolParam(description = "工作日历编码，不明确时传空字符串或 DEFAULT", required = false) String calendarCode) {
        emitToolStatus("getBatchDayAndQueueSnapshot", null, null);
        String effectiveCalendar = EmptyValues.isBlank(calendarCode) ? DEFAULT_CALENDAR_CODE : calendarCode.trim();
        StringBuilder out = new StringBuilder();
        out.append("[批次日与队列水位快照] calendar=").append(effectiveCalendar);

        BatchDayQueryRequest dayRequest = new BatchDayQueryRequest();
        dayRequest.setTenantId(tenantId);
        dayRequest.setCalendarCode(effectiveCalendar);
        dayRequest.setPageNo(1);
        dayRequest.setPageSize(Math.min(maxRows, BATCH_DAY_SNAPSHOT_LIMIT));
        PageResponse<ConsoleBatchDayResponse> dayPage = safeQueryBatchDays(dayRequest);
        if (dayPage == null || EmptyValues.isEmpty(dayPage.items())) {
            out.append("\n批次日记录: 暂无记录(calendar=").append(effectiveCalendar).append(')');
        } else {
            out.append("\n近期批次日:");
            for (ConsoleBatchDayResponse day : dayPage.items()) {
                out.append("\n- bizDate=")
                        .append(value(day.bizDate()))
                        .append(" dayStatus=")
                        .append(nullToDash(day.dayStatus()))
                        .append(" slaStatus=")
                        .append(nullToDash(day.slaStatus()))
                        .append(" total=")
                        .append(value(day.totalJobCount()))
                        .append(" success=")
                        .append(value(day.successJobCount()))
                        .append(" failed=")
                        .append(value(day.failedJobCount()))
                        .append(" inFlight=")
                        .append(value(day.inFlightJobCount()))
                        .append(" late=")
                        .append(value(day.lateCount()));
            }
            ConsoleBatchDayResponse latest = dayPage.items().get(0);
            if (latest.bizDate() != null) {
                ConsoleBatchDayWindowResponse window =
                        safeQueryBatchDayWindow(latest.bizDate().toString(), effectiveCalendar);
                if (window != null) {
                    out.append("\n最新窗口(")
                            .append(value(window.bizDate()))
                            .append("): dayStatus=")
                            .append(nullToDash(window.dayStatus()))
                            .append(" frozen=")
                            .append(value(window.frozen()))
                            .append(" cutoffAt=")
                            .append(value(window.cutoffAt()))
                            .append(" slaDeadlineAt=")
                            .append(value(window.slaDeadlineAt()))
                            .append(" timeUntilCutoffSeconds=")
                            .append(value(window.timeUntilCutoffSeconds()));
                }
            }
        }

        appendQueueDistribution(out, JobInstanceStatus.WAITING);
        appendQueueDistribution(out, JobInstanceStatus.READY);
        appendQueueDistribution(out, JobInstanceStatus.RUNNING);
        String rendered = out.toString().stripTrailing();
        return boundOutput(rendered);
    }

    private PageResponse<ConsoleBatchDayResponse> safeQueryBatchDays(BatchDayQueryRequest request) {
        try {
            return queryService.batchDays(request);
        } catch (RuntimeException ex) {
            SwallowedExceptionLogger.info(ConsoleAiTools.class, "catch:batch-days-query-failed", ex);
            return null;
        }
    }

    private ConsoleBatchDayWindowResponse safeQueryBatchDayWindow(String bizDate, String calendarCode) {
        try {
            BatchDayWindowQueryRequest windowRequest = new BatchDayWindowQueryRequest();
            windowRequest.setTenantId(tenantId);
            windowRequest.setCalendarCode(calendarCode);
            return queryService.batchDayWindow(bizDate, windowRequest);
        } catch (RuntimeException ex) {
            SwallowedExceptionLogger.info(ConsoleAiTools.class, "catch:batch-day-window-query-failed", ex);
            return null;
        }
    }

    private void appendQueueDistribution(StringBuilder out, JobInstanceStatus status) {
        JobInstanceQueryRequest req = new JobInstanceQueryRequest();
        req.setTenantId(tenantId);
        req.setInstanceStatus(status.code());
        req.setPageNo(1);
        req.setPageSize(maxRows);
        PageResponse<ConsoleJobInstanceResponse> page;
        try {
            page = queryService.jobInstances(req);
        } catch (RuntimeException ex) {
            SwallowedExceptionLogger.info(ConsoleAiTools.class, "catch:queue-distribution-query-failed", ex);
            return;
        }
        long total = page == null ? 0 : page.total();
        List<ConsoleJobInstanceResponse> items = page == null || page.items() == null ? List.of() : page.items();
        out.append("\n状态 ").append(status.code()).append(" 总数=").append(total);
        if (EmptyValues.isNotEmpty(items)) {
            Map<String, Long> byQueue = new LinkedHashMap<>();
            for (ConsoleJobInstanceResponse item : items) {
                String queue = EmptyValues.isBlank(item.queueCode()) ? "default" : item.queueCode();
                byQueue.merge(queue, 1L, Long::sum);
            }
            String queueSummary = byQueue.entrySet().stream()
                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                    .collect(Collectors.joining(", "));
            out.append(" (采样队列分布: ").append(queueSummary).append(')');
        }
    }

    private static boolean isTraceSnapshotEmpty(ConsoleTraceSnapshotResponse snapshot) {
        return EmptyValues.isEmpty(snapshot.jobInstances())
                && EmptyValues.isEmpty(snapshot.workflowRuns())
                && EmptyValues.isEmpty(snapshot.workflowNodeRuns())
                && EmptyValues.isEmpty(snapshot.files())
                && EmptyValues.isEmpty(snapshot.filePipelines())
                && EmptyValues.isEmpty(snapshot.executionLogs())
                && EmptyValues.isEmpty(snapshot.outboxDeliveries())
                && EmptyValues.isEmpty(snapshot.alerts())
                && EmptyValues.isEmpty(snapshot.deadLetters())
                && EmptyValues.isEmpty(snapshot.timeline());
    }

    private String renderTraceSnapshot(ConsoleTraceSnapshotResponse snapshot) {
        StringBuilder out = new StringBuilder();
        out.append("[全链路快照] traceRef=TRACE_REF");
        out.append("\n计数概览: files=")
                .append(sizeOf(snapshot.files()))
                .append(" pipelines=")
                .append(sizeOf(snapshot.filePipelines()))
                .append(" workflowRuns=")
                .append(sizeOf(snapshot.workflowRuns()))
                .append(" nodeRuns=")
                .append(sizeOf(snapshot.workflowNodeRuns()))
                .append(" jobInstances=")
                .append(sizeOf(snapshot.jobInstances()))
                .append(" outbox=")
                .append(sizeOf(snapshot.outboxDeliveries()))
                .append(" execLogs=")
                .append(sizeOf(snapshot.executionLogs()))
                .append(" alerts=")
                .append(sizeOf(snapshot.alerts()))
                .append(" deadLetters=")
                .append(sizeOf(snapshot.deadLetters()));

        if (!EmptyValues.isEmpty(snapshot.workflowRuns())) {
            out.append("\n工作流运行:");
            snapshot.workflowRuns().stream()
                    .limit(maxRows)
                    .forEach(run -> out.append("\n- workflowRef=WF_RUN_REF status=")
                            .append(nullToDash(run.runStatus()))
                            .append(" bizDate=")
                            .append(value(run.bizDate())));
        }
        if (!EmptyValues.isEmpty(snapshot.jobInstances())) {
            out.append("\n作业实例:");
            snapshot.jobInstances().stream()
                    .limit(maxRows)
                    .forEach(inst -> out.append("\n- jobRef=JOB_INST_REF status=")
                            .append(nullToDash(inst.instanceStatus()))
                            .append(" failureClass=")
                            .append(nullToDash(inst.failureClass())));
        }
        if (!EmptyValues.isEmpty(snapshot.alerts())) {
            out.append("\n关联告警:");
            snapshot.alerts().stream()
                    .limit(maxRows)
                    .forEach(alert -> out.append("\n- ").append(renderAlert(alert)));
        }
        if (!EmptyValues.isEmpty(snapshot.deadLetters())) {
            out.append("\n关联死信:");
            snapshot.deadLetters().stream().limit(maxRows).forEach(dlq -> {
                String redactedReason = ConsoleAiSensitiveDataRedactor.redact(dlq.deadLetterReason());
                String truncatedReason = truncate(redactedReason, ALERT_TITLE_MAX_LENGTH);
                out.append("\n- deadLetterRef=DLQ_REF replayStatus=")
                        .append(nullToDash(dlq.replayStatus()))
                        .append(" errorClass=")
                        .append(nullToDash(dlq.errorClass()))
                        .append(" reason=")
                        .append(truncatedReason);
            });
        }
        if (!EmptyValues.isEmpty(snapshot.timeline())) {
            out.append("\n关键时间线:");
            snapshot.timeline().stream()
                    .limit(maxRows)
                    .forEach(item -> out.append("\n- ").append(renderTimelineItem(item)));
        }
        return out.toString().stripTrailing();
    }

    private static String renderTimelineItem(ConsoleTraceTimelineItem item) {
        String redactedMessage = ConsoleAiSensitiveDataRedactor.redact(item.message());
        String truncatedMessage = truncate(redactedMessage, ALERT_TITLE_MAX_LENGTH);
        return "["
                + value(item.occurredAt())
                + "] "
                + nullToDash(item.source())
                + "/"
                + nullToDash(item.eventType())
                + " ref=ITEM_REF status="
                + nullToDash(item.status())
                + " | "
                + truncatedMessage;
    }

    private static int sizeOf(List<?> items) {
        return items == null ? 0 : items.size();
    }

    private List<ConsoleAlertEventResponse> queryAlerts(String status) {
        AlertEventQueryRequest request = new AlertEventQueryRequest();
        request.setTenantId(tenantId);
        request.setStatus(status);
        request.setPageNo(1);
        request.setPageSize(maxRows);
        PageResponse<ConsoleAlertEventResponse> page = queryService.alertEvents(request);
        return page.items();
    }

    private String renderAlerts(List<ConsoleAlertEventResponse> alerts, String emptyMessage) {
        if (alerts.isEmpty()) {
            return emptyMessage;
        }
        return alerts.stream().map(this::renderAlert).collect(Collectors.joining("\n"));
    }

    private String renderAlert(ConsoleAlertEventResponse alert) {
        String redactedTitle = ConsoleAiSensitiveDataRedactor.redact(alert.title());
        String truncatedTitle = truncate(redactedTitle, ALERT_TITLE_MAX_LENGTH);
        return "alertRef=ALERT_REF alertType="
                + nullToDash(alert.alertType())
                + " severity="
                + nullToDash(alert.severity())
                + " status="
                + nullToDash(alert.status())
                + " occurrenceCount="
                + (alert.occurrenceCount() == null ? "-" : alert.occurrenceCount())
                + " firstSeenAt="
                + alert.firstSeenAt()
                + " lastSeenAt="
                + alert.lastSeenAt()
                + " | "
                + truncatedTitle;
    }

    private static String value(Object value) {
        return value == null ? "-" : value.toString();
    }

    private String renderInstance(ConsoleJobInstanceResponse instance) {
        // 遵循 AI 外发数据分级台账（§4.5）：实例 ID、作业编码、实例号、Trace ID 折叠为代号，禁止原始 resultSummary 入模。
        String displayFailureClass = nullToDash(instance.failureClass());
        String formattedInstance = """
        objectRef=JOB_INST_REF
        status=%s
        failureClass=%s
        bizDate=%s
        startedAt=%s
        finishedAt=%s
        retryFlag=%s
        rerunFlag=%s
        """.formatted(
                        instance.instanceStatus(),
                        displayFailureClass,
                        instance.bizDate(),
                        instance.startedAt(),
                        instance.finishedAt(),
                        instance.retryFlag(),
                        instance.rerunFlag());
        return formattedInstance.stripTrailing();
    }

    private String renderLog(ConsoleJobExecutionLogResponse log) {
        String redactedMessage = ConsoleAiSensitiveDataRedactor.redact(log.message());
        String truncatedMessage = truncate(redactedMessage, LOG_MESSAGE_MAX_LENGTH);
        return "["
                + log.createdAt()
                + "] "
                + nullToDash(log.logLevel())
                + " "
                + nullToDash(log.logType())
                + " partitionRef=PART_REF | "
                + truncatedMessage;
    }

    private static String nullToDash(String value) {
        return EmptyValues.isBlank(value) ? "-" : value;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "-";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength) + "…";
    }

    /** 暴露给上层的工具实例(列表形态便于 {@code ChatClient.tools(Object...)} 传入)。 */
    public List<Object> asToolObjects() {
        return List.of(this);
    }
}
