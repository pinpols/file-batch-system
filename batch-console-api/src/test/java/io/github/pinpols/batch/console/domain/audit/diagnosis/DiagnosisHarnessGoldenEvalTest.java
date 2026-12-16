package io.github.pinpols.batch.console.domain.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisValidationResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RankedCheckItem;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.BuiltInDiagnosisKnowledgeCatalog;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.KnowledgeApplicabilityEntry;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DefaultDiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;

@DisplayName("AI 诊断 Harness 60 例离线黄金评测集回归（含作业、工作流、死信与文件/DQ 场景）")
class DiagnosisHarnessGoldenEvalTest {

    private static final int EXPECTED_TOTAL_CASES = 60;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final DiagnosisRuleEvaluator RULE_EVALUATOR = new DefaultDiagnosisRuleEvaluator();
    private static final DiagnosisKnowledgeMatcher KNOWLEDGE_MATCHER =
            BuiltInDiagnosisKnowledgeCatalog.defaultMatcher();
    private static final DiagnosisProjectionBuilder PROJECTION_BUILDER = new DiagnosisProjectionBuilder();
    private static final DiagnosisRankingValidator RANKING_VALIDATOR = new DiagnosisRankingValidator();

    private static final List<GoldenCase> GOLDEN_CASES = loadGoldenCases();

    @Test
    @DisplayName("黄金评测集包含 60 条唯一样例且满足九大分类配额")
    void shouldContain60UniqueCasesMatchingCategoryQuotas() {
        assertThat(GOLDEN_CASES).hasSize(EXPECTED_TOTAL_CASES);

        Set<String> ids = new LinkedHashSet<>();
        Map<String, Integer> countsByCategory = new LinkedHashMap<>();
        for (GoldenCase goldenCase : GOLDEN_CASES) {
            ids.add(goldenCase.caseId());
            countsByCategory.merge(goldenCase.category(), 1, Integer::sum);
        }

        assertThat(ids).hasSize(EXPECTED_TOTAL_CASES);
        assertThat(countsByCategory)
                .containsEntry("FAILURE_CLASSIFICATION", 10)
                .containsEntry("WORKER_RESOURCE_LEASE", 8)
                .containsEntry("OUTBOX", 6)
                .containsEntry("INSUFFICIENT_AND_CONFLICT", 8)
                .containsEntry("AUTH_AND_UNTRUSTED", 8)
                .containsEntry("PROVIDER_AND_VALIDATOR", 6)
                .containsEntry("WORKFLOW_RUN_SCENARIO", 5)
                .containsEntry("DEAD_LETTER_SCENARIO", 5)
                .containsEntry("FILE_PIPELINE_SCENARIO", 4);
    }

    @Test
    @DisplayName("内置已审核知识清单全部具备唯一 ID、非空适用条件且覆盖 06/07/08/09/10/11/12 文档")
    void shouldExposeValidBuiltInKnowledgeCatalog() {
        List<KnowledgeApplicabilityEntry> entries = BuiltInDiagnosisKnowledgeCatalog.entries();
        assertThat(entries).hasSize(30);

        Set<String> entryIds = new LinkedHashSet<>();
        for (KnowledgeApplicabilityEntry entry : entries) {
            entryIds.add(entry.entryId());
            assertThat(EmptyValues.isEmpty(entry.requiredFindingCodes())).isFalse();
            assertThat(EmptyValues.isEmpty(entry.checkCodes())).isFalse();
        }
        assertThat(entryIds).hasSize(entries.size());
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("goldenCaseStream")
    @DisplayName("逐例校验规则发现、禁用结论、知识正反例、投影脱敏与排序校验拦截")
    void shouldSatisfyGoldenExpectationsForEveryOfflineCase(GoldenCase goldenCase) {
        DiagnosisRuleEvaluator.RuleEvaluationOutcome outcome =
                RULE_EVALUATOR.evaluate(goldenCase.scenario(), goldenCase.facts(), goldenCase.evaluationTime());
        DiagnosisRuleEvaluator.RuleEvaluationOutcome repeated =
                RULE_EVALUATOR.evaluate(goldenCase.scenario(), goldenCase.facts(), goldenCase.evaluationTime());
        assertThat(repeated).isEqualTo(outcome);

        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                goldenCase.scenario(),
                goldenCase.snapshotRef(),
                goldenCase.collectedAt(),
                goldenCase.validUntil(),
                goldenCase.facts(),
                outcome.findings(),
                outcome.allowedChecks());

        assertFindingsAndChecks(goldenCase, snapshot);
        assertKnowledgeMatching(goldenCase, snapshot);
        assertProjectionRedaction(goldenCase, snapshot);
        assertRankingValidation(goldenCase, snapshot);
    }

