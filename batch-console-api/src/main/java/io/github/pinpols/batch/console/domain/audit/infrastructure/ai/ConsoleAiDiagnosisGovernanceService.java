package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisSnapshotRegistry;
import io.github.pinpols.batch.console.domain.audit.application.ConsoleAiDiagnosisGovernanceUseCase;
import io.github.pinpols.batch.console.domain.audit.application.contract.request.ConsoleAiDiagnosisFeedbackRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisFeedbackResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse.AuditDecisionOverview;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse.CostOverview;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse.DecisionCount;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse.FeedbackQualityOverview;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse.ReasonFeedbackCount;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse.ScenarioFeedbackCount;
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

/**
 * Console AI 诊断反馈落库与单租户治理聚合服务（H10 / H11）。
 *
 * <p>严格按当前认证租户隔离：只查询当前租户的月度费用估算、诊断反馈计数与审计决策计数，不返回任何提示正文、技能路由或跨租户指标。
 */
@Service
public class ConsoleAiDiagnosisGovernanceService implements ConsoleAiDiagnosisGovernanceUseCase {

    private static final Set<DiagnosisFeedbackReasonCode> HELPFUL_REASONS = EnumSet.of(
            DiagnosisFeedbackReasonCode.ACCURATE_ROOT_CAUSE,
            DiagnosisFeedbackReasonCode.USEFUL_CHECK_ORDER,
            DiagnosisFeedbackReasonCode.OTHER);
    private static final Set<DiagnosisFeedbackReasonCode> NOT_HELPFUL_REASONS = EnumSet.of(
            DiagnosisFeedbackReasonCode.MISSED_EVIDENCE,
            DiagnosisFeedbackReasonCode.INCORRECT_RANKING,
            DiagnosisFeedbackReasonCode.STALE_SNAPSHOT,
            DiagnosisFeedbackReasonCode.OTHER);
    private static final Set<String> CONFIG_FEEDBACK_ROLES =
            Set.of(ConsoleRoles.ADMIN, ConsoleRoles.TENANT_ADMIN, ConsoleRoles.AUDITOR);

    private final ConsoleAiDiagnosisFeedbackMapper feedbackMapper;
    private final ConsoleAiAuditLogMapper auditLogMapper;
    private final ConsoleAiCostService costService;
    private final Clock clock;
    private final ConsoleAiDiagnosisSnapshotRegistry snapshotRegistry;

    public ConsoleAiDiagnosisGovernanceService(
            ConsoleAiDiagnosisFeedbackMapper feedbackMapper,
            ConsoleAiAuditLogMapper auditLogMapper,
            ObjectProvider<ConsoleAiCostService> costServiceProvider,
            ObjectProvider<Clock> clockProvider) {
        this(feedbackMapper, auditLogMapper, costServiceProvider, clockProvider, null);
    }

    @Autowired
    public ConsoleAiDiagnosisGovernanceService(
            ConsoleAiDiagnosisFeedbackMapper feedbackMapper,
            ConsoleAiAuditLogMapper auditLogMapper,
            ObjectProvider<ConsoleAiCostService> costServiceProvider,
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<ConsoleAiDiagnosisSnapshotRegistry> snapshotRegistryProvider) {
        this.feedbackMapper = Objects.requireNonNull(feedbackMapper, "feedbackMapper must not be null");
        this.auditLogMapper = Objects.requireNonNull(auditLogMapper, "auditLogMapper must not be null");
        this.costService = costServiceProvider == null ? null : costServiceProvider.getIfAvailable();
        this.clock = clockProvider == null ? Clock.systemUTC() : clockProvider.getIfAvailable(Clock::systemUTC);
        ConsoleAiDiagnosisSnapshotRegistry resolvedRegistry =
                snapshotRegistryProvider == null ? null : snapshotRegistryProvider.getIfAvailable();
        this.snapshotRegistry = resolvedRegistry == null ? ConsoleAiDiagnosisSnapshotRegistry.NOOP : resolvedRegistry;
    }

