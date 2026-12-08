package io.github.pinpols.batch.worker.dispatchs.param;

import lombok.Builder;

/**
 * 异步回执查询确认参数。
 *
 * <p>按「领取标识 + 外部请求号 + 投递代次」CAS：旧领取、旧请求号或旧代次的迟到回执都不能把重发后的新投递改回 ACKED。
 * 目标状态由仓储传入，前态固定为 SENT 写在 Mapper SQL 的 WHERE 中。
 */
@Builder
public record FileDispatchReceiptPollAckParam(
        String tenantId,
        Long fileId,
        String channelCode,
        String externalRequestId,
        Integer dispatchAttempt,
        String claimToken,
        String receiptCode,
        String dispatchStatus,
        String receiptStatus) {}
