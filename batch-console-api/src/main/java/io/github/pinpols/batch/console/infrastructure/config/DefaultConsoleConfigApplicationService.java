package io.github.pinpols.batch.console.infrastructure.config;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ConfigLifecycleStatus;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.logging.AuditLogConstants;
import io.github.pinpols.batch.common.service.SecretPayloadProtector;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.ConsoleTextSanitizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.Preconditions;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.application.config.ConfigReleaseApplyService;
import io.github.pinpols.batch.console.application.config.ConsoleConfigApplicationService;
import io.github.pinpols.batch.console.application.contract.query.ConfigChangeLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.ConfigReleaseQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.SecretVersionQueryRequest;
import io.github.pinpols.batch.console.application.contract.request.config.ConfigReleaseActionRequest;
import io.github.pinpols.batch.console.application.contract.request.config.ConfigReleaseUpsertRequest;
import io.github.pinpols.batch.console.application.contract.response.config.ConfigDependenciesResponse;
import io.github.pinpols.batch.console.application.contract.response.config.ConfigGovernanceItemResponse;
import io.github.pinpols.batch.console.application.contract.response.config.ConfigReleaseDiffResponse;
import io.github.pinpols.batch.console.application.contract.response.config.ConsoleConfigChangeLogResponse;
import io.github.pinpols.batch.console.application.contract.response.config.ConsoleConfigReleaseResponse;
import io.github.pinpols.batch.console.domain.config.application.contract.request.SecretVersionRevokeRequest;
import io.github.pinpols.batch.console.domain.config.application.contract.request.SecretVersionRotateRequest;
import io.github.pinpols.batch.console.domain.config.entity.ConfigChangeLogEntity;
import io.github.pinpols.batch.console.domain.config.entity.ConfigReleaseEntity;
import io.github.pinpols.batch.console.domain.config.mapper.ConfigChangeLogMapper;
import io.github.pinpols.batch.console.domain.config.mapper.ConfigReleaseMapper;
import io.github.pinpols.batch.console.domain.config.param.ConfigChangeLogInsertParam;
import io.github.pinpols.batch.console.domain.config.param.ConfigReleaseInsertParam;
import io.github.pinpols.batch.console.domain.config.param.ConfigReleaseStatusUpdateParam;
import io.github.pinpols.batch.console.domain.config.query.ConfigChangeLogQuery;
import io.github.pinpols.batch.console.domain.config.query.ConfigReleaseQuery;
import io.github.pinpols.batch.console.domain.observability.mapper.ConsoleDashboardQueryMapper;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.ConfigDependentView;
import io.github.pinpols.batch.console.domain.rbac.entity.SecretVersionEntity;
import io.github.pinpols.batch.console.domain.rbac.mapper.SecretVersionMapper;
import io.github.pinpols.batch.console.domain.rbac.param.SecretVersionInsertParam;
import io.github.pinpols.batch.console.domain.rbac.query.SecretVersionQuery;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.shared.view.ConsoleSecretVersionResponse;
import io.github.pinpols.batch.console.support.ConfigChangeLogBuilder;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/**
 * 配置发布单 + 密钥版本治理服务：通过本地 Mapper 维护租户作用域下的 config_release、secret_version 与 config_change_log 三张表。
 *
 * <p>ConfigRelease 状态机（{@link io.github.pinpols.batch.common.enums.ConfigLifecycleStatus}）： {@code
 * DRAFT → PENDING_APPROVAL → PUBLISHED → ROLLED_BACK}。发布只能由审批服务完成。
 *
 * <ul>
 *   <li><b>版本号自增</b>：同 {@code (tenantId, configType, configKey)} 下 {@code selectLatestVersionNo +
 *       1}， 发布新版本不覆盖旧版本——历史版本保留便于回滚比对。
 *   <li><b>版本分配</b>：同一配置键先获取 PostgreSQL 事务级 advisory lock，再计算下一版本号。
 *   <li><b>ROLLBACK 时间戳</b>：由 {@link #changeReleaseStatus} 写入 {@code rolledBackAt}。
 * </ul>
 *
 * <p>SecretVersion rotation：发布新版本前先 {@code deactivateCurrentVersion}；草稿版本不成为当前版本。
 *
 * <p>所有写操作（create / rollback / rotate）都调 {@link #logChange} 落 {@code
 * config_change_log}（operatorId / traceId / reason / 变更摘要），提供完整审计轨迹。
 *
 * <p>JSON 字段（configPayloadJson / secretPayloadJson）入库前经 {@link #validateJson}
 * 解析校验格式合法性；配置发布载荷在创建时和提交审批时都会执行类型级校验。
 */
@Service
@RequiredArgsConstructor
public class DefaultConsoleConfigApplicationService implements ConsoleConfigApplicationService {

    /**
     * config_release.config_key VARCHAR(128)（V22__create_config_release_and_secret_version.sql）。
     */
    private static final int CONFIG_KEY_MAX_LENGTH = 128;

