package io.github.pinpols.batch.sdk.dispatcher;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.sdk.client.BatchPlatformClientConfig;
import io.github.pinpols.batch.sdk.internal.ExceptionLogSummary;
import io.github.pinpols.batch.sdk.internal.PlatformHttpClient;
import io.github.pinpols.batch.sdk.internal.PlatformHttpException;
import io.github.pinpols.batch.sdk.internal.ThrottledLogger;

/**
 * SDK 控制面调用的重试与故障分类协作者。
 *
 * <p>CLAIM 和 REPORT 都面对同一类平台瞬时故障，但它们的结果不能混为一谈：CLAIM 的 409 表示任务已被其他 worker
 * 占有，REPORT 的 409 则交回调用方按已处理语义记录。这里集中维护 5xx/传输错误的有界退避、鉴权失败熔断和连续
 * 4xx 契约错误计数，避免 {@link TaskDispatcher} 的任务执行流程夹杂 HTTP 治理细节。
 */
@Slf4j
final class TaskDispatcherRetryCoordinator {

    private final BatchPlatformClientConfig config;
    private final PlatformHttpClient httpClient;
    private final ThrottledLogger throttledLog;
    private final AtomicBoolean fatal = new AtomicBoolean(false);
    private final AtomicInteger consecutiveClientErrors = new AtomicInteger(0);

    TaskDispatcherRetryCoordinator(
            BatchPlatformClientConfig config, PlatformHttpClient httpClient, ThrottledLogger throttledLog) {
        this.config = config;
        this.httpClient = httpClient;
        this.throttledLog = throttledLog;
    }

    boolean isFatal() {
        return fatal.get();
    }

    int consecutiveClientErrors() {
        return consecutiveClientErrors.get();
    }

    void resetClientErrorStreak() {
        consecutiveClientErrors.set(0);
    }

    /** CLAIM 遇到平台瞬时错误时有限重试；鉴权错误和已被竞争者占有的任务直接结束。 */
    ClaimResult claimWithRetry(TaskDispatchMessage message, String idempotencyKey, Map<String, Object> body) {
        RetryPolicy retry = loadRetryPolicy();
        for (int attempt = 0; ; attempt++) {
            Optional<ClaimResult> outcome = claimOnce(message, idempotencyKey, body, retry, attempt);
            if (outcome.isPresent()) {
                return outcome.get();
            }
        }
    }

    private Optional<ClaimResult> claimOnce(
            TaskDispatchMessage message,
            String idempotencyKey,
            Map<String, Object> body,
            RetryPolicy retry,
            int attempt) {
        try {
            PlatformHttpClient.TaskClaimResponse response = httpClient.claim(message.taskId(), idempotencyKey, body);
            resetClientErrorStreak();
            PlatformHttpClient.TaskClaimResponse claimResponse =
                    response == null ? new PlatformHttpClient.TaskClaimResponse(null) : response;
            ClaimResult granted = new ClaimResult(true, true, claimResponse);
            return Optional.of(granted);
        } catch (PlatformHttpException httpEx) {
            return handleClaimHttpFailure(message, httpEx, retry, attempt);
        } catch (IOException ioEx) {
            if (!retryClaimTransportFailure(message, ioEx, retry, attempt)) {
                return Optional.of(ClaimResult.notClaimed());
            }
            return Optional.empty();
        }
    }

