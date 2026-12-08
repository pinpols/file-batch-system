package io.github.pinpols.batch.worker.dispatchs.param;

import java.util.List;

import lombok.Builder;

/** 已锁定候选行的领取回写参数：按主键更新，避免外层 UPDATE 扫描整表。 */
@Builder
public record FileDispatchReceiptPollClaimByIdsParam(List<Long> ids, String claimToken, long claimLeaseSeconds) {}