    /**
     * config_release.config_name VARCHAR(256)（V22__create_config_release_and_secret_version.sql），
     * 与 ConfigReleaseUpsertRequest.configName 的 @Size(max = 256) 一致。
     */
    private static final int CONFIG_NAME_MAX_LENGTH = 256;

    /**
     * secret_version.secret_ref VARCHAR(128)（V22__create_config_release_and_secret_version.sql）。
     */
    private static final int SECRET_REF_MAX_LENGTH = 128;

    /**
     * secret_version.secret_name VARCHAR(256)（V22__create_config_release_and_secret_version.sql）。
     */
    private static final int SECRET_NAME_MAX_LENGTH = 256;

    /**
     * 变更/轮换/吊销原因，对应 secret_version.rotation_reason VARCHAR(512)
     * （V22__create_config_release_and_secret_version.sql），
     * 与各配置请求 reason 的 @Size(max = 512) 一致。
     */
    private static final int REASON_MAX_LENGTH = 512;

    /**
     * config_change_log.operator_id VARCHAR(64)（V22__create_config_release_and_secret_version.sql）
     * 。
     */
    private static final int OPERATOR_ID_MAX_LENGTH = 64;

    /**
     * config_change_log.trace_id VARCHAR(128)（V22__create_config_release_and_secret_version.sql）。
     */
    private static final int TRACE_ID_MAX_LENGTH = 128;

    // ── 重复使用的字段名常量 ───────────────────────────────────────────────
    private static final String KEY_EFFECTIVE_FROM_AT = "effectiveFromAt";
    private static final String KEY_EFFECTIVE_TO_AT = "effectiveToAt";
    private static final String KEY_SECRET_STATUS = "secretStatus";
    private static final String KEY_SECRET_VERSION_ID = "secretVersionId";
    private static final String EMPTY_JSON_OBJECT = "{}";
    private static final String REDACTED_SECRET_PAYLOAD = "{\"redacted\":true}";

    /** 配置发布状态机合法转换（nextStatus → 允许的当前状态集合）。 */
    private static final Map<String, Set<String>> ALLOWED_RELEASE_TRANSITIONS = Map.of(
            ConfigLifecycleStatus.ROLLED_BACK.code(),
            Set.of(ConfigLifecycleStatus.PUBLISHED.code(), ConfigLifecycleStatus.GRAY.code()));

    private final ConsoleTenantGuard tenantGuard;
    private final ConfigReleaseMapper configReleaseMapper;
    private final SecretVersionMapper secretVersionMapper;
    private final ConfigChangeLogMapper configChangeLogMapper;
    private final ConsoleDashboardQueryMapper dashboardQueryMapper;
    private final ConfigurationGovernanceCatalog governanceCatalog;
    private final ConfigReleaseApplyService configReleaseApplyService;
    private final SecretPayloadProtector secretPayloadProtector;
    private final ConsoleRequestMetadataResolver requestMetadataResolver;

    @Override
    public List<ConfigGovernanceItemResponse> configGovernanceCatalog() {
        return governanceCatalog.items();
    }

    @Override
    public List<ConsoleConfigReleaseResponse> configReleases(ConfigReleaseQueryRequest request) {
        ConfigReleaseQuery query = new ConfigReleaseQuery();
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        query.setTenantId(tenantId);
        query.setConfigType(request.getConfigType());
        query.setConfigKey(request.getConfigKey());
        query.setConfigStatus(request.getConfigStatus());
        query.setVersionNo(request.getVersionNo());
        List<ConfigReleaseEntity> releases = configReleaseMapper.selectByQuery(query);
        List<ConsoleConfigReleaseResponse> responses =
                releases.stream().map(this::toConfigReleaseResponse).toList();
        return responses;
    }

    @Override
    @Transactional
    public Long createConfigRelease(ConfigReleaseUpsertRequest request) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        String configType = configReleaseApplyService.canonicalType(request.getConfigType());
        validateJson(request.getConfigPayloadJson(), "configPayloadJson");
        configReleaseApplyService.validate(configType, request.getConfigKey(), request.getConfigPayloadJson());

        configReleaseMapper.acquireVersionLock(tenantId, configType, request.getConfigKey());

