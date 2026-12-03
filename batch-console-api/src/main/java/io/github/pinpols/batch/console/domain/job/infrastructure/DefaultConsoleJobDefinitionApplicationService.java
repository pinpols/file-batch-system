package io.github.pinpols.batch.console.domain.job.infrastructure;

import java.time.LocalTime;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.CodeNormalizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Nullables;
import io.github.pinpols.batch.common.utils.Preconditions;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.application.config.ConsoleConfigCacheInvalidationService;
import io.github.pinpols.batch.console.config.JobMonitoringDefaultsProperties;
import io.github.pinpols.batch.console.domain.job.application.ConsoleJobDefinitionApplicationService;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionCopyRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionCreateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionUpdateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobDefinitionResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDependencyRuleResponse;
import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionEntity;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.job.param.JobDefinitionMaintenanceUpdateParam;
import io.github.pinpols.batch.console.domain.job.param.JobMonitoringPolicyUpsertParam;
import io.github.pinpols.batch.console.domain.job.support.BuiltinTaskTypeGuard;
import io.github.pinpols.batch.console.domain.job.support.JobResourceAssignmentGuard;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;
import io.github.pinpols.batch.console.infrastructure.workflow.DefaultSingleJobWorkflowProvisioner;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.schedule.ScheduleTriggerModes;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/**
 * Job 定义的 CRUD + 批量启停 + 克隆入口。
 *
 * <p><b>关键缓存一致性约束</b>：orchestrator 在 launch 热路径上走 Redis 缓存读 job_definition （见 {@code
 * OrchestratorConfigCacheService}），本类的每一个写操作都必须在提交后立即调 {@link
 * ConsoleConfigCacheInvalidationService#evictJobDefinition} 让缓存失效，否则下次 launch 会命中旧配置。
 *
 * <ul>
 *   <li><b>单条写</b>（create / update / toggle / copy / copyWithOverrides）：按 {@code (tenant, jobCode)}
 *       精准 evict。
 *   <li><b>批量写</b>（{@link #batchToggle}）：走 {@link
 *       ConsoleConfigCacheInvalidationService#evictAllJobDefinitions} 清整租户缓存——因为 mapper 返回 rows
 *       但不告知具体哪些 jobCode 被影响，全清比漏清安全。
 * </ul>
 *
 * <p>唯一键冲突（create / copy 时同 jobCode 已存在）一律 {@code CONFLICT} 而非覆盖，强制调用方显式选择 update 或换码。{@link
 * #copyWithOverrides} 是"copy + 部分字段覆盖"的原子合成——copy 后立刻 update，但 {@code shardStrategy}
 * 被强制沿用源（不可覆盖），避免克隆出语义漂移的分片策略。
 */
@Service
@RequiredArgsConstructor
public class DefaultConsoleJobDefinitionApplicationService implements ConsoleJobDefinitionApplicationService {

    /** 单个作业可声明的上游依赖数上限；TenantJobDefinitionApplySupport 导入路径使用同一上限。 */
    private static final int MAX_UPSTREAM_DEPENDENCIES = 32;

    private static final String INVALID_ARGUMENT_KEY = "error.common.invalid_argument";

    private final JobDefinitionMapper jobDefinitionMapper;
    private final JobDependencyRuleWriter dependencyRuleWriter;
    private final TenantIdResolver tenantGuard;
    private final ConsoleRequestMetadataResolver requestMetadataResolver;
    private final ConsoleConfigCacheInvalidationService cacheInvalidationService;
    private final JobMonitoringDefaultsProperties monitoringDefaults;
    private final BuiltinTaskTypeGuard builtinTaskTypeGuard;
    private final JobResourceAssignmentGuard resourceAssignmentGuard;
    private final DefaultSingleJobWorkflowProvisioner singleJobWorkflowProvisioner;

    @Override
    @Transactional(readOnly = true)
    public ConsoleJobDefinitionResponse detail(Long id, String tenantId) {
        String resolvedTenant = tenantGuard.resolveTenant(tenantId);
        JobDefinitionView selectedEntity = jobDefinitionMapper.selectById(resolvedTenant, id);
        JobDefinitionView entity = Preconditions.requireFound(selectedEntity, "job definition not found");
        return toResponse(entity);
    }

    @Override
    @Transactional
    public ConsoleJobDefinitionResponse create(JobDefinitionCreateRequest request) {
        resourceAssignmentGuard.assertCreateAllowed(request.getQueueCode(), request.getWorkerGroup());
        // ADR-035 §使用边界:builtin SPI 4 件套(shell/sql/stored_proc/http)只许平台 ADMIN 引用,
        // 租户走 SDK 自托管。controller 类级 @PreAuthorize ROLE_ADMIN 已是第一道,本守门 defense in depth。
        builtinTaskTypeGuard.assertAllowed(request.getJobType());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        List<JobDependencyRuleRequest> dependencyRules = resolveCreateDependencyRules(request);
        List<String> dependencyCodes = dependencyRules.stream()
                .map(JobDependencyRuleRequest::upstreamJobCode)
                .toList();
        validateDependencies(tenantId, request.getJobCode(), dependencyCodes);
        LocalTime validationCompletionDeadlineLocalTime = Boolean.FALSE.equals(request.getCompletionDeadlineEnabled())
                ? null
                : request.getCompletionDeadlineLocalTime();
        Integer validationDependencyWindowSeconds = request.getDependencyCompletionWindowSeconds();
        validateMonitoringCompletionMode(validationCompletionDeadlineLocalTime, validationDependencyWindowSeconds);
        JobDefinitionView existing = jobDefinitionMapper.selectByUniqueKey(tenantId, request.getJobCode());
        if (existing != null) {
            throw BizException.of(
                    ResultCode.CONFLICT,
                    ResultCode.CONFLICT.detailKey(),
                    "job code already exists: " + request.getJobCode());
        }
        JobCreation creation = prepareJobCreation(request, tenantId, dependencyCodes);
        JobDefinitionEntity entity = creation.definition();
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        String operator = requestMetadata.operatorId();
        entity.setCreatedBy(operator);
        entity.setUpdatedBy(operator);
        jobDefinitionMapper.insert(entity);
        dependencyRuleWriter.replace(tenantId, entity.getJobCode(), dependencyRules);
        cacheInvalidationService.evictJobDefinition(tenantId, entity.getJobCode());
        singleJobWorkflowProvisioner.provision(entity);
        JobMonitoringPolicyUpsertParam monitoringPolicy = createMonitoringPolicy(request, creation, tenantId, operator);
        saveMonitoringPolicy(tenantId, monitoringPolicy);
        JobDefinitionView createdDefinition = jobDefinitionMapper.selectById(tenantId, entity.getId());
        return toResponse(createdDefinition);
    }

