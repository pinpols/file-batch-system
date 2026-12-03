package io.github.pinpols.batch.console.application.ops;

import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.contract.response.ConsoleReplayOperationResponse;
import io.github.pinpols.batch.console.application.contract.response.ops.AssetPartitionReadinessResponse;
import io.github.pinpols.batch.console.application.contract.response.ops.CapacityProfileResponse;
import io.github.pinpols.batch.console.application.contract.response.ops.LineageEvidenceResponse;
import io.github.pinpols.batch.console.application.ops.command.BatchDayOperationCommand;
import io.github.pinpols.batch.console.application.ops.command.CalendarDependencyActionCommand;
import io.github.pinpols.batch.console.application.ops.command.ForensicExportCommand;
import io.github.pinpols.batch.console.application.ops.query.ConsolePersistentWaitQuery;
import io.github.pinpols.batch.console.application.ops.query.ConsoleWaitRelationshipQuery;
import io.github.pinpols.batch.console.application.ops.response.ConsoleBatchDayCatchupPreviewResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsoleBatchDayHistoricalGapInventoryResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsoleBatchDayOperateResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsoleCalendarDependencyWaitResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsoleInstanceActionResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsoleJobDependencyWaitResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsolePartitionActionResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsolePersistentWaitPageResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsoleRetryFailedPartitionsResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsoleWaitRelationshipPage;
import io.github.pinpols.batch.console.application.ops.response.ConsoleWorkflowRunActionResponse;
import io.github.pinpols.batch.console.application.ops.response.ConsoleWorkflowRunSkipNodeResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.request.BatchDayReplayRangeRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.BatchDayReplaySubmitRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.DryRunPlanRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayReplayEntryResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayReplayPreviewResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayReplaySessionResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleDryRunPlanResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleReplayOperationPreviewResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleResultVersionResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleForensicExportResponse;
import io.github.pinpols.batch.console.domain.ops.infrastructure.OutboxCleanupProxyResponse;
import io.github.pinpols.batch.console.domain.ops.infrastructure.OutboxRepublishProxyResponse;
import io.github.pinpols.batch.console.shared.view.ConsolePipelineProgressItemResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleSchedulerSnapshotHistoryResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleSchedulerSnapshotResponse;

/**
 * 编排器代理服务：控制台不直接持有编排器的领域模型，通过此代理将运维动作转发至编排器内部接口， 由实现层负责 HTTP/RPC 调用、错误码映射和响应透传。
 *
 * <p>动作语义（{@code action} 参数均为大写字符串，如 {@code "CANCEL"}、{@code "RETRY"}）：
 *
 * <ul>
 *   <li>instanceAction — 针对 job_instance 的生命周期操作（CANCEL / RETRY / TERMINATE 等）
 *   <li>partitionAction — 针对分区级别的操作（RETRY_PARTITION / CANCEL_PARTITION 等）
 *   <li>workflowRunAction — 针对 workflow_run 的操作（CANCEL / TERMINATE 等）
 *   <li>workflowRunSkipNode — 跳过指定节点并让 DAG 继续推进，用于长期停滞节点的人工干预
 *   <li>outboxCleanup / outboxRepublish — outbox_event 表运维（删除终结事件 / 重投递失败事件）， 由 orchestrator
 *       在自己事务里执行；console 不直接写 outbox 表
 *   <li>adminTestDataCleanup* — 测试数据清理，涉及运行态表 DELETE/UPDATE，由 orchestrator 执行； console 只保留 admin 入口
 * </ul>
 *
 * <p>快照查询（schedulerSnapshot / schedulerSnapshotHistory）为只读，不改变编排器状态。
 */
public interface ConsoleOrchestratorPort {

    ConsoleInstanceActionResponse instanceAction(Long id, String tenantId, String action);

    ConsolePartitionActionResponse partitionAction(Long id, String tenantId, String action);

    ConsoleRetryFailedPartitionsResponse retryFailedPartitions(Long instanceId, String tenantId);

    ConsoleWorkflowRunActionResponse workflowRunAction(Long id, String tenantId, String action);

    ConsoleWorkflowRunSkipNodeResponse workflowRunSkipNode(
            Long id, String tenantId, String nodeCode, String operatorId, String reason);

