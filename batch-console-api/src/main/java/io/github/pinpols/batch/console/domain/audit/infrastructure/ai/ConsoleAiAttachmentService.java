package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.service.BatchObjectCryptoService;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Hashes;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentBindingInput;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentUseCase;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentUseCase.AttachmentView;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentUseCase.ImageContent;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiAttachmentEntity;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiAttachmentMapper;
import io.github.pinpols.batch.console.domain.audit.param.ConsoleAiAttachmentBindParam;
import io.github.pinpols.batch.console.domain.audit.param.ConsoleAiAttachmentMarkDraftParam;
import io.github.pinpols.batch.console.support.ratelimit.SlidingWindowRateLimiter;

/** 管理 AI 私有图片存储、所有者校验和持久化对象删除意图。 */
@Service
@RequiredArgsConstructor
public class ConsoleAiAttachmentService implements ConsoleAiAttachmentUseCase {

    /** 读取加密附件时在明文上限之外多读的字节数，容纳加密头与认证标签。 */
    private static final int CIPHERTEXT_OVERHEAD_ALLOWANCE_BYTES = 1024;

    /** 单个租户一轮清理最多处理的过期附件对象数。 */
    private static final int CLEANUP_BATCH_SIZE = 100;

    private final ConsoleAiAttachmentMapper mapper;
    private final ConsoleAiProperties aiProperties;
    private final BatchObjectCryptoService cryptoService;
    private final BatchObjectStore objectStore;
    private final PlatformTransactionManager transactionManager;
    private final SlidingWindowRateLimiter rateLimiter;

    @Override
    public AttachmentView upload(String tenantId, String ownerUserId, UUID clientAttachmentId, byte[] input) {
        requireEnabled();
        enforceUploadRate(tenantId, ownerUserId);
        ConsoleAiImageNormalizer.NormalizedImage image =
                ConsoleAiImageNormalizer.normalize(input, aiProperties.getImage());
        String inputSha256 = Hashes.sha256Hex(input);
        UploadReservation reservation = template().execute(status -> {
            return reserveUpload(tenantId, ownerUserId, clientAttachmentId, image, inputSha256);
        });
        ConsoleAiAttachmentEntity row = reservation == null ? null : reservation.row();
        if (row == null) throw unavailable();
        if (!inputSha256.equals(row.getInputSha256())) {
            throw BizException.of(ResultCode.CONFLICT, "error.common.state_conflict");
        }
        if ("DRAFT".equals(row.getStatus()) || "BOUND".equals(row.getStatus())) return view(row);
        if (!reservation.created()) {
            throw BizException.of(ResultCode.CONFLICT, "error.common.state_conflict");
        }
        storeAndMarkDraft(tenantId, row, image);
        ConsoleAiAttachmentEntity refreshedRow = template().execute(status -> {
            mapper.setTenantContext(tenantId);
            return mapper.byId(tenantId, row.getId());
        });
        return view(refreshedRow);
    }

    private void storeAndMarkDraft(
            String tenantId, ConsoleAiAttachmentEntity row, ConsoleAiImageNormalizer.NormalizedImage image) {
        byte[] ciphertext = cryptoService.encrypt(image.bytes(), null);
        objectStore.put(
                attachmentBucket(),
                row.getObjectKey(),
                new ByteArrayInputStream(ciphertext),
                ciphertext.length,
                "application/octet-stream");
        int updated = template().execute(status -> {
            mapper.setTenantContext(tenantId);
            UUID attachmentId = row.getId();
            String mediaType = image.mediaType();
            byte[] normalizedImageBytes = image.bytes();
            int imageByteSize = normalizedImageBytes.length;
            int imageWidth = image.width();
            int imageHeight = image.height();
            ConsoleAiAttachmentMarkDraftParam consoleAiAttachmentMarkDraftParam =
                    ConsoleAiAttachmentMarkDraftParam.builder()
                            .tenantId(tenantId)
                            .id(attachmentId)
                            .mediaType(mediaType)
                            .byteSize(imageByteSize)
                            .width(imageWidth)
                            .height(imageHeight)
                            .build();
            return mapper.markDraft(consoleAiAttachmentMarkDraftParam);
        });
        if (updated != 1) {
            throw unavailable();
        }
    }

