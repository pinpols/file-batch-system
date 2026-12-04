package io.github.pinpols.batch.console.domain.notification.application.contract.response;

import java.time.Instant;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;

import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.domain.notification.view.NotificationChannelRow;

/**
 * 通知渠道行响应（{@code NotificationChannelMapper.selectByTenant/selectByCode} 投影）。
 *
 * <p><b>wire 红线</b>：该 mapper 显式列出 snake_case 列且不带别名，响应键为 camelCase（2026-12-04 收口）（{@code channel_code}
 * 等）。故多词字段按 Java 组件名输出 camelCase，JSON 键一字不差。{@code config_json} 为 jsonb
 * 列，保留对象结构并递归掩码常规凭据键与 webhook URL。
 *
 * <p>MyBatis {@code resultType="map"} 省略 null 列，历史 wire 不含 null 键 → {@code NON_NULL} 保键集对等。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Builder
public record ConsoleNotificationChannelResponse(
        Long id,
        String tenantId,
        String channelCode,
        String channelName,
        String channelType,
        Object configJson,
        Boolean enabled,
        String createdBy,
        String updatedBy,
        Instant createdAt,
        Instant updatedAt) {

    public static ConsoleNotificationChannelResponse from(NotificationChannelRow row) {
        if (row == null) {
            return null;
        }
        return ConsoleNotificationChannelResponse.builder()
                .id(row.id())
                .tenantId(row.tenantId())
                .channelCode(row.channelCode())
                .channelName(row.channelName())
                .channelType(row.channelType())
                .configJson(safeConfig(row.configJson()))
                .enabled(row.enabled())
                .createdBy(row.createdBy())
                .updatedBy(row.updatedBy())
                .createdAt(row.createdAt())
                .updatedAt(row.updatedAt())
                .build();
    }

    private static Object safeConfig(Object value) {
        if (value == null) {
            return null;
        }
        try {
            Object parsed = value instanceof String json ? JsonUtils.fromJson(json, Object.class) : value;
            if (parsed instanceof String) {
                return SecretMasking.MASKED_VALUE;
            }
            return SecretMasking.maskSensitiveValue(parsed, Set.of("url"));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
