package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.beans.factory.ObjectProvider;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.BuiltInDiagnosisKnowledgeCatalog;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DefaultDiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DefaultDiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.SpringAiDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobStepInstanceResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("AI 关闭独立可用性与故障隔离对照测试 (AI-REL-01): 超时、异常、并发饱和、熔断打开与信号量恢复")
class ConsoleAiDiagnosisFaultIsolationTest {

    private static final Instant BASE_TIME = Instant.parse("2026-12-12T10:00:00Z");
    private static final String TENANT_ID = "tenant-alpha";
    private static final long INSTANCE_ID = 1001L;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("AI 关闭对照组下事实卡、规则发现、必看检查项与知识匹配完全独立可用且零模型外发")
    void shouldProvideCompleteDeterministicDiagnosisWhenAiDisabled() {
        MutableClock clock = new MutableClock(BASE_TIME);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.getDiagnosis().setRankingEnabled(false);

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = buildOrchestrator(
                clock,
                new ControlledDiagnosisOutboundGate(properties.getDiagnosis(), clock),
                new DisabledDiagnosisRankingAdapter(),
                meterRegistry);

        DiagnosisOutcome templateOutcome = orchestrator.diagnoseFacts(sampleRequest(clock.instant()));
        DiagnosisOutcome requestedRankingWhileDisabled =
                orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);

        assertThat(templateOutcome.snapshot()).isNotNull();
        assertThat(templateOutcome.snapshot().facts()).isNotEmpty();
        assertThat(templateOutcome.snapshot().findings()).isNotEmpty();
        assertThat(templateOutcome.orderedChecks()).anyMatch(AllowedCheck::mandatory);
        assertThat(templateOutcome.matchedKnowledgeRefs())
                .contains(
                        BuiltInDiagnosisKnowledgeCatalog.KB_07_EXPIRED_LEASE,
                        BuiltInDiagnosisKnowledgeCatalog.KB_07_OUTBOX_BACKLOG);
        assertThat(templateOutcome.degraded()).isFalse();
        assertThat(templateOutcome.modelInvoked()).isFalse();

