package io.github.pinpols.batch.worker.core.infrastructure;

import static io.github.pinpols.batch.worker.core.infrastructure.PlatformRuntimeValues.defaultText;
import static io.github.pinpols.batch.worker.core.infrastructure.PlatformRuntimeValues.toJson;

import java.time.LocalDate;
import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.constants.BatchFileConstants;
import io.github.pinpols.batch.common.enums.DictEnum;
import io.github.pinpols.batch.common.enums.FileTemplateFormat;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.FileStateMachine;
import io.github.pinpols.batch.worker.core.mapper.PlatformFileRecordView;
import io.github.pinpols.batch.worker.core.mapper.PlatformFileRuntimeMapper;
import io.github.pinpols.batch.worker.core.param.PlatformFileInsertParam;
import io.github.pinpols.batch.worker.core.param.PlatformReconciledFileAdoptionParam;

/** 文件记录及文件状态的数据访问协作者。 */
@Repository
@RequiredArgsConstructor
@Slf4j
public class PlatformFileRecordRepository {

    private final PlatformFileRuntimeMapper mapper;

    public Map<String, Object> loadFileRecord(String tenantId, Long fileId) {
        if (!EmptyValues.hasText(tenantId) || fileId == null) {
            return Map.of();
        }
        PlatformFileRecordView row = mapper.selectFileRecord(tenantId, fileId);
        return row == null ? Map.of() : row.toPluginValues();
    }

    public boolean existsFileRecordByStoragePath(String tenantId, String storageBucket, String storagePath) {
        if (!EmptyValues.hasText(tenantId) || !EmptyValues.hasText(storagePath)) {
            return false;
        }
        Long count = mapper.countFileRecordByStoragePath(tenantId, storageBucket, storagePath);
        return count != null && count > 0;
    }

    public Map<String, Object> loadFileRecordByStoragePath(String tenantId, String storageBucket, String storagePath) {
        if (!EmptyValues.hasText(tenantId) || !EmptyValues.hasText(storagePath)) {
            return Map.of();
        }
        PlatformFileRecordView row = mapper.selectFileRecordByStoragePath(tenantId, storageBucket, storagePath);
        return row == null ? Map.of() : row.toPluginValues();
    }

    @Transactional
    public Long createFileRecord(FileRecordParam param) {
        FileRecordIdentity identity = readFileRecordIdentity(param);
        if (identity == null) {
            return null;
        }
        FileStateMachine.assertInitialStatus(identity.fileStatus());
        int nextGenerationNo = nextGenerationNumber(identity.tenantId(), identity.fileCode());
        PlatformFileInsertParam values = buildFileInsertValues(param, identity, nextGenerationNo);
        Long reusableFileId = findReusableFileId(values);
        if (reusableFileId != null) {
            return reusableFileId;
        }
        return insertNewFileGeneration(values);
    }

    private FileRecordIdentity readFileRecordIdentity(FileRecordParam param) {
        String tenantId = param.getTenantId();
        String fileCode = param.getFileCode();
        String fileCategory = param.getFileCategory();
        String fileName = param.getFileName();
        String fileFormatType = param.getFileFormatType();
        String storageType = param.getStorageType();
        String storagePath = param.getStoragePath();
        String sourceType = param.getSourceType();
        String fileStatus = param.getFileStatus();
        boolean fileRecordHasMissingRequiredFields = !EmptyValues.hasText(tenantId)
                || !EmptyValues.hasText(fileCategory)
                || !EmptyValues.hasText(fileName)
                || !EmptyValues.hasText(fileFormatType)
                || !EmptyValues.hasText(storageType)
                || !EmptyValues.hasText(storagePath)
                || !EmptyValues.hasText(sourceType)
                || !EmptyValues.hasText(fileStatus);
        if (fileRecordHasMissingRequiredFields) {
            return null;
        }
        return new FileRecordIdentity(
                tenantId,
                fileCode,
                fileCategory,
                fileName,
                fileFormatType,
                storageType,
                storagePath,
                sourceType,
                fileStatus);
    }

    private int nextGenerationNumber(String tenantId, String fileCode) {
        int nextGenerationNo = 1;
        if (EmptyValues.hasText(fileCode)) {
            // 先锁逻辑身份，再以独立查询取得锁等待后的新快照；已有行的更新锁无法保护 MAX+1。
            mapper.lockFileGeneration(tenantId, fileCode);
            Integer maxGeneration = mapper.selectMaxFileGenerationNo(tenantId, fileCode);
            nextGenerationNo = (maxGeneration == null ? 0 : maxGeneration) + 1;
        }
        return nextGenerationNo;
    }

    private PlatformFileInsertParam buildFileInsertValues(
            FileRecordParam param, FileRecordIdentity identity, int nextGenerationNo) {
        String checksumValue = param.getChecksumValue();
        String storageBucket = param.getStorageBucket();
        String fileVersion =
                EmptyValues.hasText(param.getFileVersion()) ? param.getFileVersion() : "v" + nextGenerationNo;
        LocalDate bizDate = param.getBizDate();
        String bizType = param.getBizType();
        String originalFileName = param.getOriginalFileName();
        String fileExt = resolveFileExt(identity.fileName());
        String charset = param.getCharset();
        String mimeType = resolveMimeType(identity.fileFormatType());
        long fileSizeBytes = Math.max(param.getFileSizeBytes(), 0L);
        String checksumType = defaultText(param.getChecksumType(), "NONE");
        String sourceRef = param.getSourceRef();
        String traceId = param.getTraceId();
        String metadataJson = toJson(param.getMetadata());
        return PlatformFileInsertParam.builder()
                .tenantId(identity.tenantId())
                .fileCode(identity.fileCode())
                .bizType(bizType)
                .fileCategory(identity.fileCategory())
                .fileName(identity.fileName())
                .originalFileName(originalFileName)
                .fileExt(fileExt)
                .fileFormatType(identity.fileFormatType())
                .charset(charset)
                .mimeType(mimeType)
                .fileSizeBytes(fileSizeBytes)
                .checksumType(checksumType)
                .checksumValue(checksumValue)
                .storageType(identity.storageType())
                .storagePath(identity.storagePath())
                .storageBucket(storageBucket)
                .fileVersion(fileVersion)
                .fileGenerationNo(nextGenerationNo)
                .sourceType(identity.sourceType())
                .sourceRef(sourceRef)
                .arrivalChannelCode(param.getArrivalChannelCode())
                .fileStatus(identity.fileStatus())
                .bizDate(bizDate)
                .traceId(traceId)
                .metadataJson(metadataJson)
                .build();
    }

