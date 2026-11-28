package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.orchestrator.application.engine.WorkflowTerminalOutboxService;
import io.github.pinpols.batch.orchestrator.application.service.governance.AlertEventService;
import io.github.pinpols.batch.orchestrator.application.service.task.OrchestratorJobMappers;
import io.github.pinpols.batch.orchestrator.application.service.task.WorkflowRunResumeProgressor;
import io.github.pinpols.batch.orchestrator.domain.param.UpdateWorkflowRunStatusParam;
import io.github.pinpols.batch.orchestrator.mapper.JobExecutionLogMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowDefinitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeRunMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("Workflow 运行暂停与恢复的状态契约")
class WorkflowRunPauseResumeTest {

    @Mock
    private WorkflowRunMapper workflowRunMapper;

    @Mock
    private WorkflowDefinitionMapper workflowDefinitionMapper;

    @Mock
    private WorkflowNodeRunMapper workflowNodeRunMapper;

    @Mock
    private WorkflowTerminalOutboxService workflowTerminalOutboxService;

    @Mock
    private WorkflowDagService workflowDagService;

    @Mock
    private ObjectProvider<WorkflowNodeDispatchService> dispatchProvider;

    @Mock
    private ObjectProvider<WorkflowRunResumeProgressor> resumeProgressorProvider;

    @Mock
    private OrchestratorJobMappers jobMappers;

    @Mock
    private ObjectProvider<JobExecutionLogMapper> logProvider;

    @Mock
    private ObjectProvider<AlertEventService> alertProvider;

    private WorkflowRunManagementApplicationService service() {
        return new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                workflowDefinitionMapper,
                workflowNodeRunMapper,
                workflowTerminalOutboxService,
                workflowDagService,
                dispatchProvider,
                resumeProgressorProvider,
                jobMappers,
                logProvider,
                alertProvider,
                mock(WorkflowNodeTerminalFinalizer.class));
    }

    private static WorkflowRunEntity run(String status) {
        WorkflowRunEntity e = new WorkflowRunEntity();
        e.setId(7L);
        e.setTenantId("t1");
        e.setRunStatus(status);
        e.setCurrentNodeCode("N2");
        return e;
    }

    @Test
    @DisplayName("RUNNING 可暂停 → PAUSED")
    void shouldPause_whenRunning() {
        when(workflowRunMapper.selectById("t1", 7L)).thenReturn(run("RUNNING"));
        when(workflowRunMapper.updateStatus(any(UpdateWorkflowRunStatusParam.class)))
                .thenReturn(1);

        assertThat(service().pause("t1", 7L).status()).isEqualTo("PAUSED");
        verify(workflowRunMapper).updateStatus(any(UpdateWorkflowRunStatusParam.class));
    }

    @Test
    @DisplayName("非 RUNNING 暂停 → STATE_CONFLICT,不写库")
    void shouldReject_whenPauseNonRunning() {
        when(workflowRunMapper.selectById("t1", 7L)).thenReturn(run("SUCCESS"));

        assertThatThrownBy(() -> service().pause("t1", 7L)).isInstanceOf(BizException.class);
        verify(workflowRunMapper, never()).updateStatus(any(UpdateWorkflowRunStatusParam.class));
    }

    @Test
    @DisplayName("PAUSED 可恢复 → RUNNING")
    void shouldResume_whenPaused() {
        when(workflowRunMapper.selectById("t1", 7L)).thenReturn(run("PAUSED"));
        when(workflowRunMapper.resumeIntoFreeSlot(any())).thenReturn(1);
        WorkflowRunResumeProgressor progressor = mock(WorkflowRunResumeProgressor.class);
        when(resumeProgressorProvider.getObject()).thenReturn(progressor);

        assertThat(service().resume("t1", 7L).status()).isEqualTo("RUNNING");
        verify(progressor).resume("t1", 7L);
    }

    @Test
    @DisplayName("PAUSED 但同组无空槽 → 保持暂停并返回容量错误")
    void shouldRejectResume_whenNoFreeSlot() {
        when(workflowRunMapper.selectById("t1", 7L)).thenReturn(run("PAUSED"));
        when(workflowRunMapper.resumeIntoFreeSlot(any())).thenReturn(0);

        assertThatThrownBy(() -> service().resume("t1", 7L)).isInstanceOfSatisfying(BizException.class, failure -> {
            assertThat(failure.getCode()).isEqualTo(ResultCode.STATE_CONFLICT);
            assertThat(failure.getMessageKey()).isEqualTo("error.workflow.resume_capacity_full");
        });
    }

    @Test
    @DisplayName("恢复更新落空且状态已被并发修改 → STATE_CONFLICT")
    void shouldRejectResume_whenConcurrentlyChanged() {
        when(workflowRunMapper.selectById("t1", 7L)).thenReturn(run("PAUSED"), run("RUNNING"));
        when(workflowRunMapper.resumeIntoFreeSlot(any())).thenReturn(0);

        assertThatThrownBy(() -> service().resume("t1", 7L))
                .isInstanceOfSatisfying(
                        BizException.class,
                        failure ->
                                assertThat(failure.getMessageKey()).isEqualTo("error.common.concurrent_modification"));
    }

    @Test
    @DisplayName("非 PAUSED 恢复 → STATE_CONFLICT")
    void shouldReject_whenResumeNonPaused() {
        when(workflowRunMapper.selectById("t1", 7L)).thenReturn(run("RUNNING"));

        assertThatThrownBy(() -> service().resume("t1", 7L)).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("CAS 落空(并发改动)→ STATE_CONFLICT")
    void shouldThrow_whenCasMissed() {
        when(workflowRunMapper.selectById("t1", 7L)).thenReturn(run("RUNNING"));
        when(workflowRunMapper.updateStatus(any(UpdateWorkflowRunStatusParam.class)))
                .thenReturn(0);

        assertThatThrownBy(() -> service().pause("t1", 7L)).isInstanceOf(BizException.class);
    }
}
