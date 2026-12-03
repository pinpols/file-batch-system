package io.github.pinpols.batch.console.domain.notification.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Hashes;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.console.config.ConsolePushProperties;
import io.github.pinpols.batch.console.domain.notification.entity.ConsolePushSubscriptionEntity;
import io.github.pinpols.batch.console.domain.notification.mapper.ConsolePushSubscriptionMapper;
import io.github.pinpols.batch.console.domain.notification.mapper.JobPushDeliveryMapper;
import io.github.pinpols.batch.console.domain.notification.param.JobPushDecisionInsertParam;
import io.github.pinpols.batch.console.domain.notification.param.JobPushDeviceInsertParam;
import io.github.pinpols.batch.console.domain.notification.support.ConsolePushSender.PushPayload;

/** 仅在首次插入 Job 终态回执之后、该事务提交之前调用。 */
@Service
@RequiredArgsConstructor
public class JobPushIntakeService {
    private final ConsolePushProperties properties;
    private final ConsolePushSubscriptionMapper subscriptions;
    private final JobPushDeliveryMapper deliveries;

    @Transactional(transactionManager = "transactionManager", propagation = Propagation.MANDATORY)
    public void accept(String tenant, String eventKey, Map<String, Object> job) {
        Object rawOperator = job.get("operatorId");
        if (rawOperator != null && !(rawOperator instanceof String)) {
            throw new IllegalArgumentException("invalid Job terminal operator identity");
        }
        String operator = (String) rawOperator;
        JobInstanceStatus state = JobInstanceStatus.fromCodeOrNull((String) job.get("instanceStatus"));
        if (state == null) throw new IllegalArgumentException("invalid Job terminal status");
        long jobId = ((Number) job.get("jobInstanceId")).longValue();
        String eventType = "JOB_" + job.get("instanceStatus");
        String decision = decideJobPush(job, state, operator);
        List<ConsolePushSubscriptionEntity> devices =
                "QUEUED".equals(decision) ? subscriptions.findByTenantAndUser(tenant, operator) : List.of();
        if ("QUEUED".equals(decision) && EmptyValues.isEmpty(Objects.requireNonNull(devices)))
            decision = "NO_SUBSCRIPTIONS";
        requireDevicesBelongToJobOperator(tenant, operator, devices);
        String payload = buildJobPushPayload(tenant, eventKey, job, jobId, state);
        JobPushDecisionInsertParam decisionParam =
                new JobPushDecisionInsertParam(tenant, eventKey, jobId, operator, decision, eventType, payload);
        if (deliveries.insertDecision(decisionParam) != 1) {
            throw new IllegalStateException("first Job Push decision was not inserted");
        }
        insertDeviceIntentions(decisionParam, devices);
    }

    private String decideJobPush(Map<String, Object> job, JobInstanceStatus state, String operator) {
        if (Boolean.TRUE.equals(job.get("dryRun")) || state.isDryRunTerminal()) {
            return "DRY_RUN";
        }
        if (!properties.isEnabled() || !properties.getJobNotify().isEnabled()) {
            return "DISABLED";
        }
        return EmptyValues.isBlank(operator) ? "NO_OPERATOR" : "QUEUED";
    }

    private void requireDevicesBelongToJobOperator(
            String tenant, String operator, List<ConsolePushSubscriptionEntity> devices) {
        for (ConsolePushSubscriptionEntity device : devices) {
            boolean deviceDoesNotMatchFrozenJobOperator = !tenant.equals(device.getTenantId())
                    || !operator.equals(device.getUsername())
                    || device.getId() == null
                    || device.getId() <= 0;
            if (deviceDoesNotMatchFrozenJobOperator) {
                throw new IllegalStateException("Push device does not belong to the frozen Job operator");
            }
        }
    }

    private String buildJobPushPayload(
            String tenant, String eventKey, Map<String, Object> job, long jobId, JobInstanceStatus state) {
        Object jobCode = job.get("jobCode");
        String title = "任务 " + jobCode + " " + statusLabel(state);
        String body = "tenant=" + tenant + " · instance #" + jobId;
        String tag = "job-" + Hashes.sha256Hex(eventKey);
        String url = "/m/jobs/" + jobId + "?tenantId=" + URLEncoder.encode(tenant, StandardCharsets.UTF_8);
        PushPayload pushPayload = new PushPayload(title, body, tag, url);
        return JsonUtils.toJson(pushPayload);
    }

    private void insertDeviceIntentions(
            JobPushDecisionInsertParam decision, List<ConsolePushSubscriptionEntity> devices) {
        for (ConsolePushSubscriptionEntity device : devices) {
            JobPushDeviceInsertParam deviceParam = new JobPushDeviceInsertParam(
                    decision.tenantId(),
                    decision.eventKey(),
                    decision.jobId(),
                    decision.operator(),
                    device.getId(),
                    fingerprint(device),
                    decision.eventType(),
                    decision.payload());
            if (deliveries.insertDevice(deviceParam) != 1) {
                throw new IllegalStateException("first Job Push device intention was not inserted");
            }
        }
    }

    static String fingerprint(ConsolePushSubscriptionEntity device) {
        List<Object> fingerprintFields = List.of(
                device.getTenantId(),
                device.getUsername(),
                device.getId(),
                device.getEndpoint(),
                device.getP256dhKey(),
                device.getAuthSecret());
        String serializedFingerprint = JsonUtils.toJson(fingerprintFields);
        return Hashes.sha256Hex(serializedFingerprint);
    }

    /** 推送标题只描述终态结果；其余状态原样展示状态码，便于排查上游数据。 */
    private static String statusLabel(JobInstanceStatus state) {
        return switch (state) {
            case SUCCESS -> "已成功";
            case FAILED -> "已失败";
            case PARTIAL_FAILED -> "部分失败";
            case CANCELLED -> "已取消";
            case TERMINATED -> "已终止";
            default -> state.code();
        };
    }
}