    private UploadReservation reserveUpload(
            String tenantId,
            String ownerUserId,
            UUID clientAttachmentId,
            ConsoleAiImageNormalizer.NormalizedImage image,
            String inputSha256) {
        mapper.setTenantContext(tenantId);
        mapper.lockUploadQuota(tenantId);
        ConsoleAiAttachmentEntity existing = mapper.byClientId(tenantId, ownerUserId, clientAttachmentId);
        if (existing != null) return new UploadReservation(existing, false);
        ConsoleAiProperties.Image limits = aiProperties.getImage();
        boolean uploadWouldExceedQuota = mapper.activeDraftCount(tenantId, ownerUserId) >= limits.getMaxDraftsPerUser()
                || mapper.activeDraftBytes(tenantId, ownerUserId) + image.bytes().length
                        > limits.getMaxDraftBytesPerUser()
                || mapper.retainedBytesForUser(tenantId, ownerUserId) + image.bytes().length
                        > limits.getMaxRetainedBytesPerUser()
                || mapper.retainedBytesForTenant(tenantId) + image.bytes().length
                        > limits.getMaxRetainedBytesPerTenant();
        if (uploadWouldExceedQuota) {
            throw BizException.of(ResultCode.RATE_LIMITED, "error.ai.rate_limited");
        }
        ConsoleAiAttachmentEntity created = new ConsoleAiAttachmentEntity();
        created.setTenantId(tenantId);
        created.setId(UUID.randomUUID());
        created.setOwnerUserId(ownerUserId);
        created.setClientAttachmentId(clientAttachmentId);
        created.setInputSha256(inputSha256);
        created.setObjectKey("ai/images/" + UUID.randomUUID());
        created.setByteSize((long) image.bytes().length);
        Instant draftCreatedAt = Instant.now();
        long draftRetentionHours = aiProperties.getImage().getDraftRetentionHours();
        Instant draftExpiresAt = draftCreatedAt.plus(draftRetentionHours, ChronoUnit.HOURS);
        created.setExpiresAt(draftExpiresAt);
        boolean inserted = mapper.insert(created) == 1;
        ConsoleAiAttachmentEntity currentRow = mapper.byClientId(tenantId, ownerUserId, clientAttachmentId);
        return new UploadReservation(currentRow, inserted);
    }

    @Override
    public AttachmentView status(String tenantId, String ownerUserId, UUID clientAttachmentId) {
        requireEnabled();
        if (EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(ownerUserId) || clientAttachmentId == null) {
            throw notFound();
        }
        return template().execute(status -> {
            mapper.setTenantContext(tenantId);
            ConsoleAiAttachmentEntity row = mapper.byClientId(tenantId, ownerUserId, clientAttachmentId);
            boolean attachmentIsMissingOrExpired = !matchesOwnerAndTenant(row, tenantId, ownerUserId)
                    || row.getExpiresAt() == null
                    || row.getExpiresAt().isBefore(Instant.now());
            if (attachmentIsMissingOrExpired) {
                throw notFound();
            }
            return view(row);
        });
    }

    @Override
    public ImageContent content(String tenantId, String ownerUserId, UUID id) {
        ConsoleAiAttachmentEntity row = owned(tenantId, ownerUserId, id);
        if (!"BOUND".equals(row.getStatus())) throw notFound();
        try (InputStream stream = objectStore.get(attachmentBucket(), row.getObjectKey())) {
            int limit = aiProperties.getImage().getMaxFileBytes() + CIPHERTEXT_OVERHEAD_ALLOWANCE_BYTES;
            byte[] encrypted = stream.readNBytes(limit + 1);
            boolean ciphertextExceedsReadLimit = encrypted.length > limit;
            if (ciphertextExceedsReadLimit) {
                throw unavailable();
            }
            boolean hasBatchEncryptedFormat = cryptoService.isEncryptedContent(encrypted);
            if (!hasBatchEncryptedFormat) {
                throw unavailable();
            }
            byte[] decrypted = cryptoService.decrypt(encrypted);
            if (decrypted.length != row.getByteSize()) throw unavailable();
            return new ImageContent(decrypted, row.getMediaType());
        } catch (IOException exception) {
            throw unavailable();
        }
    }

