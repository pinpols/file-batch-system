package io.github.pinpols.batch.console.domain.notification.application.contract.response;

import java.time.Instant;
import java.util.Set;

import org.springframework.web.util.HtmlUtils;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.ConsoleTextSanitizer;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.domain.notification.view.NotificationDeliveryLogRow;

/**
 * 通知投递日志行响应（{@code NotificationDeliveryLogMapper.selectByTenant} 投影）。
 *
 * <p><b>wire 红线</b>：mapper 显式列出 snake_case 列且不带别名，响应键为 camelCase（2026-12-04 收口）（{@code delivery_status} /
 * {@code error_message} 等）。多词字段按 Java 组件名输出 camelCase。 {@code payload_json /
 * error_args} 为 jsonb 列，响应前遮罩敏感值并保留为 {@code Object}。{@code rule_id / alert_event_id} 为 BIGINT
 * （{@code alert_event_id} 可空）。
 *
 * <p>MyBatis {@code resultType="map"} 省略 null 列 → {@code NON_NULL} 保键集对等。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Builder
public record ConsoleNotificationDeliveryLogResponse(
        Long id,
        String tenantId,
        Long ruleId,
        String channelCode,
        String eventType,
        Long alertEventId,
        Object payloadJson,
        String deliveryStatus,
        String errorMessage,
        String errorKey,
        Object errorArgs,
        Integer attempt,
        Instant createdAt) {

    /** 回显错误信息长度上限，与 notification_delivery_log.error_message VARCHAR(1024)（V49）一致。 */
    private static final int ERROR_MESSAGE_MAX_LENGTH = 1024;

    public static ConsoleNotificationDeliveryLogResponse from(NotificationDeliveryLogRow row) {
        if (row == null) {
            return null;
        }
        return ConsoleNotificationDeliveryLogResponse.builder()
                .id(row.id())
                .tenantId(row.tenantId())
                .ruleId(row.ruleId())
                .channelCode(row.channelCode())
                .eventType(row.eventType())
                .alertEventId(row.alertEventId())
                .payloadJson(maskJsonValue(row.payloadJson()))
                .deliveryStatus(row.deliveryStatus())
                .errorMessage(safeErrorMessage(row.errorMessage()))
                .errorKey(row.errorKey())
                .errorArgs(maskJsonValue(row.errorArgs()))
                .attempt(row.attempt())
                .createdAt(row.createdAt())
                .build();
    }

    private static Object maskJsonValue(String json) {
        return json == null ? null : SecretMasking.maskSensitiveValue(JsonUtils.fromJson(json, Object.class), Set.of());
    }

    private static String safeErrorMessage(String storedErrorMessage) {
        if (storedErrorMessage == null) {
            return null;
        }
        String decoded = HtmlUtils.htmlUnescape(storedErrorMessage);
        String normalized = ConsoleTextSanitizer.normalize(decoded);
        String masked = SwallowedExceptionLogger.safeMessage(normalized, ERROR_MESSAGE_MAX_LENGTH);
        return ConsoleTextSanitizer.safeDisplay(masked, ERROR_MESSAGE_MAX_LENGTH);
    }
}
