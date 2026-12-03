package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.PartitionStatus;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.scheduler.PartitionThrottle;
import io.github.pinpols.batch.orchestrator.application.scheduler.QuotaRuntimeStateService;
import io.github.pinpols.batch.orchestrator.config.governance.BatchOrchestratorGovernanceProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.ResourceQueueEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.TenantQuotaPolicyEntity;
import io.github.pinpols.batch.orchestrator.domain.param.CountActiveByGroupParam;
import io.github.pinpols.batch.orchestrator.domain.query.JobPartitionActiveByTenantCountQuery;
import io.github.pinpols.batch.orchestrator.domain.scheduling.ResourceCheck;
import io.github.pinpols.batch.orchestrator.domain.scheduling.ResourceSchedulingRequest;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorConfigCacheService;
import io.github.pinpols.batch.orchestrator.mapper.JobPartitionMapper;

/**
 * 分区级闸门：按 job_partition 计数，与 {@link DefaultConcurrencyLimiter} 平行但维度不同 ——后者管 job instance 数，本类管
 * partition 数（一个 job 可能切成很多分区，分区数才真正决定消费压力）。
 *
 * <p>计数口径：活跃状态 = {@code WAITING / READY / RUNNING / RETRYING}（注意不包含 CREATED， 新建尚未进调度的分区不计入），与
 * {@link DefaultConcurrencyLimiter} 的 job-instance 活跃口径解耦。
 *
 * <p>两层闸门：
 *
 * <ul>
 *   <li><b>Tenant</b>：{@code maxPartitionsPerTenant} + {@code partitionBurstLimit} 软弹性，走 {@link
 *       QuotaRuntimeStateService}。
 *   <li><b>Queue</b>：{@code maxRunningPartitions} + {@code burstLimit}；若调度请求带 {@code workerGroup}
 *       则把计数细化到 {@code (tenant, workerGroup)} 组合——避免多 workerGroup 共享队列时互相踩数。
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class DefaultPartitionThrottle implements PartitionThrottle {

    private final JobPartitionMapper jobPartitionMapper;
    private final OrchestratorConfigCacheService configCacheService;
    private final QuotaRuntimeStateService quotaRuntimeStateService;
    private final BatchOrchestratorGovernanceProperties governance;

    @Override
    public ResourceCheck check(ResourceSchedulingRequest request, ResourceQueueEntity queue) {
        if (request == null || !EmptyValues.hasText(request.getTenantId())) {
            return ResourceCheck.allow();
        }
        int requestedPartitions = Math.max(request.getRequestedPartitionCount(), 1);
        TenantQuotaPolicyEntity quotaPolicy = configCacheService.findEnabledQuotaPolicy(request.getTenantId());
        boolean tenantPartitionQuotaEnabled = quotaPolicy != null
                && quotaPolicy.maxPartitionsPerTenant() != null
                && quotaPolicy.maxPartitionsPerTenant() > 0;
        boolean queuePartitionQuotaEnabled =
                queue != null && queue.maxRunningPartitions() != null && queue.maxRunningPartitions() > 0;
        if (!tenantPartitionQuotaEnabled && !queuePartitionQuotaEnabled) {
            return ResourceCheck.allow();
        }

        String queueWorkerGroup = resolveQueueWorkerGroup(request, queue);
        boolean tenantCountRequired =
                tenantPartitionQuotaEnabled || (queuePartitionQuotaEnabled && !EmptyValues.hasText(queueWorkerGroup));
        long tenantActivePartitions = tenantCountRequired ? countTenantActivePartitions(request) : 0L;
        if (tenantPartitionQuotaEnabled) {
            ResourceCheck burstCheck =
                    reserveTenantQuota(request, quotaPolicy, tenantActivePartitions, requestedPartitions);
            if (!burstCheck.allowed()) {
                return burstCheck;
            }
        }
        if (queuePartitionQuotaEnabled) {
            ResourceCheck burstCheck =
                    reserveQueueQuota(request, queue, queueWorkerGroup, tenantActivePartitions, requestedPartitions);
            if (!burstCheck.allowed()) {
                return burstCheck;
            }
        }
        return ResourceCheck.allow();
    }

    private ResourceCheck reserveQueueQuota(
            ResourceSchedulingRequest request,
            ResourceQueueEntity queue,
            String queueWorkerGroup,
            long tenantActivePartitions,
            int requestedPartitions) {
        long queueActivePartitions = countQueueActivePartitions(request, queueWorkerGroup, tenantActivePartitions);
        int burst = queue.burstLimit() == null ? 0 : Math.max(0, queue.burstLimit());
        QuotaRuntimeStateService.QuotaReservationOwner queueQuotaOwner =
                new QuotaRuntimeStateService.QuotaReservationOwner(
                        request.getTenantId(), "QUEUE_PARTITIONS", queue.queueCode());
        QuotaRuntimeStateService.QuotaReservationPolicy queueQuotaPolicy =
                new QuotaRuntimeStateService.QuotaReservationPolicy(
                        queue.quotaResetPolicy(),
                        queue.maxRunningPartitions(),
                        burst,
                        governance.resourceScheduler().getQuotaResetSlidingWindowHours());
        QuotaRuntimeStateService.QuotaReservationReason queueQuotaReason =
                new QuotaRuntimeStateService.QuotaReservationReason(
                        "QUEUE_PARTITION_LIMIT", "resource queue running partitions exceed limit");
        QuotaRuntimeStateService.QuotaReservationRequest queueQuotaReservation =
                new QuotaRuntimeStateService.QuotaReservationRequest(
                        queueQuotaOwner,
                        queueQuotaPolicy,
                        queueActivePartitions,
                        requestedPartitions,
                        queueQuotaReason);
        return quotaRuntimeStateService.evaluateAndReserve(queueQuotaReservation);
    }

    private ResourceCheck reserveTenantQuota(
            ResourceSchedulingRequest request,
            TenantQuotaPolicyEntity quotaPolicy,
            long tenantActivePartitions,
            int requestedPartitions) {
        int pburst = quotaPolicy.partitionBurstLimit() == null ? 0 : Math.max(0, quotaPolicy.partitionBurstLimit());
        QuotaRuntimeStateService.QuotaReservationOwner tenantQuotaOwner =
                new QuotaRuntimeStateService.QuotaReservationOwner(
                        request.getTenantId(), "TENANT_PARTITIONS", request.getTenantId());
        QuotaRuntimeStateService.QuotaReservationPolicy tenantQuotaPolicy =
                new QuotaRuntimeStateService.QuotaReservationPolicy(
                        quotaPolicy.quotaResetPolicy(),
                        quotaPolicy.maxPartitionsPerTenant(),
                        pburst,
                        governance.resourceScheduler().getQuotaResetSlidingWindowHours());
        QuotaRuntimeStateService.QuotaReservationReason tenantQuotaReason =
                new QuotaRuntimeStateService.QuotaReservationReason(
                        "TENANT_PARTITION_LIMIT",
                        "tenant running partitions exceed quota (including" + " partition burst)");
        QuotaRuntimeStateService.QuotaReservationRequest tenantQuotaReservation =
                new QuotaRuntimeStateService.QuotaReservationRequest(
                        tenantQuotaOwner,
                        tenantQuotaPolicy,
                        tenantActivePartitions,
                        requestedPartitions,
                        tenantQuotaReason);
        return quotaRuntimeStateService.evaluateAndReserve(tenantQuotaReservation);
    }

    private long countTenantActivePartitions(ResourceSchedulingRequest request) {
        JobPartitionActiveByTenantCountQuery jobPartitionActiveByTenantCountQuery =
                JobPartitionActiveByTenantCountQuery.builder()
                        .tenantId(request.getTenantId())
                        .waitingStatus(PartitionStatus.WAITING.code())
                        .readyStatus(PartitionStatus.READY.code())
                        .runningStatus(PartitionStatus.RUNNING.code())
                        .retryingStatus(PartitionStatus.RETRYING.code())
                        .build();
        return jobPartitionMapper.countActiveByTenant(jobPartitionActiveByTenantCountQuery);
    }

    private String resolveQueueWorkerGroup(ResourceSchedulingRequest request, ResourceQueueEntity queue) {
        if (EmptyValues.hasText(request.getWorkerGroup())) {
            return request.getWorkerGroup();
        }
        return queue == null ? null : queue.workerGroup();
    }

    private long countQueueActivePartitions(
            ResourceSchedulingRequest request, String workerGroup, long tenantActivePartitions) {
        if (!EmptyValues.hasText(workerGroup)) {
            return tenantActivePartitions;
        }
        CountActiveByGroupParam countRequest = CountActiveByGroupParam.builder()
                .tenantId(request.getTenantId())
                .workerGroup(workerGroup)
                .waitingStatus(PartitionStatus.WAITING.code())
                .readyStatus(PartitionStatus.READY.code())
                .runningStatus(PartitionStatus.RUNNING.code())
                .retryingStatus(PartitionStatus.RETRYING.code())
                .build();
        return jobPartitionMapper.countActiveByTenantAndWorkerGroup(countRequest);
    }
}