    private Optional<ClaimResult> handleClaimHttpFailure(
            TaskDispatchMessage message, PlatformHttpException httpEx, RetryPolicy retry, int attempt) {
        if (httpEx.isAuthError()) {
            markFatal(
                    "CLAIM auth failed (HTTP {}) for taskId={}, marking dispatcher FATAL — "
                            + "check apiKey / tenant ACL; SDK will reject subsequent dispatches",
                    httpEx.statusCode(),
                    message.taskId());
            return Optional.of(ClaimResult.notClaimed());
        }
        if (httpEx.isConflict()) {
            log.info("CLAIM 409 for taskId={} (taken by peer), skipping", message.taskId());
            return Optional.of(ClaimResult.alreadyHandled());
        }
        if (httpEx.statusCode() == 404) {
            // 历史派单的任务可能已终态或清理，正常不可领取不应累计为客户端协议故障。
            log.debug("CLAIM 404 for taskId={} (no longer claimable), skipping", message.taskId());
            return Optional.of(ClaimResult.alreadyHandled());
        }
        if (httpEx.isServerError()) {
            if (attempt >= retry.maxRetries()) {
                throttledLog.warn(
                        "claim_5xx_exhausted",
                        "CLAIM 5xx (HTTP {}) for taskId={} exhausted {} retries, giving up "
                                + "(message remains uncommitted for retry)",
                        httpEx.statusCode(),
                        message.taskId(),
                        retry.maxRetries());
                return Optional.of(ClaimResult.notClaimed());
            }
            long delayMs = backoffWithJitter(retry.baseDelayMs(), attempt);
            log.info(
                    "CLAIM 5xx (HTTP {}) for taskId={} attempt={} retry in {}ms",
                    httpEx.statusCode(),
                    message.taskId(),
                    attempt + 1,
                    delayMs);
            if (!sleepInterruptible(delayMs)) {
                return Optional.of(ClaimResult.notClaimed());
            }
            return Optional.empty();
        }
        throttledLog.warn(
                "claim_client_error_" + httpEx.statusCode(),
                "CLAIM client error (HTTP {}) for taskId={}, giving up: {}",
                httpEx.statusCode(),
                message.taskId(),
                ExceptionLogSummary.of(httpEx));
        recordClientError(httpEx.statusCode(), message.taskId(), "CLAIM");
        return Optional.of(ClaimResult.notClaimed());
    }

    private boolean retryClaimTransportFailure(
            TaskDispatchMessage message, IOException ioEx, RetryPolicy retry, int attempt) {
        if (attempt >= retry.maxRetries()) {
            throttledLog.warn(
                    "claim_transport_exhausted",
                    "CLAIM transport error for taskId={} exhausted {} retries, giving up: {}",
                    message.taskId(),
                    retry.maxRetries(),
                    ExceptionLogSummary.of(ioEx));
            return false;
        }
        long delayMs = backoffWithJitter(retry.baseDelayMs(), attempt);
        log.info(
                "CLAIM transport error for taskId={} attempt={} retry in {}ms: {}",
                message.taskId(),
                attempt + 1,
                delayMs,
                ExceptionLogSummary.of(ioEx));
        return sleepInterruptible(delayMs);
    }

    void reportWithRetry(Long taskId, String idempotencyKey, Map<String, Object> body) throws IOException {
        RetryPolicy retry = loadRetryPolicy();
        for (int attempt = 0; ; attempt++) {
            if (reportOnce(taskId, idempotencyKey, body, retry, attempt)) {
                return;
            }
        }
    }

    private boolean reportOnce(
            Long taskId, String idempotencyKey, Map<String, Object> body, RetryPolicy retry, int attempt)
            throws IOException {
        try {
            httpClient.report(taskId, idempotencyKey, body);
            return true;
        } catch (PlatformHttpException httpEx) {
            retryReportHttpFailure(taskId, httpEx, retry, attempt);
        } catch (IOException ioEx) {
            retryReportTransportFailure(taskId, ioEx, retry, attempt);
        }
        return false;
    }

    private void retryReportHttpFailure(Long taskId, PlatformHttpException httpEx, RetryPolicy retry, int attempt)
            throws IOException {
        if (httpEx.isAuthError()) {
            markFatal(
                    "REPORT auth failed (HTTP {}) for taskId={}, marking dispatcher FATAL — "
                            + "check apiKey / tenant ACL; SDK will reject subsequent dispatches",
                    httpEx.statusCode(),
                    taskId);
            throw httpEx;
        }
        if (!httpEx.isServerError()) {
            throw httpEx;
        }
        if (attempt >= retry.maxRetries()) {
            throttledLog.warn(
                    "report_5xx_exhausted",
                    "REPORT 5xx (HTTP {}) for taskId={} exhausted {} retries, giving up "
                            + "(orchestrator will reclaim on lease timeout)",
                    httpEx.statusCode(),
                    taskId,
                    retry.maxRetries());
            throw httpEx;
        }
        long delayMs = backoffWithJitter(retry.baseDelayMs(), attempt);
        log.info(
                "REPORT 5xx (HTTP {}) for taskId={} attempt={} retry in {}ms",
                httpEx.statusCode(),
                taskId,
                attempt + 1,
                delayMs);
        if (!sleepInterruptible(delayMs)) {
            throw new IOException("report retry interrupted for taskId=" + taskId);
        }
    }

