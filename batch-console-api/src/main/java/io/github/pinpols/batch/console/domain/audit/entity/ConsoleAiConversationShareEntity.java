package io.github.pinpols.batch.console.domain.audit.entity;

import java.time.Instant;
import java.time.OffsetDateTime;

import lombok.Data;

@Data
public class ConsoleAiConversationShareEntity {

    private String shareToken;
    private String tenantId;
    private String conversationId;
    private String ownerUserId;
    private String title;
    private Long maxTurnNo;
    private Instant createdAt;
    private OffsetDateTime expiresAt;
    private Instant revokedAt;
}