    @Override
    @Transactional
    public ConsoleAiDiagnosisFeedbackResponse recordFeedback(
            String tenantId, String operatorId, Set<String> actorRoles, ConsoleAiDiagnosisFeedbackRequest request) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(operatorId, "operatorId must not be null");
        Objects.requireNonNull(request, "request must not be null");
        validateFeedbackContract(request, actorRoles);
        feedbackMapper.setTenantContext(tenantId);
        // R5: 模型调用与降级标志以服务端诊断快照登记记录为准，不信任客户端上报值，防止治理统计口径失真。
        // 登记表启用时，未命中服务端快照（含缓存缺失、过期或伪造引用）严格 fail-closed 拒绝，避免以 false/false 写入造成统计偏差。
        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact serverFact =
                snapshotRegistry.find(tenantId, request.snapshotRef()).orElse(null);
        if (snapshotRegistry.isEnabled() && serverFact == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.common.invalid_argument");
        }
        boolean authoritativeModelInvoked = serverFact != null && serverFact.modelInvoked();
        boolean authoritativeDegraded = serverFact != null && serverFact.degraded();
        ConsoleAiDiagnosisFeedbackEntity entity = ConsoleAiDiagnosisFeedbackEntity.builder()
                .tenantId(tenantId)
                .operatorId(operatorId)
                .scenario(request.scenario().name())
                .targetType(request.targetType().name())
                .snapshotRef(request.snapshotRef())
                .rating(request.rating().name())
                .reasonCode(request.reasonCode().name())
                .modelInvoked(authoritativeModelInvoked)
                .degraded(authoritativeDegraded)
                .build();
        feedbackMapper.upsert(entity);
        return new ConsoleAiDiagnosisFeedbackResponse(
                true, request.snapshotRef(), request.rating(), request.reasonCode(), Instant.now(clock));
    }

    private static void validateFeedbackContract(ConsoleAiDiagnosisFeedbackRequest request, Set<String> actorRoles) {
        if (!isValidScenarioTargetPair(request.scenario(), request.targetType())) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.common.invalid_argument");
        }
        if (!isValidRatingReasonPair(request.rating(), request.reasonCode())) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.common.invalid_argument");
        }
        if (request.scenario() == DiagnosisScenario.CONFIG_RELEASE_DIFF) {
            boolean allowed = actorRoles != null && actorRoles.stream().anyMatch(CONFIG_FEEDBACK_ROLES::contains);
            if (!allowed) {
                throw BizException.of(ResultCode.FORBIDDEN, "error.common.forbidden");
            }
        }
    }

    private static boolean isValidScenarioTargetPair(DiagnosisScenario scenario, DiagnosisTargetType targetType) {
        if (scenario == null || targetType == null) {
            return false;
        }
        return switch (scenario) {
            case JOB_FAILED, JOB_STUCK -> targetType == DiagnosisTargetType.JOB_INSTANCE;
            case WORKFLOW_RUN -> targetType == DiagnosisTargetType.WORKFLOW_RUN;
            case DEAD_LETTER -> targetType == DiagnosisTargetType.DEAD_LETTER;
            case FILE_PIPELINE -> targetType == DiagnosisTargetType.FILE_RECORD;
            case CONFIG_RELEASE_DIFF -> targetType == DiagnosisTargetType.CONFIG_RELEASE;
            case DAILY_HANDOVER -> targetType == DiagnosisTargetType.DAILY_REPORT;
        };
    }

    private static boolean isValidRatingReasonPair(
            DiagnosisFeedbackRating rating, DiagnosisFeedbackReasonCode reasonCode) {
        if (rating == null || reasonCode == null) {
            return false;
        }
        return rating == DiagnosisFeedbackRating.HELPFUL
                ? HELPFUL_REASONS.contains(reasonCode)
                : NOT_HELPFUL_REASONS.contains(reasonCode);
    }

    @Override
    @Transactional(readOnly = true)
    public ConsoleAiDiagnosisSummaryResponse summarizeGovernance(String tenantId, YearMonth month) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        YearMonth effectiveMonth = month == null ? YearMonth.now(clock.withZone(ZoneOffset.UTC)) : month;
        OffsetDateTime fromTime = effectiveMonth.atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime toTime =
                effectiveMonth.plusMonths(1).atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC);

        CostOverview costOverview = buildCostOverview(tenantId, effectiveMonth);
        FeedbackQualityOverview feedbackOverview = buildFeedbackOverview(tenantId, fromTime, toTime);
        AuditDecisionOverview auditOverview = buildAuditOverview(tenantId, fromTime, toTime);
        return new ConsoleAiDiagnosisSummaryResponse(
                effectiveMonth.toString(), costOverview, feedbackOverview, auditOverview);
    }

    private CostOverview buildCostOverview(String tenantId, YearMonth month) {
        if (costService == null) {
            return new CostOverview(
                    month.toString(),
                    0L,
                    0L,
                    0L,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    CostOverview.COST_BASIS_ESTIMATED);
        }
        ConsoleAiCostService.CostSummary summary = costService.summary(tenantId, month);
        return new CostOverview(
                summary.month().toString(),
                summary.requestCount(),
                summary.promptTokens(),
                summary.completionTokens(),
                summary.estimatedCostUsd(),
                summary.reservedCostUsd(),
                summary.monthlyBudgetUsd(),
                CostOverview.COST_BASIS_ESTIMATED);
    }

    private FeedbackQualityOverview buildFeedbackOverview(
            String tenantId, OffsetDateTime fromTime, OffsetDateTime toTime) {
        feedbackMapper.setTenantContext(tenantId);
        List<ConsoleAiDiagnosisFeedbackScenarioStatView> scenarioRows =
                feedbackMapper.selectScenarioStats(tenantId, fromTime, toTime);
        List<ConsoleAiDiagnosisFeedbackReasonStatView> reasonRows =
                feedbackMapper.selectReasonStats(tenantId, fromTime, toTime);

        long total = 0L;
        long helpful = 0L;
        long notHelpful = 0L;
        long modelInvoked = 0L;
        long degraded = 0L;
        for (ConsoleAiDiagnosisFeedbackScenarioStatView row : scenarioRows) {
            total += row.totalFeedback();
            helpful += row.helpfulCount();
            notHelpful += row.notHelpfulCount();
            modelInvoked += row.modelInvokedCount();
            degraded += row.degradedCount();
        }
        Double helpfulRate = total > 0L ? (double) helpful / (double) total : null;

        List<ScenarioFeedbackCount> byScenario = scenarioRows.stream()
                .map(row -> new ScenarioFeedbackCount(
                        row.scenario(),
                        row.totalFeedback(),
                        row.helpfulCount(),
                        row.notHelpfulCount(),
                        row.modelInvokedCount(),
                        row.degradedCount()))
                .toList();
        List<ReasonFeedbackCount> topReasons = reasonRows.stream()
                .map(row -> new ReasonFeedbackCount(row.reasonCode(), row.count()))
                .toList();
        return new FeedbackQualityOverview(
                total, helpful, notHelpful, helpfulRate, modelInvoked, degraded, byScenario, topReasons);
    }

    private AuditDecisionOverview buildAuditOverview(String tenantId, OffsetDateTime fromTime, OffsetDateTime toTime) {
        auditLogMapper.setTenantContext(tenantId);
        List<ConsoleAiAuditDecisionCountView> rows =
                auditLogMapper.selectMonthlyDecisionCounts(tenantId, fromTime, toTime);

        long total = 0L;
        long approved = 0L;
        long rejected = 0L;
        long failed = 0L;
        for (ConsoleAiAuditDecisionCountView row : rows) {
            long count = row.count();
            total += count;
            String decision = row.promptDecision();
            if ("APPROVED".equals(decision)) {
                approved += count;
            } else if ("FAILED".equals(decision)) {
                failed += count;
            } else if (decision != null && decision.startsWith("REJECTED_")) {
                rejected += count;
            }
        }
        List<DecisionCount> byDecision = rows.stream()
                .map(row -> new DecisionCount(row.promptDecision(), row.count()))
                .toList();
        return new AuditDecisionOverview(total, approved, rejected, failed, byDecision);
    }
}
