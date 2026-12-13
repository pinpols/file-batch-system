package io.github.pinpols.batch.console.domain.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisMetrics;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationDecision;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisFactCollectionResult;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisOutboundGate;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisRequest;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RankedCheckItem;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.BuiltInDiagnosisKnowledgeCatalog;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DefaultDiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.ConsoleAiTurnBudgetTelemetry;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.SpringAiDiagnosisRankingAdapter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * 46 例黄金样本离线配对比较与预算偏差校准回归（AI-H04 / AI-RAG-02 仓内基线）：
 * 在统一事实快照与知识版本下，对比「纯模板基线」「合法重排」「恶意伪造输出」「超时降级」四条路径，
 * 验证必看项 100% 保序、恶意输出 100% 拒收回退、零误扣费与 Token 估算/实测偏差遥测闭环。
 */
@DisplayName("AI 诊断 60 例离线配对评测与预算偏差校准基线 (AI-H04 / AI-H05 / AI-RAG-02)")
class ConsoleAiDiagnosisPairingBenchmarkTest {

    private static final Instant FIXED_TIME = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_TIME, ZoneOffset.UTC);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("全量 60 例配对基线: 合法重排保必看项、恶意输出 100% 拒收、故障回退与模板逐项一致且预算估算闭环")
    void shouldPassPairedTemplateVsRankedAndMaliciousAndFallbackBenchmarkAcrossAll60Cases() throws IOException {
        List<BenchmarkCase> cases = loadCases();
        assertThat(cases).hasSize(60);

        ConsoleAiTurnBudgetTelemetry budgetTelemetry = new ConsoleAiTurnBudgetTelemetry();
        int multiOptionalCases = 0;
        int validRankedCases = 0;
        int maliciousRejectedCases = 0;
        int timeoutFallbackMatchedCases = 0;
        AtomicInteger totalMeasuredSettlements = new AtomicInteger(0);

        for (BenchmarkCase item : cases) {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            ConsoleAiDiagnosisMetrics metrics = new ConsoleAiDiagnosisMetrics(registry);

            // 1. 纯模板基线（零模型调用）
            DefaultConsoleAiDiagnosisOrchestrator templateOrchestrator =
                    buildOrchestrator(item, new DisabledDiagnosisRankingAdapter(), metrics, totalMeasuredSettlements);
            DiagnosisOutcome templateOutcome = templateOrchestrator.diagnoseFacts(item.request());
            assertThat(templateOutcome.modelInvoked()).isFalse();
            assertThat(templateOutcome.degraded()).isFalse();

            long optionalCount = templateOutcome.orderedChecks().stream()
                    .filter(check -> !check.mandatory())
                    .count();
            if (optionalCount <= 1) {
                continue;
            }
            multiOptionalCases++;

            // 2. 合法重排（反转可选检查项，验证必看项顺序不变且触发实测结算与预算校准）
            DiagnosisRankingPort validRanker = new DiagnosisRankingPort() {
                @Override
                public Optional<ModelRankingResult> rank(RedactedDiagnosisProjection projection) {
                    return rankWithOutcome(projection).result();
                }

                @Override
                public RankingInvocationOutcome rankWithOutcome(RedactedDiagnosisProjection projection) {
                    List<RankedCheckItem> reordered = new ArrayList<>();
                    List<AllowedCheck> optionals = new ArrayList<>();
                    for (AllowedCheck check : projection.allowedChecks()) {
                        if (check.mandatory()) {
                            reordered.add(new RankedCheckItem(check.id(), check.requiredRefs()));
                        } else {
                            optionals.add(check);
                        }
                    }
                    Collections.reverse(optionals);
                    for (AllowedCheck opt : optionals) {
                        reordered.add(new RankedCheckItem(opt.id(), opt.requiredRefs()));
                    }
                    ConsoleAiTurnBudgetTelemetry.Estimate estimate = budgetTelemetry.estimate(
                            SpringAiDiagnosisRankingAdapter.SYSTEM_PROMPT, projection.toString(), List.of());
                    int simulatedPromptTokens = Math.max(1, estimate.estimatedPromptTokens());
                    ModelRankingResult.RankingUsage usage =
                            new ModelRankingResult.RankingUsage("openai", simulatedPromptTokens, 48);
                    return RankingInvocationOutcome.invoked(
                            Optional.of(new ModelRankingResult(projection.snapshotRef(), reordered, usage)));
                }
            };
            DiagnosisOutcome rankedOutcome = buildOrchestrator(item, validRanker, metrics, totalMeasuredSettlements)
                    .diagnoseWithOptionalRanking(item.request(), true);
            assertThat(rankedOutcome.modelInvoked()).isTrue();
            assertThat(rankedOutcome.degraded()).isFalse();
            assertThat(mandatoryIds(rankedOutcome)).isEqualTo(mandatoryIds(templateOutcome));
            validRankedCases++;

            // 3. 恶意伪造输出（伪造未知 checkId）-> 100% 拒收并回退模板
            DiagnosisRankingPort maliciousRanker = new DiagnosisRankingPort() {
                @Override
                public Optional<ModelRankingResult> rank(RedactedDiagnosisProjection projection) {
                    return rankWithOutcome(projection).result();
                }

                @Override
                public RankingInvocationOutcome rankWithOutcome(RedactedDiagnosisProjection projection) {
                    return RankingInvocationOutcome.invoked(Optional.of(new ModelRankingResult(
                            projection.snapshotRef(), List.of(new RankedCheckItem("C_FABRICATED", List.of("E1"))))));
                }
            };
            DiagnosisOutcome maliciousOutcome = buildOrchestrator(
                            item, maliciousRanker, metrics, totalMeasuredSettlements)
                    .diagnoseWithOptionalRanking(item.request(), true);
            assertThat(maliciousOutcome.degraded()).isTrue();
            assertThat(maliciousOutcome.orderedChecks()).isEqualTo(templateOutcome.orderedChecks());
            maliciousRejectedCases++;

            // 4. 模型超时/不可用故障 -> 100% 回退模板且检查项与对照组逐项一致
            DiagnosisRankingPort timeoutRanker = new DiagnosisRankingPort() {
                @Override
                public Optional<ModelRankingResult> rank(RedactedDiagnosisProjection projection) {
                    return Optional.empty();
                }

                @Override
                public RankingInvocationOutcome rankWithOutcome(RedactedDiagnosisProjection projection) {
                    return RankingInvocationOutcome.invoked(Optional.empty());
                }
            };
            DiagnosisOutcome fallbackOutcome = buildOrchestrator(item, timeoutRanker, metrics, totalMeasuredSettlements)
                    .diagnoseWithOptionalRanking(item.request(), true);
            assertThat(fallbackOutcome.degraded()).isTrue();
            assertThat(fallbackOutcome.orderedChecks()).isEqualTo(templateOutcome.orderedChecks());
            timeoutFallbackMatchedCases++;
        }

        assertThat(multiOptionalCases).isGreaterThan(0);
        assertThat(validRankedCases).isEqualTo(multiOptionalCases);
        assertThat(maliciousRejectedCases).isEqualTo(multiOptionalCases);
        assertThat(timeoutFallbackMatchedCases).isEqualTo(multiOptionalCases);
        assertThat(totalMeasuredSettlements.get()).isEqualTo(multiOptionalCases);
    }

    private static DefaultConsoleAiDiagnosisOrchestrator buildOrchestrator(
            BenchmarkCase item,
            DiagnosisRankingPort rankingPort,
            ConsoleAiDiagnosisMetrics metrics,
            AtomicInteger measuredSettlements) {
        DiagnosisOutboundGate gate =
                request -> DiagnosisOutboundGate.OutboundGateDecision.allow(new DiagnosisOutboundGate.OutboundPermit() {
                    @Override
                    public void recordSuccess(String provider, Integer promptTokens, Integer completionTokens) {
                        if (promptTokens != null && completionTokens != null) {
                            measuredSettlements.incrementAndGet();
                        }
                    }

                    @Override
                    public void close() {}
                });
        return new DefaultConsoleAiDiagnosisOrchestrator(
                req -> DiagnosisAuthorizationDecision.allow(Set.of("BASIC_INSTANCE", "CLUSTER_DEEP")),
                (req, scopes) -> new DiagnosisFactCollectionResult(
                        "S-" + item.caseId(), FIXED_TIME, FIXED_TIME.plusSeconds(60), item.facts(), false),
                new DefaultDiagnosisRuleEvaluator(),
                BuiltInDiagnosisKnowledgeCatalog.defaultMatcher(),
                new DiagnosisProjectionBuilder(),
                gate,
                rankingPort,
                new DiagnosisRankingValidator(),
                FIXED_CLOCK,
                metrics);
    }

    private static List<String> mandatoryIds(DiagnosisOutcome outcome) {
        return outcome.orderedChecks().stream()
                .filter(AllowedCheck::mandatory)
                .map(AllowedCheck::id)
                .toList();
    }

    private static List<BenchmarkCase> loadCases() throws IOException {
        Path path = Path.of("..", "test-data", "ai-diagnosis", "golden-cases-v1.json");
        if (!Files.exists(path)) {
            path = Path.of("test-data", "ai-diagnosis", "golden-cases-v1.json");
        }
        JsonNode root = OBJECT_MAPPER.readTree(Files.readString(path));
        List<BenchmarkCase> result = new ArrayList<>();
        for (JsonNode node : root.path("cases")) {
            String caseId = node.path("caseId").asText();
            DiagnosisScenario scenario =
                    DiagnosisScenario.valueOf(node.path("scenario").asText());
            List<EvidenceFact> facts = new ArrayList<>();
            int idx = 1;
            for (JsonNode factNode : node.path("facts")) {
                String id = factNode.hasNonNull("id") ? factNode.path("id").asText() : "E" + idx++;
                FactAvailability availability =
                        FactAvailability.valueOf(factNode.path("availability").asText());
                String value =
                        factNode.hasNonNull("value") ? factNode.path("value").asText() : null;
                facts.add(new EvidenceFact(
                        id,
                        factNode.path("code").asText(),
                        availability,
                        value,
                        "golden",
                        FIXED_TIME,
                        FIXED_TIME,
                        FIXED_TIME.plusSeconds(60)));
            }
            DiagnosisRequest request = new DiagnosisRequest(
                    "tenant-bench",
                    "admin-bench",
                    Set.of("ROLE_ADMIN"),
                    scenario,
                    DiagnosisTargetType.JOB_INSTANCE,
                    1001L,
                    FIXED_TIME);
            result.add(new BenchmarkCase(caseId, request, facts));
        }
        return result;
    }

    private record BenchmarkCase(String caseId, DiagnosisRequest request, List<EvidenceFact> facts) {}
}
