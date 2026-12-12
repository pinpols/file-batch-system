package io.github.pinpols.batch.console.application.audit.diagnosis;

/**
 * 模型外发门控与预算并发守卫端口。
 *
 * <p>负责统一核验 AI 总开关、场景开关、租户试点、角色白名单、预算预留与并发槽位；无论模型成功、失败还是超时，都通过 {@link OutboundPermit#close()}
 * 释放资源并完成结算。
 */
public interface DiagnosisOutboundGate {

    OutboundGateDecision acquire(DiagnosisRequest request);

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

        @Override
        void close();
    }
}
