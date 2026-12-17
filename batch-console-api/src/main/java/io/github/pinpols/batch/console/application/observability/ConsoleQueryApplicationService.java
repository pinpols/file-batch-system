package io.github.pinpols.batch.console.application.observability;

import java.util.List;
import java.util.Optional;

import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.contract.query.ApprovalCommandQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.AuditLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.FileChainQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxDeliveryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxRetryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.RetryScheduleQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.WorkerRegistryQueryRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.query.ConsoleAiAuditLogQueryRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiAuditLogResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FileArrivalGroupQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FileChannelQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FileDispatchRecordQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FileErrorRecordQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FilePipelineQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FilePipelineStepQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FileTemplateQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileArrivalGroupResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileChannelResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileDispatchRecordResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileErrorRecordResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFilePipelineProgressResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFilePipelineResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFilePipelineStepResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileRecordDetailResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileRecordResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileSummaryResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileTemplateResponse;
import io.github.pinpols.batch.console.domain.governance.application.contract.query.DeadLetterQueryRequest;
import io.github.pinpols.batch.console.domain.governance.application.contract.response.ConsoleDeadLetterTaskResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayWindowQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobDefinitionQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobExecutionLogQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobInstanceQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobPartitionQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobStepInstanceQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.PendingCatchUpQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayWindowResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobDefinitionResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobExecutionLogResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobPartitionResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobStepInstanceResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleRetryScheduleResponse;
import io.github.pinpols.batch.console.domain.notification.application.contract.query.AlertEventQueryRequest;
import io.github.pinpols.batch.console.domain.notification.application.contract.response.ConsoleAlertEventResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowDefinitionQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowEdgeQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowNodeQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowNodeRunQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowRunQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowTopologyQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.CodeNameOption;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowDefinitionResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowEdgeResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowNodeResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowNodeRunResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowRunResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowTopologyResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleApprovalCommandResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleAuditLogResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOutboxDeliveryLogResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOutboxRetryLogResponse;
import io.github.pinpols.batch.console.shared.view.ConsolePendingCatchUpResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleTraceSnapshotResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleWorkerRegistryResponse;

/** 控制台只读查询应用服务：将 Web 查询条件转换为领域查询并返回列表或视图数据。 */
public interface ConsoleQueryApplicationService {

    /** 按条件分页查询审计日志。 */
    PageResponse<ConsoleAuditLogResponse> auditLogs(AuditLogQueryRequest request);

    /** 按条件分页查询执行日志（审计日志别名）。 */
    PageResponse<ConsoleAuditLogResponse> executionLogs(AuditLogQueryRequest request);

    /** 按 traceId 聚合查询排障快照。 */
    ConsoleTraceSnapshotResponse traceSnapshot(String tenantId, String traceId);

    /** 查询文件链路（文件记录链）列表。 */
    PageResponse<ConsoleFileRecordResponse> fileChains(FileChainQueryRequest request);

    /** 文件列表页领域汇总卡:今日到达 / 待处理 / 已处理 / 失败。 */
    ConsoleFileSummaryResponse fileSummary(String tenantId);

    /** 查询文件流水线列表。 */
    PageResponse<ConsoleFilePipelineResponse> filePipelines(FilePipelineQueryRequest request);

    /** 查询文件流水线步骤运行记录。 */
    PageResponse<ConsoleFilePipelineStepResponse> filePipelineSteps(FilePipelineStepQueryRequest request);

    /** 查询单个 pipeline instance 的 step 行级进度。 */
    ConsoleFilePipelineProgressResponse pipelineProgress(Long pipelineInstanceId);

    /** 查询文件派发记录。 */
    PageResponse<ConsoleFileDispatchRecordResponse> fileDispatchRecords(FileDispatchRecordQueryRequest request);

    /** 查询文件通道配置。 */
    PageResponse<ConsoleFileChannelResponse> fileChannels(FileChannelQueryRequest request);

    /** 查询文件模板配置。 */
    PageResponse<ConsoleFileTemplateResponse> fileTemplates(FileTemplateQueryRequest request);

    /** 查询作业定义。 */
    PageResponse<ConsoleJobDefinitionResponse> jobDefinitions(JobDefinitionQueryRequest request);

    /** 查询 ACTIVE 作业定义下拉。 */
    List<CodeNameOption> jobDefinitionCodes(String tenantId);

    /** 查询 Outbox 重试日志。 */
    PageResponse<ConsoleOutboxRetryLogResponse> outboxRetries(OutboxRetryLogQueryRequest request);

    /** 查询 Outbox 投递日志。 */
    PageResponse<ConsoleOutboxDeliveryLogResponse> outboxDeliveries(OutboxDeliveryLogQueryRequest request);

    /** 查询文件到达组。 */
    PageResponse<ConsoleFileArrivalGroupResponse> fileArrivalGroups(FileArrivalGroupQueryRequest request);

