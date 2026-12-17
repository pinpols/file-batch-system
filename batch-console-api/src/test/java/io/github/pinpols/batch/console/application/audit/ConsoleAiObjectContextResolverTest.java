package io.github.pinpols.batch.console.application.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
        assertThat(resolved.get().promptSnapshot())
                .contains("objectRef=WF_RUN_REF")
                .contains("NODE_FAILED")
                .doesNotContain("workflowRunId=88")
                .doesNotContain("workflowDefinitionId=12")
                .doesNotContain("核心清算");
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
        assertThat(resolved.get().promptSnapshot())
                .contains("objectRef=JOB_INST_REF")
                .contains("SocketTimeoutException")
                .doesNotContain("301")
                .doesNotContain("JOB_SETTLE")
                .doesNotContain("Q_CORE")
                .doesNotContain("trace-301");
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
        when(queryService.deadLetter("tenant-a", 77L)).thenReturn(task);

        AiPageContextRequest context = new AiPageContextRequest();
        context.setObjectType("DEAD_LETTER");
        context.setObjectId("77");

        Optional<ConsoleAiObjectContextResolver.ResolvedObjectContext> resolved =
                resolver.resolve("tenant-a", context, null);

        assertThat(resolved).isPresent();
        assertThat(resolved.get().diagnosis().category()).isEqualTo("DEAD_LETTER_TASK");
        assertThat(resolved.get().promptSnapshot())
                .contains("objectRef=DLQ_REF")
                .contains("checksum mismatch")
                .doesNotContain("deadLetterId=77")
                .doesNotContain("8801")
                .doesNotContain("trace-dlq-77");
        verify(queryService).deadLetter("tenant-a", 77L);
        verify(queryService, never()).deadLetters(any());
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
        assertThat(resolver.resolve("", badType, null)).isEmpty();
    }

    @Test
    @DisplayName("工作流运行覆盖结果待确认、尚未开始、运行中与正常终态分支")
    void resolve_workflowRunCoversRemainingDiagnosisCategories() {
        when(workflowQueryServiceProvider.getIfAvailable()).thenReturn(workflowQueryService);
        AiPageContextRequest context = new AiPageContextRequest();
        context.setObjectType("WORKFLOW_RUN");
        context.setObjectId("101");

        WorkflowExecutionProgressResponse unconfirmed = WorkflowExecutionProgressResponse.builder()
                .workflowRunId(101L)
                .tenantId("tenant-a")
                .runStatus("RUNNING")
                .nodes(List.of(WorkflowExecutionProgressResponse.NodeProgress.builder()
                        .nodeCode("n1")
                        .nodeName("核对节点")
                        .nodeStatus("READY")
                        .jobInstanceStatus("SUCCESS")
                        .jobInstanceId(501L)
                        .build()))
                .build();
        when(workflowQueryService.progress("tenant-a", 101L)).thenReturn(unconfirmed);
        Optional<ConsoleAiObjectContextResolver.ResolvedObjectContext> r1 = resolver.resolve("tenant-a", context, null);
        assertThat(r1).isPresent();
        assertThat(r1.get().diagnosis().category()).isEqualTo("RESULT_UNCONFIRMED");

        WorkflowExecutionProgressResponse waiting = WorkflowExecutionProgressResponse.builder()
                .workflowRunId(101L)
                .tenantId("tenant-a")
                .runStatus("RUNNING")
                .nodes(List.of(WorkflowExecutionProgressResponse.NodeProgress.builder()
                        .nodeCode("n2")
                        .nodeStatus("WAITING")
                        .build()))
                .build();
        when(workflowQueryService.progress("tenant-a", 101L)).thenReturn(waiting);
        assertThat(resolver.resolve("tenant-a", context, null)
                        .orElseThrow()
                        .diagnosis()
                        .category())
                .isEqualTo("UPSTREAM_DEPENDENCY");

        WorkflowExecutionProgressResponse notStarted = WorkflowExecutionProgressResponse.builder()
                .workflowRunId(101L)
                .tenantId("tenant-a")
                .runStatus("RUNNING")
                .nodes(List.of(WorkflowExecutionProgressResponse.NodeProgress.builder()
                        .nodeCode("n2b")
                        .nodeStatus("PENDING")
                        .build()))
                .build();
        when(workflowQueryService.progress("tenant-a", 101L)).thenReturn(notStarted);
        assertThat(resolver.resolve("tenant-a", context, null)
                        .orElseThrow()
                        .diagnosis()
                        .category())
                .isEqualTo("NOT_STARTED");

        WorkflowExecutionProgressResponse running = WorkflowExecutionProgressResponse.builder()
                .workflowRunId(101L)
                .tenantId("tenant-a")
                .runStatus("RUNNING")
                .nodes(List.of(WorkflowExecutionProgressResponse.NodeProgress.builder()
                        .nodeCode("n3")
                        .nodeStatus("READY")
                        .jobInstanceId(601L)
                        .jobInstanceStatus("RUNNING")
                        .build()))
                .build();
        when(workflowQueryService.progress("tenant-a", 101L)).thenReturn(running);
        assertThat(resolver.resolve("tenant-a", context, null)
                        .orElseThrow()
                        .diagnosis()
                        .category())
                .isEqualTo("RUNNING_NORMAL");

        WorkflowExecutionProgressResponse completed = WorkflowExecutionProgressResponse.builder()
                .workflowRunId(101L)
                .tenantId("tenant-a")
                .runStatus("SUCCESS")
                .nodes(List.of(WorkflowExecutionProgressResponse.NodeProgress.builder()
                        .nodeCode("n4")
                        .nodeStatus("SUCCESS")
                        .build()))
                .build();
        when(workflowQueryService.progress("tenant-a", 101L)).thenReturn(completed);
        assertThat(resolver.resolve("tenant-a", context, null)
                        .orElseThrow()
                        .diagnosis()
                        .category())
                .isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("作业实例覆盖排队、重试、运行与终态分支，死信不存在返回空，并能构造工具集")
    void resolve_jobInstanceNonFailedAndMissingDeadLetterAndCreateTools() {
        when(queryServiceProvider.getIfAvailable()).thenReturn(queryService);
        when(queryService.jobExecutionLogs(any())).thenReturn(new PageResponse<>(0L, 1, 3, List.of()));

        AiPageContextRequest jobCtx = new AiPageContextRequest();
        jobCtx.setObjectType("JOB_INSTANCE");
        jobCtx.setObjectId("401");
        when(queryService.jobInstance("tenant-a", 401L))
                .thenReturn(ConsoleJobInstanceResponse.builder()
                        .id(401L)
                        .tenantId("tenant-a")
                        .jobCode("JOB_WAIT")
                        .instanceStatus("PENDING")
                        .build());
        assertThat(resolver.resolve("tenant-a", jobCtx, null)
                        .orElseThrow()
                        .diagnosis()
                        .category())
                .isEqualTo("WAITING_OR_QUEUED");

        when(queryService.jobInstance("tenant-a", 401L))
                .thenReturn(ConsoleJobInstanceResponse.builder()
                        .id(401L)
                        .tenantId("tenant-a")
                        .jobCode("JOB_RETRY")
                        .instanceStatus("RUNNING")
                        .retryFlag(true)
                        .build());
        assertThat(resolver.resolve("tenant-a", jobCtx, null)
                        .orElseThrow()
                        .diagnosis()
                        .category())
                .isEqualTo("RETRYING");

        when(queryService.jobInstance("tenant-a", 401L))
                .thenReturn(ConsoleJobInstanceResponse.builder()
                        .id(401L)
                        .tenantId("tenant-a")
                        .jobCode("JOB_RUN")
                        .instanceStatus("RUNNING")
                        .build());
        assertThat(resolver.resolve("tenant-a", jobCtx, null)
                        .orElseThrow()
                        .diagnosis()
                        .category())
                .isEqualTo("RUNNING");

        when(queryService.jobInstance("tenant-a", 401L))
                .thenReturn(ConsoleJobInstanceResponse.builder()
                        .id(401L)
                        .tenantId("tenant-a")
                        .jobCode("JOB_OK")
                        .instanceStatus("SUCCESS")
                        .build());
        assertThat(resolver.resolve("tenant-a", jobCtx, null)
                        .orElseThrow()
                        .diagnosis()
                        .category())
                .isEqualTo("COMPLETED");

        AiPageContextRequest missingDlq = new AiPageContextRequest();
        missingDlq.setObjectType("DEAD_LETTER");
        missingDlq.setObjectId("999");
        when(queryService.deadLetter("tenant-a", 999L))
                .thenThrow(BizException.of(ResultCode.NOT_FOUND, "dead letter task not found"));
        assertThat(resolver.resolve("tenant-a", missingDlq, null)).isEmpty();

        assertThat(resolver.createTools("tenant-a", queryService, null, 5)).isNotNull();
    }

    @Test
    @DisplayName("作业日志摘录含口令与 Bearer Token 时，外发上下文快照零明文泄露")
    void shouldRedactSensitiveCredentials_whenFetchingRecentJobLogExcerpts() {
        when(queryServiceProvider.getIfAvailable()).thenReturn(queryService);
        ConsoleJobInstanceResponse instance = ConsoleJobInstanceResponse.builder()
                .id(505L)
                .tenantId("tenant-a")
                .jobCode("JOB_AUTH_SYNC")
                .instanceStatus("FAILED")
                .failureClass("DOWNSTREAM_ERROR")
                .bizDate(LocalDate.of(2026, 12, 13))
                .queueCode("Q_CORE")
                .traceId("trace-505")
                .build();
        when(queryService.jobInstance("tenant-a", 505L)).thenReturn(instance);
        when(queryService.jobExecutionLogs(any()))
                .thenReturn(new PageResponse<>(
                        1L,
                        1,
                        3,
                        List.of(ConsoleJobExecutionLogResponse.builder()
                                .id(11L)
                                .logLevel("ERROR")
                                .message("HTTP 401 Bearer secret_token_123456 password=TopSecret!99 "
                                        + "sk-live1234567890 jdbc:postgresql://u:MyDbPass!@db:5432/app")
                                .build())));

        Optional<ConsoleAiObjectContextResolver.ResolvedObjectContext> resolved =
                resolver.resolve("tenant-a", null, Map.of("objectType", "JOB_INSTANCE", "objectId", "505"));

        assertThat(resolved).isPresent();
        String snapshot = resolved.get().promptSnapshot();
        assertThat(snapshot)
                .doesNotContain("secret_token_123456")
                .doesNotContain("TopSecret!99")
                .doesNotContain("sk-live1234567890")
                .doesNotContain("MyDbPass!")
                .doesNotContain("JOB_AUTH_SYNC")
                .contains("objectRef=JOB_INST_REF")
                .contains("[REDACTED_SECRET]");
        assertThat(resolved.get().diagnosis().blockedNodes()).containsExactly("JOB_AUTH_SYNC");
    }
}
