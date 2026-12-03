package io.github.pinpols.batch.console.domain.file.application.progress;

import java.util.List;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.file.infrastructure.query.ConsoleFileQueryService;
import io.github.pinpols.batch.console.domain.file.infrastructure.query.ConsoleFileQueryService.PipelinePersistenceSnapshot;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.query.TenantScope;

/** 在租户只读快照内批量加载 Pipeline 持久化状态，并在事务外单次批量合并编排器实时进度。 */
@Service
@RequiredArgsConstructor
public class PipelineProgressQueryService {

    /** 一次批量查询进度时允许的 pipeline id 数上限。 */
    private static final int MAX_IDS_PER_QUERY = 100;

    private final TenantIdResolver tenantGuard;
    private final ConsoleFileQueryService files;

    public static List<Long> normalize(List<Long> ids) {
        if (EmptyValues.isEmpty(ids)
                || ids.size() > MAX_IDS_PER_QUERY
                || ids.stream().anyMatch(id -> id == null || id <= 0))
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey(), "pipelineInstanceIds");
        return ids.stream().distinct().sorted().toList();
    }

    public PipelineProgressResponse query(String requestedTenant, List<Long> ids) {
        String resolvedTenant = tenantGuard.resolveTenant(requestedTenant);
        String requiredTenant = TenantScope.requireTenant(resolvedTenant);
        List<Long> normalizedIds = normalize(ids);
        return queryAuthorized(requiredTenant, normalizedIds);
    }

    /** 后台服务器采样先在 REPEATABLE_READ 事务内批量读取 DB，再于事务外单次批量调用 Orchestrator。 */
    public PipelineProgressResponse queryAuthorized(String tenant, List<Long> ids) {
        TenantScope.requireTenant(tenant);
        List<Long> scope = normalize(ids);
        List<PipelinePersistenceSnapshot> persistence = files.loadPipelinePersistenceSnapshotsAuthorized(tenant, scope);
        List<PipelineProgressResponse.Pipeline> pipelines = files.assemblePipelineSnapshots(tenant, persistence);
        return new PipelineProgressResponse(tenant, BatchDateTimeSupport.utcNow(), pipelines);
    }
}
