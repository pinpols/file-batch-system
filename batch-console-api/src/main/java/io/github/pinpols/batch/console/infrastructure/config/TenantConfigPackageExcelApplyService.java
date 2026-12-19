package io.github.pinpols.batch.console.infrastructure.config;

import static io.github.pinpols.batch.console.infrastructure.config.TenantConfigPackageExcelValueSupport.normalize;
import static io.github.pinpols.batch.console.infrastructure.config.TenantConfigPackageExcelValueSupport.normalizeEnum;
import static io.github.pinpols.batch.console.infrastructure.config.TenantConfigPackageExcelValueSupport.parseBoolean;
import static io.github.pinpols.batch.console.infrastructure.config.TenantConfigPackageExcelValueSupport.parseInteger;
import static io.github.pinpols.batch.console.infrastructure.config.TenantConfigPackageExcelValueSupport.safeOp;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.*;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelWorkbookWriter.*;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.annotation.Nullable;

import org.springframework.stereotype.Service;

import lombok.Builder;
import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.enums.AlertSeverity;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.persistence.entity.WorkflowMonitoringPolicyEntity;
import io.github.pinpols.batch.common.utils.CodeNormalizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.application.config.ConsoleConfigCacheInvalidationService;
import io.github.pinpols.batch.console.config.JobMonitoringDefaultsProperties;
import io.github.pinpols.batch.console.domain.file.mapper.FileChannelConfigMapper;
import io.github.pinpols.batch.console.domain.file.mapper.FileTemplateConfigMapper;
import io.github.pinpols.batch.console.domain.file.param.FileChannelConfigUpsertParam;
import io.github.pinpols.batch.console.domain.file.param.FileTemplateConfigUpsertParam;
import io.github.pinpols.batch.console.domain.file.support.ExportTemplatePagination;
import io.github.pinpols.batch.console.domain.file.support.ImportEncryptTypeValidation;
import io.github.pinpols.batch.console.domain.file.view.FileChannelConfigQueryView;
import io.github.pinpols.batch.console.domain.file.view.FileTemplateConfigQueryView;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;
import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionEntity;
import io.github.pinpols.batch.console.domain.job.mapper.BatchWindowMapper;
import io.github.pinpols.batch.console.domain.job.mapper.BusinessCalendarMapper;
import io.github.pinpols.batch.console.domain.job.mapper.CalendarHolidayMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.job.param.BatchWindowUpsertParam;
import io.github.pinpols.batch.console.domain.job.param.BusinessCalendarUpsertParam;
import io.github.pinpols.batch.console.domain.job.param.CalendarHolidayBatchUpsertParam;
import io.github.pinpols.batch.console.domain.job.param.JobDefinitionMaintenanceUpdateParam;
import io.github.pinpols.batch.console.domain.job.param.JobMonitoringPolicyUpsertParam;
import io.github.pinpols.batch.console.domain.job.support.BatchWindowRules;
import io.github.pinpols.batch.console.domain.job.view.ConsoleJobConfigViews.BatchWindowRow;
import io.github.pinpols.batch.console.domain.job.view.ConsoleJobConfigViews.CalendarQueryRow;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;
import io.github.pinpols.batch.console.domain.ops.mapper.ResourceQueueMapper;
import io.github.pinpols.batch.console.domain.ops.param.ResourceQueueUpsertParam;
import io.github.pinpols.batch.console.domain.ops.view.ResourceQueueRow;
import io.github.pinpols.batch.console.domain.workflow.application.command.WorkflowVersionSnapshotCommand;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowDefinitionEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowDefinitionMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowMonitoringPolicyMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowNodeMapper;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowDefinitionUpsertParam;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowDefinitionVersionUpdateParam;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowEdgeUpsertParam;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowNodeUpsertParam;
import io.github.pinpols.batch.console.domain.workflow.validation.FileArrivalChannelNodeValidation;
import io.github.pinpols.batch.console.infrastructure.excel.BatchWindowExcelRowParser;
import io.github.pinpols.batch.console.infrastructure.excel.BatchWindowExcelRowParser.WindowRow;
import io.github.pinpols.batch.console.infrastructure.excel.BusinessCalendarExcelRowParser;
import io.github.pinpols.batch.console.infrastructure.excel.BusinessCalendarExcelRowParser.CalendarRow;
import io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelSchema;
import io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.PackageValidationResult;
import io.github.pinpols.batch.console.infrastructure.excel.FileTemplateExcelRowParser;
import io.github.pinpols.batch.console.infrastructure.excel.FileTemplateExcelRowParser.TemplateRow;
import io.github.pinpols.batch.console.infrastructure.excel.ResourceQueueExcelRowParser;
import io.github.pinpols.batch.console.infrastructure.excel.ResourceQueueExcelRowParser.QueueRow;
import io.github.pinpols.batch.console.infrastructure.workflow.DefaultSingleJobWorkflowProvisioner;
import io.github.pinpols.batch.console.infrastructure.workflow.WorkflowDefinitionWriteSupport;

/**
 * 租户配置包 Excel apply 阶段的写库逻辑（从 {@link DefaultTenantConfigPackageExcelService}
 * 拆出）。按 resourceQueue → businessCalendar → batchWindow → fileTemplate → channel → job →
 * workflow+node+edge 顺序 upsert；调用方负责事务边界与 totalInvalid 闸门。
 */
@Service
@RequiredArgsConstructor
public class TenantConfigPackageExcelApplyService {

    private static final String DEFAULT_MONITORING_SEVERITY = AlertSeverity.WARN.code();

    private final ResourceQueueMapper resourceQueueMapper;
    private final BusinessCalendarMapper businessCalendarMapper;
    private final CalendarHolidayMapper calendarHolidayMapper;
    private final BatchWindowMapper batchWindowMapper;
    private final FileChannelConfigMapper fileChannelConfigMapper;
    private final FileTemplateConfigMapper fileTemplateConfigMapper;
    private final JobDefinitionMapper jobDefinitionMapper;
    private final DefaultSingleJobWorkflowProvisioner singleJobWorkflowProvisioner;
    private final JobMonitoringDefaultsProperties monitoringDefaults;
    private final WorkflowDefinitionMapper workflowDefinitionMapper;
    private final WorkflowMonitoringPolicyMapper workflowMonitoringPolicyMapper;
    private final WorkflowNodeMapper workflowNodeMapper;
    private final WorkflowEdgeMapper workflowEdgeMapper;
    private final WorkflowDefinitionWriteSupport workflowWriteSupport;
    private final ConsoleConfigCacheInvalidationService cacheInvalidationService;

    public record ApplyContext(String tenantId, String operatorId, String reason, String traceId) {}

    @Builder
    public record ApplyCounts(
            int resourceQueueInserted,
            int resourceQueueUpdated,
            int businessCalendarInserted,
            int businessCalendarUpdated,
            int batchWindowInserted,
            int batchWindowUpdated,
            int fileTemplateInserted,
            int fileTemplateUpdated,
            int channelInserted,
            int channelUpdated,
            int jobInserted,
            int jobUpdated,
            int workflowInserted,
            int workflowUpdated,
            int jobMonitoringPoliciesApplied,
            int workflowMonitoringPoliciesApplied) {}

    public ApplyCounts applyAll(PackageValidationResult result, ApplyContext ctx) {
        ApplyStats resourceQueueStats = applyResourceQueues(result.validResourceQueues(), ctx);
        ApplyStats businessCalendarStats = applyBusinessCalendars(result.validBusinessCalendars(), ctx);
        ApplyStats batchWindowStats = applyBatchWindows(result.validBatchWindows(), ctx);
        ApplyStats fileTemplateStats = applyFileTemplates(result.validFileTemplates(), ctx);
        ApplyStats channelStats = applyChannels(result.validChannels(), ctx);
        ApplyStats jobStats = applyJobs(result.validJobs(), ctx);
        applyJobMonitoringPolicies(result.validJobMonitoringPolicies(), ctx);
        Map<String, Long> appliedWorkflowDefIds = new LinkedHashMap<>();
        ApplyStats wfStats = applyWorkflows(
                result.validWfDefs(), result.validWfNodes(), result.validWfEdges(), appliedWorkflowDefIds, ctx);
        applyWorkflowMonitoringPolicies(result.validWorkflowMonitoringPolicies(), appliedWorkflowDefIds, ctx);
        invalidateRuntimeCaches(
                ctx.tenantId(), resourceQueueStats, businessCalendarStats, batchWindowStats, jobStats, wfStats);
        return new ApplyCounts(
                resourceQueueStats.inserted(),
                resourceQueueStats.updated(),
                businessCalendarStats.inserted(),
                businessCalendarStats.updated(),
                batchWindowStats.inserted(),
                batchWindowStats.updated(),
                fileTemplateStats.inserted(),
                fileTemplateStats.updated(),
                channelStats.inserted(),
                channelStats.updated(),
                jobStats.inserted(),
                jobStats.updated(),
                wfStats.inserted(),
                wfStats.updated(),
                result.validJobMonitoringPolicies().size(),
                result.validWorkflowMonitoringPolicies().size());
    }

