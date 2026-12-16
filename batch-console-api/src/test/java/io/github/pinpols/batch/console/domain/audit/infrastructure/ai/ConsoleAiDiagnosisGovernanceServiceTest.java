package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.audit.application.contract.request.ConsoleAiDiagnosisFeedbackRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisFeedbackResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackRating;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackReasonCode;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiDiagnosisFeedbackEntity;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiAuditLogMapper;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiDiagnosisFeedbackMapper;
import io.github.pinpols.batch.console.domain.audit.view.ConsoleAiAuditDecisionCountView;
import io.github.pinpols.batch.console.domain.audit.view.ConsoleAiDiagnosisFeedbackReasonStatView;
import io.github.pinpols.batch.console.domain.audit.view.ConsoleAiDiagnosisFeedbackScenarioStatView;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;

@DisplayName("H10 诊断反馈与 H11 单租户治理聚合服务测试")
class ConsoleAiDiagnosisGovernanceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T bean) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(bean);
        when(provider.getIfAvailable(any())).thenReturn(bean);
        return provider;
    }

    @Test
    @DisplayName("H10: 提交反馈先设置租户 RLS 上下文并仅持久化受控枚举与脱敏快照引用")
    void shouldSetTenantContextAndUpsertControlledFeedback() {
        ConsoleAiDiagnosisFeedbackMapper feedbackMapper = mock(ConsoleAiDiagnosisFeedbackMapper.class);
        ConsoleAiAuditLogMapper auditLogMapper = mock(ConsoleAiAuditLogMapper.class);
        ConsoleAiDiagnosisGovernanceService service = new ConsoleAiDiagnosisGovernanceService(
                feedbackMapper, auditLogMapper, providerOf(null), providerOf(FIXED_CLOCK));

        ConsoleAiDiagnosisFeedbackRequest request = new ConsoleAiDiagnosisFeedbackRequest(
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                "S-abcdef012345",
                DiagnosisFeedbackRating.HELPFUL,
                DiagnosisFeedbackReasonCode.ACCURATE_ROOT_CAUSE,
                true,
                false);

        ConsoleAiDiagnosisFeedbackResponse response =
                service.recordFeedback("ta", "op-1", Set.of(ConsoleRoles.ADMIN), request);
        assertThat(response.recorded()).isTrue();
        assertThat(response.snapshotRef()).isEqualTo("S-abcdef012345");
        assertThat(response.rating()).isEqualTo(DiagnosisFeedbackRating.HELPFUL);
        assertThat(response.recordedAt()).isEqualTo(NOW);

        verify(feedbackMapper).setTenantContext("ta");
        ArgumentCaptor<ConsoleAiDiagnosisFeedbackEntity> captor =
                ArgumentCaptor.forClass(ConsoleAiDiagnosisFeedbackEntity.class);
        verify(feedbackMapper).upsert(captor.capture());
        ConsoleAiDiagnosisFeedbackEntity saved = captor.getValue();
        assertThat(saved.getTenantId()).isEqualTo("ta");
        assertThat(saved.getOperatorId()).isEqualTo("op-1");
        assertThat(saved.getScenario()).isEqualTo("JOB_FAILED");
        assertThat(saved.getReasonCode()).isEqualTo("ACCURATE_ROOT_CAUSE");
    }

    @Test
    @DisplayName("H10: 拒绝非法的场景/目标配对、评级/原因配对及越权角色提交配置差异反馈")
    void shouldRejectInvalidScenarioTargetRatingReasonAndUnauthorizedConfigFeedback() {
        ConsoleAiDiagnosisFeedbackMapper feedbackMapper = mock(ConsoleAiDiagnosisFeedbackMapper.class);
        ConsoleAiAuditLogMapper auditLogMapper = mock(ConsoleAiAuditLogMapper.class);
        ConsoleAiDiagnosisGovernanceService service = new ConsoleAiDiagnosisGovernanceService(
                feedbackMapper, auditLogMapper, providerOf(null), providerOf(FIXED_CLOCK));

        ConsoleAiDiagnosisFeedbackRequest badTarget = new ConsoleAiDiagnosisFeedbackRequest(
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.DAILY_REPORT,
                "S-bad-target",
                DiagnosisFeedbackRating.HELPFUL,
                DiagnosisFeedbackReasonCode.ACCURATE_ROOT_CAUSE,
                false,
                false);
        assertThatThrownBy(() -> service.recordFeedback("ta", "op-1", Set.of(ConsoleRoles.ADMIN), badTarget))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ResultCode.INVALID_ARGUMENT);

        ConsoleAiDiagnosisFeedbackRequest badReason = new ConsoleAiDiagnosisFeedbackRequest(
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                "S-bad-reason",
                DiagnosisFeedbackRating.HELPFUL,
                DiagnosisFeedbackReasonCode.INCORRECT_RANKING,
                true,
                false);
        assertThatThrownBy(() -> service.recordFeedback("ta", "op-1", Set.of(ConsoleRoles.ADMIN), badReason))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ResultCode.INVALID_ARGUMENT);

        ConsoleAiDiagnosisFeedbackRequest unauthorizedConfig = new ConsoleAiDiagnosisFeedbackRequest(
                DiagnosisScenario.CONFIG_RELEASE_DIFF,
                DiagnosisTargetType.CONFIG_RELEASE,
                "S-cfg-1",
                DiagnosisFeedbackRating.HELPFUL,
                DiagnosisFeedbackReasonCode.ACCURATE_ROOT_CAUSE,
                false,
                false);
        assertThatThrownBy(
                        () -> service.recordFeedback("ta", "u1", Set.of(ConsoleRoles.TENANT_USER), unauthorizedConfig))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ResultCode.FORBIDDEN);

        verify(feedbackMapper, never()).upsert(any());
    }

    @Test
    @DisplayName("H11: 治理汇总仅聚合当前租户的估算成本、反馈质量与审计决策计数")
    void shouldAggregateTenantScopedCostQualityAndAuditDecisions() {
        ConsoleAiDiagnosisFeedbackMapper feedbackMapper = mock(ConsoleAiDiagnosisFeedbackMapper.class);
        ConsoleAiAuditLogMapper auditLogMapper = mock(ConsoleAiAuditLogMapper.class);
        ConsoleAiCostService costService = mock(ConsoleAiCostService.class);

        YearMonth month = YearMonth.of(2026, 12);
        when(costService.summary("ta", month))
                .thenReturn(new ConsoleAiCostService.CostSummary(
                        month,
                        18L,
                        12000L,
                        3500L,
                        new BigDecimal("0.42000000"),
                        new BigDecimal("0.05000000"),
                        new BigDecimal("25.00000000")));
        when(feedbackMapper.selectScenarioStats(eq("ta"), any(), any()))
                .thenReturn(List.of(
                        new ConsoleAiDiagnosisFeedbackScenarioStatView("JOB_FAILED", 8L, 6L, 2L, 3L, 1L),
                        new ConsoleAiDiagnosisFeedbackScenarioStatView("CONFIG_RELEASE_DIFF", 2L, 2L, 0L, 0L, 0L)));
        when(feedbackMapper.selectReasonStats(eq("ta"), any(), any()))
                .thenReturn(List.of(
                        new ConsoleAiDiagnosisFeedbackReasonStatView("ACCURATE_ROOT_CAUSE", 6L),
                        new ConsoleAiDiagnosisFeedbackReasonStatView("MISSED_EVIDENCE", 2L)));
        when(auditLogMapper.selectMonthlyDecisionCounts(eq("ta"), any(), any()))
                .thenReturn(List.of(
                        new ConsoleAiAuditDecisionCountView("APPROVED", 14L),
                        new ConsoleAiAuditDecisionCountView("REJECTED_SCOPE", 3L),
                        new ConsoleAiAuditDecisionCountView("FAILED", 1L)));

        ConsoleAiDiagnosisGovernanceService service = new ConsoleAiDiagnosisGovernanceService(
                feedbackMapper, auditLogMapper, providerOf(costService), providerOf(FIXED_CLOCK));

        ConsoleAiDiagnosisSummaryResponse summary = service.summarizeGovernance("ta", month);
        assertThat(summary.month()).isEqualTo("2026-12");
        assertThat(summary.cost().costBasis()).isEqualTo("ESTIMATED_LOCAL_RATE");
        assertThat(summary.cost().requestCount()).isEqualTo(18L);
        assertThat(summary.feedback().totalFeedback()).isEqualTo(10L);
        assertThat(summary.feedback().helpfulCount()).isEqualTo(8L);
        assertThat(summary.feedback().helpfulRate()).isEqualTo(0.8d);
        assertThat(summary.feedback().degradedCount()).isEqualTo(1L);
        assertThat(summary.audit().totalEvents()).isEqualTo(18L);
        assertThat(summary.audit().approvedCount()).isEqualTo(14L);
        assertThat(summary.audit().rejectedCount()).isEqualTo(3L);
        assertThat(summary.audit().failedCount()).isEqualTo(1L);

        verify(feedbackMapper).setTenantContext("ta");
        verify(auditLogMapper).setTenantContext("ta");
    }
}