    @Override
    public void deleteDraft(String tenantId, String ownerUserId, UUID id) {
        if (EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(ownerUserId) || id == null) {
            throw notFound();
        }
        template().executeWithoutResult(status -> {
            mapper.setTenantContext(tenantId);
            ConsoleAiAttachmentEntity row = mapper.byId(tenantId, id);
            boolean attachmentCannotBeDeletedByOwner =
                    !matchesOwnerAndTenant(row, tenantId, ownerUserId) || "BOUND".equals(row.getStatus());
            if (attachmentCannotBeDeletedByOwner) {
                throw notFound();
            }
            mapper.enqueueOne(tenantId, id);
            mapper.deleteOne(tenantId, id);
        });
    }

    public List<ConsoleAiAttachmentEntity> validateDrafts(String tenantId, String ownerUserId, List<UUID> ids) {
        requireEnabled();
        boolean attachmentIdsAreInvalid = EmptyValues.isBlank(tenantId)
                || EmptyValues.isBlank(ownerUserId)
                || EmptyValues.isEmpty(ids)
                || ids.size() > aiProperties.getImage().getMaxImages()
                || ids.stream().distinct().count() != ids.size();
        if (attachmentIdsAreInvalid) {
            throw invalid();
        }
        mapper.setTenantContext(tenantId);
        List<ConsoleAiAttachmentEntity> rows = ids.stream()
                .map(id -> {
                    ConsoleAiAttachmentEntity row = mapper.byId(tenantId, id);
                    boolean draftIdentityOrStatusIsInvalid =
                            !matchesOwnerAndTenant(row, tenantId, ownerUserId) || !"DRAFT".equals(row.getStatus());
                    if (draftIdentityOrStatusIsInvalid) {
                        throw notFound();
                    }
                    boolean draftIsUnexpired =
                            row.getExpiresAt() != null && row.getExpiresAt().isAfter(Instant.now());
                    if (!draftIsUnexpired) {
                        throw notFound();
                    }
                    return row;
                })
                .toList();
        long totalAttachmentBytes =
                rows.stream().mapToLong(ConsoleAiAttachmentEntity::getByteSize).sum();
        if (totalAttachmentBytes > aiProperties.getImage().getMaxTotalBytes()) {
            throw invalid();
        }
        return rows;
    }

    public void bind(ConsoleAiAttachmentBindingInput input) {
        List<UUID> ids = input.ids();
        if (EmptyValues.isEmpty(ids)) return;
        String tenantId = input.tenantId();
        String ownerUserId = input.ownerUserId();
        String conversationId = input.conversationId();
        long turnNo = input.turnNo();
        Instant expiresAt = input.expiresAt();
        validateDrafts(tenantId, ownerUserId, ids);
        for (UUID id : ids) {
            ConsoleAiAttachmentBindParam consoleAiAttachmentBindParam = ConsoleAiAttachmentBindParam.builder()
                    .tenantId(tenantId)
                    .id(id)
                    .ownerUserId(ownerUserId)
                    .conversationId(conversationId)
                    .turnNo(turnNo)
                    .expiresAt(expiresAt)
                    .build();
            if (mapper.bind(consoleAiAttachmentBindParam) != 1) {
                throw BizException.of(ResultCode.CONFLICT, "error.common.state_conflict");
            }
        }
    }

    public List<AttachmentView> byTurn(String tenantId, String conversationId, long turnNo) {
        return template().execute(status -> {
            mapper.setTenantContext(tenantId);
            return mapper.byTurn(tenantId, conversationId, turnNo).stream()
                    .map(ConsoleAiAttachmentService::view)
                    .toList();
        });
    }

    public List<ImageContent> contentsForTurn(String tenantId, String ownerUserId, String conversationId, long turnNo) {
        return byTurn(tenantId, conversationId, turnNo).stream()
                .map(attachment -> content(tenantId, ownerUserId, attachment.id()))
                .toList();
    }

    public void enqueueConversation(String tenantId, String conversationId) {
        mapper.setTenantContext(tenantId);
        mapper.enqueueForConversation(tenantId, conversationId);
    }

    public void enqueueExpiredConversations(String tenantId, Instant now) {
        mapper.setTenantContext(tenantId);
        mapper.enqueueExpiredConversations(tenantId, now);
    }

