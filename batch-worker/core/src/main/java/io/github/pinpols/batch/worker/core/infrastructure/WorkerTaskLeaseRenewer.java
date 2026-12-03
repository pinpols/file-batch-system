package io.github.pinpols.batch.worker.core.infrastructure;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.worker.core.config.WorkerLeaseProperties;
import io.github.pinpols.batch.worker.core.support.TaskExecutionClient;
import io.github.pinpols.batch.worker.core.support.TaskLeaseRenewItem;
import io.github.pinpols.batch.worker.core.support.TaskLeaseRenewResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import jakarta.annotation.PostConstruct;

/**
 * 定时为所有 in-flight 任务续租：从 {@link ActiveTaskLeaseRegistry#snapshot} 取出当前活跃租约列表，按 ADR-016 打包为单次（或可配置
 * chunk）HTTP {@code renew-batch} 调 Orchestrator；fast-retry 仍逐条 {@code renew}。
 *
 * <p>传输异常按暂时不可达处理，保留当前执行并继续重试；Orchestrator 明确拒绝续租表示 invocation 已失效，标记 lease lost，
 * Worker 在业务启动前或结果上报前失败关闭，避免旧 invocation 与重派任务并行生效。
 *
 * <p><b>R-4.4 a</b>：按本地租约实例追踪连续失败次数，超阈值时 log.error + micrometer 计数， 让运维可以在 Orchestrator
 * 长时间不可达时告警。仍保持"不熔断"语义（激进熔断会级联）， 但不再静默——单次失败 warn、连续 N 次 error + counter、恢复后重置。
 *
 * <p><b>v6 hardening · 续期失败指数回退</b>：除了主周期（10s）固定续期外，新增 fast-retry 周期（默认 2s）， 仅处理 {@code
 * consecutiveFailures > 0} 的失败 lease。固定 10s 周期下若连续 3 次失败需 ~30s 才能告警， 期间 lease 可能已过期（默认 120s 的安全余量被
 * GC pause 蚕食）；fast-retry 把失败恢复时间压缩到 ~2s， 对网络抖动 / orchestrator 短暂不可达更友好。fast-retry 独立调度，正常路径无额外开销。
 */
@Slf4j
@Component
public class WorkerTaskLeaseRenewer {

    private static final String METRIC_CONSECUTIVE = "batch.worker.lease.consecutive_failures";
    private static final String METRIC_FAST_RETRY = "batch.worker.lease.fast_retry";
    private static final String METRIC_CIRCUIT_OPEN = "batch.worker.lease.circuit.open.total";
    private static final String METRIC_CIRCUIT_STATE = "batch.worker.lease.circuit.open";

    private final ActiveTaskLeaseRegistry activeTaskLeaseRegistry;
    private final TaskExecutionClient taskExecutionClient;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final WorkerLeaseProperties leaseProperties;
    // 按本地 lease incarnation 维护连续失败计数，避免迟到的旧 invocation 响应污染同 taskId 的新租约。
    private final Map<ActiveTaskLeaseRegistry.ActiveTaskLease, AtomicInteger> consecutiveFailures =
            new ConcurrentHashMap<>();
    // P1-8: 进程级熔断 — 整轮 100% renew 失败时 OPEN,跳过后续 tick 直到半开探测;orch 恢复任一成功 → CLOSE
    private final AtomicBoolean circuitOpen = new AtomicBoolean(false);
    private final AtomicInteger ticksSinceOpen = new AtomicInteger(0);
    private final AtomicReference<DistributionSummary> renewBatchSizeSummary = new AtomicReference<>();

    public WorkerTaskLeaseRenewer(
            ActiveTaskLeaseRegistry activeTaskLeaseRegistry,
            TaskExecutionClient taskExecutionClient,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            WorkerLeaseProperties leaseProperties) {
        this.activeTaskLeaseRegistry = activeTaskLeaseRegistry;
        this.taskExecutionClient = taskExecutionClient;
        this.meterRegistryProvider = meterRegistryProvider;
        this.leaseProperties = leaseProperties;
    }