        Integer latestVersionNo =
                configReleaseMapper.selectLatestVersionNo(tenantId, configType, request.getConfigKey());
        int nextVersionNo = latestVersionNo == null ? 1 : latestVersionNo + 1;
        ConfigReleaseInsertParam releaseParameters = buildDraftRelease(tenantId, configType, nextVersionNo, request);
        configReleaseMapper.insertConfigRelease(releaseParameters);
        logDraftCreated(request, tenantId, configType, nextVersionNo);
        return Long.valueOf(nextVersionNo);
    }

    private ConfigReleaseInsertParam buildDraftRelease(
            String tenantId, String configType, int nextVersionNo, ConfigReleaseUpsertRequest request) {
        String safeConfigKey = ConsoleTextSanitizer.safeInput(request.getConfigKey(), CONFIG_KEY_MAX_LENGTH);
        String safeConfigName = ConsoleTextSanitizer.safeInput(request.getConfigName(), CONFIG_NAME_MAX_LENGTH);
        String draftStatus = ConfigLifecycleStatus.DRAFT.code();
        String configPayloadJson = request.getConfigPayloadJson();
        Instant effectiveFrom = parseInstant(request.getEffectiveFromAt(), KEY_EFFECTIVE_FROM_AT);
        Instant effectiveTo = parseInstant(request.getEffectiveToAt(), KEY_EFFECTIVE_TO_AT);
        String createdBy = currentOperator();
        String updatedBy = currentOperator();
        return ConfigReleaseInsertParam.builder()
                .tenantId(tenantId)
                .configType(configType)
                .configKey(safeConfigKey)
                .configName(safeConfigName)
                .configStatus(draftStatus)
                .versionNo(nextVersionNo)
                .grayScopeJson(null)
                .configPayloadJson(configPayloadJson)
                .effectiveFromAt(effectiveFrom)
                .effectiveToAt(effectiveTo)
                .createdBy(createdBy)
                .updatedBy(updatedBy)
                .build();
    }

    private void logDraftCreated(
            ConfigReleaseUpsertRequest request, String tenantId, String configType, int nextVersionNo) {
        String changeOperator = currentOperator();
        String changeTraceId = currentTraceId();
        String changeReason = request.getReason();
        ChangeLogContext changeContext = new ChangeLogContext(tenantId, changeOperator, changeTraceId, changeReason);
        ChangeLogTarget changeTarget = new ChangeLogTarget(configType, request.getConfigKey(), nextVersionNo);
        String safeChangeLogConfigName =
                ConsoleTextSanitizer.safeInput(request.getConfigName(), CONFIG_NAME_MAX_LENGTH);
        Map<String, Object> changeDetails =
                Map.of("configName", safeChangeLogConfigName, "configStatus", ConfigLifecycleStatus.DRAFT.code());
        ChangeLogChange change = new ChangeLogChange("CREATE", "SUCCESS", changeDetails);
        ChangeLogCommand changeLogCommand = new ChangeLogCommand(changeContext, changeTarget, change);
        logChange(changeLogCommand);
    }

    @Override
    @Transactional
    public String rollbackConfigRelease(Long releaseId, ConfigReleaseActionRequest request) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        ConfigReleaseEntity release = loadRelease(tenantId, releaseId);
        acquireReleaseLock(release);
        release = loadRelease(tenantId, releaseId);
        validateExpectedVersion(request.getExpectedVersionNo(), release);
        validateLatestVersion(tenantId, release);
        validateReleaseTransition(release.getConfigStatus(), ConfigLifecycleStatus.ROLLED_BACK.code());

        ConfigReleaseEntity previousEffectiveRelease = configReleaseMapper.selectPreviousEffective(
                tenantId, release.getConfigType(), release.getConfigKey(), release.getVersionNo());
        ConfigReleaseEntity previous =
                Preconditions.requireFound(previousEffectiveRelease, "previous effective config release not found");
        configReleaseApplyService.apply(previous, currentOperator(), "config-rollback-" + release.getId());
        return changeReleaseStatus(release, request, ConfigLifecycleStatus.ROLLED_BACK.code(), "ROLLBACK");
    }

    @Override
    public List<ConsoleSecretVersionResponse> secretVersions(SecretVersionQueryRequest request) {
        SecretVersionQuery query = new SecretVersionQuery();
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        query.setTenantId(tenantId);
        query.setSecretRef(request.getSecretRef());
        query.setSecretStatus(request.getSecretStatus());
        query.setCurrentVersion(request.getCurrentVersion());
        List<SecretVersionEntity> versions = secretVersionMapper.selectByQuery(query);
        List<ConsoleSecretVersionResponse> responses =
                versions.stream().map(this::toSecretVersionResponse).toList();
        return responses;
    }

    @Override
    @Transactional
    public Long rotateSecretVersion(SecretVersionRotateRequest request) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        String secretPayloadJson = resolveSecretPayload(request);
        validateJson(secretPayloadJson, "secretPayloadJson");
        String safeSecretRef = ConsoleTextSanitizer.safeInput(request.getSecretRef(), SECRET_REF_MAX_LENGTH);
        secretVersionMapper.acquireVersionLock(tenantId, safeSecretRef);
        Integer latestVersionNo = secretVersionMapper.selectLatestVersionNo(tenantId, safeSecretRef);
        int nextVersionNo = latestVersionNo == null ? 1 : latestVersionNo + 1;
        boolean hasRequestedSecretStatus = EmptyValues.hasText(request.getSecretStatus());
        String nextStatus;
        if (hasRequestedSecretStatus) {
            String requestedSecretStatus = request.getSecretStatus();
            String trimmedSecretStatus = requestedSecretStatus.trim();
            nextStatus = trimmedSecretStatus.toUpperCase();
        } else {
            nextStatus = ConfigLifecycleStatus.PUBLISHED.code();
        }
        if (!Set.of(
                        ConfigLifecycleStatus.DRAFT.code(),
                        ConfigLifecycleStatus.PUBLISHED.code(),
                        ConfigLifecycleStatus.GRAY.code())
                .contains(nextStatus)) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey(), KEY_SECRET_STATUS);
        }
        boolean currentVersion = !ConfigLifecycleStatus.DRAFT.code().equals(nextStatus);
        if (currentVersion) {
            secretVersionMapper.deactivateCurrentVersion(tenantId, safeSecretRef);
        }
        String protectedPayload;
        try {
            protectedPayload = secretPayloadProtector.protect(secretPayloadJson);
        } catch (IllegalArgumentException exception) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey(), exception.getMessage());
        }
        SecretRotation rotation = new SecretRotation(
                tenantId, safeSecretRef, nextVersionNo, nextStatus, currentVersion, protectedPayload);
        SecretVersionInsertParam secretVersionParameters = buildRotatedSecret(request, rotation);
        secretVersionMapper.insertSecretVersion(secretVersionParameters);
        logSecretRotation(request, tenantId, safeSecretRef, nextVersionNo, nextStatus);
        return Long.valueOf(nextVersionNo);
    }

    private record SecretRotation(
            String tenantId,
            String safeSecretRef,
            int nextVersionNo,
            String nextStatus,
            boolean currentVersion,
            String protectedPayload) {}

    private SecretVersionInsertParam buildRotatedSecret(SecretVersionRotateRequest request, SecretRotation rotation) {
        String safeSecretName = ConsoleTextSanitizer.safeInput(request.getSecretName(), SECRET_NAME_MAX_LENGTH);
        Instant rotationWindowStart = parseInstant(request.getRotationWindowStartAt(), "rotationWindowStartAt");
        Instant rotationWindowEnd = parseInstant(request.getRotationWindowEndAt(), "rotationWindowEndAt");
        Instant effectiveFrom = parseInstant(request.getEffectiveFromAt(), KEY_EFFECTIVE_FROM_AT);
        Instant effectiveTo = parseInstant(request.getEffectiveToAt(), KEY_EFFECTIVE_TO_AT);
        String safeRotationReason = ConsoleTextSanitizer.safeInput(request.getReason(), REASON_MAX_LENGTH);
        String createdBy = currentOperator();
        String updatedBy = currentOperator();
        return SecretVersionInsertParam.builder()
                .tenantId(rotation.tenantId())
                .secretRef(rotation.safeSecretRef())
                .secretName(safeSecretName)
                .versionNo(rotation.nextVersionNo())
                .secretStatus(rotation.nextStatus())
                .currentVersion(rotation.currentVersion())
                .rotationWindowStartAt(rotationWindowStart)
                .rotationWindowEndAt(rotationWindowEnd)
                .effectiveFromAt(effectiveFrom)
                .effectiveToAt(effectiveTo)
                .secretPayloadJson(rotation.protectedPayload())
                .rotationReason(safeRotationReason)
                .createdBy(createdBy)
                .updatedBy(updatedBy)
                .build();
    }

    private void logSecretRotation(
            SecretVersionRotateRequest request,
            String tenantId,
            String safeSecretRef,
            int nextVersionNo,
            String nextStatus) {
        String changeOperator = currentOperator();
        String changeTraceId = currentTraceId();
        String changeReason = request.getReason();
        ChangeLogContext changeContext = new ChangeLogContext(tenantId, changeOperator, changeTraceId, changeReason);
        ChangeLogTarget changeTarget = new ChangeLogTarget("SECRET", safeSecretRef, nextVersionNo);
        String safeChangeLogSecretName =
                ConsoleTextSanitizer.safeInput(request.getSecretName(), SECRET_NAME_MAX_LENGTH);
        Map<String, Object> changeDetails =
                Map.of("secretName", safeChangeLogSecretName, KEY_SECRET_STATUS, nextStatus);
        ChangeLogChange change = new ChangeLogChange("ROTATE", "SUCCESS", changeDetails);
        ChangeLogCommand changeLogCommand = new ChangeLogCommand(changeContext, changeTarget, change);
        logChange(changeLogCommand);
    }

    @Override
    @Transactional
    public void revokeSecretVersion(Long secretVersionId, SecretVersionRevokeRequest request) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());

        SecretVersionEntity selectedVersion = secretVersionMapper.selectById(tenantId, secretVersionId);
        SecretVersionEntity version =
                Preconditions.requireFound(selectedVersion, "secret version not found: " + secretVersionId);
        if (ConfigLifecycleStatus.DRAFT.code().equals(version.getSecretStatus())) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
        if (version.getRevokedAt() != null) {
            return;
        }
        String operator = currentOperator();
        String reason = ConsoleTextSanitizer.safeInput(request.getReason(), REASON_MAX_LENGTH);
        int updated = secretVersionMapper.revokeSecretVersion(tenantId, secretVersionId, operator, reason);
        if (updated == 0) {
            return;
        }
        String traceId = currentTraceId();
        ChangeLogContext changeContext = new ChangeLogContext(tenantId, operator, traceId, reason);
        ChangeLogTarget changeTarget = new ChangeLogTarget("SECRET", version.getSecretRef(), version.getVersionNo());
        Map<String, Object> changeDetails = Map.of(KEY_SECRET_VERSION_ID, secretVersionId);
        ChangeLogChange change = new ChangeLogChange("REVOKE", "SUCCESS", changeDetails);
        ChangeLogCommand changeCommand = new ChangeLogCommand(changeContext, changeTarget, change);
        logChange(changeCommand);
    }

    @Override
    public List<ConsoleConfigChangeLogResponse> configChangeLogs(ConfigChangeLogQueryRequest request) {
        ConfigChangeLogQuery query = new ConfigChangeLogQuery();
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        query.setTenantId(tenantId);
        query.setConfigType(request.getConfigType());
        query.setConfigKey(request.getConfigKey());
        query.setChangeAction(request.getChangeAction());
        List<ConfigChangeLogEntity> changeLogs = configChangeLogMapper.selectByQuery(query);
        List<ConsoleConfigChangeLogResponse> responses =
                changeLogs.stream().map(this::toConfigChangeLogResponse).toList();
        return responses;
    }

    private String changeReleaseStatus(
            ConfigReleaseEntity release, ConfigReleaseActionRequest request, String nextStatus, String changeAction) {
        String tenantId = release.getTenantId();
        ConfigReleaseStatusUpdateParam params = ConfigReleaseStatusUpdateParam.builder()
                .tenantId(tenantId)
                .releaseId(release.getId())
                .nextStatus(nextStatus)
                .expectedStatus(release.getConfigStatus())
                .expectedVersionNo(release.getVersionNo())
                .publishedAt(
                        ConfigLifecycleStatus.PUBLISHED.code().equals(nextStatus)
                                ? BatchDateTimeSupport.utcNow()
                                : null)
                .rolledBackAt(
                        ConfigLifecycleStatus.ROLLED_BACK.code().equals(nextStatus)
                                ? BatchDateTimeSupport.utcNow()
                                : null)
                .updatedBy(currentOperator())
                .build();
        int updated = configReleaseMapper.updateConfigReleaseStatus(params);
        if (updated != 1) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.config.release_concurrent_change");
        }
        String operator = currentOperator();
        String traceId = currentTraceId();
        String reason = request.getReason();
        ChangeLogContext changeContext = new ChangeLogContext(tenantId, operator, traceId, reason);
        String configType = release.getConfigType();
        String configKey = release.getConfigKey();
        Integer versionNo = release.getVersionNo();
        ChangeLogTarget changeTarget = new ChangeLogTarget(configType, configKey, versionNo);
        Map<String, Object> changeDetails = Map.of("nextStatus", nextStatus);
        ChangeLogChange change = new ChangeLogChange(changeAction, "SUCCESS", changeDetails);
        ChangeLogCommand changeLogCommand = new ChangeLogCommand(changeContext, changeTarget, change);
        logChange(changeLogCommand);
        return nextStatus;
    }

    /** 校验配置发布状态转换合法性，非法转换抛 STATE_CONFLICT(409),避免绕过审批门禁/复活已回滚/重复发布。 */
    private void validateReleaseTransition(String current, String next) {
        if (!ALLOWED_RELEASE_TRANSITIONS.getOrDefault(next, Set.of()).contains(current)) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.config.release_transition_illegal", current, next);
        }
    }

    private void validateExpectedVersion(Integer expectedVersionNo, ConfigReleaseEntity release) {
        if (expectedVersionNo != null && !Objects.equals(expectedVersionNo, release.getVersionNo())) {
            throw BizException.of(
                    ResultCode.STATE_CONFLICT,
                    "error.config.release_version_stale",
                    expectedVersionNo,
                    release.getVersionNo());
        }
    }

    private void validateLatestVersion(String tenantId, ConfigReleaseEntity release) {
        Integer latestVersionNo =
                configReleaseMapper.selectLatestVersionNo(tenantId, release.getConfigType(), release.getConfigKey());
        if (latestVersionNo != null && !Objects.equals(latestVersionNo, release.getVersionNo())) {
            throw BizException.of(
                    ResultCode.STATE_CONFLICT,
                    "error.config.release_not_latest",
                    release.getVersionNo(),
                    latestVersionNo);
        }
    }

    private ConfigReleaseEntity loadRelease(String tenantId, Long releaseId) {

        ConfigReleaseEntity release = configReleaseMapper.selectById(tenantId, releaseId);
        return Preconditions.requireFound(release, "config release not found");
    }

    private void acquireReleaseLock(ConfigReleaseEntity release) {
        String tenantId = release.getTenantId();
        String configType = release.getConfigType();
        String canonicalConfigType = configReleaseApplyService.canonicalType(configType);
        String configKey = release.getConfigKey();

        configReleaseMapper.acquireVersionLock(tenantId, canonicalConfigType, configKey);
    }

    private void logChange(ChangeLogCommand command) {
        ConfigChangeLogBuilder builder = ConfigChangeLogBuilder.create(
                        command.context().tenantId(),
                        command.context().operatorId(),
                        command.context().traceId())
                .forType(command.target().configType())
                .withKey(command.target().configKey())
                .versionNo(command.target().versionNo())
                .action(command.change().action())
                .result(command.change().result())
                .operatorType(AuditLogConstants.OPERATOR_TYPE_API);
        String safeReason = ConsoleTextSanitizer.safeInput(command.context().reason(), REASON_MAX_LENGTH);
        Object changeDetails = command.change().detail();
        Map<String, Object> summaryDetails = detailOf(safeReason, changeDetails);
        String summaryJson = JsonUtils.toJson(summaryDetails);
        ConfigChangeLogInsertParam changeLog = builder.summary(summaryJson).build();
        configChangeLogMapper.insertConfigChangeLog(changeLog);
    }

    private void validateJson(String value, String fieldName) {
        if (!EmptyValues.hasText(value)) {
            return;
        }
        Object parsedJson = safeParseJson(value);
        if (parsedJson == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.field.must_be_valid_json", fieldName);
        }
    }

    /**
     * 容错解析 JSON:畸形 / 字面量 "null" / 空白 一律返回 null,不抛异常。
     *
     * <p>调用方按需翻译为 BizException(入参写路径)或当 null 处理(diff 读路径,容忍历史坏数据)。 旧实现直接调用 {@code JsonUtils.fromJson}
     * 在畸形 JSON 时抛 {@link IllegalArgumentException}, 穿透 ControllerAdvice 变 500;统一收敛在此。
     */
    private static Object safeParseJson(String value) {
        if (!EmptyValues.hasText(value)) {
            return null;
        }
        try {
            return JsonUtils.fromJson(value, Object.class);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Instant parseInstant(String value, String fieldName) {
        if (!EmptyValues.hasText(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException exception) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.field.iso_datetime_required", fieldName);
        }
    }

    private Map<String, Object> detailOf(String reason, Object detail) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("reason", reason);
        values.put("detail", detail);
        return values;
    }

    private String currentOperator() {
        ConsoleRequestMetadata metadata = requestMetadataResolver.current();
        String operatorId = EmptyValues.hasText(metadata.operatorId()) ? metadata.operatorId() : "system";
        return ConsoleTextSanitizer.safeInput(operatorId, OPERATOR_ID_MAX_LENGTH);
    }

    private String currentTraceId() {
        ConsoleRequestMetadata metadata = requestMetadataResolver.current();
        String traceId = metadata.traceId();
        return ConsoleTextSanitizer.safeInput(traceId, TRACE_ID_MAX_LENGTH);
    }

    private String resolveSecretPayload(SecretVersionRotateRequest request) {
        if (EmptyValues.hasText(request.getSecretPayloadJson())) {
            return request.getSecretPayloadJson();
        }
        if (request.getSecretPayload() != null) {
            Object secretPayload = request.getSecretPayload();
            return JsonUtils.toJson(secretPayload);
        }
        throw BizException.of(
                ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey(), "secretPayloadJson");
    }

    private record ChangeLogContext(String tenantId, String operatorId, String traceId, String reason) {}

    private record ChangeLogCommand(ChangeLogContext context, ChangeLogTarget target, ChangeLogChange change) {}

    private record ChangeLogTarget(String configType, String configKey, Integer versionNo) {}

    private record ChangeLogChange(String action, String result, Object detail) {}

    @Override
    public ConsoleConfigReleaseResponse configReleaseDetail(String tenantId, Long releaseId) {
        String resolved = tenantGuard.resolveTenant(tenantId);

        ConfigReleaseEntity release = configReleaseMapper.selectById(resolved, releaseId);
        ConfigReleaseEntity entity = Preconditions.requireFound(release, "config release not found: " + releaseId);
        return toConfigReleaseResponse(entity);
    }

    @Override
    public ConsoleSecretVersionResponse secretVersionDetail(String tenantId, Long secretVersionId) {
        String resolved = tenantGuard.resolveTenant(tenantId);

        SecretVersionEntity secretVersion = secretVersionMapper.selectById(resolved, secretVersionId);
        SecretVersionEntity entity =
                Preconditions.requireFound(secretVersion, "secret version not found: " + secretVersionId);
        return toSecretVersionResponse(entity);
    }

    private ConsoleConfigReleaseResponse toConfigReleaseResponse(ConfigReleaseEntity entity) {
        Long id = entity.getId();
        String tenantId = ConsoleTextSanitizer.safeDisplay(entity.getTenantId());
        String configType = ConsoleTextSanitizer.safeDisplay(entity.getConfigType());
        String configKey = ConsoleTextSanitizer.safeDisplay(entity.getConfigKey());
        String configName = ConsoleTextSanitizer.safeDisplay(entity.getConfigName());
        String configStatus = ConsoleTextSanitizer.safeDisplay(entity.getConfigStatus());
        Integer versionNo = entity.getVersionNo();
        String confirmationStatus = applyConfirmationStatus(entity.getConfigStatus());
        String grayScope = jsonResponse(entity.getGrayScope());
        String configPayload = jsonResponse(entity.getConfigPayload());
        Instant effectiveFromAt = entity.getEffectiveFromAt();
        Instant effectiveToAt = entity.getEffectiveToAt();
        Instant publishedAt = entity.getPublishedAt();
        Instant rolledBackAt = entity.getRolledBackAt();
        String createdBy = ConsoleTextSanitizer.safeDisplay(entity.getCreatedBy());
        String updatedBy = ConsoleTextSanitizer.safeDisplay(entity.getUpdatedBy());
        Instant createdAt = entity.getCreatedAt();
        Instant updatedAt = entity.getUpdatedAt();
        return ConsoleConfigReleaseResponse.builder()
                .id(id)
                .tenantId(tenantId)
                .configType(configType)
                .configKey(configKey)
                .configName(configName)
                .configStatus(configStatus)
                .versionNo(versionNo)
                .configSource("DYNAMIC_DB")
                .activationMode("IMMEDIATE_AFTER_CONFIRMATION")
                .restartRequired(false)
                .applyConfirmationStatus(confirmationStatus)
                .grayScopeJson(grayScope)
                .configPayloadJson(configPayload)
                .effectiveFromAt(effectiveFromAt)
                .effectiveToAt(effectiveToAt)
                .publishedAt(publishedAt)
                .rolledBackAt(rolledBackAt)
                .createdBy(createdBy)
                .updatedBy(updatedBy)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .build();
    }

    private String applyConfirmationStatus(String configStatus) {
        if (ConfigLifecycleStatus.PUBLISHED.code().equals(configStatus)
                || ConfigLifecycleStatus.GRAY.code().equals(configStatus)) {
            return "CONFIRMATION_REQUIRED";
        }
        if (ConfigLifecycleStatus.ROLLED_BACK.code().equals(configStatus)) {
            return "ROLLED_BACK";
        }
        return "NOT_RELEASED";
    }

    /** JSON 字符串由 Jackson 负责传输转义；HTML 转义会把引号改成实体并破坏客户端解析。 */
    private static String jsonResponse(String value) {
        return EmptyValues.hasText(value) ? value : EMPTY_JSON_OBJECT;
    }

    private ConsoleSecretVersionResponse toSecretVersionResponse(SecretVersionEntity entity) {
        Long id = entity.getId();
        String tenantId = ConsoleTextSanitizer.safeDisplay(entity.getTenantId());
        String secretRef = ConsoleTextSanitizer.safeDisplay(entity.getSecretRef());
        String secretName = ConsoleTextSanitizer.safeDisplay(entity.getSecretName());
        Integer versionNo = entity.getVersionNo();
        String secretStatus = ConsoleTextSanitizer.safeDisplay(entity.getSecretStatus());
        Boolean currentVersion = entity.getCurrentVersion();
        Instant rotationWindowStartAt = entity.getRotationWindowStartAt();
        Instant rotationWindowEndAt = entity.getRotationWindowEndAt();
        Instant effectiveFromAt = entity.getEffectiveFromAt();
        Instant effectiveToAt = entity.getEffectiveToAt();
        String rotationReason = ConsoleTextSanitizer.safeDisplay(entity.getRotationReason());
        Instant revokedAt = entity.getRevokedAt();
        String revokedBy = ConsoleTextSanitizer.safeDisplay(entity.getRevokedBy());
        String revokeReason = ConsoleTextSanitizer.safeDisplay(entity.getRevokeReason());
        String createdBy = ConsoleTextSanitizer.safeDisplay(entity.getCreatedBy());
        String updatedBy = ConsoleTextSanitizer.safeDisplay(entity.getUpdatedBy());
        Instant createdAt = entity.getCreatedAt();
        Instant updatedAt = entity.getUpdatedAt();
        return ConsoleSecretVersionResponse.builder()
                .id(id)
                .tenantId(tenantId)
                .secretRef(secretRef)
                .secretName(secretName)
                .versionNo(versionNo)
                .secretStatus(secretStatus)
                .currentVersion(currentVersion)
                .rotationWindowStartAt(rotationWindowStartAt)
                .rotationWindowEndAt(rotationWindowEndAt)
                .effectiveFromAt(effectiveFromAt)
                .effectiveToAt(effectiveToAt)
                .secretPayloadJson(REDACTED_SECRET_PAYLOAD)
                .rotationReason(rotationReason)
                .revokedAt(revokedAt)
                .revokedBy(revokedBy)
                .revokeReason(revokeReason)
                .createdBy(createdBy)
                .updatedBy(updatedBy)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .build();
    }

    @Override
    public ConfigDependenciesResponse configDependencies(String tenantId, String configType, String configCode) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        Map<String, DependencyQuery> dependencyQueryByType = dependencyQueries();
        String canonicalType = canonicalDependencyType(configType);
        DependencyQuery dependencyQuery = dependencyQueryByType.get(canonicalType);
        List<ConfigDependentView> dependentJobs =
                dependencyQuery == null ? List.of() : dependencyQuery.find(resolved, configCode);
        List<ConfigDependenciesResponse.DependentJobResponse> dependentJobResponses = dependentJobs.stream()
                .map(job -> {
                    Long jobId = job.id();
                    String jobCode = job.code();
                    String jobName = job.name() == null ? "" : job.name();
                    return new ConfigDependenciesResponse.DependentJobResponse(jobId, jobCode, jobName);
                })
                .toList();
        return new ConfigDependenciesResponse(configType, configCode, dependentJobResponses, dependentJobs.size());
    }

    private Map<String, DependencyQuery> dependencyQueries() {
        return Map.of(
                "RESOURCE_QUEUE",
                dashboardQueryMapper::jobsByQueueCode,
                "BUSINESS_CALENDAR",
                dashboardQueryMapper::jobsByCalendarCode,
                "BATCH_WINDOW",
                dashboardQueryMapper::jobsByWindowCode,
                "WORKER_GROUP",
                dashboardQueryMapper::jobsByWorkerGroup);
    }

    private String canonicalDependencyType(String raw) {
        if (!EmptyValues.hasText(raw)) {
            return "";
        }
        String trimmedRaw = raw.trim();
        String normalized = trimmedRaw.toUpperCase(Locale.ROOT);
        return Map.of("QUEUE", "RESOURCE_QUEUE", "CALENDAR", "BUSINESS_CALENDAR", "WINDOW", "BATCH_WINDOW")
                .getOrDefault(normalized, normalized);
    }

    @FunctionalInterface
    private interface DependencyQuery {
        List<ConfigDependentView> find(String tenantId, String configCode);
    }

    @Override
    public ConfigReleaseDiffResponse diffConfigReleases(String tenantId, Long releaseIdA, Long releaseIdB) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        ConfigReleaseEntity a = loadRelease(resolved, releaseIdA);
        ConfigReleaseEntity b = loadRelease(resolved, releaseIdB);
        // JSON payload diff:容忍历史坏 JSON,坏数据按 null 比较(否则穿透 500)。
        Object payloadA = safeParseJson(a.getConfigPayload());
        Object payloadB = safeParseJson(b.getConfigPayload());
        boolean payloadChanged = !Objects.equals(payloadA, payloadB);
        // 灰度范围差异
        Object grayA = safeParseJson(a.getGrayScope());
        Object grayB = safeParseJson(b.getGrayScope());
        boolean grayChanged = !Objects.equals(grayA, grayB);
        ConsoleConfigReleaseResponse releaseA = toConfigReleaseResponse(a);
        ConsoleConfigReleaseResponse releaseB = toConfigReleaseResponse(b);
        boolean statusChanged = !Objects.equals(a.getConfigStatus(), b.getConfigStatus());
        return new ConfigReleaseDiffResponse(
                releaseA,
                releaseB,
                payloadChanged,
                payloadChanged ? payloadA : null,
                payloadChanged ? payloadB : null,
                grayChanged,
                statusChanged);
    }

    private ConsoleConfigChangeLogResponse toConfigChangeLogResponse(ConfigChangeLogEntity entity) {
        Long changeLogId = entity.getId();
        String tenantId = ConsoleTextSanitizer.safeDisplay(entity.getTenantId());
        String configType = ConsoleTextSanitizer.safeDisplay(entity.getConfigType());
        String configKey = ConsoleTextSanitizer.safeDisplay(entity.getConfigKey());
        Integer versionNo = entity.getVersionNo();
        String changeAction = ConsoleTextSanitizer.safeDisplay(entity.getChangeAction());
        String changeResult = ConsoleTextSanitizer.safeDisplay(entity.getChangeResult());
        String operatorType = ConsoleTextSanitizer.safeDisplay(entity.getOperatorType());
        String operatorId = ConsoleTextSanitizer.safeDisplay(entity.getOperatorId());
        String traceId = ConsoleTextSanitizer.safeDisplay(entity.getTraceId());
        String rawChangeSummary = entity.getChangeSummary();
        String maskedChangeSummary = SecretMasking.maskSensitiveJson(rawChangeSummary);
        String safeChangeSummary = ConsoleTextSanitizer.safeDisplay(maskedChangeSummary);
        Instant createdAt = entity.getCreatedAt();
        return ConsoleConfigChangeLogResponse.builder()
                .id(changeLogId)
                .tenantId(tenantId)
                .configType(configType)
                .configKey(configKey)
                .versionNo(versionNo)
                .changeAction(changeAction)
                .changeResult(changeResult)
                .operatorType(operatorType)
                .operatorId(operatorId)
                .traceId(traceId)
                .changeSummaryJson(safeChangeSummary)
                .createdAt(createdAt)
                .build();
    }
}
