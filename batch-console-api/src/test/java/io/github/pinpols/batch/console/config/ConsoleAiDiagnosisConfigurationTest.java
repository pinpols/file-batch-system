package io.github.pinpols.batch.console.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultDiagnosisAuthorizationPort;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultDiagnosisFactCollector;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationPort;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisFactCollector;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisRequest;
import io.github.pinpols.batch.console.application.audit.diagnosis.FailClosedDiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;

@DisplayName("Console AI 诊断默认装配测试: 纯 Java 组件与只读编排器默认就绪且外发 fail-closed")
class ConsoleAiDiagnosisConfigurationTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");

    @Test
    @DisplayName("默认装配提供无状态投影与校验组件, 且排序端口与外发门控均默认关闭")
    void shouldProvideFailClosedRankingAdapterAndOutboundGateByDefault() {
        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();

        assertThat(configuration.diagnosisProjectionBuilder()).isNotNull();
        assertThat(configuration.diagnosisRankingValidator()).isNotNull();

        DiagnosisRankingPort port = configuration.diagnosisRankingPort();
        assertThat(port).isInstanceOf(DisabledDiagnosisRankingAdapter.class);
        assertThat(port.rank(new RedactedDiagnosisProjection(
                        "1", DiagnosisScenario.JOB_STUCK, "S1", List.of(), List.of(), List.of(), List.of())))
                .isEmpty();

        DiagnosisOutboundGate gate = configuration.diagnosisOutboundGate();
        assertThat(gate).isInstanceOf(FailClosedDiagnosisOutboundGate.class);
    }

    @Test
    @DisplayName("缺少外部规则与知识 Bean 时默认编排器空安全运行并输出只读事实卡")
    void shouldAssembleReadOnlyOrchestratorWithNullSafeDefaults() {
        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.jobInstance("tenant-a", 1001L))
                .thenReturn(ConsoleJobInstanceResponse.builder()
                        .id(1001L)
                        .tenantId("tenant-a")
                        .jobCode("SETTLE_DAILY")
                        .instanceStatus("FAILED")
                        .build());

        ObjectProvider<ConsoleQueryApplicationService> queryProvider = providerOf(queryService);
        ObjectProvider<ConsoleClusterDiagnosticService> clusterProvider = providerOf(null);
        ObjectProvider<Clock> clockProvider = clockProviderOf(Clock.fixed(NOW, ZoneOffset.UTC));

        DiagnosisRuleEvaluator ruleEvaluator = configuration.diagnosisRuleEvaluator();
        DiagnosisKnowledgeMatcher knowledgeMatcher = configuration.diagnosisKnowledgeMatcher();
        DiagnosisAuthorizationPort authPort = configuration.diagnosisAuthorizationPort(queryProvider);
        DiagnosisFactCollector collector =
                configuration.diagnosisFactCollector(queryProvider, clusterProvider, clockProvider);
        DiagnosisOutboundGate outboundGate = configuration.diagnosisOutboundGate();
        ConsoleAiDiagnosisConfiguration.DiagnosisKernelComponents kernel = configuration.diagnosisKernelComponents(
                ruleEvaluator,
                knowledgeMatcher,
                configuration.diagnosisProjectionBuilder(),
                configuration.diagnosisRankingPort(),
                configuration.diagnosisRankingValidator());
        ConsoleAiDiagnosisOrchestrator orchestrator =
                configuration.consoleAiDiagnosisOrchestrator(authPort, collector, outboundGate, kernel, clockProvider);

        assertThat(authPort).isInstanceOf(DefaultDiagnosisAuthorizationPort.class);
        assertThat(collector).isInstanceOf(DefaultDiagnosisFactCollector.class);

        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "tenant-a",
                "auditor-1",
                Set.of("ROLE_AUDITOR"),
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                1001L,
                NOW));

        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.snapshot().facts()).isNotEmpty();
        assertThat(outcome.snapshot().findings()).extracting("code").contains("FAILURE_CLASS_UNAVAILABLE");
        assertThat(outcome.matchedKnowledgeRefs()).isEmpty();
        assertThat(outcome.modelInvoked()).isFalse();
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
}
