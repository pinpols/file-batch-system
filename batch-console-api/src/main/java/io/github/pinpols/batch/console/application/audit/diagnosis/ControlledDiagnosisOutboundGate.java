package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;

/**
 * 受控诊断排序外发门控（AI-REL-02 / AI-SEC-01）。
 *
 * <p>依次执行全局 AI 开关、AI 角色/用户授权、排序开关、熔断器窗口判断、非阻塞并发槽位抢占与租户预算预留：
 *
 * <ol>
 *   <li>全局 {@code batch.console.ai.enabled=false} 时拒绝并返回 {@link #REASON_AI_DISABLED}；
 *   <li>主体不具备 {@code AI_ASSISTANT_USE} 授权时拒绝并返回 {@link #REASON_AI_ACCESS_DENIED}；
 *   <li>{@code rankingEnabled=false} 时拒绝并返回 {@link #REASON_MODEL_RANKING_DISABLED}；
 *   <li>熔断器处于打开窗口（{@code now < openUntil}）时拒绝并返回 {@link #REASON_CIRCUIT_OPEN}；
 *   <li>并发信号量饱和时立即失败返回 {@link #REASON_CONCURRENCY_LIMITED}，绝不阻塞请求线程；
 *   <li>租户月度预算超限或预算服务异常时拒绝，并保证所有未移交所有权的路径均释放并发槽位；
 *   <li>许可对象的 {@link OutboundPermit#close()} 保证幂等执行预算结算（未调用释放 / 有 usage 实测结算 / 无 usage 保守结算）并归还并发槽位。
 * </ol>
 */
@Slf4j
public final class ControlledDiagnosisOutboundGate implements DiagnosisOutboundGate {

    public static final String REASON_AI_DISABLED = "AI_ASSISTANT_DISABLED";
    public static final String REASON_AI_ACCESS_DENIED = "AI_ASSISTANT_ACCESS_NOT_GRANTED";
    public static final String REASON_MODEL_RANKING_DISABLED =
            FailClosedDiagnosisOutboundGate.REASON_MODEL_RANKING_DISABLED;
    public static final String REASON_CIRCUIT_OPEN = "RANKING_CIRCUIT_OPEN";
    public static final String REASON_CONCURRENCY_LIMITED = "RANKING_CONCURRENCY_LIMITED";
    public static final String REASON_BUDGET_EXCEEDED = "AI_MONTHLY_BUDGET_EXCEEDED";
    public static final String REASON_BUDGET_UNAVAILABLE = "AI_BUDGET_UNAVAILABLE";

    private final ConsoleAiProperties aiProperties;
    private final ConsoleAiProperties.Diagnosis diagnosisProperties;
    private final BiPredicate<String, Set<String>> aiAccessChecker;
    private final BudgetReservationPort budgetReservationPort;
    private final Clock clock;
    private final Consumer<PendingBudgetSettlement> settlementFailureHandler;
    private final Semaphore concurrencySemaphore;
    private final int circuitBreakerFailureThreshold;
    private final Duration circuitBreakerOpenDuration;
    private final Object circuitLock = new Object();

    private int consecutiveFailures;
    private Instant openUntil;

    /** 单测便捷构造器：仅检查诊断排序开关、熔断与并发（默认视全局 AI 已启用且身份已放行）。 */
    public ControlledDiagnosisOutboundGate(ConsoleAiProperties.Diagnosis diagnosisProperties, Clock clock) {
        this(
                defaultEnabledProperties(diagnosisProperties),
                (userId, roles) -> true,
                BudgetReservationPort.ALLOW_ALL,
                clock);
    }

    /** 兼容旧版 {@link BudgetGuard} 的构造器。 */
    public ControlledDiagnosisOutboundGate(
            ConsoleAiProperties aiProperties,
            ConsoleAiAuthorizationService authorizationService,
            BudgetGuard budgetGuard,
            Clock clock) {
        this(aiProperties, authorizationService, adaptLegacyBudgetGuard(budgetGuard), clock);
    }

    /** 完整生产构造器：强制叠加全局 AI 开关、{@link ConsoleAiAuthorizationService} 授权与支持完整结算生命周期的租户预算端口。 */
    public ControlledDiagnosisOutboundGate(
            ConsoleAiProperties aiProperties,
            ConsoleAiAuthorizationService authorizationService,
            BudgetReservationPort budgetReservationPort,
            Clock clock) {
        this(aiProperties, authorizationService, budgetReservationPort, clock, (Consumer<PendingBudgetSettlement>)
                null);
    }

    public ControlledDiagnosisOutboundGate(
            ConsoleAiProperties aiProperties,
            ConsoleAiAuthorizationService authorizationService,
            BudgetReservationPort budgetReservationPort,
            Clock clock,
            Runnable settlementFailureCallback) {
        this(
                aiProperties,
                authorizationService,
                budgetReservationPort,
                clock,
                settlementFailureCallback == null ? null : pending -> settlementFailureCallback.run());
    }