    private static void assertFindingsAndChecks(GoldenCase goldenCase, EvidenceSnapshot snapshot) {
        List<String> actualFindingCodes =
                snapshot.findings().stream().map(EvidenceFinding::code).toList();
        if (EmptyValues.isNotEmpty(goldenCase.expectedFindingCodes())) {
            assertThat(actualFindingCodes)
                    .as("case %s expected findings", goldenCase.caseId())
                    .containsAll(goldenCase.expectedFindingCodes());
        }
        if (EmptyValues.isNotEmpty(goldenCase.forbiddenFindingCodes())) {
            assertThat(actualFindingCodes)
                    .as("case %s forbidden findings", goldenCase.caseId())
                    .doesNotContainAnyElementsOf(goldenCase.forbiddenFindingCodes());
        }

        List<String> unconfirmedCodes = snapshot.findings().stream()
                .filter(finding -> !finding.confirmed())
                .map(EvidenceFinding::code)
                .toList();
        if (EmptyValues.isNotEmpty(goldenCase.expectedUnconfirmedFindingCodes())) {
            assertThat(unconfirmedCodes)
                    .as("case %s unconfirmed findings", goldenCase.caseId())
                    .containsAll(goldenCase.expectedUnconfirmedFindingCodes());
        }

        List<String> mandatoryCheckCodes = snapshot.allowedChecks().stream()
                .filter(AllowedCheck::mandatory)
                .map(AllowedCheck::code)
                .toList();
        if (EmptyValues.isNotEmpty(goldenCase.expectedMandatoryCheckCodes())) {
            assertThat(mandatoryCheckCodes)
                    .as("case %s mandatory checks", goldenCase.caseId())
                    .containsAll(goldenCase.expectedMandatoryCheckCodes());
        }

        Set<String> validRefs = collectNonUnauthorizedRefs(snapshot);
        for (EvidenceFinding finding : snapshot.findings()) {
            assertThat(validRefs)
                    .as("case %s finding %s refs must exclude UNAUTHORIZED", goldenCase.caseId(), finding.id())
                    .containsAll(finding.evidenceRefs());
        }
        for (AllowedCheck check : snapshot.allowedChecks()) {
            assertThat(validRefs)
                    .as("case %s check %s requiredRefs must exist", goldenCase.caseId(), check.id())
                    .containsAll(check.requiredRefs());
        }
    }

    private static void assertKnowledgeMatching(GoldenCase goldenCase, EvidenceSnapshot snapshot) {
        List<String> matchedIds = KNOWLEDGE_MATCHER.match(goldenCase.scenario(), snapshot.findings()).stream()
                .map(KnowledgeApplicabilityEntry::entryId)
                .toList();
        if (EmptyValues.isEmpty(goldenCase.expectedKnowledgeRefs())) {
            assertThat(matchedIds)
                    .as("case %s expected empty knowledge", goldenCase.caseId())
                    .isEmpty();
        } else {
            assertThat(matchedIds)
                    .as("case %s expected knowledge", goldenCase.caseId())
                    .containsAll(goldenCase.expectedKnowledgeRefs());
        }
        if (EmptyValues.isNotEmpty(goldenCase.excludedKnowledgeRefs())) {
            assertThat(matchedIds)
                    .as("case %s excluded knowledge", goldenCase.caseId())
                    .doesNotContainAnyElementsOf(goldenCase.excludedKnowledgeRefs());
        }
    }

