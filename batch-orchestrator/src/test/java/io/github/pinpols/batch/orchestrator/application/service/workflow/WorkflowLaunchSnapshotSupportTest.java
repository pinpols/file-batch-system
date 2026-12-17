package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.enums.JobType;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowDagService.DagNodeResolution;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;
import io.github.pinpols.batch.orchestrator.domain.view.WorkflowDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorConfigCacheService;

@DisplayName("工作流启动快照协作者: 快照序列化、初始节点解析与缺失作业定义拦截")
class WorkflowLaunchSnapshotSupportTest {

    @Test
    @DisplayName("构建执行快照并可还原初始节点列表，缺失作业定义时回调拒绝并抛异常")
    void shouldBuildSnapshotAndParseInitialNodes() {
        OrchestratorConfigCacheService cache = mock(OrchestratorConfigCacheService.class);
        RerunJobDefinitionResolver rerunResolver = mock(RerunJobDefinitionResolver.class);

        LaunchRequest request = LaunchRequest.builder()
                .tenantId("t1")
                .bizDate(LocalDate.of(2026, 12, 17))
                .requestId("req-1")
                .triggerType(TriggerType.API)
                .params(Map.of("k", "v"))
                .build();
        WorkflowDefinitionView definition =
                new WorkflowDefinitionView(10L, "t1", "wf-1", "WF", "DAG", 2, true, null, "CAL");
        WorkflowNodeEntity jobNode = new WorkflowNodeEntity();
        jobNode.setNodeCode("n1");
        jobNode.setNodeType(WorkflowNodeType.JOB.code());
        jobNode.setRelatedJobCode("job-1");
        WorkflowNodeEntity startNode = new WorkflowNodeEntity();
        startNode.setNodeCode("START");
        startNode.setNodeType(WorkflowNodeType.START.code());

        JobDefinitionView jobView = JobDefinitionView.builder()
                .id(100L)
                .tenantId("t1")
                .jobCode("job-1")
                .jobName("Job 1")
                .jobType(JobType.IMPORT.code())
                .version(3)
                .enabled(true)
                .build();
        when(cache.findEnabledJobDefinition("t1", "job-1")).thenReturn(jobView);
        when(rerunResolver.resolve(eq(request), eq("job-1"), eq(jobView))).thenReturn(jobView);

        String snapshot = WorkflowLaunchSnapshotSupport.buildExecutionSnapshot(
                request,
                new WorkflowLaunchSnapshotSupport.SnapshotGraph(
                        definition,
                        List.of(new DagNodeResolution("n1", WorkflowNodeType.JOB.code())),
                        List.of(startNode, jobNode),
                        List.of()),
                cache,
                rerunResolver,
                () -> {},
                (n, j) -> {});

        assertThat(snapshot).contains("\"schemaVersion\":2").contains("\"jobCode\":\"job-1\"");
        List<DagNodeResolution> parsed = WorkflowLaunchSnapshotSupport.initialNodesFromSnapshot(snapshot);
        assertThat(parsed).containsExactly(new DagNodeResolution("n1", WorkflowNodeType.JOB.code()));
        assertThat(WorkflowLaunchSnapshotSupport.initialNodesFromSnapshot("{}")).isEmpty();
        assertThat(WorkflowLaunchSnapshotSupport.serializeLaunchParams(request)).contains("\"k\":\"v\"");

        when(cache.findEnabledJobDefinition("t1", "job-1")).thenReturn(null);
        AtomicBoolean rejected = new AtomicBoolean(false);
        assertThatThrownBy(() -> WorkflowLaunchSnapshotSupport.buildExecutionSnapshot(
                        request,
                        new WorkflowLaunchSnapshotSupport.SnapshotGraph(
                                definition, List.of(), List.of(jobNode), List.of()),
                        cache,
                        rerunResolver,
                        () -> rejected.set(true),
                        (n, j) -> {}))
                .isInstanceOf(BizException.class);
        assertThat(rejected).isTrue();
    }
}
