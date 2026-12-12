package io.github.pinpols.batch.console.application.audit.diagnosis;

/**
 * 诊断主体与对象级授权端口（位于跨上下文应用层）。
 *
 * <p>负责按当前认证主体、目标租户、业务读权限与字段范围核验目标对象可见性，并在推理返回后复核权限未撤销。
 */
public interface DiagnosisAuthorizationPort {

    DiagnosisAuthorizationDecision authorize(DiagnosisRequest request);
}
