package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.util.Set;

/**
 * 场景化只读事实采集端口（跨 ops / job / workflow 业务查询边界）。
 *
 * <p>实现方只消费已有业务只读服务，将业务查询结果映射为受控字典 {@code EvidenceFact}；禁止暴露原始异常栈、动态 Map 或未脱敏日志。
 */
public interface DiagnosisFactCollector {

    DiagnosisFactCollectionResult collect(DiagnosisRequest request, Set<String> allowedFieldScopes);
}
