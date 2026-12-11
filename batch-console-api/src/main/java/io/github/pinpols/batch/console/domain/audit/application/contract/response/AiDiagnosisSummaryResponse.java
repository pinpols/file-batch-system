package io.github.pinpols.batch.console.domain.audit.application.contract.response;

import java.time.Instant;
import java.util.List;

/**
 * 服务端二次授权读取实例实态后生成的结构化排错诊断摘要；
 * 所有状态、阻塞节点、采集时间与证据目标均由系统产生，不由大模型编造。
 */
public record AiDiagnosisSummaryResponse(
        String category,
        String objectType,
        String objectId,
        String bizDate,
        String status,
        List<String> blockedNodes,
        int impactedCount,
        String confirmedReason,
        Instant collectedAt,
        List<AiDiagnosisEvidenceResponse> evidences,
        List<AiDiagnosisActionResponse> suggestedActions) {}
