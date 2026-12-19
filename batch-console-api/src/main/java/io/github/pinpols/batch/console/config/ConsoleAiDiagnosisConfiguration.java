package io.github.pinpols.batch.console.config;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisMetrics;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisSnapshotRegistry;
import io.github.pinpols.batch.console.application.audit.diagnosis.ControlledDiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultDiagnosisAuthorizationPort;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultDiagnosisFactCollector;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationPort;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisFactCollector;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.audit.diagnosis.FailClosedDiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.config.ConfigReleaseApplyService;
import io.github.pinpols.batch.console.application.config.ConsoleConfigApplicationService;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.application.ops.ConsoleOpsSummaryPort;
import io.github.pinpols.batch.console.domain.audit.command.AiAuditCommand;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.BuiltInDiagnosisKnowledgeCatalog;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DefaultDiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DefaultDiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.ConsoleAiCostService;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.RedisDiagnosisSnapshotFactStore;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.SpringAiDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;
import io.github.pinpols.batch.console.domain.audit.support.ConsoleAiAuditService;
import io.github.pinpols.batch.console.domain.observability.application.progress.DailyProgressQueryService;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Console AI 诊断 Harness 默认装配配置。
 *
 * <p>装配只读授权端口、事实采集器、fail-closed 外发门控与默认编排器；当外部尚未注册规则评估器或知识匹配器 Bean 时自动回退为空安全默认实现，不引入任何外部模型客户端依赖。
 */
@Configuration(proxyBeanMethods = false)
public class ConsoleAiDiagnosisConfiguration {

    @Bean
    public DiagnosisProjectionBuilder diagnosisProjectionBuilder() {
        return new DiagnosisProjectionBuilder();
    }

    @Bean
    public DiagnosisRankingValidator diagnosisRankingValidator() {
        return new DiagnosisRankingValidator();
    }

    @Bean
    @ConditionalOnMissingBean(DiagnosisRankingPort.class)
    public DiagnosisRankingPort diagnosisRankingPort(
            ObjectProvider<ConsoleAiProperties> propertiesProvider,
            ObjectProvider<ConsoleAiClients> aiClientsProvider,
            ObjectProvider<ChatClient> chatClientProvider,
            ObjectProvider<ObjectMapper> objectMapperProvider) {
        ConsoleAiProperties properties = propertiesProvider.getIfAvailable();
        if (properties == null
                || !properties.isEnabled()
                || !properties.getDiagnosis().isRankingEnabled()) {
            return new DisabledDiagnosisRankingAdapter();
        }
        ChatClient chatClient = resolveRankingChatClient(aiClientsProvider, chatClientProvider);
        if (chatClient == null) {
            return new DisabledDiagnosisRankingAdapter();
        }
        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
        Duration rankingTimeout = properties.getDiagnosis().getRankingTimeout();
        int maxConcurrent = properties.getDiagnosis().getMaxConcurrentRankings();
        String providerName = resolveRankingProviderName(aiClientsProvider, properties);
        return new SpringAiDiagnosisRankingAdapter(
                chatClient, objectMapper, rankingTimeout, maxConcurrent, providerName);
    }

    @Bean
    @ConditionalOnMissingBean(DiagnosisRuleEvaluator.class)
    public DiagnosisRuleEvaluator diagnosisRuleEvaluator() {
        return new DefaultDiagnosisRuleEvaluator();
    }

    @Bean
    @ConditionalOnMissingBean(DiagnosisKnowledgeMatcher.class)
    public DiagnosisKnowledgeMatcher diagnosisKnowledgeMatcher() {
        return new DefaultDiagnosisKnowledgeMatcher(BuiltInDiagnosisKnowledgeCatalog.entries());
    }

    DiagnosisAuthorizationPort diagnosisAuthorizationPort(
            ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider) {
        return diagnosisAuthorizationPort(queryServiceProvider, null);
    }