    public void cleanTenant(String tenantId) {
        template().executeWithoutResult(status -> {
            mapper.setTenantContext(tenantId);
            Instant now = Instant.now();
            mapper.enqueueExpiredDrafts(tenantId, now);
            mapper.deleteExpiredDrafts(tenantId, now);
        });
        List<String> keys = template().execute(status -> {
            mapper.setTenantContext(tenantId);
            return mapper.cleanupKeys(tenantId, CLEANUP_BATCH_SIZE);
        });
        if (keys == null) return;
        for (String key : keys) {
            try {
                objectStore.delete(attachmentBucket(), key);
                template().executeWithoutResult(status -> {
                    mapper.setTenantContext(tenantId);
                    mapper.deleteCleanupKey(tenantId, key);
                });
            } catch (RuntimeException exception) {
                template().executeWithoutResult(status -> {
                    mapper.setTenantContext(tenantId);
                    mapper.incrementCleanupAttempts(tenantId, key);
                });
            }
        }
    }

    private String attachmentBucket() {
        return aiProperties.getAttachment().getStorageBucket();
    }

    private ConsoleAiAttachmentEntity owned(String tenantId, String ownerUserId, UUID id) {
        if (EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(ownerUserId) || id == null) {
            throw notFound();
        }
        ConsoleAiAttachmentEntity row = template().execute(status -> {
            mapper.setTenantContext(tenantId);
            return mapper.byId(tenantId, id);
        });
        boolean attachmentIsUnavailableToOwner = !matchesOwnerAndTenant(row, tenantId, ownerUserId)
                || row.getExpiresAt() == null
                || !row.getExpiresAt().isAfter(Instant.now());
        if (attachmentIsUnavailableToOwner) {
            throw notFound();
        }
        return row;
    }

    private static boolean matchesOwnerAndTenant(ConsoleAiAttachmentEntity row, String tenantId, String ownerUserId) {
        if (row == null || EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(ownerUserId)) {
            return false;
        }
        if (!ownerUserId.equals(row.getOwnerUserId())) {
            return false;
        }
        String rowTenantId = row.getTenantId();
        return EmptyValues.hasText(rowTenantId) && tenantId.equals(rowTenantId);
    }

    private void requireEnabled() {
        if (!available()) throw unavailable();
    }

    private void enforceUploadRate(String tenantId, String ownerUserId) {
        try {
            if (!rateLimiter.tryAcquire(
                    "ai:image-upload:tenant:" + tenantId + ":user:" + ownerUserId,
                    aiProperties.getImage().getUploadLimitPerMinute())) {
                throw BizException.of(ResultCode.RATE_LIMITED, "error.ai.rate_limited");
            }
            int dailyLimit = aiProperties.getImage().getUploadLimitPerDay();
            if (dailyLimit > 0
                    && !rateLimiter.tryAcquire(
                            "ai:image-upload:daily:tenant:" + tenantId + ":user:" + ownerUserId,
                            dailyLimit,
                            Duration.ofDays(1))) {
                throw BizException.of(ResultCode.RATE_LIMITED, "error.ai.rate_limited");
            }
        } catch (DataAccessException exception) {
            throw unavailable();
        }
    }

    @Override
    public boolean available() {
        return aiProperties.isImageInputEnabled()
                && aiProperties.getPersistence().isEnabled()
                && !cryptoService.isBypassMode();
    }

    private TransactionTemplate template() {
        return new TransactionTemplate(transactionManager);
    }

    private static AttachmentView view(ConsoleAiAttachmentEntity row) {
        return new AttachmentView(
                row.getId(),
                row.getClientAttachmentId(),
                row.getStatus(),
                row.getMediaType(),
                row.getByteSize(),
                row.getWidth(),
                row.getHeight(),
                row.getExpiresAt());
    }

    private static BizException invalid() {
        return BizException.of(ResultCode.INVALID_ARGUMENT, "error.ai.image_invalid");
    }

    private static BizException notFound() {
        return BizException.of(ResultCode.NOT_FOUND, "error.ai.image_not_found");
    }

    private static BizException unavailable() {
        return BizException.of(ResultCode.SERVICE_UNAVAILABLE, "error.ai.image_unavailable");
    }

    private record UploadReservation(ConsoleAiAttachmentEntity row, boolean created) {}
}
