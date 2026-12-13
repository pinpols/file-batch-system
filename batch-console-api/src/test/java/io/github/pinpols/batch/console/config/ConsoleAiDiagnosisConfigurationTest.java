package io.github.pinpols.batch.console.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisMetrics;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.ControlledDiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultDiagnosisAuthorizationPort;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultDiagnosisFactCollector;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationPort;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisFactCollector;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisRequest;
import io.github.pinpols.batch.console.application.audit.diagnosis.FailClosedDiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.audit.command.AiAuditCommand;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.ConsoleAiCostService;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.SpringAiDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;
import io.github.pinpols.batch.console.domain.audit.support.ConsoleAiAuditService;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("Console AI 诊断默认装配测试: 纯 Java 组件与只读编排器默认就绪且外发 fail-closed")
class ConsoleAiDiagnosisConfigurationTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");

    @Test
    @DisplayName("默认关闭排序开关时仍装配 fail-closed 排序适配器与外发门控")
    void shouldProvideFailClosedRankingAdapterAndOutboundGateByDefault() {
        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();
        ConsoleAiProperties defaults = new ConsoleAiProperties();
        ObjectProvider<ConsoleAiProperties> propertiesProvider = providerOf(defaults);
        ObjectProvider<ConsoleAiClients> aiClientsProvider = providerOf(null);
        ObjectProvider<ChatClient> chatClientProvider = providerOf(null);
        ObjectProvider<ObjectMapper> objectMapperProvider = objectMapperProviderOf(new ObjectMapper());
        ObjectProvider<Clock> clockProvider = clockProviderOf(Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(configuration.diagnosisProjectionBuilder()).isNotNull();
        assertThat(configuration.diagnosisRankingValidator()).isNotNull();

        DiagnosisRankingPort port = configuration.diagnosisRankingPort(
                propertiesProvider, aiClientsProvider, chatClientProvider, objectMapperProvider);
        assertThat(port).isInstanceOf(DisabledDiagnosisRankingAdapter.class);
        RedactedDiagnosisProjection projection = new RedactedDiagnosisProjection(
                "1", DiagnosisScenario.JOB_STUCK, "S1", List.of(), List.of(), List.of(), List.of());
        assertThat(port.rank(projection)).isEmpty();

        DiagnosisOutboundGate gate = configuration.diagnosisOutboundGate(
                propertiesProvider, providerOf(null), providerOf(null), clockProvider);
        assertThat(gate).isInstanceOf(FailClosedDiagnosisOutboundGate.class);
    }

    @Test
    @DisplayName("全局 AI 总开关关闭时即使开启排序开关仍保持 fail-closed")
    void shouldStayFailClosedWhenGlobalAiDisabledEvenIfRankingEnabled() {
        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(false);
        properties.getDiagnosis().setRankingEnabled(true);
        ChatClient chatClient = mock(ChatClient.class);
        ConsoleAiClients clients =
                new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null);

        DiagnosisRankingPort port = configuration.diagnosisRankingPort(
                providerOf(properties),
                providerOf(clients),
                providerOf(chatClient),
                objectMapperProviderOf(new ObjectMapper()));
        DiagnosisOutboundGate gate = configuration.diagnosisOutboundGate(
                providerOf(properties),
                providerOf(new ConsoleAiAuthorizationService(properties)),
                providerOf(null),
                clockProviderOf(Clock.fixed(NOW, ZoneOffset.UTC)));

        assertThat(port).isInstanceOf(DisabledDiagnosisRankingAdapter.class);
        assertThat(gate).isInstanceOf(FailClosedDiagnosisOutboundGate.class);
    }

    @Test
    @DisplayName("开启全局 AI 与排序开关但缺少 ChatClient 时仍安全回退至 DisabledDiagnosisRankingAdapter")
    void shouldFallbackToDisabledAdapterWhenRankingEnabledWithoutChatClient() {
        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();
        ConsoleAiProperties enabled = new ConsoleAiProperties();
        enabled.setEnabled(true);
        enabled.getDiagnosis().setRankingEnabled(true);
        ObjectProvider<ConsoleAiProperties> propertiesProvider = providerOf(enabled);
        ObjectProvider<ConsoleAiClients> aiClientsProvider = providerOf(null);
        ObjectProvider<ChatClient> chatClientProvider = providerOf(null);
        ObjectProvider<ObjectMapper> objectMapperProvider = objectMapperProviderOf(new ObjectMapper());
        ObjectProvider<Clock> clockProvider = clockProviderOf(Clock.fixed(NOW, ZoneOffset.UTC));

        DiagnosisRankingPort port = configuration.diagnosisRankingPort(
                propertiesProvider, aiClientsProvider, chatClientProvider, objectMapperProvider);
        DiagnosisOutboundGate gate = configuration.diagnosisOutboundGate(
                propertiesProvider,
                providerOf(new ConsoleAiAuthorizationService(enabled)),
                providerOf(null),
                clockProvider);

        assertThat(port).isInstanceOf(DisabledDiagnosisRankingAdapter.class);
        assertThat(gate).isInstanceOf(ControlledDiagnosisOutboundGate.class);
    }

    @Test
    @DisplayName("开启全局 AI 与排序开关且主模型客户端就绪时装配受控 SpringAiDiagnosisRankingAdapter 与受控门控")
    void shouldAssembleControlledAdapterAndGateWhenRankingEnabledAndChatClientAvailable() throws Exception {
        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();
        ConsoleAiProperties enabled = new ConsoleAiProperties();
        enabled.setEnabled(true);
        enabled.getDiagnosis().setRankingEnabled(true);
        ChatClient chatClient = mock(ChatClient.class);
        ConsoleAiClients.ProviderClient primary = new ConsoleAiClients.ProviderClient("anthropic", chatClient);
        ConsoleAiClients clients = new ConsoleAiClients(primary, null);

        ObjectProvider<ConsoleAiProperties> propertiesProvider = providerOf(enabled);
        ObjectProvider<ConsoleAiClients> aiClientsProvider = providerOf(clients);
        ObjectProvider<ChatClient> chatClientProvider = providerOf(null);
        ObjectProvider<ObjectMapper> objectMapperProvider = objectMapperProviderOf(new ObjectMapper());
        ObjectProvider<Clock> clockProvider = clockProviderOf(Clock.fixed(NOW, ZoneOffset.UTC));

        DiagnosisRankingPort port = configuration.diagnosisRankingPort(
                propertiesProvider, aiClientsProvider, chatClientProvider, objectMapperProvider);
        DiagnosisOutboundGate gate = configuration.diagnosisOutboundGate(
                propertiesProvider,
                providerOf(new ConsoleAiAuthorizationService(enabled)),
                providerOf(null),
                clockProvider);

        try {
            assertThat(port).isInstanceOf(SpringAiDiagnosisRankingAdapter.class);
            assertThat(gate).isInstanceOf(ControlledDiagnosisOutboundGate.class);
        } finally {
            if (port instanceof AutoCloseable closeable) {
                closeable.close();
            }
        }
    }

    @Test
    @DisplayName("缺少外部规则与知识 Bean 时默认编排器空安全运行并输出只读事实卡")
    void shouldAssembleReadOnlyOrchestratorWithNullSafeDefaults() {
        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleJobInstanceResponse instanceResponse = ConsoleJobInstanceResponse.builder()
                .id(1001L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .instanceStatus("FAILED")
                .build();
        when(queryService.jobInstance("tenant-a", 1001L)).thenReturn(instanceResponse);

        ObjectProvider<ConsoleQueryApplicationService> queryProvider = providerOf(queryService);
        ObjectProvider<ConsoleClusterDiagnosticService> clusterProvider = providerOf(null);
        ObjectProvider<Clock> clockProvider = clockProviderOf(Clock.fixed(NOW, ZoneOffset.UTC));
        ObjectProvider<ConsoleAiProperties> propertiesProvider = providerOf(new ConsoleAiProperties());
        ObjectProvider<ConsoleAiClients> aiClientsProvider = providerOf(null);
        ObjectProvider<ChatClient> chatClientProvider = providerOf(null);
        ObjectProvider<ObjectMapper> objectMapperProvider = objectMapperProviderOf(new ObjectMapper());

        DiagnosisRuleEvaluator ruleEvaluator = configuration.diagnosisRuleEvaluator();
        DiagnosisKnowledgeMatcher knowledgeMatcher = configuration.diagnosisKnowledgeMatcher();
        DiagnosisAuthorizationPort authPort = configuration.diagnosisAuthorizationPort(queryProvider);
        DiagnosisFactCollector collector =
                configuration.diagnosisFactCollector(queryProvider, clusterProvider, clockProvider);
        DiagnosisOutboundGate outboundGate = configuration.diagnosisOutboundGate(
                propertiesProvider, providerOf(null), providerOf(null), clockProvider);
        DiagnosisRankingPort rankingPort = configuration.diagnosisRankingPort(
                propertiesProvider, aiClientsProvider, chatClientProvider, objectMapperProvider);
        ConsoleAiDiagnosisConfiguration.DiagnosisKernelComponents kernel = configuration.diagnosisKernelComponents(
                ruleEvaluator,
                knowledgeMatcher,
                configuration.diagnosisProjectionBuilder(),
                rankingPort,
                configuration.diagnosisRankingValidator());
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        ObjectProvider<MeterRegistry> meterRegistryProvider = providerOf(meterRegistry);
        ConsoleAiDiagnosisMetrics diagnosisMetrics = configuration.consoleAiDiagnosisMetrics(meterRegistryProvider);
        ObjectProvider<ConsoleAiDiagnosisMetrics> metricsProvider = providerOf(diagnosisMetrics);

        ConsoleAiDiagnosisOrchestrator orchestrator = configuration.consoleAiDiagnosisOrchestrator(
                authPort, collector, outboundGate, kernel, clockProvider, metricsProvider);

        assertThat(authPort).isInstanceOf(DefaultDiagnosisAuthorizationPort.class);
        assertThat(collector).isInstanceOf(DefaultDiagnosisFactCollector.class);

        DiagnosisRequest request = new DiagnosisRequest(
                "tenant-a",
                "auditor-1",
                Set.of("ROLE_AUDITOR"),
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                1001L,
                NOW);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(request);

        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.snapshot().facts()).isNotEmpty();
        assertThat(outcome.snapshot().findings()).extracting("code").contains("FAILURE_CLASS_UNAVAILABLE");
        assertThat(outcome.matchedKnowledgeRefs()).isEmpty();
        assertThat(outcome.modelInvoked()).isFalse();
        assertThat(meterRegistry
                        .counter(
                                ConsoleAiDiagnosisMetrics.REQUESTS_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_FAILED.name(),
                                ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
                                ConsoleAiDiagnosisMetrics.Outcome.TEMPLATE_ONLY.name())
                        .count())
                .isEqualTo(1.0);
        assertThat(meterRegistry
                        .timer(
                                ConsoleAiDiagnosisMetrics.DURATION_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_FAILED.name(),
                                ConsoleAiDiagnosisMetrics.TAG_RANKING_REQUESTED,
                                "false")
                        .count())
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("配置装配的诊断排序外发门控按实际投影负载预留，并按调用结果分别委托 release / settleMeasured / settleReserved")
    void shouldDelegateBudgetReserveAndSettlementLifecycleToCostService() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedAuthorities(List.of("ROLE_ADMIN"));
        properties.getDiagnosis().setRankingEnabled(true);
        properties.getDiagnosis().setMaxConcurrentRankings(2);

        ConsoleAiCostService costService = mock(ConsoleAiCostService.class);
        ConsoleAiCostService.Reservation reservation =
                new ConsoleAiCostService.Reservation("tenant-a", LocalDate.of(2026, 12, 1), BigDecimal.ONE, true);
        when(costService.reserve(eq("tenant-a"), anyString(), anyString())).thenReturn(reservation);

        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();
        DiagnosisOutboundGate gate = configuration.diagnosisOutboundGate(
                providerOf(properties),
                providerOf(new ConsoleAiAuthorizationService(properties)),
                providerOf(costService),
                clockProviderOf(Clock.fixed(NOW, ZoneOffset.UTC)),
                providerOf(ConsoleAiDiagnosisMetrics.NOOP));

        DiagnosisRequest req = new DiagnosisRequest(
                "tenant-a",
                "admin-1",
                Set.of("ROLE_ADMIN"),
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                1001L,
                NOW);

        try (DiagnosisOutboundGate.OutboundPermit p1 =
                gate.acquire(req, "proj-1").permit()) {
            p1.markModelInvoked();
            p1.recordSuccess("openai", 100, 20);
        }
        try (DiagnosisOutboundGate.OutboundPermit p2 =
                gate.acquire(req, "proj-2").permit()) {
            p2.markModelInvoked();
            p2.recordSuccess();
        }
        try (DiagnosisOutboundGate.OutboundPermit p3 = gate.acquire(req, "").permit()) {
            assertThat(p3).isNotNull();
        }

        verify(costService).settleMeasured(reservation, new ConsoleAiCostService.MeasuredUsage("openai", 100, 20));
        verify(costService).settleReserved(reservation);
        verify(costService).release(reservation);
    }

    @Test
    @DisplayName("预算结算抛出异常时递增待补偿指标并持久化带幂等键的 SETTLEMENT_PENDING 审计记录")
    void shouldPersistIdempotentPendingSettlementAuditWhenCostSettlementThrows() {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedAuthorities(List.of("ROLE_ADMIN"));
        properties.getDiagnosis().setRankingEnabled(true);
        properties.getDiagnosis().setMaxConcurrentRankings(1);

        ConsoleAiCostService costService = mock(ConsoleAiCostService.class);
        ConsoleAiCostService.Reservation reservation =
                new ConsoleAiCostService.Reservation("tenant-a", LocalDate.of(2026, 12, 1), BigDecimal.ONE, true);
        when(costService.reserve(eq("tenant-a"), anyString(), anyString())).thenReturn(reservation);
        when(costService.settleMeasured(any(), any())).thenThrow(new IllegalStateException("db transient down"));

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        ConsoleAiDiagnosisMetrics metrics = new ConsoleAiDiagnosisMetrics(meterRegistry);
        ConsoleAiAuditService auditService = mock(ConsoleAiAuditService.class);

        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();
        DiagnosisOutboundGate gate = configuration.diagnosisOutboundGate(
                providerOf(properties),
                providerOf(new ConsoleAiAuthorizationService(properties)),
                providerOf(costService),
                clockProviderOf(Clock.fixed(NOW, ZoneOffset.UTC)),
                providerOf(metrics),
                providerOf(auditService));

        DiagnosisRequest req = new DiagnosisRequest(
                "tenant-a",
                "admin-1",
                Set.of("ROLE_ADMIN"),
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                1001L,
                NOW);

        try (DiagnosisOutboundGate.OutboundPermit permit =
                gate.acquire(req, "proj").permit()) {
            permit.markModelInvoked();
            permit.recordSuccess("openai", 120, 30);
        }

        assertThat(meterRegistry
                        .counter(ConsoleAiDiagnosisMetrics.BUDGET_SETTLEMENT_FAILURES_METRIC)
                        .count())
                .isEqualTo(1.0);
        ArgumentCaptor<AiAuditCommand> auditCaptor = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(auditCaptor.capture());
        AiAuditCommand pending = auditCaptor.getValue();
        assertThat(pending.tenantId()).isEqualTo("tenant-a");
        assertThat(pending.requestId()).startsWith("diag-settle:");
        assertThat(pending.costStatus()).isEqualTo("SETTLEMENT_PENDING");
        assertThat(pending.promptDecision()).isEqualTo("SETTLEMENT_PENDING");
        assertThat(pending.promptTokens()).isEqualTo(120);
        assertThat(pending.completionTokens()).isEqualTo(30);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<Clock> clockProviderOf(Clock clock) {
        ObjectProvider<Clock> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(clock);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ObjectMapper> objectMapperProviderOf(ObjectMapper mapper) {
        ObjectProvider<ObjectMapper> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(mapper);
        return provider;
    }
}
