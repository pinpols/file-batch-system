package io.github.pinpols.batch.console.infrastructure.config;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.Nullables;
import io.github.pinpols.batch.console.application.config.ConfigBatchOperationContext;
import io.github.pinpols.batch.console.application.config.ConsoleConfigCacheInvalidationService;
import io.github.pinpols.batch.console.application.contract.request.config.TenantConfigBatchInitRequest;
import io.github.pinpols.batch.console.application.contract.request.config.TenantConfigBatchInitRequest.InitMode;
import io.github.pinpols.batch.console.application.contract.request.config.TenantConfigBatchInitRequest.JobDefinitionSpec;
import io.github.pinpols.batch.console.application.contract.response.config.TenantConfigBatchInitResponse.ItemStats;
import io.github.pinpols.batch.console.application.contract.response.config.TenantConfigBatchInitResponse.TenantInitResult;
import io.github.pinpols.batch.console.domain.config.mapper.ConfigBatchOperationMapper;
import io.github.pinpols.batch.console.domain.config.param.ConfigBatchTargetReceiptInsertParam;
import io.github.pinpols.batch.console.infrastructure.config.DefaultConsoleTenantConfigInitApplicationService.StrictBundleAbortedException;
import io.github.pinpols.batch.console.infrastructure.config.TenantConfigInitApplyHandlers.ApplyContext;

