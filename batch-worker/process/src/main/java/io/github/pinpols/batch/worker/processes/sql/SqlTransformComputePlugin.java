package io.github.pinpols.batch.worker.processes.sql;

import java.time.Duration;
import java.time.temporal.TemporalAccessor;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.jdbc.JdbcMappedSqlValidator;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.logging.ThrottledLogger;
import io.github.pinpols.batch.common.plugin.IdempotencyCapability;
import io.github.pinpols.batch.common.rls.RlsTenantSessionSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformRuntimeValues;
import io.github.pinpols.batch.worker.core.support.StageProgress;
import io.github.pinpols.batch.worker.processes.domain.ProcessJobContext;
import io.github.pinpols.batch.worker.processes.domain.ProcessPayload;
import io.github.pinpols.batch.worker.processes.domain.ProcessStage;
import io.github.pinpols.batch.worker.processes.domain.ProcessStageResult;
import io.github.pinpols.batch.worker.processes.metrics.ProcessMetrics;
import io.github.pinpols.batch.worker.processes.stage.ProcessComputePlugin;
import io.github.pinpols.batch.worker.processes.stage.ProcessRuntimeKeys;

/**
 * 内置 PROCESS 加工插件:基于 step_params 的"配置驱动 SQL transform",落 WAP+bookends 五段式。
 *
 * <ul>
 *   <li>PREPARE:解析 spec、jsqlparser AST 校验、identifier 校验、目标表存在性校验
 *   <li>COMPUTE:默认 JSONB 模式执行源 SELECT,把每行写入业务库的 {@code batch.process_staging};DIRECT 模式只登记快路径元信息
 *   <li>VALIDATE:JSONB 模式跑默认 row_count_positive + 用户配置 validations;DIRECT 模式跳过 staging 校验
 *   <li>COMMIT:JSONB 模式用 {@code jsonb_populate_record} 发布 staging;DIRECT 模式用 {@code INSERT ...
 *       SELECT} 直接写目标表
 *   <li>FEEDBACK:JSONB 模式清理 staging、推进水位;DIRECT 模式只推进水位
 * </ul>
 *
 * <p>采用 WAP（write-validate-publish）而不是直接写目标表，核心原因是批量加工必须先让校验失败可见，再把结果原子地发布；staging 还承担断点恢复和审计依据。
 * DIRECT 只作为已明确选择的性能路径，并仍要求 SQL 白名单、冲突键和水位约束，避免“优化模式”绕过安全和幂等边界。所有写入都生成冲突处理子句，
 * 因为 worker 可能在 commit 成功、report 丢失后被重新派发，重复执行必须变成无害的重放而不是重复数据。
 */
@Slf4j
@Component
public class SqlTransformComputePlugin implements ProcessComputePlugin {

    public static final String PLUGIN_ID = "sqlTransformCompute";

    // 命名参数:`:name`,但排除 PostgreSQL cast 语法 `::type`(双冒号前缀)。
    private static final Pattern NAMED_PARAMETER = Pattern.compile("(?<!:):([a-zA-Z_]\\w*)");

    /** 业务参数走 payload.metadata,展开为 :metadata_&lt;key&gt;。前缀公开,避免与内置参数冲突。 */
    private static final String METADATA_PARAM_PREFIX = SqlTransformComputeConstants.METADATA_PARAM_PREFIX;

    private static final String PARAM_BATCH_KEY = "batchKey";
    private static final String PARAM_STAGING_GENERATION_ID = "stagingGenerationId";
    private static final String PARAM_TENANT_ID = "tenantId";
    private static final String PARAM_TARGET_SCHEMA = "targetSchema";
    private static final String PARAM_TARGET_TABLE = "targetTable";
    private static final Duration LEFTOVER_LOG_COOLDOWN = Duration.ofMinutes(5);

    /**
     * COMPUTE 阶段中转表的全名({@code schema.table})。Plugin SQL 与 {@link SqlTransformComputeSqlValidator} 的
     * VALIDATE 阶段白名单共用这一常量,避免散落字面量在 4 处 SQL + 1 处 validator 之间漂移。
     */
    public static final String STAGING_TABLE = SqlTransformComputeConstants.STAGING_TABLE;

    private final NamedParameterJdbcTemplate jdbc;
    private final DataSource businessDataSource;
    private final ObjectMapper objectMapper;
    private final SqlTransformComputeSecurityProperties security;
    private final SqlTransformComputeSqlValidator sqlValidator;
    private final ProcessMetrics metrics;
    private final ThrottledLogger leftoverLogThrottle = new ThrottledLogger(LEFTOVER_LOG_COOLDOWN);