    private void invalidateRuntimeCaches(
            String tenantId,
            ApplyStats resourceQueueStats,
            ApplyStats calendarStats,
            ApplyStats windowStats,
            ApplyStats jobStats,
            ApplyStats workflowStats) {
        if (hasChanges(resourceQueueStats)) {
            cacheInvalidationService.evictMetaOptions(tenantId);
        }
        if (hasChanges(calendarStats)) {
            cacheInvalidationService.evictAllBusinessCalendars(tenantId);
            cacheInvalidationService.evictMetaOptions(tenantId);
        }
        if (hasChanges(windowStats)) {
            cacheInvalidationService.evictAllBatchWindows(tenantId);
            cacheInvalidationService.evictMetaOptions(tenantId);
        }
        if (hasChanges(jobStats)) {
            cacheInvalidationService.evictAllJobDefinitions(tenantId);
        }
        if (jobStats.inserted() > 0 || hasChanges(workflowStats)) {
            cacheInvalidationService.evictAllWorkflowDefinitions(tenantId);
        }
    }

    private static boolean hasChanges(ApplyStats stats) {
        return stats.inserted() > 0 || stats.updated() > 0;
    }

    private ApplyStats applyResourceQueues(List<Map<String, String>> rows, ApplyContext ctx) {
        int inserted = 0;
        int updated = 0;
        for (Map<String, String> row : rows) {
            List<String> issues = new ArrayList<>();
            QueueRow queue = ResourceQueueExcelRowParser.parseRow(ctx.tenantId(), 0, row, issues);
            if (EmptyValues.isNotEmpty(issues)) {
                throw invalidParsedRow(RESOURCE_QUEUE_SHEET, issues);
            }
            ResourceQueueRow existing = resourceQueueMapper.selectByUniqueKey(ctx.tenantId(), queue.queueCode());
            ResourceQueueUpsertParam queueParam = ResourceQueueExcelRowParser.toUpsertParam(queue, ctx.operatorId());
            resourceQueueMapper.upsertResourceQueue(queueParam);
            if (existing == null) {
                inserted++;
            } else {
                updated++;
            }
        }
        return new ApplyStats(inserted, updated);
    }

    private ApplyStats applyBusinessCalendars(List<Map<String, String>> rows, ApplyContext ctx) {
        int inserted = 0;
        int updated = 0;
        for (Map<String, String> row : rows) {
            List<String> issues = new ArrayList<>();
            CalendarRow calendar = BusinessCalendarExcelRowParser.parseRow(ctx.tenantId(), 0, row, issues);
            if (EmptyValues.isNotEmpty(issues)) {
                throw invalidParsedRow(BUSINESS_CALENDAR_SHEET, issues);
            }
            CalendarQueryRow existing =
                    businessCalendarMapper.selectByTenantAndCalendarCode(ctx.tenantId(), calendar.calendarCode());
            String calendarOperatorId = safeOp(ctx.operatorId());
            BusinessCalendarUpsertParam calendarParam =
                    BusinessCalendarExcelRowParser.toUpsertParam(calendar, calendarOperatorId);
            if (existing != null) {
                preserveCalendarOptionalValues(row, existing, calendarParam);
            }
            businessCalendarMapper.upsertBusinessCalendar(calendarParam);
            applyCalendarHolidays(ctx.tenantId(), calendar);
            if (existing == null) {
                inserted++;
            } else {
                updated++;
            }
        }
        return new ApplyStats(inserted, updated);
    }

    private ApplyStats applyBatchWindows(List<Map<String, String>> rows, ApplyContext ctx) {
        int inserted = 0;
        int updated = 0;
        for (Map<String, String> row : rows) {
            List<String> issues = new ArrayList<>();
            WindowRow window = BatchWindowExcelRowParser.parseRow(ctx.tenantId(), 0, row, issues);
            if (EmptyValues.isNotEmpty(issues)) {
                throw invalidParsedRow(BATCH_WINDOW_SHEET, issues);
            }
            BatchWindowRow existing = batchWindowMapper.selectByUniqueKey(ctx.tenantId(), window.windowCode());
            BatchWindowUpsertParam windowParam = BatchWindowExcelRowParser.toUpsertParam(window);
            if (existing != null) {
                preserveWindowOptionalValues(row, existing, windowParam);
            }
            BatchWindowRules.validate(
                    windowParam.getTimezone(),
                    windowParam.getStartTime(),
                    windowParam.getEndTime(),
                    windowParam.getAllowCrossDay());
            batchWindowMapper.upsertBatchWindow(windowParam);
            if (existing == null) {
                inserted++;
            } else {
                updated++;
            }
        }
        return new ApplyStats(inserted, updated);
    }

    private void applyCalendarHolidays(String tenantId, CalendarRow calendar) {
        CalendarQueryRow saved =
                businessCalendarMapper.selectByTenantAndCalendarCode(tenantId, calendar.calendarCode());
        if (saved == null || saved.id() == null) {
            return;
        }
        Long calendarId = saved.id();
        if (EmptyValues.isEmpty(calendar.holidays())) {
            return;
        }
        List<CalendarHolidayBatchUpsertParam> params = new ArrayList<>();
        for (LocalDate holiday : calendar.holidays()) {
            CalendarHolidayBatchUpsertParam item = CalendarHolidayBatchUpsertParam.builder()
                    .tenantId(tenantId)
                    .calendarId(calendarId)
                    .bizDate(holiday)
                    .dayType("HOLIDAY")
                    .holidayName(null)
                    .description(calendar.description())
                    .build();
            params.add(item);
        }
        calendarHolidayMapper.upsertBatch(params);
    }

    private static void preserveCalendarOptionalValues(
            Map<String, String> row, CalendarQueryRow existing, BusinessCalendarUpsertParam target) {
        if (!EmptyValues.hasText(row.get(ConfigPackageExcelSchema.BusinessCalendar.COL_HOLIDAY_ROLL_RULE))) {
            target.setHolidayRollRule(existing.holidayRollRule());
        }
        if (!EmptyValues.hasText(row.get(ConfigPackageExcelSchema.BusinessCalendar.COL_CATCH_UP_POLICY))) {
            target.setCatchUpPolicy(existing.catchUpPolicy());
        }
        if (!EmptyValues.hasText(row.get(ConfigPackageExcelSchema.BusinessCalendar.COL_CATCH_UP_MAX_DAYS))) {
            target.setCatchUpMaxDays(existing.catchUpMaxDays());
        }
        if (!EmptyValues.hasText(row.get(COL_ENABLED))) {
            target.setEnabled(existing.enabled());
        }
        if (!EmptyValues.hasText(row.get(COL_DESCRIPTION))) {
            target.setDescription(existing.description());
        }
    }

    private static void preserveWindowOptionalValues(
            Map<String, String> row, BatchWindowRow existing, BatchWindowUpsertParam target) {
        if (!EmptyValues.hasText(row.get(ConfigPackageExcelSchema.BatchWindow.COL_END_STRATEGY))) {
            target.setEndStrategy(existing.endStrategy());
        }
        if (!EmptyValues.hasText(row.get(ConfigPackageExcelSchema.BatchWindow.COL_OUT_OF_WINDOW_ACTION))) {
            target.setOutOfWindowAction(existing.outOfWindowAction());
        }
        if (!EmptyValues.hasText(row.get(ConfigPackageExcelSchema.BatchWindow.COL_ALLOW_CROSS_DAY))) {
            target.setAllowCrossDay(existing.allowCrossDay());
        }
        if (!EmptyValues.hasText(row.get(COL_ENABLED))) {
            target.setEnabled(existing.enabled());
        }
        if (!EmptyValues.hasText(row.get(COL_DESCRIPTION))) {
            target.setDescription(existing.description());
        }
    }

    private static BizException invalidParsedRow(String sheetName, List<String> issues) {
        return BizException.of(
                ResultCode.INVALID_ARGUMENT,
                ResultCode.INVALID_ARGUMENT.detailKey(),
                "invalid " + sheetName + " row: " + issues);
    }