/**
 * 单租户配置包事务执行器。
 *
 * <p>跨租户批处理不能共享一个事务：某个租户 strict 回滚时，其他租户已经完成的初始化必须保留。显式跨 Bean 调用同时避免依赖 self-injection
 * 才能激活事务代理。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class TenantConfigInitTenantExecutor {

    private final TenantConfigInitApplyHandlers applyHandlers;
    private final ConsoleConfigCacheInvalidationService cacheInvalidationService;
    private final ConfigBatchOperationMapper operationMapper;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    TenantInitResult execute(String tenantId, TenantConfigBatchInitRequest request, String operator, boolean dryRun) {
        return applyWithinTransaction(tenantId, request, operator, dryRun);
    }

    /** 成功结果与目标变更共同提交；返回失败时事务由执行逻辑标记回滚。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    TenantInitResult executeRecoverable(
            String tenantId,
            TenantConfigBatchInitRequest request,
            String operator,
            ConfigBatchOperationContext context,
            int targetOrdinal) {
        TenantInitResult result = applyWithinTransaction(tenantId, request, operator, false);
        if (result.success()) {
            insertReceipt(context, targetOrdinal, tenantId, result);
        }
        return result;
    }

    /** 目标事务确认回滚后，独立保存失败结果。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void recordRolledBack(
            ConfigBatchOperationContext context, int targetOrdinal, String tenantId, TenantInitResult result) {
        insertReceipt(context, targetOrdinal, tenantId, result);
    }

    private void insertReceipt(
            ConfigBatchOperationContext context, int targetOrdinal, String tenantId, TenantInitResult result) {
        operationMapper.setTenantContext(tenantId);
        String resultJson = JsonUtils.toJson(result);
        ConfigBatchTargetReceiptInsertParam params = new ConfigBatchTargetReceiptInsertParam(
                context.auditTenantId(), context.operationId(), targetOrdinal, tenantId, resultJson);
        if (operationMapper.insertReceipt(params) != 1) {
            throw new IllegalStateException("目标配置回执写入失败");
        }
    }

    TenantInitResult applyWithinTransaction(
            String tenantId, TenantConfigBatchInitRequest request, String operator, boolean dryRun) {
        applyHandlers.bindTenantContext(tenantId);
        InitMode mode = Nullables.coalesce(request.getMode(), InitMode.SKIP_EXISTING);
        ApplyContext ctx = new ApplyContext(tenantId, mode, operator, dryRun);
        AppliedConfiguration applied;
        try {
            applied = applyConfiguration(request, ctx, tenantId, dryRun);
        } catch (Exception ex) {
            log.warn(
                    "[TenantConfigBatchInit] failed for tenant={}: {}",
                    LogSanitizer.value(tenantId),
                    SwallowedExceptionLogger.summary(ex));
            // 拒绝闭合环路的那条边，严格模式会回滚该租户事务。
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            String failureMessage = TenantConfigFailureMessages.forFailure(ex);
            return TenantInitResult.failed(tenantId, failureMessage);
        }
        requireStrictSuccess(request.isStrict(), tenantId, applied);
        invalidateRuntimeCaches(
                tenantId,
                dryRun,
                new ItemStatsBundle(
                        applied.jobStats(),
                        applied.workflowStats(),
                        applied.windowStats(),
                        applied.calendarStats(),
                        applied.quotaStats(),
                        applied.queueStats()),
                !EmptyValues.isEmpty(applied.jobSpecs()));
        return successfulTenantInit(tenantId, applied);
    }

    private void requireStrictSuccess(boolean strict, String tenantId, AppliedConfiguration applied) {
        if (strict) {
            int totalFailed = applied.jobStats().failed()
                    + applied.workflowStats().failed()
                    + applied.channelStats().failed()
                    + applied.templateStats().failed()
                    + applied.queueStats().failed()
                    + applied.windowStats().failed()
                    + applied.calendarStats().failed()
                    + applied.quotaStats().failed()
                    + applied.alertStats().failed();
            if (totalFailed > 0) {
                throw new StrictBundleAbortedException(
                        "strict bundle aborted: " + totalFailed + " spec(s) failed for tenant=" + tenantId);
            }
        }
    }

    private TenantInitResult successfulTenantInit(String tenantId, AppliedConfiguration applied) {
        return TenantInitResult.builder()
                .tenantId(tenantId)
                .success(true)
                .errorMessage(null)
                .jobDefinitions(applied.jobStats())
                .workflowDefinitions(applied.workflowStats())
                .fileChannels(applied.channelStats())
                .fileTemplates(applied.templateStats())
                .resourceQueues(applied.queueStats())
                .batchWindows(applied.windowStats())
                .businessCalendars(applied.calendarStats())
                .quotaPolicies(applied.quotaStats())
                .alertRoutings(applied.alertStats())
                .build();
    }

    private record AppliedConfiguration(
            ItemStats jobStats,
            ItemStats workflowStats,
            ItemStats channelStats,
            ItemStats templateStats,
            ItemStats queueStats,
            ItemStats windowStats,
            ItemStats calendarStats,
            ItemStats quotaStats,
            ItemStats alertStats,
            List<JobDefinitionSpec> jobSpecs) {}

    private AppliedConfiguration applyConfiguration(
            TenantConfigBatchInitRequest request, ApplyContext ctx, String tenantId, boolean dryRun) {
        ItemStats jobStats;
        ItemStats workflowStats;
        ItemStats channelStats;
        ItemStats templateStats;
        ItemStats queueStats;
        ItemStats windowStats;
        ItemStats calendarStats;
        ItemStats quotaStats;
        ItemStats alertStats;
        List<JobDefinitionSpec> jobSpecs;
        calendarStats = applyHandlers.applyBusinessCalendars(request.getBusinessCalendars(), ctx);
        jobSpecs = copyJobSpecs(request.getJobDefinitions());
        jobStats = applyHandlers.applyJobDefinitions(jobSpecs, ctx);
        workflowStats = applyHandlers.applyWorkflowDefinitions(request.getWorkflowDefinitions(), ctx);
        if (!dryRun) {
            applyHandlers.ensureManagedSingleJobWorkflows(jobSpecs, tenantId);
        }
        channelStats = applyHandlers.applyFileChannels(request.getFileChannels(), ctx);
        templateStats = applyHandlers.applyFileTemplates(request.getFileTemplates(), ctx);
        queueStats = applyHandlers.applyResourceQueues(request.getResourceQueues(), ctx);
        windowStats = applyHandlers.applyBatchWindows(request.getBatchWindows(), ctx);
        quotaStats = applyHandlers.applyQuotaPolicies(request.getQuotaPolicies(), ctx);
        alertStats = applyHandlers.applyAlertRoutings(request.getAlertRoutings(), ctx);
        return new AppliedConfiguration(
                jobStats,
                workflowStats,
                channelStats,
                templateStats,
                queueStats,
                windowStats,
                calendarStats,
                quotaStats,
                alertStats,
                jobSpecs);
    }

    private record ItemStatsBundle(
            ItemStats jobStats,
            ItemStats workflowStats,
            ItemStats windowStats,
            ItemStats calendarStats,
            ItemStats quotaStats,
            ItemStats queueStats) {}

    private void invalidateRuntimeCaches(
            String tenantId, boolean dryRun, ItemStatsBundle stats, boolean managedWorkflowProvisioningMayRun) {
        ItemStats jobStats = stats.jobStats();
        ItemStats workflowStats = stats.workflowStats();
        ItemStats windowStats = stats.windowStats();
        ItemStats calendarStats = stats.calendarStats();
        ItemStats quotaStats = stats.quotaStats();
        ItemStats queueStats = stats.queueStats();
        if (dryRun) {
            return;
        }
        if (hasChanges(jobStats)) {
            cacheInvalidationService.evictAllJobDefinitions(tenantId);
        }
        if (hasChanges(workflowStats) || managedWorkflowProvisioningMayRun) {
            cacheInvalidationService.evictAllWorkflowDefinitions(tenantId);
        }
        if (hasChanges(windowStats)) {
            cacheInvalidationService.evictAllBatchWindows(tenantId);
        }
        if (hasChanges(calendarStats)) {
            cacheInvalidationService.evictAllBusinessCalendars(tenantId);
        }
        if (hasChanges(quotaStats)) {
            cacheInvalidationService.evictQuotaPolicies(tenantId);
        }
        if (hasChanges(windowStats) || hasChanges(calendarStats) || hasChanges(queueStats)) {
            cacheInvalidationService.evictMetaOptions(tenantId);
        }
    }

    private static boolean hasChanges(ItemStats stats) {
        return stats.created() > 0 || stats.updated() > 0 || stats.migrated() > 0;
    }

    private static List<JobDefinitionSpec> copyJobSpecs(List<JobDefinitionSpec> source) {
        if (EmptyValues.isEmpty(source)) {
            return new ArrayList<>();
        }
        List<JobDefinitionSpec> copies = new ArrayList<>(source.size());
        for (JobDefinitionSpec spec : source) {
            JobDefinitionSpec copy = new JobDefinitionSpec();
            BeanUtils.copyProperties(spec, copy);
            copies.add(copy);
        }
        return copies;
    }
}