    @Bean
    @ConditionalOnMissingBean(DiagnosisAuthorizationPort.class)
    public DiagnosisAuthorizationPort diagnosisAuthorizationPort(
            ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider,
            ObjectProvider<ConsoleConfigApplicationService> configServiceProvider) {
        return new DefaultDiagnosisAuthorizationPort(queryServiceProvider, configServiceProvider);
    }

    DiagnosisFactCollector diagnosisFactCollector(
            ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider,
            ObjectProvider<ConsoleClusterDiagnosticService> clusterDiagnosticServiceProvider,
            ObjectProvider<Clock> clockProvider) {
        return new DefaultDiagnosisFactCollector(
                queryServiceProvider,
                clusterDiagnosticServiceProvider,
                null,
                null,
                null,
                null,
                clockProvider.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    @ConditionalOnMissingBean(DiagnosisFactCollector.class)
    public DiagnosisFactCollector diagnosisFactCollector(ApplicationContext applicationContext) {
        Clock clock = applicationContext.getBeanProvider(Clock.class).getIfAvailable(Clock::systemUTC);
        return new DefaultDiagnosisFactCollector(
                applicationContext.getBeanProvider(ConsoleQueryApplicationService.class),
                applicationContext.getBeanProvider(ConsoleClusterDiagnosticService.class),
                applicationContext.getBeanProvider(ConsoleConfigApplicationService.class),
                applicationContext.getBeanProvider(ConfigReleaseApplyService.class),
                applicationContext.getBeanProvider(DailyProgressQueryService.class),
                applicationContext.getBeanProvider(ConsoleOpsSummaryPort.class),
                applicationContext.getBeanProvider(BatchTimezoneProvider.class),
                clock);
    }

    DiagnosisOutboundGate diagnosisOutboundGate(
            ObjectProvider<ConsoleAiProperties> propertiesProvider,
            ObjectProvider<ConsoleAiAuthorizationService> authorizationServiceProvider,
            ObjectProvider<ConsoleAiCostService> costServiceProvider,
            ObjectProvider<Clock> clockProvider) {
        return diagnosisOutboundGate(
                propertiesProvider, authorizationServiceProvider, costServiceProvider, clockProvider, null, null);
    }

    DiagnosisOutboundGate diagnosisOutboundGate(
            ObjectProvider<ConsoleAiProperties> propertiesProvider,
            ObjectProvider<ConsoleAiAuthorizationService> authorizationServiceProvider,
            ObjectProvider<ConsoleAiCostService> costServiceProvider,
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<ConsoleAiDiagnosisMetrics> metricsProvider) {
        return diagnosisOutboundGate(
                propertiesProvider,
                authorizationServiceProvider,
                costServiceProvider,
                clockProvider,
                metricsProvider,
                null);
    }

    @Bean
    @ConditionalOnMissingBean(DiagnosisOutboundGate.class)
    public DiagnosisOutboundGate diagnosisOutboundGate(
            ObjectProvider<ConsoleAiProperties> propertiesProvider,
            ObjectProvider<ConsoleAiAuthorizationService> authorizationServiceProvider,
            ObjectProvider<ConsoleAiCostService> costServiceProvider,
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<ConsoleAiDiagnosisMetrics> metricsProvider,
            ObjectProvider<ConsoleAiAuditService> auditServiceProvider) {
        ConsoleAiProperties properties = propertiesProvider.getIfAvailable();
        if (properties == null
                || !properties.isEnabled()
                || !properties.getDiagnosis().isRankingEnabled()) {
            return new FailClosedDiagnosisOutboundGate();
        }
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        ConsoleAiAuthorizationService authorizationService = authorizationServiceProvider.getIfAvailable();
        ConsoleAiCostService costService = costServiceProvider.getIfAvailable();
        ConsoleAiDiagnosisMetrics metrics =
                metricsProvider == null ? ConsoleAiDiagnosisMetrics.NOOP : metricsProvider.getIfAvailable();
        ConsoleAiAuditService auditService =
                auditServiceProvider == null ? null : auditServiceProvider.getIfAvailable();
        ControlledDiagnosisOutboundGate.BudgetReservationPort budgetPort = createBudgetReservationPort(costService);
        return new ControlledDiagnosisOutboundGate(
                properties,
                authorizationService,
                budgetPort,
                clock,
                pending -> handleSettlementFailure(metrics, auditService, pending));
    }

    private static void handleSettlementFailure(
            ConsoleAiDiagnosisMetrics metrics,
            ConsoleAiAuditService auditService,
            ControlledDiagnosisOutboundGate.PendingBudgetSettlement pending) {
        if (metrics != null) {
            metrics.recordBudgetSettlementFailure();
        }
        if (auditService == null || pending == null) {
            return;
        }
        AiAuditCommand pendingAudit = AiAuditCommand.builder()
                .tenantId(pending.tenantId())
                .requestId("diag-settle:" + pending.settlementId())
                .operatorId(pending.actorUserId())
                .promptCategory("DIAGNOSIS_BUDGET_SETTLEMENT")
                .promptDecision("SETTLEMENT_PENDING")
                .modelName(pending.provider())
                .promptTokens(pending.promptTokens())
                .completionTokens(pending.completionTokens())
                .refusalReason(pending.mode() + ":" + pending.failureClass())
                .costStatus("SETTLEMENT_PENDING")
                .createdAt(pending.occurredAt())
                .build();
        auditService.record(pendingAudit);
    }

    private static ControlledDiagnosisOutboundGate.BudgetReservationPort createBudgetReservationPort(
            ConsoleAiCostService costService) {
        if (costService == null) {
            return ControlledDiagnosisOutboundGate.BudgetReservationPort.ALLOW_ALL;
        }
        return (tenantId, estimatedPromptPayload) -> {
            String effectivePayload =
                    EmptyValues.isBlank(estimatedPromptPayload) ? "diagnosis-ranking" : estimatedPromptPayload;
            try {
                ConsoleAiCostService.Reservation reservation =
                        costService.reserve(tenantId, effectivePayload, SpringAiDiagnosisRankingAdapter.SYSTEM_PROMPT);
                return Optional.of(new ControlledDiagnosisOutboundGate.BudgetSettlement() {
                    @Override
                    public void settleMeasured(String provider, int promptTokens, int completionTokens) {
                        costService.settleMeasured(
                                reservation,
                                new ConsoleAiCostService.MeasuredUsage(provider, promptTokens, completionTokens));
                    }

                    @Override
                    public void settleReserved() {
                        costService.settleReserved(reservation);
                    }

                    @Override
                    public void release() {
                        costService.release(reservation);
                    }
                });
            } catch (BizException ex) {
                return Optional.empty();
            }
        };
    }

    private static String resolveRankingProviderName(
            ObjectProvider<ConsoleAiClients> aiClientsProvider, ConsoleAiProperties properties) {
        ConsoleAiClients clients = aiClientsProvider.getIfAvailable();
        if (clients != null && clients.primary() != null && clients.primary().provider() != null) {
            return clients.primary().provider();
        }
        return properties.getOpenaiCompatible().getProviderName();
    }

    private static ChatClient resolveRankingChatClient(
            ObjectProvider<ConsoleAiClients> aiClientsProvider, ObjectProvider<ChatClient> chatClientProvider) {
        ConsoleAiClients clients = aiClientsProvider.getIfAvailable();
        if (clients != null && clients.primary() != null && clients.primary().client() != null) {
            return clients.primary().client();
        }
        return chatClientProvider.getIfAvailable();
    }

    @Bean
    DiagnosisKernelComponents diagnosisKernelComponents(
            DiagnosisRuleEvaluator ruleEvaluator,
            DiagnosisKnowledgeMatcher knowledgeMatcher,
            DiagnosisProjectionBuilder projectionBuilder,
            DiagnosisRankingPort rankingPort,
            DiagnosisRankingValidator rankingValidator) {
        return new DiagnosisKernelComponents(
                ruleEvaluator, knowledgeMatcher, projectionBuilder, rankingPort, rankingValidator);
    }

    @Bean
    @ConditionalOnMissingBean(ConsoleAiDiagnosisMetrics.class)
    public ConsoleAiDiagnosisMetrics consoleAiDiagnosisMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        return new ConsoleAiDiagnosisMetrics(meterRegistryProvider);
    }

    @Bean
    @ConditionalOnMissingBean(ConsoleAiDiagnosisSnapshotRegistry.class)
    public ConsoleAiDiagnosisSnapshotRegistry consoleAiDiagnosisSnapshotRegistry(
            ObjectProvider<Clock> clockProvider, ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        Clock effectiveClock = clockProvider.getIfAvailable(Clock::systemUTC);
        StringRedisTemplate redisTemplate =
                redisTemplateProvider == null ? null : redisTemplateProvider.getIfAvailable();
        ConsoleAiDiagnosisSnapshotRegistry.SharedStore sharedStore =
                redisTemplate == null ? null : new RedisDiagnosisSnapshotFactStore(redisTemplate);
        return new ConsoleAiDiagnosisSnapshotRegistry(effectiveClock, sharedStore);
    }

    @Bean
    DiagnosisRuntimeSupport diagnosisRuntimeSupport(
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<ConsoleAiDiagnosisMetrics> metricsProvider,
            ObjectProvider<ConsoleAiDiagnosisSnapshotRegistry> snapshotRegistryProvider) {
        Clock effectiveClock = clockProvider.getIfAvailable(Clock::systemUTC);
        ConsoleAiDiagnosisMetrics effectiveMetrics =
                metricsProvider == null ? ConsoleAiDiagnosisMetrics.NOOP : metricsProvider.getIfAvailable();
        ConsoleAiDiagnosisSnapshotRegistry effectiveRegistry = snapshotRegistryProvider == null
                ? ConsoleAiDiagnosisSnapshotRegistry.NOOP
                : snapshotRegistryProvider.getIfAvailable();
        return new DiagnosisRuntimeSupport(effectiveClock, effectiveMetrics, effectiveRegistry);
    }

    ConsoleAiDiagnosisOrchestrator consoleAiDiagnosisOrchestrator(
            DiagnosisAuthorizationPort authorizationPort,
            DiagnosisFactCollector factCollector,
            DiagnosisOutboundGate outboundGate,
            DiagnosisKernelComponents kernelComponents,
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<ConsoleAiDiagnosisMetrics> metricsProvider) {
        return consoleAiDiagnosisOrchestrator(
                authorizationPort,
                factCollector,
                outboundGate,
                kernelComponents,
                diagnosisRuntimeSupport(clockProvider, metricsProvider, null));
    }

    @Bean
    @ConditionalOnMissingBean(ConsoleAiDiagnosisOrchestrator.class)
    public ConsoleAiDiagnosisOrchestrator consoleAiDiagnosisOrchestrator(
            DiagnosisAuthorizationPort authorizationPort,
            DiagnosisFactCollector factCollector,
            DiagnosisOutboundGate outboundGate,
            DiagnosisKernelComponents kernelComponents,
            DiagnosisRuntimeSupport runtimeSupport) {
        return new DefaultConsoleAiDiagnosisOrchestrator(
                authorizationPort,
                factCollector,
                kernelComponents.ruleEvaluator(),
                kernelComponents.knowledgeMatcher(),
                kernelComponents.projectionBuilder(),
                outboundGate,
                kernelComponents.rankingPort(),
                kernelComponents.rankingValidator(),
                runtimeSupport.clock(),
                runtimeSupport.metrics(),
                runtimeSupport.snapshotRegistry());
    }

    record DiagnosisKernelComponents(
            DiagnosisRuleEvaluator ruleEvaluator,
            DiagnosisKnowledgeMatcher knowledgeMatcher,
            DiagnosisProjectionBuilder projectionBuilder,
            DiagnosisRankingPort rankingPort,
            DiagnosisRankingValidator rankingValidator) {}

    record DiagnosisRuntimeSupport(
            Clock clock, ConsoleAiDiagnosisMetrics metrics, ConsoleAiDiagnosisSnapshotRegistry snapshotRegistry) {}
}