    private ApplyStats applyJobs(List<Map<String, String>> rows, ApplyContext ctx) {
        int inserted = 0;
        int updated = 0;
        for (Map<String, String> row : rows) {
            boolean insertedJob = applyJob(row, ctx);
            if (insertedJob) {
                inserted++;
            } else {
                updated++;
            }
        }
        // 逐项失败使用保存点；租户阶段失败时，必须丢弃该租户的全部写入。
        // 等所有 Job 行创建完成后再替换依赖，这样包内向前引用
        for (Map<String, String> row : rows) {
            String jobCode = normalize(row.get(COL_JOB_CODE));
            // 不会受工作簿行顺序影响，且满足规范化关系的外键约束。
            // 旧工作簿只包含标量列。更新时保留空值表示不修改的旧语义；
            boolean dependencyColumnsAreEmpty = !EmptyValues.hasText(row.get(COL_DEPENDS_ON_JOB_CODES))
                    && !EmptyValues.hasText(row.get(COL_DEPENDS_ON_JOB_CODE))
                    && !EmptyValues.hasText(row.get(ConfigPackageExcelSchema.COL_DEPENDS_ON_BIZ_DATE_ALIGNMENTS));
            if (dependencyColumnsAreEmpty) {
                continue;
            }
            List<JobDependencyRuleRequest> dependencies = parseJobDependencyRules(row);
            // 第二阶段：先同步 legacy 单值列（此时包内上游 Job 均已落库），再以完整规则集覆盖。
            jobDefinitionMapper.updateLegacyDependsOnJobCode(
                    ctx.tenantId(),
                    jobCode,
                    EmptyValues.isEmpty(dependencies)
                            ? null
                            : dependencies.getFirst().upstreamJobCode());
            jobDefinitionMapper.deleteDependencies(ctx.tenantId(), jobCode);
            if (EmptyValues.isNotEmpty(dependencies)) {
                jobDefinitionMapper.insertDependencyRules(ctx.tenantId(), jobCode, dependencies);
            }
        }
        return new ApplyStats(inserted, updated);
    }

    private List<String> parseJobDependencies(Map<String, String> row) {
        if (EmptyValues.hasText(row.get(COL_DEPENDS_ON_JOB_CODES))) {
            return splitDependencies(row.get(COL_DEPENDS_ON_JOB_CODES));
        }
        return splitDependencies(row.get(COL_DEPENDS_ON_JOB_CODE));
    }

    private List<JobDependencyRuleRequest> parseJobDependencyRules(Map<String, String> row) {
        List<String> codes = parseJobDependencies(row);
        String configuredAlignments = row.get(ConfigPackageExcelSchema.COL_DEPENDS_ON_BIZ_DATE_ALIGNMENTS);
        List<String> alignments = EmptyValues.hasText(configuredAlignments)
                ? Arrays.stream(configuredAlignments.split(","))
                        .map(String::trim)
                        .filter(EmptyValues::hasText)
                        .toList()
                : List.of();
        return IntStream.range(0, codes.size())
                .mapToObj(index -> {
                    String dependencyCode = codes.get(index);
                    String businessDateAlignment = index < alignments.size() ? alignments.get(index) : "SAME_DAY";
                    return new JobDependencyRuleRequest(dependencyCode, businessDateAlignment);
                })
                .toList();
    }

    private List<String> splitDependencies(String configured) {
        if (!EmptyValues.hasText(configured)) {
            return List.of();
        }
        return Arrays.stream(configured.split(","))
                .map(String::trim)
                .filter(EmptyValues::hasText)
                .distinct()
                .toList();
    }

    private boolean applyJob(Map<String, String> row, ApplyContext ctx) {
        String jobCode = normalize(row.get(COL_JOB_CODE));
        JobDefinitionView existing = jobDefinitionMapper.selectByUniqueKey(ctx.tenantId(), jobCode);
        if (existing == null) {
            insertJob(row, ctx, jobCode);
            return true;
        }
        updateJob(row, ctx, jobCode, existing);
        return false;
    }

