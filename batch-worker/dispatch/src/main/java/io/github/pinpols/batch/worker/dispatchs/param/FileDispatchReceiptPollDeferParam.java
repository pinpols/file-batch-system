package io.github.pinpols.batch.worker.dispatchs.param;

import lombok.Builder;

/** 回执查询改期参数：释放领取并按有上限的指数退避设置下次可查时间，同时核对当前投递身份。 */
@Builder
public record FileDispatchReceiptPollDeferParam(
        String tenantId,
        Long fileId,
        String channelCode,
        String externalRequestId,
        Integer dispatchAttempt,
        String claimToken,
        long backoffBaseSeconds,
        long backoffMaxSeconds) {}
