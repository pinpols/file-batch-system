package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.util.List;
import java.util.Objects;

/** 模型返回的单条候选检查项排序结果，必须携带对应的证据/发现引用。 */
public record RankedCheckItem(String checkRef, List<String> supportRefs) {

    public RankedCheckItem {
        Objects.requireNonNull(checkRef, "checkRef must not be null");
        supportRefs = supportRefs == null ? List.of() : List.copyOf(supportRefs);
    }
}
