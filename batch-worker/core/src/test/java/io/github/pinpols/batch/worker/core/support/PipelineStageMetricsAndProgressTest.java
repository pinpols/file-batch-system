package io.github.pinpols.batch.worker.core.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.worker.core.domain.PipelineStepDefinition;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineStageProgressRegistry;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformPipelineRunRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("流水线阶段低基数指标与进度绑定")
class PipelineStageMetricsAndProgressTest {

    @Test
    @DisplayName("阶段指标按成功/标准失败类/未知失败类记录且空注册表安全忽略")
    void shouldRecordBoundedStageDurationAndFailureCategories() {
        PipelineStageMetrics.record(null, "IMPORT", "PARSE", true, null, 1_000_000L);

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PipelineStageMetrics.record(registry, "IMPORT", "PARSE", true, null, 10_000_000L);
        PipelineStageMetrics.record(
                registry, "IMPORT", "LOAD", false, StageFailureCode.INFRA_ERROR.name(), 20_000_000L);
        PipelineStageMetrics.record(registry, "PROCESS", "COMPUTE", false, "CUSTOM_ERR", 15_000_000L);
        PipelineStageMetrics.record(registry, "PROCESS", "COMMIT", false, null, 15_000_000L);

        assertThat(registry.get("batch.worker.pipeline.stage.duration")
                        .tags("workerType", "IMPORT", "stage", "PARSE", "outcome", "success")
                        .timer()
                        .count())
                .isEqualTo(1L);
        assertThat(registry.get("batch.worker.pipeline.stage.failures")
                        .tags("workerType", "IMPORT", "stage", "LOAD", "failureCategory", "INFRA_ERROR")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.get("batch.worker.pipeline.stage.failures")
                        .tags("workerType", "PROCESS", "stage", "COMPUTE", "failureCategory", "DOMAIN")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.get("batch.worker.pipeline.stage.failures")
                        .tags("workerType", "PROCESS", "stage", "COMMIT", "failureCategory", "DOMAIN")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("阶段执行期间自动绑定与清理进度句柄，默认上下文无句柄时安全忽略")
    void shouldBindAndClearStageProgressDuringStepExecution() {
        ExecutionContext bareContext = new ExecutionContext() {
            private Map<String, Object> attrs = new HashMap<>();

            @Override
            public String getTenantId() {
                return "t1";
            }

            @Override
            public void setTenantId(String tenantId) {}

            @Override
            public String getJobCode() {
                return "J1";
            }

            @Override
            public void setJobCode(String jobCode) {}

            @Override
            public String getWorkerId() {
                return "w1";
            }

            @Override
            public void setWorkerId(String workerId) {}

            @Override
            public Map<String, Object> getAttributes() {
                return attrs;
            }

            @Override
            public void setAttributes(Map<String, Object> attributes) {
                this.attrs = attributes;
            }

            @Override
            public String getRawPayload() {
                return "{}";
            }

            @Override
            public void setRawPayload(String rawPayload) {}
        };
        assertThat(bareContext.getStageProgress()).isNull();
        bareContext.setStageProgress(null);
        StageProgress.report(bareContext, 10L, null, Milestone.COMPUTING);

        PlatformPipelineRunRepository runs = Mockito.mock(PlatformPipelineRunRepository.class);
        Mockito.when(runs.startStepRun(Mockito.eq(100L), Mockito.eq("COMPUTE"), Mockito.eq("COMPUTE"), Mockito.any()))
                .thenReturn(501L);
        PipelineStageProgressRegistry registry = new PipelineStageProgressRegistry();
        TestExecutor executor = new TestExecutor(runs, registry);
        TestContext context = new TestContext();
        context.getAttributes().put(PipelineRuntimeKeys.PIPELINE_INSTANCE_ID, 100L);
        context.getAttributes().put(PipelineRuntimeKeys.TASK_ID, 900L);
        context.getAttributes().put(PipelineRuntimeKeys.PARTITION_INVOCATION_ID, "inv-1");
        context.getAttributes()
                .put(
                        PipelineRuntimeKeys.PIPELINE_STEP_DEFINITIONS,
                        List.of(PipelineStepDefinition.builder()
                                .stepCode("COMPUTE")
                                .stageCode("COMPUTE")
                                .implCode("impl")
                                .enabled(true)
                                .stepOrder(1)
                                .build()));

        List<TestResult> results = executor.run(context);
        assertThat(results).hasSize(1);
        assertThat(executor.observedSnapshotCount).isEqualTo(1);
        assertThat(context.getStageProgress()).isNull();
        assertThat(registry.snapshots()).isEmpty();
    }

    private record TestResult(boolean success, String code, String message) implements StageExecutionResult {}

    private static final class TestContext implements ExecutionContext {
        private Map<String, Object> attributes = new HashMap<>();
        private StageProgress stageProgress;

        @Override
        public String getTenantId() {
            return "t1";
        }

        @Override
        public void setTenantId(String tenantId) {}

        @Override
        public String getJobCode() {
            return "J1";
        }

        @Override
        public void setJobCode(String jobCode) {}

        @Override
        public String getWorkerId() {
            return "w1";
        }

        @Override
        public void setWorkerId(String workerId) {}

        @Override
        public Map<String, Object> getAttributes() {
            return attributes;
        }

        @Override
        public void setAttributes(Map<String, Object> attributes) {
            this.attributes = attributes;
        }

        @Override
        public String getRawPayload() {
            return "{}";
        }

        @Override
        public void setRawPayload(String rawPayload) {}

        @Override
        public StageProgress getStageProgress() {
            return stageProgress;
        }

        @Override
        public void setStageProgress(StageProgress progress) {
            this.stageProgress = progress;
        }
    }

    private static final class TestExecutor extends AbstractStageExecutor<TestContext, TestResult> {
        private final PipelineStageProgressRegistry registry;
        private int observedSnapshotCount;

        private TestExecutor(PlatformPipelineRunRepository runs, PipelineStageProgressRegistry registry) {
            super(runs, registry);
            this.registry = registry;
        }

        private List<TestResult> run(TestContext context) {
            return runStageLoop(context);
        }

        @Override
        protected TestResult executeOneStep(TestContext context, PipelineStepDefinition step) {
            StageProgress.report(context, 42L, 100L, Milestone.COMPUTING);
            observedSnapshotCount = registry.snapshots().size();
            return new TestResult(true, "SUCCESS", "");
        }

        @Override
        protected TestResult stepMissingFailure() {
            return new TestResult(false, "STEP_MISSING", "missing");
        }

        @Override
        protected Map<String, Object> buildInputSummary(TestContext context, PipelineStepDefinition step) {
            return Map.of();
        }

        @Override
        protected Map<String, Object> buildOutputSummary(TestContext context, TestResult result) {
            return Map.of();
        }

        @Override
        protected String cycleDetectedMessage() {
            return "cycle";
        }
    }
}