    private JobCreation prepareJobCreation(
            JobDefinitionCreateRequest request, String tenantId, List<String> dependencyCodes) {
        JobDefinitionEntity entity = new JobDefinitionEntity();
        entity.setTenantId(tenantId);
        entity.setJobCode(request.getJobCode());
        String entityDependencyCode = EmptyValues.isEmpty(dependencyCodes) ? null : dependencyCodes.get(0);
        entity.setDependsOnJobCode(entityDependencyCode);
        applyCreateExecutionSettings(entity, request);
        int softRuntimeSeconds = resolveSoftRuntimeSeconds(request.getSoftRuntimeSeconds(), monitoringDefaults);
        String startGraceScheduleType = request.getScheduleType();
        String startGraceDependencyCode = EmptyValues.isEmpty(dependencyCodes) ? null : dependencyCodes.get(0);
        Integer requestedStartGraceSeconds = request.getStartGraceSeconds();
        Integer startGraceSeconds = resolveStartGraceSeconds(
                startGraceScheduleType, startGraceDependencyCode, requestedStartGraceSeconds, monitoringDefaults);
        LocalTime completionDeadlineLocalTime = Boolean.FALSE.equals(request.getCompletionDeadlineEnabled())
                ? null
                : request.getCompletionDeadlineLocalTime();
        int completionDeadlineDayOffset =
                completionDeadlineLocalTime == null ? 0 : valueOrZero(request.getCompletionDeadlineDayOffset());
        entity.setExecutionHandler(request.getExecutionHandler());
        entity.setParamSchema(request.getParamSchema());
        String defaultParams = resolveDefaultParams(request.getDefaultParams(), null);
        entity.setDefaultParams(defaultParams);
        entity.setPriority(request.getPriority() == null ? 5 : request.getPriority());
        entity.setEnabled(request.getEnabled() != null && request.getEnabled());
        entity.setDescription(request.getDescription());
        return new JobCreation(
                entity,
                softRuntimeSeconds,
                startGraceSeconds,
                completionDeadlineLocalTime,
                completionDeadlineDayOffset);
    }

    private JobMonitoringPolicyUpsertParam createMonitoringPolicy(
            JobDefinitionCreateRequest request, JobCreation creation, String tenantId, String operator) {
        JobDefinitionEntity entity = creation.definition();
        JobMonitoringPolicyUpsertParam monitoringPolicy = JobMonitoringPolicyUpsertParam.builder()
                .tenantId(tenantId)
                .jobDefinitionId(entity.getId())
                .softRuntimeSeconds(creation.softRuntimeSeconds())
                .softRuntimeSeverity(severityOrWarn(request.getSoftRuntimeSeverity()))
                .startGraceSeconds(valueOrZero(creation.startGraceSeconds()))
                .startGraceSeverity(severityOrWarn(request.getStartGraceSeverity()))
                .completionDeadlineLocalTime(creation.completionDeadlineLocalTime())
                .completionDeadlineDayOffset(creation.completionDeadlineDayOffset())
                .dependencyCompletionWindowSeconds(valueOrZero(request.getDependencyCompletionWindowSeconds()))
                .completionDeadlineSeverity(severityOrWarn(request.getCompletionDeadlineSeverity()))
                .updatedBy(operator)
                .build();
        return monitoringPolicy;
    }

    private record JobCreation(
            JobDefinitionEntity definition,
            int softRuntimeSeconds,
            Integer startGraceSeconds,
            LocalTime completionDeadlineLocalTime,
            int completionDeadlineDayOffset) {}

