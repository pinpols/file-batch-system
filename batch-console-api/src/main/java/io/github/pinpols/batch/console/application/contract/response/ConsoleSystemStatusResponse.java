package io.github.pinpols.batch.console.application.contract.response;

import java.util.List;

/**
 * 平台服务状态总览响应（对标 status page 的组件状态矩阵与状态事件时间线）。
 *
 * <p>面向全部已登录控制台角色只读开放，严格脱敏，不暴露内部主机地址、SQL 或异常堆栈。
 */
public record ConsoleSystemStatusResponse(
        /** 总体运行态：OPERATIONAL / DEGRADED / PARTIAL_OUTAGE / MAJOR_OUTAGE / MAINTENANCE */
        String overallStatus,
        /** 本次状态汇总时间（ISO-8601 UTC） */
        String checkedAt,
        /** 后端状态缓存 TTL（秒） */
        int cacheTtlSeconds,
        /** 当前计划维护状态（与 /api/console/system/maintenance 同源） */
        MaintenanceStatusResponse maintenance,
        /** 分组组件实时状态列表 */
        List<ComponentStatusItem> components,
        /** 最近观测到的状态变更与维护事件（时间倒序） */
        List<StatusEventItem> recentEvents) {

    public record ComponentStatusItem(
            /** 组件标识：console-api / orchestrator / trigger / workers / database / redis / object-store */
            String code,
            /** 分组：CONTROL_PLANE / WORKERS / INFRASTRUCTURE */
            String group,
            /** 组件态：OPERATIONAL / DEGRADED / OUTAGE / MAINTENANCE / UNKNOWN */
            String status,
            /** 可选熔断器状态：CLOSED / HALF_OPEN / OPEN / FORCED_OPEN */
            String circuitBreakerState,
            /** 可选在线实例数（如当前租户在线 Worker 数） */
            Integer activeCount,
            /** 可选注册总实例数（如当前租户注册 Worker 数） */
            Integer totalCount,
            /** 本组件检测时间（ISO-8601 UTC） */
            String checkedAt) {}

    public record StatusEventItem(
            String id,
            String componentCode,
            String fromStatus,
            String toStatus,
            /** info / warning / danger */
            String severity,
            String summary,
            String occurredAt) {}
}
