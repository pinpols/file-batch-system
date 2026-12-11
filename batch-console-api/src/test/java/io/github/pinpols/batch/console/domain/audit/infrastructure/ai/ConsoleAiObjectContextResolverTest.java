package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.contract.request.auth.AiPageContextRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.governance.application.contract.response.ConsoleDeadLetterTaskResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobExecutionLogResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowExecutionQueryService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowExecutionProgressResponse;

@ExtendWith(MockitoExtension.class)
@DisplayName("AI 对象级页面上下文解析:二次授权读取与防跨租户泄露")
class ConsoleAiObjectContextResolverTest {

    @Mock
    private ObjectProvider<WorkflowExecutionQueryService> workflowQueryServiceProvider;

    @Mock
    private ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;

    @Mock
    private WorkflowExecutionQueryService workflowQueryService;

    @Mock
    private ConsoleQueryApplicationService queryService;

    private ConsoleAiObjectContextResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new ConsoleAiObjectContextResolver(workflowQueryServiceProvider, queryServiceProvider);
    }

    @Test
    @DisplayName("工作流运行存在失败节点:输出结构化诊断摘要、下游影响数与跳转建议")
    void resolve_workflowRunWithFailedNode_buildsStructuredDiagnosisAndImpactCount() {
        when(workflowQueryServiceProvider.getIfAvailable()).thenReturn(workflowQueryService);
        Instant now = Instant.parse("2026-12-11T00:10:00Z");
        WorkflowExecutionProgressResponse progress = WorkflowExecutionProgressResponse.builder()
                .workflowRunId(88L)
                .tenantId("tenant-a")
                .workflowDefinitionId(12L)
                .runStatus("FAILED")
                .bizDate(LocalDate.of(2026, 12, 10))
                .generatedAt(now)
                .nodes(List.of(
                        WorkflowExecutionProgressResponse.NodeProgress.builder()
                                .nodeCode("extract")
                                .nodeName("对账抽取")
                                .nodeStatus("SUCCESS")
                                .build(),
                        WorkflowExecutionProgressResponse.NodeProgress.builder()
                                .nodeCode("settle")
                                .nodeName("核心清算")
                                .nodeStatus("FAILED")
                                .jobInstanceId(9021L)
                                .errorCode("ERR_TIMEOUT")
                                .build(),
                        WorkflowExecutionProgressResponse.NodeProgress.builder()
                                .nodeCode("report")
                                .nodeName("监管报表")
                                .nodeStatus("NOT_EXECUTED")
                                .build()))
                .edges(List.of(
                        new WorkflowExecutionProgressResponse.Edge("extract", "settle", "ON_SUCCESS"),
                        new WorkflowExecutionProgressResponse.Edge("settle", "report", "ON_SUCCESS")))
                .build();
        when(workflowQueryService.progress("tenant-a", 88L)).thenReturn(progress);

        AiPageContextRequest context = new AiPageContextRequest();
        context.setPageType("workflow-run");
        context.setObjectType("WORKFLOW_RUN");
        context.setObjectId("88");

        Optional<ConsoleAiObjectContextResolver.ResolvedObjectContext> resolved =
                resolver.resolve("tenant-a", context, null);

        assertThat(resolved).isPresent();
        AiDiagnosisSummaryResponse diagnosis = resolved.get().diagnosis();
        assertThat(diagnosis.category()).isEqualTo("NODE_FAILED");
        assertThat(diagnosis.objectType()).isEqualTo("WORKFLOW_RUN");
        assertThat(diagnosis.objectId()).isEqualTo("88");
        assertThat(diagnosis.blockedNodes()).containsExactly("核心清算");
        assertThat(diagnosis.impactedCount()).isEqualTo(1);
        assertThat(diagnosis.collectedAt()).isEqualTo(now);
        assertThat(diagnosis.evidences())
                .anyMatch(ev -> "JOB_INSTANCE".equals(ev.kind()) && "9021".equals(ev.targetId()));
        assertThat(diagnosis.suggestedActions())
                .anyMatch(act -> "NAVIGATE".equals(act.kind()) && "JOB_INSTANCE".equals(act.targetKind()));
        assertThat(resolved.get().promptSnapshot()).contains("workflowRunId=88").contains("NODE_FAILED");
    }

    @Test
    @DisplayName("跨租户或不存在的工作流运行:静默返回空且不泄露对象存在性")
    void resolve_workflowRunCrossTenantOrMissing_returnsEmptyWithoutLeaking() {
        when(workflowQueryServiceProvider.getIfAvailable()).thenReturn(workflowQueryService);
        when(workflowQueryService.progress("tenant-a", 999L))
                .thenThrow(BizException.of(ResultCode.NOT_FOUND, "not found"));

        AiPageContextRequest context = new AiPageContextRequest();
        context.setObjectType("WORKFLOW_RUN");
        context.setObjectId("999");

        assertThat(resolver.resolve("tenant-a", context, null)).isEmpty();
    }

    @Test
    @DisplayName("作业实例失败:聚合近期执行日志摘录并输出链路证据")
    void resolve_jobInstanceFailed_returnsStructuredDiagnosisWithRecentLogs() {
        when(queryServiceProvider.getIfAvailable()).thenReturn(queryService);
        ConsoleJobInstanceResponse instance = ConsoleJobInstanceResponse.builder()
                .id(301L)
                .tenantId("tenant-a")
                .jobCode("JOB_SETTLE")
                .instanceStatus("FAILED")
                .failureClass("TRANSIENT")
                .bizDate(LocalDate.of(2026, 12, 10))
                .queueCode("Q_CORE")
                .traceId("trace-301")
                .build();
        when(queryService.jobInstance("tenant-a", 301L)).thenReturn(instance);
        when(queryService.jobExecutionLogs(any()))
                .thenReturn(new PageResponse<>(
                        1L,
                        1,
                        3,
                        List.of(ConsoleJobExecutionLogResponse.builder()
                                .id(1L)
                                .logLevel("ERROR")
                                .message("SocketTimeoutException: read timed out")
                                .build())));

        Optional<ConsoleAiObjectContextResolver.ResolvedObjectContext> resolved =
                resolver.resolve("tenant-a", null, Map.of("objectType", "JOB_INSTANCE", "objectId", "301"));

        assertThat(resolved).isPresent();
        assertThat(resolved.get().diagnosis().category()).isEqualTo("STEP_FAILED");
        assertThat(resolved.get().promptSnapshot()).contains("SocketTimeoutException");
        assertThat(resolved.get().diagnosis().evidences())
                .anyMatch(ev -> "TRACE".equals(ev.kind()) && "trace-301".equals(ev.targetId()));
    }

    @Test
    @DisplayName("死信任务引用:仅返回当前租户死信错误摘要与链路跳转")
    void resolve_deadLetterTask_returnsDiagnosisAndErrorSummary() {
        when(queryServiceProvider.getIfAvailable()).thenReturn(queryService);
        ConsoleDeadLetterTaskResponse task = ConsoleDeadLetterTaskResponse.builder()
                .id(77L)
                .tenantId("tenant-a")
                .sourceType("JOB_TASK")
                .sourceId(8801L)
                .errorClass("IllegalStateException")
                .deadLetterReason("checksum mismatch on target partition")
                .replayStatus("PENDING")
                .replayCount(1)
                .traceId("trace-dlq-77")
                .build();
        when(queryService.deadLetters(any())).thenReturn(new PageResponse<>(1L, 1, 50, List.of(task)));

        AiPageContextRequest context = new AiPageContextRequest();
        context.setObjectType("DEAD_LETTER");
        context.setObjectId("77");

        Optional<ConsoleAiObjectContextResolver.ResolvedObjectContext> resolved =
                resolver.resolve("tenant-a", context, null);

        assertThat(resolved).isPresent();
        assertThat(resolved.get().diagnosis().category()).isEqualTo("DEAD_LETTER_TASK");
        assertThat(resolved.get().promptSnapshot()).contains("checksum mismatch");
    }

    @Test
    @DisplayName("非白名单对象类型或非法 ID:直接返回空")
    void resolve_unknownObjectTypeOrInvalidId_returnsEmpty() {
        AiPageContextRequest badType = new AiPageContextRequest();
        badType.setObjectType("SECRET_CONFIG");
        badType.setObjectId("1");
        assertThat(resolver.resolve("tenant-a", badType, null)).isEmpty();

        AiPageContextRequest badId = new AiPageContextRequest();
        badId.setObjectType("WORKFLOW_RUN");
        badId.setObjectId("not-a-number");
        assertThat(resolver.resolve("tenant-a", badId, null)).isEmpty();
    }
}