    public SqlTransformComputePlugin(
            @Qualifier("processBusinessDataSource") DataSource processBusinessDataSource,
            ObjectMapper objectMapper,
            SqlTransformComputeSecurityProperties security,
            ProcessMetrics metrics) {
        this.businessDataSource = processBusinessDataSource;
        JdbcTemplate template = new JdbcTemplate(processBusinessDataSource);
        int effectiveQueryTimeoutSeconds = Math.max(1, security.getQueryTimeoutSeconds());
        template.setQueryTimeout(effectiveQueryTimeoutSeconds);
        this.jdbc = new NamedParameterJdbcTemplate(template);
        this.objectMapper = objectMapper;
        this.security = security;
        this.sqlValidator = new SqlTransformComputeSqlValidator(security);
        this.metrics = metrics;
    }

    @Override
    public String implCode() {
        return PLUGIN_ID;
    }

    @Override
    public IdempotencyCapability idempotencyCapability() {
        return IdempotencyCapability.IDEMPOTENT_BY_PLUGIN_LOGIC;
    }

    // ─── PREPARE ─────────────────────────────────────────────────────────────────

    @Override
    public void prepare(ProcessJobContext context) {
        Map<String, Object> stepParams = readComputeStepParams(context);
        SqlTransformComputeSpec spec = SqlTransformComputeSpec.parse(stepParams, objectMapper);
        JdbcMappedSqlValidator.requireInAllowlist(spec.targetSchema(), security.getAllowedSchemas());
        String validatedSourceSql = sqlValidator.validateSelect(spec.sourceSql());
        Map<String, Object> sqlParams = buildSqlParams(context, spec);
        validateNamedParameters(validatedSourceSql, sqlParams);
        requireTargetTableExists(spec);
        context.setPluginState(spec);
        log.info(
                "sqlTransformCompute prepare passed: tenantId={}, jobCode={}, target={}.{}, batchKey={}",
                context.getTenantId(),
                context.getJobCode(),
                spec.targetSchema(),
                spec.targetTable(),
                context.getBatchKey());
    }

    // ─── COMPUTE ─────────────────────────────────────────────────────────────────

