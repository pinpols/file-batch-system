package io.github.pinpols.batch.console.domain.audit.application.contract.response;

import java.time.Instant;

/** 服务端基于已授权查询生成的排错证据引用；前端按语义目标类型分别映射桌面与移动路由。 */
public record AiDiagnosisEvidenceResponse(String kind, String targetId, String label, Instant collectedAt) {}
