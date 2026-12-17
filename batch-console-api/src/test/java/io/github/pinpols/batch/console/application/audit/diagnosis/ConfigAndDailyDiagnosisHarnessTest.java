package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.config.BatchTimezoneProperties;
import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.application.config.ConfigReleaseApplyService;
import io.github.pinpols.batch.console.application.config.ConsoleConfigApplicationService;
import io.github.pinpols.batch.console.application.contract.response.config.ConfigReleaseDiffResponse;
import io.github.pinpols.batch.console.application.contract.response.config.ConsoleConfigReleaseResponse;
import io.github.pinpols.batch.console.application.ops.ConsoleOpsSummaryPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFactCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.BuiltInDiagnosisKnowledgeCatalog;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DefaultDiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisCheckCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisFindingCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.observability.application.progress.DailyProgressQueryService;
import io.github.pinpols.batch.console.domain.observability.application.progress.DailyProgressResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;

@DisplayName("H08 配置差异/Dry-Run 与 H09 运行日报交接确定性诊断 Harness 测试")
class ConfigAndDailyDiagnosisHarnessTest {

    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T bean) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(bean);
        return provider;
    }

    private DefaultConsoleAiDiagnosisOrchestrator buildOrchestrator(
            ConsoleConfigApplicationService configService,
            ConfigReleaseApplyService applyService,
            DailyProgressQueryService dailyProgressService,
            ConsoleOpsSummaryPort opsSummaryPort) {
        DefaultDiagnosisAuthorizationPort authPort =
                new DefaultDiagnosisAuthorizationPort(null, providerOf(configService));
        DefaultDiagnosisFactCollector factCollector = new DefaultDiagnosisFactCollector(
                null,
                null,
                providerOf(configService),
                providerOf(applyService),
                providerOf(dailyProgressService),
                providerOf(opsSummaryPort),
                FIXED_CLOCK);
        return new DefaultConsoleAiDiagnosisOrchestrator(
                authPort,
                factCollector,
                new DefaultDiagnosisRuleEvaluator(),
                BuiltInDiagnosisKnowledgeCatalog.defaultMatcher(),
                new DiagnosisProjectionBuilder(),
                new FailClosedDiagnosisOutboundGate(),
                new DisabledDiagnosisRankingAdapter(),
                new DiagnosisRankingValidator(),
                FIXED_CLOCK);
    }

    @Test
    @DisplayName("H08: 配置发布差异含 dry-run 失败、重启窗口与灰度变化时产出必查项且脱敏投影零泄露载荷")
    void shouldDiagnoseConfigReleaseDiffWithDryRunFailureAndRedactRawPayload() {
        ConsoleConfigApplicationService configService = mock(ConsoleConfigApplicationService.class);
        ConfigReleaseApplyService applyService = mock(ConfigReleaseApplyService.class);

        ConsoleConfigReleaseResponse releaseB = ConsoleConfigReleaseResponse.builder()
                .id(202L)
                .tenantId("ta")
                .configType("JOB_DEFINITION")
                .configKey("TA_IMPORT_CUSTOMER")
                .configStatus("PENDING_APPROVAL")
                .versionNo(3)
                .activationMode("RESTART_REQUIRED")
                .restartRequired(true)
                .applyConfirmationStatus("PENDING")
                .configPayloadJson("{\"secretToken\":\"SHOULD_NEVER_LEAK\"}")
                .build();
        ConsoleConfigReleaseResponse releaseA = ConsoleConfigReleaseResponse.builder()
                .id(201L)
                .tenantId("ta")
                .configType("JOB_DEFINITION")
                .configKey("TA_IMPORT_CUSTOMER")
                .configStatus("PUBLISHED")
                .versionNo(2)
                .build();

        when(configService.configReleaseDetail("ta", 202L)).thenReturn(releaseB);
        when(configService.configReleaseDetail("ta", 201L)).thenReturn(releaseA);
        when(configService.diffConfigReleases("ta", 201L, 202L))
                .thenReturn(new ConfigReleaseDiffResponse(releaseA, releaseB, true, null, null, true, true));
        doThrow(BizException.of(ResultCode.INVALID_ARGUMENT, "invalid payload"))
                .when(applyService)
                .validate("JOB_DEFINITION", "TA_IMPORT_CUSTOMER", releaseB.configPayloadJson());

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = buildOrchestrator(configService, applyService, null, null);
        DiagnosisRequest request = new DiagnosisRequest(
                "ta",
                "admin",
                Set.of(ConsoleRoles.TENANT_ADMIN),
                DiagnosisScenario.CONFIG_RELEASE_DIFF,
                DiagnosisTargetType.CONFIG_RELEASE,
                202L,
                NOW,
                201L);

        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(request);
        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.modelInvoked()).isFalse();
        assertThat(outcome.snapshot().findings())
                .extracting("code")
                .contains(
                        DiagnosisFindingCodes.CONFIG_DRY_RUN_VALIDATION_FAILED,
                        DiagnosisFindingCodes.CONFIG_RESTART_WINDOW_REQUIRED,
                        DiagnosisFindingCodes.CONFIG_GRAY_SCOPE_CHANGED,
                        DiagnosisFindingCodes.CONFIG_PAYLOAD_MODIFIED,
                        DiagnosisFindingCodes.CONFIG_APPLY_UNCONFIRMED);
        assertThat(outcome.orderedChecks())
                .extracting("code")
                .contains(
                        DiagnosisCheckCodes.INSPECT_CONFIG_DRY_RUN_VALIDATION,
                        DiagnosisCheckCodes.VERIFY_CONFIG_RESTART_WINDOW);
        assertThat(outcome.matchedKnowledgeRefs())
                .contains(
                        BuiltInDiagnosisKnowledgeCatalog.KB_11_CONFIG_DRY_RUN_FAILED,
                        BuiltInDiagnosisKnowledgeCatalog.KB_11_CONFIG_RESTART_WINDOW,
                        BuiltInDiagnosisKnowledgeCatalog.KB_11_CONFIG_GRAY_SCOPE);

        RedactedDiagnosisProjection projection =
                new DiagnosisProjectionBuilder().build(outcome.snapshot(), outcome.matchedKnowledgeRefs());
        assertThat(projection.toString()).doesNotContain("SHOULD_NEVER_LEAK");
        assertThat(projection.facts())
                .extracting("code")
                .contains(
                        DiagnosisFactCodes.CONFIG_DRY_RUN_VALIDATION_PASSED,
                        DiagnosisFactCodes.CONFIG_RESTART_REQUIRED,
                        DiagnosisFactCodes.CONFIG_GRAY_SCOPE_CHANGED);
    }

    @Test
    @DisplayName("H08: 普通租户用户或跨租户对比单号时 fail-closed 拒绝且不泄露存在性")
    void shouldDenyConfigReleaseDiagnosisForUnauthorizedRoleOrCrossTenant() {
        ConsoleConfigApplicationService configService = mock(ConsoleConfigApplicationService.class);
        ConsoleConfigReleaseResponse releaseTa = ConsoleConfigReleaseResponse.builder()
                .id(202L)
                .tenantId("ta")
                .configType("JOB_DEFINITION")
                .configKey("TA_IMPORT_CUSTOMER")
                .build();
        ConsoleConfigReleaseResponse releaseTb = ConsoleConfigReleaseResponse.builder()
                .id(999L)
                .tenantId("tb")
                .configType("JOB_DEFINITION")
                .configKey("TB_JOB")
                .build();
        when(configService.configReleaseDetail("ta", 202L)).thenReturn(releaseTa);
        when(configService.configReleaseDetail("ta", 999L)).thenReturn(releaseTb);

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = buildOrchestrator(configService, null, null, null);

        DiagnosisRequest tenantUserReq = new DiagnosisRequest(
                "ta",
                "u1",
                Set.of(ConsoleRoles.TENANT_USER),
                DiagnosisScenario.CONFIG_RELEASE_DIFF,
                DiagnosisTargetType.CONFIG_RELEASE,
                202L,
                NOW,
                null);
        assertThat(orchestrator.diagnoseFacts(tenantUserReq).snapshot()).isNull();

        DiagnosisRequest crossTenantDiffReq = new DiagnosisRequest(
                "ta",
                "admin",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.CONFIG_RELEASE_DIFF,
                DiagnosisTargetType.CONFIG_RELEASE,
                202L,
                NOW,
                999L);
        assertThat(orchestrator.diagnoseFacts(crossTenantDiffReq).snapshot()).isNull();
    }

    @Test
    @DisplayName("H09: 运行日报交接场景聚合覆盖率、失败作业、严重告警、SLA 与 Outbox 故障")
    void shouldDiagnoseDailyHandoverWithAnomaliesAndNominalState() {
        DailyProgressQueryService dailyProgressService = mock(DailyProgressQueryService.class);
        ConsoleOpsSummaryPort opsSummaryPort = mock(ConsoleOpsSummaryPort.class);

        LocalDate bizDate = LocalDate.of(2026, 12, 16);
        when(dailyProgressService.queryAuthorized("ta", bizDate))
                .thenReturn(new DailyProgressResponse(
                        "ta",
                        bizDate,
                        NOW,
                        List.of(
                                new DailyProgressResponse.StatusCount("JOB_INSTANCE", "FAILED", 3L),
                                new DailyProgressResponse.StatusCount("JOB_INSTANCE", "PARTIAL_FAILED", 1L),
                                new DailyProgressResponse.StatusCount("JOB_INSTANCE", "RUNNING", 3L)),
                        new DailyProgressResponse.Coverage(24L, 3L)));
        when(opsSummaryPort.summary("ta"))
                .thenReturn(ConsoleOpsSummaryResponse.builder()
                        .tenantId("ta")
                        .criticalAlerts(2L)
                        .openAlerts(5L)
                        .failedJobs(4L)
                        .runningJobs(3L)
                        .slaBreaches(1L)
                        .pendingApprovals(2L)
                        .offlineWorkers(1L)
                        .outboxDeliveryFailures(3L)
                        .build());

        DefaultConsoleAiDiagnosisOrchestrator orchestrator =
                buildOrchestrator(null, null, dailyProgressService, opsSummaryPort);
        DiagnosisRequest request = new DiagnosisRequest(
                "ta",
                "auditor",
                Set.of(ConsoleRoles.AUDITOR),
                DiagnosisScenario.DAILY_HANDOVER,
                DiagnosisTargetType.DAILY_REPORT,
                20261216L,
                NOW,
                null);

        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(request);
        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.modelInvoked()).isFalse();
        assertThat(outcome.snapshot().findings())
                .extracting("code")
                .contains(
                        DiagnosisFindingCodes.DAILY_CRITICAL_ALERTS_OPEN,
                        DiagnosisFindingCodes.DAILY_FAILED_JOBS_PRESENT,
                        DiagnosisFindingCodes.DAILY_SLA_BREACHES_PRESENT,
                        DiagnosisFindingCodes.DAILY_UNCOVERED_DEFINITIONS_PRESENT,
                        DiagnosisFindingCodes.DAILY_OUTBOX_FAILURES_PRESENT,
                        DiagnosisFindingCodes.DAILY_PENDING_APPROVALS_PRESENT,
                        DiagnosisFindingCodes.DAILY_OFFLINE_WORKERS_PRESENT);
        assertThat(outcome.matchedKnowledgeRefs())
                .contains(
                        BuiltInDiagnosisKnowledgeCatalog.KB_12_DAILY_CRITICAL_ALERTS,
                        BuiltInDiagnosisKnowledgeCatalog.KB_12_DAILY_FAILED_AND_SLA,
                        BuiltInDiagnosisKnowledgeCatalog.KB_12_DAILY_UNCOVERED_SCHEDULE,
                        BuiltInDiagnosisKnowledgeCatalog.KB_12_DAILY_OUTBOX_AND_WORKERS);

        // 平稳运行日应产出 DAILY_HANDOVER_NOMINAL
        when(dailyProgressService.queryAuthorized("ta", bizDate))
                .thenReturn(new DailyProgressResponse(
                        "ta", bizDate, NOW, List.of(), new DailyProgressResponse.Coverage(24L, 0L)));
        when(opsSummaryPort.summary("ta"))
                .thenReturn(ConsoleOpsSummaryResponse.builder().tenantId("ta").build());

        DiagnosisOutcome nominal = orchestrator.diagnoseFacts(request);
        assertThat(nominal.snapshot()).isNotNull();
        assertThat(nominal.snapshot().findings())
                .extracting("code")
                .containsExactly(DiagnosisFindingCodes.DAILY_HANDOVER_NOMINAL);
        assertThat(nominal.orderedChecks())
                .extracting("code")
                .containsExactly(DiagnosisCheckCodes.CONFIRM_DAILY_HANDOVER_SUMMARY);

        // 历史业务日按 bizDate 统计失败作业，且不被当日实时全局告警/Worker/Outbox 污染
        LocalDate historicalDate = LocalDate.of(2026, 12, 15);
        when(dailyProgressService.queryAuthorized("ta", historicalDate))
                .thenReturn(new DailyProgressResponse(
                        "ta", historicalDate, NOW, List.of(), new DailyProgressResponse.Coverage(24L, 0L)));
        when(opsSummaryPort.summary("ta"))
                .thenReturn(ConsoleOpsSummaryResponse.builder()
                        .tenantId("ta")
                        .failedJobs(9L)
                        .criticalAlerts(3L)
                        .outboxDeliveryFailures(5L)
                        .build());
        DiagnosisRequest historicalReq = new DiagnosisRequest(
                "ta",
                "auditor",
                Set.of(ConsoleRoles.AUDITOR),
                DiagnosisScenario.DAILY_HANDOVER,
                DiagnosisTargetType.DAILY_REPORT,
                20261215L,
                NOW,
                null);
        DiagnosisOutcome historicalOutcome = orchestrator.diagnoseFacts(historicalReq);
        assertThat(historicalOutcome.snapshot()).isNotNull();
        assertThat(historicalOutcome.snapshot().findings())
                .extracting("code")
                .containsExactly(DiagnosisFindingCodes.DAILY_HANDOVER_NOMINAL);
    }

    @Test
    @DisplayName("H09: 跨 UTC 零点（2026-12-16T16:30Z = 2026-12-17T00:30+08:00）按业务时区区分当日与昨日日报")
    void shouldUseBusinessTimezoneForCurrentVsYesterdayDailyHandoverAcrossUtcMidnight() {
        Instant crossMidnightUtc = Instant.parse("2026-12-16T16:30:00Z");
        Clock utcClock = Clock.fixed(crossMidnightUtc, ZoneOffset.UTC);
        BatchTimezoneProperties tzProps = new BatchTimezoneProperties();
        tzProps.setDefaultZone("Asia/Shanghai");
        BatchTimezoneProvider timezoneProvider = new BatchTimezoneProvider(tzProps);

        DailyProgressQueryService dailyProgressService = mock(DailyProgressQueryService.class);
        ConsoleOpsSummaryPort opsSummaryPort = mock(ConsoleOpsSummaryPort.class);

        LocalDate todayShanghai = LocalDate.of(2026, 12, 17);
        LocalDate yesterdayShanghai = LocalDate.of(2026, 12, 16);
        when(dailyProgressService.queryAuthorized("ta", todayShanghai))
                .thenReturn(new DailyProgressResponse(
                        "ta", todayShanghai, crossMidnightUtc, List.of(), new DailyProgressResponse.Coverage(10L, 0L)));
        when(dailyProgressService.queryAuthorized("ta", yesterdayShanghai))
                .thenReturn(new DailyProgressResponse(
                        "ta",
                        yesterdayShanghai,
                        crossMidnightUtc,
                        List.of(),
                        new DailyProgressResponse.Coverage(10L, 0L)));
        when(opsSummaryPort.summary("ta"))
                .thenReturn(ConsoleOpsSummaryResponse.builder()
                        .tenantId("ta")
                        .criticalAlerts(2L)
                        .openAlerts(4L)
                        .build());

        DefaultDiagnosisFactCollector factCollector = new DefaultDiagnosisFactCollector(
                null,
                null,
                null,
                null,
                providerOf(dailyProgressService),
                providerOf(opsSummaryPort),
                providerOf(timezoneProvider),
                utcClock);

        DiagnosisFactCollectionResult todayResult = factCollector.collect(
                new DiagnosisRequest(
                        "ta",
                        "auditor",
                        Set.of(ConsoleRoles.AUDITOR),
                        DiagnosisScenario.DAILY_HANDOVER,
                        DiagnosisTargetType.DAILY_REPORT,
                        20261217L,
                        crossMidnightUtc,
                        null),
                Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));
        assertThat(todayResult.facts())
                .filteredOn(f -> DiagnosisFactCodes.DAILY_CRITICAL_ALERTS.equals(f.code()))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.availability()).isEqualTo(FactAvailability.KNOWN);
                    assertThat(f.value()).isEqualTo("2");
                });

        DiagnosisFactCollectionResult yesterdayResult = factCollector.collect(
                new DiagnosisRequest(
                        "ta",
                        "auditor",
                        Set.of(ConsoleRoles.AUDITOR),
                        DiagnosisScenario.DAILY_HANDOVER,
                        DiagnosisTargetType.DAILY_REPORT,
                        20261216L,
                        crossMidnightUtc,
                        null),
                Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));
        assertThat(yesterdayResult.facts())
                .filteredOn(f -> DiagnosisFactCodes.DAILY_CRITICAL_ALERTS.equals(f.code()))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.availability()).isEqualTo(FactAvailability.NOT_COLLECTED);
                    assertThat(f.value()).isNull();
                });
    }
}
