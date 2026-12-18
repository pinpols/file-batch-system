package io.github.pinpols.batch.worker.core.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.enums.FileStatus;
import io.github.pinpols.batch.common.enums.JobType;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.SystemPipelineCatalog;
import io.github.pinpols.batch.common.enums.SystemPipelineDefinition;
import io.github.pinpols.batch.common.enums.SystemPipelineTaskKeys;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.worker.core.domain.PipelineStepTemplate;
import io.github.pinpols.batch.worker.core.domain.StepExecutionRequest;
import io.github.pinpols.batch.worker.core.domain.StepExecutionResponse;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRunFence;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformPipelineRunRepository;
import io.github.pinpols.batch.worker.core.verifier.ContentVerifier;
import io.github.pinpols.batch.worker.core.verifier.ContentVerifierRegistry;
import io.github.pinpols.batch.worker.core.verifier.VerifyResult;

@DisplayName("System Pipeline Worker 身份校验")
@ExtendWith(MockitoExtension.class)
class AbstractPipelineStepExecutionAdapterDefinitionTest {

    @Mock
    private PlatformPipelineRunRepository runs;

    @Mock
    private PlatformFileRecordRepository files;

    @Test
    @DisplayName("演练失败时不将已有正式文件标记为失败")
    void shouldNotFailExistingFile_whenDryRunFails() {
        adapter()
                .handlePipelineFailure(
                        Map.of(PipelineRuntimeKeys.FILE_ID, 42L, PipelineRuntimeKeys.DRY_RUN, true),
                        "error",
                        "message",
                        null,
                        null);

        verify(files, never()).updateFileStatus(any(), any(), any());
    }

    @Test
    @DisplayName("文件状态已被并发推进时失败补偿只告警，不覆盖新状态")
    void shouldSwallowStateConflict_whenFailureCompensationRunsAfterConcurrentChange() {
        doThrow(BizException.of(
                        ResultCode.STATE_CONFLICT,
                        ResultCode.STATE_CONFLICT.detailKey(),
                        "file 42 concurrent status change: expected RECEIVED, found ARCHIVED"))
                .when(files)
                .updateFileStatus(eq(42L), eq(FileStatus.FAILED.code()), any());

        adapter().handlePipelineFailure(Map.of(PipelineRuntimeKeys.FILE_ID, 42L), "error", "message", null, null);

        verify(files).updateFileStatus(eq(42L), eq(FileStatus.FAILED.code()), any());
    }

    @Test
    @DisplayName("文件状态写入成功时失败补偿正常完成")
    void shouldCompleteFailureCompensation_whenStatusWriteSucceeds() {
        adapter().handlePipelineFailure(Map.of(PipelineRuntimeKeys.FILE_ID, 42L), "error", "message", null, null);

        verify(files).updateFileStatus(eq(42L), eq(FileStatus.FAILED.code()), any());
    }

    @Test
    @DisplayName("非状态冲突异常仍向外传播")
    void shouldPropagateNonConflictException_whenFailureCompensationFails() {
        BizException failure = BizException.of(ResultCode.INVALID_ARGUMENT, "error.common.invalid_argument");
        doThrow(failure).when(files).updateFileStatus(eq(42L), eq(FileStatus.FAILED.code()), any());

        assertThatThrownBy(() -> adapter()
                        .handlePipelineFailure(
                                Map.of(PipelineRuntimeKeys.FILE_ID, 42L), "error", "message", null, null))
                .isSameAs(failure);
    }

    @Test
    @DisplayName("缺少固定 system Pipeline 身份时拒绝执行")
    void execute_rejectsTaskWithoutPinnedSystemPipelineIdentity() {
        StepExecutionResponse response = adapter().execute(request(Map.of()));

        assertThat(response.success()).isFalse();
        assertThat(response.errorKey()).isEqualTo("error.pipeline.system_definition_mismatch");
        verify(runs, never()).createPipelineInstance(any());
    }

    @Test
    @DisplayName("固定的 system Pipeline code/version 与 Worker 类型不一致时拒绝执行")
    void execute_rejectsTaskPinnedToDifferentSystemPipeline() {
        StepExecutionResponse response = adapter()
                .execute(request(Map.of(SystemPipelineTaskKeys.CODE, "PROCESS", SystemPipelineTaskKeys.VERSION, "1")));

        assertThat(response.success()).isFalse();
        assertThat(response.errorKey()).isEqualTo("error.pipeline.system_definition_mismatch");
        verify(runs, never()).createPipelineInstance(any());
    }

