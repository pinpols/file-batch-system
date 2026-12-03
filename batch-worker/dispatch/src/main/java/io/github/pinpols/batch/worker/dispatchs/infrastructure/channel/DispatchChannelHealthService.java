package io.github.pinpols.batch.worker.dispatchs.infrastructure.channel;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.dispatchs.config.DispatchChannelHealthProperties;
import io.github.pinpols.batch.worker.dispatchs.config.DispatchCircuitBreakerProperties;
import io.github.pinpols.batch.worker.dispatchs.config.DispatchRuntimeProperties;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.ChannelConfigMerge;
import io.github.pinpols.batch.worker.dispatchs.mapper.DispatchChannelConfigView;
import io.micrometer.core.instrument.MeterRegistry;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import okhttp3.OkHttpClient;

/**
 * 分发渠道健康管理服务，负责探针执行、状态更新及分发前健康门控。
 *
 * <p>健康状态机：HEALTHY → DEGRADED（连续失败未达阈值）→ UNHEALTHY（达阈值）。 UNHEALTHY 渠道不直接拦截分发，而是等 {@code
 * nextProbeAt} 过期后放行一次， 让真实分发结果作为隐式探针（half-open 模式），避免独立探针与实际分发结论不一致。
 * 探针调度器定期对启用了探针的渠道类型（SFTP/OSS/NAS 等）主动拨测， 拨测结果与正常分发结果复用同一条 {@code recordDispatchOutcome} 路径写入快照表。
 */
@Slf4j
@Service
public class DispatchChannelHealthService {

    /** 半开探测通行证持有时长下限（1 秒）。 */
    private static final long MIN_HALF_OPEN_HOLD_MILLIS = 1_000L;

    // 单次探针查询上限，防止渠道数量过大时探针调度器阻塞 DB 连接池
    private static final int MAX_PROBE_CHANNEL_BATCH = 1000;

    // R-A1-P1：固定 8 线程，每批 5s 等待；1000 个探针全部阻塞时，调度等待约 125*5s，另计取消和日志开销。
    // Future 取消依赖底层 I/O 响应中断，网络客户端仍须设置自身超时。
    private static final int PROBE_PARALLELISM = 8;

    /** 有界提交队列：线程被不响应中断的 I/O 占住时，排队的探针任务不会无限增长。 */
    private static final int PROBE_QUEUE_CAPACITY = 64;

    /** 单轮探针总预算；超时后剩余到期渠道留到下一轮，避免一轮拖住整个调度周期。 */
    private static final long PROBE_ROUND_BUDGET_MILLIS = 60_000L;

    private static final long PROBE_TIMEOUT_SECONDS = 5L;

    /** 指数退避的指数上限，防止 2^n 溢出；与原 SQL least(greatest(...,0),30) 一致。 */
    private static final long MAX_BACKOFF_EXPONENT = 30L;

    private final DispatchChannelHealthRepository repository;
    private final DispatchChannelHealthProperties properties;
    private final DispatchCircuitBreakerProperties circuitBreakerProperties;
    private final DispatchRuntimeProperties runtimeProperties;
    private final S3StorageProperties s3StorageProperties;
    private final BatchSecurityProperties securityProperties;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    // 复用中心对象存储(底层 client 带超时 + 连接池);ObjectProvider 惰性取,未配对象存储时保持 null(同历史行为)。
    private final ObjectProvider<BatchObjectStore> objectStoreProvider;
    private BatchObjectStore objectStore;
    private OkHttpClient httpProbeClient;
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private final AtomicLong probeSuccessCount = new AtomicLong();
    private final AtomicLong probeFailureCount = new AtomicLong();
    private ExecutorService probeExecutor;

    // Spring DI 兼容重载；此处有意保留参数数量，以兼容旧版
    // test/API constructor.
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public DispatchChannelHealthService(
            DispatchChannelHealthRepository repository,
            DispatchChannelHealthProperties properties,
            DispatchCircuitBreakerProperties circuitBreakerProperties,
            S3StorageProperties s3StorageProperties,
            BatchSecurityProperties securityProperties,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry,
            ObjectProvider<BatchObjectStore> objectStoreProvider) {
        this(
                repository,
                properties,
                circuitBreakerProperties,
                new DispatchRuntimeProperties(),
                s3StorageProperties,
                securityProperties,
                objectMapper,
                meterRegistry,
                objectStoreProvider);
    }

