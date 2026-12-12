package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.util.List;
import java.util.Objects;

/** 确定性规则引擎产出的诊断发现项。 */
public record DiagnosisFinding(String id, String code, List<String> evidenceRefs, boolean confirmed) {

    public DiagnosisFinding {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(code, "code must not be null");
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
    }
}