    @Override
    @Transactional(transactionManager = "processBusinessTransactionManager")
    public ProcessStageResult compute(ProcessJobContext context) {
        RlsTenantSessionSupport.applyIfPresent(businessDataSource);
        Map<String, Object> attrs = context.getAttributes();
        SqlTransformComputeSpec spec = parsedSpec(context);
        String batchKey = requireBatchKey(context);
        // buildSqlParams 已经注入 batchKey / targetSchema / targetTable,这里不再重复 put。
        Map<String, Object> params = buildSqlParams(context, spec);
        if (spec.stagingMode() == SqlTransformComputeSpec.StagingMode.DIRECT) {
            attrs.put(ProcessRuntimeKeys.PROCESS_STAGED_COUNT, 0);
            attrs.put(ProcessRuntimeKeys.PROCESS_PROCESSED_COUNT, 0);
            attrs.put(
                    ProcessRuntimeKeys.PROCESS_STAGING_MODE, spec.stagingMode().name());
            log.info(
                    "sqlTransformCompute direct fast path prepared: tenantId={}, batchKey={}, target={}.{}",
                    context.getTenantId(),
                    batchKey,
                    spec.targetSchema(),
                    spec.targetTable());
            return ProcessStageResult.success(ProcessStage.COMPUTE);
        }

        ensureOpenStagingGeneration(context, batchKey);
        applyStagingGenerationScope(context);

        // Pre-DELETE:吃掉同 (batchKey, tenantId, targetSchema, targetTable) 上一轮 crash-mid-flow
        // 留下的 staging 行。稳定 batchKey 重跑路径(ProcessStepExecutionAdapter:74-77 由 payload 显式
        // 携带 batchKey)若不清,COMPUTE 重 INSERT 会与旧行累加,COMMIT publish 把两轮并集都搬到 target。
        // 默认每次 task 生成新 batchKey 时 DELETE 0 行,代价可忽略。
        Map<String, Object> preCleanParams = new LinkedHashMap<>();
        preCleanParams.put(PARAM_BATCH_KEY, batchKey);
        UUID preCleanGenerationId = requireStagingGenerationUuid(context);
        preCleanParams.put(PARAM_STAGING_GENERATION_ID, preCleanGenerationId);
        preCleanParams.put(PARAM_TENANT_ID, context.getTenantId());
        preCleanParams.put(PARAM_TARGET_SCHEMA, spec.targetSchema());
        preCleanParams.put(PARAM_TARGET_TABLE, spec.targetTable());
        String preCleanSql = "DELETE FROM "
                + STAGING_TABLE
                + " WHERE batch_key = :batchKey"
                + " AND staging_generation_id = :stagingGenerationId"
                + " AND tenant_id = :tenantId"
                + " AND target_schema = :targetSchema"
                + " AND target_table = :targetTable";
        int leftover = jdbc.update(preCleanSql, preCleanParams);
        if (leftover > 0) {
            String warningKey =
                    context.getTenantId() + ':' + batchKey + ':' + spec.targetSchema() + '.' + spec.targetTable();
            ThrottledLogger.Decision decision = leftoverLogThrottle.evaluate(warningKey);
            if (decision.shouldLog()) {
                log.warn(
                        "sqlTransformCompute pre-compute cleared leftover staging: tenantId={}, batchKey={},"
                                + " target={}.{}, leftover={}, suppressedSincePrevious={}"
                                + " (likely prior attempt crashed mid-flow)",
                        context.getTenantId(),
                        batchKey,
                        spec.targetSchema(),
                        spec.targetTable(),
                        leftover,
                        decision.suppressedSincePrevious());
            }
        }

        String stageSql = SqlTransformComputeSqlBuilder.buildStagingInsertSql(spec);
        StageProgress.report(context, null, null, Milestone.WRITING_STAGING);
        int stagedRows = jdbc.update(stageSql, params);
        attrs.put(ProcessRuntimeKeys.PROCESS_STAGED_COUNT, stagedRows);
        attrs.put(ProcessRuntimeKeys.PROCESS_PROCESSED_COUNT, stagedRows);
        metrics.recordComputeStagedRows(context.getTenantId(), stagedRows);

        // P1-6:超过 maxStagedRows 立即清本批 staging,避免后续 stage 处理超大集合 / target 表雪崩。
        // 在事务边界外删除即可,因 PR-3 P0-3 已让 commit+cleanup 同事务,这里只是补"提前刹车"。
        int maxStagedRows = spec.maxStagedRows();
        if (stagedRows > maxStagedRows) {
            Map<String, Object> cleanParams = new LinkedHashMap<>();
            cleanParams.put(PARAM_BATCH_KEY, batchKey);
            UUID failureCleanupGenerationId = requireStagingGenerationUuid(context);
            cleanParams.put(PARAM_STAGING_GENERATION_ID, failureCleanupGenerationId);
            cleanParams.put(PARAM_TENANT_ID, context.getTenantId());
            cleanParams.put(PARAM_TARGET_SCHEMA, spec.targetSchema());
            cleanParams.put(PARAM_TARGET_TABLE, spec.targetTable());
            String overflowCleanupSql = "DELETE FROM "
                    + STAGING_TABLE
                    + " WHERE batch_key = :batchKey"
                    + " AND staging_generation_id = :stagingGenerationId"
                    + " AND tenant_id = :tenantId"
                    + " AND target_schema = :targetSchema"
                    + " AND target_table = :targetTable";
            jdbc.update(overflowCleanupSql, cleanParams);
            log.warn(
                    "sqlTransformCompute staged rows exceeded limit: tenantId={}, batchKey={}, target={}.{},"
                            + " stagedRows={}, maxStagedRows={}, cleaned",
                    context.getTenantId(),
                    batchKey,
                    spec.targetSchema(),
                    spec.targetTable(),
                    stagedRows,
                    maxStagedRows);
            return ProcessStageResult.failure(
                    ProcessStage.COMPUTE,
                    "PROCESS_STAGED_OVERFLOW",
                    "error.process.staged.overflow",
                    new Object[] {stagedRows, maxStagedRows, batchKey},
                    "staged rows "
                            + stagedRows
                            + " exceeded maxStagedRows "
                            + maxStagedRows
                            + " for batchKey="
                            + batchKey,
                    objectMapper);
        }

        if (EmptyValues.hasText(spec.watermarkColumn())) {
            Object highWaterMarkOut = queryMaxWatermark(spec, context);
            if (highWaterMarkOut != null) {
                String highWaterMarkText = String.valueOf(highWaterMarkOut);
                attrs.put(PipelineRuntimeKeys.HIGH_WATER_MARK_OUT, highWaterMarkText);
            }
        }
        log.info(
                "sqlTransformCompute staged: tenantId={}, batchKey={}, target={}.{}, stagedRows={}",
                context.getTenantId(),
                batchKey,
                spec.targetSchema(),
                spec.targetTable(),
                stagedRows);
        return ProcessStageResult.success(ProcessStage.COMPUTE);
    }

    // ─── VALIDATE ────────────────────────────────────────────────────────────────

    @Override
    @Transactional(transactionManager = "processBusinessTransactionManager")
    public ProcessStageResult validate(ProcessJobContext context) {
        RlsTenantSessionSupport.applyIfPresent(businessDataSource);
        SqlTransformComputeSpec spec = parsedSpec(context);
        String batchKey = requireBatchKey(context);
        if (spec.stagingMode() == SqlTransformComputeSpec.StagingMode.JSONB) {
            assertOpenStagingGeneration(context, batchKey);
            applyStagingGenerationScope(context);
        }
        SqlTransformModeOps modeOps = transformModeOps(spec);
        return modeOps.validate(context, spec, batchKey);
    }