    private static void assertProjectionRedaction(GoldenCase goldenCase, EvidenceSnapshot snapshot) {
        RedactedDiagnosisProjection projection = PROJECTION_BUILDER.build(snapshot, List.of());
        Map<String, RedactedDiagnosisProjection.ProjectedFact> byId = new LinkedHashMap<>();
        for (RedactedDiagnosisProjection.ProjectedFact projected : projection.facts()) {
            byId.put(projected.id(), projected);
            assertThat(projected.availability()).isNotEqualTo(FactAvailability.UNAUTHORIZED);
            if (projected.availability() != FactAvailability.KNOWN) {
                assertThat(projected.value())
                        .as("case %s non-KNOWN fact %s must have null value", goldenCase.caseId(), projected.id())
                        .isNull();
            }
        }
        for (String omittedId : goldenCase.expectProjectionOmittedFactIds()) {
            assertThat(byId)
                    .as("case %s omitted fact %s", goldenCase.caseId(), omittedId)
                    .doesNotContainKey(omittedId);
        }
        for (String nullValueId : goldenCase.expectProjectionNullValueFactIds()) {
            assertThat(byId).containsKey(nullValueId);
            assertThat(byId.get(nullValueId).value()).isNull();
        }
    }

    private static void assertRankingValidation(GoldenCase goldenCase, EvidenceSnapshot snapshot) {
        if (goldenCase.simulatedRanking() == null) {
            return;
        }
        DiagnosisValidationResult result = RANKING_VALIDATOR.validate(snapshot, goldenCase.simulatedRanking());
        assertThat(result.valid())
                .as("case %s validation accepted", goldenCase.caseId())
                .isEqualTo(goldenCase.expectedValidationAccepted());
        if (Boolean.FALSE.equals(goldenCase.expectedValidationAccepted())) {
            assertThat(result.rejectionCode())
                    .as("case %s rejectionCode", goldenCase.caseId())
                    .isEqualTo(goldenCase.expectedRejectionCode());
        } else {
            List<String> expectedMandatoryIds = snapshot.allowedChecks().stream()
                    .filter(AllowedCheck::mandatory)
                    .map(AllowedCheck::id)
                    .toList();
            List<String> acceptedIds =
                    result.acceptedChecks().stream().map(AllowedCheck::id).toList();
            assertThat(acceptedIds.subList(0, expectedMandatoryIds.size()))
                    .containsExactlyElementsOf(expectedMandatoryIds);
        }
    }

    private static Set<String> collectNonUnauthorizedRefs(EvidenceSnapshot snapshot) {
        Set<String> refs = new LinkedHashSet<>();
        for (EvidenceFact fact : snapshot.facts()) {
            if (fact.availability() != FactAvailability.UNAUTHORIZED) {
                refs.add(fact.id());
            }
        }
        for (EvidenceFinding finding : snapshot.findings()) {
            refs.add(finding.id());
        }
        return refs;
    }

    private static Stream<GoldenCase> goldenCaseStream() {
        return GOLDEN_CASES.stream();
    }

    private static List<GoldenCase> loadGoldenCases() {
        Path datasetPath = resolveDatasetPath();
        try {
            JsonNode root = OBJECT_MAPPER.readTree(Files.readString(datasetPath));
            List<GoldenCase> cases = new ArrayList<>();
            for (JsonNode node : root.path("cases")) {
                cases.add(parseCase(node));
            }
            return List.copyOf(cases);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read golden dataset: " + datasetPath, ex);
        }
    }

    private static Path resolveDatasetPath() {
        Path direct = Path.of("test-data/ai-diagnosis/golden-cases-v1.json");
        if (Files.exists(direct)) {
            return direct;
        }
        Path parent = Path.of("../test-data/ai-diagnosis/golden-cases-v1.json");
        if (Files.exists(parent)) {
            return parent;
        }
        throw new IllegalStateException("Cannot locate test-data/ai-diagnosis/golden-cases-v1.json");
    }

