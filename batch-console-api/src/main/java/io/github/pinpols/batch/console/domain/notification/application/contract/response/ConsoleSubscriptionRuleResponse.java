package io.github.pinpols.batch.console.domain.notification.application.contract.response;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;

import io.github.pinpols.batch.console.domain.notification.view.SubscriptionRuleRow;

/**
 * 订阅规则行响应（{@code SubscriptionRuleMapper.selectByTenant/selectById} 投影）。
 *
 * <p><b>wire 红线</b>：mapper 显式列出 snake_case 列且不带别名，响应键为 camelCase（2026-12-04 收口）（{@code rule_name} / {@code
 * event_types} 等）。多词字段按 Java 组件名输出 camelCase，JSON 键一字不差。 {@code event_types /
 * severity_filter / job_code_filter} 均为文本列（逗号分隔白名单），原样透传为 {@code String}。
 *
 * <p>MyBatis {@code resultType="map"} 省略 null 列 → {@code NON_NULL} 保键集对等。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Builder
public record ConsoleSubscriptionRuleResponse(
        Long id,
        String tenantId,
        String ruleName,
        String channelCode,
        String eventTypes,
        String severityFilter,
        String jobCodeFilter,
        Boolean enabled,
        String createdBy,
        String updatedBy,
        Instant createdAt,
        Instant updatedAt) {

    public static ConsoleSubscriptionRuleResponse from(SubscriptionRuleRow row) {
        if (row == null) {
            return null;
        }
        return ConsoleSubscriptionRuleResponse.builder()
                .id(row.id())
                .tenantId(row.tenantId())
                .ruleName(row.ruleName())
                .channelCode(row.channelCode())
                .eventTypes(row.eventTypes())
                .severityFilter(row.severityFilter())
                .jobCodeFilter(row.jobCodeFilter())
                .enabled(row.enabled())
                .createdBy(row.createdBy())
                .updatedBy(row.updatedBy())
                .createdAt(row.createdAt())
                .updatedAt(row.updatedAt())
                .build();
    }
}
