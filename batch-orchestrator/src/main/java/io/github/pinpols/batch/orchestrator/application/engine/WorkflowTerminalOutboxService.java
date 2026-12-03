package io.github.pinpols.batch.orchestrator.application.engine;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import io.github.pinpols.batch.common.enums.ReplayOperationStatus;
import io.github.pinpols.batch.common.enums.WorkflowRunStatus;
import io.github.pinpols.batch.common.event.DomainEvent;
import io.github.pinpols.batch.common.event.DomainEventPublisher;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.orchestrator.domain.param.ReplayOperationWorkflowOutcomeParam;
import io.github.pinpols.batch.orchestrator.infrastructure.scheduler.WorkflowLaunchWaitResumeTrigger;
import io.github.pinpols.batch.orchestrator.mapper.ReplayOperationMapper;

/**
 * workflow_run 终态事件 outbox 写入。
 *
 * <p>在 SUCCESS / FAILED / TERMINATED 状态切换的同事务内写入数据库一条 {@code outbox_event}（{@code
 * aggregate_type=WORKFLOW_RUN}，{@code event_type=WORKFLOW_TERMINAL}），由 OutboxForwarder 异步投递到 Kafka
 * topic {@code batch.workflow.terminal.v1}，给 SLA / 监控 / webhook 消费者一份事务一致的工作流终态信号。
 *
 * <p>幂等键 {@code tenantId:workflow:{id}:terminal}：同一 workflow_run 重复进入终态（理论上由前态守护拦掉）也只会落一条 NEW， 重复
 * insert 由 outbox_event 的唯一约束回退（见 V61 迁移）。
 */
@Service
public class WorkflowTerminalOutboxService {

    private final DomainEventPublisher domainEventPublisher;
    private final ReplayOperationMapper replayOperationMapper;
    private final WorkflowLaunchWaitResumeTrigger launchWaitResumeTrigger;

    public WorkflowTerminalOutboxService(
            DomainEventPublisher domainEventPublisher,
            ReplayOperationMapper replayOperationMapper,
            @Lazy WorkflowLaunchWaitResumeTrigger launchWaitResumeTrigger) {
        this.domainEventPublisher = domainEventPublisher;
        this.replayOperationMapper = replayOperationMapper;
        this.launchWaitResumeTrigger = launchWaitResumeTrigger;
    }

    /** workflow_run 终态枚举集合（白名单），调用方先行判断后再触发本写入。 */
    public static boolean isTerminal(String runStatus) {
        return WorkflowRunStatus.SUCCESS.code().equals(runStatus)
                || WorkflowRunStatus.FAILED.code().equals(runStatus)
                || WorkflowRunStatus.TERMINATED.code().equals(runStatus)
                || WorkflowRunStatus.SUCCESS_DRY_RUN.code().equals(runStatus)
                || WorkflowRunStatus.FAILED_DRY_RUN.code().equals(runStatus);
    }

    // D-2: MANDATORY 强制 outbox 写入必须在调用方事务内执行，无事务时直接抛异常。
    @Transactional(propagation = Propagation.MANDATORY)
    public void writeTerminalEvent(WorkflowRunEntity workflowRun, String terminalStatus, Instant finishedAt) {
        if (workflowRun == null || !isTerminal(terminalStatus)) {
            return;
        }
        updateReplayOperationOutcome(workflowRun, terminalStatus, finishedAt);
        DomainEvent terminalEvent = terminalEvent(workflowRun, terminalStatus, finishedAt);
        domainEventPublisher.publish(terminalEvent);
        launchWaitResumeTrigger.resumeAfterCommit(workflowRun.getTenantId());
    }

    private DomainEvent terminalEvent(WorkflowRunEntity workflowRun, String terminalStatus, Instant finishedAt) {
        Map<String, Object> payload = terminalPayload(workflowRun, terminalStatus, finishedAt);
        DomainEvent.Builder eventBuilder = DomainEvent.builder(workflowRun.getTenantId());
        Long aggregateId = workflowRun.getId();
        eventBuilder.aggregate("WORKFLOW_RUN", aggregateId);
        eventBuilder.type("WORKFLOW_TERMINAL");
        String eventKeyTenantId = workflowRun.getTenantId();
        Long eventKeyWorkflowRunId = workflowRun.getId();
        String eventKey = eventKeyTenantId + ":workflow:" + eventKeyWorkflowRunId + ":terminal";
        eventBuilder.key(eventKey);
        eventBuilder.payload(payload);
        String eventTraceId = workflowRun.getTraceId();
        eventBuilder.traceId(eventTraceId);
        return eventBuilder.build();
    }

    private Map<String, Object> terminalPayload(
            WorkflowRunEntity workflowRun, String terminalStatus, Instant finishedAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schemaVersion", "v2");
        payload.put("tenantId", workflowRun.getTenantId());
        payload.put("workflowRunId", workflowRun.getId());
        payload.put("workflowDefinitionId", workflowRun.getWorkflowDefinitionId());
        payload.put("relatedJobInstanceId", workflowRun.getRelatedJobInstanceId());
        payload.put("runStatus", terminalStatus);
        LocalDate businessDate = workflowRun.getBizDate();
        String businessDateText = businessDate == null ? null : businessDate.toString();
        payload.put("bizDate", businessDateText);
        Instant startedAt = workflowRun.getStartedAt();
        String startedAtText = startedAt == null ? null : startedAt.toString();
        payload.put("startedAt", startedAtText);
        String finishedAtText = finishedAt == null ? null : finishedAt.toString();
        payload.put("finishedAt", finishedAtText);
        payload.put("traceId", workflowRun.getTraceId());

        return payload;
    }

    private void updateReplayOperationOutcome(
            WorkflowRunEntity workflowRun, String terminalStatus, Instant finishedAt) {
        replayOperationMapper.setTenantContext(workflowRun.getTenantId());
        boolean succeeded = WorkflowRunStatus.SUCCESS.code().equals(terminalStatus)
                || WorkflowRunStatus.SUCCESS_DRY_RUN.code().equals(terminalStatus);
        String operationStatus = succeeded
                ? ReplayOperationStatus.SUCCEEDED.code()
                : WorkflowRunStatus.TERMINATED.code().equals(terminalStatus)
                        ? ReplayOperationStatus.CANCELLED.code()
                        : ReplayOperationStatus.FAILED.code();
        ReplayOperationWorkflowOutcomeParam outcome = ReplayOperationWorkflowOutcomeParam.builder()
                .tenantId(workflowRun.getTenantId())
                .workflowRunId(workflowRun.getId())
                .status(operationStatus)
                .succeededCount(succeeded ? 1 : 0)
                .failedCount(succeeded ? 0 : 1)
                .inFlightCount(0)
                .now(finishedAt)
                .build();
        replayOperationMapper.updateWorkflowTargetOutcome(outcome);
    }
}