    public ControlledDiagnosisOutboundGate(
            ConsoleAiProperties aiProperties,
            ConsoleAiAuthorizationService authorizationService,
            BudgetReservationPort budgetReservationPort,
            Clock clock,
            Consumer<PendingBudgetSettlement> settlementFailureHandler) {
        this(
                aiProperties,
                authorizationService == null
                        ? (userId, roles) -> false
                        : (userId, roles) -> authorizationService
                                .resolveCapabilities(userId, roles)
                                .contains(ConsoleAiAuthorizationService.AI_ASSISTANT_USE),
                budgetReservationPort,
                clock,
                settlementFailureHandler);
    }

    public ControlledDiagnosisOutboundGate(
            ConsoleAiProperties aiProperties,
            BiPredicate<String, Set<String>> aiAccessChecker,
            BudgetReservationPort budgetReservationPort,
            Clock clock) {
        this(aiProperties, aiAccessChecker, budgetReservationPort, clock, (Consumer<PendingBudgetSettlement>) null);
    }

    public ControlledDiagnosisOutboundGate(
            ConsoleAiProperties aiProperties,
            BiPredicate<String, Set<String>> aiAccessChecker,
            BudgetReservationPort budgetReservationPort,
            Clock clock,
            Consumer<PendingBudgetSettlement> settlementFailureHandler) {
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties must not be null");
        this.diagnosisProperties =
                Objects.requireNonNull(aiProperties.getDiagnosis(), "diagnosisProperties must not be null");
        this.aiAccessChecker = Objects.requireNonNull(aiAccessChecker, "aiAccessChecker must not be null");
        this.budgetReservationPort =
                budgetReservationPort == null ? BudgetReservationPort.ALLOW_ALL : budgetReservationPort;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.settlementFailureHandler = settlementFailureHandler == null ? pending -> {} : settlementFailureHandler;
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
        return acquire(request, "");
    }

