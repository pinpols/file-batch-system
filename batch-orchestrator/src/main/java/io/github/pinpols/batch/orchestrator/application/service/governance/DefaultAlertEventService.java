package io.github.pinpols.batch.orchestrator.application.service.governance;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.AlertStatus;
import io.github.pinpols.batch.common.persistence.entity.AlertEventEntity;
import io.github.pinpols.batch.common.utils.AlertFingerprints;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.domain.command.AlertEmitCommand;
import io.github.pinpols.batch.orchestrator.infrastructure.governance.AlertmanagerEmitPublisher;
import io.github.pinpols.batch.orchestrator.mapper.AlertEventMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

/**
 * 告警事件 emit 入口：把 orchestrator 内部各子系统（SLA / 熔断 / drain 等）的告警统一落 {@code alert_event} 表。
 *
 * <p>去重靠 {@code dedup_fingerprint}（{@code tenantId + alertType + resourceKey} 的哈希）—— {@code
 * insertOrMerge} 依赖 DB 唯一约束做 UPSERT，重复告警合并到同一行（更新 last_triggered_at 等）， 避免同一故障产生日志噪音污染告警表；同时在
 * Micrometer 上打 {@code batch.alert.events} 计数便于监控。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultAlertEventService implements AlertEventService {

    private final AlertEventMapper alertEventMapper;
    private final MeterRegistry meterRegistry;
    private final AlertmanagerEmitPublisher alertmanagerEmitPublisher;

    @Override
    @Transactional
    public void emit(AlertEmitCommand request) {
        if (request == null || !EmptyValues.hasText(request.tenantId()) || !EmptyValues.hasText(request.alertType())) {
            return;
        }
        String serviceName = EmptyValues.hasText(request.serviceName()) ? request.serviceName() : "batch-orchestrator";
        String severity = EmptyValues.hasText(request.severity()) ? request.severity() : "WARN";
        String title = EmptyValues.hasText(request.title()) ? request.title() : request.alertType();
        String resourceKey = EmptyValues.hasText(request.resourceKey()) ? request.resourceKey() : title;
        String fingerprint = AlertFingerprints.build(request.tenantId(), request.alertType(), resourceKey);

        AlertEventEntity entity = buildOpenAlert(request, serviceName, severity, title, fingerprint);

        alertEventMapper.insertOrMerge(entity);
        AlertEventEntity persisted = alertEventMapper.selectByFingerprint(request.tenantId(), fingerprint);
        if (persisted == null) {
            throw new IllegalStateException("告警持久化后未能读取原始身份");
        }

        meterRegistry
                .counter("batch.alert.events", Tags.of("alert_type", request.alertType(), "severity", severity))
                .increment();

        // emit 直连 AM(迁移方案 §6.1):必须放事务提交后,否则回滚了 AM 却收到幽灵告警。
        // publisher 自身失败隔离(异步 + swallow),DB 落库为准。
        if (!AlertStatus.CLOSED.code().equals(persisted.getStatus())) {
            publishToAlertmanagerAfterCommit(persisted);
        }
    }

    private AlertEventEntity buildOpenAlert(
            AlertEmitCommand request, String serviceName, String severity, String title, String fingerprint) {
        AlertEventEntity entity = new AlertEventEntity();
        entity.setTenantId(request.tenantId());
        entity.setServiceName(serviceName);
        entity.setAlertType(request.alertType());
        entity.setSeverity(severity);
        entity.setTitle(title);
        entity.setDetailJson(request.detailJson());
        entity.setDedupFingerprint(fingerprint);
        entity.setTraceId(request.traceId());
        entity.setStatus(AlertStatus.OPEN.code());
        return entity;
    }

    private void publishToAlertmanagerAfterCommit(AlertEventEntity entity) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    alertmanagerEmitPublisher.publishFiring(entity);
                }
            });
        } else {
            // 无活跃事务(理论上 @Transactional 下不会走到);直接推,失败仍隔离。
            alertmanagerEmitPublisher.publishFiring(entity);
        }
    }

    @Override
    @Transactional
    public int escalateOverdue(int slaMinutes, int maxTier, int batchLimit) {
        boolean escalationLimitsAreInvalid = slaMinutes <= 0 || maxTier <= 0 || batchLimit <= 0;
        if (escalationLimitsAreInvalid) {
            return 0;
        }
        List<AlertEventEntity> overdue = alertEventMapper.selectOverdueForEscalation(slaMinutes, maxTier, batchLimit);
        int escalated = 0;
        for (AlertEventEntity alert : overdue) {
            int currentTier = alert.getEscalationTier() == null ? 0 : alert.getEscalationTier();
            int updated = alertEventMapper.markEscalated(alert.getId(), alert.getTenantId(), currentTier);
            if (updated == 0) {
                // 被并发 ack 或其它节点抢先升级,跳过。
                continue;
            }
            int newTier = currentTier + 1;
            escalated++;
            meterRegistry
                    .counter(
                            "batch.alert.escalations",
                            Tags.of("alert_type", alert.getAlertType(), "tier", String.valueOf(newTier)))
                    .increment();
            log.error(
                    "Alert escalated to tier {} after staying OPEN past ack-SLA: alertId={} tenantId={} "
                            + "alertType={} severity={} traceId={}",
                    newTier,
                    alert.getId(),
                    alert.getTenantId(),
                    alert.getAlertType(),
                    alert.getSeverity(),
                    alert.getTraceId());
        }
        return escalated;
    }
}