    @Test
    @DisplayName("从 Workflow task payload 接受 JSON 数值型 system Pipeline 版本")
    void execute_acceptsNumericVersionPinnedInTaskPayload() {
        StepExecutionResponse response = adapter()
                .execute(request(Map.of(
                        PipelineRuntimeKeys.PAYLOAD,
                        "{\"systemPipelineCode\":\"IMPORT\",\"systemPipelineVersion\":1}")));

        assertThat(response.errorKey()).isNotEqualTo("error.pipeline.system_definition_mismatch");
        verify(runs)
                .createPipelineInstance(argThat(param -> "IMPORT".equals(param.systemPipelineCode())
                        && Integer.valueOf(1).equals(param.systemPipelineVersion())));
    }

    @Test
    @DisplayName("文件不存在或属于其他租户时,在创建 Pipeline 实例前拒绝")
    void execute_rejectsForeignTenantFileBeforeCreatingPipelineRun() {
        when(files.loadFileRecord("tenant-a", 77L)).thenReturn(Map.of());
        StepExecutionResponse response = adapter()
                .execute(request(Map.of(
                        PipelineRuntimeKeys.FILE_ID,
                        77L,
                        PipelineRuntimeKeys.PAYLOAD,
                        "{\"systemPipelineCode\":\"IMPORT\",\"systemPipelineVersion\":1}")));

        assertThat(response.success()).isFalse();
        assertThat(response.errorKey()).isEqualTo("error.file.record_not_found");
        verify(runs, never()).createPipelineInstance(any());
    }

    @Test
    @DisplayName("读取文件抛错时直接传播，不创建 Pipeline 实例")
    void shouldPropagateFileReadFailureBeforeCreatingRun() {
        IllegalStateException failure = new IllegalStateException("file read failed");
        when(files.loadFileRecord("tenant-a", 77L)).thenThrow(failure);
        StepExecutionRequest executionRequest = request(Map.of(
                PipelineRuntimeKeys.FILE_ID,
                77L,
                SystemPipelineTaskKeys.CODE,
                "IMPORT",
                SystemPipelineTaskKeys.VERSION,
                1));

        assertThatThrownBy(() -> adapter().execute(executionRequest)).isSameAs(failure);
        verify(runs, never()).createPipelineInstance(any());
    }

    @Test
    @DisplayName("阶段抛错时标记已创建的 Pipeline 失败并返回失败响应")
    void shouldCloseCreatedRunWhenStageThrows() {
        TestAdapter adapter = spy(adapter());
        ExecutionContext context = mock(ExecutionContext.class);
        doReturn(context).when(adapter).buildContext(any(), any(), any());
        doThrow(new IllegalStateException("stage failed")).when(adapter).executeStages(context);
        PipelineRunFence run = new PipelineRunFence(901L, OffsetDateTime.parse("2026-11-03T00:00:00Z"));
        when(runs.createPipelineInstance(any())).thenReturn(run);

        StepExecutionRequest executionRequest =
                request(Map.of(SystemPipelineTaskKeys.CODE, "IMPORT", SystemPipelineTaskKeys.VERSION, 1));
        StepExecutionResponse response = adapter.execute(executionRequest);

        assertThat(response.success()).isFalse();
        assertThat(response.code()).isEqualTo("UNEXPECTED");
        verify(runs).markPipelineFailed(eq(run), any(), any());
    }

