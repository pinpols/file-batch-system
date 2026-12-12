package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.pinpols.batch.console.config.ConsoleAiProperties;

/**
 * 受控诊断排序外发门控（AI-REL-02）。
 *
 * <p>依次执行开关守卫、熔断器窗口判断与非阻塞并发槽位抢占：
 *
 * <ol>
 *   <li>{@code rankingEnabled=false} 时直接拒绝并返回 {@link #REASON_MODEL_RANKING_DISABLED}；
 *   <li>熔断器处于打开窗口（{@code now < openUntil}）时直接拒绝并返回 {@link #REASON_CIRCUIT_OPEN}；
 *   <li>并发信号量饱和时立即失败返回 {@link #REASON_CONCURRENCY_LIMITED}，绝不阻塞请求线程；
 *   <li>许可对象的 {@link OutboundPermit#close()} 保证幂等释放并发槽位，成功/失败回调联动更新连续失败计数与熔断窗口。
 * </ol>
 */
public final class ControlledDiagnosisOutboundGate implements DiagnosisOutboundGate {

    public static final String REASON_MODEL_RANKING_DISABLED =
            FailClosedDiagnosisOutboundGate.REASON_MODEL_RANKING_DISABLED;
    public static final String REASON_CIRCUIT_OPEN = "RANKING_CIRCUIT_OPEN";
    public static final String REASON_CONCURRENCY_LIMITED = "RANKING_CONCURRENCY_LIMITED";

    private final ConsoleAiProperties.Diagnosis diagnosisProperties;
    private final Clock clock;
    private final Semaphore concurrencySemaphore;
    private final int circuitBreakerFailureThreshold;
    private final Duration circuitBreakerOpenDuration;
    private final Object circuitLock = new Object();

    private int consecutiveFailures;
    private Instant openUntil;

    public ControlledDiagnosisOutboundGate(ConsoleAiProperties.Diagnosis diagnosisProperties, Clock clock) {
        this.diagnosisProperties = Objects.requireNonNull(diagnosisProperties, "diagnosisProperties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        int maxConcurrent = diagnosisProperties.getMaxConcurrentRankings();
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("maxConcurrentRankings must be at least 1");
        }
        int failureThreshold = diagnosisProperties.getCircuitBreakerFailureThreshold();
        if (failureThreshold < 1) {
            throw new IllegalArgumentException("circuitBreakerFailureThreshold must be at least 1");
        }
        Duration openDuration = diagnosisProperties.getCircuitBreakerOpenDuration();
        if (openDuration == null || openDuration.isNegative() || openDuration.isZero()) {
            throw new IllegalArgumentException("circuitBreakerOpenDuration must be positive");
        }
        this.concurrencySemaphore = new Semaphore(maxConcurrent);
        this.circuitBreakerFailureThreshold = failureThreshold;
        this.circuitBreakerOpenDuration = openDuration;
    }

    @Override
    public OutboundGateDecision acquire(DiagnosisRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        if (!diagnosisProperties.isRankingEnabled()) {
            return OutboundGateDecision.deny(REASON_MODEL_RANKING_DISABLED);
        }
        Instant now = Instant.now(clock);
        if (isCircuitOpen(now)) {
            return OutboundGateDecision.deny(REASON_CIRCUIT_OPEN);
        }
        if (!concurrencySemaphore.tryAcquire()) {
            return OutboundGateDecision.deny(REASON_CONCURRENCY_LIMITED);
        }
        return OutboundGateDecision.allow(new ControlledOutboundPermit());
    }

    /** 记录一次模型排序成功：重置连续失败计数并关闭熔断窗口。 */
    public void recordSuccess() {
        synchronized (circuitLock) {
            consecutiveFailures = 0;
            openUntil = null;
        }
    }

    /** 记录一次模型排序失败：累计连续失败次数，达到阈值时按冷却时长打开熔断器。 */
    public void recordFailure() {
        synchronized (circuitLock) {
            consecutiveFailures++;
            if (consecutiveFailures >= circuitBreakerFailureThreshold) {
                Instant now = Instant.now(clock);
                openUntil = now.plus(circuitBreakerOpenDuration);
            }
        }
    }

    private boolean isCircuitOpen(Instant now) {
        synchronized (circuitLock) {
            return openUntil != null && now.isBefore(openUntil);
        }
    }

    private final class ControlledOutboundPermit implements OutboundPermit {

        private final AtomicBoolean released = new AtomicBoolean(false);
        private final AtomicBoolean outcomeRecorded = new AtomicBoolean(false);

        @Override
        public void recordSuccess() {
            if (outcomeRecorded.compareAndSet(false, true)) {
                ControlledDiagnosisOutboundGate.this.recordSuccess();
            }
        }

        @Override
        public void recordFailure() {
            if (outcomeRecorded.compareAndSet(false, true)) {
                ControlledDiagnosisOutboundGate.this.recordFailure();
            }
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                concurrencySemaphore.release();
            }
        }
    }
}
