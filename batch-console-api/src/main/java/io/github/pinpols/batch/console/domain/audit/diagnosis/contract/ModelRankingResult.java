package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.util.List;
import java.util.Objects;

/** 推理适配器返回的原始排序结构，须经纯 Java 校验器核验后方可进入最终响应。 */
public record ModelRankingResult(String snapshotRef, List<RankedCheckItem> orderedChecks) {

    public ModelRankingResult {
        Objects.requireNonNull(snapshotRef, "snapshotRef must not be null");
        orderedChecks = orderedChecks == null ? List.of() : List.copyOf(orderedChecks);
    }
}