    @Override
    @Transactional
    public ConsoleJobDefinitionResponse update(Long id, JobDefinitionUpdateRequest request) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        JobDefinitionView selectedExisting = jobDefinitionMapper.selectById(tenantId, id);
        JobDefinitionView existing = Preconditions.requireFound(selectedExisting, "job definition not found");
        assertWorkflowOwnedScheduleUnchanged(request, existing);
        resourceAssignmentGuard.assertUpdateAllowed(
                request.getQueueCode(), request.getWorkerGroup(), existing.getQueueCode(), existing.getWorkerGroup());
        List<JobDependencyRuleRequest> dependencyRules = resolveUpdateDependencyRules(request, existing);
        List<String> dependencyCodes = dependencyRules.stream()
                .map(JobDependencyRuleRequest::upstreamJobCode)
                .toList();
        validateDependencies(tenantId, existing.getJobCode(), dependencyCodes);
        String dependsOnJobCode = EmptyValues.isEmpty(dependencyCodes) ? null : dependencyCodes.get(0);
        LocalTime completionDeadlineLocalTime = resolveCompletionDeadlineLocalTime(request, existing);
        boolean enabledCompletionDeadlineIsMissing =
                Boolean.TRUE.equals(request.getCompletionDeadlineEnabled()) && completionDeadlineLocalTime == null;
        if (enabledCompletionDeadlineIsMissing) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, INVALID_ARGUMENT_KEY);
        }

        boolean useExistingDependencyCompletionWindow = request.getDependencyCompletionWindowSeconds() == null;
        Integer effectiveDependencyCompletionWindowSeconds = useExistingDependencyCompletionWindow
                ? existing.getDependencyCompletionWindowSeconds()
                : request.getDependencyCompletionWindowSeconds();
        validateMonitoringCompletionMode(completionDeadlineLocalTime, effectiveDependencyCompletionWindowSeconds);
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        String operator = requestMetadata.operatorId();
        JobDefinitionMaintenanceUpdateParam param =
                maintenanceParam(tenantId, request, existing, dependsOnJobCode, completionDeadlineLocalTime, operator);
        jobDefinitionMapper.updateJobDefinitionMaintenance(param);
        dependencyRuleWriter.replace(tenantId, existing.getJobCode(), dependencyRules);
        cacheInvalidationService.evictJobDefinition(tenantId, existing.getJobCode());
        JobMonitoringPolicyUpsertParam monitoringPolicy = monitorPolicyFromMaintenance(tenantId, id, param, operator);
        jobDefinitionMapper.upsertJobMonitoringPolicy(monitoringPolicy);
        JobDefinitionView updatedDefinition = jobDefinitionMapper.selectById(tenantId, id);
        return toResponse(updatedDefinition);
    }

    private JobDefinitionMaintenanceUpdateParam maintenanceParam(
            String tenantId,
            JobDefinitionUpdateRequest request,
            JobDefinitionView existing,
            String dependsOnJobCode,
            LocalTime completionDeadlineLocalTime,
            String operator) {
        JobDefinitionMaintenanceUpdateParam param = new JobDefinitionMaintenanceUpdateParam();
        param.setTenantId(tenantId);
        param.setJobCode(existing.getJobCode());
        param.setDependsOnJobCode(dependsOnJobCode);
        applyUpdateSchedulingAndRetrySettings(param, request, existing);
        applyMonitoringUpdate(param, request, existing, dependsOnJobCode, completionDeadlineLocalTime);
        applyUpdateExecutionSettings(param, request, existing);
        param.setUpdatedBy(operator);
        return param;
    }

    private JobMonitoringPolicyUpsertParam monitorPolicyFromMaintenance(
            String tenantId, Long id, JobDefinitionMaintenanceUpdateParam param, String operator) {
        JobMonitoringPolicyUpsertParam.JobMonitoringPolicyUpsertParamBuilder monitoringPolicyBuilder =
                JobMonitoringPolicyUpsertParam.builder();
        monitoringPolicyBuilder.tenantId(tenantId);
        monitoringPolicyBuilder.jobDefinitionId(id);
        monitoringPolicyBuilder.softRuntimeSeconds(param.getSoftRuntimeSeconds());
        monitoringPolicyBuilder.softRuntimeSeverity(param.getSoftRuntimeSeverity());
        monitoringPolicyBuilder.startGraceSeconds(param.getStartGraceSeconds());
        monitoringPolicyBuilder.startGraceSeverity(param.getStartGraceSeverity());
        monitoringPolicyBuilder.completionDeadlineLocalTime(param.getCompletionDeadlineLocalTime());
        monitoringPolicyBuilder.completionDeadlineDayOffset(param.getCompletionDeadlineDayOffset());
        monitoringPolicyBuilder.dependencyCompletionWindowSeconds(param.getDependencyCompletionWindowSeconds());
        monitoringPolicyBuilder.completionDeadlineSeverity(param.getCompletionDeadlineSeverity());
        monitoringPolicyBuilder.updatedBy(operator);
        return monitoringPolicyBuilder.build();
    }

    /** 更新前已核实 Workflow 调度所有权；这里只保留原有字段缺省与规范化规则。 */
    private void applyUpdateSchedulingAndRetrySettings(
            JobDefinitionMaintenanceUpdateParam param, JobDefinitionUpdateRequest request, JobDefinitionView existing) {
        param.setTriggerMode(Nullables.coalesce(request.getTriggerMode(), existing.getTriggerMode()));
        param.setJobName(Nullables.coalesce(request.getJobName(), existing.getJobName()));
        param.setQueueCode(
                request.getQueueCode() != null
                        ? CodeNormalizer.toConfigFormOrNull(request.getQueueCode())
                        : existing.getQueueCode());
        param.setWorkerGroup(
                request.getWorkerGroup() != null
                        ? CodeNormalizer.toUpperOrNull(request.getWorkerGroup())
                        : existing.getWorkerGroup());
        param.setScheduleExpr(Nullables.coalesce(request.getScheduleExpr(), existing.getScheduleExpr()));
        param.setCalendarCode(
                request.getCalendarCode() != null
                        ? CodeNormalizer.toConfigFormOrNull(request.getCalendarCode())
                        : existing.getCalendarCode());
        param.setWindowCode(
                request.getWindowCode() != null
                        ? CodeNormalizer.toConfigFormOrNull(request.getWindowCode())
                        : existing.getWindowCode());
        param.setRetryPolicy(Nullables.coalesce(request.getRetryPolicy(), existing.getRetryPolicy()));
        param.setRetryMaxCount(Nullables.coalesce(request.getRetryMaxCount(), existing.getRetryMaxCount()));
        param.setTimeoutSeconds(Nullables.coalesce(request.getTimeoutSeconds(), existing.getTimeoutSeconds()));
    }

    /** 默认参数仍在监控值装配后解析，保留未提交、脱敏回传和显式覆盖的区别。 */
    private void applyUpdateExecutionSettings(
            JobDefinitionMaintenanceUpdateParam param, JobDefinitionUpdateRequest request, JobDefinitionView existing) {
        param.setShardStrategy(Nullables.coalesce(request.getShardStrategy(), existing.getShardStrategy()));
        param.setExecutionMode(Nullables.coalesce(request.getExecutionMode(), existing.getExecutionMode()));
        param.setWatermarkField(Nullables.coalesce(request.getWatermarkField(), existing.getWatermarkField()));
        param.setExecutionHandler(Nullables.coalesce(request.getExecutionHandler(), existing.getExecutionHandler()));
        param.setParamSchema(Nullables.coalesce(request.getParamSchema(), existing.getParamSchema()));
        param.setPriority(Nullables.coalesce(request.getPriority(), existing.getPriority()));
        if (request.getDefaultParams() != null) {
            String defaultParams = resolveDefaultParams(request.getDefaultParams(), existing.getDefaultParams());
            param.setDefaultParams(defaultParams);
            param.setDefaultParamsSpecified(true);
        }
        param.setEnabled(Nullables.coalesce(request.getEnabled(), existing.getEnabled()));
        param.setDescription(Nullables.coalesce(request.getDescription(), existing.getDescription()));
    }

    private void applyCreateExecutionSettings(JobDefinitionEntity entity, JobDefinitionCreateRequest request) {
        entity.setJobName(request.getJobName());
        entity.setJobType(request.getJobType());
        entity.setBizType(request.getBizType());
        entity.setScheduleType(request.getScheduleType());
        entity.setScheduleExpr(request.getScheduleExpr());
        entity.setTimezone(request.getTimezone() == null ? CommonConstants.DEFAULT_TIMEZONE_ID : request.getTimezone());
        // 显式给出的触发模式必须与调度类型兼容；未给时按调度类型取默认值（此前一律 SCHEDULED，手动作业也会被标成定时）
        if (!ScheduleTriggerModes.isCompatible(request.getScheduleType(), request.getTriggerMode())) {
            throw BizException.of(
                    ResultCode.VALIDATION_ERROR,
                    "error.job.trigger_mode_incompatible",
                    request.getTriggerMode(),
                    request.getScheduleType());
        }
        entity.setTriggerMode(ScheduleTriggerModes.resolve(request.getScheduleType(), request.getTriggerMode()));
        entity.setWorkerGroup(CodeNormalizer.toUpperOrNull(request.getWorkerGroup()));
        entity.setQueueCode(CodeNormalizer.toConfigFormOrNull(request.getQueueCode()));
        entity.setCalendarCode(CodeNormalizer.toConfigFormOrNull(request.getCalendarCode()));
        entity.setWindowCode(CodeNormalizer.toConfigFormOrNull(request.getWindowCode()));
        entity.setDagEnabled(request.getDagEnabled() != null && request.getDagEnabled());
        entity.setShardStrategy(request.getShardStrategy() == null ? "NONE" : request.getShardStrategy());
        entity.setExecutionMode(request.getExecutionMode() == null ? "FULL" : request.getExecutionMode());
        entity.setWatermarkField(request.getWatermarkField());
        entity.setRetryPolicy(request.getRetryPolicy() == null ? "NONE" : request.getRetryPolicy());
        entity.setRetryMaxCount(request.getRetryMaxCount());
        entity.setTimeoutSeconds(request.getTimeoutSeconds());
    }

    /** 复制沿用已复制定义的监控值，避免在写入间重算默认值。 */
    private void upsertMonitoringPolicy(
            String tenantId,
            Long jobDefinitionId,
            JobDefinitionView entity,
            Integer softRuntimeSeconds,
            String operator) {
        JobMonitoringPolicyUpsertParam.JobMonitoringPolicyUpsertParamBuilder monitoringPolicyBuilder =
                JobMonitoringPolicyUpsertParam.builder();
        monitoringPolicyBuilder.tenantId(tenantId);
        monitoringPolicyBuilder.jobDefinitionId(jobDefinitionId);
        monitoringPolicyBuilder.softRuntimeSeconds(softRuntimeSeconds);
        String softRuntimeSeverity = severityOrWarn(entity.getSoftRuntimeSeverity());
        monitoringPolicyBuilder.softRuntimeSeverity(softRuntimeSeverity);
        Integer startGraceSecondsValue = valueOrZero(entity.getStartGraceSeconds());
        monitoringPolicyBuilder.startGraceSeconds(startGraceSecondsValue);
        String startGraceSeverity = severityOrWarn(entity.getStartGraceSeverity());
        monitoringPolicyBuilder.startGraceSeverity(startGraceSeverity);
        monitoringPolicyBuilder.completionDeadlineLocalTime(entity.getCompletionDeadlineLocalTime());
        Integer completionDeadlineDayOffset = valueOrZero(entity.getCompletionDeadlineDayOffset());
        monitoringPolicyBuilder.completionDeadlineDayOffset(completionDeadlineDayOffset);
        Integer dependencyCompletionWindowSeconds = valueOrZero(entity.getDependencyCompletionWindowSeconds());
        monitoringPolicyBuilder.dependencyCompletionWindowSeconds(dependencyCompletionWindowSeconds);
        String completionDeadlineSeverity = severityOrWarn(entity.getCompletionDeadlineSeverity());
        monitoringPolicyBuilder.completionDeadlineSeverity(completionDeadlineSeverity);
        monitoringPolicyBuilder.updatedBy(operator);
        JobMonitoringPolicyUpsertParam monitoringPolicy = monitoringPolicyBuilder.build();
        saveMonitoringPolicy(tenantId, monitoringPolicy);
    }

    private void saveMonitoringPolicy(String tenantId, JobMonitoringPolicyUpsertParam monitoringPolicy) {
        jobDefinitionMapper.upsertJobMonitoringPolicy(monitoringPolicy);
        // 监控策略属于 jobDefinition 聚合，写后必须失效 orchestrator 读热点的配置缓存。
        cacheInvalidationService.evictAllJobDefinitions(tenantId);
    }

    private void applyMonitoringUpdate(
            JobDefinitionMaintenanceUpdateParam param,
            JobDefinitionUpdateRequest request,
            JobDefinitionView existing,
            String dependsOnJobCode,
            LocalTime completionDeadlineLocalTime) {
        Integer softRuntimeSeconds =
                resolveMonitoringValue(request.getSoftRuntimeSeconds(), existing.getSoftRuntimeSeconds());
        param.setSoftRuntimeSeconds(softRuntimeSeconds);
        String softRuntimeSeverity =
                resolveMonitoringSeverity(request.getSoftRuntimeSeverity(), existing.getSoftRuntimeSeverity());
        param.setSoftRuntimeSeverity(softRuntimeSeverity);
        Integer startGraceSeconds =
                resolveMonitoringValue(request.getStartGraceSeconds(), existing.getStartGraceSeconds());
        param.setStartGraceSeconds(startGraceSeconds);
        String startGraceSeverity =
                resolveMonitoringSeverity(request.getStartGraceSeverity(), existing.getStartGraceSeverity());
        param.setStartGraceSeverity(startGraceSeverity);
        param.setCompletionDeadlineLocalTime(completionDeadlineLocalTime);
        Integer completionDeadlineDayOffset = resolveCompletionDeadlineDayOffset(
                completionDeadlineLocalTime,
                request.getCompletionDeadlineDayOffset(),
                existing.getCompletionDeadlineDayOffset());
        param.setCompletionDeadlineDayOffset(completionDeadlineDayOffset);
        String completionDeadlineSeverity = resolveMonitoringSeverity(
                request.getCompletionDeadlineSeverity(), existing.getCompletionDeadlineSeverity());
        param.setCompletionDeadlineSeverity(completionDeadlineSeverity);
        Integer dependencyCompletionWindowSeconds = EmptyValues.hasText(dependsOnJobCode)
                ? resolveMonitoringValue(
                        request.getDependencyCompletionWindowSeconds(), existing.getDependencyCompletionWindowSeconds())
                : 0;
        param.setDependencyCompletionWindowSeconds(dependencyCompletionWindowSeconds);
    }

    private static void assertWorkflowOwnedScheduleUnchanged(
            JobDefinitionUpdateRequest request, JobDefinitionView existing) {
        boolean workflowManagedScheduleWasChanged = changed(request.getScheduleType(), existing.getScheduleType())
                || changed(request.getScheduleExpr(), existing.getScheduleExpr())
                || changed(request.getTimezone(), existing.getTimezone())
                || changed(request.getTriggerMode(), existing.getTriggerMode())
                || changed(request.getCalendarCode(), existing.getCalendarCode())
                || changed(request.getWindowCode(), existing.getWindowCode());
        if (workflowManagedScheduleWasChanged) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.job.schedule_managed_by_workflow");
        }
    }

    private static boolean changed(String requested, String existing) {
        if (requested == null) {
            return false;
        }
        String normalizedRequest = EmptyValues.hasText(requested) ? requested.trim() : null;
        String normalizedExisting = EmptyValues.hasText(existing) ? existing.trim() : null;
        return !Objects.equals(normalizedRequest, normalizedExisting);
    }

    @Override
    public void toggle(Long id, String tenantId, Boolean enabled) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        String operator = requestMetadata.operatorId();
        int rows = jobDefinitionMapper.toggleEnabled(resolved, id, enabled, operator);
        if (rows == 0) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.job.definition_not_found");
        }
        JobDefinitionView entity = jobDefinitionMapper.selectById(resolved, id);
        if (entity != null) {
            cacheInvalidationService.evictJobDefinition(resolved, entity.getJobCode());
        }
    }

    @Override
    public int batchToggle(String tenantId, List<Long> ids, Boolean enabled) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        String operator = requestMetadata.operatorId();
        int rows = jobDefinitionMapper.batchToggleEnabled(resolved, ids, enabled, operator);
        cacheInvalidationService.evictAllJobDefinitions(resolved);
        return rows;
    }

    @Override
    @Transactional
    public ConsoleJobDefinitionResponse copy(Long id, String tenantId, String newJobCode) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        JobDefinitionView selectedSource = jobDefinitionMapper.selectById(resolved, id);
        JobDefinitionView source = Preconditions.requireFound(selectedSource, "source job definition not found");
        boolean resolveRouting = resourceAssignmentGuard.shouldResolveRoutingForCopy();
        JobDefinitionView existing = jobDefinitionMapper.selectByUniqueKey(resolved, newJobCode);
        if (existing != null) {
            throw BizException.of(ResultCode.CONFLICT, "error.job.code_already_exists", newJobCode);
        }
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        String operator = requestMetadata.operatorId();
        jobDefinitionMapper.copyJobDefinition(resolved, id, newJobCode, operator);
        if (resolveRouting) {
            jobDefinitionMapper.clearPhysicalResourceAssignment(resolved, newJobCode, operator);
        }
        JobDefinitionView selectedCopy = jobDefinitionMapper.selectByUniqueKey(resolved, newJobCode);
        JobDefinitionView copied = Preconditions.requireFound(selectedCopy, "source job definition not found");
        List<JobDependencyRuleRequest> sourceDependencyRules = resolveExistingDependencyRules(source);
        dependencyRuleWriter.replace(resolved, newJobCode, sourceDependencyRules);
        cacheInvalidationService.evictJobDefinition(resolved, newJobCode);
        singleJobWorkflowProvisioner.provision(copied);
        jobDefinitionMapper.copyJobMonitoringPolicy(resolved, id, copied.getId(), operator);
        JobDefinitionView refreshedCopy = jobDefinitionMapper.selectById(resolved, copied.getId());
        copied = Preconditions.requireFound(refreshedCopy, "copied job definition not found");
        return toResponse(copied);
    }

    @Override
    @Transactional
    public ConsoleJobDefinitionResponse copyWithOverrides(Long id, JobDefinitionCopyRequest request) {
        resourceAssignmentGuard.assertCopyOverridesAllowed(request.getQueueCode(), request.getWorkerGroup());
        String resolved = tenantGuard.resolveTenant(request.getTenantId());
        JobDefinitionView selectedSource = jobDefinitionMapper.selectById(resolved, id);
        JobDefinitionView source = Preconditions.requireFound(selectedSource, "source job definition not found");
        boolean resolveRouting = resourceAssignmentGuard.shouldResolveRoutingForCopy();
        JobDefinitionView existing = jobDefinitionMapper.selectByUniqueKey(resolved, request.getNewJobCode());
        if (existing != null) {
            throw BizException.of(
                    ResultCode.CONFLICT,
                    ResultCode.CONFLICT.detailKey(),
                    "job code already exists: " + request.getNewJobCode());
        }
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        String operator = requestMetadata.operatorId();
        jobDefinitionMapper.copyJobDefinition(resolved, id, request.getNewJobCode(), operator);
        if (resolveRouting) {
            jobDefinitionMapper.clearPhysicalResourceAssignment(resolved, request.getNewJobCode(), operator);
        }
        JobDefinitionView selectedCopy = jobDefinitionMapper.selectByUniqueKey(resolved, request.getNewJobCode());
        JobDefinitionView copied = Preconditions.requireFound(selectedCopy, "source job definition not found");
        String newJobCode = request.getNewJobCode();
        List<JobDependencyRuleRequest> sourceDependencyRules = resolveExistingDependencyRules(source);
        dependencyRuleWriter.replace(resolved, newJobCode, sourceDependencyRules);
        cacheInvalidationService.evictJobDefinition(resolved, request.getNewJobCode());
        singleJobWorkflowProvisioner.provision(copied);
        jobDefinitionMapper.copyJobMonitoringPolicy(resolved, id, copied.getId(), operator);
        CopyOverride override = prepareCopyOverride(request, copied.getId(), resolved, operator);
        jobDefinitionMapper.updateJobDefinitionMaintenance(override.param());
        JobDefinitionView refreshedCopy = override.refreshedCopy();
        Integer copiedSoftRuntimeSeconds = valueOrZero(refreshedCopy.getSoftRuntimeSeconds());
        upsertMonitoringPolicy(resolved, refreshedCopy.getId(), refreshedCopy, copiedSoftRuntimeSeconds, operator);
        JobDefinitionView copiedDefinition = jobDefinitionMapper.selectByUniqueKey(resolved, request.getNewJobCode());
        return toResponse(copiedDefinition);
    }

    private CopyOverride prepareCopyOverride(
            JobDefinitionCopyRequest request, Long copiedId, String resolved, String operator) {
        JobDefinitionView selected = jobDefinitionMapper.selectById(resolved, copiedId);
        JobDefinitionView refreshedCopy = Preconditions.requireFound(selected, "copied job definition not found");
        JobDefinitionMaintenanceUpdateParam param =
                JobDefinitionCopyOverrideMapper.create(request, refreshedCopy, resolved, operator);
        return new CopyOverride(refreshedCopy, param);
    }

    private record CopyOverride(JobDefinitionView refreshedCopy, JobDefinitionMaintenanceUpdateParam param) {}

    private ConsoleJobDefinitionResponse toResponse(JobDefinitionView e) {
        List<String> existingDependencies = resolveExistingDependencies(e);
        List<JobDependencyRuleResponse> existingDependencyResponses = resolveExistingDependencyResponses(e);
        boolean monitoringEnabled = ("CRON".equals(e.getScheduleType())
                        && !EmptyValues.hasText(e.getDependsOnJobCode())
                        && e.getCompletionDeadlineLocalTime() != null)
                || (EmptyValues.hasText(e.getDependsOnJobCode())
                        && valueOrZero(e.getDependencyCompletionWindowSeconds()) > 0);
        String maskedDefaultParams = SecretMasking.maskSensitiveJson(e.getDefaultParams());
        ConsoleJobDefinitionResponse response = ConsoleJobDefinitionResponse.builder()
                .id(e.getId())
                .tenantId(e.getTenantId())
                .jobCode(e.getJobCode())
                .dependsOnJobCode(e.getDependsOnJobCode())
                .dependsOnJobCodes(existingDependencies)
                .jobDependencyRules(existingDependencyResponses)
                .jobName(e.getJobName())
                .jobType(e.getJobType())
                .bizType(e.getBizType())
                .queueCode(e.getQueueCode())
                .workerGroup(e.getWorkerGroup())
                .scheduleType(e.getScheduleType())
                .scheduleExpr(e.getScheduleExpr())
                .timezone(e.getTimezone())
                .calendarCode(e.getCalendarCode())
                .windowCode(e.getWindowCode())
                .triggerMode(e.getTriggerMode())
                .dagEnabled(e.getDagEnabled())
                .retryPolicy(e.getRetryPolicy())
                .retryMaxCount(e.getRetryMaxCount())
                .timeoutSeconds(e.getTimeoutSeconds())
                .softRuntimeSeconds(valueOrZero(e.getSoftRuntimeSeconds()))
                .softRuntimeSeverity(severityOrWarn(e.getSoftRuntimeSeverity()))
                .startGraceSeconds(valueOrZero(e.getStartGraceSeconds()))
                .startGraceSeverity(severityOrWarn(e.getStartGraceSeverity()))
                .completionDeadlineEnabled(monitoringEnabled)
                .completionDeadlineLocalTime(e.getCompletionDeadlineLocalTime())
                .completionDeadlineDayOffset(valueOrZero(e.getCompletionDeadlineDayOffset()))
                .completionDeadlineSeverity(severityOrWarn(e.getCompletionDeadlineSeverity()))
                .dependencyCompletionWindowSeconds(valueOrZero(e.getDependencyCompletionWindowSeconds()))
                .shardStrategy(e.getShardStrategy())
                .executionMode(e.getExecutionMode())
                .watermarkField(e.getWatermarkField())
                .executionHandler(e.getExecutionHandler())
                .paramSchema(e.getParamSchema())
                .defaultParams(maskedDefaultParams)
                .priority(e.getPriority())
                .version(e.getVersion())
                .enabled(e.getEnabled())
                .description(e.getDescription())
                .createdAt(e.getCreatedAt())
                .updatedAt(e.getUpdatedAt())
                .defaultWorkflowDefinitionId(e.getDefaultWorkflowDefinitionId())
                .build();
        return response;
    }

    private List<JobDependencyRuleRequest> resolveCreateDependencyRules(JobDefinitionCreateRequest request) {
        if (request.getJobDependencyRules() != null) {
            List<JobDependencyRuleRequest> rules = normalizeDependencyRules(request.getJobDependencyRules());
            List<String> legacyCodes =
                    normalizeDependencies(request.getDependsOnJobCodes(), request.getDependsOnJobCode());
            validateLegacyDependencyCodes(rules, legacyCodes);
            return rules;
        }
        List<String> dependencyCodes =
                normalizeDependencies(request.getDependsOnJobCodes(), request.getDependsOnJobCode());
        return dependencyCodes.stream()
                .map(code -> new JobDependencyRuleRequest(code, "SAME_DAY"))
                .toList();
    }

    private List<JobDependencyRuleRequest> resolveUpdateDependencyRules(
            JobDefinitionUpdateRequest request, JobDefinitionView existing) {
        if (request.getJobDependencyRules() != null) {
            List<JobDependencyRuleRequest> rules = normalizeDependencyRules(request.getJobDependencyRules());
            List<String> legacyCodes =
                    normalizeDependencies(request.getDependsOnJobCodes(), request.getDependsOnJobCode());
            validateLegacyDependencyCodes(rules, legacyCodes);
            return rules;
        }
        if (request.getDependsOnJobCodes() != null) {
            List<String> requestedCodes = normalizeDependencies(request.getDependsOnJobCodes(), null);
            return preserveAlignments(requestedCodes, existing);
        }
        if (request.getDependsOnJobCode() != null) {
            List<String> requestedCodes = normalizeDependencies(null, request.getDependsOnJobCode());
            return preserveAlignments(requestedCodes, existing);
        }
        return resolveExistingDependencyRules(existing);
    }

    private static void validateLegacyDependencyCodes(List<JobDependencyRuleRequest> rules, List<String> legacyCodes) {
        if (EmptyValues.isNotEmpty(legacyCodes)) {
            List<String> ruleUpstreamCodes = rules.stream()
                    .map(JobDependencyRuleRequest::upstreamJobCode)
                    .toList();
            if (!legacyCodes.equals(ruleUpstreamCodes)) {
                throw BizException.of(ResultCode.INVALID_ARGUMENT, INVALID_ARGUMENT_KEY);
            }
        }
    }

    private static List<JobDependencyRuleRequest> normalizeDependencyRules(List<JobDependencyRuleRequest> rules) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        if (rules.stream()
                .anyMatch(rule -> rule == null
                        || (CodeNormalizer.trimToNull(rule.upstreamJobCode()) == null)
                        || !Set.of("SAME_DAY", "PREVIOUS_BIZ_DAY").contains(rule.bizDateAlignment()))) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, INVALID_ARGUMENT_KEY);
        }
        return rules.stream()
                .map(rule -> {
                    String upstreamJobCode = CodeNormalizer.trimToNull(rule.upstreamJobCode());
                    String trimmedBizDateAlignment = rule.bizDateAlignment().trim();
                    String normalizedBizDateAlignment = trimmedBizDateAlignment.toUpperCase(Locale.ROOT);
                    return new JobDependencyRuleRequest(upstreamJobCode, normalizedBizDateAlignment);
                })
                .filter(rule -> rule.upstreamJobCode() != null && seen.add(rule.upstreamJobCode()))
                .toList();
    }

    private static List<JobDependencyRuleRequest> preserveAlignments(List<String> codes, JobDefinitionView existing) {
        Map<String, String> alignments = new HashMap<>();
        for (JobDependencyRuleResponse rule : resolveExistingDependencyResponses(existing)) {
            alignments.put(rule.upstreamJobCode(), rule.bizDateAlignment());
        }
        return codes.stream()
                .map(code -> new JobDependencyRuleRequest(code, alignments.getOrDefault(code, "SAME_DAY")))
                .toList();
    }

    private static List<String> normalizeDependencies(List<String> codes, String legacyCode) {
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (codes != null) {
            for (String code : codes) {
                String value = CodeNormalizer.trimToNull(code);
                if (value != null) normalized.add(value);
            }
        } else {
            String value = CodeNormalizer.trimToNull(legacyCode);
            if (value != null) normalized.add(value);
        }
        if (normalized.size() > MAX_UPSTREAM_DEPENDENCIES) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, INVALID_ARGUMENT_KEY);
        }
        return List.copyOf(normalized);
    }

    private static List<String> resolveExistingDependencies(JobDefinitionView entity) {
        if (entity.getDependsOnJobCodes() != null && EmptyValues.isNotEmpty(entity.getDependsOnJobCodes())) {
            return entity.getDependsOnJobCodes();
        }
        String legacy = CodeNormalizer.trimToNull(entity.getDependsOnJobCode());
        return legacy == null ? List.of() : List.of(legacy);
    }

    private static List<JobDependencyRuleRequest> resolveExistingDependencyRules(JobDefinitionView entity) {
        List<JobDependencyRuleResponse> existingDependencyRules = resolveExistingDependencyResponses(entity);
        return existingDependencyRules.stream()
                .map(rule -> new JobDependencyRuleRequest(rule.upstreamJobCode(), rule.bizDateAlignment()))
                .toList();
    }

    private static List<JobDependencyRuleResponse> resolveExistingDependencyResponses(JobDefinitionView entity) {
        if (entity.getJobDependencyRules() != null && EmptyValues.isNotEmpty(entity.getJobDependencyRules())) {
            return entity.getJobDependencyRules().stream()
                    .map(rule -> new JobDependencyRuleResponse(rule.upstreamJobCode(), rule.bizDateAlignment()))
                    .toList();
        }
        List<String> existingDependencyCodes = resolveExistingDependencies(entity);
        return existingDependencyCodes.stream()
                .map(code -> new JobDependencyRuleResponse(code, "SAME_DAY"))
                .toList();
    }

    private void validateDependencies(String tenantId, String downstream, List<String> upstreams) {
        jobDefinitionMapper.lockDependencyGraph(tenantId);
        Map<String, Set<String>> graph = new HashMap<>();
        for (JobDefinitionMapper.JobDependencyEdge edge : jobDefinitionMapper.selectAllDependencies(tenantId)) {
            if (!edge.downstreamJobCode().equals(downstream)) {
                graph.computeIfAbsent(edge.downstreamJobCode(), ignored -> new LinkedHashSet<>())
                        .add(edge.upstreamJobCode());
            }
        }
        for (String upstream : upstreams) {
            boolean upstreamIsSelfOrUnknown =
                    downstream.equals(upstream) || jobDefinitionMapper.selectByUniqueKey(tenantId, upstream) == null;
            if (upstreamIsSelfOrUnknown) {
                throw BizException.of(ResultCode.INVALID_ARGUMENT, INVALID_ARGUMENT_KEY);
            }
            if (reaches(graph, upstream, downstream, new LinkedHashSet<>())) {
                throw BizException.of(ResultCode.INVALID_ARGUMENT, INVALID_ARGUMENT_KEY);
            }
        }
    }

    private static boolean reaches(Map<String, Set<String>> graph, String current, String target, Set<String> visited) {
        if (current.equals(target)) return true;
        if (!visited.add(current)) return false;
        for (String next : graph.getOrDefault(current, Set.of())) {
            if (reaches(graph, next, target, visited)) return true;
        }
        return false;
    }

    private static String resolveDefaultParams(String submitted, String stored) {
        if (!EmptyValues.hasText(submitted)) {
            return null;
        }
        String resolved = stored == null ? submitted : SecretMasking.preserveMaskedJson(submitted, stored);
        if (SecretMasking.containsMaskedSensitiveValue(resolved)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.config.masked_secret_requires_value");
        }
        return resolved;
    }

    private static Integer resolveCompletionDeadlineDayOffset(
            LocalTime deadlineTime, Integer requestedOffset, Integer existingOffset) {
        if (deadlineTime == null) {
            return 0;
        }
        return requestedOffset == null ? valueOrZero(existingOffset) : requestedOffset;
    }

    private static Integer resolveMonitoringValue(Integer requested, Integer existing) {
        return valueOrZero(requested == null ? existing : requested);
    }

    private static LocalTime resolveCompletionDeadlineLocalTime(
            JobDefinitionUpdateRequest request, JobDefinitionView existing) {
        if (Boolean.FALSE.equals(request.getCompletionDeadlineEnabled())) {
            return null;
        }
        return request.getCompletionDeadlineLocalTime() == null
                ? existing.getCompletionDeadlineLocalTime()
                : request.getCompletionDeadlineLocalTime();
    }

    private static Integer valueOrZero(Integer value) {
        return value == null ? 0 : value;
    }

    private static int resolveStartGraceSeconds(
            String scheduleType, String dependsOnJobCode, Integer requested, JobMonitoringDefaultsProperties defaults) {
        if (requested != null) {
            return requested;
        }
        return "CRON".equals(scheduleType) || EmptyValues.hasText(dependsOnJobCode)
                ? defaults.getStartGraceSeconds()
                : 0;
    }

    private static int resolveSoftRuntimeSeconds(Integer requested, JobMonitoringDefaultsProperties defaults) {
        return requested == null ? defaults.getSoftRuntimeSeconds() : requested;
    }

    /** 策略资格由运行事实判定；配置侧只校验两种完成期限不能同时启用。 */
    private static void validateMonitoringCompletionMode(
            LocalTime completionDeadlineLocalTime, Integer dependencyCompletionWindowSeconds) {
        boolean localDeadlineConfigured = completionDeadlineLocalTime != null;
        boolean relativeWindowConfigured = valueOrZero(dependencyCompletionWindowSeconds) > 0;
        if (localDeadlineConfigured && relativeWindowConfigured) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.job.monitoring_completion_modes_exclusive");
        }
    }

    private static String resolveMonitoringSeverity(String requested, String existing) {
        return severityOrWarn(requested == null ? existing : requested);
    }

    private static String severityOrWarn(String severity) {
        return EmptyValues.isBlank(severity) ? "WARN" : severity;
    }
}
