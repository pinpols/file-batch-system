package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.Builder;
import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.page.CursorCodec;
import io.github.pinpols.batch.common.service.BatchObjectCryptoService;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.ConsoleTextSanitizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentBindingInput;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiTurnStartInput;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiConversationEntity;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiConversationShareEntity;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiTurnEntity;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiConversationMapper;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiConversationMapper.TurnStatus;
import io.github.pinpols.batch.console.domain.audit.param.ConsoleAiConversationAllocateTurnNoParam;
import io.github.pinpols.batch.console.domain.audit.query.ConsoleAiConversationPageByOwnerQuery;
import io.github.pinpols.batch.console.domain.audit.query.ConsoleAiConversationTurnsQuery;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;

/** 按租户和所有者隔离持久化 AI 会话。 */
@Service
@RequiredArgsConstructor
public class ConsoleAiConversationService {

    /** 会话分页游标文本的长度上限，解码前先拒绝超长输入；游标不落库。 */
    private static final int CURSOR_MAX_LENGTH = 512;

    /**
     * 游标中的会话 ID，对应 console_ai_conversation.id VARCHAR(128)
     * （V218__console_ai_conversations_and_cost_usage.sql）。
     */
    private static final int CONVERSATION_ID_MAX_LENGTH = 128;

    /** 单次查询会话轮次的条数上限。 */
    private static final int MAX_TURNS_PER_QUERY = 100;

    private static final Pattern SHARE_TOKEN_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");
    private static final SecureRandom SHARE_TOKEN_RANDOM = new SecureRandom();

    private static final String SUPPORTED_CONTEXT_VERSION = "v1";
    private static final String IN_PROGRESS = "IN_PROGRESS";
    private static final String COMPLETE = "COMPLETE";
    private static final String FAILED = "FAILED";
    private static final String REJECTED = "REJECTED";

    private final ConsoleAiConversationMapper mapper;
    private final ConsoleAiProperties properties;
    private final BatchObjectCryptoService cryptoService;
    private final ConsoleAiAttachmentService attachmentService;

