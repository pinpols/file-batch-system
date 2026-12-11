package io.github.pinpols.batch.console.application.audit;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobExecutionLogQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobInstanceQueryRequest;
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

    private final String tenantId;
    private final ConsoleQueryApplicationService queryService;
    private final ConsoleClusterDiagnosticService diagnosticService;
    private final WorkflowExecutionQueryService workflowExecutionQueryService;
    private final int maxRows;
    private final AtomicReference<Consumer<ConsoleAiApplicationService.StreamStatus>> statusListener =
            new AtomicReference<>();

    public ConsoleAiTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            int maxRows) {
        this(tenantId, queryService, diagnosticService, null, maxRows);
    }

    public ConsoleAiTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            WorkflowExecutionQueryService workflowExecutionQueryService,
            int maxRows) {
        this.tenantId = tenantId;
        this.queryService = queryService;
        this.diagnosticService = diagnosticService;
        this.workflowExecutionQueryService = workflowExecutionQueryService;
        this.maxRows = Math.max(maxRows, 1);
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
            return "工作流运行进度查询服务当前不可用。";
        }
        WorkflowExecutionProgressResponse progress = workflowExecutionQueryService.progress(tenantId, workflowRunId);
        if (progress == null) {
            return "未找到工作流运行实例:id=" + workflowRunId + "(当前租户内不存在)";
        }
        List<WorkflowExecutionProgressResponse.NodeProgress> nodes =
                progress.nodes() == null ? List.of() : progress.nodes();
        String nodeLines = nodes.stream()
                .limit(maxRows)
                .map(node -> node.nodeCode()
                        + "("
                        + nullToDash(node.nodeName())
                        + ") status="
                        + nullToDash(node.nodeStatus())
                        + " jobStatus="
                        + nullToDash(node.jobInstanceStatus())
                        + " jobId="
                        + value(node.jobInstanceId())
                        + " err="
                        + nullToDash(node.errorCode()))
                .collect(Collectors.joining("\n"));
        return """
                [工作流运行进度] workflowRunId=%s bizDate=%s runStatus=%s generatedAt=%s
                %s
                """.formatted(
                progress.workflowRunId(),
                value(progress.bizDate()),
                nullToDash(progress.runStatus()),
                value(progress.generatedAt()),
                EmptyValues.isEmpty(nodeLines) ? "(无节点记录)" : nodeLines).stripTrailing();
    }

    @Tool(description = "查询指定 job 实例的当前状态、jobCode、失败分类(failureClass)、起止时间与结果摘要。" + "用户提到某个具体实例 id 或问「某次执行为什么失败」时调用。")
    public String getJobInstance(@ToolParam(description = "job 实例 id(数字)") long jobInstanceId) {
        emitToolStatus("getJobInstance", TARGET_JOB_INSTANCE, String.valueOf(jobInstanceId));
        ConsoleJobInstanceResponse instance = queryService.jobInstance(tenantId, jobInstanceId);
        if (instance == null) {
            return "未找到 job 实例:id=" + jobInstanceId + "(当前租户内不存在)";
        }
        return renderInstance(instance);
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
            return "无执行日志:jobInstanceId=" + jobInstanceId;
        }
        return page.items().stream().map(this::renderLog).collect(Collectors.joining("\n"));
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
            return "当前租户近期无 FAILED 实例。";
        }
        return page.items().stream()
                .map(instance -> "id="
                        + instance.id()
                        + " jobCode="
                        + instance.jobCode()
                        + " failureClass="
                        + nullToDash(instance.failureClass())
                        + " finishedAt="
                        + instance.finishedAt())
                .collect(Collectors.joining("\n"));
    }

    @Tool(
            description = "返回当前租户的集群健康诊断快照(只读,固定阈值):ShedLock 定时任务租约、Worker 注册一致性、"
                    + "Outbox 投递健康、终态实例遗留活跃子项。用于解读『任务卡住 / stuck / 不推进 / 定时任务不跑 / "
                    + "worker 失联 / 事件积压』等集群面问题,判断卡点在哪一层并给处置建议。无需任何参数。")
    public String getClusterDiagnostics() {
        emitToolStatus("getClusterDiagnostics", null, null);
        if (diagnosticService == null) {
            return "集群诊断服务当前不可用(诊断能力未装配)。";
        }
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
    }

    @Tool(description = "深度诊断指定 job 实例的分区、任务、Outbox、Worker 容量和异常发现项。" + "用户询问某个实例卡住、长时间运行或失败根因时调用；只读，不执行重跑或修复。")
    public String diagnoseJobInstance(@ToolParam(description = "job 实例 id(数字)") long jobInstanceId) {
        emitToolStatus("diagnoseJobInstance", TARGET_JOB_INSTANCE, String.valueOf(jobInstanceId));
        if (diagnosticService == null) {
            return "实例诊断服务当前不可用。";
        }
        ConsoleInstanceDiagnosisResponse diagnosis = diagnosticService.instanceDiagnosis(tenantId, jobInstanceId);
        if (diagnosis == null) {
            return "未找到实例诊断数据:jobInstanceId=" + jobInstanceId;
        }
        String findings = EmptyValues.isEmpty(diagnosis.findings())
                ? "无异常发现"
                : diagnosis.findings().stream()
                        .map(finding -> finding.severity()
                                + ":"
                                + finding.reasonCode()
                                + " "
                                + finding.message()
                                + " 建议="
                                + String.join(";", finding.suggestedActions()))
                        .collect(Collectors.joining("\n"));
        String status = diagnosis.instance() == null
                ? "-"
                : String.valueOf(diagnosis.instance().instanceStatus());
        String onlineWorkersForGroup = diagnosis.summary() == null
                ? "-"
                : String.valueOf(diagnosis.summary().onlineWorkersForGroup());
        return """
            [实例诊断] jobInstanceId=%s healthy=%s status=%s onlineWorkersForGroup=%s
            %s
            """.formatted(diagnosis.jobInstanceId(), diagnosis.healthy(), status, onlineWorkersForGroup, findings)
                .stripTrailing();
    }

    @Tool(
            description = "列出当前租户当前未决(status=OPEN)的告警事件,用于告警分诊:按 severity(CRITICAL/ERROR/WARN/INFO)与"
                    + "影响排序、对同类反复告警(看 occurrenceCount 去重归并)、概括当前告警态势并给处置/升级建议。"
                    + "用户问『现在有哪些告警 / 该先处理哪个 / 告警态势 / 要不要升级』这类问题时调用。无需参数。")
    public String getOpenAlerts() {
        emitToolStatus("getOpenAlerts", null, null);
        List<ConsoleAlertEventResponse> alerts = queryAlerts("OPEN");
        return renderAlerts(alerts, "当前租户暂无未决(OPEN)告警。");
    }

    @Tool(
            description = "列出当前租户最近的告警事件(不限状态,含 OPEN/ACKED/SUPPRESSED/CLOSED),用于回顾近期告警态势、"
                    + "识别反复出现(occurrenceCount 高)或已处置的告警。用户问『最近有哪些告警 / 告警历史 / 某类告警是不是反复出现』时调用。无需参数。")
    public String getRecentAlerts() {
        emitToolStatus("getRecentAlerts", null, null);
        List<ConsoleAlertEventResponse> alerts = queryAlerts(null);
        return renderAlerts(alerts, "当前租户近期无告警记录。");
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
        return "id="
                + alert.id()
                + " alertType="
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
                + " traceId="
                + nullToDash(alert.traceId())
                + " | "
                + truncate(alert.title(), ALERT_TITLE_MAX_LENGTH);
    }

    private static String value(Object value) {
        return value == null ? "-" : value.toString();
    }

    private String renderInstance(ConsoleJobInstanceResponse instance) {
        String displayFailureClass = nullToDash(instance.failureClass());
        String displayTraceId = nullToDash(instance.traceId());
        String displayResultSummary = truncate(instance.resultSummary(), RESULT_SUMMARY_MAX_LENGTH);
        String formattedInstance = """
        id=%s
        jobCode=%s
        instanceNo=%s
        status=%s
        failureClass=%s
        bizDate=%s
        startedAt=%s
        finishedAt=%s
        retryFlag=%s
        rerunFlag=%s
        traceId=%s
        resultSummary=%s
        """.formatted(
                        instance.id(),
                        instance.jobCode(),
                        instance.instanceNo(),
                        instance.instanceStatus(),
                        displayFailureClass,
                        instance.bizDate(),
                        instance.startedAt(),
                        instance.finishedAt(),
                        instance.retryFlag(),
                        instance.rerunFlag(),
                        displayTraceId,
                        displayResultSummary);
        return formattedInstance.stripTrailing();
    }

    private String renderLog(ConsoleJobExecutionLogResponse log) {
        return "["
                + log.createdAt()
                + "] "
                + nullToDash(log.logLevel())
                + " "
                + nullToDash(log.logType())
                + " partition="
                + log.jobPartitionId()
                + " | "
                + truncate(log.message(), LOG_MESSAGE_MAX_LENGTH);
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
