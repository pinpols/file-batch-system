package io.github.pinpols.batch.orchestrator.application.service.governance;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.config.SlaGovernanceProperties;
import io.github.pinpols.batch.orchestrator.domain.command.AlertEmitCommand;
import io.github.pinpols.batch.orchestrator.domain.query.JobMonitoringRecheckQuery;
import io.github.pinpols.batch.orchestrator.domain.view.JobMonitoringAlertCandidate;
import io.github.pinpols.batch.orchestrator.mapper.JobMonitoringMapper;

/** 持有实例锁重新核对违约后，在独立事务中声明幂等键并持久化告警；失败时一起回滚。 */
@Service
@RequiredArgsConstructor
public class JobMonitoringAlertEmissionService {

    private final JobMonitoringMapper jobMonitoringMapper;
    private final AlertEventService alertEventService;
    private final SlaGovernanceProperties properties;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean emitOnce(JobMonitoringAlertCandidate scanned, Violation violation) {
        JobMonitoringAlertCandidate candidate = lockAndRecheckCandidate(scanned, violation);
        if (candidate == null) {
            return false;
        }
        if (!claimInstanceAlert(candidate, violation)) {
            return false;
        }

        emitMonitoringAlert(candidate, violation);
        return true;
    }

    private boolean claimInstanceAlert(JobMonitoringAlertCandidate candidate, Violation violation) {
        if (candidate.jobInstanceId() == null) {
            return true;
        }
        int claimed = jobMonitoringMapper.claimAlert(candidate.tenantId(), candidate.jobInstanceId(), violation.name());
        return claimed != 0;
    }

    private void emitMonitoringAlert(JobMonitoringAlertCandidate candidate, Violation violation) {
        Map<String, Object> detail = buildMonitoringDetail(candidate, violation);
        boolean isWorkflowChildJob = candidate.workflowRunId() != null && candidate.triggerRequestId() != null;
        String monitoringResourceKey =
                isWorkflowChildJob ? "workflow_job_request:" + candidate.triggerRequestId() : null;
        if (monitoringResourceKey != null) {
            detail.put("monitoringResourceKey", monitoringResourceKey);
        }

        String detailJson = JsonUtils.toJson(detail);
        AlertEmitCommand request = AlertEmitCommand.builder()
                .tenantId(candidate.tenantId())
                .serviceName("batch-orchestrator")
                .alertType(violation.alertType())
                .severity(EmptyValues.isBlank(candidate.severity()) ? "WARN" : candidate.severity())
                .title(violation.title(candidate.jobCode()))
                .detailJson(detailJson)
                .resourceKey(
                        monitoringResourceKey == null
                                ? String.valueOf(candidate.jobInstanceId())
                                : monitoringResourceKey)
                .traceId(candidate.traceId())
                .build();
        alertEventService.emit(request);
    }

    private Map<String, Object> buildMonitoringDetail(JobMonitoringAlertCandidate candidate, Violation violation) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put(
                "jobInstanceId",
                candidate.jobInstanceId() == null
                        ? null
                        : candidate.jobInstanceId().toString());
        detail.put(
                "bizDate",
                candidate.bizDate() == null ? null : candidate.bizDate().toString());
        if (candidate.workflowRunId() != null) {
            detail.put("workflowRunId", candidate.workflowRunId().toString());
        }
        if (candidate.triggerRequestId() != null) {
            detail.put("triggerRequestId", candidate.triggerRequestId().toString());
        }
        if (!EmptyValues.isBlank(candidate.nodeCode())) {
            detail.put("nodeCode", candidate.nodeCode());
        }
        detail.put("jobCode", candidate.jobCode());
        detail.put("instanceNo", candidate.instanceNo());
        detail.put("instanceStatus", candidate.instanceStatus());
        detail.put("triggerType", candidate.triggerType());
        detail.put("monitoringDeadlineAt", candidate.monitoringDeadlineAt());
        detail.put("thresholdSeconds", candidate.thresholdSeconds());
        detail.put("createdAt", candidate.createdAt());
        detail.put("startedAt", candidate.startedAt());
        detail.put("executionStartedAt", candidate.executionStartedAt());
        detail.put(
                "executionTimingSource",
                candidate.executionStartedAt() == null ? "UNOBSERVED" : "WORKER_ENTRY_CONFIRMATION");
        detail.put("finishedAt", candidate.finishedAt());
        if (violation == Violation.FAILED_PARTITION) {
            detail.put("failedPartitionCount", candidate.failedPartitionCount());
        }
        return detail;
    }

    private JobMonitoringAlertCandidate lockAndRecheckCandidate(
            JobMonitoringAlertCandidate scanned, Violation violation) {
        String tenantId = scanned.tenantId();
        Long jobInstanceId = scanned.jobInstanceId();
        Long triggerRequestId = scanned.triggerRequestId();
        jobMonitoringMapper.setTenantContext(tenantId);
        boolean lockAcquired = jobInstanceId != null
                ? jobMonitoringMapper.tryAcquireInstanceAdvisoryLock(tenantId, jobInstanceId)
                : triggerRequestId != null
                        && jobMonitoringMapper.tryAcquireRequestAdvisoryLock(tenantId, triggerRequestId);
        if (!lockAcquired) {
            return null;
        }
        int lookbackSeconds = properties.getJobMonitoring().getFailedPartitionLookbackSeconds();
        JobMonitoringRecheckQuery query = new JobMonitoringRecheckQuery(
                tenantId, jobInstanceId, triggerRequestId, violation.name(), lookbackSeconds);
        return jobMonitoringMapper.selectCandidateForRecheck(query);
    }

    public enum Violation {
        RUNNING_TOO_LONG("JOB_RUNNING_TOO_LONG", "作业运行耗时超过配置阈值"),
        NOT_STARTED("JOB_NOT_STARTED_BY_DEADLINE", "作业启动过晚"),
        NOT_COMPLETED_BY_DEADLINE("JOB_NOT_COMPLETED_BY_DEADLINE", "作业完成过晚"),
        FAILED_PARTITION("JOB_FINAL_PARTITION_FAILURE", "作业终态仍存在失败分区");

        private final String alertType;
        private final String title;

        Violation(String alertType, String title) {
            this.alertType = alertType;
            this.title = title;
        }

        public String alertType() {
            return alertType;
        }

        public String title(String jobCode) {
            return title + "：" + jobCode;
        }
    }
}
