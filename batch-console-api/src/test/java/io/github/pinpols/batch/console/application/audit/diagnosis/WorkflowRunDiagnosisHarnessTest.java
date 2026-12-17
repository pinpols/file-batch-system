package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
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
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowNodeRunQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowNodeRunResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowRunResponse;

/** 验证工作流运行（WORKFLOW_RUN）确定性诊断 Harness 的授权、采数、规则、知识与外发脱敏闭环。 */
@DisplayName("工作流运行诊断 Harness 测试: 授权、只读采数、规则评估、知识匹配与外发脱敏")
class WorkflowRunDiagnosisHarnessTest {

    private static final Instant NOW = Instant.parse("2026-12-13T16:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    @DisplayName("失败工作流运行应产出确定性失败发现、必看检查、KB-08 知识引用且外发投影折叠节点编码")
    void shouldDiagnoseFailedWorkflowRunAndRedactNodeCodesInProjection() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.workflowRun("ta", 991207L))
                .thenReturn(ConsoleWorkflowRunResponse.builder()
                        .id(991207L)
                        .tenantId("ta")
                        .runStatus("FAILED")
                        .currentNodeCode("EXPORT_RPT")
                        .build());
        when(queryService.workflowNodeRuns(any()))
                .thenReturn(new PageResponse<>(
                        2L,
                        1,
                        200,
                        List.of(
                                ConsoleWorkflowNodeRunResponse.builder()
                                        .id(1L)
                                        .workflowRunId(991207L)
                                        .nodeCode("IMPORT_CUST")
                                        .nodeStatus("SUCCESS")
                                        .build(),
                                ConsoleWorkflowNodeRunResponse.builder()
                                        .id(2L)
                                        .workflowRunId(991207L)
                                        .nodeCode("EXPORT_RPT")
                                        .nodeStatus("FAILED")
                                        .errorCode("ERR_TIMEOUT")
                                        .build())));

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = newOrchestrator(queryService);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "ta",
                "admin",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.WORKFLOW_RUN,
                DiagnosisTargetType.WORKFLOW_RUN,
                991207L,
                NOW));

        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.modelInvoked()).isFalse();
        assertThat(outcome.degraded()).isFalse();
        assertThat(outcome.snapshot().findings())
                .extracting("code")
                .contains(
                        DiagnosisFindingCodes.WORKFLOW_RUN_FAILED,
                        DiagnosisFindingCodes.WORKFLOW_FAILED_NODES_PRESENT,
                        DiagnosisFindingCodes.WORKFLOW_NODE_ERROR_CODE_RECORDED);
        assertThat(outcome.orderedChecks())
                .extracting("code")
                .contains(
                        DiagnosisCheckCodes.INSPECT_WORKFLOW_FAILED_NODES,
                        DiagnosisCheckCodes.INSPECT_WORKFLOW_NODE_JOB_INSTANCE);
        assertThat(outcome.matchedKnowledgeRefs())
                .containsExactly(BuiltInDiagnosisKnowledgeCatalog.KB_08_WORKFLOW_FAILED);

        RedactedDiagnosisProjection projection =
                new DiagnosisProjectionBuilder().build(outcome.snapshot(), outcome.matchedKnowledgeRefs());
        assertThat(projection.facts())
                .filteredOn(f -> DiagnosisFactCodes.WORKFLOW_CURRENT_NODE_CODE.equals(f.code())
                        || DiagnosisFactCodes.WORKFLOW_FAILED_NODE_CODE.equals(f.code()))
                .allSatisfy(f -> assertThat(f.value()).isEqualTo("NODE_REF"));
        assertThat(projection.facts())
                .filteredOn(f -> DiagnosisFactCodes.WORKFLOW_FAILED_NODE_ERROR_CODE.equals(f.code()))
                .singleElement()
                .satisfies(f -> assertThat(f.value()).isEqualTo("ERR_TIMEOUT"));
    }

    @Test
    @DisplayName("暂停工作流运行应命中暂停与等待发现并匹配 KB-08-WORKFLOW-PAUSED")
    void shouldDiagnosePausedWorkflowRun() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.workflowRun("ta", 991208L))
                .thenReturn(ConsoleWorkflowRunResponse.builder()
                        .id(991208L)
                        .tenantId("ta")
                        .runStatus("PAUSED")
                        .currentNodeCode("WAIT_GATE")
                        .build());
        when(queryService.workflowNodeRuns(any()))
                .thenReturn(new PageResponse<>(
                        1L,
                        1,
                        200,
                        List.of(ConsoleWorkflowNodeRunResponse.builder()
                                .id(10L)
                                .workflowRunId(991208L)
                                .nodeCode("WAIT_GATE")
                                .nodeStatus("WAITING")
                                .build())));

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = newOrchestrator(queryService);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "ta",
                "auditor",
                Set.of(ConsoleRoles.AUDITOR),
                DiagnosisScenario.WORKFLOW_RUN,
                DiagnosisTargetType.WORKFLOW_RUN,
                991208L,
                NOW));

        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.snapshot().findings())
                .extracting("code")
                .contains(DiagnosisFindingCodes.WORKFLOW_RUN_PAUSED, DiagnosisFindingCodes.WORKFLOW_NODES_WAITING);
        assertThat(outcome.orderedChecks())
                .extracting("code")
                .contains(DiagnosisCheckCodes.CHECK_WORKFLOW_PAUSE_OR_GATE);
        assertThat(outcome.matchedKnowledgeRefs())
                .contains(
                        BuiltInDiagnosisKnowledgeCatalog.KB_08_WORKFLOW_PAUSED,
                        BuiltInDiagnosisKnowledgeCatalog.KB_08_WORKFLOW_WAITING);
    }

    @Test
    @DisplayName("跨租户访问工作流运行或节点查询异常时保持隔离与缺测不填零")
    void shouldDenyCrossTenantWorkflowRunAndMarkMissingNodesAsNotCollected() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.workflowRun("tb", 991207L))
                .thenReturn(ConsoleWorkflowRunResponse.builder()
                        .id(991207L)
                        .tenantId("ta")
                        .runStatus("FAILED")
                        .build());
        when(queryService.workflowRun("ta", 991209L))
                .thenReturn(ConsoleWorkflowRunResponse.builder()
                        .id(991209L)
                        .tenantId("ta")
                        .runStatus("SUCCESS")
                        .currentNodeCode("END")
                        .build());
        when(queryService.workflowNodeRuns(any())).thenThrow(new IllegalStateException("node query down"));

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = newOrchestrator(queryService);
        DiagnosisOutcome denied = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "tb",
                "admin",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.WORKFLOW_RUN,
                DiagnosisTargetType.WORKFLOW_RUN,
                991207L,
                NOW));
        assertThat(denied.snapshot()).isNull();

        DiagnosisOutcome partial = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "ta",
                "admin",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.WORKFLOW_RUN,
                DiagnosisTargetType.WORKFLOW_RUN,
                991209L,
                NOW));
        assertThat(partial.snapshot()).isNotNull();
        assertThat(partial.snapshot().facts())
                .filteredOn(f -> DiagnosisFactCodes.WORKFLOW_FAILED_NODE_COUNT.equals(f.code()))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.availability()).isEqualTo(FactAvailability.NOT_COLLECTED);
                    assertThat(f.value()).isNull();
                });
        assertThat(partial.snapshot().findings())
                .extracting("code")
                .contains(DiagnosisFindingCodes.WORKFLOW_RUN_ALREADY_TERMINAL);
    }

    @Test
    @DisplayName("工作流节点数超过 200 时应完整分页聚合，不截断总数或漏计后续页失败/等待节点")
    void shouldAggregateAllPagesWhenWorkflowNodeRunsExceedSinglePage() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.workflowRun("ta", 991210L))
                .thenReturn(ConsoleWorkflowRunResponse.builder()
                        .id(991210L)
                        .tenantId("ta")
                        .runStatus("FAILED")
                        .currentNodeCode("NODE_225")
                        .build());

        List<ConsoleWorkflowNodeRunResponse> page1 = new ArrayList<>();
        for (int i = 1; i <= 200; i++) {
            page1.add(ConsoleWorkflowNodeRunResponse.builder()
                    .id((long) i)
                    .workflowRunId(991210L)
                    .nodeCode("NODE_" + i)
                    .nodeStatus("SUCCESS")
                    .build());
        }
        List<ConsoleWorkflowNodeRunResponse> page2 = new ArrayList<>();
        for (int i = 201; i <= 248; i++) {
            page2.add(ConsoleWorkflowNodeRunResponse.builder()
                    .id((long) i)
                    .workflowRunId(991210L)
                    .nodeCode("NODE_" + i)
                    .nodeStatus("SUCCESS")
                    .build());
        }
        page2.add(ConsoleWorkflowNodeRunResponse.builder()
                .id(249L)
                .workflowRunId(991210L)
                .nodeCode("NODE_249_FAIL")
                .nodeStatus("FAILED")
                .errorCode("ERR_LATE_NODE")
                .build());
        page2.add(ConsoleWorkflowNodeRunResponse.builder()
                .id(250L)
                .workflowRunId(991210L)
                .nodeCode("NODE_250_WAIT")
                .nodeStatus("WAITING")
                .build());

        when(queryService.workflowNodeRuns(any())).thenAnswer(invocation -> {
            WorkflowNodeRunQueryRequest req = invocation.getArgument(0);
            if (req.getPageNo() == 1) {
                return new PageResponse<>(250L, 1, 200, page1);
            }
            if (req.getPageNo() == 2) {
                return new PageResponse<>(250L, 2, 200, page2);
            }
            return new PageResponse<>(250L, req.getPageNo(), 200, List.of());
        });

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = newOrchestrator(queryService);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "ta",
                "admin",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.WORKFLOW_RUN,
                DiagnosisTargetType.WORKFLOW_RUN,
                991210L,
                NOW));

        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.snapshot().facts())
                .filteredOn(f -> DiagnosisFactCodes.WORKFLOW_TOTAL_NODE_COUNT.equals(f.code()))
                .singleElement()
                .satisfies(f -> assertThat(f.value()).isEqualTo("250"));
        assertThat(outcome.snapshot().facts())
                .filteredOn(f -> DiagnosisFactCodes.WORKFLOW_FAILED_NODE_COUNT.equals(f.code()))
                .singleElement()
                .satisfies(f -> assertThat(f.value()).isEqualTo("1"));
        assertThat(outcome.snapshot().facts())
                .filteredOn(f -> DiagnosisFactCodes.WORKFLOW_WAITING_NODE_COUNT.equals(f.code()))
                .singleElement()
                .satisfies(f -> assertThat(f.value()).isEqualTo("1"));
        assertThat(outcome.snapshot().facts())
                .filteredOn(f -> DiagnosisFactCodes.WORKFLOW_FAILED_NODE_ERROR_CODE.equals(f.code()))
                .singleElement()
                .satisfies(f -> assertThat(f.value()).isEqualTo("ERR_LATE_NODE"));
    }

    private static DefaultConsoleAiDiagnosisOrchestrator newOrchestrator(ConsoleQueryApplicationService queryService) {
        ObjectProvider<ConsoleQueryApplicationService> queryProvider = providerOf(queryService);
        return new DefaultConsoleAiDiagnosisOrchestrator(
                new DefaultDiagnosisAuthorizationPort(queryProvider),
                new DefaultDiagnosisFactCollector(queryProvider, null, FIXED_CLOCK),
                new DefaultDiagnosisRuleEvaluator(),
                BuiltInDiagnosisKnowledgeCatalog.defaultMatcher(),
                new DiagnosisProjectionBuilder(),
                new FailClosedDiagnosisOutboundGate(),
                projection -> Optional.empty(),
                new DiagnosisRankingValidator(),
                FIXED_CLOCK);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }
}
