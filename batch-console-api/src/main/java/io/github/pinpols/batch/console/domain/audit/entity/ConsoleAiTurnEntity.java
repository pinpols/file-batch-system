package io.github.pinpols.batch.console.domain.audit.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import lombok.Data;

@Data
public class ConsoleAiTurnEntity {

    private Long id;
    private String tenantId;
    private String conversationId;
    private Long turnNo;
    private UUID clientTurnId;
    private String contextVersion;
    private String authScope;
    private String resourceType;
    private String resourceId;
    private String promptText;
    private String responseText;
    private String turnStatus;
    private String promptDecision;
    private String modelName;
    private Integer promptTokens;
    private Integer completionTokens;
    private BigDecimal estimatedCostUsd;
    private Instant createdAt;
    private Instant completedAt;
}
