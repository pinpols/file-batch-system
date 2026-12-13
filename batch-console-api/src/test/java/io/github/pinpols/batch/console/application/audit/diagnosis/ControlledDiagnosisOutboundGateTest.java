package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;

@DisplayName("受控诊断排序外发门控测试: 开关关闭、并发限流、幂等释放与熔断冷却恢复")
class ControlledDiagnosisOutboundGateTest {

    private static final Instant BASE_TIME = Instant.parse("2026-12-12T10:00:00Z");

    @Test
    @DisplayName("排序开关关闭时拒绝外发并返回 MODEL_RANKING_DISABLED")
    void shouldDenyWhenRankingDisabled() {
        ConsoleAiProperties.Diagnosis diagnosis = new ConsoleAiProperties.Diagnosis();
        diagnosis.setRankingEnabled(false);
        MutableClock clock = new MutableClock(BASE_TIME);
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagnosis, clock);

        DiagnosisOutboundGate.OutboundGateDecision decision = gate.acquire(sampleRequest());

        assertThat(decision.permitted()).isFalse();
        assertThat(decision.reasonCode()).isEqualTo(ControlledDiagnosisOutboundGate.REASON_MODEL_RANKING_DISABLED);
        assertThat(decision.permit()).isSameAs(DiagnosisOutboundGate.OutboundPermit.NOOP);
    }

    @Test
    @DisplayName("并发槽位饱和时立即拒绝, 许可幂等关闭后恢复对应槽位")
    void shouldDenyImmediatelyWhenConcurrencySaturatedAndRecoverAfterIdempotentClose() {
        ConsoleAiProperties.Diagnosis diagnosis = enabledDiagnosis(2, 3, Duration.ofSeconds(60));
        MutableClock clock = new MutableClock(BASE_TIME);
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagnosis, clock);

        DiagnosisOutboundGate.OutboundGateDecision first = gate.acquire(sampleRequest());
        DiagnosisOutboundGate.OutboundGateDecision second = gate.acquire(sampleRequest());
        DiagnosisOutboundGate.OutboundGateDecision third = gate.acquire(sampleRequest());

        assertThat(first.permitted()).isTrue();
        assertThat(second.permitted()).isTrue();
        assertThat(third.permitted()).isFalse();
        assertThat(third.reasonCode()).isEqualTo(ControlledDiagnosisOutboundGate.REASON_CONCURRENCY_LIMITED);

        // 连续关闭两次仅释放 1 个信号量槽位，确保不会超额释放
        first.permit().close();
        first.permit().close();

        DiagnosisOutboundGate.OutboundGateDecision recovered = gate.acquire(sampleRequest());
        DiagnosisOutboundGate.OutboundGateDecision saturatedAgain = gate.acquire(sampleRequest());

        assertThat(recovered.permitted()).isTrue();
        assertThat(saturatedAgain.permitted()).isFalse();
        assertThat(saturatedAgain.reasonCode()).isEqualTo(ControlledDiagnosisOutboundGate.REASON_CONCURRENCY_LIMITED);

        second.permit().close();
        recovered.permit().close();
    }

    @Test
    @DisplayName("连续失败达到阈值后打开熔断器, 冷却期满放行半开探针并在成功后重置计数")
    void shouldOpenCircuitAfterConsecutiveFailuresAndResetAfterHalfOpenSuccess() {
        ConsoleAiProperties.Diagnosis diagnosis = enabledDiagnosis(2, 3, Duration.ofSeconds(60));
        MutableClock clock = new MutableClock(BASE_TIME);
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagnosis, clock);

        for (int index = 0; index < 3; index++) {
            DiagnosisOutboundGate.OutboundGateDecision decision = gate.acquire(sampleRequest());
            assertThat(decision.permitted()).isTrue();
            try (DiagnosisOutboundGate.OutboundPermit permit = decision.permit()) {
                permit.recordFailure();
            }
        }

        DiagnosisOutboundGate.OutboundGateDecision blockedImmediately = gate.acquire(sampleRequest());
        assertThat(blockedImmediately.permitted()).isFalse();
        assertThat(blockedImmediately.reasonCode()).isEqualTo(ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN);

        clock.advance(Duration.ofSeconds(59));
        DiagnosisOutboundGate.OutboundGateDecision stillBlocked = gate.acquire(sampleRequest());
        assertThat(stillBlocked.permitted()).isFalse();
        assertThat(stillBlocked.reasonCode()).isEqualTo(ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN);

        clock.advance(Duration.ofSeconds(1));
        DiagnosisOutboundGate.OutboundGateDecision halfOpenProbe = gate.acquire(sampleRequest());
        assertThat(halfOpenProbe.permitted()).isTrue();
        try (DiagnosisOutboundGate.OutboundPermit permit = halfOpenProbe.permit()) {
            permit.recordSuccess();
        }

        // 成功重置后，单次失败不会立即重新打开熔断器
        DiagnosisOutboundGate.OutboundGateDecision afterReset = gate.acquire(sampleRequest());
        assertThat(afterReset.permitted()).isTrue();
        try (DiagnosisOutboundGate.OutboundPermit permit = afterReset.permit()) {
            permit.recordFailure();
        }

        DiagnosisOutboundGate.OutboundGateDecision stillOpenForBusiness = gate.acquire(sampleRequest());
        assertThat(stillOpenForBusiness.permitted()).isTrue();
        stillOpenForBusiness.permit().close();
    }

    @Test
    @DisplayName("冷却期满后半开探针再次失败时立即重新打开熔断器")
    void shouldReopenCircuitImmediatelyWhenHalfOpenProbeFails() {
        ConsoleAiProperties.Diagnosis diagnosis = enabledDiagnosis(2, 2, Duration.ofSeconds(30));
        MutableClock clock = new MutableClock(BASE_TIME);
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagnosis, clock);

        gate.recordFailure();
        gate.recordFailure();

        assertThat(gate.acquire(sampleRequest()).reasonCode())
                .isEqualTo(ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN);

        clock.advance(Duration.ofSeconds(30));
        DiagnosisOutboundGate.OutboundGateDecision probe = gate.acquire(sampleRequest());
        assertThat(probe.permitted()).isTrue();
        try (DiagnosisOutboundGate.OutboundPermit permit = probe.permit()) {
            permit.recordFailure();
        }

        DiagnosisOutboundGate.OutboundGateDecision reopened = gate.acquire(sampleRequest());
        assertThat(reopened.permitted()).isFalse();
        assertThat(reopened.reasonCode()).isEqualTo(ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN);
    }

    @Test
    @DisplayName("全局 AI 关闭、无 AI_ASSISTANT_USE 授权或租户预算不足时门控一律拒绝且不泄漏并发槽位")
    void shouldEnforceGlobalAiSwitchAuthorizationAndBudgetGuard() {
        ConsoleAiProperties disabledGlobal = new ConsoleAiProperties();
        disabledGlobal.setEnabled(false);
        disabledGlobal.getDiagnosis().setRankingEnabled(true);
        ControlledDiagnosisOutboundGate disabledGate = new ControlledDiagnosisOutboundGate(
                disabledGlobal,
                new ConsoleAiAuthorizationService(disabledGlobal),
                ControlledDiagnosisOutboundGate.BudgetGuard.ALLOW_ALL,
                Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        assertThat(disabledGate.acquire(sampleRequest()).reasonCode())
                .isEqualTo(ControlledDiagnosisOutboundGate.REASON_AI_DISABLED);

        ConsoleAiProperties enabledAi = new ConsoleAiProperties();
        enabledAi.setEnabled(true);
        enabledAi.setAllowedAuthorities(List.of("ROLE_ADMIN"));
        enabledAi.getDiagnosis().setRankingEnabled(true);
        enabledAi.getDiagnosis().setMaxConcurrentRankings(1);
        ControlledDiagnosisOutboundGate roleGate = new ControlledDiagnosisOutboundGate(
                enabledAi,
                new ConsoleAiAuthorizationService(enabledAi),
                ControlledDiagnosisOutboundGate.BudgetGuard.ALLOW_ALL,
                Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        DiagnosisRequest nonAiUserRequest = new DiagnosisRequest(
                "tenant-a",
                "user-basic",
                Set.of("ROLE_TENANT_USER"),
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                1001L,
                BASE_TIME);
        assertThat(roleGate.acquire(nonAiUserRequest).reasonCode())
                .isEqualTo(ControlledDiagnosisOutboundGate.REASON_AI_ACCESS_DENIED);

        ControlledDiagnosisOutboundGate budgetGate = new ControlledDiagnosisOutboundGate(
                enabledAi,
                new ConsoleAiAuthorizationService(enabledAi),
                tenantId -> Optional.empty(),
                Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        assertThat(budgetGate.acquire(sampleRequest()).reasonCode())
                .isEqualTo(ControlledDiagnosisOutboundGate.REASON_BUDGET_EXCEEDED);
        // 预算拒绝后再次尝试仍由预算拦截而非误报并发饱和
        assertThat(budgetGate.acquire(sampleRequest()).reasonCode())
                .isEqualTo(ControlledDiagnosisOutboundGate.REASON_BUDGET_EXCEEDED);
    }

    @Test
    @DisplayName("预算服务连续抛出运行时异常时拒绝外发且绝不丢失并发许可，恢复后立即可用")
    void shouldReleaseConcurrencyPermitWhenBudgetReservationThrowsRuntimeException() {
        ConsoleAiProperties enabledAi = new ConsoleAiProperties();
        enabledAi.setEnabled(true);
        enabledAi.setAllowedAuthorities(List.of("ROLE_ADMIN"));
        enabledAi.getDiagnosis().setRankingEnabled(true);
        enabledAi.getDiagnosis().setMaxConcurrentRankings(1);

        AtomicBoolean throwError = new AtomicBoolean(true);
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(
                enabledAi,
                new ConsoleAiAuthorizationService(enabledAi),
                (ControlledDiagnosisOutboundGate.BudgetReservationPort) (tenantId, payload) -> {
                    if (throwError.get()) {
                        throw new IllegalStateException("database connection lost");
                    }
                    return Optional.of(ControlledDiagnosisOutboundGate.BudgetSettlement.NOOP);
                },
                Clock.fixed(BASE_TIME, ZoneOffset.UTC));

        // 连续三次预算异常均应返回 AI_BUDGET_UNAVAILABLE，绝不退化为 RANKING_CONCURRENCY_LIMITED
        for (int attempt = 0; attempt < 3; attempt++) {
            DiagnosisOutboundGate.OutboundGateDecision denied = gate.acquire(sampleRequest(), "projection");
            assertThat(denied.permitted()).isFalse();
            assertThat(denied.reasonCode()).isEqualTo(ControlledDiagnosisOutboundGate.REASON_BUDGET_UNAVAILABLE);
        }

        // 预算服务恢复后，并发槽位依然完整可用
        throwError.set(false);
        DiagnosisOutboundGate.OutboundGateDecision recovered = gate.acquire(sampleRequest(), "projection");
        assertThat(recovered.permitted()).isTrue();
        recovered.permit().close();
    }

    @Test
    @DisplayName("预算结算生命周期: 未调用释放、有实测用量按实测结算、无用量或失败按预留保守结算并透传实际负载")
    void shouldEnforceFullBudgetSettlementLifecycleAndForwardPromptPayload() {
        ConsoleAiProperties enabledAi = new ConsoleAiProperties();
        enabledAi.setEnabled(true);
        enabledAi.setAllowedAuthorities(List.of("ROLE_ADMIN"));
        enabledAi.getDiagnosis().setRankingEnabled(true);
        enabledAi.getDiagnosis().setMaxConcurrentRankings(2);

        List<String> events = new ArrayList<>();
        List<String> capturedPayloads = new ArrayList<>();
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(
                enabledAi,
                new ConsoleAiAuthorizationService(enabledAi),
                (ControlledDiagnosisOutboundGate.BudgetReservationPort) (tenantId, payload) -> {
                    capturedPayloads.add(payload);
                    return Optional.of(new ControlledDiagnosisOutboundGate.BudgetSettlement() {
                        @Override
                        public void settleMeasured(String provider, int promptTokens, int completionTokens) {
                            events.add("MEASURED:" + provider + ":" + promptTokens + ":" + completionTokens);
                        }

                        @Override
                        public void settleReserved() {
                            events.add("RESERVED");
                        }

                        @Override
                        public void release() {
                            events.add("RELEASE");
                        }
                    });
                },
                Clock.fixed(BASE_TIME, ZoneOffset.UTC));

        // 1. 未触发模型调用直接关闭 -> release
        try (DiagnosisOutboundGate.OutboundPermit permit =
                gate.acquire(sampleRequest(), "payload-uninvoked").permit()) {
            assertThat(permit).isNotNull();
        }

        // 2. 已触发模型调用并返回实测 usage -> settleMeasured
        try (DiagnosisOutboundGate.OutboundPermit permit =
                gate.acquire(sampleRequest(), "payload-measured").permit()) {
            permit.markModelInvoked();
            permit.recordSuccess("openai-compatible", 320, 64);
        }

        // 3. 已触发模型调用但未返回 usage -> settleReserved
        try (DiagnosisOutboundGate.OutboundPermit permit =
                gate.acquire(sampleRequest(), "payload-no-usage").permit()) {
            permit.markModelInvoked();
            permit.recordSuccess();
        }

        // 4. 已触发模型调用但失败/超时 -> settleReserved
        try (DiagnosisOutboundGate.OutboundPermit permit =
                gate.acquire(sampleRequest(), "payload-failed").permit()) {
            permit.markModelInvoked();
            permit.recordFailure();
        }

        assertThat(capturedPayloads)
                .containsExactly("payload-uninvoked", "payload-measured", "payload-no-usage", "payload-failed");
        assertThat(events).containsExactly("RELEASE", "MEASURED:openai-compatible:320:64", "RESERVED", "RESERVED");
    }

    @Test
    @DisplayName("预算结算抛出异常时记录待补偿回调、不向外抛出阻断事实卡降级且正常归还并发槽位")
    void shouldSwallowSettlementExceptionAndReleaseSemaphoreForGracefulDegradation() {
        ConsoleAiProperties enabledAi = new ConsoleAiProperties();
        enabledAi.setEnabled(true);
        enabledAi.setAllowedAuthorities(List.of("ROLE_ADMIN"));
        enabledAi.getDiagnosis().setRankingEnabled(true);
        enabledAi.getDiagnosis().setMaxConcurrentRankings(1);

        AtomicInteger settlementFailures = new AtomicInteger(0);
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(
                enabledAi,
                new ConsoleAiAuthorizationService(enabledAi),
                (ControlledDiagnosisOutboundGate.BudgetReservationPort)
                        (tenantId, payload) -> Optional.of(new ControlledDiagnosisOutboundGate.BudgetSettlement() {
                            @Override
                            public void settleMeasured(String provider, int promptTokens, int completionTokens) {
                                throw new IllegalStateException("billing database unavailable");
                            }

                            @Override
                            public void settleReserved() {
                                throw new IllegalStateException("billing database unavailable");
                            }

                            @Override
                            public void release() {
                                throw new IllegalStateException("billing database unavailable");
                            }
                        }),
                Clock.fixed(BASE_TIME, ZoneOffset.UTC),
                settlementFailures::incrementAndGet);

        // close() 不抛出异常，记录结算失败并归还并发槽位
        try (DiagnosisOutboundGate.OutboundPermit permit =
                gate.acquire(sampleRequest(), "proj").permit()) {
            permit.markModelInvoked();
            permit.recordSuccess("openai-compatible", 100, 20);
        }
        assertThat(settlementFailures.get()).isEqualTo(1);

        // 并发槽位已归还，下一次请求仍可正常获取许可
        DiagnosisOutboundGate.OutboundGateDecision next = gate.acquire(sampleRequest(), "proj");
        assertThat(next.permitted()).isTrue();
        next.permit().close();
    }

    private static ConsoleAiProperties.Diagnosis enabledDiagnosis(
            int maxConcurrent, int failureThreshold, Duration openDuration) {
        ConsoleAiProperties.Diagnosis diagnosis = new ConsoleAiProperties.Diagnosis();
        diagnosis.setRankingEnabled(true);
        diagnosis.setMaxConcurrentRankings(maxConcurrent);
        diagnosis.setCircuitBreakerFailureThreshold(failureThreshold);
        diagnosis.setCircuitBreakerOpenDuration(openDuration);
        return diagnosis;
    }

    private static DiagnosisRequest sampleRequest() {
        return new DiagnosisRequest(
                "tenant-a",
                "admin-1",
                Set.of("ROLE_ADMIN"),
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                1001L,
                BASE_TIME);
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration delta) {
            current.updateAndGet(now -> now.plus(delta));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