    @Autowired
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public DispatchChannelHealthService(
            DispatchChannelHealthRepository repository,
            DispatchChannelHealthProperties properties,
            DispatchCircuitBreakerProperties circuitBreakerProperties,
            DispatchRuntimeProperties runtimeProperties,
            S3StorageProperties s3StorageProperties,
            BatchSecurityProperties securityProperties,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry,
            ObjectProvider<BatchObjectStore> objectStoreProvider) {
        this.repository = repository;
        this.properties = properties;
        this.circuitBreakerProperties = circuitBreakerProperties;
        this.runtimeProperties = runtimeProperties;
        this.s3StorageProperties = s3StorageProperties;
        this.securityProperties = securityProperties;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.objectStoreProvider = objectStoreProvider;
    }

    @PostConstruct
    void init() {
        // 用命名线程 + daemon=true，避免 JVM 退出时探针线程残留；ThreadFactory 序号用 AtomicInteger 保线程安全。
        AtomicInteger counter = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable);
            thread.setName("dispatch-channel-probe-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        this.probeExecutor = new ThreadPoolExecutor(
                PROBE_PARALLELISM,
                PROBE_PARALLELISM,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(PROBE_QUEUE_CAPACITY),
                factory,
                new ThreadPoolExecutor.AbortPolicy());
        // 中心对象存储仅在 S3 配置有效时由 S3AutoConfiguration 建出;未配则 null(OSS 探针按 null 跳过)。
        this.objectStore = objectStoreProvider.getIfAvailable();
        this.httpProbeClient = new OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .build();
        meterRegistry.gauge("batch.dispatch.channel.probe.successes", probeSuccessCount);
        meterRegistry.gauge("batch.dispatch.channel.probe.failures", probeFailureCount);
    }

    public boolean allowDispatch(Map<String, Object> channelConfig) {
        boolean channelHealthCheckIsUnavailable = !properties.isEnabled() || EmptyValues.isEmpty(channelConfig);
        if (channelHealthCheckIsUnavailable) {
            return true;
        }
        ChannelIdentity channel = ChannelIdentity.from(channelConfig);
        // T-3：没有 tenantId/channelCode 无法查健康快照；此时放行（健康门控不适用），
        // 避免 repository.findHealth(null, null) 走 SQL 返回异常数据或 DAO 层 NPE
        if (!channel.isTargetable()) {
            return true;
        }
        DispatchChannelHealthSnapshot snapshot = repository.findHealth(channel.tenantId(), channel.channelCode());
        if (snapshot == null) {
            return true;
        }
        if ("HEALTHY".equalsIgnoreCase(snapshot.healthStatus())) {
            return true;
        }
        if (snapshot.nextProbeAt() == null) {
            return false;
        }
        Instant now = BatchDateTimeSupport.utcNow();
        if (now.isBefore(snapshot.nextProbeAt())) {
            return false; // 仍在 backoff 窗口
        }
        return claimHalfOpenProbe(channel, now);
    }

    private boolean claimHalfOpenProbe(ChannelIdentity channel, Instant now) {
        // A-3.9：半开阶段只让一个线程拿到探针机会——CAS 把 next_probe_at 推到未来，
        // 失败即说明另一线程已抢到通行证。holdMillis 覆盖典型 dispatch 最长耗时，
        // 防止本线程还没 recordDispatchOutcome 就又有新线程通过。
        long configuredHoldMillis = properties.getHalfOpenHoldMillis();
        long halfOpenHoldMillis = Math.max(MIN_HALF_OPEN_HOLD_MILLIS, configuredHoldMillis);
        Instant hold = now.plusMillis(halfOpenHoldMillis);
        boolean claimed = repository.tryClaimHalfOpenProbe(channel.tenantId(), channel.channelCode(), now, hold);
        if (!claimed && log.isDebugEnabled()) {
            log.debug(
                    "half-open probe slot already taken by another worker: tenantId={}, channelCode={}",
                    channel.tenantId(),
                    channel.channelCode());
        }
        return claimed;
    }

    public void recordDispatchOutcome(
            Map<String, Object> channelConfig, boolean success, String message, String evidence) {
        boolean channelFailureTrackingIsUnavailable = !properties.isEnabled() || EmptyValues.isEmpty(channelConfig);
        if (channelFailureTrackingIsUnavailable) {
            return;
        }
        ChannelIdentity channel = ChannelIdentity.from(channelConfig);
        if (!channel.isTargetable()) {
            return;
        }
        Instant now = BatchDateTimeSupport.utcNow();
        if (success) {
            recordHealthyDelivery(channel, message, evidence, now);
            return;
        }
        recordFailedDelivery(channel, message, evidence, now);
    }

    private void recordHealthyDelivery(ChannelIdentity channel, String message, String evidence, Instant now) {
        // P2：成功走原子 upsert——HEALTHY + failures=0 + next_probe=now+probeInterval
        DispatchHealthUpsertCommand.DispatchHealthUpsertCommandBuilder successCommand =
                DispatchHealthUpsertCommand.builder()
                        .tenantId(channel.tenantId())
                        .channelCode(channel.channelCode())
                        .channelType(channel.channelType())
                        .now(now);
        long probeIntervalMillis = properties.getProbeIntervalMillis();
        Instant nextProbeAt = now.plusMillis(probeIntervalMillis);
        DispatchHealthUpsertCommand successCmd = successCommand
                .nextProbeAt(nextProbeAt)
                .probeMessage(message)
                .probeEvidence(evidence)
                .build();
        repository.upsertSuccess(successCmd);
    }

    private void recordFailedDelivery(ChannelIdentity channel, String message, String evidence, Instant now) {
        // P2：失败两步走。
        // 第 1 步 upsert：先占一个条目 + failures 由 COALESCE(count,0)+1 在 SQL 侧递增，
        // 首次失败（INSERT 路径）用 base probeInterval 做 placeholder。
        // 第 2 步 recalcBackoff：按 RETURNING 得到的 failures 重算真实 next_probe_at（指数退避），
        // 并以 failures 作为 CAS 前态，防止旧线程覆盖更新后的更长退避或成功状态。
        DispatchHealthUpsertCommand.DispatchHealthUpsertCommandBuilder failureCommand =
                DispatchHealthUpsertCommand.builder()
                        .tenantId(channel.tenantId())
                        .channelCode(channel.channelCode())
                        .channelType(channel.channelType())
                        .now(now);
        long probeIntervalMillis = properties.getProbeIntervalMillis();
        Instant firstFailureBackoffAt = now.plusMillis(probeIntervalMillis);
        failureCommand.nextProbeAt(firstFailureBackoffAt);
        int failureThreshold = Math.max(1, circuitBreakerProperties.getFailureThreshold());
        DispatchHealthUpsertCommand failureCmd = failureCommand
                .failureThreshold(failureThreshold)
                .probeMessage(message)
                .probeEvidence(evidence)
                .build();
        int failures = repository.upsertFailureAndBump(failureCmd);
        // Citus:退避公式保留在 Java，SQL 只接收纯参数；RETURNING 同时省去一次读回查询。
        Instant recalculatedNextProbeAt = computeExponentialBackoffNextProbeAt(now, failures);
        DispatchHealthUpsertCommand recalcCmd = DispatchHealthUpsertCommand.builder()
                .tenantId(channel.tenantId())
                .channelCode(channel.channelCode())
                .channelType(channel.channelType())
                .now(now)
                .nextProbeAt(recalculatedNextProbeAt)
                .build();
        repository.recalcBackoff(recalcCmd, failures);
    }

    /**
     * 指数退避 next_probe_at:probeInterval × 2^min(max(failures-1,0),30),上限 maxBackoff。 与原
     * SQL(make_interval + power)语义等价;移到 Java 以绕开 Citus 分布式 UPDATE 对带列引用 STABLE 函数的限制。指数封顶 30 防溢出,与原
     * {@code least(greatest(...,0),30)} 一致。
     */
    private Instant computeExponentialBackoffNextProbeAt(Instant now, long failures) {
        long minimumExponent = Math.max(failures - 1L, 0L);
        long exponent = Math.min(minimumExponent, MAX_BACKOFF_EXPONENT);
        long backoffMillis = Math.min(
                properties.getMaxBackoffMillis(), (long) (properties.getProbeIntervalMillis() * Math.pow(2, exponent)));
        return now.plusMillis(backoffMillis);
    }

    public void probeConfiguredChannels() {
        if (!properties.isEnabled() || stopping.get()) {
            return;
        }
        Instant now = BatchDateTimeSupport.utcNow();
        List<Map<String, Object>> rows =
                repository
                        .findEnabledProbeChannels(properties.getProbeChannelTypes(), MAX_PROBE_CHANNEL_BATCH, now)
                        .stream()
                        .map(DispatchChannelConfigView::toPluginValues)
                        .toList();
        if (rows.isEmpty() || stopping.get()) {
            return;
        }
        long roundBudgetMillis = Math.min(PROBE_ROUND_BUDGET_MILLIS, Math.max(1L, properties.getProbeIntervalMillis()));
        long roundDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(roundBudgetMillis);
        // 每批最多占满线程池；同批共享 5s 截止时间，避免逐个 get(5s) 把阻塞时间累加到渠道数。
        // 每次只提交一批；取消不响应中断的 I/O 仍可能留下未结束的线程，需由客户端超时兜底。
        for (int start = 0; start < rows.size(); start += PROBE_PARALLELISM) {
            if (stopping.get()
                    || probeRoundBudgetExhausted(roundDeadlineNanos, roundBudgetMillis, start, rows.size())) {
                return;
            }
            List<Map<String, Object>> batch = rows.subList(start, Math.min(start + PROBE_PARALLELISM, rows.size()));
            if (!probeChannelBatch(batch)) {
                return;
            }
        }
    }

    private boolean probeRoundBudgetExhausted(
            long roundDeadlineNanos, long roundBudgetMillis, int probed, int candidates) {
        if (System.nanoTime() < roundDeadlineNanos) {
            return false;
        }
        log.warn(
                "dispatch channel probe round budget exhausted after {}ms: probed {}/{} candidates",
                roundBudgetMillis,
                probed,
                candidates);
        return true;
    }

    private boolean probeChannelBatch(List<Map<String, Object>> batch) {
        List<Callable<Void>> tasks = new ArrayList<>(batch.size());
        for (Map<String, Object> row : batch) {
            tasks.add(() -> {
                probeOne(row);
                return null;
            });
        }
        List<Future<Void>> futures;
        try {
            futures = probeExecutor.invokeAll(tasks, PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (RejectedExecutionException rejected) {
            log.warn(
                    "dispatch channel probe queue is full after {} in-flight tasks; remaining candidates stay due",
                    PROBE_QUEUE_CAPACITY);
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (stopping.get()) {
                log.info("dispatch channel probe interrupted during shutdown");
                return false;
            }
            log.warn("dispatch channel probe interrupted");
            return false;
        }
        return collectProbeResults(batch, futures);
    }

    private boolean collectProbeResults(List<Map<String, Object>> batch, List<Future<Void>> futures) {
        for (int index = 0; index < futures.size(); index++) {
            if (stopping.get()) {
                futures.forEach(future -> future.cancel(true));
                return false;
            }
            Future<Void> future = futures.get(index);
            Map<String, Object> row = batch.get(index);
            if (future.isCancelled()) {
                recordProbeTimeout(row);
                continue;
            }
            try {
                future.get();
            } catch (CancellationException cancelled) {
                recordProbeTimeout(row);
            } catch (ExecutionException executionEx) {
                probeFailureCount.incrementAndGet();
                Throwable probeCause = executionEx.getCause();
                Throwable reportedFailure = probeCause == null ? executionEx : probeCause;
                String errorSummary = SwallowedExceptionLogger.summary(reportedFailure);
                log.warn("dispatch channel probe exception: error={}, channel={}", errorSummary, probeLogIdentity(row));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                futures.forEach(pending -> pending.cancel(true));
                if (stopping.get()) {
                    log.info("dispatch channel probe interrupted during shutdown: channel={}", probeLogIdentity(row));
                } else {
                    log.warn("dispatch channel probe interrupted: channel={}", probeLogIdentity(row));
                }
                return false;
            }
        }
        return true;
    }

    private void recordProbeTimeout(Map<String, Object> row) {
        probeFailureCount.incrementAndGet();
        if (!stopping.get()) {
            // 超时也要落失败退避：否则该渠道的 next_probe_at 不变，会永久占住到期候选的头部。
            recordDispatchOutcome(
                    mergedConfig(row), false, "probe timed out after " + PROBE_TIMEOUT_SECONDS + "s", null);
        }
        log.warn(
                "dispatch channel probe timed out after {}s: channel={}", PROBE_TIMEOUT_SECONDS, probeLogIdentity(row));
    }

    private static String probeLogIdentity(Map<String, Object> row) {
        return row == null ? "(null)" : LogSanitizer.value(ChannelIdentity.from(row));
    }

    @PreDestroy
    void shutdownProbeExecutor() {
        stopProbeExecutor("pre-destroy");
    }

    @EventListener(ContextClosedEvent.class)
    void stopOnContextClosed(ContextClosedEvent event) {
        stopProbeExecutor("context-closed");
    }

    private void stopProbeExecutor(String source) {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        if (probeExecutor == null) {
            stopHttpProbeClient();
            return;
        }
        probeExecutor.shutdown();
        try {
            if (!probeExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                probeExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            probeExecutor.shutdownNow();
        }
        log.info("dispatch channel probe executor stopped: source={}", source);
        stopHttpProbeClient();
    }

    private void stopHttpProbeClient() {
        if (httpProbeClient == null) {
            return;
        }
        httpProbeClient.dispatcher().cancelAll();
        httpProbeClient.dispatcher().executorService().shutdown();
        httpProbeClient.connectionPool().evictAll();
        httpProbeClient = null;
    }

    public DispatchChannelProbeResult probeOne(Map<String, Object> rawRow) {
        if (stopping.get()) {
            return new DispatchChannelProbeResult(false, "probe skipped during shutdown", null);
        }
        Map<String, Object> channelConfig = mergedConfig(rawRow);
        if (channelConfig.isEmpty()) {
            return new DispatchChannelProbeResult(false, "channel config missing", null);
        }
        ChannelIdentity channel = ChannelIdentity.from(channelConfig);
        if (!channel.isFullyIdentified()) {
            return new DispatchChannelProbeResult(false, "probe target missing tenant/channel/type", null);
        }
        DispatchChannelHealthSnapshot snapshot = repository.findHealth(channel.tenantId(), channel.channelCode());
        boolean channelProbeIsNotDue = snapshot != null
                && snapshot.nextProbeAt() != null
                && BatchDateTimeSupport.utcNow().isBefore(snapshot.nextProbeAt());
        if (channelProbeIsNotDue) {
            return new DispatchChannelProbeResult(false, "probe deferred until backoff expires", null);
        }
        DispatchChannelProbeResult result = RemoteFilesystemDispatchSupport.probeChannel(
                channelConfig,
                s3StorageProperties,
                objectStore,
                !securityProperties.isBypassMode(),
                runtimeProperties,
                httpProbeClient);
        recordDispatchOutcome(channelConfig, result.success(), result.message(), result.evidenceRef());
        if (result.success()) {
            probeSuccessCount.incrementAndGet();
        } else {
            probeFailureCount.incrementAndGet();
            logProbeFailure(
                    channel.tenantId(),
                    channel.channelCode(),
                    channel.channelType(),
                    result.message(),
                    result.evidenceRef());
        }
        return result;
    }

    private Map<String, Object> mergedConfig(Map<String, Object> rawRow) {
        try {
            return ChannelConfigMerge.merge(rawRow, objectMapper);
        } catch (Exception ex) {
            SwallowedExceptionLogger.warn(DispatchChannelHealthService.class, "catch:Exception", ex);

            return Map.of();
        }
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return EmptyValues.hasText(text) && !"null".equalsIgnoreCase(text) ? text.trim() : null;
    }

    /**
     * 渠道健康路径上的身份三元组（tenantId / channelCode / channelType）。把原本在 3 个方法里重复 3 次的 {@code
     * channelConfig.get("tenant_id")} 串键提取收敛到一处，同时明确"什么叫能做健康门控" （{@link
     * #isTargetable()}）与"什么叫探针目标完整"（{@link #isFullyIdentified()}）两种校验语义。
     */
    private record ChannelIdentity(String tenantId, String channelCode, String channelType) {
        static ChannelIdentity from(Map<String, Object> channelConfig) {
            String tenantId = stringValue(channelConfig.get("tenant_id"));
            String channelCode = stringValue(channelConfig.get("channel_code"));
            String channelType = stringValue(channelConfig.get("channel_type"));
            return new ChannelIdentity(tenantId, channelCode, channelType);
        }

        boolean isTargetable() {
            return EmptyValues.hasText(tenantId) && EmptyValues.hasText(channelCode);
        }

        boolean isFullyIdentified() {
            return isTargetable() && EmptyValues.hasText(channelType);
        }
    }

    /** 只读挂载、权限不足等本机联调场景频发，降级为 DEBUG 避免噪音；其余情况仍使用 WARN 以便发现真实故障。 */
    private void logProbeFailure(
            String tenantId, String channelCode, String channelType, String message, String evidence) {
        String m = message == null ? "" : message.toLowerCase(Locale.ROOT);
        boolean isRemoteWritePermissionFailure =
                m.contains("read-only") || m.contains("not writable") || m.contains("permission denied");
        if (isRemoteWritePermissionFailure) {
            log.debug(
                    "dispatch channel probe failed (environment): tenantId={}, channelCode={},"
                            + " channelType={}, message={}, evidence={}",
                    tenantId,
                    channelCode,
                    channelType,
                    message,
                    evidence);
            return;
        }
        log.warn(
                "dispatch channel probe failed: tenantId={}, channelCode={}, channelType={}, message={},"
                        + " evidence={}",
                tenantId,
                channelCode,
                channelType,
                message,
                evidence);
    }
}