    @Test
    @DisplayName("致命校验没有错误码时仍走失败落库，返回既有兜底码且不能标记成功")
    @SuppressWarnings("unchecked")
    void shouldFailPipelineWithoutSuccessWrite_whenFatalVerifierHasNoErrorCode() {
        ContentVerifier verifier = mock(ContentVerifier.class);
        when(verifier.code()).thenReturn("IMPORT_CONTENT");
        when(verifier.appliesTo()).thenReturn(Set.of(JobType.IMPORT));
        when(verifier.fatal()).thenReturn(true);
        when(verifier.verify(any())).thenReturn(VerifyResult.fail(null, "content invalid"));
        ObjectProvider<ContentVerifier> verifiers = mock(ObjectProvider.class);
        when(verifiers.orderedStream()).thenAnswer(invocation -> Stream.of(verifier));
        ContentVerifierRegistry registry = new ContentVerifierRegistry(verifiers, mock(ObjectProvider.class));
        ObjectProvider<ContentVerifierRegistry> registries = mock(ObjectProvider.class);
        when(registries.getIfAvailable()).thenReturn(registry);
        PipelineVerifierHook hook = new PipelineVerifierHook(registries);
        ObjectProvider<PipelineVerifierHook> hooks = mock(ObjectProvider.class);
        when(hooks.getIfAvailable()).thenReturn(hook);
        TestAdapter adapter = spy(new TestAdapter(runs, files, this::defaultTemplates, hooks));
        ExecutionContext context = mock(ExecutionContext.class);
        doReturn(context).when(adapter).buildContext(any(), any(), any());
        doReturn(List.of("success")).when(adapter).executeStages(context);
        PipelineRunFence run = new PipelineRunFence(901L, OffsetDateTime.parse("2026-11-03T00:00:00Z"));
        when(runs.createPipelineInstance(any())).thenReturn(run);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(SystemPipelineTaskKeys.CODE, "IMPORT");
        attributes.put(SystemPipelineTaskKeys.VERSION, 1);

        StepExecutionRequest executionRequest = request(attributes);
        StepExecutionResponse response = adapter.execute(executionRequest);

        assertThat(response.success()).isFalse();
        assertThat(response.code()).isEqualTo("VERIFIER_FATAL");
        verify(runs).markPipelineFailed(eq(run), any(), any());
        verify(runs, never()).markPipelineSuccess(any(), any(), any());
    }

    private static StepExecutionRequest request(Map<String, Object> context) {
        return new StepExecutionRequest("tenant-a", "job-a", "IMPORT", "worker-1", context);
    }

    private TestAdapter adapter() {
        return new TestAdapter(runs, files, this::defaultTemplates);
    }

    private List<PipelineStepTemplate> defaultTemplates() {
        SystemPipelineDefinition definition =
                SystemPipelineCatalog.forJobType("IMPORT").orElseThrow();
        return definition.stages().stream()
                .map(stage -> PipelineStepTemplate.builder()
                        .stepCode(stage)
                        .stepName(stage)
                        .stageCode(stage)
                        .stepOrder(definition.stages().indexOf(stage) + 1)
                        .implCode(stage)
                        .enabled(true)
                        .build())
                .toList();
    }

    private static final class TestAdapter extends AbstractPipelineStepExecutionAdapter<ExecutionContext, String> {

        private TestAdapter(
                PlatformPipelineRunRepository runs,
                PlatformFileRecordRepository files,
                PipelineStepTemplateProvider templates) {
            this(runs, files, templates, mockProvider());
        }

        private TestAdapter(
                PlatformPipelineRunRepository runs,
                PlatformFileRecordRepository files,
                PipelineStepTemplateProvider templates,
                ObjectProvider<PipelineVerifierHook> hooks) {
            super(runs, files, templates, hooks, mockProvider());
        }

        @SuppressWarnings("unchecked")
        private static <T> ObjectProvider<T> mockProvider() {
            return mock(ObjectProvider.class);
        }

        @Override
        protected String pipelineType() {
            return "IMPORT";
        }

        @Override
        protected String initialStage() {
            return "RECEIVE";
        }

        @Override
        protected ExecutionContext buildContext(
                StepExecutionRequest request, Map<String, Object> attributes, Long fileId) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected List<String> executeStages(ExecutionContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected boolean isSuccess(String result) {
            return true;
        }

        @Override
        protected String resultStage(String result) {
            return "RECEIVE";
        }

        @Override
        protected String resultCode(String result) {
            return "FAILED";
        }

        @Override
        protected String resultMessage(String result) {
            return "failed";
        }

        @Override
        protected StepExecutionResponse buildSuccessResponse(
                ExecutionContext context, List<String> results, Map<String, Object> attributes) {
            return StepExecutionResponse.successResponse();
        }

        @Override
        protected String unexpectedErrorCode() {
            return "UNEXPECTED";
        }
    }
}