    @Override
    public OutboundGateDecision acquire(DiagnosisRequest request, String estimatedPromptPayload) {
        Objects.requireNonNull(request, "request must not be null");
        if (!aiProperties.isEnabled()) {
            return OutboundGateDecision.deny(REASON_AI_DISABLED);
        }
        if (!diagnosisProperties.isRankingEnabled()) {
            return OutboundGateDecision.deny(REASON_MODEL_RANKING_DISABLED);
        }
        if (!aiAccessChecker.test(request.actorUserId(), request.actorRoles())) {
            return OutboundGateDecision.deny(REASON_AI_ACCESS_DENIED);
        }
        Instant now = Instant.now(clock);
        if (isCircuitOpen(now)) {
            return OutboundGateDecision.deny(REASON_CIRCUIT_OPEN);
        }
        if (!concurrencySemaphore.tryAcquire()) {
            return OutboundGateDecision.deny(REASON_CONCURRENCY_LIMITED);
        }
        boolean permitTransferred = false;
        try {
            Optional<BudgetSettlement> budgetHold =
                    budgetReservationPort.tryReserve(request.tenantId(), estimatedPromptPayload);
            if (budgetHold == null
                    || budgetHold.isEmpty()) { // empty-check: allow - Optional absence indicates budget rejected
                return OutboundGateDecision.deny(REASON_BUDGET_EXCEEDED);
            }
            BudgetSettlement settlement = budgetHold.get();
            String settlementId = UUID.randomUUID().toString();
            ControlledOutboundPermit permit =
                    new ControlledOutboundPermit(settlementId, request.tenantId(), request.actorUserId(), settlement);
            permitTransferred = true;
            return OutboundGateDecision.allow(permit);
        } catch (RuntimeException ex) {
            return OutboundGateDecision.deny(REASON_BUDGET_UNAVAILABLE);
        } finally {
            if (!permitTransferred) {
                concurrencySemaphore.release();
            }
        }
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

    private static ConsoleAiProperties defaultEnabledProperties(ConsoleAiProperties.Diagnosis diagnosisProperties) {
        Objects.requireNonNull(diagnosisProperties, "diagnosisProperties must not be null");
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setDiagnosis(diagnosisProperties);
        return properties;
    }

    private static BudgetReservationPort adaptLegacyBudgetGuard(BudgetGuard guard) {
        if (guard == null) {
            return BudgetReservationPort.ALLOW_ALL;
        }
        return (tenantId, estimatedPromptPayload) -> guard.tryReserve(tenantId)
                .map(releaseAction -> new BudgetSettlement() {
                    @Override
                    public void settleMeasured(String provider, int promptTokens, int completionTokens) {
                        releaseAction.run();
                    }

                    @Override
                    public void settleReserved() {
                        releaseAction.run();
                    }

                    @Override
                    public void release() {
                        releaseAction.run();
                    }
                });
    }

    /** 兼容旧版简单预算预留守卫。 */
    @FunctionalInterface
    public interface BudgetGuard {
        BudgetGuard ALLOW_ALL = tenantId -> Optional.of(() -> {});

        Optional<Runnable> tryReserve(String tenantId);
    }

    /** 支持真实输入规模估算与完整结算生命周期的租户月度预算端口。 */
    @FunctionalInterface
    public interface BudgetReservationPort {
        BudgetReservationPort ALLOW_ALL = (tenantId, estimatedPromptPayload) -> Optional.of(BudgetSettlement.NOOP);

        /** 根据租户与实际待外发投影负载原子预留预算；返回空表示预算不足，抛异常由门控降级拒绝。 */
        Optional<BudgetSettlement> tryReserve(String tenantId, String estimatedPromptPayload);
    }

    /** 单次受控模型调用的预算结算句柄。 */
    public interface BudgetSettlement {
        BudgetSettlement NOOP = new BudgetSettlement() {
            @Override
            public void settleMeasured(String provider, int promptTokens, int completionTokens) {}

            @Override
            public void settleReserved() {}

            @Override
            public void release() {}
        };

        void settleMeasured(String provider, int promptTokens, int completionTokens);

        void settleReserved();

        void release();
    }

    /** 预算结算异常时生成的幂等待补偿记录（用于持久化待对账流水，防丢账与防重复扣费）。 */
    public record PendingBudgetSettlement(
            String settlementId,
            String tenantId,
            String actorUserId,
            String mode,
            String provider,
            Integer promptTokens,
            Integer completionTokens,
            String failureClass,
            Instant occurredAt) {}

    private record MeasuredUsageRecord(String provider, int promptTokens, int completionTokens) {}

    private final class ControlledOutboundPermit implements OutboundPermit {

        private final String settlementId;
        private final String tenantId;
        private final String actorUserId;
        private final BudgetSettlement budgetSettlement;
        private final AtomicBoolean released = new AtomicBoolean(false);
        private final AtomicBoolean outcomeRecorded = new AtomicBoolean(false);
        private volatile boolean modelInvoked;
        private volatile MeasuredUsageRecord measuredUsage;

        private ControlledOutboundPermit(
                String settlementId, String tenantId, String actorUserId, BudgetSettlement budgetSettlement) {
            this.settlementId = settlementId;
            this.tenantId = tenantId;
            this.actorUserId = actorUserId;
            this.budgetSettlement = Objects.requireNonNull(budgetSettlement, "budgetSettlement must not be null");
        }

        @Override
        public void markModelInvoked() {
            this.modelInvoked = true;
        }

        @Override
        public void recordSuccess() {
            this.modelInvoked = true;
            if (outcomeRecorded.compareAndSet(false, true)) {
                ControlledDiagnosisOutboundGate.this.recordSuccess();
            }
        }

        @Override
        public void recordSuccess(String provider, Integer promptTokens, Integer completionTokens) {
            this.modelInvoked = true;
            if (EmptyValues.hasText(provider) && promptTokens != null && completionTokens != null) {
                this.measuredUsage = new MeasuredUsageRecord(provider, promptTokens, completionTokens);
            }
            if (outcomeRecorded.compareAndSet(false, true)) {
                ControlledDiagnosisOutboundGate.this.recordSuccess();
            }
        }

        @Override
        public void recordFailure() {
            this.modelInvoked = true;
            if (outcomeRecorded.compareAndSet(false, true)) {
                ControlledDiagnosisOutboundGate.this.recordFailure();
            }
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                try {
                    settleBudget();
                } catch (RuntimeException ex) {
                    // 结算异常记日志、递增指标并投递幂等待补偿记录，绝不向外抛出破坏确定性事实卡降级返回。
                    log.warn(
                            "Diagnosis ranking budget settlement failed; settlementId={} marked for reconciliation",
                            settlementId,
                            ex);
                    PendingBudgetSettlement pending = buildPendingSettlement(ex);
                    try {
                        settlementFailureHandler.accept(pending);
                    } catch (RuntimeException handlerEx) {
                        log.warn(
                                "Failed to persist pending budget settlement settlementId={}", settlementId, handlerEx);
                    }
                } finally {
                    concurrencySemaphore.release();
                }
            }
        }

        private PendingBudgetSettlement buildPendingSettlement(RuntimeException ex) {
            MeasuredUsageRecord usage = this.measuredUsage;
            String mode = usage != null ? "MEASURED" : (modelInvoked ? "RESERVED" : "RELEASE");
            return new PendingBudgetSettlement(
                    settlementId,
                    tenantId,
                    actorUserId,
                    mode,
                    usage == null ? null : usage.provider(),
                    usage == null ? null : usage.promptTokens(),
                    usage == null ? null : usage.completionTokens(),
                    ex.getClass().getSimpleName(),
                    Instant.now(clock));
        }

        private void settleBudget() {
            MeasuredUsageRecord usage = this.measuredUsage;
            if (usage != null) {
                budgetSettlement.settleMeasured(usage.provider(), usage.promptTokens(), usage.completionTokens());
                return;
            }
            if (modelInvoked) {
                budgetSettlement.settleReserved();
                return;
            }
            budgetSettlement.release();
        }
    }
}
