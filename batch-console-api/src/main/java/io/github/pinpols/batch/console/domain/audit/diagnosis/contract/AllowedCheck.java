package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.util.List;
import java.util.Objects;

/**
 * 服务端授权并允许呈现的只读检查项候选。
 *
 * <p>{@code mandatory=true} 的必看项固定展示，模型不得隐藏或降低其优先级；{@code requiredRefs} 约束模型引用该检查项时必须满足的证据前提。
 */
public record AllowedCheck(String id, String code, List<String> requiredRefs, boolean mandatory) {

    public AllowedCheck {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(code, "code must not be null");
        requiredRefs = requiredRefs == null ? List.of() : List.copyOf(requiredRefs);
    }
}
