package io.github.pinpols.batch.worker.dispatchs.infrastructure;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.enums.FileDispatchStatus;
import io.github.pinpols.batch.common.enums.FileReceiptStatus;
import io.github.pinpols.batch.common.enums.FileStatus;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.security.DnsResolveGuard;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.dispatchs.config.DispatchReceiptPollProperties;
import io.github.pinpols.batch.worker.dispatchs.domain.PendingReceiptPollRow;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollAckParam;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollClaimByIdsParam;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollDeferParam;
import io.micrometer.core.instrument.MeterRegistry;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 异步回执轮询器：定时从 {@code file_dispatch_record} 中取出 {@code receipt_status=PENDING} 的记录， 向渠道配置的 {@code
 * receipt_poll_url} 发 GET 请求查询投递确认状态。
 *
 * <p>若响应中 {@code acknowledged=true} / {@code status=ACKED} / {@code receipt_status=SUCCESS}，
 * 则标记该记录为 {@code ACKED} 并将 {@code file_record.file_status} 推进为 {@code DISPATCHED}； 状态冲突（CAS 返回 0
 * 行）记录 warn 跳过——另一节点已处理。
 *
 * <p>ShedLock 防止多节点重复轮询同一批记录；Micrometer 指标 {@code batch.dispatch.receipt.poll.failures/successes}
 * 用于告警监控。
 */
@Slf4j
@Component
public class DispatchReceiptPollScheduler {

    // L-4：receipt 响应体上限（1MB）。正常 ACK payload 在 KB 级；超过说明上游异常。
    private static final int MAX_RECEIPT_BODY_BYTES = 1_048_576;

    // @SchedulerLock(lockAtMostFor = PT3M) 的排他期限 180s；预算硬上限留 30s 余量。
    static final long MAX_ROUND_BUDGET_MILLIS = 150_000L;

    // 单次 HTTP 总超时也必须在锁余量内：超长调用会把整轮预算推过排他期限。
    static final long MAX_CALL_TIMEOUT_MILLIS = 120_000L;
    static final long MIN_CALL_TIMEOUT_MILLIS = 1_000L;

    private static final long BUDGET_MARGIN_MILLIS = 5_000L;

    private final DispatchReceiptPollProperties properties;
    private final FileDispatchRepository fileDispatchRepository;
    private final ObjectMapper objectMapper;
    private final PlatformFileRecordRepository fileRecords;
    private final MeterRegistry meterRegistry;
    private final BatchSecurityProperties securityProperties;
    // R2-P0-4：OkHttp 默认 0 超时（永不超时）。stale 远端 → @SchedulerLock 持锁、调度线程被阻塞 → 整 receipt 轮询死锁。
    // 显式 connect/read/write/call 超时；进程 shutdown 时显式回收 dispatcher / connectionPool（默认 keepalive 60s
    // 非守护线程）。
    // SSRF: receipt_poll_url 是渠道配置的自由文本(运营/租户可写),与本模块其他 HTTP 出口一致,
    // 必须经 DnsResolveGuard 做 resolve-then-connect IP 校验,挡内网/云 metadata(169.254.169.254)。
    // 因 guardedDns 依赖注入的 securityProperties,httpClient 改在 @PostConstruct 构造(字段初始化器拿不到)。
    private OkHttpClient httpClient;
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private final TransactionTemplate pollTransaction;
    private final AtomicLong pollFailures = new AtomicLong();
    private final AtomicLong pollSuccesses = new AtomicLong();

    public DispatchReceiptPollScheduler(
            DispatchReceiptPollProperties properties,
            FileDispatchRepository fileDispatchRepository,
            ObjectMapper objectMapper,
            PlatformFileRecordRepository fileRecords,
            MeterRegistry meterRegistry,
            BatchSecurityProperties securityProperties,
            @Qualifier("transactionManager") PlatformTransactionManager transactionManager) {
        this.properties = properties;
        this.fileDispatchRepository = fileDispatchRepository;
        this.objectMapper = objectMapper;
        this.fileRecords = fileRecords;
        this.meterRegistry = meterRegistry;
        this.securityProperties = securityProperties;
        this.pollTransaction = new TransactionTemplate(transactionManager);
    }