    ConsoleSchedulerSnapshotResponse schedulerSnapshot(String tenantId);

    List<ConsoleSchedulerSnapshotHistoryResponse> schedulerSnapshotHistory(String tenantId, int limit);

    /**
     * 转发 outbox cleanup：删除指定租户中 PUBLISHED + GIVE_UP 且 updated_at 早于 retainDays 的事件。
     *
     * @return key=published / giveUp 的删除条数
     */
    OutboxCleanupProxyResponse outboxCleanup(String tenantId, int retainDays);

    /**
     * 转发 outbox republish：把 FAILED / GIVE_UP 状态的指定 id 事件 reset 回 NEW，让 OutboxForwarder 重投递。
     *
     * @return key=requested / reset 的统计（reset 可能小于 requested，因有些 id 不在 FAILED/GIVE_UP）
     */
    OutboxRepublishProxyResponse outboxRepublish(String tenantId, List<Long> ids);

    /** 转发测试数据 prefix 清理：由 orchestrator 在状态主机边界内执行。 */
    Map<String, Integer> adminTestDataCleanupByPrefix(String prefix);

    /** 转发测试数据精确 tenantId 清理：由 orchestrator 在状态主机边界内执行。 */
    Map<String, Integer> adminTestDataCleanupByExactTenantIds(List<String> tenantIds);

    /**
     * 转发批量日治理动作：FREEZE / RELEASE / SKIP / REOPEN / CLOSE。 状态机由 orchestrator 的
     * BatchDayOperationService 推进，同事务双写 `job_execution_log` + `batch_day_operation_audit`。
     *
     * @return key=batchDayId / dayStatus / frozen / releasedLaunchCount
     */
    ConsoleBatchDayOperateResponse batchDayOperate(BatchDayOperationCommand command);

    ConsoleBatchDayCatchupPreviewResponse previewBatchDayCatchup(String tenantId, String calendarCode);

    ConsoleBatchDayHistoricalGapInventoryResponse inventoryBatchDayHistoricalGaps(
            String tenantId, String calendarCode, LocalDate fromDate, LocalDate throughDate);

    ConsoleBatchDayCatchupPreviewResponse changeBatchDayCatchupControl(
            String tenantId, String calendarCode, String action, String operatorId, String reason);

    List<ConsoleCalendarDependencyWaitResponse> listCalendarDependencyWaits(
            String tenantId, String calendarCode, String waitStatus, int limit);

    List<ConsoleJobDependencyWaitResponse> listJobDependencyWaits(
            String tenantId, String waitStatus, String jobCode, int limit);

    ConsolePersistentWaitPageResponse listPersistentWaits(ConsolePersistentWaitQuery query);

    ConsoleWaitRelationshipPage listWaitRelationships(ConsoleWaitRelationshipQuery query);

    ConsoleCalendarDependencyWaitResponse requestCalendarDependencyWaitAction(CalendarDependencyActionCommand command);

    /**
     * ADR-022 v0.1 转发 forensic 取证导出请求 — 同步生成 bundle，返回 exportId / sha256 / size / 路径。
     *
     * @return key=exportId / status / storagePath / fileSizeBytes / sha256
     */
    ConsoleForensicExportResponse requestForensicExport(ForensicExportCommand command);

    /**
     * ADR-022 v0.1 转发 forensic 下载请求 — 返回 zip 字节流（content-type=application/octet-stream）。
     *
     * <p>orchestrator 内部接口已经把 sha256 放在 `X-Forensic-Sha256` header；console 透传给前端。
     */
    byte[] downloadForensicExport(String tenantId, String exportId);

    /** 流式下载 forensic bundle，避免 console 将整个 ZIP 缓存在堆内存。 */
    default void downloadForensicExport(String tenantId, String exportId, OutputStream outputStream)
            throws IOException {
        byte[] bundle = downloadForensicExport(tenantId, exportId);
        outputStream.write(bundle);
    }

    /** 按 pipelineInstanceId 查询并聚合同一 stage 的并发分片进度。 */
    List<ConsolePipelineProgressItemResponse> pipelineProgressByInstance(String tenantId, Long pipelineInstanceId);

