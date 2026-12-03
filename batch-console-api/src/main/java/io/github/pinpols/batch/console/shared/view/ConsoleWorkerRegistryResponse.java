package io.github.pinpols.batch.console.shared.view;

import java.time.Instant;
import java.util.List;

import lombok.Builder;

import io.github.pinpols.batch.common.dto.WorkerTaskCapabilityDto;

@Builder
@SuppressWarnings("PMD.ExcessiveParameterList") // 保持 Console JSON 扁平字段，避免改变既有 API 契约。
public record ConsoleWorkerRegistryResponse(
        Long id,
        String tenantId,
        /** 存储中稳定的 Worker 注册编码。 */
        String workerCode,
        /** 调度与消费的分组键。 */
        String workerGroup,
        Object capabilityTags,
        String resourceTag,
        String status,
        Instant heartbeatAt,
        Integer currentLoad,
        Instant drainStartedAt,
        Instant drainDeadlineAt,
        /** Worker 实际监听 HTTP 端口；NULL=未上报（老 worker / 老 SDK / 非 web 上下文）。 */
        Integer port,
        List<WorkerTaskCapabilityDto> taskCapabilities,
        /** 是否来自平台共享 Worker 池回退（true 时租户管理员仅只读可见，不可执行排空/下线等管控操作）。 */
        Boolean sharedFallback) {

    public ConsoleWorkerRegistryResponse(
            Long id,
            String tenantId,
            String workerCode,
            String workerGroup,
            Object capabilityTags,
            String resourceTag,
            String status,
            Instant heartbeatAt,
            Integer currentLoad,
            Instant drainStartedAt,
            Instant drainDeadlineAt,
            Integer port,
            List<WorkerTaskCapabilityDto> taskCapabilities) {
        this(
                id,
                tenantId,
                workerCode,
                workerGroup,
                capabilityTags,
                resourceTag,
                status,
                heartbeatAt,
                currentLoad,
                drainStartedAt,
                drainDeadlineAt,
                port,
                taskCapabilities,
                Boolean.FALSE);
    }

    public ConsoleWorkerRegistryResponse(
            Long id,
            String tenantId,
            String workerCode,
            String workerGroup,
            Object capabilityTags,
            String resourceTag,
            String status,
            Instant heartbeatAt,
            Integer currentLoad,
            Instant drainStartedAt,
            Instant drainDeadlineAt,
            Integer port) {
        this(
                id,
                tenantId,
                workerCode,
                workerGroup,
                capabilityTags,
                resourceTag,
                status,
                heartbeatAt,
                currentLoad,
                drainStartedAt,
                drainDeadlineAt,
                port,
                List.of(),
                Boolean.FALSE);
    }
}
