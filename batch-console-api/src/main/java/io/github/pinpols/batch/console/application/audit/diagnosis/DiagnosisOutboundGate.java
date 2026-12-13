package io.github.pinpols.batch.console.application.audit.diagnosis;

/**
 * 模型外发门控与预算并发守卫端口。
 *
 * <p>负责统一核验 AI 总开关、场景开关、租户试点、角色白名单、预算预留与并发槽位；无论模型成功、失败还是超时，都通过 {@link OutboundPermit#close()}
 * 释放资源并完成结算。
 */
public interface DiagnosisOutboundGate {

    OutboundGateDecision acquire(DiagnosisRequest request);

    /** 携带实际待外发投影负载申请门控许可，使预算预留与真实输入规模一致。 */
    default OutboundGateDecision acquire(DiagnosisRequest request, String estimatedPromptPayload) {
        return acquire(request);
    }

    record OutboundGateDecision(boolean permitted, String reasonCode, OutboundPermit permit) {

        public static OutboundGateDecision allow(OutboundPermit permit) {
            return new OutboundGateDecision(true, null, permit);
        }

        public static OutboundGateDecision deny(String reasonCode) {
            return new OutboundGateDecision(false, reasonCode, OutboundPermit.NOOP);
        }
    }

    interface OutboundPermit extends AutoCloseable {
        OutboundPermit NOOP = () -> {};

        /** 标记已实际发起外部模型调用；此后若无实测用量则关闭时必须按保守预留结算而非仅释放。 */
        default void markModelInvoked() {}

        /** 标记本次受控外发调用成功，供门控重置连续失败计数与熔断状态。 */
        default void recordSuccess() {}

        /** 标记本次受控外发调用成功并上报实测用量，供门控按实测金额结算月度预算。 */
        default void recordSuccess(String provider, Integer promptTokens, Integer completionTokens) {
            recordSuccess();
        }

        /** 标记本次受控外发调用失败，供门控累计失败并在达阈值时打开熔断器。 */
        default void recordFailure() {}

        @Override
        void close();
    }
}
