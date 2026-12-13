package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.util.List;
import java.util.Objects;

/** 推理适配器返回的原始排序结构，须经纯 Java 校验器核验后方可进入最终响应。 */
public record ModelRankingResult(String snapshotRef, List<RankedCheckItem> orderedChecks, RankingUsage usage) {

    public ModelRankingResult(String snapshotRef, List<RankedCheckItem> orderedChecks) {
        this(snapshotRef, orderedChecks, null);
    }

    public ModelRankingResult {
        Objects.requireNonNull(snapshotRef, "snapshotRef must not be null");
        orderedChecks = orderedChecks == null ? List.of() : List.copyOf(orderedChecks);
    }

    /** 模型供应商返回的实测用量，用于预算精确结算；缺失时由外发门控按预留金额保守结算。 */
    public record RankingUsage(String provider, int promptTokens, int completionTokens) {}
}