    @Transactional
    public StartedTurn beginTurn(ConsoleAiTurnStartInput input) {
        String tenantId = input.tenantId();
        String ownerUserId = input.ownerUserId();
        String requestedConversationId = input.requestedConversationId();
        String contextVersion = input.contextVersion();
        UUID clientTurnId = input.clientTurnId();
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        if (!SUPPORTED_CONTEXT_VERSION.equals(contextVersion)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
        mapper.setTenantContext(tenantId);

        if (clientTurnId != null && mapper.selectByClientTurnId(tenantId, ownerUserId, clientTurnId) != null) {
            throw BizException.of(ResultCode.CONFLICT, "error.common.state_conflict");
        }

        boolean creating = !EmptyValues.hasText(requestedConversationId);
        String conversationId = creating ? UUID.randomUUID().toString() : requestedConversationId;
        OffsetDateTime now = nowUtc();
        int retentionDays = properties.getPersistence().getRetentionDays();
        Duration retentionDuration = Duration.ofDays(retentionDays);
        OffsetDateTime expiresAt = now.plus(retentionDuration);
        lockOrCreateConversation(input, conversationId, creating, now, expiresAt);

        List<ConsoleAiTurnEntity> history = mapper.selectRecentCompleteTurns(
                tenantId, conversationId, properties.getPersistence().getMaxHistoryTurns());
        Collections.reverse(history);
        history = boundHistory(history, properties.getPersistence().getMaxHistoryChars());
        Long turnNo = allocateTurn(input, conversationId, expiresAt);
        persistStartedTurn(input, conversationId, turnNo);
        bindTurnAttachments(input, conversationId, turnNo, expiresAt);
        return new StartedTurn(conversationId, turnNo, history);
    }

    private void bindTurnAttachments(
            ConsoleAiTurnStartInput input, String conversationId, Long turnNo, OffsetDateTime expiresAt) {
        ConsoleAiAttachmentBindingInput attachmentBinding = ConsoleAiAttachmentBindingInput.builder()
                .tenantId(input.tenantId())
                .ownerUserId(input.ownerUserId())
                .ids(input.attachmentIds())
                .conversationId(conversationId)
                .turnNo(turnNo)
                .expiresAt(expiresAt.toInstant())
                .build();
        attachmentService.bind(attachmentBinding);
    }

    private Long allocateTurn(ConsoleAiTurnStartInput input, String conversationId, OffsetDateTime expiresAt) {
        ConsoleAiConversationAllocateTurnNoParam consoleAiConversationAllocateTurnNoParam =
                ConsoleAiConversationAllocateTurnNoParam.builder()
                        .tenantId(input.tenantId())
                        .conversationId(conversationId)
                        .ownerUserId(input.ownerUserId())
                        .expiresAt(expiresAt)
                        .contextVersion(input.contextVersion())
                        .build();
        Long turnNo = mapper.allocateTurnNo(consoleAiConversationAllocateTurnNoParam);
        if (turnNo == null) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        return turnNo;
    }

    private void lockOrCreateConversation(
            ConsoleAiTurnStartInput input,
            String conversationId,
            boolean creating,
            OffsetDateTime now,
            OffsetDateTime expiresAt) {
        ConsoleAiConversationEntity conversation = mapper.selectForUpdate(input.tenantId(), conversationId);
        if (conversation != null) {
            if (!input.ownerUserId().equals(conversation.getOwnerUserId())
                    || !conversation.getExpiresAt().isAfter(now)) {
                throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
            }
            return;
        }
        if (!creating) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        ConsoleAiConversationEntity created = new ConsoleAiConversationEntity();
        created.setId(conversationId);
        created.setTenantId(input.tenantId());
        created.setOwnerUserId(input.ownerUserId());
        created.setTitle(deriveConversationTitle(input.prompt()));
        created.setContextVersion(input.contextVersion());
        created.setExpiresAt(expiresAt);
        mapper.insertConversation(created);
    }

    private static final java.util.regex.Pattern PAGE_CONTEXT_TITLE_PATTERN = java.util.regex.Pattern.compile(
            "^(?:请)?(?:结合|基于|针对|围绕)(?:当前|控制台)?(?:的)?[「『\"']([^」』\"']{2,16})[」』\"'](?:页面|视图|模块)?[，,：:\\s]*(.*)$");
    private static final java.util.regex.Pattern TRACE_TITLE_PATTERN = java.util.regex.Pattern.compile(
            "^(?:请)?(?:结合|排查|查看|分析)?(?:链路\\s*ID|traceId|trace_id)\\s*[=:：]?\\s*([A-Za-z0-9_-]{8,64})[，,：:\\s]*(.*)$",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern LEAD_FILLER_PATTERN = java.util.regex.Pattern.compile(
            "^(?:请)?(?:帮我|帮忙)?(?:结合当前租户|针对当前租户|结合当前状态|结合实时数据)?(?:汇总|梳理|分析|说明|解释|排查|检查|查看|列出|总结)(?:一下|当前租户)?(?:最常见的|最近的|当前的|一下)?\\s*");

    /** 从首轮提问自动提炼简洁会话标题（剥离模板客套前缀并保留页面/链路主题），写入明文列前先脱敏。 */
    static String deriveConversationTitle(String rawPrompt) {
        if (EmptyValues.isBlank(rawPrompt)) {
            return "AI conversation";
        }
        String redacted = ConsoleAiSensitiveDataRedactor.redact(rawPrompt);
        String cleaned = redacted.replaceAll("[\\r\\n\\t]+", " ")
                .replaceAll("[#*`>]+", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
        if (EmptyValues.isEmpty(cleaned)) {
            return "AI conversation";
        }
        String prefix = "";
        String body = cleaned;
        java.util.regex.Matcher pageMatcher = PAGE_CONTEXT_TITLE_PATTERN.matcher(body);
        if (pageMatcher.matches()) {
            prefix = pageMatcher.group(1).trim();
            body = pageMatcher.group(2).trim();
        } else {
            java.util.regex.Matcher traceMatcher = TRACE_TITLE_PATTERN.matcher(body);
            if (traceMatcher.matches()) {
                prefix = "链路 " + traceMatcher.group(1).substring(0, 8);
                body = traceMatcher.group(2).trim();
            }
        }
        body = LEAD_FILLER_PATTERN
                .matcher(body)
                .replaceFirst("")
                .replaceAll("[。？！?!]+$", "")
                .trim();
        String combined = EmptyValues.isNotEmpty(prefix) && EmptyValues.isNotEmpty(body) && !body.startsWith(prefix)
                ? prefix + " · " + body
                : (EmptyValues.isNotEmpty(prefix) ? prefix : (EmptyValues.isNotEmpty(body) ? body : cleaned));
        int maxChars = 24;
        if (combined.length() <= maxChars) {
            return combined;
        }
        return combined.substring(0, maxChars).trim() + "…";
    }

    /** 轮次分配后保存加密提示词；插入冲突仍回滚外层事务，附件只在该记录写入成功后绑定。 */
    private void persistStartedTurn(ConsoleAiTurnStartInput input, String conversationId, Long turnNo) {
        ConsoleAiTurnEntity turn = new ConsoleAiTurnEntity();
        turn.setTenantId(input.tenantId());
        turn.setConversationId(conversationId);
        turn.setTurnNo(turnNo);
        turn.setClientTurnId(input.clientTurnId());
        turn.setContextVersion(input.contextVersion());
        turn.setAuthScope(input.authScope());
        turn.setResourceType(input.resourceType());
        turn.setResourceId(input.resourceId());
        int maxPromptLength = properties.getMaxPromptLength();
        String sanitizedPrompt = ConsoleTextSanitizer.safeInput(input.prompt(), maxPromptLength);
        String encryptedPrompt = encryptText(sanitizedPrompt);
        turn.setPromptText(encryptedPrompt);
        if (mapper.insertTurn(turn) != 1) {
            throw BizException.of(ResultCode.CONFLICT, "error.common.state_conflict");
        }
    }

    @Transactional
    public void completeTurn(TurnCompletion completion) {
        mapper.setTenantContext(completion.tenantId());
        String status =
                switch (completion.decision() == null ? "" : completion.decision()) {
                    case FAILED -> FAILED;
                    case "REJECTED_SCOPE", "REJECTED_SAFETY", "REJECTED_DISABLED", "REJECTED_BUDGET" -> REJECTED;
                    default -> COMPLETE;
                };
        ConsoleAiTurnEntity turn = new ConsoleAiTurnEntity();
        turn.setTenantId(completion.tenantId());
        turn.setConversationId(completion.conversationId());
        turn.setTurnNo(completion.turnNo());
        int maxResponseLength = properties.getMaxResponseLength();
        String sanitizedResponse = ConsoleTextSanitizer.safeInput(completion.response(), maxResponseLength);
        String encryptedResponse = encryptText(sanitizedResponse);
        turn.setResponseText(encryptedResponse);
        turn.setTurnStatus(status);
        turn.setPromptDecision(completion.decision());
        turn.setModelName(completion.modelName());
        turn.setPromptTokens(completion.promptTokens());
        turn.setCompletionTokens(completion.completionTokens());
        turn.setEstimatedCostUsd(completion.estimatedCostUsd());
        int updated = mapper.completeTurn(turn);
        if (updated != 1) {
            throw new IllegalStateException("AI conversation turn was not in progress");
        }
    }

    @Transactional(readOnly = true)
    public List<ConversationView> list(String tenantId, String ownerUserId, int requestedLimit) {
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        mapper.setTenantContext(tenantId);
        int limit = conversationPageLimit(requestedLimit);
        List<ConsoleAiConversationEntity> conversations = mapper.selectByOwner(tenantId, ownerUserId, limit);
        return conversations.stream()
                .map(row -> new ConversationView(
                        row.getId(),
                        row.getTitle(),
                        row.getContextVersion(),
                        row.getCreatedAt(),
                        row.getUpdatedAt(),
                        row.getExpiresAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<ConversationView> page(String tenantId, String ownerUserId, String cursor, int requestedLimit) {
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        CursorPosition position = decodeCursor(cursor);
        mapper.setTenantContext(tenantId);
        int limit = conversationPageLimit(requestedLimit);
        ConsoleAiConversationPageByOwnerQuery consoleAiConversationPageByOwnerQuery =
                ConsoleAiConversationPageByOwnerQuery.builder()
                        .tenantId(tenantId)
                        .ownerUserId(ownerUserId)
                        .beforeUpdatedAt(position.updatedAt())
                        .beforeId(position.id())
                        .limit(limit + 1)
                        .build();
        List<ConsoleAiConversationEntity> rows = mapper.selectPageByOwner(consoleAiConversationPageByOwnerQuery);
        boolean hasMore = rows.size() > limit;
        List<ConsoleAiConversationEntity> visible = rows.subList(0, Math.min(rows.size(), limit));
        List<ConversationView> items = visible.stream()
                .map(row -> new ConversationView(
                        row.getId(),
                        resolveDisplayTitle(tenantId, ownerUserId, row),
                        row.getContextVersion(),
                        row.getCreatedAt(),
                        row.getUpdatedAt(),
                        row.getExpiresAt()))
                .toList();
        String nextCursor = null;
        if (hasMore) {
            ConsoleAiConversationEntity lastVisible = visible.get(visible.size() - 1);
            String lastUpdatedAt = lastVisible.getUpdatedAt().toString();
            String lastConversationId = lastVisible.getId();
            Map<String, Object> cursorValues = Map.of("updatedAt", lastUpdatedAt, "id", lastConversationId);
            nextCursor = CursorCodec.encode(cursorValues);
        }
        return PageResponse.cursor(items, limit, nextCursor);
    }

    private String resolveDisplayTitle(String tenantId, String ownerUserId, ConsoleAiConversationEntity row) {
        String stored = row.getTitle();
        if (EmptyValues.hasText(stored) && !"AI conversation".equalsIgnoreCase(stored.trim())) {
            return stored.trim();
        }
        try {
            ConsoleAiConversationTurnsQuery query = ConsoleAiConversationTurnsQuery.builder()
                    .tenantId(tenantId)
                    .conversationId(row.getId())
                    .ownerUserId(ownerUserId)
                    .limit(10)
                    .build();
            List<ConsoleAiTurnEntity> turns = mapper.selectTurns(query);
            if (EmptyValues.isNotEmpty(turns)) {
                ConsoleAiTurnEntity earliest = turns.get(turns.size() - 1);
                String firstPrompt = decryptText(earliest.getPromptText());
                String derived = deriveConversationTitle(firstPrompt);
                if (EmptyValues.hasText(derived) && !"AI conversation".equals(derived)) {
                    return derived;
                }
            }
        } catch (RuntimeException ignored) {
            // 历史标题兜底解析失败不影响会话分页列表展示
        }
        return EmptyValues.hasText(stored) ? stored : "AI conversation";
    }

    private int conversationPageLimit(int requestedLimit) {
        int minimumLimit = Math.max(requestedLimit, 1);
        return Math.min(minimumLimit, properties.getPersistence().getConversationPageSize());
    }

    private CursorPosition decodeCursor(String cursor) {
        if (!EmptyValues.hasText(cursor)) {
            return new CursorPosition(null, null);
        }
        if (cursor.length() > CURSOR_MAX_LENGTH) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
        Map<String, Object> values = CursorCodec.decode(cursor);
        if (!(values.get("updatedAt") instanceof String updatedAt)
                || !(values.get("id") instanceof String id)
                || EmptyValues.isBlank(id)
                || id.length() > CONVERSATION_ID_MAX_LENGTH) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
        try {
            Instant parsedUpdatedAt = Instant.parse(updatedAt);
            return new CursorPosition(parsedUpdatedAt, id);
        } catch (DateTimeParseException exception) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
    }

    @Transactional(readOnly = true)
    public boolean hasCompletedTurn(String tenantId, String ownerUserId, String conversationId) {
        requireOwner(ownerUserId);
        mapper.setTenantContext(tenantId);
        if (mapper.selectActiveByOwner(tenantId, conversationId, ownerUserId) == null) {
            return false;
        }
        List<String> completedStatuses = List.of(TurnStatus.COMPLETE.name());
        List<ConsoleAiTurnEntity> completedTurns =
                mapper.selectRecentTurnsByStatuses(tenantId, conversationId, 1, completedStatuses);
        return EmptyValues.isNotEmpty(completedTurns);
    }

    @Transactional(readOnly = true)
    public List<TurnView> turns(
            String tenantId, String ownerUserId, String conversationId, Long beforeTurnNo, int requestedLimit) {
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        mapper.setTenantContext(tenantId);
        if (mapper.selectActiveByOwner(tenantId, conversationId, ownerUserId) == null) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        int atLeastOneTurn = Math.max(requestedLimit, 1);
        int limit = Math.min(atLeastOneTurn, MAX_TURNS_PER_QUERY);
        ConsoleAiConversationTurnsQuery consoleAiConversationTurnsQuery = ConsoleAiConversationTurnsQuery.builder()
                .tenantId(tenantId)
                .conversationId(conversationId)
                .ownerUserId(ownerUserId)
                .beforeTurnNo(beforeTurnNo)
                .limit(limit)
                .build();
        List<ConsoleAiTurnEntity> turns = mapper.selectTurns(consoleAiConversationTurnsQuery);
        return turns.stream().map(this::toTurnView).toList();
    }

    @Transactional(readOnly = true)
    public ClientTurnView byClientTurnId(String tenantId, String ownerUserId, UUID clientTurnId) {
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        mapper.setTenantContext(tenantId);
        ConsoleAiTurnEntity row = mapper.selectByClientTurnId(tenantId, ownerUserId, clientTurnId);
        if (row == null) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        String conversationId = row.getConversationId();
        TurnView turn = toTurnView(row);
        return new ClientTurnView(conversationId, turn);
    }

    private TurnView toTurnView(ConsoleAiTurnEntity row) {
        long turnNo = row.getTurnNo();
        UUID clientTurnId = row.getClientTurnId();
        String contextVersion = row.getContextVersion();
        String prompt = decryptText(row.getPromptText());
        String response = decryptText(row.getResponseText());
        return new TurnView(
                turnNo,
                clientTurnId,
                contextVersion,
                prompt,
                response,
                row.getTurnStatus(),
                row.getPromptDecision(),
                row.getModelName(),
                row.getPromptTokens(),
                row.getCompletionTokens(),
                row.getEstimatedCostUsd(),
                row.getCreatedAt(),
                row.getCompletedAt(),
                row.getAuthScope(),
                row.getResourceType(),
                row.getResourceId());
    }

    @Transactional
    public void delete(String tenantId, String ownerUserId, String conversationId) {
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        mapper.setTenantContext(tenantId);
        if (mapper.selectActiveByOwner(tenantId, conversationId, ownerUserId) == null) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        attachmentService.enqueueConversation(tenantId, conversationId);
        mapper.deleteConversation(tenantId, conversationId, ownerUserId);
    }

    @Transactional
    public int deleteExpiredForTenant(String tenantId) {
        mapper.setTenantContext(tenantId);
        OffsetDateTime now = nowUtc();
        attachmentService.enqueueExpiredConversations(tenantId, now.toInstant());
        return mapper.deleteExpired(tenantId, now);
    }

    private List<ConsoleAiTurnEntity> boundHistory(List<ConsoleAiTurnEntity> turns, int maxChars) {
        List<ConsoleAiTurnEntity> bounded = new ArrayList<>();
        int remaining = Math.max(0, maxChars);
        for (int i = turns.size() - 1; i >= 0 && remaining > 0; i--) {
            ConsoleAiTurnEntity turn = turns.get(i);
            String decryptedPrompt = decryptText(turn.getPromptText());
            turn.setPromptText(decryptedPrompt);
            String decryptedResponse = decryptText(turn.getResponseText());
            turn.setResponseText(decryptedResponse);
            int promptLength =
                    turn.getPromptText() == null ? 0 : turn.getPromptText().length();
            int responseLength =
                    turn.getResponseText() == null ? 0 : turn.getResponseText().length();
            int turnLength = promptLength + responseLength;
            if (turnLength > remaining) {
                continue;
            }
            bounded.add(turn);
            remaining -= turnLength;
        }
        Collections.reverse(bounded);
        return bounded;
    }

    private void requirePersistenceEnabled() {
        if (!properties.getPersistence().isEnabled()) {
            throw BizException.of(ResultCode.FORBIDDEN, "error.ai.assistant_not_configured");
        }
        if (cryptoService.isBypassMode()) {
            throw BizException.of(ResultCode.SERVICE_UNAVAILABLE, "error.ai.assistant_not_configured");
        }
    }

    private String encryptText(String value) {
        if (value == null) {
            return null;
        }
        Base64.Encoder encoder = Base64.getEncoder();
        byte[] plaintext = value.getBytes(StandardCharsets.UTF_8);
        byte[] ciphertext = cryptoService.encrypt(plaintext, null);
        return encoder.encodeToString(ciphertext);
    }

    private String decryptText(String value) {
        if (value == null) {
            return null;
        }
        byte[] ciphertext = Base64.getDecoder().decode(value);
        byte[] plaintext = cryptoService.decrypt(ciphertext);
        return new String(plaintext, StandardCharsets.UTF_8);
    }

    @Transactional
    public ShareView createShare(String tenantId, String ownerUserId, String conversationId, Integer expireDays) {
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        mapper.setTenantContext(tenantId);
        ConsoleAiConversationEntity conversation = mapper.selectActiveByOwner(tenantId, conversationId, ownerUserId);
        if (conversation == null) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        long maxTurnNo = conversation.getNextTurnNo() == null ? 0L : conversation.getNextTurnNo() - 1L;
        if (maxTurnNo <= 0L) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
        ConsoleAiProperties.Share shareConfig = properties.getShare();
        int ttlDays = expireDays == null
                ? shareConfig.getDefaultExpireDays()
                : Math.max(shareConfig.getMinExpireDays(), Math.min(expireDays, shareConfig.getMaxExpireDays()));
        OffsetDateTime now = nowUtc();
        OffsetDateTime requestedExpiry = now.plusDays(ttlDays);
        OffsetDateTime conversationExpiry = conversation.getExpiresAt();
        OffsetDateTime effectiveExpiry = conversationExpiry != null && conversationExpiry.isBefore(requestedExpiry)
                ? conversationExpiry
                : requestedExpiry;
        if (!effectiveExpiry.isAfter(now)) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        String token = generateShareToken();
        String title = ConsoleTextSanitizer.safeInput(resolveDisplayTitle(tenantId, ownerUserId, conversation), 160);
        ConsoleAiConversationShareEntity entity = new ConsoleAiConversationShareEntity();
        entity.setShareToken(token);
        entity.setTenantId(tenantId);
        entity.setConversationId(conversationId);
        entity.setOwnerUserId(ownerUserId);
        entity.setTitle(EmptyValues.hasText(title) ? "AI conversation" : title);
        entity.setMaxTurnNo(maxTurnNo);
        entity.setExpiresAt(effectiveExpiry);
        mapper.insertShare(entity);
        return new ShareView(
                token, conversationId, entity.getTitle(), ownerUserId, maxTurnNo, now.toInstant(), effectiveExpiry);
    }

    @Transactional(readOnly = true)
    public List<ShareView> listShares(String tenantId, String ownerUserId, String conversationId) {
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        mapper.setTenantContext(tenantId);
        if (mapper.selectActiveByOwner(tenantId, conversationId, ownerUserId) == null) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        return mapper
                .selectActiveSharesByOwner(
                        tenantId,
                        conversationId,
                        ownerUserId,
                        properties.getShare().getMaxActiveSharesPerConversation())
                .stream()
                .map(row -> new ShareView(
                        row.getShareToken(),
                        row.getConversationId(),
                        row.getTitle(),
                        row.getOwnerUserId(),
                        row.getMaxTurnNo() == null ? 0L : row.getMaxTurnNo(),
                        row.getCreatedAt(),
                        row.getExpiresAt()))
                .toList();
    }

    @Transactional
    public void revokeShare(String tenantId, String ownerUserId, String conversationId, String shareToken) {
        requirePersistenceEnabled();
        requireOwner(ownerUserId);
        if (!EmptyValues.hasText(shareToken)
                || !SHARE_TOKEN_PATTERN.matcher(shareToken).matches()) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        mapper.setTenantContext(tenantId);
        int updated = mapper.revokeShare(tenantId, conversationId, ownerUserId, shareToken);
        if (updated != 1) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
    }

    @Transactional(readOnly = true)
    public SharedConversationView getSharedConversation(String tenantId, String shareToken) {
        requirePersistenceEnabled();
        if (!EmptyValues.hasText(shareToken)
                || !SHARE_TOKEN_PATTERN.matcher(shareToken).matches()) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        mapper.setTenantContext(tenantId);
        ConsoleAiConversationShareEntity share = mapper.selectActiveShareByToken(tenantId, shareToken);
        if (share == null) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey());
        }
        long maxTurnNo = share.getMaxTurnNo() == null ? 0L : share.getMaxTurnNo();
        List<TurnView> turns =
                mapper.selectSharedTurns(tenantId, share.getConversationId(), maxTurnNo, MAX_TURNS_PER_QUERY).stream()
                        .map(this::toTurnView)
                        .toList();
        return new SharedConversationView(
                share.getShareToken(),
                share.getTenantId(),
                share.getTitle(),
                share.getOwnerUserId(),
                share.getCreatedAt(),
                share.getExpiresAt(),
                turns);
    }

    private String generateShareToken() {
        byte[] bytes = new byte[properties.getShare().getTokenBytes()];
        SHARE_TOKEN_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void requireOwner(String ownerUserId) {
        if (!EmptyValues.hasText(ownerUserId)) {
            throw BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey());
        }
    }

    private static OffsetDateTime nowUtc() {
        return OffsetDateTime.ofInstant(BatchDateTimeSupport.utcNow(), ZoneOffset.UTC);
    }

    public record StartedTurn(String conversationId, long turnNo, List<ConsoleAiTurnEntity> history) {}

    @Builder
    public record TurnCompletion(
            String tenantId,
            String conversationId,
            long turnNo,
            String response,
            String decision,
            String modelName,
            Integer promptTokens,
            Integer completionTokens,
            BigDecimal estimatedCostUsd) {}

    public record ConversationView(
            String id,
            String title,
            String contextVersion,
            Instant createdAt,
            Instant updatedAt,
            OffsetDateTime expiresAt) {}

    private record CursorPosition(Instant updatedAt, String id) {}

    @Builder
    public record TurnView(
            long turnNo,
            UUID clientTurnId,
            String contextVersion,
            String prompt,
            String response,
            String status,
            String promptDecision,
            String modelName,
            Integer promptTokens,
            Integer completionTokens,
            BigDecimal estimatedCostUsd,
            Instant createdAt,
            Instant completedAt,
            String authScope,
            String resourceType,
            String resourceId) {

        /** 兼容历史 13 参构造器（无授权来源标记，等价于迁移前旧轮次）。 */
        public TurnView(
                long turnNo,
                UUID clientTurnId,
                String contextVersion,
                String prompt,
                String response,
                String status,
                String promptDecision,
                String modelName,
                Integer promptTokens,
                Integer completionTokens,
                BigDecimal estimatedCostUsd,
                Instant createdAt,
                Instant completedAt) {
            this(
                    turnNo,
                    clientTurnId,
                    contextVersion,
                    prompt,
                    response,
                    status,
                    promptDecision,
                    modelName,
                    promptTokens,
                    completionTokens,
                    estimatedCostUsd,
                    createdAt,
                    completedAt,
                    null,
                    null,
                    null);
        }
    }

    public record ClientTurnView(String conversationId, TurnView turn) {}

    public record ShareView(
            String shareToken,
            String conversationId,
            String title,
            String sharedBy,
            long maxTurnNo,
            Instant createdAt,
            OffsetDateTime expiresAt) {}

    public record SharedConversationView(
            String shareToken,
            String tenantId,
            String title,
            String sharedBy,
            Instant createdAt,
            OffsetDateTime expiresAt,
            List<TurnView> turns) {}
}