    @PostConstruct
    void initializeMeters() {
        OkHttpClient.Builder httpClientBuilder = new OkHttpClient.Builder();
        long connectTimeoutMillis = properties.getConnectTimeoutMillis();
        Duration connectTimeout = Duration.ofMillis(connectTimeoutMillis);
        httpClientBuilder.connectTimeout(connectTimeout);
        long readTimeoutMillis = properties.getReadTimeoutMillis();
        Duration readTimeout = Duration.ofMillis(readTimeoutMillis);
        httpClientBuilder.readTimeout(readTimeout);
        long writeTimeoutMillis = properties.getWriteTimeoutMillis();
        Duration writeTimeout = Duration.ofMillis(writeTimeoutMillis);
        httpClientBuilder.writeTimeout(writeTimeout);
        long callTimeoutMillis = effectiveCallTimeoutMillis();
        Duration callTimeout = Duration.ofMillis(callTimeoutMillis);
        httpClientBuilder.callTimeout(callTimeout);
        httpClientBuilder.dns(guardedDns());
        httpClientBuilder.followRedirects(false);
        httpClientBuilder.followSslRedirects(false);
        this.httpClient = httpClientBuilder.build();
        meterRegistry.gauge("batch.dispatch.receipt.poll.failures", pollFailures);
        meterRegistry.gauge("batch.dispatch.receipt.poll.successes", pollSuccesses);
    }

    /**
     * resolve-then-connect 防 SSRF：在 OkHttp 真正建连前回调,解析主机名并对每个 IP 做 {@link DnsResolveGuard}
     * 黑名单校验(loopback/link-local/private/metadata),命中即抛 {@link UnknownHostException}
     * 阻止建连。bypass-mode(非 prod 联调)直接走系统解析。与 {@code HttpDispatchChannelAdapter} 同款。
     */
    private Dns guardedDns() {
        return new Dns() {
            @Override
            public List<InetAddress> lookup(String hostname) throws UnknownHostException {
                if (securityProperties.isBypassMode()) {
                    return SYSTEM.lookup(hostname);
                }
                return DnsResolveGuard.resolveAllAndValidate(hostname);
            }
        };
    }

    /**
     * R2-P0-4：进程退出前回收 OkHttp 内部资源——dispatcher 的 ExecutorService 是非守护线程，未 shutdown 会让 JVM 等 ~60s（idle
     * keepalive）才真正退出；connectionPool.evictAll 关闭所有空闲连接。
     */
    @EventListener(ContextClosedEvent.class)
    void stopOnContextClosed(ContextClosedEvent event) {
        stopHttpClient("context-closed");
    }

    @PreDestroy
    void shutdown() {
        stopHttpClient("pre-destroy");
    }

    private void stopHttpClient(String source) {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        if (httpClient == null) {
            return;
        }
        try {
            httpClient.dispatcher().cancelAll();
            httpClient.dispatcher().executorService().shutdown();
            httpClient.connectionPool().evictAll();
            log.info("dispatch receipt poll http client stopped: source={}", source);
        } catch (RuntimeException ex) {
            log.warn("OkHttp shutdown cleanup error: {}", SwallowedExceptionLogger.summary(ex), ex);
        }
    }

