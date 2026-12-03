package io.github.pinpols.batch.orchestrator.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto;
import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.orchestrator.controller.PipelineProgressInternalController;
import io.github.pinpols.batch.orchestrator.controller.PipelineProgressInternalController.PipelineProgressBatchRequest;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineBatchClaimView;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineBatchStageView;
import io.github.pinpols.batch.orchestrator.infrastructure.progress.PipelineStageProgressCache;
import io.github.pinpols.batch.orchestrator.mapper.PipelineProgressClaimMapper;

@DisplayName("Pipeline 批量进度查询服务与内部端点单测")
class PipelineProgressBatchUnitTest {

    @Test
    @DisplayName("snapshotBatch 按租户批量校验认领与阶段并聚合实时样本，空/非法输入安全返回空 Map")
    void shouldBatchSnapshotValidPipelinesAndHandleEmptyInputs() {
        PipelineProgressClaimMapper mapper = mock(PipelineProgressClaimMapper.class);
        PipelineStageProgressCache cache = new PipelineStageProgressCache();
        PipelineProgressReadService service = new PipelineProgressReadService(mapper, cache);

        assertThat(service.snapshotBatch("", List.of(1L))).isEmpty();
        assertThat(service.snapshotBatch("t1", List.of())).isEmpty();
        assertThat(service.snapshotBatch("t1", List.of(0L, -1L))).isEmpty();

        when(mapper.selectLiveClaimsByPipelines("t1", List.of(10L, 20L))).thenReturn(List.of());
        assertThat(service.snapshotBatch("t1", List.of(10L, 20L))).isEmpty();

        cache.publish(
                "t1",
                "worker-1",
                List.of(new WorkerPipelineProgressDto(
                        101L, 10L, "LOAD", 40L, 100L, "inv-1", 501L, Milestone.PUBLISHING)));
        when(mapper.selectLiveClaimsByPipelines("t1", List.of(10L, 20L)))
                .thenReturn(List.of(new PipelineBatchClaimView(10L, 101L, "worker-1", "inv-1")));
        when(mapper.selectRunningStagesByPipelines("t1", List.of(10L)))
                .thenReturn(List.of(new PipelineBatchStageView(10L, 501L, "LOAD", 1)));

        Map<Long, List<PipelineProgressReadService.PipelineProgressItem>> batch =
                service.snapshotBatch("t1", List.of(10L, 10L, 20L));
        verify(mapper, times(2)).setTenantContext("t1");
        assertThat(batch).containsOnlyKeys(10L);
        assertThat(batch.get(10L)).singleElement().satisfies(item -> {
            assertThat(item.stageCode()).isEqualTo("LOAD");
            assertThat(item.rowsProcessed()).isEqualTo(40L);
            assertThat(item.totalRowsHint()).isEqualTo(100L);
            assertThat(item.milestone()).isEqualTo(Milestone.PUBLISHING);
            assertThat(item.stepRunIds()).containsExactly(501L);
        });
    }

    @Test
    @DisplayName("内部批量端点兼容空请求并返回结构化 pipelines 列表")
    void shouldHandleBatchEndpointRequestAndNullGuard() {
        PipelineProgressReadService service = mock(PipelineProgressReadService.class);
        PipelineProgressInternalController controller = new PipelineProgressInternalController(service);

        assertThat(controller.queryByPipelines(null).pipelines()).isEmpty();

        Instant now = Instant.parse("2026-12-03T05:00:00Z");
        var item = new PipelineProgressReadService.PipelineProgressItem(
                "LOAD", 12L, 50L, now, List.of(1L), now, Milestone.PUBLISHING);
        when(service.snapshotBatch("t1", List.of(10L))).thenReturn(Map.of(10L, List.of(item)));

        var response = controller.queryByPipelines(new PipelineProgressBatchRequest("t1", List.of(10L)));
        assertThat(response.pipelines()).singleElement().satisfies(entry -> {
            assertThat(entry.pipelineInstanceId()).isEqualTo(10L);
            assertThat(entry.items()).containsExactly(item);
        });
    }
}