    private ProcessStageResult validateStaged(
            ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
        Object rawStagedRowCount = context.getAttributes().get(ProcessRuntimeKeys.PROCESS_STAGED_COUNT);
        int stagedRows = toIntegerOrZero(rawStagedRowCount);
        if (stagedRows == 0) {
            if (spec.emptyResultPolicy() == SqlTransformComputeSpec.EmptyResultPolicy.SUCCESS) {
                return ProcessStageResult.success(ProcessStage.VALIDATE);
            }
            return ProcessStageResult.failure(
                    ProcessStage.VALIDATE,
                    "PROCESS_STAGED_EMPTY",
                    "error.process.staged.empty",
                    new Object[] {batchKey},
                    "no rows staged for batchKey=" + batchKey,
                    objectMapper);
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(PARAM_BATCH_KEY, batchKey);
        UUID requiredStagingGenerationUuid = requireStagingGenerationUuid(context);
        params.put(PARAM_STAGING_GENERATION_ID, requiredStagingGenerationUuid);
        params.put(PARAM_TENANT_ID, context.getTenantId());
        params.put(PARAM_TARGET_SCHEMA, spec.targetSchema());
        params.put(PARAM_TARGET_TABLE, spec.targetTable());
        for (SqlTransformComputeSpec.ValidationRule rule : spec.validations()) {
            String checkSql = sqlValidator.validateUserCheckSelect(rule.checkSql());
            validateNamedParameters(checkSql, params);
            Map<String, Object> row;
            try {
                row = jdbc.queryForMap(checkSql, params);
            } catch (EmptyResultDataAccessException ex) {
                SwallowedExceptionLogger.info(
                        SqlTransformComputePlugin.class, "catch:EmptyResultDataAccessException", ex);

                metrics.incrementValidationFailed(context.getTenantId(), rule.name());
                return ProcessStageResult.failure(
                        ProcessStage.VALIDATE,
                        "PROCESS_VALIDATION_NO_ROW",
                        "error.process.validation.no_row",
                        new Object[] {rule.name()},
                        "validation '" + rule.name() + "' returned no row",
                        objectMapper);
            }
            Object pass = row.get("pass");
            if (!Boolean.TRUE.equals(pass)) {
                Object message = row.get("message");
                Object displayedMessage = message == null ? "(no message)" : message;
                metrics.incrementValidationFailed(context.getTenantId(), rule.name());
                return ProcessStageResult.failure(
                        ProcessStage.VALIDATE,
                        "PROCESS_VALIDATION_FAILED",
                        "error.process.validation.failed",
                        new Object[] {rule.name(), displayedMessage},
                        "validation '" + rule.name() + "' failed: " + displayedMessage,
                        objectMapper);
            }
        }
        return ProcessStageResult.success(ProcessStage.VALIDATE);
    }

    // ─── COMMIT ──────────────────────────────────────────────────────────────────

    @Override
    @Transactional(transactionManager = "processBusinessTransactionManager")
    public ProcessStageResult commit(ProcessJobContext context) {
        // Phase A RLS:tx 入口 SET LOCAL app.tenant_id,后续 INSERT/UPDATE biz.* 走 RLS policy 过滤
        RlsTenantSessionSupport.applyIfPresent(businessDataSource);
        SqlTransformComputeSpec spec = parsedSpec(context);
        String batchKey = requireBatchKey(context);
        if (spec.stagingMode() == SqlTransformComputeSpec.StagingMode.JSONB) {
            assertOpenStagingGeneration(context, batchKey);
            applyStagingGenerationScope(context);
        }
        SqlTransformModeOps modeOps = transformModeOps(spec);
        return modeOps.commit(context, spec, batchKey);
    }

    private ProcessStageResult commitStaged(ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(PARAM_BATCH_KEY, batchKey);
        UUID requiredStagingGenerationUuid = requireStagingGenerationUuid(context);
        params.put(PARAM_STAGING_GENERATION_ID, requiredStagingGenerationUuid);
        params.put(PARAM_TENANT_ID, context.getTenantId());
        params.put(PARAM_TARGET_SCHEMA, spec.targetSchema());
        params.put(PARAM_TARGET_TABLE, spec.targetTable());
        String publishSql = SqlTransformComputeSqlBuilder.buildPublishSql(spec);
        int publishedRows = jdbc.update(publishSql, params);
        Object rawStagedRowCount = context.getAttributes().get(ProcessRuntimeKeys.PROCESS_STAGED_COUNT);
        int expectedRows = toIntegerOrZero(rawStagedRowCount);
        if (publishedRows != expectedRows) {
            throw BizException.of(
                    ResultCode.STATE_CONFLICT, "error.process.staging.changed", batchKey, expectedRows, publishedRows);
        }
        StageProgress.report(context, null, null, Milestone.CLEANING_STAGING);
        int cleaned = cleanupCommittedStaging(params);
        context.getAttributes().put(ProcessRuntimeKeys.PROCESS_PUBLISHED_COUNT, publishedRows);
        metrics.recordCommitPublishedRows(context.getTenantId(), publishedRows);
        log.info(
                "sqlTransformCompute published: tenantId={}, batchKey={}, target={}.{}, publishedRows={},"
                        + " cleanedRows={}",
                context.getTenantId(),
                batchKey,
                spec.targetSchema(),
                spec.targetTable(),
                publishedRows,
                cleaned);
        return ProcessStageResult.success(ProcessStage.COMMIT);
    }

    // ─── FEEDBACK ────────────────────────────────────────────────────────────────

    @Override
    @Transactional(transactionManager = "processBusinessTransactionManager")
    public ProcessStageResult feedback(ProcessJobContext context) {
        RlsTenantSessionSupport.applyIfPresent(businessDataSource);
        String batchKey = requireBatchKey(context);
        SqlTransformComputeSpec spec = parsedSpec(context);
        if (spec.stagingMode() == SqlTransformComputeSpec.StagingMode.JSONB) {
            assertOpenStagingGeneration(context, batchKey);
            applyStagingGenerationScope(context);
        }
        SqlTransformModeOps modeOps = transformModeOps(spec);
        return modeOps.feedback(context, spec, batchKey);
    }

    private ProcessStageResult feedbackDirect(ProcessJobContext context, String batchKey) {
        log.info(
                "sqlTransformCompute direct fast path feedback skipped staging cleanup: tenantId={}," + " batchKey={}",
                context.getTenantId(),
                batchKey);
        return ProcessStageResult.success(ProcessStage.FEEDBACK);
    }

    private ProcessStageResult feedbackStaged(
            ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(PARAM_BATCH_KEY, batchKey);
        UUID requiredStagingGenerationUuid = requireStagingGenerationUuid(context);
        params.put(PARAM_STAGING_GENERATION_ID, requiredStagingGenerationUuid);
        params.put(PARAM_TENANT_ID, context.getTenantId());
        params.put(PARAM_TARGET_SCHEMA, spec.targetSchema());
        params.put(PARAM_TARGET_TABLE, spec.targetTable());
        int cleaned = cleanupCommittedStaging(params);
        log.info(
                "sqlTransformCompute feedback cleaned staging: tenantId={}, batchKey={}, deletedRows={}",
                context.getTenantId(),
                batchKey,
                cleaned);
        return ProcessStageResult.success(ProcessStage.FEEDBACK);
    }

    private SqlTransformModeOps transformModeOps(SqlTransformComputeSpec spec) {
        if (spec.stagingMode() == SqlTransformComputeSpec.StagingMode.DIRECT) {
            return new SqlTransformModeOps() {
                @Override
                public ProcessStageResult validate(
                        ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
                    return ProcessStageResult.success(ProcessStage.VALIDATE);
                }

                @Override
                public ProcessStageResult commit(
                        ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
                    return commitDirect(context, spec);
                }

                @Override
                public ProcessStageResult feedback(
                        ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
                    return feedbackDirect(context, batchKey);
                }
            };
        }
        return new SqlTransformModeOps() {
            @Override
            public ProcessStageResult validate(
                    ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
                return validateStaged(context, spec, batchKey);
            }

            @Override
            public ProcessStageResult commit(ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
                return commitStaged(context, spec, batchKey);
            }

            @Override
            public ProcessStageResult feedback(
                    ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey) {
                return feedbackStaged(context, spec, batchKey);
            }
        };
    }

    private interface SqlTransformModeOps {
        ProcessStageResult validate(ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey);

        ProcessStageResult commit(ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey);

        ProcessStageResult feedback(ProcessJobContext context, SqlTransformComputeSpec spec, String batchKey);
    }

    // ─── helpers ─────────────────────────────────────────────────────────────────

    /**
     * 从 context 里读出 COMPUTE step 的 step_params(由 DefaultProcessStageExecutor 在 PREPARE 之前 stash);
     * fallback 到 PIPELINE_CURRENT_STEP_PARAMS(兼容老代码路径)。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> readComputeStepParams(ProcessJobContext context) {
        Object value = context.getAttributes().get(ProcessRuntimeKeys.PROCESS_COMPUTE_STEP_PARAMS);
        // A2-C fix(2026-05-29):空 map 应 fallback 到当前 step 的 step_params,不然 COMPUTE step
        // 配 {} 会"压住"PREPARE/VALIDATE 等同步 step 上配置的 validations / emptyResultPolicy,
        // 静默通过。原代码只 null check,空 map 命中后导致 spec.validations() 为空。
        boolean computeStepParamsNeedFallback =
                value == null || (value instanceof Map<?, ?> m && EmptyValues.isEmpty(m));
        if (computeStepParamsNeedFallback) {
            Object current = context.getAttributes().get(PipelineRuntimeKeys.PIPELINE_CURRENT_STEP_PARAMS);
            if (current != null) {
                value = current;
            }
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((key, item) -> out.put(String.valueOf(key), item));
            return out;
        }
        if (value instanceof String text && EmptyValues.hasText(text)) {
            try {
                return objectMapper.readValue(text, Map.class);
            } catch (Exception e) {
                throw BizException.of(
                        ResultCode.INVALID_ARGUMENT,
                        ResultCode.INVALID_ARGUMENT.detailKey(),
                        e,
                        "sqlTransformCompute step_params is not a JSON object: " + e.getMessage());
            }
        }
        return Map.of();
    }

    private SqlTransformComputeSpec parsedSpec(ProcessJobContext context) {
        if (context.getPluginState() instanceof SqlTransformComputeSpec spec) {
            return spec;
        }
        throw BizException.of(ResultCode.SYSTEM_ERROR, "error.process.spec_missing_in_context");
    }

    private String requireBatchKey(ProcessJobContext context) {
        String batchKey = context.getBatchKey();
        if (!EmptyValues.hasText(batchKey)) {
            throw BizException.of(ResultCode.SYSTEM_ERROR, "error.process.batch_key_missing");
        }
        return batchKey;
    }

    private String requireStagingGenerationId(ProcessJobContext context) {
        String generationId = context.getStagingGenerationId();
        if (!EmptyValues.hasText(generationId)) {
            throw BizException.of(ResultCode.SYSTEM_ERROR, "error.process.staging_generation_missing");
        }
        return generationId;
    }

    private UUID requireStagingGenerationUuid(ProcessJobContext context) {
        try {
            String generationId = requireStagingGenerationId(context);
            return UUID.fromString(generationId);
        } catch (IllegalArgumentException exception) {
            SwallowedExceptionLogger.info(SqlTransformComputePlugin.class, "catch:IllegalArgumentException", exception);
            throw BizException.of(ResultCode.SYSTEM_ERROR, "error.process.staging_generation_missing");
        }
    }

    private void ensureOpenStagingGeneration(ProcessJobContext context, String batchKey) {
        String generationId = requireStagingGenerationId(context);
        Map<String, Object> params = stagingGenerationParams(context, batchKey);
        String insertGenerationSql = """
        INSERT INTO batch.process_staging_generation (
            generation_id, tenant_id, job_task_id, batch_key, generation_status)
        VALUES (CAST(:generationId AS uuid), :tenantId, :taskId, :batchKey, 'OPEN')
        ON CONFLICT (generation_id) DO NOTHING
        """;
        jdbc.update(insertGenerationSql, params);
        assertOpenStagingGeneration(context, batchKey);
    }

    private void assertOpenStagingGeneration(ProcessJobContext context, String batchKey) {
        Map<String, Object> params = stagingGenerationParams(context, batchKey);
        String state;
        try {
            String selectGenerationStatusSql = """
          SELECT generation_status
          FROM batch.process_staging_generation
          WHERE generation_id = CAST(:generationId AS uuid)
            AND tenant_id = :tenantId
            AND job_task_id IS NOT DISTINCT FROM :taskId
            AND batch_key = :batchKey
          FOR SHARE
          """;
            state = jdbc.queryForObject(selectGenerationStatusSql, params, String.class);
        } catch (EmptyResultDataAccessException exception) {
            SwallowedExceptionLogger.info(
                    SqlTransformComputePlugin.class, "catch:EmptyResultDataAccessException", exception);
            throw stagingGenerationClosed();
        }
        if (!"OPEN".equals(state)) {
            throw stagingGenerationClosed();
        }
    }

    private Map<String, Object> stagingGenerationParams(ProcessJobContext context, String batchKey) {
        Map<String, Object> params = new LinkedHashMap<>();
        UUID requiredStagingGenerationUuid = requireStagingGenerationUuid(context);
        params.put("generationId", requiredStagingGenerationUuid);
        params.put(PARAM_TENANT_ID, context.getTenantId());
        Object taskIdValue = context.getAttributes().get(PipelineRuntimeKeys.TASK_ID);
        Long taskId = PlatformRuntimeValues.toLong(taskIdValue);
        params.put(PipelineRuntimeKeys.TASK_ID, taskId);
        params.put(PARAM_BATCH_KEY, batchKey);
        return params;
    }

    private void applyStagingGenerationScope(ProcessJobContext context) {
        JdbcTemplate jdbcTemplate = jdbc.getJdbcTemplate();
        String stagingGenerationId = requireStagingGenerationId(context);
        String setGenerationScopeSql = "select set_config('app.process_staging_generation_id', ?, true)";
        jdbcTemplate.queryForObject(setGenerationScopeSql, String.class, stagingGenerationId);
    }

    private static BizException stagingGenerationClosed() {
        return BizException.of(ResultCode.STATE_CONFLICT, "error.process.staging_generation_missing");
    }

    private void requireTargetTableExists(SqlTransformComputeSpec spec) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("schema", spec.targetSchema());
        params.put("table", spec.targetTable());
        String targetTableExistsSql = """
        SELECT EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = :schema
          AND table_name = :table)
        """;
        Boolean exists = jdbc.queryForObject(targetTableExistsSql, params, Boolean.class);
        if (!Boolean.TRUE.equals(exists)) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    "error.process.target_table_not_found",
                    spec.targetSchema(),
                    spec.targetTable());
        }
    }

    /**
     * 构造 SQL 命名参数。三层来源,优先级 = 1 内置 > 2 metadata > 3 spec.params。
     *
     * <ol>
     *   <li>内置(平台保留): tenantId / jobCode / workerId / traceId / stepCode / highWaterMarkIn / batchKey
     *       / stagingGenerationId
     *       / targetSchema / targetTable / bizDate。spec.params 不可覆盖(由 {@link
     *       SqlTransformComputeSpec#validateIdentifiers()} 拦截);本方法也以"先 put 内置,后 putAll
     *       spec.params"作为防御性双重保护。
     *   <li>业务: 仅 {@code payload.metadata.<key>} 展开为 {@code :metadata_<key>},不再自动散开整个 attributes
     *       map(避免 attribute 名碰巧与用户 SQL 命名参数同名导致绑定错值)。
     *   <li>spec: {@code sqlTransformCompute.params} 显式定义的额外参数。
     * </ol>
     */
    private Map<String, Object> buildSqlParams(ProcessJobContext context, SqlTransformComputeSpec spec) {
        Map<String, Object> params = new LinkedHashMap<>();
        // 1. 内置参数
        params.put(PARAM_TENANT_ID, context.getTenantId());
        params.put(PipelineRuntimeKeys.JOB_CODE, context.getJobCode());
        params.put("workerId", context.getWorkerId());
        params.put(PipelineRuntimeKeys.TRACE_ID, context.getAttributes().get(PipelineRuntimeKeys.TRACE_ID));
        params.put("stepCode", context.getAttributes().get(PipelineRuntimeKeys.PIPELINE_CURRENT_STEP_CODE));
        params.put(
                PipelineRuntimeKeys.HIGH_WATER_MARK_IN,
                context.getAttributes().get(PipelineRuntimeKeys.HIGH_WATER_MARK_IN));
        params.put(PARAM_BATCH_KEY, context.getBatchKey());
        String optionalStagingGenerationId = context.getStagingGenerationId();
        UUID stagingGenerationUuid = optionalStagingGenerationId == null ? null : requireStagingGenerationUuid(context);
        params.put(PARAM_STAGING_GENERATION_ID, stagingGenerationUuid);
        params.put(PARAM_TARGET_SCHEMA, spec.targetSchema());
        params.put(PARAM_TARGET_TABLE, spec.targetTable());
        params.put(PipelineRuntimeKeys.PARTITION_NO, context.getAttributes().get(PipelineRuntimeKeys.PARTITION_NO));
        params.put(
                PipelineRuntimeKeys.PARTITION_COUNT, context.getAttributes().get(PipelineRuntimeKeys.PARTITION_COUNT));
        params.put(PipelineRuntimeKeys.PARTITION_KEY, context.getAttributes().get(PipelineRuntimeKeys.PARTITION_KEY));
        // 2. 业务级 bizDate + payload.metadata 展开
        Object rawProcessPayload = context.getAttributes().get(PipelineRuntimeKeys.PROCESS_PAYLOAD);
        if (rawProcessPayload instanceof ProcessPayload typedPayload) {
            String payloadBizDate = typedPayload.bizDate();
            if (EmptyValues.hasText(payloadBizDate)) {
                params.put(PipelineRuntimeKeys.BIZ_DATE, payloadBizDate);
            }
            Map<String, Object> payloadMetadata = typedPayload.metadata();
            if (payloadMetadata != null) {
                payloadMetadata.forEach((key, value) -> putMetadataParam(params, key, value));
            }
        } else {
            // 回退:某些路径(如插件单测)可能还没把 ProcessPayload 注入到 attributes,
            // 直接从顶层 attributes 读 bizDate 字符串保持兼容(只读 bizDate 一项,不再全量散开)。
            Object bizDate = context.getAttributes().get(PipelineRuntimeKeys.BIZ_DATE);
            if (bizDate != null) {
                params.put(PipelineRuntimeKeys.BIZ_DATE, bizDate);
            }
        }
        // 3. spec.params 用户自定义(不可覆盖内置)
        params.putAll(spec.params());
        return params;
    }

    private void putMetadataParam(Map<String, Object> params, String key, Object value) {
        if (EmptyValues.isBlank(key)) {
            return;
        }
        boolean metadataValueIsUnsupportedStructure = value != null
                && !(value instanceof String)
                && !(value instanceof Number)
                && !(value instanceof Boolean)
                && !(value instanceof TemporalAccessor);
        if (metadataValueIsUnsupportedStructure) {
            // 复杂值(嵌套 Map / List)不直接绑定为 SQL 参数,业务需要先在 metadata 里展平。
            return;
        }
        params.put(METADATA_PARAM_PREFIX + key, value);
    }

    private void validateNamedParameters(String sourceSql, Map<String, Object> params) {
        Matcher matcher = NAMED_PARAMETER.matcher(sourceSql);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!params.containsKey(name)) {
                throw BizException.of(
                        ResultCode.INVALID_ARGUMENT,
                        ResultCode.INVALID_ARGUMENT.detailKey(),
                        "sqlTransformCompute SQL references unknown named parameter :" + name);
            }
        }
    }

    private ProcessStageResult commitDirect(ProcessJobContext context, SqlTransformComputeSpec spec) {
        Map<String, Object> params = buildSqlParams(context, spec);
        int publishedRows;
        if (EmptyValues.hasText(spec.watermarkColumn())) {
            String directPublishMetricsSql = SqlTransformComputeSqlBuilder.buildDirectPublishMetricsSql(spec);
            Map<String, Object> result = jdbc.queryForMap(directPublishMetricsSql, params);
            Object rawPublishedRows = result.get("published_rows");
            publishedRows = toIntegerOrZero(rawPublishedRows);
            Object highWaterMarkOut = result.get("high_water_mark");
            if (highWaterMarkOut != null) {
                Map<String, Object> attrs = context.getAttributes();
                String highWaterMarkText = String.valueOf(highWaterMarkOut);
                attrs.put(PipelineRuntimeKeys.HIGH_WATER_MARK_OUT, highWaterMarkText);
            }
        } else {
            String directPublishSql = SqlTransformComputeSqlBuilder.buildDirectPublishSql(spec);
            publishedRows = jdbc.update(directPublishSql, params);
        }
        context.getAttributes().put(ProcessRuntimeKeys.PROCESS_STAGED_COUNT, publishedRows);
        context.getAttributes().put(ProcessRuntimeKeys.PROCESS_PUBLISHED_COUNT, publishedRows);
        context.getAttributes().put(ProcessRuntimeKeys.PROCESS_PROCESSED_COUNT, publishedRows);
        metrics.recordCommitPublishedRows(context.getTenantId(), publishedRows);
        log.info(
                "sqlTransformCompute direct published: tenantId={}, batchKey={}, target={}.{}," + " publishedRows={}",
                context.getTenantId(),
                context.getBatchKey(),
                spec.targetSchema(),
                spec.targetTable(),
                publishedRows);
        return ProcessStageResult.success(ProcessStage.COMMIT);
    }

    private Object queryMaxWatermark(SqlTransformComputeSpec spec, ProcessJobContext context) {
        Map<String, Object> params = new LinkedHashMap<>();
        String batchKey = requireBatchKey(context);
        params.put(PARAM_BATCH_KEY, batchKey);
        UUID requiredStagingGenerationUuid = requireStagingGenerationUuid(context);
        params.put(PARAM_STAGING_GENERATION_ID, requiredStagingGenerationUuid);
        params.put(PARAM_TENANT_ID, context.getTenantId());
        params.put(PARAM_TARGET_SCHEMA, spec.targetSchema());
        params.put(PARAM_TARGET_TABLE, spec.targetTable());
        params.put("watermarkColumn", spec.watermarkColumn());
        String sql = """
        SELECT max((payload ->> :watermarkColumn)::numeric)
        FROM %s
        WHERE batch_key = :batchKey
          AND staging_generation_id = :stagingGenerationId
          AND tenant_id = :tenantId
          AND target_schema = :targetSchema
          AND target_table = :targetTable
        """.formatted(STAGING_TABLE);
        return jdbc.queryForObject(sql, params, Object.class);
    }

    private int cleanupCommittedStaging(Map<String, Object> params) {
        String cleanupSql = """
        DELETE FROM %s
        WHERE batch_key = :batchKey
          AND staging_generation_id = :stagingGenerationId
          AND tenant_id = :tenantId
          AND target_schema = :targetSchema
          AND target_table = :targetTable
        """.formatted(STAGING_TABLE);
        return jdbc.update(cleanupSql, params);
    }

    private static int toIntegerOrZero(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s);
            } catch (NumberFormatException ignored) {
                SwallowedExceptionLogger.info(SqlTransformComputePlugin.class, "catch:NumberFormatException", ignored);

                return 0;
            }
        }
        return 0;
    }
}