    private void insertJob(Map<String, String> row, ApplyContext ctx, String jobCode) {
        JobDefinitionEntity entity = newJobEntity(row, ctx, jobCode);
        jobDefinitionMapper.insert(entity);
        // INSERT 的 SQL 缺省值不会回填 Java 对象,受管 Workflow 必须继承实际落库的时区与模式。
        JobDefinitionView persistedJob = jobDefinitionMapper.selectById(ctx.tenantId(), entity.getId());
        if (persistedJob == null) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.job.definition_not_found");
        }
        singleJobWorkflowProvisioner.provision(persistedJob);
        JobMonitoringPolicyUpsertParam.JobMonitoringPolicyUpsertParamBuilder monitoringPolicyBuilder =
                JobMonitoringPolicyUpsertParam.builder()
                        .tenantId(ctx.tenantId())
                        .jobDefinitionId(entity.getId())
                        .softRuntimeSeconds(monitoringDefaults.getSoftRuntimeSeconds())
                        .softRuntimeSeverity(DEFAULT_MONITORING_SEVERITY);
        boolean startGraceMonitoringEnabled = isStartGraceMonitored(entity);
        int startGraceSeconds = startGraceMonitoringEnabled ? monitoringDefaults.getStartGraceSeconds() : 0;
        monitoringPolicyBuilder.startGraceSeconds(startGraceSeconds);
        monitoringPolicyBuilder.startGraceSeverity(DEFAULT_MONITORING_SEVERITY);
        monitoringPolicyBuilder.completionDeadlineLocalTime(null);
        monitoringPolicyBuilder.completionDeadlineDayOffset(0);
        monitoringPolicyBuilder.dependencyCompletionWindowSeconds(0);
        monitoringPolicyBuilder.completionDeadlineSeverity(DEFAULT_MONITORING_SEVERITY);
        String updatedBy = safeOp(ctx.operatorId());
        monitoringPolicyBuilder.updatedBy(updatedBy);
        JobMonitoringPolicyUpsertParam monitoringPolicy = monitoringPolicyBuilder.build();
        jobDefinitionMapper.upsertJobMonitoringPolicy(monitoringPolicy);
    }

    private JobDefinitionEntity newJobEntity(Map<String, String> row, ApplyContext ctx, String jobCode) {
        JobDefinitionEntity entity = new JobDefinitionEntity();
        entity.setTenantId(ctx.tenantId());
        entity.setJobCode(jobCode);
        entity.setJobName(normalize(row.get(COL_JOB_NAME)));
        entity.setJobType(normalizeEnum(row.get(COL_JOB_TYPE)));
        entity.setBizType(normalize(row.get(COL_BIZ_TYPE)));
        entity.setQueueCode(CodeNormalizer.toConfigFormOrNull(row.get(COL_QUEUE_CODE)));
        entity.setWorkerGroup(CodeNormalizer.toUpperOrNull(row.get(COL_WORKER_GROUP)));
        entity.setScheduleType(normalizeEnum(row.get(COL_SCHEDULE_TYPE)));
        entity.setScheduleExpr(normalize(row.get(COL_SCHEDULE_EXPR)));
        // 依赖列推迟到第二阶段（全部 Job 落库之后）写入：DB 兼容触发器会在写 legacy 列时
        // 立即同步 job_dependency，若在插入阶段写会因"上游行尚未插入"触发外键错误。
        entity.setCalendarCode(CodeNormalizer.toConfigFormOrNull(row.get(COL_CALENDAR_CODE)));
        entity.setWindowCode(CodeNormalizer.toConfigFormOrNull(row.get(COL_WINDOW_CODE)));
        entity.setRetryPolicy(normalizeEnum(row.get(COL_RETRY_POLICY)));
        String retryMaxCountValue = row.get(COL_RETRY_MAX_COUNT);
        Integer retryMaxCount = parseInteger(retryMaxCountValue);
        entity.setRetryMaxCount(retryMaxCount);
        String timeoutSecondsValue = row.get(COL_TIMEOUT_SECONDS);
        Integer timeoutSeconds = parseInteger(timeoutSecondsValue);
        entity.setTimeoutSeconds(timeoutSeconds);
        entity.setPriority(5);
        entity.setShardStrategy(normalizeEnum(row.get(COL_SHARD_STRATEGY)));
        entity.setExecutionMode(resolveExecutionMode(row));
        entity.setWatermarkField(normalize(row.get(COL_WATERMARK_FIELD)));
        entity.setExecutionHandler(normalize(row.get(COL_EXECUTION_HANDLER)));
        String normalizedParamSchema = normalize(row.get(COL_PARAM_SCHEMA));
        String paramSchema = TenantConfigReferenceResolver.normalizeConfigReferences(normalizedParamSchema);
        entity.setParamSchema(paramSchema);
        String normalizedDefaultParams = normalize(row.get(COL_DEFAULT_PARAMS));
        String defaultParams = TenantConfigReferenceResolver.normalizeConfigReferences(normalizedDefaultParams);
        rejectUnresolvedSecretMasks(defaultParams);
        entity.setDefaultParams(defaultParams);
        String enabledValue = row.get(COL_ENABLED);
        boolean enabled = parseBoolean(enabledValue, true);
        entity.setEnabled(enabled);
        entity.setDescription(normalize(row.get(COL_DESCRIPTION)));
        entity.setCreatedBy(safeOp(ctx.operatorId()));
        entity.setUpdatedBy(safeOp(ctx.operatorId()));
        return entity;
    }

    private void updateJob(Map<String, String> row, ApplyContext ctx, String jobCode, JobDefinitionView existing) {
        JobDefinitionMaintenanceUpdateParam param = new JobDefinitionMaintenanceUpdateParam();
        param.setTenantId(ctx.tenantId());
        param.setJobCode(jobCode);
        String mergedJobName = mergeText(row, COL_JOB_NAME, existing.getJobName());
        param.setJobName(mergedJobName);
        String mergedQueueCode = mergeConfigCode(row, COL_QUEUE_CODE, existing.getQueueCode());
        param.setQueueCode(mergedQueueCode);
        String mergedWorkerGroup = mergeWorkerGroup(row, COL_WORKER_GROUP, existing.getWorkerGroup());
        param.setWorkerGroup(mergedWorkerGroup);
        String mergedScheduleExpr = mergeText(row, COL_SCHEDULE_EXPR, existing.getScheduleExpr());
        param.setScheduleExpr(mergedScheduleExpr);
        // legacy 依赖列同样推迟到第二阶段写入，避免更新时上游行尚未落库。
        param.setDependsOnJobCode(existing.getDependsOnJobCode());
        String mergedCalendarCode = mergeConfigCode(row, COL_CALENDAR_CODE, existing.getCalendarCode());
        param.setCalendarCode(mergedCalendarCode);
        String mergedWindowCode = mergeConfigCode(row, COL_WINDOW_CODE, existing.getWindowCode());
        param.setWindowCode(mergedWindowCode);
        String mergedRetryPolicy = mergeEnum(row, COL_RETRY_POLICY, existing.getRetryPolicy());
        param.setRetryPolicy(mergedRetryPolicy);
        Integer mergedRetryMaxCount = mergeInteger(row, COL_RETRY_MAX_COUNT, existing.getRetryMaxCount());
        param.setRetryMaxCount(mergedRetryMaxCount);
        Integer mergedTimeoutSeconds = mergeInteger(row, COL_TIMEOUT_SECONDS, existing.getTimeoutSeconds());
        param.setTimeoutSeconds(mergedTimeoutSeconds);
        param.setPriority(existing.getPriority());
        String mergedShardStrategy = mergeEnum(row, COL_SHARD_STRATEGY, existing.getShardStrategy());
        param.setShardStrategy(mergedShardStrategy);
        String mergedExecutionMode = mergeEnum(row, COL_EXECUTION_MODE, existing.getExecutionMode());
        param.setExecutionMode(mergedExecutionMode);
        String mergedWatermarkField = mergeText(row, COL_WATERMARK_FIELD, existing.getWatermarkField());
        param.setWatermarkField(mergedWatermarkField);
        updateDefaultParams(row, existing, param);
        Boolean enabled = parseBoolean(row.get(COL_ENABLED), existing.getEnabled());
        param.setEnabled(enabled);
        String mergedDescription = mergeText(row, COL_DESCRIPTION, existing.getDescription());
        param.setDescription(mergedDescription);
        String operatorId = safeOp(ctx.operatorId());
        param.setUpdatedBy(operatorId);
        jobDefinitionMapper.updateJobDefinitionMaintenance(param);
    }

    private void updateDefaultParams(
            Map<String, String> row, JobDefinitionView existing, JobDefinitionMaintenanceUpdateParam param) {
        String requestedDefaultParams = normalize(row.get(COL_DEFAULT_PARAMS));
        String defaultParams = TenantConfigReferenceResolver.normalizeConfigReferences(requestedDefaultParams);
        if (!EmptyValues.hasText(defaultParams)) {
            return;
        }
        defaultParams = SecretMasking.preserveMaskedJson(defaultParams, existing.getDefaultParams());
        rejectUnresolvedSecretMasks(defaultParams);
        param.setDefaultParams(defaultParams);
        param.setDefaultParamsSpecified(true);
    }

    private static String mergeText(Map<String, String> row, String key, String currentValue) {
        String requested = normalize(row.get(key));
        return EmptyValues.hasText(requested) ? requested : currentValue;
    }

    private static String mergeEnum(Map<String, String> row, String key, String currentValue) {
        String requested = normalizeEnum(row.get(key));
        return EmptyValues.hasText(requested) ? requested : currentValue;
    }

    private static Integer mergeInteger(Map<String, String> row, String key, Integer currentValue) {
        Integer requested = parseInteger(row.get(key));
        return requested == null ? currentValue : requested;
    }

    private static String mergeConfigCode(Map<String, String> row, String key, String currentValue) {
        String requested = row.get(key);
        return EmptyValues.hasText(requested) ? CodeNormalizer.toConfigFormOrNull(requested) : currentValue;
    }

    private static String mergeWorkerGroup(Map<String, String> row, String key, String currentValue) {
        String requested = row.get(key);
        return EmptyValues.hasText(requested) ? CodeNormalizer.toUpperOrNull(requested) : currentValue;
    }

    private void applyJobMonitoringPolicies(List<Map<String, String>> rows, ApplyContext ctx) {
        for (Map<String, String> row : rows) {
            String jobCode = normalize(row.get(COL_JOB_CODE));
            JobDefinitionView job = jobDefinitionMapper.selectByUniqueKey(ctx.tenantId(), jobCode);
            if (job == null) {
                throw invalidParsedRow(
                        JOB_MONITORING_POLICY_SHEET, List.of("job_code does not exist for tenant: " + jobCode));
            }
            String tenantId = ctx.tenantId();
            Long jobDefinitionId = job.getId();
            Integer softRuntimeSeconds = valueOrExisting(
                    row,
                    COL_SOFT_RUNTIME_SECONDS,
                    job.getSoftRuntimeSeconds(),
                    TenantConfigPackageExcelApplyService::parseNonNegativeMonitoringValue);
            String softRuntimeSeverity = valueOrExisting(
                    row,
                    COL_SOFT_RUNTIME_SEVERITY,
                    job.getSoftRuntimeSeverity(),
                    TenantConfigPackageExcelApplyService::resolveMonitoringSeverity);
            Integer startGraceSeconds = valueOrExisting(
                    row,
                    COL_START_GRACE_SECONDS,
                    job.getStartGraceSeconds(),
                    value -> parseStartGraceSeconds(value, job));
            String startGraceSeverity = valueOrExisting(
                    row,
                    COL_START_GRACE_SEVERITY,
                    job.getStartGraceSeverity(),
                    TenantConfigPackageExcelApplyService::resolveMonitoringSeverity);
            LocalTime completionDeadlineLocalTime = valueOrExisting(
                    row,
                    COL_COMPLETION_DEADLINE_LOCAL_TIME,
                    job.getCompletionDeadlineLocalTime(),
                    TenantConfigPackageExcelApplyService::parseMonitoringTime);
            Integer completionDeadlineDayOffset = valueOrExisting(
                    row,
                    COL_COMPLETION_DEADLINE_DAY_OFFSET,
                    job.getCompletionDeadlineDayOffset(),
                    TenantConfigPackageExcelApplyService::parseNonNegativeMonitoringValue);
            Integer dependencyCompletionWindowSeconds = valueOrExisting(
                    row,
                    COL_DEPENDENCY_COMPLETION_WINDOW_SECONDS,
                    job.getDependencyCompletionWindowSeconds(),
                    TenantConfigPackageExcelApplyService::parseNonNegativeMonitoringValue);
            String completionDeadlineSeverity = valueOrExisting(
                    row,
                    COL_COMPLETION_DEADLINE_SEVERITY,
                    job.getCompletionDeadlineSeverity(),
                    TenantConfigPackageExcelApplyService::resolveMonitoringSeverity);
            String operatorId = safeOp(ctx.operatorId());

            JobMonitoringPolicyUpsertParam param = JobMonitoringPolicyUpsertParam.builder()
                    .tenantId(tenantId)
                    .jobDefinitionId(jobDefinitionId)
                    .softRuntimeSeconds(softRuntimeSeconds)
                    .softRuntimeSeverity(softRuntimeSeverity)
                    .startGraceSeconds(startGraceSeconds)
                    .startGraceSeverity(startGraceSeverity)
                    .completionDeadlineLocalTime(completionDeadlineLocalTime)
                    .completionDeadlineDayOffset(completionDeadlineDayOffset)
                    .dependencyCompletionWindowSeconds(dependencyCompletionWindowSeconds)
                    .completionDeadlineSeverity(completionDeadlineSeverity)
                    .updatedBy(operatorId)
                    .build();
            jobDefinitionMapper.upsertJobMonitoringPolicy(param);
        }
    }

    private void applyWorkflowMonitoringPolicies(
            List<Map<String, String>> rows, Map<String, Long> appliedWorkflowDefIds, ApplyContext ctx) {
        if (EmptyValues.isEmpty(rows)) {
            return;
        }
        workflowMonitoringPolicyMapper.setTenantContext(ctx.tenantId());
        for (Map<String, String> row : rows) {
            String workflowCode = normalize(row.get(COL_WORKFLOW_CODE));
            Integer version = parseInteger(row.get(COL_WORKFLOW_VERSION));
            Long targetDefinitionId = resolveWorkflowMonitoringTargetDefinitionId(
                    ctx.tenantId(), workflowCode, version, appliedWorkflowDefIds);
            if (targetDefinitionId == null) {
                throw invalidParsedRow(
                        WORKFLOW_MONITORING_POLICY_SHEET,
                        List.of("workflow_code + workflow_version does not exist for tenant: " + workflowCode
                                + KEY_SEP_COLON + version));
            }
            WorkflowMonitoringPolicyEntity existing =
                    workflowMonitoringPolicyMapper.selectByDefinition(ctx.tenantId(), targetDefinitionId);
            WorkflowMonitoringPolicyEntity policy = new WorkflowMonitoringPolicyEntity();
            policy.setTenantId(ctx.tenantId());
            policy.setWorkflowDefinitionId(targetDefinitionId);
            policy.setSoftRuntimeSeconds(valueOrExisting(
                    row,
                    COL_SOFT_RUNTIME_SECONDS,
                    existing == null ? 0 : existing.getSoftRuntimeSeconds(),
                    TenantConfigPackageExcelApplyService::parseNonNegativeMonitoringValue));
            policy.setSoftRuntimeSeverity(valueOrExisting(
                    row,
                    COL_SOFT_RUNTIME_SEVERITY,
                    existing == null ? DEFAULT_MONITORING_SEVERITY : existing.getSoftRuntimeSeverity(),
                    TenantConfigPackageExcelApplyService::resolveMonitoringSeverity));
            policy.setStartGraceSeconds(valueOrExisting(
                    row,
                    COL_START_GRACE_SECONDS,
                    existing == null ? 0 : existing.getStartGraceSeconds(),
                    TenantConfigPackageExcelApplyService::parseNonNegativeMonitoringValue));
            policy.setStartGraceSeverity(valueOrExisting(
                    row,
                    COL_START_GRACE_SEVERITY,
                    existing == null ? DEFAULT_MONITORING_SEVERITY : existing.getStartGraceSeverity(),
                    TenantConfigPackageExcelApplyService::resolveMonitoringSeverity));
            policy.setCompletionDeadlineLocalTime(valueOrExisting(
                    row,
                    COL_COMPLETION_DEADLINE_LOCAL_TIME,
                    existing == null ? null : existing.getCompletionDeadlineLocalTime(),
                    value -> parseMonitoringTime(value, WORKFLOW_MONITORING_POLICY_SHEET)));
            policy.setCompletionDeadlineDayOffset(valueOrExisting(
                    row,
                    COL_COMPLETION_DEADLINE_DAY_OFFSET,
                    existing == null ? 0 : existing.getCompletionDeadlineDayOffset(),
                    TenantConfigPackageExcelApplyService::parseNonNegativeMonitoringValue));
            policy.setCompletionDeadlineSeverity(valueOrExisting(
                    row,
                    COL_COMPLETION_DEADLINE_SEVERITY,
                    existing == null ? DEFAULT_MONITORING_SEVERITY : existing.getCompletionDeadlineSeverity(),
                    TenantConfigPackageExcelApplyService::resolveMonitoringSeverity));
            workflowMonitoringPolicyMapper.upsert(policy);
        }
    }

    private Long resolveWorkflowMonitoringTargetDefinitionId(
            String tenantId, String workflowCode, Integer sourceVersion, Map<String, Long> appliedWorkflowDefIds) {
        if (sourceVersion != null) {
            String sourceKey = workflowCode + KEY_SEP_COLON + sourceVersion;
            Long mappedDefId = appliedWorkflowDefIds.get(sourceKey);
            if (mappedDefId != null) {
                return mappedDefId;
            }
        }
        // 未在本包同步导入该工作流定义时，回退至租户内最新定义（与 applyWorkflow 定位策略保持一致），找不到再按显式版本查。
        WorkflowDefinitionEntity latest = workflowDefinitionMapper.selectLatestByCode(tenantId, workflowCode);
        if (latest != null) {
            return latest.getId();
        }
        if (sourceVersion != null) {
            WorkflowDefinitionEntity exact =
                    workflowDefinitionMapper.selectByUniqueKey(tenantId, workflowCode, sourceVersion);
            if (exact != null) {
                return exact.getId();
            }
        }
        return null;
    }

    private static <T> T valueOrExisting(
            Map<String, String> row, String key, T existingValue, Function<String, T> parser) {
        if (!row.containsKey(key)) {
            return existingValue;
        }
        String rawValue = row.get(key);
        return parser.apply(rawValue);
    }

    private static Integer parseNonNegativeMonitoringValue(String value) {
        Integer parsed = parseInteger(value);
        return parsed == null ? 0 : parsed;
    }

    private int parseStartGraceSeconds(String value, JobDefinitionView job) {
        Integer configured = parseInteger(value);
        if (configured != null) {
            return configured;
        }
        return isStartGraceMonitored(job) ? monitoringDefaults.getStartGraceSeconds() : 0;
    }

    private boolean isStartGraceMonitored(JobDefinitionEntity entity) {
        return "CRON".equals(entity.getScheduleType()) || EmptyValues.hasText(entity.getDependsOnJobCode());
    }

    private static LocalTime parseMonitoringTime(String value) {
        return parseMonitoringTime(value, JOB_MONITORING_POLICY_SHEET);
    }

    private static LocalTime parseMonitoringTime(String value, String sheetName) {
        String normalized = normalize(value);
        if (!EmptyValues.hasText(normalized)) {
            return null;
        }
        try {
            return LocalTime.parse(normalized, DateTimeFormatter.ofPattern("HH:mm"));
        } catch (DateTimeParseException exception) {
            throw invalidParsedRow(
                    sheetName, List.of(COL_COMPLETION_DEADLINE_LOCAL_TIME + " must use HH:mm (00:00-23:59)"));
        }
    }

    private static String resolveMonitoringSeverity(String severity) {
        String normalized = normalizeEnum(severity);
        return EmptyValues.hasText(normalized) ? normalized : DEFAULT_MONITORING_SEVERITY;
    }

    private static String resolveExecutionMode(Map<String, String> row) {
        String value = normalizeEnum(row.get(COL_EXECUTION_MODE));
        return EmptyValues.hasText(value) ? value : "FULL";
    }

    private ApplyStats applyChannels(List<Map<String, String>> rows, ApplyContext ctx) {
        int inserted = 0;
        int updated = 0;
        for (Map<String, String> row : rows) {
            String code = normalize(row.get(COL_CHANNEL_CODE));
            FileChannelConfigQueryView existing = fileChannelConfigMapper.selectByUniqueKey(ctx.tenantId(), code);
            Map<String, String> values = mergeExistingValues(
                    row, existing == null ? null : existing.toMap(), ConfigPackageExcelSchema.FileChannel.COLUMNS);
            FileChannelConfigUpsertParam param = new FileChannelConfigUpsertParam();
            param.setTenantId(ctx.tenantId());
            param.setChannelCode(code);
            param.setChannelName(normalize(values.get(COL_CHANNEL_NAME)));
            param.setChannelType(normalizeEnum(values.get(COL_CHANNEL_TYPE)));
            param.setTargetEndpoint(normalize(values.get(ConfigPackageExcelSchema.FileChannel.COL_TARGET_ENDPOINT)));
            param.setAuthType(normalizeEnum(values.get(COL_AUTH_TYPE)));
            String configJson = values.get(COL_CONFIG_JSON);
            if (!EmptyValues.hasText(configJson)) {
                if (existing == null && !"NONE".equals(param.getAuthType())) {
                    throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.config_package.channel_config_required");
                }
                configJson = "{}";
            }
            param.setConfigJson(configJson);
            param.setReceiptPolicy(normalizeEnum(values.get(COL_RECEIPT_POLICY)));
            String timeoutSecondsValue = values.get(COL_TIMEOUT_SECONDS);
            Integer timeoutSeconds = parseInteger(timeoutSecondsValue);
            param.setTimeoutSeconds(timeoutSeconds);
            String enabledValue = values.get(COL_ENABLED);
            boolean enabled = parseBoolean(enabledValue, true);
            param.setEnabled(enabled);
            param.setCreatedBy(safeOp(ctx.operatorId()));
            param.setUpdatedBy(safeOp(ctx.operatorId()));
            fileChannelConfigMapper.upsertFileChannelConfig(param);
            if (existing == null) {
                inserted++;
            } else {
                updated++;
            }
        }
        return new ApplyStats(inserted, updated);
    }

    private ApplyStats applyFileTemplates(List<Map<String, String>> rows, ApplyContext ctx) {
        int inserted = 0;
        int updated = 0;
        for (Map<String, String> row : rows) {
            List<String> issues = new ArrayList<>();
            int rowNo = excelRowNo(row, 0);
            TemplateRow template = FileTemplateExcelRowParser.parseRow(ctx.tenantId(), rowNo, row, issues);
            if (EmptyValues.isNotEmpty(issues)) {
                throw BizException.of(
                        ResultCode.INVALID_ARGUMENT,
                        ResultCode.INVALID_ARGUMENT.detailKey(),
                        "invalid file_template_config row: " + issues);
            }
            FileTemplateConfigQueryView existing = fileTemplateConfigMapper.selectByUniqueKeyForUpdate(
                    ctx.tenantId(), template.templateCode(), template.version());
            Map<String, String> values = mergeExistingValues(
                    row, existing == null ? null : existing.toMap(), ConfigPackageExcelSchema.FileTemplate.COLUMNS);
            template = FileTemplateExcelRowParser.parseRow(ctx.tenantId(), rowNo, values, issues);
            FileTemplateConfigUpsertParam templateParam =
                    FileTemplateExcelRowParser.toUpsertParam(ctx.tenantId(), template, ctx.operatorId());
            String exportRef = existing == null ? null : existing.exportDataRef();
            if (existing != null) {
                FileTemplateConfigUpsertParam.PluginRefs pluginRefs = new FileTemplateConfigUpsertParam.PluginRefs();
                pluginRefs.setExportDataRef(exportRef);
                pluginRefs.setLoadTargetRef(existing.loadTargetRef());
                templateParam.setPluginRefs(pluginRefs);
            }
            ExportTemplatePagination.Issue issue = ExportTemplatePagination.issue(
                    template.templateType(),
                    exportRef,
                    template.queryParamSchemaJson(),
                    template.defaultQuerySql(),
                    template.enabled(),
                    existing);
            if (issue != null) {
                throw BizException.of(
                        ResultCode.INVALID_ARGUMENT,
                        "error.file_template.export_workbook_row",
                        FILE_TEMPLATE_SHEET,
                        rowNo,
                        issue.column(),
                        issue.workbookMessage());
            }
            ImportEncryptTypeValidation.validate(fileTemplateConfigMapper, ctx.tenantId(), templateParam);
            fileTemplateConfigMapper.upsertFileTemplateConfig(templateParam);
            if (existing == null) {
                inserted++;
            } else {
                updated++;
            }
        }
        return new ApplyStats(inserted, updated);
    }

    private ApplyStats applyWorkflows(
            List<Map<String, String>> defRows,
            List<Map<String, String>> nodeRows,
            List<Map<String, String>> edgeRows,
            Map<String, Long> appliedWorkflowDefIds,
            ApplyContext ctx) {
        Map<String, List<Map<String, String>>> nodesByWf = nodeRows.stream()
                .collect(Collectors.groupingBy(r ->
                        normalize(r.get(COL_WORKFLOW_CODE)) + KEY_SEP_COLON + normalize(r.get(COL_WORKFLOW_VERSION))));
        Map<String, List<Map<String, String>>> edgesByWf = edgeRows.stream()
                .collect(Collectors.groupingBy(r ->
                        normalize(r.get(COL_WORKFLOW_CODE)) + KEY_SEP_COLON + normalize(r.get(COL_WORKFLOW_VERSION))));
        WorkflowGraphRows graphRows = new WorkflowGraphRows(nodesByWf, edgesByWf);
        int inserted = 0;
        int updated = 0;
        for (Map<String, String> row : defRows) {
            if (applyWorkflow(row, graphRows, appliedWorkflowDefIds, ctx)) {
                inserted++;
            } else {
                updated++;
            }
        }
        return new ApplyStats(inserted, updated);
    }

    private record WorkflowGraphRows(
            Map<String, List<Map<String, String>>> nodesByWorkflow,
            Map<String, List<Map<String, String>>> edgesByWorkflow) {}

    private boolean applyWorkflow(
            Map<String, String> row,
            WorkflowGraphRows graphRows,
            Map<String, Long> appliedWorkflowDefIds,
            ApplyContext ctx) {
        String sourceWorkflowCode = normalize(row.get(COL_WORKFLOW_CODE));
        String sourceVersionText = normalize(row.get(COL_VERSION));
        int sourceVersion = Integer.parseInt(sourceVersionText);
        String singleJobCode = normalize(row.get(COL_SINGLE_JOB_CODE));
        JobDefinitionView singleJob = EmptyValues.hasText(singleJobCode)
                ? jobDefinitionMapper.selectByUniqueKey(ctx.tenantId(), singleJobCode)
                : null;
        if (EmptyValues.hasText(singleJobCode) && singleJob == null) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.job.definition_not_found");
        }
        WorkflowDefinitionEntity existing =
                workflowDefinitionMapper.selectLatestByCode(ctx.tenantId(), sourceWorkflowCode);
        if (existing == null) {
            existing = workflowDefinitionMapper.selectByUniqueKey(ctx.tenantId(), sourceWorkflowCode, sourceVersion);
        }
        if (existing == null && singleJob != null) {
            existing = workflowDefinitionMapper.selectBySingleJobDefinitionId(ctx.tenantId(), singleJob.getId());
        }
        boolean existingSingleJobBindingWouldChange =
                existing != null && singleJob != null && !singleJob.getId().equals(existing.getSingleJobDefinitionId());
        if (existingSingleJobBindingWouldChange) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.workflow.single_job_relation_conflict");
        }
        String targetWorkflowCode = existing == null ? sourceWorkflowCode : existing.getWorkflowCode();
        int currentVersion = existing == null ? sourceVersion : existing.getVersion();
        WorkflowDefinitionUpsertParam defParam = new WorkflowDefinitionUpsertParam();
        defParam.setTenantId(ctx.tenantId());
        defParam.setWorkflowCode(targetWorkflowCode);
        defParam.setVersion(currentVersion);
        populateWorkflowDefinitionFields(defParam, row, existing, singleJob, ctx.operatorId());
        if (existing != null) {
            String existingCalendarCode = CodeNormalizer.toConfigFormOrNull(existing.getCalendarCode());
            String requestedCalendarCode = CodeNormalizer.toConfigFormOrNull(defParam.getCalendarCode());
            boolean calendarCodeChanged = !Objects.equals(existingCalendarCode, requestedCalendarCode);
            if (calendarCodeChanged
                    && workflowDefinitionMapper.hasCalendarScopedExpectations(ctx.tenantId(), existing.getId())) {
                throw BizException.of(ResultCode.STATE_CONFLICT, "error.workflow.calendar_has_expectations");
            }
        }
        if (existing == null) {
            workflowDefinitionMapper.upsertWorkflowDefinition(defParam);
        } else {
            updateWorkflowVersion(row, ctx, existing, currentVersion, defParam);
        }

        WorkflowDefinitionEntity saved = existing == null
                ? workflowDefinitionMapper.selectByUniqueKey(ctx.tenantId(), targetWorkflowCode, currentVersion)
                : existing;
        if (saved == null || saved.getId() == null) {
            return existing == null;
        }
        Long defId = saved.getId();
        String wfKey = sourceWorkflowCode + KEY_SEP_COLON + sourceVersion;
        appliedWorkflowDefIds.put(wfKey, defId);
        applyWfNodes(ctx.tenantId(), defId, graphRows.nodesByWorkflow().getOrDefault(wfKey, List.of()));
        applyWfEdges(ctx.tenantId(), defId, graphRows.edgesByWorkflow().getOrDefault(wfKey, List.of()));
        cacheInvalidationService.evictWorkflowDefinition(ctx.tenantId(), targetWorkflowCode);
        int snapshotVersion = existing == null ? currentVersion : currentVersion + 1;
        appendAppliedWorkflowSnapshot(ctx, defId, targetWorkflowCode, snapshotVersion, defParam);
        return existing == null;
    }

    private void updateWorkflowVersion(
            Map<String, String> row,
            ApplyContext ctx,
            WorkflowDefinitionEntity existing,
            int currentVersion,
            WorkflowDefinitionUpsertParam defParam) {
        WorkflowDefinitionVersionUpdateParam versionedUpdate = WorkflowDefinitionVersionUpdateParam.builder()
                .tenantId(ctx.tenantId())
                .id(existing.getId())
                .expectedVersion(currentVersion)
                .workflowName(defParam.getWorkflowName())
                .workflowType(defParam.getWorkflowType())
                .enabled(defParam.getEnabled())
                // 只有配置包显式提供开关列时才改定时开关；省略时交给显式启停入口，避免覆盖并发暂停。
                .scheduleEnabled(
                        EmptyValues.hasText(row.get(COL_SCHEDULE_ENABLED)) ? defParam.getScheduleEnabled() : null)
                .scheduleType(defParam.getScheduleType())
                .scheduleExpr(defParam.getScheduleExpr())
                .timezone(defParam.getTimezone())
                .triggerMode(defParam.getTriggerMode())
                .calendarCode(defParam.getCalendarCode())
                .dependsOnJobCode(defParam.getDependsOnJobCode())
                .description(defParam.getDescription())
                .build();
        int rows = workflowDefinitionMapper.updateAndBumpVersion(versionedUpdate);
        if (rows == 0) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.workflow.definition_version_conflict");
        }
    }

    /** 节点与边应用完成后再写版本快照，保证审批和运行读取到同一份完整定义。 */
    private void appendAppliedWorkflowSnapshot(
            ApplyContext ctx,
            Long defId,
            String targetWorkflowCode,
            int snapshotVersion,
            WorkflowDefinitionUpsertParam defParam) {
        WorkflowDefinitionSaveRequest snapshot = new WorkflowDefinitionSaveRequest();
        snapshot.setTenantId(ctx.tenantId());
        snapshot.setWorkflowCode(targetWorkflowCode);
        snapshot.setWorkflowName(defParam.getWorkflowName());
        snapshot.setWorkflowType(defParam.getWorkflowType());
        snapshot.setEnabled(defParam.getEnabled());
        snapshot.setScheduleType(defParam.getScheduleType());
        snapshot.setScheduleExpr(defParam.getScheduleExpr());
        snapshot.setTimezone(defParam.getTimezone());
        snapshot.setTriggerMode(defParam.getTriggerMode());
        snapshot.setCalendarCode(defParam.getCalendarCode());
        snapshot.setDependsOnJobCode(defParam.getDependsOnJobCode());
        WorkflowVersionSnapshotCommand snapshotCommand = WorkflowVersionSnapshotCommand.builder()
                .tenantId(ctx.tenantId())
                .definitionId(defId)
                .workflowCode(targetWorkflowCode)
                .version(snapshotVersion)
                .body(snapshot)
                .scheduleEnabled(defParam.getScheduleEnabled())
                .savedBy(ctx.operatorId())
                .build();
        workflowWriteSupport.appendVersionSnapshot(snapshotCommand);
    }

    private static Long singleJobDefinitionId(JobDefinitionView singleJob, WorkflowDefinitionEntity existing) {
        if (singleJob != null) {
            return singleJob.getId();
        }
        if (existing == null) {
            return null;
        }
        return existing.getSingleJobDefinitionId();
    }

    /** 省略列沿用当前定义，显式列按本次配置包值写入；不在字段装配阶段修改图或版本。 */
    private void populateWorkflowDefinitionFields(
            WorkflowDefinitionUpsertParam defParam,
            Map<String, String> row,
            WorkflowDefinitionEntity existing,
            JobDefinitionView singleJob,
            String operatorId) {
        String currentWorkflowName = existing == null ? null : existing.getWorkflowName();
        String workflowName = mergeText(row, COL_WORKFLOW_NAME, currentWorkflowName);
        defParam.setWorkflowName(workflowName);
        String currentWorkflowType = existing == null ? null : existing.getWorkflowType();
        String workflowType = mergeEnum(row, COL_WORKFLOW_TYPE, currentWorkflowType);
        defParam.setWorkflowType(workflowType);

        String requestedEnabled = row.get(COL_ENABLED);
        boolean currentEnabled = existing == null || existing.getEnabled();
        boolean enabled = parseBoolean(requestedEnabled, currentEnabled);
        defParam.setEnabled(enabled);

        Long workflowDefinitionId = singleJobDefinitionId(singleJob, existing);
        defParam.setSingleJobDefinitionId(workflowDefinitionId);

        String requestedScheduleEnabled = row.get(COL_SCHEDULE_ENABLED);
        boolean currentScheduleEnabled = existing != null && Boolean.TRUE.equals(existing.getScheduleEnabled());
        boolean scheduleEnabled = parseBoolean(requestedScheduleEnabled, currentScheduleEnabled);
        defParam.setScheduleEnabled(scheduleEnabled);

        String currentScheduleType = existing == null ? "MANUAL" : existing.getScheduleType();
        String scheduleType = mergeEnum(row, COL_SCHEDULE_TYPE, currentScheduleType);
        defParam.setScheduleType(scheduleType);
        String currentScheduleExpr = existing == null ? null : existing.getScheduleExpr();
        String scheduleExpr = mergeText(row, COL_SCHEDULE_EXPR, currentScheduleExpr);
        defParam.setScheduleExpr(scheduleExpr);
        String currentTimezone = existing == null ? CommonConstants.DEFAULT_TIMEZONE_ID : existing.getTimezone();
        String timezone = mergeText(row, COL_TIMEZONE, currentTimezone);
        defParam.setTimezone(timezone);
        String currentTriggerMode = existing == null ? "MANUAL" : existing.getTriggerMode();
        String triggerMode = mergeEnum(row, COL_TRIGGER_MODE, currentTriggerMode);
        defParam.setTriggerMode(triggerMode);
        String currentCalendarCode = existing == null ? null : existing.getCalendarCode();
        String mergedCalendarCode = mergeText(row, COL_CALENDAR_CODE, currentCalendarCode);
        String calendarCode = CodeNormalizer.toConfigFormOrNull(mergedCalendarCode);
        defParam.setCalendarCode(calendarCode);
        String currentDependsOnJobCode = existing == null ? null : existing.getDependsOnJobCode();
        String dependsOnJobCode = mergeText(row, COL_DEPENDS_ON_JOB_CODE, currentDependsOnJobCode);
        defParam.setDependsOnJobCode(dependsOnJobCode);
        String currentDescription = existing == null ? null : existing.getDescription();
        String description = mergeText(row, COL_DESCRIPTION, currentDescription);
        defParam.setDescription(description);
        String createdBy = safeOp(operatorId);
        defParam.setCreatedBy(createdBy);
        String updatedBy = safeOp(operatorId);
        defParam.setUpdatedBy(updatedBy);
    }

    private void applyWfNodes(String tenantId, Long defId, List<Map<String, String>> nodes) {
        for (Map<String, String> node : nodes) {
            String nodeCode = normalize(node.get(COL_NODE_CODE));
            WorkflowNodeEntity existing = workflowNodeMapper.selectByUniqueKey(defId, nodeCode);
            Map<String, String> values = mergeExistingValues(
                    node, workflowNodeValues(existing), ConfigPackageExcelSchema.WorkflowNode.COLUMNS);
            WorkflowNodeUpsertParam p = new WorkflowNodeUpsertParam();
            p.setTenantId(tenantId);
            p.setWorkflowDefinitionId(defId);
            p.setNodeCode(normalize(node.get(COL_NODE_CODE)));
            p.setNodeName(mergeText(
                    values,
                    COL_NODE_NAME,
                    existing == null ? null : existing.getNodeName())); // empty-check: allow - Sonar S2259
            p.setNodeType(mergeEnum(
                    values,
                    COL_NODE_TYPE,
                    existing == null ? null : existing.getNodeType())); // empty-check: allow - Sonar S2259
            p.setRelatedJobCode(mergeText(
                    values,
                    COL_RELATED_JOB_CODE,
                    existing == null // empty-check: allow - Sonar S2259
                            ? null
                            : existing.getRelatedJobCode())); // empty-check: allow - Sonar S2259
            p.setWorkerGroup(mergeWorkerGroup(
                    values,
                    COL_WORKER_GROUP,
                    existing == null ? null : existing.getWorkerGroup())); // empty-check: allow - Sonar S2259
            p.setWindowCode(mergeConfigCode(
                    values,
                    COL_WINDOW_CODE,
                    existing == null ? null : existing.getWindowCode())); // empty-check: allow - Sonar S2259
            p.setNodeOrder(mergeInteger(
                    values,
                    COL_NODE_ORDER,
                    existing == null ? null : existing.getNodeOrder())); // empty-check: allow - Sonar S2259
            p.setRetryPolicy(mergeEnum(
                    values,
                    COL_RETRY_POLICY,
                    existing == null ? null : existing.getRetryPolicy())); // empty-check: allow - Sonar S2259
            p.setRetryMaxCount(mergeInteger(
                    values,
                    COL_RETRY_MAX_COUNT,
                    existing == null // empty-check: allow - Sonar S2259
                            ? null
                            : existing.getRetryMaxCount())); // empty-check: allow - Sonar S2259
            p.setTimeoutSeconds(mergeInteger(
                    values,
                    COL_TIMEOUT_SECONDS,
                    existing == null // empty-check: allow - Sonar S2259
                            ? null
                            : existing.getTimeoutSeconds())); // empty-check: allow - Sonar S2259
            String requestedNodeParams = values.get(COL_NODE_PARAMS);
            String existingNodeParams = existing == null ? null : existing.getNodeParams();
            String mergedNodeParams = mergeNodeParams(requestedNodeParams, existingNodeParams);
            String normalizedNodeParams = TenantConfigReferenceResolver.normalizeConfigReferences(mergedNodeParams);
            FileArrivalChannelNodeValidation.validate(p.getNodeType(), normalizedNodeParams);
            p.setNodeParams(normalizedNodeParams); // empty-check: allow - Sonar S2259
            String configuredEnabled = values.get(COL_ENABLED);
            boolean existingEnabled = existing == null || existing.getEnabled();
            p.setEnabled(parseBoolean(configuredEnabled, existingEnabled)); // empty-check: allow - Sonar S2259
            p.setCrossDayDependencies(
                    existing == null // empty-check: allow - Sonar S2259
                            ? null
                            : existing.getCrossDayDependencies()); // empty-check: allow - Sonar S2259
            p.setCrossDayDependencyTimeoutSeconds(
                    existing == null // empty-check: allow - Sonar S2259
                            ? null
                            : existing.getCrossDayDependencyTimeoutSeconds()); // empty-check: allow - Sonar S2259
            workflowNodeMapper.upsertWorkflowNode(p);
        }
    }

    private void applyWfEdges(String tenantId, Long defId, List<Map<String, String>> edges) {
        for (Map<String, String> edge : edges) {
            String fromNodeCode = normalize(edge.get(COL_FROM_NODE_CODE));
            String toNodeCode = normalize(edge.get(COL_TO_NODE_CODE));
            String edgeType = normalizeEnum(edge.get(COL_EDGE_TYPE));
            WorkflowEdgeEntity existing = workflowEdgeMapper.selectByUniqueKey(
                    defId, fromNodeCode, toNodeCode, EmptyValues.hasText(edgeType) ? edgeType : "SUCCESS");
            Map<String, String> values = mergeExistingValues(
                    edge, workflowEdgeValues(existing), ConfigPackageExcelSchema.WorkflowEdge.COLUMNS);
            WorkflowEdgeUpsertParam p = new WorkflowEdgeUpsertParam();
            p.setTenantId(tenantId);
            p.setWorkflowDefinitionId(defId);
            p.setFromNodeCode(fromNodeCode);
            p.setToNodeCode(toNodeCode);
            p.setEdgeType(mergeEnum(
                    values,
                    COL_EDGE_TYPE,
                    existing == null ? null : existing.getEdgeType())); // empty-check: allow - Sonar S2259
            p.setConditionExpr(mergeText(
                    values,
                    COL_CONDITION_EXPR,
                    existing == null // empty-check: allow - Sonar S2259
                            ? null
                            : existing.getConditionExpr())); // empty-check: allow - Sonar S2259
            String configuredEnabled = values.get(COL_ENABLED);
            boolean existingEnabled = existing == null || existing.getEnabled();
            p.setEnabled(parseBoolean(configuredEnabled, existingEnabled)); // empty-check: allow - Sonar S2259
            workflowEdgeMapper.upsertWorkflowEdge(p);
        }
    }

    private static Map<String, Object> workflowNodeValues(WorkflowNodeEntity node) {
        if (node == null) { // empty-check: allow - Sonar S2259
            return Map.of();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(COL_NODE_CODE, node.getNodeCode());
        values.put(COL_NODE_NAME, node.getNodeName());
        values.put(COL_NODE_TYPE, node.getNodeType());
        values.put(COL_RELATED_JOB_CODE, node.getRelatedJobCode());
        values.put(COL_WORKER_GROUP, node.getWorkerGroup());
        values.put(COL_WINDOW_CODE, node.getWindowCode());
        values.put(COL_NODE_ORDER, node.getNodeOrder());
        values.put(COL_RETRY_POLICY, node.getRetryPolicy());
        values.put(COL_RETRY_MAX_COUNT, node.getRetryMaxCount());
        values.put(COL_TIMEOUT_SECONDS, node.getTimeoutSeconds());
        values.put(COL_NODE_PARAMS, node.getNodeParams());
        values.put(COL_ENABLED, node.getEnabled());
        return values;
    }

    private static Map<String, Object> workflowEdgeValues(WorkflowEdgeEntity edge) {
        if (edge == null) { // empty-check: allow - Sonar S2259
            return Map.of();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(COL_FROM_NODE_CODE, edge.getFromNodeCode());
        values.put(COL_TO_NODE_CODE, edge.getToNodeCode());
        values.put(COL_EDGE_TYPE, edge.getEdgeType());
        values.put(COL_CONDITION_EXPR, edge.getConditionExpr());
        values.put(COL_ENABLED, edge.getEnabled());
        return values;
    }

    private static Map<String, String> mergeExistingValues(
            Map<String, String> incoming, @Nullable Map<String, ?> existing, List<String> columns) {
        Map<String, String> merged = new LinkedHashMap<>(incoming);
        if (existing == null) { // empty-check: allow - Sonar S2259
            return merged;
        }
        for (String column : columns) {
            String value = incoming.get(column);
            if (EmptyValues.hasText(value)) {
                continue;
            }
            Object current = existing.get(column);
            if (current == null) {
                current = existing.get(toDatabaseColumn(column));
            }
            if (current != null) {
                merged.put(
                        column,
                        current instanceof Map<?, ?> || current instanceof List<?>
                                ? JsonUtils.toJson(current)
                                : current.toString());
            }
        }
        return merged;
    }

    private static String mergeNodeParams(String incoming, String stored) {
        if (!EmptyValues.hasText(incoming)) {
            return stored;
        }
        String merged = SecretMasking.preserveMaskedJson(incoming, stored);
        rejectUnresolvedSecretMasks(merged);
        return merged;
    }

    private static void rejectUnresolvedSecretMasks(String json) {
        if (SecretMasking.containsMaskedSensitiveValue(json)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.config.masked_secret_requires_value");
        }
    }

    private static String toDatabaseColumn(String column) {
        StringBuilder result = new StringBuilder(column.length() + 4);
        for (int i = 0; i < column.length(); i++) {
            char current = column.charAt(i);
            if (Character.isUpperCase(current)) {
                result.append('_').append(Character.toLowerCase(current));
            } else {
                result.append(current);
            }
        }
        return result.toString();
    }

    private record ApplyStats(int inserted, int updated) {}
}