    /**
     * P1: 订阅租约实例移除事件 — task 完成（正常 / 异常）触发 {@link
     * ActiveTaskLeaseRegistry#remove} 后立即清理对应 {@code consecutiveFailures} 条目，避免 AtomicInteger
     * 永驻进程。tick 内的 snapshot-diff 清理（renewActiveTaskLeases 中 L-5 注释段）仍保留作为防御回退。
     */
    @PostConstruct
    void subscribeLeaseRemoval() {
        activeTaskLeaseRegistry.registerLeaseRemovalListener(consecutiveFailures::remove);
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            Gauge.builder(METRIC_CIRCUIT_STATE, circuitOpen, open -> open.get() ? 1.0 : 0.0)
                    .description("Current worker lease renew circuit state (1=open, 0=closed)")
                    .register(registry);
        }
    }

    @Scheduled(fixedDelayString = "${batch.worker.lease.renew-interval-millis:10000}")
    public void renewActiveTaskLeases() {
        int halfOpenInterval = leaseProperties.getCircuitHalfOpenTickInterval();
        if (!shouldAttemptRenewal(halfOpenInterval)) {
            return;
        }
        Collection<ActiveTaskLeaseRegistry.ActiveTaskLease> active = activeTaskLeaseRegistry.snapshot();
        pruneInactiveLeaseFailures(active);
        if (active.isEmpty()) {
            releaseCircuitWithoutActiveLeases();
            return;
        }

        List<ActiveTaskLeaseRegistry.ActiveTaskLease> leaseList = new ArrayList<>(active);
        List<TaskLeaseRenewItem> batchItems = buildRenewalItems(leaseList);
        recordRenewBatchSizeMetric(batchItems.size());
        Map<Long, TaskLeaseRenewResult> results;
        try {
            results = taskExecutionClient.renewLeasesBatch(batchItems);
        } catch (RuntimeException ex) {
            handleRenewalBatchFailure(leaseList, halfOpenInterval, ex);
            return;
        }
        applyRenewalResults(leaseList, results);
    }

    private boolean shouldAttemptRenewal(int halfOpenInterval) {
        // OPEN 时跳过 tick，冷却期结束后允许一次半开探测，避免持续请求不可达的 Orchestrator。
        if (!circuitOpen.get()) {
            return true;
        }
        int ticks = ticksSinceOpen.incrementAndGet();
        if (ticks < Math.max(1, halfOpenInterval)) {
            log.debug(
                    "renew skipped: circuit OPEN (tick {}/{}); orch likely unreachable, awaiting cooldown",
                    ticks,
                    halfOpenInterval);
            return false;
        }
        ticksSinceOpen.set(0);
        log.info("renew circuit half-open probe: attempting renewal");
        return true;
    }

    private void pruneInactiveLeaseFailures(Collection<ActiveTaskLeaseRegistry.ActiveTaskLease> active) {
        // 清理已不在活跃快照中的 lease incarnation，避免被驱逐的租约失败计数长期占用内存。
        if (consecutiveFailures.isEmpty()) {
            return;
        }
        Set<ActiveTaskLeaseRegistry.ActiveTaskLease> activeLeases = new HashSet<>(active);
        consecutiveFailures.keySet().removeIf(lease -> !activeLeases.contains(lease));
    }

    private void releaseCircuitWithoutActiveLeases() {
        // 没有待续租任务时不再用租约熔断阻断回报; 发件箱按自身有界重试策略探测恢复。
        if (circuitOpen.compareAndSet(true, false)) {
            ticksSinceOpen.set(0);
            log.info("renew circuit released: no active leases; report outbox may retry independently");
        }
    }

    private List<TaskLeaseRenewItem> buildRenewalItems(List<ActiveTaskLeaseRegistry.ActiveTaskLease> leaseList) {
        List<TaskLeaseRenewItem> batchItems = new ArrayList<>(leaseList.size());
        for (ActiveTaskLeaseRegistry.ActiveTaskLease lease : leaseList) {
            Long taskId = Long.valueOf(lease.getTaskId());
            batchItems.add(new TaskLeaseRenewItem(
                    lease.getTenantId(), taskId, lease.getWorkerId(), lease.getPartitionInvocationId()));
        }
        return batchItems;
    }

    private void handleRenewalBatchFailure(
            List<ActiveTaskLeaseRegistry.ActiveTaskLease> leaseList, int halfOpenInterval, RuntimeException ex) {
        log.warn(
                "task lease renew batch failed: activeLeases={}, error={}",
                leaseList.size(),
                SwallowedExceptionLogger.summary(ex),
                ex);
        for (ActiveTaskLeaseRegistry.ActiveTaskLease activeTaskLease : leaseList) {
            trackFailure(activeTaskLease, ex.getClass().getSimpleName());
        }
        openCircuit(leaseList.size(), halfOpenInterval);
    }

    private void applyRenewalResults(
            List<ActiveTaskLeaseRegistry.ActiveTaskLease> leaseList, Map<Long, TaskLeaseRenewResult> results) {
        int success = 0;
        int failure = 0;
        for (ActiveTaskLeaseRegistry.ActiveTaskLease activeTaskLease : leaseList) {
            long taskIdLong = Long.parseLong(activeTaskLease.getTaskId());
            TaskLeaseRenewResult result = results.get(taskIdLong);
            boolean renewed = result != null && result.renewed();
            if (renewed) {
                success++;
                markRenewedLease(activeTaskLease, result);
                continue;
            }
            if (!activeTaskLeaseRegistry.markLostIfCurrent(activeTaskLease)) {
                continue;
            }
            failure++;
            trackRejectedLease(activeTaskLease);
        }
        // batch 请求能返回结果就说明 orchestrator 可达；即使逐 task 被业务拒绝，也不能保持不可达熔断。
        if (circuitOpen.compareAndSet(true, false)) {
            log.info("renew circuit CLOSED: orchestrator reachable again ({} success / {} rejected)", success, failure);
            ticksSinceOpen.set(0);
        }
    }

    private void markRenewedLease(
            ActiveTaskLeaseRegistry.ActiveTaskLease activeTaskLease, TaskLeaseRenewResult result) {
        if (!activeTaskLeaseRegistry.markRenewedIfCurrent(activeTaskLease)) {
            return;
        }
        consecutiveFailures.remove(activeTaskLease);
        if (result.cancelRequested()) {
            activeTaskLeaseRegistry.requestCancellationIfCurrent(activeTaskLease);
        }
    }

    private void trackRejectedLease(ActiveTaskLeaseRegistry.ActiveTaskLease activeTaskLease) {
        log.warn(
                "task lease renew rejected: tenantId={}, taskId={}, workerId={}, fastRetry={}",
                activeTaskLease.getTenantId(),
                activeTaskLease.getTaskId(),
                activeTaskLease.getWorkerId(),
                false);
        // P1-2: orchestrator 明确 REJECT 续租（DB CAS=false），说明 lease 已被驱逐 / 重新派发。
        // 标记 lost，让 wrapper 在 report 前中止，避免双执行结果同时上报。
        trackFailure(activeTaskLease, "rejected");
    }

    /**
     * 快速重试：仅处理上一轮主续期失败（{@code consecutiveFailures > 0}）的 lease，把恢复时间从 10s 周期压缩到 2s 周期。
     *
     * <p>与主续期独立调度，正常状态（无失败 lease）不会做任何工作。命中条目时记 metric 让运维观测网络抖动恢复速率。
     */
    @Scheduled(fixedDelayString = "${batch.worker.lease.fast-retry-interval-millis:2000}")
    public void fastRetryFailedLeases() {
        // 与主续期对称:熔断 OPEN(orchestrator 不可达)时不做逐条快速重试,
        // 否则反而对不可达 orchestrator 持续加压;等主路径半开探测恢复后再 fast-retry。
        if (circuitOpen.get()) {
            return;
        }
        if (consecutiveFailures.isEmpty()) {
            return;
        }
        Collection<ActiveTaskLeaseRegistry.ActiveTaskLease> active = activeTaskLeaseRegistry.snapshot();
        for (ActiveTaskLeaseRegistry.ActiveTaskLease lease : active) {
            AtomicInteger counter = consecutiveFailures.get(lease);
            if (counter == null || counter.get() <= 0) {
                continue;
            }
            attemptRenew(lease, true);
        }
    }

    /**
     * @return true=本次 renew 成功 (用于熔断状态机判定); false=失败或被拒
     */
    private boolean attemptRenew(ActiveTaskLeaseRegistry.ActiveTaskLease activeTaskLease, boolean fastRetry) {
        try {
            Long taskId = Long.valueOf(activeTaskLease.getTaskId());
            boolean renewed = taskExecutionClient.renewLease(
                    activeTaskLease.getTenantId(),
                    taskId,
                    activeTaskLease.getWorkerId(),
                    activeTaskLease.getPartitionInvocationId());
            if (!renewed) {
                log.warn(
                        "task lease renew rejected: tenantId={}, taskId={}, workerId={}, fastRetry={}",
                        activeTaskLease.getTenantId(),
                        activeTaskLease.getTaskId(),
                        activeTaskLease.getWorkerId(),
                        fastRetry);
                // P1-2：与 batch 路径同步，明确 REJECT 时标 lost
                if (!activeTaskLeaseRegistry.markLostIfCurrent(activeTaskLease)) {
                    return false;
                }
                trackFailure(activeTaskLease, "rejected");
                return false;
            }
            if (!activeTaskLeaseRegistry.markRenewedIfCurrent(activeTaskLease)) {
                return false;
            }
            if (fastRetry && consecutiveFailures.containsKey(activeTaskLease)) {
                // fast-retry 救回了之前失败的续期：记 metric 让运维感知抖动恢复速率
                MeterRegistry registry = meterRegistryProvider.getIfAvailable();
                if (registry != null) {
                    // tenantId 不作 metric tag(高基数 → Prometheus 内存耗尽),日志 MDC 已带租户便于追溯
                    Counter.builder(METRIC_FAST_RETRY).register(registry).increment();
                }
            }
            consecutiveFailures.remove(activeTaskLease);
            return true;
        } catch (Exception exception) {
            log.warn(
                    "task lease renew failed: tenantId={}, taskId={}, workerId={}, fastRetry={}, error={}",
                    activeTaskLease.getTenantId(),
                    activeTaskLease.getTaskId(),
                    activeTaskLease.getWorkerId(),
                    fastRetry,
                    SwallowedExceptionLogger.summary(exception),
                    exception);
            trackFailure(activeTaskLease, exception.getClass().getSimpleName());
            return false;
        }
    }

    /** ADR-015：report outbox poller 协调 — 续租熔断 OPEN 时暂停向 orchestrator 重投 REPORT。 */
    public boolean isRenewCircuitOpen() {
        return circuitOpen.get();
    }

    private void openCircuit(int failureCount, int halfOpenInterval) {
        if (circuitOpen.compareAndSet(false, true)) {
            log.error(
                    "renew circuit OPENED: transport failure while renewing {} active leases; orchestrator"
                            + " likely unreachable — skipping subsequent renew attempts until half-open probe ({}"
                            + " ticks)",
                    failureCount,
                    halfOpenInterval);
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                Counter.builder(METRIC_CIRCUIT_OPEN).register(registry).increment();
            }
        }
    }

    private void recordRenewBatchSizeMetric(int size) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null || size <= 0) {
            return;
        }
        DistributionSummary s = renewBatchSizeSummary.get();
        if (s == null) {
            synchronized (this) {
                s = renewBatchSizeSummary.get();
                if (s == null) {
                    s = DistributionSummary.builder("batch.worker.lease.renew.batch.size")
                            .description("ADR-016: active leases per renew tick (before HTTP chunking)")
                            .register(registry);
                    renewBatchSizeSummary.set(s);
                }
            }
        }
        s.record(size);
    }

    private void trackFailure(ActiveTaskLeaseRegistry.ActiveTaskLease lease, String reason) {
        int count = consecutiveFailures
                .computeIfAbsent(lease, ignored -> new AtomicInteger())
                .incrementAndGet();
        if (count >= leaseProperties.getConsecutiveFailureAlertThreshold()) {
            if ("rejected".equals(reason)) {
                log.error(
                        "task lease renew rejected {} times in a row: tenantId={}, taskId={}, workerId={},"
                                + " lastReason={}",
                        count,
                        lease.getTenantId(),
                        lease.getTaskId(),
                        lease.getWorkerId(),
                        reason);
            } else {
                log.error(
                        "task lease renew failed {} times in a row — Orchestrator likely unreachable:"
                                + " tenantId={}, taskId={}, workerId={}, lastReason={}",
                        count,
                        lease.getTenantId(),
                        lease.getTaskId(),
                        lease.getWorkerId(),
                        reason);
            }
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                // tenantId 不作 tag(高基数);只保留 reason(低基数,几个固定枚举)
                Counter.builder(METRIC_CONSECUTIVE)
                        .tags(Tags.of("reason", reason))
                        .register(registry)
                        .increment();
            }
        }
    }
}