    @Scheduled(fixedDelayString = "${batch.worker.dispatch.receipt-poll.interval-millis:60000}")
    @SchedulerLock(name = "dispatch_receipt_poll", lockAtMostFor = "PT3M", lockAtLeastFor = "PT30S")
    public void poll() {
        if (!properties.isEnabled() || stopping.get()) {
            return;
        }
        // 每轮一个领取标识：迟到回执按该标识做 CAS，旧领取不能把记录改回 ACKED。
        String claimToken = UUID.randomUUID().toString();
        long perCallMillis = effectiveCallTimeoutMillis();
        long budgetMillis = effectiveBudgetMillis(perCallMillis);
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMillis);
        int batchSize = Math.max(1, properties.getBatchSize());
        // 一批行必须能在单轮预算内处理完，否则会在持有 ShedLock 时超时；预留一次调用作为余量，
        // 避免「预算恰好等于一批最坏耗时」时连第一批都领不到。
        int budgetBoundedChunk = (int) Math.max(1L, (budgetMillis - perCallMillis) / perCallMillis);
        int boundedByBudgetChunk = Math.min(properties.getClaimChunkSize(), budgetBoundedChunk);
        int chunkSize = Math.min(boundedByBudgetChunk, batchSize);
        if (chunkSize < 1) {
            chunkSize = 1;
        }
        long leaseSeconds = effectiveLeaseSeconds(chunkSize, perCallMillis);
        int processed = 0;
        while (processed < batchSize && !stopping.get()) {
            int claimLimit = Math.min(chunkSize, batchSize - processed);
            // 只有剩余预算放得下这一批的最坏耗时才领取；否则本轮立即结束，避免超过排他期限。
            long chunkWorstCaseNanos = TimeUnit.MILLISECONDS.toNanos(perCallMillis * claimLimit);
            if (deadlineNanos - System.nanoTime() < chunkWorstCaseNanos) {
                return;
            }
            List<PendingReceiptPollRow> rows = claimOrRethrow(claimLimit, claimToken, leaseSeconds);
            if (EmptyValues.isEmpty(rows)) {
                return;
            }
            for (int i = 0; i < rows.size(); i++) {
                if (!pollReceiptWhileRunning(rows.get(i), claimToken)) {
                    releaseUnstarted(rows.subList(i, rows.size()), claimToken);
                    return;
                }
                processed++;
            }
            if (rows.size() < claimLimit) {
                // 本轮到期行已取完（或剩余行被其他副本锁住），留给下一轮。
                return;
            }
        }
    }

    /**
     * 单次调用总超时夹在 [1s, 120s]：零/负值退化为 1s，超长值压到 120s，保证「调用 + 余量」不超过 150s 预算上限。
     */
    long effectiveCallTimeoutMillis() {
        long configured = properties.getCallTimeoutMillis();
        long clamped = Math.min(Math.max(configured, MIN_CALL_TIMEOUT_MILLIS), MAX_CALL_TIMEOUT_MILLIS);
        if (clamped != configured) {
            log.warn(
                    "dispatch receipt poll call timeout clamped: configuredMs={}, effectiveMs={}", configured, clamped);
        }
        return clamped;
    }

    /**
     * 单轮预算：至少容纳一次完整调用（避免预算短于超时时永不领取），且不超过排他期限（避免越过 ShedLock）。
     *
     * <p>调用超时已由 {@link #effectiveCallTimeoutMillis()} 限制在 120s 内，因此「调用 + 5s 余量」不会超过 150s 上限。
     */
    long effectiveBudgetMillis(long perCallMillis) {
        long configured = Math.max(1L, properties.getRoundBudgetMillis());
        long minimumForOneCall = perCallMillis + BUDGET_MARGIN_MILLIS;
        return Math.min(Math.max(configured, minimumForOneCall), MAX_ROUND_BUDGET_MILLIS);
    }

    /** 租约至少覆盖整批行的最坏查询耗时，避免后排尚未开始查询就被其他副本重新领取。 */
    private long effectiveLeaseSeconds(int chunkSize, long perCallMillis) {
        long chunkWorstCaseSeconds = (perCallMillis * chunkSize + 999L) / 1000L;
        return Math.max(properties.getClaimLeaseSeconds(), chunkWorstCaseSeconds + 5L);
    }

    /** 停机或预算中断：把本轮尚未开始查询的行按领取标识释放，保持立即可领。 */
    private void releaseUnstarted(List<PendingReceiptPollRow> rows, String claimToken) {
        for (PendingReceiptPollRow row : rows) {
            if (row.fileId() == null || !EmptyValues.hasText(row.channelCode())) {
                continue;
            }
            int released = fileDispatchRepository.releaseReceiptPoll(
                    row.tenantId(), row.fileId(), row.channelCode(), claimToken);
            if (released == 0) {
                log.debug(
                        "dispatch receipt poll release skipped (claim lost): tenantId={}, fileId={}, channelCode={}",
                        row.tenantId(),
                        row.fileId(),
                        row.channelCode());
            }
        }
    }

    private List<PendingReceiptPollRow> claimOrRethrow(int claimLimit, String claimToken, long claimLeaseSeconds) {
        try {
            // 候选锁定与按主键回写必须在同一事务内完成；仓储不再暴露无事务的合并领取方法。
            List<PendingReceiptPollRow> claimed = pollTransaction.execute(status -> {
                List<Long> candidateIds = fileDispatchRepository.selectReceiptPollCandidateIds(
                        claimLimit, properties.getPendingMaxAgeSeconds());
                if (EmptyValues.isEmpty(candidateIds)) {
                    return List.of();
                }
                FileDispatchReceiptPollClaimByIdsParam claim = FileDispatchReceiptPollClaimByIdsParam.builder()
                        .ids(candidateIds)
                        .claimToken(claimToken)
                        .claimLeaseSeconds(claimLeaseSeconds)
                        .build();
                return fileDispatchRepository.claimReceiptPollByIds(claim);
            });
            return claimed == null ? List.of() : claimed;
        } catch (RuntimeException exception) {
            if (stopping.get()) {
                log.info(
                        "dispatch receipt poll skipped during shutdown: error={}",
                        SwallowedExceptionLogger.summary(exception));
                return List.of();
            }
            throw exception;
        }
    }

    private boolean pollReceiptWhileRunning(PendingReceiptPollRow row, String claimToken) {
        if (stopping.get()) {
            return false;
        }
        try {
            pollOne(row, claimToken);
        } catch (Exception exception) {
            if (stopping.get()) {
                log.info(
                        "dispatch receipt poll interrupted during shutdown: error={}",
                        SwallowedExceptionLogger.summary(exception));
                return false;
            }
            recordPollFailure(row, exception);
            deferReceiptPoll(row, claimToken);
        }
        return true;
    }

    /** 未确认、暂时失败或缺少轮询配置：释放领取并改期，让出批次给其他渠道。 */
    private void deferReceiptPoll(PendingReceiptPollRow row, String claimToken) {
        if (row.fileId() == null || !EmptyValues.hasText(row.channelCode())) {
            return;
        }
        FileDispatchReceiptPollDeferParam update = FileDispatchReceiptPollDeferParam.builder()
                .tenantId(row.tenantId())
                .fileId(row.fileId())
                .channelCode(row.channelCode())
                .externalRequestId(row.externalRequestId())
                .dispatchAttempt(row.dispatchAttempt())
                .claimToken(claimToken)
                .backoffBaseSeconds(properties.getBackoffBaseSeconds())
                .backoffMaxSeconds(properties.getBackoffMaxSeconds())
                .build();
        int updated = fileDispatchRepository.deferReceiptPoll(update);
        if (updated == 0) {
            log.debug(
                    "dispatch receipt poll defer skipped (claim lost): tenantId={}, fileId={}, channelCode={}",
                    row.tenantId(),
                    row.fileId(),
                    row.channelCode());
        }
    }

    private void recordPollFailure(PendingReceiptPollRow row, Exception exception) {
        pollFailures.incrementAndGet();
        if (isTransientConnectivityFailure(exception)) {
            // 已知瞬时连通性异常 (上游不可达 / 超时 / DNS) — 仅 message,不打 stack。
            // 否则每分钟同一个 PENDING 受体会刷一次 ~66 行 stack trace 把日志淹掉。
            log.warn(
                    "dispatch receipt poll failed (transient): error={}, row={}",
                    SwallowedExceptionLogger.summary(exception),
                    row);
        } else {
            log.warn(
                    "dispatch receipt poll failed: error={}, row={}",
                    SwallowedExceptionLogger.summary(exception),
                    row,
                    exception);
        }
    }

    static boolean isTransientConnectivityFailure(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            boolean isTransientReceiptConnectionFailure = cur instanceof ConnectException
                    || cur instanceof SocketTimeoutException
                    || cur instanceof UnknownHostException;
            if (isTransientReceiptConnectionFailure) {
                return true;
            }
        }
        return false;
    }

    private void pollOne(PendingReceiptPollRow row, String claimToken) throws Exception {
        String tenantId = row.tenantId();
        Long fileId = row.fileId();
        String channelCode = row.channelCode();
        String externalRequestId = row.externalRequestId();
        boolean receiptPollIdentityIsIncomplete =
                fileId == null || !EmptyValues.hasText(channelCode) || !EmptyValues.hasText(externalRequestId);
        if (receiptPollIdentityIsIncomplete) {
            deferReceiptPoll(row, claimToken);
            return;
        }
        Map<String, Object> channelRow = fileDispatchRepository.loadChannel(tenantId, channelCode);
        if (channelRow.isEmpty()) {
            deferReceiptPoll(row, claimToken);
            return;
        }
        Map<String, Object> channel = ChannelConfigMerge.merge(channelRow, objectMapper);
        Object pollUrlValue = channel.get("receipt_poll_url");
        String pollUrl = pollUrlValue == null ? null : String.valueOf(pollUrlValue);
        if (!EmptyValues.hasText(pollUrl)) {
            deferReceiptPoll(row, claimToken);
            return;
        }
        String sep = pollUrl.contains("?") ? "&" : "?";
        String url =
                pollUrl + sep + "externalRequestId=" + URLEncoder.encode(externalRequestId, StandardCharsets.UTF_8);
        Request request = new Request.Builder().url(url).get().build();
        if (!securityProperties.isBypassMode()) {
            DnsResolveGuard.resolveAllAndValidate(request.url().host());
        }
        try (Response response = httpClient.newCall(request).execute()) {
            boolean responseIsUnsuccessfulOrBodyless = !response.isSuccessful() || response.body() == null;
            if (responseIsUnsuccessfulOrBodyless) {
                // P2:之前静默吞,排障时只能看到 metric 计数无原因。补 warn + 失败计数,
                // 上游 404/5xx 立即能在 dashboard 关联到失败率上扬。
                log.warn(
                        "receipt poll got non-2xx: status={}, externalRequestId={}, channelCode={}",
                        response.code(),
                        externalRequestId,
                        channelCode);
                pollFailures.incrementAndGet();
                deferReceiptPoll(row, claimToken);
                return;
            }
            JsonNode root = readReceiptBody(response, externalRequestId);
            if (!isAcknowledged(root)) {
                deferReceiptPoll(row, claimToken);
                return;
            }
            recordAcknowledgement(root, row, claimToken);
        }
    }

    private JsonNode readReceiptBody(Response response, String externalRequestId) throws IOException {
        // L-4：之前 response.body().string() 把整个响应一次性读进堆内存，异常响应体（如
        // 上游误返回大量调试信息）可能耗尽 JVM 内存。改流式读取 + maxReceiptBodyBytes 硬上限
        try (InputStream bodyStream = response.body().byteStream()) {
            byte[] limited = bodyStream.readNBytes(MAX_RECEIPT_BODY_BYTES);
            if (limited.length == MAX_RECEIPT_BODY_BYTES && bodyStream.read() != -1) {
                log.warn(
                        "receipt poll response body exceeds {} bytes — truncating: externalRequestId={}",
                        MAX_RECEIPT_BODY_BYTES,
                        externalRequestId);
            }
            return objectMapper.readTree(limited);
        }
    }

    private void recordAcknowledgement(JsonNode root, PendingReceiptPollRow row, String claimToken) {
        String tenantId = row.tenantId();
        Long fileId = row.fileId();
        String channelCode = row.channelCode();
        String externalRequestId = row.externalRequestId();
        String receiptCode = root.path(DispatchRuntimeKeys.RECEIPT_CODE).asText(null);
        if (!EmptyValues.hasText(receiptCode)) {
            receiptCode = externalRequestId;
        }
        final String acknowledgedReceiptCode = receiptCode;
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put(DispatchRuntimeKeys.CHANNEL_CODE, channelCode);
        meta.put(DispatchRuntimeKeys.EXTERNAL_REQUEST_ID, externalRequestId);
        meta.put(DispatchRuntimeKeys.RECEIPT_CODE, acknowledgedReceiptCode);
        // ACK 与文件状态同一事务：文件更新失败会回滚 ACK，下一轮仍可领取并重试。
        int[] acknowledged = {0};
        pollTransaction.executeWithoutResult(status -> {
            FileDispatchReceiptPollAckParam update = FileDispatchReceiptPollAckParam.builder()
                    .tenantId(tenantId)
                    .fileId(fileId)
                    .channelCode(channelCode)
                    .externalRequestId(externalRequestId)
                    .dispatchAttempt(row.dispatchAttempt())
                    .claimToken(claimToken)
                    .receiptCode(acknowledgedReceiptCode)
                    .dispatchStatus(FileDispatchStatus.ACKED.name())
                    .receiptStatus(FileReceiptStatus.SUCCESS.name())
                    .build();
            int updated = fileDispatchRepository.markReceiptPollAcked(update);
            if (updated > 0) {
                fileRecords.updateFileStatus(fileId, FileStatus.DISPATCHED.code(), meta);
                acknowledged[0] = updated;
            }
        });
        int n = acknowledged[0];
        if (n > 0) {
            pollSuccesses.incrementAndGet();
            fileDispatchRepository.recordAcknowledgedReceipt();
            log.info(
                    "dispatch receipt acknowledged: tenantId={}, fileId={}, channelCode={}, receiptCode={}",
                    tenantId,
                    fileId,
                    channelCode,
                    receiptCode);
        } else {
            log.warn(
                    "dispatch receipt ack skipped by claim or state conflict: tenantId={}, fileId={},"
                            + " channelCode={}, receiptCode={}",
                    tenantId,
                    fileId,
                    channelCode,
                    receiptCode);
        }
    }

    private static boolean isAcknowledged(JsonNode root) {
        if (root.path("acknowledged").asBoolean(false)) {
            return true;
        }
        String responseStatus = root.path("status").asText();
        if ("ACKED".equalsIgnoreCase(responseStatus)) {
            return true;
        }
        String receiptStatus = root.path("receipt_status").asText();
        String successReceiptStatus = FileReceiptStatus.SUCCESS.code();
        return successReceiptStatus.equalsIgnoreCase(receiptStatus);
    }
}