    private Long findReusableFileId(PlatformFileInsertParam values) {
        String tenantId = values.getTenantId();
        String storagePath = values.getStoragePath();
        String storageBucket = values.getStorageBucket();
        String checksumValue = values.getChecksumValue();
        // 无 checksum 的重试先按存储路径复用既有记录，避免唯一约束冲突后事务进入 aborted 状态。
        if (!EmptyValues.hasText(checksumValue)) {
            PlatformFileRecordView existing =
                    mapper.selectFileRecordByStoragePath(tenantId, storageBucket, storagePath);
            if (existing != null && existing.id() != null) {
                String existingChecksum = existing.checksumValue();
                if (EmptyValues.isBlank(existingChecksum)) {
                    log.info(
                            "file_record dedup pre-check hit (tenant={} storage_path={}), reuse existing"
                                    + " fileId={}",
                            tenantId,
                            storagePath,
                            existing.id());
                    return existing.id();
                }
            }
        }
        return null;
    }

    private record FileRecordIdentity(
            String tenantId,
            String fileCode,
            String fileCategory,
            String fileName,
            String fileFormatType,
            String storageType,
            String storagePath,
            String sourceType,
            String fileStatus) {}

    private Long insertNewFileGeneration(PlatformFileInsertParam values) {
        String tenantId = values.getTenantId();
        String fileCode = values.getFileCode();
        String storagePath = values.getStoragePath();
        String checksumValue = values.getChecksumValue();
        // 复用已有文件不会产生新版本，不能取消当前最新标记；只在确实要插入时更新历史版本。
        if (EmptyValues.hasText(fileCode)) {
            mapper.markHistoricalFileNotLatest(tenantId, fileCode);
        }
        try {
            mapper.insertFileRecord(values);
            return values.getId();
        } catch (DuplicateKeyException ex) {
            if (!EmptyValues.hasText(checksumValue)) {
                log.warn(
                        "file_record dedup race lost (tenant={} storage_path={}): another transaction"
                                + " inserted concurrently — current task will retry via outer mechanism",
                        tenantId,
                        storagePath);
            }
            throw ex;
        }
    }

    public void updateFileStatus(Long fileId, String fileStatus, Object metadata) {
        if (fileId == null || !EmptyValues.hasText(fileStatus)) {
            return;
        }
        String currentStatus = currentFileStatus(fileId);
        if (!EmptyValues.hasText(currentStatus)) {
            return;
        }
        FileStateMachine.assertTransition(currentStatus, fileStatus);
        String metadataJson = toJson(metadata);
        int updated = mapper.updateFileRecordStatus(fileId, currentStatus, fileStatus, metadataJson);
        if (updated > 0) {
            return;
        }
        String observedStatus = currentFileStatus(fileId);
        if (fileStatus.equals(observedStatus)) {
            return;
        }
        // 读取后状态被治理侧或另一执行者推进：拒绝迟到写入，由调用方按状态冲突处理。
        throw BizException.of(
                ResultCode.STATE_CONFLICT,
                ResultCode.STATE_CONFLICT.detailKey(),
                "file "
                        + fileId
                        + " concurrent status change: expected "
                        + currentStatus
                        + ", found "
                        + observedStatus);
    }

    public String currentFileStatus(Long fileId) {
        return fileId == null ? null : mapper.selectFileStatus(fileId);
    }

    public void updateFileMetadata(Long fileId, Object metadata) {
        if (fileId != null) {
            String metadataJson = toJson(metadata);
            mapper.updateFileRecordMetadata(fileId, metadataJson);
        }
    }

    /** 仅接管同一对象的非历史对账记录；冲突时保持原记录。 */
    public boolean adoptReconciledFileRecord(PlatformReconciledFileAdoptionParam params) {
        return mapper.adoptReconciledFileRecord(params) == 1;
    }

    private String resolveFileExt(String fileName) {
        if (!EmptyValues.hasText(fileName) || !fileName.contains(".")) {
            return null;
        }
        return fileName.substring(fileName.lastIndexOf('.') + 1);
    }

    private String resolveMimeType(String fileFormatType) {
        if (!EmptyValues.hasText(fileFormatType)) {
            return BatchFileConstants.CONTENT_TYPE_OCTET_STREAM;
        }
        FileTemplateFormat format = DictEnum.fromCode(FileTemplateFormat.class, fileFormatType);
        if (format == null) {
            return BatchFileConstants.CONTENT_TYPE_TEXT_UTF8;
        }
        return switch (format) {
            case JSON -> BatchFileConstants.CONTENT_TYPE_JSON;
            case XML -> BatchFileConstants.CONTENT_TYPE_XML;
            case EXCEL -> BatchFileConstants.CONTENT_TYPE_EXCEL;
            default -> BatchFileConstants.CONTENT_TYPE_TEXT_UTF8;
        };
    }
}
