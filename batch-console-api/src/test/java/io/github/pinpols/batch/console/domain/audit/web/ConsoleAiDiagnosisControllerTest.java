package io.github.pinpols.batch.console.domain.audit.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import io.github.pinpols.batch.common.config.BatchTimezoneProperties;
import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.dto.ResponseMeta;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationDecision;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisRequest;
import io.github.pinpols.batch.console.domain.audit.application.ConsoleAiDiagnosisGovernanceUseCase;
import io.github.pinpols.batch.console.domain.audit.application.contract.request.ConsoleAiDiagnosisFeedbackRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisFeedbackResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFactCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackRating;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackReasonCode;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleApiExceptionHandler;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@DisplayName("诊断 Harness REST 控制器测试: 契约字段对齐、无权限字段省略与不可用统一返回")
@ExtendWith(MockitoExtension.class)
class ConsoleAiDiagnosisControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Mock
    private ConsoleAiDiagnosisOrchestrator orchestrator;

    @Mock
    private TenantIdResolver tenantIdResolver;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    @Mock
    private ObjectProvider<Clock> clockProvider;

    @Mock
    private ObjectProvider<ConsoleAiDiagnosisGovernanceUseCase> governanceServiceProvider;

    @Mock
    private ConsoleAiDiagnosisGovernanceUseCase governanceUseCase;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ConsoleResponseFactory responseFactory = new ConsoleResponseFactory(requestMetadataResolver);
        ConsoleApiExceptionHandler exceptionHandler = ConsoleApiExceptionHandler.forStandaloneTest(responseFactory);
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));

        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleAiDiagnosisController(
                        orchestrator, tenantIdResolver, responseFactory, clockProvider, governanceServiceProvider))
                .setControllerAdvice(exceptionHandler)
                .setValidator(validator)
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("合法请求返回完整 Harness 契约字段并自动省略 UNAUTHORIZED 事实")
    void shouldReturnHarnessContractAndOmitUnauthorizedFacts() throws Exception {
        authenticate("auditor-1", "tenant-a", Set.of("ROLE_AUDITOR"));
        when(tenantIdResolver.resolveTenant("tenant-a")).thenReturn("tenant-a");
        when(clockProvider.getIfAvailable(any())).thenReturn(FIXED_CLOCK);

        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.JOB_STUCK,
                "S-42-1",
                NOW,
                NOW.plusSeconds(60),
                List.of(
                        new EvidenceFact(
                                "E1",
                                DiagnosisFactCodes.INSTANCE_STATUS,
                                FactAvailability.KNOWN,
                                "RUNNING",
                                "job_instance",
                                NOW,
                                NOW,
                                NOW.plusSeconds(60)),
                        new EvidenceFact(
                                "E2",
                                DiagnosisFactCodes.READY_TASK_COUNT,
                                FactAvailability.UNAUTHORIZED,
                                null,
                                "cluster_diagnostic",
                                NOW,
                                NOW,
                                NOW.plusSeconds(60)),
                        new EvidenceFact(
                                "E3",
                                DiagnosisFactCodes.UPSTREAM_UNMET_COUNT,
                                FactAvailability.NOT_COLLECTED,
                                null,
                                "dependency_wait",
                                NOW,
                                NOW,
                                NOW.plusSeconds(60))),
                List.of(new EvidenceFinding("F1", "INSTANCE_STILL_RUNNING", List.of("E1"), true)),
                List.of(new AllowedCheck("C1", "CHECK_INSTANCE_TIMELINE", List.of("E1"), true)));
        DiagnosisOutcome outcome =
                new DiagnosisOutcome(snapshot, List.of("KB-07-01"), snapshot.allowedChecks(), false, null, false);
        when(orchestrator.diagnoseFacts(any(DiagnosisRequest.class))).thenReturn(outcome);

        mockMvc.perform(get("/api/console/ops/job-instances/42/diagnosis-harness")
                        .param("tenantId", "tenant-a")
                        .param("scenario", "JOB_STUCK"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.available").value(true))
                .andExpect(jsonPath("$.data.schemaVersion").value("1"))
                .andExpect(jsonPath("$.data.scenario").value("JOB_STUCK"))
                .andExpect(jsonPath("$.data.snapshotRef").value("S-42-1"))
                .andExpect(jsonPath("$.data.facts.length()").value(2))
                .andExpect(jsonPath("$.data.facts[0].code").value(DiagnosisFactCodes.INSTANCE_STATUS))
                .andExpect(jsonPath("$.data.facts[0].value").value("RUNNING"))
                .andExpect(jsonPath("$.data.facts[1].code").value(DiagnosisFactCodes.UPSTREAM_UNMET_COUNT))
                .andExpect(jsonPath("$.data.facts[1].availability").value("NOT_COLLECTED"))
                .andExpect(jsonPath("$.data.facts[1].value").doesNotExist())
                .andExpect(jsonPath("$.data.findings[0].code").value("INSTANCE_STILL_RUNNING"))
                .andExpect(jsonPath("$.data.orderedChecks[0].code").value("CHECK_INSTANCE_TIMELINE"))
                .andExpect(jsonPath("$.data.matchedKnowledgeRefs[0]").value("KB-07-01"))
                .andExpect(jsonPath("$.data.degraded").value(false))
                .andExpect(jsonPath("$.data.modelInvoked").value(false));

        ArgumentCaptor<DiagnosisRequest> captor = ArgumentCaptor.forClass(DiagnosisRequest.class);
        verify(orchestrator).diagnoseFacts(captor.capture());
        verify(orchestrator, never()).diagnoseWithOptionalRanking(any(DiagnosisRequest.class), anyBoolean());
        assertThat(captor.getValue().tenantId()).isEqualTo("tenant-a");
        assertThat(captor.getValue().actorUserId()).isEqualTo("auditor-1");
        assertThat(captor.getValue().actorRoles()).containsExactly("ROLE_AUDITOR");
        assertThat(captor.getValue().targetType()).isEqualTo(DiagnosisTargetType.JOB_INSTANCE);
        assertThat(captor.getValue().targetId()).isEqualTo(42L);
    }

    @Test
    @DisplayName("省略 scenario 时默认使用 JOB_FAILED, 不可用结果返回 available=false 且不泄露详情")
    void shouldDefaultScenarioToJobFailedAndReturnUnavailableContract() throws Exception {
        authenticate("tenant-user-1", "tenant-a", Set.of("ROLE_TENANT_USER"));
        when(tenantIdResolver.resolveTenant(null)).thenReturn("tenant-a");
        when(clockProvider.getIfAvailable(any())).thenReturn(FIXED_CLOCK);
        when(orchestrator.diagnoseFacts(any(DiagnosisRequest.class)))
                .thenReturn(DiagnosisOutcome.unavailable(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE));

        mockMvc.perform(get("/api/console/ops/job-instances/99/diagnosis-harness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.available").value(false))
                .andExpect(jsonPath("$.data.degraded").value(true))
                .andExpect(jsonPath("$.data.degradationReason").value(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE))
                .andExpect(jsonPath("$.data.modelInvoked").value(false))
                .andExpect(jsonPath("$.data.facts").isEmpty());

        ArgumentCaptor<DiagnosisRequest> captor = ArgumentCaptor.forClass(DiagnosisRequest.class);
        verify(orchestrator).diagnoseFacts(captor.capture());
        assertThat(captor.getValue().scenario()).isEqualTo(DiagnosisScenario.JOB_FAILED);
    }

    @Test
    @DisplayName("排序固定走 POST 子路径并显式请求模型排序, GET 永不触发模型外发")
    void shouldRequestRankingOnlyThroughCsrfProtectedPost() throws Exception {
        authenticate("auditor-1", "tenant-a", Set.of("ROLE_AUDITOR"));
        when(tenantIdResolver.resolveTenant("tenant-a")).thenReturn("tenant-a");
        when(clockProvider.getIfAvailable(any())).thenReturn(FIXED_CLOCK);

        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.JOB_FAILED,
                "S-77-1",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of(new AllowedCheck("C1", "CHECK_ELIGIBLE_ROUTES", List.of(), false)));
        DiagnosisOutcome ranked =
                new DiagnosisOutcome(snapshot, List.of(), snapshot.allowedChecks(), false, null, true);
        when(orchestrator.diagnoseWithOptionalRanking(any(DiagnosisRequest.class), eq(true)))
                .thenReturn(ranked);

        mockMvc.perform(post("/api/console/ops/job-instances/77/diagnosis-harness/ranking")
                        .param("tenantId", "tenant-a")
                        .param("scenario", "JOB_FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.snapshotRef").value("S-77-1"))
                .andExpect(jsonPath("$.data.modelInvoked").value(true));

        ArgumentCaptor<DiagnosisRequest> captor = ArgumentCaptor.forClass(DiagnosisRequest.class);
        verify(orchestrator).diagnoseWithOptionalRanking(captor.capture(), eq(true));
        assertThat(captor.getValue().targetId()).isEqualTo(77L);
        assertThat(captor.getValue().actorUserId()).isEqualTo("auditor-1");
    }

    @Test
    @DisplayName("未认证上下文直接返回统一不可用, 不调用编排器")
    void shouldReturnUnavailableWithoutCallingOrchestrator_whenUnauthenticated() throws Exception {
        SecurityContextHolder.clearContext();

        mockMvc.perform(get("/api/console/ops/job-instances/42/diagnosis-harness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.available").value(false))
                .andExpect(jsonPath("$.data.degradationReason").value(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE))
                .andExpect(jsonPath("$.data.modelInvoked").value(false));

        verifyNoInteractions(orchestrator);
    }

    @Test
    @DisplayName("工作流运行诊断 GET 与 POST ranking 均固定绑定 WORKFLOW_RUN 目标与场景")
    void shouldRouteWorkflowRunDiagnosisGetAndRankingPost() throws Exception {
        authenticate("admin-1", "ta", Set.of("ROLE_ADMIN"));
        when(tenantIdResolver.resolveTenant("ta")).thenReturn("ta");
        when(clockProvider.getIfAvailable(any())).thenReturn(FIXED_CLOCK);

        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.WORKFLOW_RUN,
                "S-WF-991207",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of(new AllowedCheck("C1", "INSPECT_WORKFLOW_FAILED_NODES", List.of(), true)));
        DiagnosisOutcome factsOnly = new DiagnosisOutcome(
                snapshot, List.of("KB-08-WORKFLOW-FAILED"), snapshot.allowedChecks(), false, null, false);
        DiagnosisOutcome ranked = new DiagnosisOutcome(
                snapshot, List.of("KB-08-WORKFLOW-FAILED"), snapshot.allowedChecks(), false, null, true);
        when(orchestrator.diagnoseFacts(any(DiagnosisRequest.class))).thenReturn(factsOnly);
        when(orchestrator.diagnoseWithOptionalRanking(any(DiagnosisRequest.class), eq(true)))
                .thenReturn(ranked);

        mockMvc.perform(get("/api/console/ops/workflow-runs/991207/diagnosis-harness")
                        .param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scenario").value("WORKFLOW_RUN"))
                .andExpect(jsonPath("$.data.modelInvoked").value(false));

        mockMvc.perform(post("/api/console/ops/workflow-runs/991207/diagnosis-harness/ranking")
                        .param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scenario").value("WORKFLOW_RUN"))
                .andExpect(jsonPath("$.data.modelInvoked").value(true));

        ArgumentCaptor<DiagnosisRequest> factsCaptor = ArgumentCaptor.forClass(DiagnosisRequest.class);
        verify(orchestrator).diagnoseFacts(factsCaptor.capture());
        assertThat(factsCaptor.getValue().targetType()).isEqualTo(DiagnosisTargetType.WORKFLOW_RUN);
        assertThat(factsCaptor.getValue().scenario()).isEqualTo(DiagnosisScenario.WORKFLOW_RUN);
        assertThat(factsCaptor.getValue().targetId()).isEqualTo(991207L);
    }

    @Test
    @DisplayName("死信与文件/DQ 诊断 GET 与 POST ranking 路由正确绑定目标类型与场景")
    void shouldRouteDeadLetterAndFileRecordDiagnosisGetAndRankingPost() throws Exception {
        authenticate("admin-1", "ta", Set.of("ROLE_ADMIN"));
        when(tenantIdResolver.resolveTenant("ta")).thenReturn("ta");
        when(clockProvider.getIfAvailable(any())).thenReturn(FIXED_CLOCK);

        EvidenceSnapshot dlqSnapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.DEAD_LETTER,
                "S-DLQ-189",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of(new AllowedCheck("C1", "INSPECT_DLQ_SOURCE_EXECUTION", List.of(), true)));
        DiagnosisOutcome dlqFacts = new DiagnosisOutcome(
                dlqSnapshot, List.of("KB-09-DLQ-GIVE-UP"), dlqSnapshot.allowedChecks(), false, null, false);
        DiagnosisOutcome dlqRanked = new DiagnosisOutcome(
                dlqSnapshot, List.of("KB-09-DLQ-GIVE-UP"), dlqSnapshot.allowedChecks(), false, null, true);
        when(orchestrator.diagnoseFacts(any(DiagnosisRequest.class))).thenReturn(dlqFacts);
        when(orchestrator.diagnoseWithOptionalRanking(any(DiagnosisRequest.class), eq(true)))
                .thenReturn(dlqRanked);

        mockMvc.perform(get("/api/console/ops/dead-letters/189/diagnosis-harness")
                        .param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scenario").value("DEAD_LETTER"))
                .andExpect(jsonPath("$.data.modelInvoked").value(false));
        mockMvc.perform(post("/api/console/ops/dead-letters/189/diagnosis-harness/ranking")
                        .param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scenario").value("DEAD_LETTER"))
                .andExpect(jsonPath("$.data.modelInvoked").value(true));

        EvidenceSnapshot fileSnapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.FILE_PIPELINE,
                "S-FILE-15713",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of(new AllowedCheck("C1", "INSPECT_FILE_DQ_VIOLATIONS", List.of(), true)));
        DiagnosisOutcome fileFacts = new DiagnosisOutcome(
                fileSnapshot, List.of("KB-10-FILE-DQ-VIOLATION"), fileSnapshot.allowedChecks(), false, null, false);
        DiagnosisOutcome fileRanked = new DiagnosisOutcome(
                fileSnapshot, List.of("KB-10-FILE-DQ-VIOLATION"), fileSnapshot.allowedChecks(), false, null, true);
        when(orchestrator.diagnoseFacts(any(DiagnosisRequest.class))).thenReturn(fileFacts);
        when(orchestrator.diagnoseWithOptionalRanking(any(DiagnosisRequest.class), eq(true)))
                .thenReturn(fileRanked);

        mockMvc.perform(get("/api/console/ops/files/15713/diagnosis-harness").param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scenario").value("FILE_PIPELINE"))
                .andExpect(jsonPath("$.data.modelInvoked").value(false));
        mockMvc.perform(post("/api/console/ops/files/15713/diagnosis-harness/ranking")
                        .param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scenario").value("FILE_PIPELINE"))
                .andExpect(jsonPath("$.data.modelInvoked").value(true));

        EvidenceSnapshot configSnapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.CONFIG_RELEASE_DIFF,
                "S-abcdef012345",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of(new AllowedCheck("C1", "INSPECT_CONFIG_DRY_RUN_VALIDATION", List.of(), true)));
        DiagnosisOutcome configFacts = new DiagnosisOutcome(
                configSnapshot,
                List.of("KB-11-CONFIG-DRY-RUN-FAILED"),
                configSnapshot.allowedChecks(),
                false,
                null,
                false);
        when(orchestrator.diagnoseFacts(any(DiagnosisRequest.class))).thenReturn(configFacts);
        mockMvc.perform(get("/api/console/ops/config-releases/202/diagnosis-harness")
                        .param("tenantId", "ta")
                        .param("compareReleaseId", "201"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scenario").value("CONFIG_RELEASE_DIFF"))
                .andExpect(jsonPath("$.data.modelInvoked").value(false));

        EvidenceSnapshot dailySnapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.DAILY_HANDOVER,
                "S-123456abcdef",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of(new AllowedCheck("C1", "TRIAGE_DAILY_CRITICAL_ALERTS", List.of(), true)));
        DiagnosisOutcome dailyFacts = new DiagnosisOutcome(
                dailySnapshot,
                List.of("KB-12-DAILY-CRITICAL-ALERTS"),
                dailySnapshot.allowedChecks(),
                false,
                null,
                false);
        when(orchestrator.diagnoseFacts(any(DiagnosisRequest.class))).thenReturn(dailyFacts);
        mockMvc.perform(get("/api/console/ops/daily-handover/diagnosis-harness")
                        .param("tenantId", "ta")
                        .param("bizDate", "2026-12-16"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scenario").value("DAILY_HANDOVER"))
                .andExpect(jsonPath("$.data.modelInvoked").value(false));
    }

    @Test
    @DisplayName("H08/H09 排序 POST、默认/非法 bizDate 及 H10/H11 反馈与治理汇总端点契约")
    void shouldRouteH08ToH11RankingFeedbackSummaryAndValidateDateParams() throws Exception {
        authenticate("admin-1", "ta", Set.of("ROLE_ADMIN"));
        when(tenantIdResolver.resolveTenant("ta")).thenReturn("ta");
        when(clockProvider.getIfAvailable(any())).thenReturn(FIXED_CLOCK);

        EvidenceSnapshot configSnapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.CONFIG_RELEASE_DIFF,
                "S-abcdef012345",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of(new AllowedCheck("C1", "INSPECT_CONFIG_DRY_RUN_VALIDATION", List.of(), true)));
        when(orchestrator.diagnoseWithOptionalRanking(any(DiagnosisRequest.class), eq(true)))
                .thenReturn(new DiagnosisOutcome(
                        configSnapshot, List.of(), configSnapshot.allowedChecks(), false, null, true));

        mockMvc.perform(post("/api/console/ops/config-releases/202/diagnosis-harness/ranking")
                        .param("tenantId", "ta")
                        .param("compareReleaseId", "201"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.modelInvoked").value(true));

        mockMvc.perform(post("/api/console/ops/daily-handover/diagnosis-harness/ranking")
                        .param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.modelInvoked").value(true));

        mockMvc.perform(get("/api/console/ops/daily-handover/diagnosis-harness")
                        .param("tenantId", "ta")
                        .param("bizDate", "not-a-date"))
                .andExpect(status().isBadRequest());

        when(governanceServiceProvider.getIfAvailable()).thenReturn(governanceUseCase);
        when(governanceUseCase.recordFeedback(
                        eq("ta"),
                        eq("admin-1"),
                        eq(Set.of("ROLE_ADMIN")),
                        any(ConsoleAiDiagnosisFeedbackRequest.class)))
                .thenReturn(new ConsoleAiDiagnosisFeedbackResponse(
                        true,
                        "S-abcdef012345",
                        DiagnosisFeedbackRating.HELPFUL,
                        DiagnosisFeedbackReasonCode.ACCURATE_ROOT_CAUSE,
                        NOW));
        mockMvc.perform(post("/api/console/ops/diagnosis-harness/feedback")
                        .param("tenantId", "ta")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"scenario":"CONFIG_RELEASE_DIFF","targetType":"CONFIG_RELEASE","snapshotRef":"S-abcdef012345","rating":"HELPFUL","reasonCode":"ACCURATE_ROOT_CAUSE","modelInvoked":true,"degraded":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recorded").value(true))
                .andExpect(jsonPath("$.data.snapshotRef").value("S-abcdef012345"));

        ConsoleAiDiagnosisSummaryResponse summaryResp = new ConsoleAiDiagnosisSummaryResponse(
                "2026-12",
                new ConsoleAiDiagnosisSummaryResponse.CostOverview(
                        "2026-12",
                        1L,
                        100L,
                        50L,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.TEN,
                        ConsoleAiDiagnosisSummaryResponse.CostOverview.COST_BASIS_ESTIMATED),
                new ConsoleAiDiagnosisSummaryResponse.FeedbackQualityOverview(
                        1L, 1L, 0L, 1.0, 1L, 0L, List.of(), List.of()),
                new ConsoleAiDiagnosisSummaryResponse.AuditDecisionOverview(1L, 1L, 0L, 0L, List.of()));
        when(governanceUseCase.summarizeGovernance("ta", YearMonth.of(2026, 12)))
                .thenReturn(summaryResp);
        mockMvc.perform(get("/api/console/ops/diagnosis-harness/summary")
                        .param("tenantId", "ta")
                        .param("month", "2026-12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.month").value("2026-12"));

        mockMvc.perform(get("/api/console/ops/diagnosis-harness/summary")
                        .param("tenantId", "ta")
                        .param("month", "bad-month"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("日报交接省略 bizDate 时按 BatchTimezoneProvider 默认业务时区解析当日，跨 UTC 零点不漂移到前一日")
    void shouldResolveDailyHandoverBizDateUsingBusinessTimezoneAcrossUtcMidnight() throws Exception {
        Instant crossMidnightUtc = Instant.parse("2026-12-16T16:30:00Z");
        Clock utcClock = Clock.fixed(crossMidnightUtc, ZoneOffset.UTC);
        BatchTimezoneProperties tzProps = new BatchTimezoneProperties();
        tzProps.setDefaultZone("Asia/Shanghai");
        BatchTimezoneProvider timezoneProvider = new BatchTimezoneProvider(tzProps);

        @SuppressWarnings("unchecked")
        ObjectProvider<BatchTimezoneProvider> tzObjectProvider = org.mockito.Mockito.mock(ObjectProvider.class);
        when(tzObjectProvider.getIfAvailable()).thenReturn(timezoneProvider);
        when(clockProvider.getIfAvailable(any())).thenReturn(utcClock);
        when(tenantIdResolver.resolveTenant("ta")).thenReturn("ta");
        authenticate("auditor-1", "ta", Set.of("ROLE_AUDITOR"));

        ConsoleResponseFactory responseFactory = new ConsoleResponseFactory(requestMetadataResolver);
        ConsoleApiExceptionHandler exceptionHandler = ConsoleApiExceptionHandler.forStandaloneTest(responseFactory);
        MockMvc tzMockMvc = MockMvcBuilders.standaloneSetup(new ConsoleAiDiagnosisController(
                        orchestrator,
                        tenantIdResolver,
                        responseFactory,
                        clockProvider,
                        governanceServiceProvider,
                        tzObjectProvider))
                .setControllerAdvice(exceptionHandler)
                .build();

        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.DAILY_HANDOVER,
                "S-tz-1",
                crossMidnightUtc,
                crossMidnightUtc.plusSeconds(60),
                List.of(),
                List.of(),
                List.of());
        when(orchestrator.diagnoseFacts(any(DiagnosisRequest.class)))
                .thenReturn(new DiagnosisOutcome(snapshot, List.of(), List.of(), false, null, false));

        tzMockMvc
                .perform(
                        get("/api/console/ops/daily-handover/diagnosis-harness").param("tenantId", "ta"))
                .andExpect(status().isOk());

        tzMockMvc
                .perform(get("/api/console/ops/daily-handover/diagnosis-harness")
                        .param("tenantId", "ta")
                        .param("bizDate", "2026-12-16"))
                .andExpect(status().isOk());

        ArgumentCaptor<DiagnosisRequest> captor = ArgumentCaptor.forClass(DiagnosisRequest.class);
        verify(orchestrator, org.mockito.Mockito.times(2)).diagnoseFacts(captor.capture());
        assertThat(captor.getAllValues().get(0).targetId()).isEqualTo(20261217L);
        assertThat(captor.getAllValues().get(1).targetId()).isEqualTo(20261216L);
    }

    private static void authenticate(String username, String tenantId, Set<String> roles) {
        ConsolePrincipal principal = new ConsolePrincipal(username, tenantId, roles);
        List<SimpleGrantedAuthority> authorities =
                roles.stream().map(SimpleGrantedAuthority::new).toList();
        UsernamePasswordAuthenticationToken token =
                new UsernamePasswordAuthenticationToken(principal, "n/a", authorities);
        SecurityContextHolder.getContext().setAuthentication(token);
    }
}