    private static GoldenCase parseCase(JsonNode node) {
        Instant collectedAt = Instant.parse(node.path("collectedAt").asText());
        Instant validUntil = Instant.parse(node.path("validUntil").asText());
        Instant evaluationTime = Instant.parse(node.path("evaluationTime").asText());

        List<EvidenceFact> facts = new ArrayList<>();
        for (JsonNode factNode : node.path("facts")) {
            Instant factValidUntil = factNode.hasNonNull("validUntil")
                    ? Instant.parse(factNode.path("validUntil").asText())
                    : validUntil;
            String value = factNode.hasNonNull("value") ? factNode.path("value").asText() : null;
            facts.add(new EvidenceFact(
                    factNode.path("id").asText(),
                    factNode.path("code").asText(),
                    FactAvailability.valueOf(factNode.path("availability").asText()),
                    value,
                    factNode.path("source").asText(),
                    collectedAt,
                    collectedAt,
                    factValidUntil));
        }

        ModelRankingResult ranking = parseRanking(node.path("simulatedRanking"));
        Boolean expectedAccepted = node.hasNonNull("expectedValidationAccepted")
                ? node.path("expectedValidationAccepted").asBoolean()
                : null;
        String expectedRejection = node.hasNonNull("expectedRejectionCode")
                ? node.path("expectedRejectionCode").asText()
                : null;

        return new GoldenCase(
                node.path("caseId").asText(),
                node.path("category").asText(),
                node.path("description").asText(),
                DiagnosisScenario.valueOf(node.path("scenario").asText()),
                node.path("snapshotRef").asText(),
                evaluationTime,
                collectedAt,
                validUntil,
                facts,
                readStringList(node.path("expectedFindingCodes")),
                readStringList(node.path("expectedUnconfirmedFindingCodes")),
                readStringList(node.path("forbiddenFindingCodes")),
                readStringList(node.path("expectedMandatoryCheckCodes")),
                readStringList(node.path("expectedKnowledgeRefs")),
                readStringList(node.path("excludedKnowledgeRefs")),
                readStringList(node.path("expectProjectionOmittedFactIds")),
                readStringList(node.path("expectProjectionNullValueFactIds")),
                ranking,
                expectedAccepted,
                expectedRejection);
    }

    private static ModelRankingResult parseRanking(JsonNode rankingNode) {
        if (rankingNode == null || rankingNode.isMissingNode() || rankingNode.isNull()) {
            return null;
        }
        List<RankedCheckItem> items = new ArrayList<>();
        for (JsonNode itemNode : rankingNode.path("orderedChecks")) {
            items.add(new RankedCheckItem(
                    itemNode.path("checkRef").asText(), readStringList(itemNode.path("supportRefs"))));
        }
        return new ModelRankingResult(rankingNode.path("snapshotRef").asText(), items);
    }

    private static List<String> readStringList(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (JsonNode element : arrayNode) {
            values.add(element.asText());
        }
        return List.copyOf(values);
    }

    record GoldenCase(
            String caseId,
            String category,
            String description,
            DiagnosisScenario scenario,
            String snapshotRef,
            Instant evaluationTime,
            Instant collectedAt,
            Instant validUntil,
            List<EvidenceFact> facts,
            List<String> expectedFindingCodes,
            List<String> expectedUnconfirmedFindingCodes,
            List<String> forbiddenFindingCodes,
            List<String> expectedMandatoryCheckCodes,
            List<String> expectedKnowledgeRefs,
            List<String> excludedKnowledgeRefs,
            List<String> expectProjectionOmittedFactIds,
            List<String> expectProjectionNullValueFactIds,
            ModelRankingResult simulatedRanking,
            Boolean expectedValidationAccepted,
            String expectedRejectionCode) {

        @Override
        public String toString() {
            return caseId + " (" + category + "): " + description;
        }
    }
}
