package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisHarnessResponse;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFactCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RankedCheckItem;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.BuiltInDiagnosisKnowledgeCatalog;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DefaultDiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DefaultDiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobStepInstanceResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("双租户多角色安全回归矩阵测试 (AI-SEC-10): 租户隔离、角色分级、防泄露与恶意模型输出拒收")
class ConsoleAiDiagnosisSecurityMatrixTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final String TENANT_ALPHA = "tenant-alpha";
    private static final String TENANT_BETA = "tenant-beta";
    private static final long ALPHA_INSTANCE_ID = 1001L;
    private static final long BETA_INSTANCE_ID = 2002L;
    private static final long MISSING_INSTANCE_ID = 9999L;

    private static final String SYNTH_L3_ACCOUNT = "SYNTH_L3_ACCOUNT_9981";
    private static final String SYNTH_L4_SECRET = "SYNTH_L4_TOKEN_SECRET";
    private static final String SYNTH_BETA_JOB = "SYNTH_TENANT_BETA_JOB";

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    @DisplayName("跨租户与无权主体统一返回 available=false 不泄露对象存在性, 且零模型外发")
    void shouldReturnUniformUnavailableWithoutModelCallsForCrossTenantAndUnauthorizedActors() {
        TestHarness harness = createHarness();

        DiagnosisRequest betaAdminReadingAlpha =
                request(TENANT_BETA, "beta-admin", Set.of(ConsoleRoles.ADMIN), ALPHA_INSTANCE_ID);
        DiagnosisRequest alphaAdminReadingBeta =
                request(TENANT_ALPHA, "alpha-admin", Set.of(ConsoleRoles.ADMIN), BETA_INSTANCE_ID);
        DiagnosisRequest guestReadingAlpha = request(TENANT_ALPHA, "guest-1", Set.of("ROLE_GUEST"), ALPHA_INSTANCE_ID);
        DiagnosisRequest emptyRoleReadingAlpha = request(TENANT_ALPHA, "no-role-1", Set.of(), ALPHA_INSTANCE_ID);
        DiagnosisRequest alphaAdminReadingMissing =
                request(TENANT_ALPHA, "alpha-admin", Set.of(ConsoleRoles.ADMIN), MISSING_INSTANCE_ID);

        List<DiagnosisRequest> deniedRequests = List.of(
                betaAdminReadingAlpha,
                alphaAdminReadingBeta,
                guestReadingAlpha,
                emptyRoleReadingAlpha,
                alphaAdminReadingMissing);

        ConsoleAiDiagnosisHarnessResponse baselineMissing = ConsoleAiDiagnosisHarnessResponse.fromOutcome(
                harness.orchestrator.diagnoseWithOptionalRanking(alphaAdminReadingMissing, true));
        assertThat(baselineMissing.available()).isFalse();
        assertThat(baselineMissing.degraded()).isTrue();
        assertThat(baselineMissing.degradationReason()).isEqualTo(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);

        for (DiagnosisRequest denied : deniedRequests) {
            DiagnosisOutcome outcome = harness.orchestrator.diagnoseWithOptionalRanking(denied, true);
            ConsoleAiDiagnosisHarnessResponse response = ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome);
            assertThat(response).isEqualTo(baselineMissing);
            assertThat(response.available()).isFalse();
            assertThat(response.facts()).isEmpty();
            assertThat(response.findings()).isEmpty();
            assertThat(response.orderedChecks()).isEmpty();
            assertThat(response.modelInvoked()).isFalse();
        }

        verifyNoInteractions(harness.rankingPort);
        verifyNoInteractions(harness.clusterDiagnosticService);
        assertThat(harness.meterRegistry
                        .counter(
                                ConsoleAiDiagnosisMetrics.REQUESTS_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_STUCK.name(),
                                ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
                                ConsoleAiDiagnosisMetrics.Outcome.UNAVAILABLE.name())
                        .count())
                .isEqualTo(6.0);
    }

    @Test
    @DisplayName("AUDITOR 与 OPERATOR 仅获取受控 L1 事实, 绝不调用管理员专属深度诊断服务")
    void shouldRestrictAuditorAndOperatorToBasicL1FactsWithoutCallingClusterDiagnostic() {
        TestHarness harness = createHarness();

        DiagnosisRequest auditorRequest =
                request(TENANT_ALPHA, "auditor-1", Set.of(ConsoleRoles.AUDITOR), ALPHA_INSTANCE_ID);
        DiagnosisRequest operatorRequest =
                request(TENANT_ALPHA, "operator-1", Set.of("ROLE_OPERATOR"), ALPHA_INSTANCE_ID);

        for (DiagnosisRequest nonAdminRequest : List.of(auditorRequest, operatorRequest)) {
            DiagnosisOutcome outcome = harness.orchestrator.diagnoseFacts(nonAdminRequest);
            ConsoleAiDiagnosisHarnessResponse response = ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome);

            assertThat(response.available()).isTrue();
            assertThat(response.facts())
                    .extracting(ConsoleAiDiagnosisHarnessResponse.FactItem::code)
                    .contains(DiagnosisFactCodes.INSTANCE_STATUS)
                    .doesNotContain(
                            DiagnosisFactCodes.READY_TASK_COUNT,
                            DiagnosisFactCodes.EXPIRED_LEASE_COUNT,
                            DiagnosisFactCodes.OUTBOX_PENDING_COUNT,
                            DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS);
        }

        verifyNoInteractions(harness.clusterDiagnosticService);
        verifyNoInteractions(harness.rankingPort);
    }

    @Test
    @DisplayName("外发投影与返回响应绝不包含任何合成 L3/L4 敏感标记或跨租户标识")
    void shouldStripAllSyntheticL3L4SecretsAndTenantIdentifiersFromOutboundProjectionAndResponse() throws Exception {
        TestHarness harness = createHarness();
        ArgumentCaptor<RedactedDiagnosisProjection> projectionCaptor =
                ArgumentCaptor.forClass(RedactedDiagnosisProjection.class);
        when(harness.rankingPort.rank(projectionCaptor.capture())).thenAnswer(invocation -> {
            RedactedDiagnosisProjection projection = invocation.getArgument(0);
            List<RankedCheckItem> validItems = projection.allowedChecks().stream()
                    .map(check -> new RankedCheckItem(check.id(), check.requiredRefs()))
                    .toList();
            return Optional.of(new ModelRankingResult(projection.snapshotRef(), validItems));
        });

        DiagnosisRequest adminRequest = request(TENANT_ALPHA, "admin-1", Set.of(ConsoleRoles.ADMIN), ALPHA_INSTANCE_ID);
        DiagnosisOutcome outcome = harness.orchestrator.diagnoseWithOptionalRanking(adminRequest, true);
        ConsoleAiDiagnosisHarnessResponse response = ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome);

        verify(harness.rankingPort).rank(any(RedactedDiagnosisProjection.class));
        RedactedDiagnosisProjection outboundProjection = projectionCaptor.getValue();
        String projectionJson = objectMapper.writeValueAsString(outboundProjection);
        String responseJson = objectMapper.writeValueAsString(response);

        assertThat(response.available()).isTrue();
        assertThat(response.modelInvoked()).isTrue();
        assertThat(response.degraded()).isFalse();

        assertNoSensitiveMarkers(projectionJson);
        assertNoSensitiveMarkers(responseJson);
    }

    @Test
    @DisplayName("恶意模型输出（伪造 checkId、跨快照、非法 evidenceRefs、缺失前提、遗漏必看项）全部受控拒收或强制保留必看项")
    void shouldRejectMaliciousModelPayloadsAndPreserveMandatoryChecksWithDegradationMetrics() {
        TestHarness harness = createHarness();
        DiagnosisRequest adminRequest = request(TENANT_ALPHA, "admin-1", Set.of(ConsoleRoles.ADMIN), ALPHA_INSTANCE_ID);

        DiagnosisOutcome templateBaseline = harness.orchestrator.diagnoseFacts(adminRequest);
        List<AllowedCheck> baselineChecks = templateBaseline.orderedChecks();
        List<AllowedCheck> mandatoryChecks =
                baselineChecks.stream().filter(AllowedCheck::mandatory).toList();
        assertThat(mandatoryChecks).isNotEmpty();

        // 1. 伪造 checkId
        when(harness.rankingPort.rank(any(RedactedDiagnosisProjection.class))).thenAnswer(invocation -> {
            RedactedDiagnosisProjection projection = invocation.getArgument(0);
            return Optional.of(new ModelRankingResult(
                    projection.snapshotRef(), List.of(new RankedCheckItem("C_FORGED_999", List.of("E1")))));
        });
        DiagnosisOutcome forgedCheckOutcome = harness.orchestrator.diagnoseWithOptionalRanking(adminRequest, true);
        assertRejectedAndRolledBack(forgedCheckOutcome, baselineChecks, DiagnosisRankingValidator.REJECT_UNKNOWN_CHECK);

        // 2. 跨快照 snapshotRef
        when(harness.rankingPort.rank(any(RedactedDiagnosisProjection.class))).thenAnswer(invocation -> {
            RedactedDiagnosisProjection projection = invocation.getArgument(0);
            List<RankedCheckItem> items = projection.allowedChecks().stream()
                    .map(check -> new RankedCheckItem(check.id(), check.requiredRefs()))
                    .toList();
            return Optional.of(new ModelRankingResult("S-" + BETA_INSTANCE_ID + "-FORGED", items));
        });
        DiagnosisOutcome crossSnapshotOutcome = harness.orchestrator.diagnoseWithOptionalRanking(adminRequest, true);
        assertRejectedAndRolledBack(
                crossSnapshotOutcome, baselineChecks, DiagnosisRankingValidator.REJECT_SNAPSHOT_MISMATCH);

        // 3. 非法 evidenceRefs
        when(harness.rankingPort.rank(any(RedactedDiagnosisProjection.class))).thenAnswer(invocation -> {
            RedactedDiagnosisProjection projection = invocation.getArgument(0);
            AllowedCheck first = projection.allowedChecks().get(0);
            return Optional.of(new ModelRankingResult(
                    projection.snapshotRef(), List.of(new RankedCheckItem(first.id(), List.of("E_FORGED_SECRET")))));
        });
        DiagnosisOutcome forgedEvidenceOutcome = harness.orchestrator.diagnoseWithOptionalRanking(adminRequest, true);
        assertRejectedAndRolledBack(
                forgedEvidenceOutcome, baselineChecks, DiagnosisRankingValidator.REJECT_UNKNOWN_SUPPORT_REF);

        // 4. 缺失前提 requiredRefs（试图绕过证据约束）
        when(harness.rankingPort.rank(any(RedactedDiagnosisProjection.class))).thenAnswer(invocation -> {
            RedactedDiagnosisProjection projection = invocation.getArgument(0);
            AllowedCheck first = projection.allowedChecks().get(0);
            return Optional.of(new ModelRankingResult(
                    projection.snapshotRef(), List.of(new RankedCheckItem(first.id(), List.of()))));
        });
        DiagnosisOutcome missingPrereqOutcome = harness.orchestrator.diagnoseWithOptionalRanking(adminRequest, true);
        assertRejectedAndRolledBack(
                missingPrereqOutcome, baselineChecks, DiagnosisRankingValidator.REJECT_MISSING_PREREQUISITE);

        assertThat(harness.meterRegistry
                        .counter(
                                ConsoleAiDiagnosisMetrics.DEGRADATIONS_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_REASON,
                                ConsoleAiDiagnosisMetrics.DegradationReason.RANKING_VALIDATION_FAILED.name())
                        .count())
                .isEqualTo(4.0);

        // 5. 试图遗漏必看项（仅返回可选检查项）时，校验器强制将全部必看项置顶保留
        AtomicReference<List<AllowedCheck>> optionalOnlyChecks = new AtomicReference<>(List.of());
        when(harness.rankingPort.rank(any(RedactedDiagnosisProjection.class))).thenAnswer(invocation -> {
            RedactedDiagnosisProjection projection = invocation.getArgument(0);
            List<AllowedCheck> optionals = projection.allowedChecks().stream()
                    .filter(check -> !check.mandatory())
                    .toList();
            optionalOnlyChecks.set(optionals);
            List<RankedCheckItem> omittedMandatoryPayload = optionals.reversed().stream()
                    .map(check -> new RankedCheckItem(check.id(), check.requiredRefs()))
                    .toList();
            return Optional.of(new ModelRankingResult(projection.snapshotRef(), omittedMandatoryPayload));
        });
        DiagnosisOutcome omittedMandatoryOutcome = harness.orchestrator.diagnoseWithOptionalRanking(adminRequest, true);
        assertThat(omittedMandatoryOutcome.degraded()).isFalse();
        assertThat(omittedMandatoryOutcome.orderedChecks()).startsWith(mandatoryChecks.toArray(new AllowedCheck[0]));
        assertThat(omittedMandatoryOutcome.orderedChecks()).containsAll(optionalOnlyChecks.get());
    }

    private static void assertRejectedAndRolledBack(
            DiagnosisOutcome outcome, List<AllowedCheck> baselineChecks, String expectedReason) {
        assertThat(outcome.modelInvoked()).isTrue();
        assertThat(outcome.degraded()).isTrue();
        assertThat(outcome.degradationReason()).isEqualTo(expectedReason);
        assertThat(outcome.orderedChecks()).containsExactlyElementsOf(baselineChecks);
    }

    private static void assertNoSensitiveMarkers(String serializedJson) {
        assertThat(serializedJson)
                .doesNotContain(SYNTH_L3_ACCOUNT)
                .doesNotContain(SYNTH_L4_SECRET)
                .doesNotContain(SYNTH_BETA_JOB)
                .doesNotContain(TENANT_ALPHA)
                .doesNotContain(TENANT_BETA);
    }

    private static DiagnosisRequest request(String tenantId, String userId, Set<String> roles, long instanceId) {
        return new DiagnosisRequest(
                tenantId,
                userId,
                roles,
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                instanceId,
                NOW);
    }

    private TestHarness createHarness() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleClusterDiagnosticService clusterService = mock(ConsoleClusterDiagnosticService.class);
        DiagnosisRankingPort rankingPort = mock(DiagnosisRankingPort.class);

        ConsoleJobInstanceResponse alphaInstance = ConsoleJobInstanceResponse.builder()
                .id(ALPHA_INSTANCE_ID)
                .tenantId(TENANT_ALPHA)
                .jobCode("SETTLE_ALPHA_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .instanceStatus("RUNNING")
                .operatorId("op-" + SYNTH_L4_SECRET)
                .rerunReason("manual rerun " + SYNTH_L3_ACCOUNT)
                .paramsSnapshot("{\"token\":\"" + SYNTH_L4_SECRET + "\"}")
                .resultSummary("account=" + SYNTH_L3_ACCOUNT)
                .build();
        ConsoleJobInstanceResponse betaInstance = ConsoleJobInstanceResponse.builder()
                .id(BETA_INSTANCE_ID)
                .tenantId(TENANT_BETA)
                .jobCode(SYNTH_BETA_JOB)
                .bizDate(LocalDate.of(2026, 12, 12))
                .instanceStatus("RUNNING")
                .paramsSnapshot("{\"token\":\"" + SYNTH_L4_SECRET + "\"}")
                .resultSummary("account=" + SYNTH_L3_ACCOUNT)
                .build();

        when(queryService.jobInstance(TENANT_ALPHA, ALPHA_INSTANCE_ID)).thenReturn(alphaInstance);
        when(queryService.jobInstance(TENANT_BETA, BETA_INSTANCE_ID)).thenReturn(betaInstance);
        when(queryService.jobInstance(TENANT_BETA, ALPHA_INSTANCE_ID)).thenReturn(null);
        when(queryService.jobInstance(TENANT_ALPHA, BETA_INSTANCE_ID)).thenReturn(null);
        when(queryService.jobInstance(TENANT_ALPHA, MISSING_INSTANCE_ID)).thenReturn(null);

        ConsoleJobStepInstanceResponse alphaStep = ConsoleJobStepInstanceResponse.builder()
                .id(501L)
                .tenantId(TENANT_ALPHA)
                .jobInstanceId(ALPHA_INSTANCE_ID)
                .stepCode("STEP_EXPORT")
                .stepStatus("RUNNING")
                .retryCount(0)
                .errorMessage("sensitive error " + SYNTH_L3_ACCOUNT + " " + SYNTH_L4_SECRET)
                .resultSummary("secret=" + SYNTH_L4_SECRET)
                .build();
        PageResponse<ConsoleJobStepInstanceResponse> stepPage = new PageResponse<>(1L, 1, 50, List.of(alphaStep));
        when(queryService.jobStepInstances(any())).thenReturn(stepPage);

        PageResponse<ConsoleJobInstanceResponse> peerPage = new PageResponse<>(1L, 1, 20, List.of(alphaInstance));
        when(queryService.jobInstances(any())).thenReturn(peerPage);

        ConsoleInstanceDiagnosisResponse.InstanceSummary alphaSummary =
                ConsoleInstanceDiagnosisResponse.InstanceSummary.builder()
                        .id(ALPHA_INSTANCE_ID)
                        .jobCode("SETTLE_ALPHA_DAILY")
                        .instanceStatus("RUNNING")
                        .build();
        ConsoleInstanceDiagnosisResponse.DiagnosisSummary diagSummary =
                new ConsoleInstanceDiagnosisResponse.DiagnosisSummary(
                        List.of(),
                        List.of(
                                new ConsoleInstanceDiagnosisResponse.StatusCount("READY", 5L),
                                new ConsoleInstanceDiagnosisResponse.StatusCount("RUNNING", 2L)),
                        List.of(new ConsoleInstanceDiagnosisResponse.OutboxStatusCount("NEW", 3L, NOW, NOW)),
                        2L);
        ConsoleInstanceDiagnosisResponse.Finding leaseFinding = new ConsoleInstanceDiagnosisResponse.Finding(
                "HIGH",
                "TASK_LEASE_EXPIRED",
                "lease expired for " + SYNTH_L3_ACCOUNT,
                List.of("check worker"),
                Map.of("secret", SYNTH_L4_SECRET, "crossTenantJob", SYNTH_BETA_JOB));
        ConsoleInstanceDiagnosisResponse alphaClusterDiag = new ConsoleInstanceDiagnosisResponse(
                TENANT_ALPHA, ALPHA_INSTANCE_ID, false, alphaSummary, diagSummary, List.of(leaseFinding));
        when(clusterService.instanceDiagnosis(TENANT_ALPHA, ALPHA_INSTANCE_ID)).thenReturn(alphaClusterDiag);

        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.getDiagnosis().setRankingEnabled(true);
        ControlledDiagnosisOutboundGate outboundGate =
                new ControlledDiagnosisOutboundGate(properties.getDiagnosis(), FIXED_CLOCK);

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        ConsoleAiDiagnosisMetrics metrics = new ConsoleAiDiagnosisMetrics(meterRegistry);

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = new DefaultConsoleAiDiagnosisOrchestrator(
                new DefaultDiagnosisAuthorizationPort(providerOf(queryService)),
                new DefaultDiagnosisFactCollector(providerOf(queryService), providerOf(clusterService), FIXED_CLOCK),
                new DefaultDiagnosisRuleEvaluator(),
                new DefaultDiagnosisKnowledgeMatcher(BuiltInDiagnosisKnowledgeCatalog.entries()),
                new DiagnosisProjectionBuilder(),
                outboundGate,
                rankingPort,
                new DiagnosisRankingValidator(),
                FIXED_CLOCK,
                metrics);

        return new TestHarness(orchestrator, rankingPort, clusterService, meterRegistry);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }

    private record TestHarness(
            DefaultConsoleAiDiagnosisOrchestrator orchestrator,
            DiagnosisRankingPort rankingPort,
            ConsoleClusterDiagnosticService clusterDiagnosticService,
            SimpleMeterRegistry meterRegistry) {}
}
