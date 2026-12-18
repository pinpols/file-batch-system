package io.github.pinpols.batch.console.application.ops.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.console.application.ops.ConsoleOrchestratorPort;
import io.github.pinpols.batch.console.application.realtime.ConsoleRealtimeEventPort;
import io.github.pinpols.batch.console.domain.file.view.FilePipelineInfoBatchView;
import io.github.pinpols.batch.console.shared.client.OrchestratorInternalRestClient;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.view.ConsolePipelineProgressItemResponse;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;
import io.github.pinpols.batch.console.support.resilience.DownstreamFallback;

@DisplayName("控制台编排器批量进度代理与批量文件投影单测")
class ConsolePipelineProgressProxyBatchTest {

    @Test
    @DisplayName("pipelineProgressByInstances 过滤非法 ID、发起单次批量 POST 并反序列化结果")
    void shouldFetchBatchProgressOverSinglePostAndHandleEmptyInputs() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://orchestrator.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OrchestratorInternalRestClient internal = mock(OrchestratorInternalRestClient.class);
        when(internal.client()).thenReturn(builder.build());
        TenantIdResolver tenantGuard = mock(TenantIdResolver.class);
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        DownstreamFallback fallback = mock(DownstreamFallback.class);
        when(fallback.callOrFallback(eq("orchestrator"), eq("pipeline-progress-by-instances"), any(), any()))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(2)).get());

        DefaultConsoleOrchestratorProxyService service = new DefaultConsoleOrchestratorProxyService(
                internal,
                tenantGuard,
                mock(ConsoleRealtimeEventPort.class),
                fallback,
                mock(ConsoleQueryCacheService.class));

        assertThat(service.pipelineProgressByInstances("t1", List.of())).isEmpty();
        assertThat(service.pipelineProgressByInstances("t1", List.of(0L, -2L))).isEmpty();

        server.expect(requestTo("http://orchestrator.test/internal/pipeline-progress/by-pipelines"))
                .andExpect(content().json("""
            {"tenantId":"t1","pipelineInstanceIds":[10,20]}
            """))
                .andRespond(withSuccess("""
            {"pipelines":[{"pipelineInstanceId":10,"items":[{"stageCode":"LOAD","rowsProcessed":30,"totalRowsHint":100,"heartbeatAt":"2026-12-03T05:00:00Z","stepRunIds":[101],"lastAdvanceAt":"2026-12-03T04:59:50Z","milestone":"PUBLISHING"}]}]}
            """, MediaType.APPLICATION_JSON));

        Map<Long, List<ConsolePipelineProgressItemResponse>> result =
                service.pipelineProgressByInstances("t1", List.of(10L, 10L, 20L));
        server.verify();
        assertThat(result).containsOnlyKeys(10L);
        assertThat(result.get(10L)).singleElement().satisfies(item -> {
            assertThat(item.stageCode()).isEqualTo("LOAD");
            assertThat(item.rowsProcessed()).isEqualTo(30L);
            assertThat(item.milestone()).isEqualTo(Milestone.PUBLISHING);
        });

        // 覆盖下游异常降级分支
        when(fallback.callOrFallback(eq("orchestrator"), eq("pipeline-progress-by-instances"), any(), any()))
                .thenReturn(Map.of());
        assertThat(service.pipelineProgressByInstances("t1", List.of(10L))).isEmpty();
    }

    @Test
    @DisplayName("ConsoleOrchestratorPort 默认批量方法与 FilePipelineInfoBatchView 投影正确工作")
    void shouldSupportDefaultBatchMethodAndInfoBatchView() {
        ConsoleOrchestratorPort port = mock(ConsoleOrchestratorPort.class);
        Instant now = Instant.parse("2026-12-03T05:00:00Z");
        var item = new ConsolePipelineProgressItemResponse("LOAD", 5L, 10L, now, List.of(1L), now, null);
        when(port.pipelineProgressByInstance("t1", 10L)).thenReturn(List.of(item));
        when(port.pipelineProgressByInstance("t1", 20L)).thenReturn(List.of());
        when(port.pipelineProgressByInstances(any(), any())).thenCallRealMethod();

        assertThat(port.pipelineProgressByInstances("t1", List.of())).isEmpty();
        Map<Long, List<ConsolePipelineProgressItemResponse>> grouped =
                port.pipelineProgressByInstances("t1", List.of(10L, 20L));
        assertThat(grouped).containsOnlyKeys(10L);

        var info = new FilePipelineInfoBatchView(10L, 99L, "orders.csv").toInfoView();
        assertThat(info.fileId()).isEqualTo(99L);
        assertThat(info.fileName()).isEqualTo("orders.csv");
    }
}
