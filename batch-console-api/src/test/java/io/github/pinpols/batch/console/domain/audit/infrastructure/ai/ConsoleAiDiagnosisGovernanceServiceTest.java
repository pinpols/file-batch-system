package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisSnapshotRegistry;
import io.github.pinpols.batch.console.domain.audit.application.contract.request.ConsoleAiDiagnosisFeedbackRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisFeedbackResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackRating;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackReasonCode;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiDiagnosisFeedbackEntity;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.RedisDiagnosisSnapshotFactStore;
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

    @Test
    @DisplayName("R5: 反馈落库严格采用服务端诊断快照登记的 modelInvoked/degraded，忽略客户端伪造值")
    void shouldUseServerAuthoritativeExecutionFactsInsteadOfClientReportedFlags() {
        ConsoleAiDiagnosisFeedbackMapper feedbackMapper = mock(ConsoleAiDiagnosisFeedbackMapper.class);
        ConsoleAiAuditLogMapper auditLogMapper = mock(ConsoleAiAuditLogMapper.class);
        ConsoleAiDiagnosisSnapshotRegistry registry = new ConsoleAiDiagnosisSnapshotRegistry(FIXED_CLOCK);

        EvidenceSnapshot serverSnapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.JOB_FAILED,
                "S-server-001",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of());
        registry.recordOutcome(
                "ta", new DiagnosisOutcome(serverSnapshot, List.of(), List.of(), true, "DEGRADED", false));

        ConsoleAiDiagnosisGovernanceService service = new ConsoleAiDiagnosisGovernanceService(
                feedbackMapper, auditLogMapper, providerOf(null), providerOf(FIXED_CLOCK), providerOf(registry));

        // 客户端试图伪造 modelInvoked=true, degraded=false，但服务端权威记录为 modelInvoked=false, degraded=true
        ConsoleAiDiagnosisFeedbackRequest forgedForKnown = new ConsoleAiDiagnosisFeedbackRequest(
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                "S-server-001",
                DiagnosisFeedbackRating.HELPFUL,
                DiagnosisFeedbackReasonCode.ACCURATE_ROOT_CAUSE,
                true,
                false);
        service.recordFeedback("ta", "op-1", Set.of(ConsoleRoles.ADMIN), forgedForKnown);

        // 客户端伪造不存在的快照引用，强制落库 false/false
        ConsoleAiDiagnosisFeedbackRequest forgedUnknown = new ConsoleAiDiagnosisFeedbackRequest(
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                "S-forged-999",
                DiagnosisFeedbackRating.HELPFUL,
                DiagnosisFeedbackReasonCode.ACCURATE_ROOT_CAUSE,
                true,
                true);
        service.recordFeedback("ta", "op-1", Set.of(ConsoleRoles.ADMIN), forgedUnknown);

        ArgumentCaptor<ConsoleAiDiagnosisFeedbackEntity> captor =
                ArgumentCaptor.forClass(ConsoleAiDiagnosisFeedbackEntity.class);
        verify(feedbackMapper, times(2)).upsert(captor.capture());
        List<ConsoleAiDiagnosisFeedbackEntity> saved = captor.getAllValues();
        assertThat(saved.get(0).isModelInvoked()).isFalse();
        assertThat(saved.get(0).isDegraded()).isTrue();
        assertThat(saved.get(1).isModelInvoked()).isFalse();
        assertThat(saved.get(1).isDegraded()).isFalse();
    }

    @Test
    @DisplayName("R5-followup: 多副本部署下节点 A 登记的诊断快照执行事实经 Redis 共享给节点 B 反馈治理服务")
    void shouldShareAuthoritativeSnapshotExecutionFactsAcrossReplicasViaRedis() {
        ConcurrentHashMap<String, String> redisBacking = new ConcurrentHashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        doAnswer(inv -> {
                    redisBacking.put(inv.getArgument(0), inv.getArgument(1));
                    return null;
                })
                .when(valueOps)
                .set(anyString(), anyString(), any(Duration.class));
        when(valueOps.get(anyString())).thenAnswer(inv -> redisBacking.get(inv.getArgument(0)));

        RedisDiagnosisSnapshotFactStore sharedStore = new RedisDiagnosisSnapshotFactStore(redisTemplate);
        ConsoleAiDiagnosisSnapshotRegistry nodeARegistry =
                new ConsoleAiDiagnosisSnapshotRegistry(FIXED_CLOCK, sharedStore);
        ConsoleAiDiagnosisSnapshotRegistry nodeBRegistry =
                new ConsoleAiDiagnosisSnapshotRegistry(FIXED_CLOCK, sharedStore);

        EvidenceSnapshot serverSnapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.JOB_FAILED,
                "S-multi-node-001",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of());
        nodeARegistry.recordOutcome(
                "ta", new DiagnosisOutcome(serverSnapshot, List.of(), List.of(), false, null, true));

        ConsoleAiDiagnosisFeedbackMapper feedbackMapper = mock(ConsoleAiDiagnosisFeedbackMapper.class);
        ConsoleAiAuditLogMapper auditLogMapper = mock(ConsoleAiAuditLogMapper.class);
        ConsoleAiDiagnosisGovernanceService nodeBService = new ConsoleAiDiagnosisGovernanceService(
                feedbackMapper, auditLogMapper, providerOf(null), providerOf(FIXED_CLOCK), providerOf(nodeBRegistry));

        // 节点 B 本地缓存为空，且客户端伪造相反标志，应从共享 Redis 读回节点 A 登记的 modelInvoked=true, degraded=false
        ConsoleAiDiagnosisFeedbackRequest request = new ConsoleAiDiagnosisFeedbackRequest(
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                "S-multi-node-001",
                DiagnosisFeedbackRating.HELPFUL,
                DiagnosisFeedbackReasonCode.ACCURATE_ROOT_CAUSE,
                false,
                true);
        nodeBService.recordFeedback("ta", "op-1", Set.of(ConsoleRoles.ADMIN), request);

        ArgumentCaptor<ConsoleAiDiagnosisFeedbackEntity> captor =
                ArgumentCaptor.forClass(ConsoleAiDiagnosisFeedbackEntity.class);
        verify(feedbackMapper).upsert(captor.capture());
        assertThat(captor.getValue().isModelInvoked()).isTrue();
        assertThat(captor.getValue().isDegraded()).isFalse();
    }
}
