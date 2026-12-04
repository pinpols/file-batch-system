package io.github.pinpols.batch.console.domain.notification.application.contract.response;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;

import io.github.pinpols.batch.console.domain.notification.view.AlertRoutingConfigRow;

/**
 * 告警路由配置行响应（{@code AlertRoutingConfigMapper} 投影）。
 *
 * <p>mapper 列不带别名，数据库列保持 snake_case；响应键按 Java 组件名输出 camelCase（2026-12-04 收口）。
 * {@code alert_routing_config} 全列均为标量（无 jsonb），列集完全已知，故按 {@code
 * select *} 全列枚举为一个 record，同时服务 list / create / update 三个端点：
 *
 * <ul>
 *   <li>{@code list}（{@code selectByQuery} 显式列，不含 {@code created_by/updated_by/is_deleted}）；
 *   <li>{@code create/update}（{@code selectByUniqueKey/selectById} 为 {@code select *}，含全部列）。
 * </ul>
 *
 * <p>MyBatis {@code resultType="map"} 省略 null 列，{@code NON_NULL} 使各端点缺省的列自动省略 → 保持各端点缺省列的省略行为。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Builder
public record ConsoleAlertRoutingResponse(
        Long id,
        String tenantId,
        String routeCode,
        String routeName,
        String team,
        String alertGroup,
        String severity,
        String receiver,
        String groupBy,
        Integer groupWaitSeconds,
        Integer groupIntervalSeconds,
        Integer repeatIntervalSeconds,
        Boolean enabled,
        String description,
        String createdBy,
        String updatedBy,
        Instant createdAt,
        Instant updatedAt,
        Boolean isDeleted) {

    public static ConsoleAlertRoutingResponse from(AlertRoutingConfigRow row) {
        if (row == null) {
            return null;
        }
        return ConsoleAlertRoutingResponse.builder()
                .id(row.id())
                .tenantId(row.tenantId())
                .routeCode(row.routeCode())
                .routeName(row.routeName())
                .team(row.team())
                .alertGroup(row.alertGroup())
                .severity(row.severity())
                .receiver(row.receiver())
                .groupBy(row.groupBy())
                .groupWaitSeconds(row.groupWaitSeconds())
                .groupIntervalSeconds(row.groupIntervalSeconds())
                .repeatIntervalSeconds(row.repeatIntervalSeconds())
                .enabled(row.enabled())
                .description(row.description())
                .createdBy(row.createdBy())
                .updatedBy(row.updatedBy())
                .createdAt(row.createdAt())
                .updatedAt(row.updatedAt())
                .isDeleted(row.isDeleted())
                .build();
    }
}