    /** 批量按 pipelineInstanceIds 查询并聚合同一 stage 的并发分片进度，避免多实例订阅 N+1 内部请求。 */
    default Map<Long, List<ConsolePipelineProgressItemResponse>> pipelineProgressByInstances(
            String tenantId, List<Long> pipelineInstanceIds) {
        if (EmptyValues.isEmpty(pipelineInstanceIds)) {
            return Map.of();
        }
        Map<Long, List<ConsolePipelineProgressItemResponse>> result = new LinkedHashMap<>();
        for (Long id : pipelineInstanceIds) {
            List<ConsolePipelineProgressItemResponse> items = pipelineProgressByInstance(tenantId, id);
            if (!EmptyValues.isEmpty(items)) {
                result.put(id, items);
            }
        }
        return result;
    }

    /** 转发 dry-run 计划；租户解析和内部 HTTP 细节由实现层负责。 */
    CommonResponse<ConsoleDryRunPlanResponse> dryRunPlan(DryRunPlanRequest request);

    /** 转发批次日重放 API；Controller 不直接拼接内部 URL。 */
    CommonResponse<ConsoleBatchDayReplaySessionResponse> batchDayReplaySubmit(BatchDayReplaySubmitRequest request);

    CommonResponse<ConsoleBatchDayReplayPreviewResponse> batchDayReplayPreview(BatchDayReplaySubmitRequest request);

    CommonResponse<ConsoleReplayOperationPreviewResponse> batchDayReplayRangePreview(
            BatchDayReplayRangeRequest request);

    CommonResponse<ConsoleReplayOperationResponse> batchDayReplayRangeSubmit(BatchDayReplayRangeRequest request);

    CommonResponse<List<ConsoleReplayOperationResponse>> replayOperationList(String tenantId, int limit);

    CommonResponse<ConsoleReplayOperationResponse> replayOperationDetail(Long operationId, String tenantId);

    CommonResponse<List<ConsoleBatchDayReplaySessionResponse>> replayOperationSessions(
            Long operationId, String tenantId);

    CommonResponse<ConsoleReplayOperationResponse> replayOperationApprove(
            Long operationId, String tenantId, String approver);

    CommonResponse<ConsoleReplayOperationResponse> replayOperationCancel(Long operationId, String tenantId);

    CommonResponse<List<ConsoleBatchDayReplaySessionResponse>> batchDayReplayList(
            String tenantId, String status, int limit);

    CommonResponse<ConsoleBatchDayReplaySessionResponse> batchDayReplayApprove(
            Long sessionId, String tenantId, String approver);

    CommonResponse<ConsoleBatchDayReplaySessionResponse> batchDayReplayCancel(Long sessionId, String tenantId);

    CommonResponse<ConsoleBatchDayReplaySessionResponse> batchDayReplayDetail(Long sessionId, String tenantId);

    CommonResponse<List<ConsoleBatchDayReplayEntryResponse>> batchDayReplayEntries(
            Long sessionId, String tenantId, String status, int limit);

    CommonResponse<ConsoleBatchDayReplaySessionResponse> batchDayReplayRetryFailedSubmission(
            Long sessionId, Long entryId, String tenantId, String operatorId, String reason);

    CommonResponse<List<ConsoleResultVersionResponse>> resultVersions(String tenantId, String businessKey, int limit);

    CommonResponse<ConsoleResultVersionResponse> effectiveResultVersion(String tenantId, String businessKey);

    CommonResponse<ConsoleResultVersionResponse> resultVersion(Long id, String tenantId);

    CommonResponse<ConsoleResultVersionResponse> promoteResultVersion(Long id, String tenantId);

    CommonResponse<ConsoleResultVersionResponse> rejectResultVersion(Long id, String tenantId);

    AssetPartitionReadinessResponse assetPartitionReadiness(String tenantId, String jobCode, LocalDate bizDate);

    CommonResponse<LineageEvidenceResponse> lineageByResultVersion(Long id, String tenantId);

    CommonResponse<LineageEvidenceResponse> lineageByEffective(String tenantId, String businessKey);

    CommonResponse<CapacityProfileResponse> capacityProfile(
            String tenantId, String from, String to, String groupBy, Integer limit);
}