    /** 查询文件错误记录。 */
    PageResponse<ConsoleFileErrorRecordResponse> fileErrorRecords(FileErrorRecordQueryRequest request);

    /** 查询作业实例列表。 */
    PageResponse<ConsoleJobInstanceResponse> jobInstances(JobInstanceQueryRequest request);

    /** 查询作业实例详情。 */
    ConsoleJobInstanceResponse jobInstance(String tenantId, Long id);

    /** 仅限内部诊断取证使用的作业实例权威重跑投影，不扩大公共 Console API 响应契约。 */
    record JobInstanceAttemptFact(Integer runAttempt, String dedupKey, boolean hasNewerAttempt) {}

    /**
     * 查询作业实例的权威运行次数与重跑关系（{@code job_instance.run_attempt}、{@code dedup_key} 与子/后续重跑存在性）。
     * 返回 {@link Optional#empty()} 表示当前实现未提供该内部投影。
     */
    default Optional<JobInstanceAttemptFact> jobInstanceAttemptFact(String tenantId, Long instanceId) {
        return Optional.empty();
    }

    /** 查询任务级执行日志(job_execution_log)。 */
    PageResponse<ConsoleJobExecutionLogResponse> jobExecutionLogs(JobExecutionLogQueryRequest request);

    /** 批量查询作业实例状态。 */
    List<ConsoleJobInstanceResponse> batchInstanceStatus(String tenantId, List<String> instanceNos);

    /** 查询作业步骤实例列表。 */
    PageResponse<ConsoleJobStepInstanceResponse> jobStepInstances(JobStepInstanceQueryRequest request);

    /** 查询作业步骤实例详情。 */
    ConsoleJobStepInstanceResponse jobStepInstance(String tenantId, Long id);

    /** 按作业实例查询分区列表（{@code job_partition}）。 */
    PageResponse<ConsoleJobPartitionResponse> jobPartitions(JobPartitionQueryRequest request);

    /** 查询工作流定义。 */
    PageResponse<ConsoleWorkflowDefinitionResponse> workflowDefinitions(WorkflowDefinitionQueryRequest request);

    /** 查询工作流节点定义。 */
    PageResponse<ConsoleWorkflowNodeResponse> workflowNodes(WorkflowNodeQueryRequest request);

    /** 查询工作流边定义。 */
    PageResponse<ConsoleWorkflowEdgeResponse> workflowEdges(WorkflowEdgeQueryRequest request);

    /** 查询工作流运行实例。 */
    PageResponse<ConsoleWorkflowRunResponse> workflowRuns(WorkflowRunQueryRequest request);

    /** 查询工作流运行详情。 */
    ConsoleWorkflowRunResponse workflowRun(String tenantId, Long id);

    /** 查询工作流节点运行记录。 */
    PageResponse<ConsoleWorkflowNodeRunResponse> workflowNodeRuns(WorkflowNodeRunQueryRequest request);

    /** 查询工作流节点运行详情。 */
    ConsoleWorkflowNodeRunResponse workflowNodeRun(String tenantId, Long id);

    /** 查询工作流拓扑视图（定义、节点、边、运行态）。 */
    ConsoleWorkflowTopologyResponse workflowTopology(WorkflowTopologyQueryRequest request);

    /** 查询控制台 AI 审计日志。 */
    PageResponse<AiAuditLogResponse> aiAuditLogs(ConsoleAiAuditLogQueryRequest request);

    /** 查询死信任务列表。 */
    PageResponse<ConsoleDeadLetterTaskResponse> deadLetters(DeadLetterQueryRequest request);

    /** 查询死信任务详情。 */
    ConsoleDeadLetterTaskResponse deadLetter(String tenantId, Long id);

    /** 查询重试计划列表。 */
    PageResponse<ConsoleRetryScheduleResponse> retries(RetryScheduleQueryRequest request);

    /** 查询待审批的 Catch-Up 请求。 */
    PageResponse<ConsolePendingCatchUpResponse> pendingCatchUps(PendingCatchUpQueryRequest request);

    /** 查询 Worker 注册与心跳信息。 */
    PageResponse<ConsoleWorkerRegistryResponse> workers(WorkerRegistryQueryRequest request);

    /** 查询告警事件。 */
    PageResponse<ConsoleAlertEventResponse> alertEvents(AlertEventQueryRequest request);

    /** 查询审批指令记录。 */
    PageResponse<ConsoleApprovalCommandResponse> approvals(ApprovalCommandQueryRequest request);

    /** 查询批量日列表。 */
    PageResponse<ConsoleBatchDayResponse> batchDays(BatchDayQueryRequest request);

    /** 查询批量日窗口状态。 */
    ConsoleBatchDayWindowResponse batchDayWindow(String bizDate, BatchDayWindowQueryRequest request);

    ConsoleFileChannelResponse fileChannelDetail(String tenantId, String channelCode);

    ConsoleFileTemplateResponse fileTemplateDetail(String tenantId, String templateCode, Integer version);

    ConsoleFileRecordDetailResponse fileRecordDetail(String tenantId, Long fileId);

    ConsoleFilePipelineResponse filePipelineDetail(String tenantId, Long id);
}
