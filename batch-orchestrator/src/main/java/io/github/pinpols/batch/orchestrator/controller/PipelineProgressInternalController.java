package io.github.pinpols.batch.orchestrator.controller;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.orchestrator.application.service.PipelineProgressReadService;
import io.github.pinpols.batch.orchestrator.application.service.PipelineProgressReadService.PipelineProgressItem;

/**
 * Pipeline stage 行级进度内部查询端点(orchestrator → console-api)。
 *
 * <p>仅服务于 {@code GET /console/queries/pipeline-progress} 与批量快照采样；console-api 不能直读 orchestrator 内部 cache，
 * 走 internal 端点统一鉴权 + 协议演进控制。
 */
@RestController
@RequestMapping("/internal/pipeline-progress")
@RequiredArgsConstructor
public class PipelineProgressInternalController {

    private final PipelineProgressReadService progress;

    /** 按 pipeline 实例查询，并聚合同一 stage 的并发分片。 */
    @GetMapping("/by-pipeline")
    public List<PipelineProgressItem> queryByPipeline(
            @RequestParam("tenantId") String tenantId, @RequestParam("pipelineInstanceId") Long pipelineInstanceId) {
        return progress.snapshot(tenantId, pipelineInstanceId);
    }

    /** 批量按 pipeline 实例查询实时阶段进度，避免 Console 订阅采样 N+1 内部请求。 */
    @PostMapping("/by-pipelines")
    public PipelineProgressBatchResponse queryByPipelines(@RequestBody PipelineProgressBatchRequest request) {
        if (request == null) {
            return new PipelineProgressBatchResponse(List.of());
        }
        Map<Long, List<PipelineProgressItem>> grouped =
                progress.snapshotBatch(request.tenantId(), request.pipelineInstanceIds());
        List<PipelineProgressEntry> entries = grouped.entrySet().stream()
                .map(entry -> new PipelineProgressEntry(entry.getKey(), entry.getValue()))
                .toList();
        return new PipelineProgressBatchResponse(entries);
    }

    public record PipelineProgressBatchRequest(String tenantId, List<Long> pipelineInstanceIds) {}

    public record PipelineProgressEntry(Long pipelineInstanceId, List<PipelineProgressItem> items) {}

    public record PipelineProgressBatchResponse(List<PipelineProgressEntry> pipelines) {}
}
