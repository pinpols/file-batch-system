package io.github.pinpols.batch.console.domain.audit.entity;

import java.time.Instant;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Console AI 诊断有效性反馈实体（仅保存受控枚举与脱敏快照引用，不采集业务原文）。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConsoleAiDiagnosisFeedbackEntity {
    private Long id;
    private String tenantId;
    private String operatorId;
    private String scenario;
    private String targetType;
    private String snapshotRef;
    private String rating;
    private String reasonCode;
    private boolean modelInvoked;
    private boolean degraded;
    private Instant createdAt;
    private Instant updatedAt;
}