    private void retryReportTransportFailure(Long taskId, IOException ioEx, RetryPolicy retry, int attempt)
            throws IOException {
        if (attempt >= retry.maxRetries()) {
            throttledLog.warn(
                    "report_transport_exhausted",
                    "REPORT transport error for taskId={} exhausted {} retries, giving up: {}",
                    taskId,
                    retry.maxRetries(),
                    ExceptionLogSummary.of(ioEx));
            throw ioEx;
        }
        long delayMs = backoffWithJitter(retry.baseDelayMs(), attempt);
        log.info(
                "REPORT transport error for taskId={} attempt={} retry in {}ms: {}",
                taskId,
                attempt + 1,
                delayMs,
                ExceptionLogSummary.of(ioEx));
        if (!sleepInterruptible(delayMs)) {
            throw new IOException("report retry interrupted for taskId=" + taskId, ioEx);
        }
    }

    private RetryPolicy loadRetryPolicy() {
        int maxRetries = Math.max(0, config.getClaimMax5xxRetries());
        Duration configuredBaseDelay = config.getClaimRetryBaseDelay();
        long configuredBaseDelayMillis = configuredBaseDelay.toMillis();
        long baseDelayMs = Math.max(0L, configuredBaseDelayMillis);
        return new RetryPolicy(maxRetries, baseDelayMs);
    }

    private record RetryPolicy(int maxRetries, long baseDelayMs) {}

    /** Error 原样向调用线程传播，SDK 健康状态同时失败，阻止线程池重建后继续接收新派发。 */
    void markExecutionFatal(Error executionError) {
        String errorType = executionError.getClass().getSimpleName();
        markFatal("SDK execution ended with {}; dispatcher is FATAL until restart", errorType);
    }

    void recordClientError(int statusCode, long taskId, String operation) {
        int threshold = config.getClientErrorFailFastThreshold();
        int count = consecutiveClientErrors.incrementAndGet();
        boolean enteredFatalState = threshold > 0 && count >= threshold && fatal.compareAndSet(false, true);
        if (enteredFatalState) {
            log.error(
                    "{} client error (HTTP {}) for taskId={} reached {} consecutive 4xx — marking dispatcher"
                            + " FATAL; likely SDK/contract mismatch, SDK will reject subsequent dispatches and"
                            + " report unhealthy for K8s restart",
                    operation,
                    statusCode,
                    taskId,
                    count);
        }
    }

    /** 指数退避并加入 0～10% jitter，避免多个 worker 在同一时间再次撞击控制面。 */
    static long backoffWithJitter(long baseDelayMs, int attempt) {
        if (baseDelayMs <= 0L) {
            return 0L;
        }
        long safeAttempt = Math.min(attempt, 30);
        long exponentialMs = baseDelayMs << safeAttempt;
        long jitterCeilExclusive = Math.max(1L, exponentialMs / 10L);
        long jitterMs = ThreadLocalRandom.current().nextLong(0L, jitterCeilExclusive);
        return exponentialMs + jitterMs;
    }

    private void markFatal(String message, Object... args) {
        fatal.set(true);
        log.error(message, args);
    }

    private static boolean sleepInterruptible(long millis) {
        if (millis <= 0L) {
            return true;
        }
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    record ClaimResult(boolean claimed, boolean commitSafe, PlatformHttpClient.TaskClaimResponse response) {
        static ClaimResult notClaimed() {
            return new ClaimResult(false, false, new PlatformHttpClient.TaskClaimResponse(null));
        }

        static ClaimResult alreadyHandled() {
            return new ClaimResult(false, true, new PlatformHttpClient.TaskClaimResponse(null));
        }
    }
}