        assertMatchesControlBaseline(requestedRankingWhileDisabled, templateOutcome);
        assertThat(requestedRankingWhileDisabled.degraded()).isTrue();
        assertThat(requestedRankingWhileDisabled.degradationReason())
                .isEqualTo(ControlledDiagnosisOutboundGate.REASON_MODEL_RANKING_DISABLED);
        assertThat(requestedRankingWhileDisabled.modelInvoked()).isFalse();
        assertThat(degradationCount(meterRegistry, ConsoleAiDiagnosisMetrics.DegradationReason.MODEL_RANKING_DISABLED))
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("模型持续超时时安全降级回对照组结果, 正确记录指标并释放信号量供后续请求恢复")
    void shouldIsolateModelTimeoutAndReleasePermitForRecovery() {
        MutableClock clock = new MutableClock(BASE_TIME);
        DiagnosisOutcome baseline = computeControlBaseline(clock);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

        CountDownLatch timeoutBlocker = new CountDownLatch(1);
        AtomicReference<Supplier<String>> behavior = new AtomicReference<>(() -> {
            try {
                timeoutBlocker.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return validRankingJson(baseline);
        });
        ChatClient fakeClient = fakeChatClient(behavior);

        ConsoleAiProperties.Diagnosis diagProps = enabledDiagnosisProperties(1, 5, Duration.ofSeconds(30));
        diagProps.setRankingTimeout(Duration.ofMillis(80));
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagProps, clock);

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(fakeClient, objectMapper, diagProps.getRankingTimeout())) {
            DefaultConsoleAiDiagnosisOrchestrator orchestrator = buildOrchestrator(clock, gate, adapter, meterRegistry);

            DiagnosisOutcome timedOut = orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertMatchesControlBaseline(timedOut, baseline);
            assertThat(timedOut.degraded()).isTrue();
            assertThat(timedOut.degradationReason())
                    .isEqualTo(DefaultConsoleAiDiagnosisOrchestrator.REASON_MODEL_EMPTY_OR_UNAVAILABLE);
            assertThat(degradationCount(
                            meterRegistry, ConsoleAiDiagnosisMetrics.DegradationReason.MODEL_RANKING_UNAVAILABLE))
                    .isEqualTo(1.0);

            // 恢复模型后验证信号量已释放、可正常完成排序
            behavior.set(() -> validRankingJson(baseline));
            DiagnosisOutcome recovered = orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertThat(recovered.degraded()).isFalse();
            assertThat(recovered.modelInvoked()).isTrue();
        } finally {
            timeoutBlocker.countDown();
        }
    }

    @Test
    @DisplayName("模型抛出运行时异常时绝不外抛, 返回与对照组一致的事实与必看项并释放信号量")
    void shouldIsolateModelRuntimeExceptionAndReleasePermit() {
        MutableClock clock = new MutableClock(BASE_TIME);
        DiagnosisOutcome baseline = computeControlBaseline(clock);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

        AtomicReference<Supplier<String>> behavior = new AtomicReference<>(() -> {
            throw new IllegalStateException("upstream provider 503 unavailable");
        });
        ChatClient fakeClient = fakeChatClient(behavior);

        ConsoleAiProperties.Diagnosis diagProps = enabledDiagnosisProperties(1, 5, Duration.ofSeconds(30));
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagProps, clock);

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(fakeClient, objectMapper, Duration.ofSeconds(2))) {
            DefaultConsoleAiDiagnosisOrchestrator orchestrator = buildOrchestrator(clock, gate, adapter, meterRegistry);

            DiagnosisOutcome failed = orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertMatchesControlBaseline(failed, baseline);
            assertThat(failed.degraded()).isTrue();
            assertThat(failed.degradationReason())
                    .isEqualTo(DefaultConsoleAiDiagnosisOrchestrator.REASON_MODEL_EMPTY_OR_UNAVAILABLE);
            assertThat(degradationCount(
                            meterRegistry, ConsoleAiDiagnosisMetrics.DegradationReason.MODEL_RANKING_UNAVAILABLE))
                    .isEqualTo(1.0);

            // 恢复后验证单槽信号量未泄漏
            behavior.set(() -> validRankingJson(baseline));
            DiagnosisOutcome recovered = orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertThat(recovered.degraded()).isFalse();
            assertThat(recovered.modelInvoked()).isTrue();
        }
    }

    @Test
    @DisplayName("并发请求超过 maxConcurrentRankings 时立即饱和降级且不阻塞, 槽位释放后恢复")
    void shouldRejectOverflowConcurrencyImmediatelyAndRecoverAfterPermitRelease() throws Exception {
        MutableClock clock = new MutableClock(BASE_TIME);
        DiagnosisOutcome baseline = computeControlBaseline(clock);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

        CountDownLatch inFlightStarted = new CountDownLatch(1);
        CountDownLatch allowInFlightFinish = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger();

        AtomicReference<Supplier<String>> behavior = new AtomicReference<>(() -> {
            int current = callCount.incrementAndGet();
            if (current == 1) {
                inFlightStarted.countDown();
                try {
                    allowInFlightFinish.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            return validRankingJson(baseline);
        });
        ChatClient fakeClient = fakeChatClient(behavior);

        ConsoleAiProperties.Diagnosis diagProps = enabledDiagnosisProperties(1, 5, Duration.ofSeconds(30));
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagProps, clock);
        ExecutorService callerPool = Executors.newSingleThreadExecutor();

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(fakeClient, objectMapper, Duration.ofSeconds(5))) {
            DefaultConsoleAiDiagnosisOrchestrator orchestrator = buildOrchestrator(clock, gate, adapter, meterRegistry);

            Future<DiagnosisOutcome> firstFuture = callerPool.submit(
                    () -> orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true));
            assertThat(inFlightStarted.await(3, TimeUnit.SECONDS)).isTrue();

            DiagnosisOutcome overflowOutcome =
                    orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertMatchesControlBaseline(overflowOutcome, baseline);
            assertThat(overflowOutcome.degraded()).isTrue();
            assertThat(overflowOutcome.modelInvoked()).isFalse();
            assertThat(overflowOutcome.degradationReason())
                    .isEqualTo(ControlledDiagnosisOutboundGate.REASON_CONCURRENCY_LIMITED);
            assertThat(degradationCount(
                            meterRegistry, ConsoleAiDiagnosisMetrics.DegradationReason.RANKING_CONCURRENCY_LIMITED))
                    .isEqualTo(1.0);

            allowInFlightFinish.countDown();
            DiagnosisOutcome firstOutcome = firstFuture.get(5, TimeUnit.SECONDS);
            assertThat(firstOutcome.degraded()).isFalse();
            assertThat(firstOutcome.modelInvoked()).isTrue();

            // 槽位归还后，下一次请求正常放行
            DiagnosisOutcome afterRelease =
                    orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertThat(afterRelease.degraded()).isFalse();
            assertThat(afterRelease.modelInvoked()).isTrue();
        } finally {
            allowInFlightFinish.countDown();
            callerPool.shutdownNow();
        }
    }

    @Test
    @DisplayName("连续失败达到阈值触发熔断打开, 熔断窗口内零模型调用且一致降级, 冷却后恢复正常排序")
    void shouldOpenCircuitAfterConsecutiveFailuresAndRecoverAfterCooldown() {
        MutableClock clock = new MutableClock(BASE_TIME);
        DiagnosisOutcome baseline = computeControlBaseline(clock);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

        AtomicInteger modelCalls = new AtomicInteger();
        AtomicReference<Supplier<String>> behavior = new AtomicReference<>(() -> {
            modelCalls.incrementAndGet();
            throw new IllegalStateException("upstream timeout error");
        });
        ChatClient fakeClient = fakeChatClient(behavior);

        ConsoleAiProperties.Diagnosis diagProps = enabledDiagnosisProperties(2, 2, Duration.ofSeconds(30));
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagProps, clock);

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(fakeClient, objectMapper, Duration.ofSeconds(2))) {
            DefaultConsoleAiDiagnosisOrchestrator orchestrator = buildOrchestrator(clock, gate, adapter, meterRegistry);

            // 前 2 次连续失败触发熔断打开
            DiagnosisOutcome fail1 = orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            DiagnosisOutcome fail2 = orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertMatchesControlBaseline(fail1, baseline);
            assertMatchesControlBaseline(fail2, baseline);
            assertThat(modelCalls.get()).isEqualTo(2);

            // 熔断窗口内第 3 次请求：零模型外发，直接返回 RANKING_CIRCUIT_OPEN
            DiagnosisOutcome circuitOpenOutcome =
                    orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertMatchesControlBaseline(circuitOpenOutcome, baseline);
            assertThat(circuitOpenOutcome.degraded()).isTrue();
            assertThat(circuitOpenOutcome.modelInvoked()).isFalse();
            assertThat(circuitOpenOutcome.degradationReason())
                    .isEqualTo(ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN);
            assertThat(modelCalls.get()).isEqualTo(2);
            assertThat(degradationCount(
                            meterRegistry, ConsoleAiDiagnosisMetrics.DegradationReason.MODEL_RANKING_UNAVAILABLE))
                    .isEqualTo(2.0);
            assertThat(degradationCount(
                            meterRegistry, ConsoleAiDiagnosisMetrics.DegradationReason.RANKING_CIRCUIT_OPEN))
                    .isEqualTo(1.0);

            // 冷却期结束后恢复正常模型响应
            clock.advance(Duration.ofSeconds(31));
            behavior.set(() -> {
                modelCalls.incrementAndGet();
                return validRankingJson(baseline);
            });

            DiagnosisOutcome recovered = orchestrator.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
            assertThat(recovered.degraded()).isFalse();
            assertThat(recovered.modelInvoked()).isTrue();
            assertThat(modelCalls.get()).isEqualTo(3);
            assertThat(meterRegistry
                            .counter(
                                    ConsoleAiDiagnosisMetrics.REQUESTS_METRIC,
                                    ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                    DiagnosisScenario.JOB_STUCK.name(),
                                    ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
                                    ConsoleAiDiagnosisMetrics.Outcome.MODEL_RANKED.name())
                            .count())
                    .isEqualTo(1.0);
        }
    }

    @Test
    @DisplayName("AI-REL-03 本地隔离故障注入对照与紧急回退演练: 并发超时/503 饱和下事实卡 P95 < 2s、零漂移且回退后 MODEL_RANKED=0")
    void shouldMeetSloControlBaselineUnderFaultInjectionAndRollbackCleanly() throws Exception {
        MutableClock clock = new MutableClock(BASE_TIME);
        DiagnosisOutcome controlBaseline = computeControlBaseline(clock);
        SimpleMeterRegistry experimentRegistry = new SimpleMeterRegistry();

        AtomicInteger faultSeq = new AtomicInteger();
        ChatClient faultyClient = fakeChatClient(new AtomicReference<>(() -> {
            int n = faultSeq.incrementAndGet();
            if (n % 2 == 0) {
                throw new IllegalStateException("HTTP 503 upstream overloaded");
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return validRankingJson(controlBaseline);
        }));

        ConsoleAiProperties.Diagnosis diagProps = enabledDiagnosisProperties(2, 3, Duration.ofSeconds(60));
        ControlledDiagnosisOutboundGate gate = new ControlledDiagnosisOutboundGate(diagProps, clock);

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(faultyClient, objectMapper, Duration.ofMillis(120))) {
            DefaultConsoleAiDiagnosisOrchestrator experiment =
                    buildOrchestrator(clock, gate, adapter, experimentRegistry);

            // 实验组：并发 16 个故障排序请求饱和槽位并触发熔断，同时并发 40 个只读事实卡请求测量 P95
            ExecutorService pool = Executors.newFixedThreadPool(12);
            try {
                List<Future<DiagnosisOutcome>> rankingFutures = new ArrayList<>();
                for (int i = 0; i < 16; i++) {
                    rankingFutures.add(pool.submit(
                            () -> experiment.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true)));
                }
                List<Future<Long>> factLatenciesMs = new ArrayList<>();
                for (int i = 0; i < 40; i++) {
                    factLatenciesMs.add(pool.submit(() -> {
                        long startNs = System.nanoTime();
                        DiagnosisOutcome outcome = experiment.diagnoseFacts(sampleRequest(clock.instant()));
                        assertMatchesControlBaseline(outcome, controlBaseline);
                        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
                    }));
                }

                for (Future<DiagnosisOutcome> f : rankingFutures) {
                    DiagnosisOutcome outcome = f.get(10, TimeUnit.SECONDS);
                    assertMatchesControlBaseline(outcome, controlBaseline);
                }
                List<Long> sortedLatencies = new ArrayList<>();
                for (Future<Long> f : factLatenciesMs) {
                    sortedLatencies.add(f.get(10, TimeUnit.SECONDS));
                }
                sortedLatencies.sort(Long::compareTo);
                long p95Ms = sortedLatencies.get((int) Math.ceil(sortedLatencies.size() * 0.95) - 1);
                assertThat(p95Ms).isLessThan(2000L);
            } finally {
                pool.shutdownNow();
            }

            // 紧急回退演练：切 ranking-enabled=false 后 MODEL_RANKED 计数严格为 0
            SimpleMeterRegistry rollbackRegistry = new SimpleMeterRegistry();
            ConsoleAiProperties.Diagnosis rollbackProps = new ConsoleAiProperties.Diagnosis();
            rollbackProps.setRankingEnabled(false);
            DefaultConsoleAiDiagnosisOrchestrator rolledBack = buildOrchestrator(
                    clock,
                    new ControlledDiagnosisOutboundGate(rollbackProps, clock),
                    new DisabledDiagnosisRankingAdapter(),
                    rollbackRegistry);
            for (int i = 0; i < 10; i++) {
                DiagnosisOutcome afterRollback =
                        rolledBack.diagnoseWithOptionalRanking(sampleRequest(clock.instant()), true);
                assertMatchesControlBaseline(afterRollback, controlBaseline);
                assertThat(afterRollback.modelInvoked()).isFalse();
            }
            assertThat(rollbackRegistry
                            .find(ConsoleAiDiagnosisMetrics.REQUESTS_METRIC)
                            .tag(
                                    ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
                                    ConsoleAiDiagnosisMetrics.Outcome.MODEL_RANKED.name())
                            .counter())
                    .isNull();
        }
    }

    private DiagnosisOutcome computeControlBaseline(Clock clock) {
        ConsoleAiProperties disabledProps = new ConsoleAiProperties();
        disabledProps.getDiagnosis().setRankingEnabled(false);
        DefaultConsoleAiDiagnosisOrchestrator control = buildOrchestrator(
                clock,
                new FailClosedDiagnosisOutboundGate(),
                new DisabledDiagnosisRankingAdapter(),
                new SimpleMeterRegistry());
        return control.diagnoseFacts(sampleRequest(clock.instant()));
    }

    private DefaultConsoleAiDiagnosisOrchestrator buildOrchestrator(
            Clock clock,
            DiagnosisOutboundGate outboundGate,
            DiagnosisRankingPort rankingPort,
            SimpleMeterRegistry meterRegistry) {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleClusterDiagnosticService clusterService = mock(ConsoleClusterDiagnosticService.class);

        ConsoleJobInstanceResponse instance = ConsoleJobInstanceResponse.builder()
                .id(INSTANCE_ID)
                .tenantId(TENANT_ID)
                .jobCode("SETTLE_STUCK_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .instanceStatus("RUNNING")
                .build();
        when(queryService.jobInstance(TENANT_ID, INSTANCE_ID)).thenReturn(instance);

        ConsoleJobStepInstanceResponse step = ConsoleJobStepInstanceResponse.builder()
                .id(501L)
                .tenantId(TENANT_ID)
                .jobInstanceId(INSTANCE_ID)
                .stepCode("STEP_DISPATCH")
                .stepStatus("RUNNING")
                .retryCount(0)
                .build();
        PageResponse<ConsoleJobStepInstanceResponse> stepPage = new PageResponse<>(1L, 1, 50, List.of(step));
        when(queryService.jobStepInstances(any())).thenReturn(stepPage);

        PageResponse<ConsoleJobInstanceResponse> peerPage = new PageResponse<>(1L, 1, 20, List.of(instance));
        when(queryService.jobInstances(any())).thenReturn(peerPage);

        ConsoleInstanceDiagnosisResponse.InstanceSummary instanceSummary =
                ConsoleInstanceDiagnosisResponse.InstanceSummary.builder()
                        .id(INSTANCE_ID)
                        .jobCode("SETTLE_STUCK_DAILY")
                        .instanceStatus("RUNNING")
                        .build();
        ConsoleInstanceDiagnosisResponse.DiagnosisSummary diagSummary =
                new ConsoleInstanceDiagnosisResponse.DiagnosisSummary(
                        List.of(),
                        List.of(
                                new ConsoleInstanceDiagnosisResponse.StatusCount("READY", 5L),
                                new ConsoleInstanceDiagnosisResponse.StatusCount("RUNNING", 2L)),
                        List.of(new ConsoleInstanceDiagnosisResponse.OutboxStatusCount(
                                "NEW", 3L, BASE_TIME, BASE_TIME)),
                        2L);
        ConsoleInstanceDiagnosisResponse.Finding leaseFinding = new ConsoleInstanceDiagnosisResponse.Finding(
                "HIGH", "TASK_LEASE_EXPIRED", "lease expired", List.of("inspect worker"), Map.of());
        ConsoleInstanceDiagnosisResponse clusterDiag = new ConsoleInstanceDiagnosisResponse(
                TENANT_ID, INSTANCE_ID, false, instanceSummary, diagSummary, List.of(leaseFinding));
        when(clusterService.instanceDiagnosis(TENANT_ID, INSTANCE_ID)).thenReturn(clusterDiag);

        return new DefaultConsoleAiDiagnosisOrchestrator(
                new DefaultDiagnosisAuthorizationPort(providerOf(queryService)),
                new DefaultDiagnosisFactCollector(providerOf(queryService), providerOf(clusterService), clock),
                new DefaultDiagnosisRuleEvaluator(),
                new DefaultDiagnosisKnowledgeMatcher(BuiltInDiagnosisKnowledgeCatalog.entries()),
                new DiagnosisProjectionBuilder(),
                outboundGate,
                rankingPort,
                new DiagnosisRankingValidator(),
                clock,
                new ConsoleAiDiagnosisMetrics(meterRegistry));
    }

    private static void assertMatchesControlBaseline(DiagnosisOutcome actual, DiagnosisOutcome baseline) {
        assertThat(actual.snapshot()).isNotNull();
        assertThat(actual.snapshot().facts())
                .containsExactlyElementsOf(baseline.snapshot().facts());
        assertThat(actual.snapshot().findings())
                .containsExactlyElementsOf(baseline.snapshot().findings());
        assertThat(actual.orderedChecks()).containsExactlyElementsOf(baseline.orderedChecks());
        assertThat(actual.matchedKnowledgeRefs()).containsExactlyElementsOf(baseline.matchedKnowledgeRefs());
    }

    private static ConsoleAiProperties.Diagnosis enabledDiagnosisProperties(
            int maxConcurrent, int failureThreshold, Duration openDuration) {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        ConsoleAiProperties.Diagnosis diagnosis = properties.getDiagnosis();
        diagnosis.setRankingEnabled(true);
        diagnosis.setMaxConcurrentRankings(maxConcurrent);
        diagnosis.setCircuitBreakerFailureThreshold(failureThreshold);
        diagnosis.setCircuitBreakerOpenDuration(openDuration);
        return diagnosis;
    }

    private static ChatClient fakeChatClient(AtomicReference<Supplier<String>> behavior) {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec responseSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
        when(responseSpec.chatResponse()).thenAnswer(invocation -> {
            String text = behavior.get().get();
            return text == null ? null : new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
        });
        return chatClient;
    }

    private String validRankingJson(DiagnosisOutcome baseline) {
        List<AllowedCheck> checks = baseline.orderedChecks();
        StringBuilder builder = new StringBuilder("{\"rankedChecks\":[");
        for (int i = 0; i < checks.size(); i++) {
            AllowedCheck check = checks.get(i);
            if (i > 0) {
                builder.append(',');
            }
            builder.append("{\"checkId\":\"").append(check.id()).append("\",\"reason\":\"ordered\",\"evidenceRefs\":[");
            List<String> refs = check.requiredRefs();
            for (int j = 0; j < refs.size(); j++) {
                if (j > 0) {
                    builder.append(',');
                }
                builder.append('"').append(refs.get(j)).append('"');
            }
            builder.append("]}");
        }
        builder.append("]}");
        return builder.toString();
    }

    private static DiagnosisRequest sampleRequest(Instant requestedAt) {
        return new DiagnosisRequest(
                TENANT_ID,
                "admin-1",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                INSTANCE_ID,
                requestedAt);
    }

    private static double degradationCount(
            SimpleMeterRegistry registry, ConsoleAiDiagnosisMetrics.DegradationReason reason) {
        return registry.counter(
                        ConsoleAiDiagnosisMetrics.DEGRADATIONS_METRIC,
                        ConsoleAiDiagnosisMetrics.TAG_REASON,
                        reason.name())
                .count();
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }

    private static final class MutableClock extends Clock {

        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        private void advance(Duration delta) {
            this.current = this.current.plus(delta);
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
            return current;
        }
    }
}
