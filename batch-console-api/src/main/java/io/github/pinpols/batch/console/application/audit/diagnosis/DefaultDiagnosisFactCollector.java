package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.config.ConfigReleaseApplyService;
import io.github.pinpols.batch.console.application.config.ConsoleConfigApplicationService;
import io.github.pinpols.batch.console.application.contract.query.FileChainQueryRequest;
import io.github.pinpols.batch.console.application.contract.response.config.ConfigReleaseDiffResponse;
import io.github.pinpols.batch.console.application.contract.response.config.ConsoleConfigReleaseResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.application.ops.ConsoleOpsSummaryPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFactCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileRecordDetailResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileRecordResponse;
import io.github.pinpols.batch.console.domain.governance.application.contract.response.ConsoleDeadLetterTaskResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobInstanceQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobStepInstanceQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobStepInstanceResponse;
import io.github.pinpols.batch.console.domain.observability.application.progress.DailyProgressQueryService;
import io.github.pinpols.batch.console.domain.observability.application.progress.DailyProgressResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.DiagnosisSummary;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.Finding;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.OutboxStatusCount;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.StatusCount;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowNodeRunQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowNodeRunResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowRunResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;

/**
 * 默认单实例只读事实采集器（AI-H01）。
 *
 * <p>严格遵循以下采集契约：
 *
 * <ul>
 *   <li>仅在认证租户范围内调用已有只读查询服务，不写业务状态、不透传原始异常栈或动态 Map。
 *   <li>严格按 {@code allowedFieldScopes} 分层采数：缺少 {@link DiagnosisFieldScopes#CLUSTER_DEEP} 时绝不调用
 *       {@link ConsoleClusterDiagnosticService}，并将深度字段显式标为 {@link FactAvailability#UNAUTHORIZED}。
 *   <li>缺测或查询失败字段显式标为 {@link FactAvailability#NOT_COLLECTED} 且 {@code value=null}，绝不填 0。
 * </ul>
 */
public final class DefaultDiagnosisFactCollector implements DiagnosisFactCollector {

    static final Duration DEFAULT_SNAPSHOT_TTL = Duration.ofSeconds(60);

    private static final String SOURCE_JOB_INSTANCE = "job_instance";
    private static final String SOURCE_JOB_STEP_INSTANCE = "job_step_instance";
    private static final String SOURCE_CLUSTER_DIAGNOSTIC = "cluster_diagnostic";
    private static final String SOURCE_DEPENDENCY_WAIT = "dependency_wait";
    private static final String SOURCE_WORKFLOW_RUN = "workflow_run";
    private static final String SOURCE_WORKFLOW_NODE_RUN = "workflow_node_run";
    private static final String SOURCE_DEAD_LETTER = "dead_letter_task";
    private static final String SOURCE_FILE_RECORD = "file_record";
    private static final String SOURCE_CONFIG_RELEASE = "config_release";
    private static final String SOURCE_DAILY_PROGRESS = "daily_progress";
    private static final String SOURCE_OPS_SUMMARY = "ops_summary";
    private static final DateTimeFormatter BIZ_DATE_ID_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;

    private static final int STEP_QUERY_LIMIT = 50;
    private static final int WORKFLOW_NODE_QUERY_LIMIT = 200;
    private static final int WORKFLOW_NODE_MAX_PAGES = 50;
    private static final int FILE_CHAIN_QUERY_LIMIT = 20;
    private static final int PEER_ATTEMPT_QUERY_LIMIT = 20;

    private static final Set<String> FAILED_STEP_STATUSES = Set.of("FAILED", "FAILED_DRY_RUN", "TERMINATED", "TIMEOUT");
    private static final Set<String> WORKFLOW_RUNNING_NODE_STATUSES =
            Set.of("RUNNING", "READY", "DISPATCHED", "CLAIMED");
    private static final Set<String> WORKFLOW_WAITING_NODE_STATUSES = Set.of("WAITING", "PENDING", "PAUSED");
    private static final Set<String> WORKFLOW_SKIPPED_NODE_STATUSES = Set.of("SKIPPED");
    private static final Set<String> FAILED_TASK_STATUSES = Set.of("FAILED", "FAILED_DRY_RUN");
    private static final Set<String> PENDING_OUTBOX_STATUSES = Set.of("NEW", "PUBLISHING");
    private static final Set<String> FAILED_OUTBOX_STATUSES = Set.of("FAILED", "GIVE_UP");
    private static final Set<String> EXPIRED_LEASE_REASON_CODES = Set.of("TASK_LEASE_EXPIRED");

    private final ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;
    private final ObjectProvider<ConsoleClusterDiagnosticService> clusterDiagnosticServiceProvider;
    private final ObjectProvider<ConsoleConfigApplicationService> configServiceProvider;
    private final ObjectProvider<ConfigReleaseApplyService> configApplyServiceProvider;
    private final ObjectProvider<DailyProgressQueryService> dailyProgressServiceProvider;
    private final ObjectProvider<ConsoleOpsSummaryPort> opsSummaryPortProvider;
    private final ObjectProvider<BatchTimezoneProvider> timezoneProvider;
    private final Clock clock;

    public DefaultDiagnosisFactCollector(
            ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider,
            ObjectProvider<ConsoleClusterDiagnosticService> clusterDiagnosticServiceProvider,
            Clock clock) {
        this(queryServiceProvider, clusterDiagnosticServiceProvider, null, null, null, null, null, clock);
    }

    public DefaultDiagnosisFactCollector(
            ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider,
            ObjectProvider<ConsoleClusterDiagnosticService> clusterDiagnosticServiceProvider,
            ObjectProvider<ConsoleConfigApplicationService> configServiceProvider,
            ObjectProvider<ConfigReleaseApplyService> configApplyServiceProvider,
            ObjectProvider<DailyProgressQueryService> dailyProgressServiceProvider,
            ObjectProvider<ConsoleOpsSummaryPort> opsSummaryPortProvider,
            Clock clock) {
        this(
                queryServiceProvider,
                clusterDiagnosticServiceProvider,
                configServiceProvider,
                configApplyServiceProvider,
                dailyProgressServiceProvider,
                opsSummaryPortProvider,
                null,
                clock);
    }

    public DefaultDiagnosisFactCollector(
            ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider,
            ObjectProvider<ConsoleClusterDiagnosticService> clusterDiagnosticServiceProvider,
            ObjectProvider<ConsoleConfigApplicationService> configServiceProvider,
            ObjectProvider<ConfigReleaseApplyService> configApplyServiceProvider,
            ObjectProvider<DailyProgressQueryService> dailyProgressServiceProvider,
            ObjectProvider<ConsoleOpsSummaryPort> opsSummaryPortProvider,
            ObjectProvider<BatchTimezoneProvider> timezoneProvider,
            Clock clock) {
        this.queryServiceProvider = queryServiceProvider;
        this.clusterDiagnosticServiceProvider = clusterDiagnosticServiceProvider;
        this.configServiceProvider = configServiceProvider;
        this.configApplyServiceProvider = configApplyServiceProvider;
        this.dailyProgressServiceProvider = dailyProgressServiceProvider;
        this.opsSummaryPortProvider = opsSummaryPortProvider;
        this.timezoneProvider = timezoneProvider;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public DiagnosisFactCollectionResult collect(DiagnosisRequest request, Set<String> allowedFieldScopes) {
        Objects.requireNonNull(request, "request must not be null");
        Set<String> effectiveScopes = allowedFieldScopes == null ? Set.of() : allowedFieldScopes;
        Instant collectedAt = Instant.now(clock);
        Instant validUntil = collectedAt.plus(DEFAULT_SNAPSHOT_TTL);
        // 使用不可反推业务对象 ID 的请求内随机快照引用（AI-SEC 脱敏投影契约）。
        String snapshotRef =
                "S-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        FactAccumulator facts = new FactAccumulator(collectedAt, validUntil);
        ConsoleQueryApplicationService queryService =
                queryServiceProvider == null ? null : queryServiceProvider.getIfAvailable();

        if (request.targetType() == DiagnosisTargetType.WORKFLOW_RUN) {
            collectWorkflowRunFacts(queryService, request, effectiveScopes, facts);
            return new DiagnosisFactCollectionResult(snapshotRef, collectedAt, validUntil, facts.build(), false);
        }
        if (request.targetType() == DiagnosisTargetType.DEAD_LETTER) {
            collectDeadLetterFacts(queryService, request, effectiveScopes, facts);
            return new DiagnosisFactCollectionResult(snapshotRef, collectedAt, validUntil, facts.build(), false);
        }
        if (request.targetType() == DiagnosisTargetType.FILE_RECORD) {
            collectFileRecordFacts(queryService, request, effectiveScopes, facts);
            return new DiagnosisFactCollectionResult(snapshotRef, collectedAt, validUntil, facts.build(), false);
        }
        if (request.targetType() == DiagnosisTargetType.CONFIG_RELEASE) {
            collectConfigReleaseFacts(request, effectiveScopes, facts);
            return new DiagnosisFactCollectionResult(snapshotRef, collectedAt, validUntil, facts.build(), false);
        }
        if (request.targetType() == DiagnosisTargetType.DAILY_REPORT) {
            collectDailyHandoverFacts(request, effectiveScopes, facts);
            return new DiagnosisFactCollectionResult(snapshotRef, collectedAt, validUntil, facts.build(), false);
        }

        ConsoleJobInstanceResponse instance = fetchJobInstance(queryService, request, effectiveScopes);
        ConsoleQueryApplicationService.JobInstanceAttemptFact attemptFact =
                fetchAttemptFact(queryService, request, effectiveScopes);
        StepFacts stepFacts = fetchStepFacts(queryService, request, effectiveScopes);
        Boolean hasNewerAttempt = detectNewerAttempt(queryService, request, instance, attemptFact, effectiveScopes);

        appendBasicFacts(facts, effectiveScopes, instance, attemptFact, stepFacts, hasNewerAttempt);

        boolean clusterAuthorized = effectiveScopes.contains(DiagnosisFieldScopes.CLUSTER_DEEP);
        ConsoleInstanceDiagnosisResponse clusterDiag =
                clusterAuthorized ? fetchClusterDiagnosis(request.tenantId(), request.targetId()) : null;
        appendClusterFacts(facts, clusterAuthorized, clusterDiag);

        facts.addUnavailable(
                DiagnosisFactCodes.UPSTREAM_UNMET_COUNT,
                effectiveScopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE)
                        ? FactAvailability.NOT_COLLECTED
                        : FactAvailability.UNAUTHORIZED,
                SOURCE_DEPENDENCY_WAIT);

        boolean attemptConflict = isAttemptConflict(instance, hasNewerAttempt, clusterDiag);
        return new DiagnosisFactCollectionResult(snapshotRef, collectedAt, validUntil, facts.build(), attemptConflict);
    }

    private void collectConfigReleaseFacts(DiagnosisRequest request, Set<String> scopes, FactAccumulator facts) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE)) {
            appendAllConfigFactsWithStatus(facts, FactAvailability.UNAUTHORIZED);
            return;
        }
        ConsoleConfigApplicationService configService =
                configServiceProvider == null ? null : configServiceProvider.getIfAvailable();
        if (configService == null) {
            appendAllConfigFactsWithStatus(facts, FactAvailability.NOT_COLLECTED);
            return;
        }
        ConsoleConfigReleaseResponse release =
                fetchConfigRelease(configService, request.tenantId(), request.targetId());
        if (release == null) {
            appendAllConfigFactsWithStatus(facts, FactAvailability.NOT_COLLECTED);
            return;
        }
        facts.addTextOrMissing(DiagnosisFactCodes.CONFIG_RELEASE_STATUS, release.configStatus(), SOURCE_CONFIG_RELEASE);
        facts.addTextOrMissing(DiagnosisFactCodes.CONFIG_TYPE, release.configType(), SOURCE_CONFIG_RELEASE);
        facts.addNumberOrMissing(DiagnosisFactCodes.CONFIG_VERSION_NO, release.versionNo(), SOURCE_CONFIG_RELEASE);
        facts.addTextOrMissing(
                DiagnosisFactCodes.CONFIG_ACTIVATION_MODE, release.activationMode(), SOURCE_CONFIG_RELEASE);
        facts.addKnown(
                DiagnosisFactCodes.CONFIG_RESTART_REQUIRED,
                String.valueOf(release.restartRequired()),
                SOURCE_CONFIG_RELEASE);
        facts.addTextOrMissing(
                DiagnosisFactCodes.CONFIG_APPLY_CONFIRMATION_STATUS,
                release.applyConfirmationStatus(),
                SOURCE_CONFIG_RELEASE);

        Long compareId = request.secondaryTargetId();
        ConfigReleaseDiffResponse diff = compareId != null
                ? fetchConfigDiff(configService, request.tenantId(), compareId, request.targetId())
                : null;
        if (diff != null) {
            facts.addKnown(
                    DiagnosisFactCodes.CONFIG_PAYLOAD_CHANGED,
                    String.valueOf(diff.payloadChanged()),
                    SOURCE_CONFIG_RELEASE);
            facts.addKnown(
                    DiagnosisFactCodes.CONFIG_GRAY_SCOPE_CHANGED,
                    String.valueOf(diff.grayScopeChanged()),
                    SOURCE_CONFIG_RELEASE);
            facts.addKnown(
                    DiagnosisFactCodes.CONFIG_STATUS_CHANGED,
                    String.valueOf(diff.statusChanged()),
                    SOURCE_CONFIG_RELEASE);
        } else {
            facts.addUnavailable(
                    DiagnosisFactCodes.CONFIG_PAYLOAD_CHANGED, FactAvailability.NOT_COLLECTED, SOURCE_CONFIG_RELEASE);
            facts.addUnavailable(
                    DiagnosisFactCodes.CONFIG_GRAY_SCOPE_CHANGED,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_CONFIG_RELEASE);
            facts.addUnavailable(
                    DiagnosisFactCodes.CONFIG_STATUS_CHANGED, FactAvailability.NOT_COLLECTED, SOURCE_CONFIG_RELEASE);
        }

        Boolean dryRunPassed = evaluateConfigDryRunValidation(release);
        facts.addBooleanOrMissing(
                DiagnosisFactCodes.CONFIG_DRY_RUN_VALIDATION_PASSED, dryRunPassed, SOURCE_CONFIG_RELEASE);
    }

    private static void appendAllConfigFactsWithStatus(FactAccumulator facts, FactAvailability availability) {
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_RELEASE_STATUS, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_TYPE, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_VERSION_NO, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_ACTIVATION_MODE, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_RESTART_REQUIRED, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_APPLY_CONFIRMATION_STATUS, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_PAYLOAD_CHANGED, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_GRAY_SCOPE_CHANGED, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_STATUS_CHANGED, availability, SOURCE_CONFIG_RELEASE);
        facts.addUnavailable(DiagnosisFactCodes.CONFIG_DRY_RUN_VALIDATION_PASSED, availability, SOURCE_CONFIG_RELEASE);
    }

    private static ConsoleConfigReleaseResponse fetchConfigRelease(
            ConsoleConfigApplicationService configService, String tenantId, long releaseId) {
        try {
            ConsoleConfigReleaseResponse detail = configService.configReleaseDetail(tenantId, releaseId);
            if (detail != null && tenantId.equals(detail.tenantId())) {
                return detail;
            }
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static ConfigReleaseDiffResponse fetchConfigDiff(
            ConsoleConfigApplicationService configService, String tenantId, long releaseIdA, long releaseIdB) {
        try {
            return configService.diffConfigReleases(tenantId, releaseIdA, releaseIdB);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Boolean evaluateConfigDryRunValidation(ConsoleConfigReleaseResponse release) {
        ConfigReleaseApplyService applyService =
                configApplyServiceProvider == null ? null : configApplyServiceProvider.getIfAvailable();
        if (applyService == null
                || EmptyValues.isBlank(release.configType())
                || EmptyValues.isBlank(release.configKey())) {
            return null;
        }
        try {
            applyService.validate(release.configType(), release.configKey(), release.configPayloadJson());
            return Boolean.TRUE;
        } catch (RuntimeException ex) {
            return Boolean.FALSE;
        }
    }

    private void collectDailyHandoverFacts(DiagnosisRequest request, Set<String> scopes, FactAccumulator facts) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE)) {
            appendAllDailyFactsWithStatus(facts, FactAvailability.UNAUTHORIZED);
            return;
        }
        LocalDate bizDate = parseBizDateFromTargetId(request.targetId());
        DailyProgressResponse progress = bizDate != null ? fetchDailyProgress(request.tenantId(), bizDate) : null;
        if (progress != null && progress.coverage() != null) {
            DailyProgressResponse.Coverage coverage = progress.coverage();
            facts.addNumberOrMissing(
                    DiagnosisFactCodes.DAILY_SCHEDULED_DEFINITIONS,
                    coverage.scheduledDefinitions(),
                    SOURCE_DAILY_PROGRESS);
            facts.addNumberOrMissing(
                    DiagnosisFactCodes.DAILY_UNCOVERED_DEFINITIONS,
                    coverage.uncoveredDefinitions(),
                    SOURCE_DAILY_PROGRESS);
        } else {
            facts.addUnavailable(
                    DiagnosisFactCodes.DAILY_SCHEDULED_DEFINITIONS,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_DAILY_PROGRESS);
            facts.addUnavailable(
                    DiagnosisFactCodes.DAILY_UNCOVERED_DEFINITIONS,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_DAILY_PROGRESS);
        }

        if (progress != null) {
            long dailyFailedJobs = sumDailyJobInstanceCounts(progress.counts(), Set.of("FAILED", "PARTIAL_FAILED"));
            long dailyRunningJobs = sumDailyJobInstanceCounts(progress.counts(), Set.of("RUNNING"));
            facts.addKnown(
                    DiagnosisFactCodes.DAILY_FAILED_JOBS, String.valueOf(dailyFailedJobs), SOURCE_DAILY_PROGRESS);
            facts.addKnown(
                    DiagnosisFactCodes.DAILY_RUNNING_JOBS, String.valueOf(dailyRunningJobs), SOURCE_DAILY_PROGRESS);
        } else {
            facts.addUnavailable(
                    DiagnosisFactCodes.DAILY_FAILED_JOBS, FactAvailability.NOT_COLLECTED, SOURCE_DAILY_PROGRESS);
            facts.addUnavailable(
                    DiagnosisFactCodes.DAILY_RUNNING_JOBS, FactAvailability.NOT_COLLECTED, SOURCE_DAILY_PROGRESS);
        }

        LocalDate currentBizDate = clock.instant().atZone(resolveBusinessZone()).toLocalDate();
        boolean isCurrentBizDate = bizDate != null && bizDate.equals(currentBizDate);
        if (!isCurrentBizDate) {
            appendRealtimeOpsSummaryFactsUnavailable(facts, FactAvailability.NOT_COLLECTED);
            return;
        }

        ConsoleOpsSummaryResponse summary = fetchOpsSummary(request.tenantId());
        if (summary != null) {
            facts.addKnown(
                    DiagnosisFactCodes.DAILY_SLA_BREACHES, String.valueOf(summary.slaBreaches()), SOURCE_OPS_SUMMARY);
            facts.addKnown(
                    DiagnosisFactCodes.DAILY_OPEN_ALERTS, String.valueOf(summary.openAlerts()), SOURCE_OPS_SUMMARY);
            facts.addKnown(
                    DiagnosisFactCodes.DAILY_CRITICAL_ALERTS,
                    String.valueOf(summary.criticalAlerts()),
                    SOURCE_OPS_SUMMARY);
            facts.addKnown(
                    DiagnosisFactCodes.DAILY_PENDING_APPROVALS,
                    String.valueOf(summary.pendingApprovals()),
                    SOURCE_OPS_SUMMARY);
            facts.addKnown(
                    DiagnosisFactCodes.DAILY_OFFLINE_WORKERS,
                    String.valueOf(summary.offlineWorkers()),
                    SOURCE_OPS_SUMMARY);
            facts.addKnown(
                    DiagnosisFactCodes.DAILY_OUTBOX_FAILURES,
                    String.valueOf(summary.outboxDeliveryFailures()),
                    SOURCE_OPS_SUMMARY);
        } else {
            appendRealtimeOpsSummaryFactsUnavailable(facts, FactAvailability.NOT_COLLECTED);
        }
    }

    private static long sumDailyJobInstanceCounts(
            List<DailyProgressResponse.StatusCount> counts, Set<String> statuses) {
        if (EmptyValues.isEmpty(counts)) {
            return 0L;
        }
        long total = 0L;
        for (DailyProgressResponse.StatusCount row : counts) {
            if (row != null
                    && "JOB_INSTANCE".equals(row.scope())
                    && statuses.contains(row.status())
                    && row.count() != null) {
                total += row.count();
            }
        }
        return total;
    }

    private static void appendRealtimeOpsSummaryFactsUnavailable(FactAccumulator facts, FactAvailability availability) {
        facts.addUnavailable(DiagnosisFactCodes.DAILY_SLA_BREACHES, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_OPEN_ALERTS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_CRITICAL_ALERTS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_PENDING_APPROVALS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_OFFLINE_WORKERS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_OUTBOX_FAILURES, availability, SOURCE_OPS_SUMMARY);
    }

    private static void appendAllDailyFactsWithStatus(FactAccumulator facts, FactAvailability availability) {
        facts.addUnavailable(DiagnosisFactCodes.DAILY_SCHEDULED_DEFINITIONS, availability, SOURCE_DAILY_PROGRESS);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_UNCOVERED_DEFINITIONS, availability, SOURCE_DAILY_PROGRESS);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_FAILED_JOBS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_RUNNING_JOBS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_SLA_BREACHES, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_OPEN_ALERTS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_CRITICAL_ALERTS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_PENDING_APPROVALS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_OFFLINE_WORKERS, availability, SOURCE_OPS_SUMMARY);
        facts.addUnavailable(DiagnosisFactCodes.DAILY_OUTBOX_FAILURES, availability, SOURCE_OPS_SUMMARY);
    }

    private static LocalDate parseBizDateFromTargetId(long targetId) {
        String digits = String.valueOf(targetId);
        if (digits.length() != 8) {
            return null;
        }
        try {
            return LocalDate.parse(digits, BIZ_DATE_ID_FORMATTER);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private DailyProgressResponse fetchDailyProgress(String tenantId, LocalDate bizDate) {
        DailyProgressQueryService service =
                dailyProgressServiceProvider == null ? null : dailyProgressServiceProvider.getIfAvailable();
        if (service == null) {
            return null;
        }
        try {
            return service.queryAuthorized(tenantId, bizDate);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private ConsoleOpsSummaryResponse fetchOpsSummary(String tenantId) {
        ConsoleOpsSummaryPort port = opsSummaryPortProvider == null ? null : opsSummaryPortProvider.getIfAvailable();
        if (port == null) {
            return null;
        }
        try {
            return port.summary(tenantId);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void collectDeadLetterFacts(
            ConsoleQueryApplicationService queryService,
            DiagnosisRequest request,
            Set<String> scopes,
            FactAccumulator facts) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE)) {
            appendAllDeadLetterFactsWithStatus(facts, FactAvailability.UNAUTHORIZED);
            return;
        }
        ConsoleDeadLetterTaskResponse task = fetchDeadLetter(queryService, request);
        if (task == null) {
            appendAllDeadLetterFactsWithStatus(facts, FactAvailability.NOT_COLLECTED);
            return;
        }
        facts.addTextOrMissing(DiagnosisFactCodes.DLQ_SOURCE_TYPE, task.sourceType(), SOURCE_DEAD_LETTER);
        facts.addTextOrMissing(DiagnosisFactCodes.DLQ_REPLAY_STATUS, task.replayStatus(), SOURCE_DEAD_LETTER);
        facts.addNumberOrMissing(DiagnosisFactCodes.DLQ_REPLAY_COUNT, task.replayCount(), SOURCE_DEAD_LETTER);
        facts.addTextOrMissing(DiagnosisFactCodes.DLQ_ERROR_CLASS, task.errorClass(), SOURCE_DEAD_LETTER);
        boolean hasLastReplayResult = EmptyValues.hasText(task.lastReplayResult());
        boolean payloadAvailable = EmptyValues.hasText(task.payloadRef());
        facts.addKnown(
                DiagnosisFactCodes.DLQ_HAS_LAST_REPLAY_RESULT, String.valueOf(hasLastReplayResult), SOURCE_DEAD_LETTER);
        facts.addKnown(DiagnosisFactCodes.DLQ_PAYLOAD_AVAILABLE, String.valueOf(payloadAvailable), SOURCE_DEAD_LETTER);
    }

    private static void appendAllDeadLetterFactsWithStatus(FactAccumulator facts, FactAvailability availability) {
        facts.addUnavailable(DiagnosisFactCodes.DLQ_SOURCE_TYPE, availability, SOURCE_DEAD_LETTER);
        facts.addUnavailable(DiagnosisFactCodes.DLQ_REPLAY_STATUS, availability, SOURCE_DEAD_LETTER);
        facts.addUnavailable(DiagnosisFactCodes.DLQ_REPLAY_COUNT, availability, SOURCE_DEAD_LETTER);
        facts.addUnavailable(DiagnosisFactCodes.DLQ_ERROR_CLASS, availability, SOURCE_DEAD_LETTER);
        facts.addUnavailable(DiagnosisFactCodes.DLQ_HAS_LAST_REPLAY_RESULT, availability, SOURCE_DEAD_LETTER);
        facts.addUnavailable(DiagnosisFactCodes.DLQ_PAYLOAD_AVAILABLE, availability, SOURCE_DEAD_LETTER);
    }

    private ZoneId resolveBusinessZone() {
        BatchTimezoneProvider provider = timezoneProvider == null ? null : timezoneProvider.getIfAvailable();
        return provider != null ? provider.defaultZone() : ZoneId.of(CommonConstants.DEFAULT_TIMEZONE_ID);
    }

    private ConsoleDeadLetterTaskResponse fetchDeadLetter(
            ConsoleQueryApplicationService queryService, DiagnosisRequest request) {
        if (queryService == null) {
            return null;
        }
        try {
            ConsoleDeadLetterTaskResponse task = queryService.deadLetter(request.tenantId(), request.targetId());
            if (task == null
                    || !Long.valueOf(request.targetId()).equals(task.id())
                    || !request.tenantId().equals(task.tenantId())) {
                return null;
            }
            return task;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void collectFileRecordFacts(
            ConsoleQueryApplicationService queryService,
            DiagnosisRequest request,
            Set<String> scopes,
            FactAccumulator facts) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE)) {
            appendAllFileFactsWithStatus(facts, FactAvailability.UNAUTHORIZED);
            return;
        }
        ConsoleFileRecordDetailResponse detail = fetchFileRecordDetail(queryService, request);
        ConsoleFileRecordResponse summary = fetchFileRecordSummary(queryService, request);
        if (detail == null && summary == null) {
            appendAllFileFactsWithStatus(facts, FactAvailability.NOT_COLLECTED);
            return;
        }
        String fileStatus = summary != null ? summary.fileStatus() : extractMetadataString(detail, "fileStatus");
        String bizType = summary != null ? summary.bizType() : extractMetadataString(detail, "bizType");
        String storageType = detail != null ? detail.storageType() : null;
        String checksumStatus = extractMetadataString(detail, "checksumStatus");
        Long dqRejectedCount = extractMetadataLong(detail, "dqRejectedCount");
        String quarantineReason = extractMetadataString(detail, "quarantineReasonCode");

        facts.addTextOrMissing(DiagnosisFactCodes.FILE_STATUS, fileStatus, SOURCE_FILE_RECORD);
        facts.addTextOrMissing(DiagnosisFactCodes.FILE_STORAGE_TYPE, storageType, SOURCE_FILE_RECORD);
        facts.addTextOrMissing(DiagnosisFactCodes.FILE_BIZ_TYPE, bizType, SOURCE_FILE_RECORD);
        facts.addTextOrMissing(DiagnosisFactCodes.FILE_CHECKSUM_STATUS, checksumStatus, SOURCE_FILE_RECORD);
        facts.addNumberOrMissing(DiagnosisFactCodes.FILE_DQ_REJECTED_COUNT, dqRejectedCount, SOURCE_FILE_RECORD);
        facts.addTextOrMissing(DiagnosisFactCodes.FILE_QUARANTINE_REASON_CODE, quarantineReason, SOURCE_FILE_RECORD);
    }

    private static void appendAllFileFactsWithStatus(FactAccumulator facts, FactAvailability availability) {
        facts.addUnavailable(DiagnosisFactCodes.FILE_STATUS, availability, SOURCE_FILE_RECORD);
        facts.addUnavailable(DiagnosisFactCodes.FILE_STORAGE_TYPE, availability, SOURCE_FILE_RECORD);
        facts.addUnavailable(DiagnosisFactCodes.FILE_BIZ_TYPE, availability, SOURCE_FILE_RECORD);
        facts.addUnavailable(DiagnosisFactCodes.FILE_CHECKSUM_STATUS, availability, SOURCE_FILE_RECORD);
        facts.addUnavailable(DiagnosisFactCodes.FILE_DQ_REJECTED_COUNT, availability, SOURCE_FILE_RECORD);
        facts.addUnavailable(DiagnosisFactCodes.FILE_QUARANTINE_REASON_CODE, availability, SOURCE_FILE_RECORD);
    }

    private ConsoleFileRecordDetailResponse fetchFileRecordDetail(
            ConsoleQueryApplicationService queryService, DiagnosisRequest request) {
        if (queryService == null) {
            return null;
        }
        try {
            ConsoleFileRecordDetailResponse detail =
                    queryService.fileRecordDetail(request.tenantId(), request.targetId());
            if (detail == null || !request.tenantId().equals(detail.tenantId())) {
                return null;
            }
            return detail;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private ConsoleFileRecordResponse fetchFileRecordSummary(
            ConsoleQueryApplicationService queryService, DiagnosisRequest request) {
        if (queryService == null) {
            return null;
        }
        try {
            FileChainQueryRequest query = new FileChainQueryRequest();
            query.setTenantId(request.tenantId());
            query.setFileId(String.valueOf(request.targetId()));
            query.setPageNo(1);
            query.setPageSize(FILE_CHAIN_QUERY_LIMIT);
            PageResponse<ConsoleFileRecordResponse> page = queryService.fileChains(query);
            if (page == null || EmptyValues.isEmpty(page.items())) {
                return null;
            }
            Long targetId = request.targetId();
            return page.items().stream()
                    .filter(item -> item != null
                            && targetId.equals(item.id())
                            && request.tenantId().equals(item.tenantId()))
                    .findFirst()
                    .orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String extractMetadataString(ConsoleFileRecordDetailResponse detail, String key) {
        if (detail == null || !(detail.metadataJson() instanceof Map<?, ?> map)) {
            return null;
        }
        Object raw = map.get(key);
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        return EmptyValues.hasText(text) ? text : null;
    }

    private static Long extractMetadataLong(ConsoleFileRecordDetailResponse detail, String key) {
        if (detail == null || !(detail.metadataJson() instanceof Map<?, ?> map)) {
            return null;
        }
        Object raw = map.get(key);
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String text && EmptyValues.hasText(text)) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private void collectWorkflowRunFacts(
            ConsoleQueryApplicationService queryService,
            DiagnosisRequest request,
            Set<String> scopes,
            FactAccumulator facts) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE)) {
            appendAllWorkflowFactsWithStatus(facts, FactAvailability.UNAUTHORIZED);
            return;
        }
        ConsoleWorkflowRunResponse workflowRun = fetchWorkflowRun(queryService, request);
        WorkflowNodeRunCollection nodeRunCollection = fetchWorkflowNodeRuns(queryService, request);

        if (workflowRun == null) {
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_RUN_STATUS, FactAvailability.NOT_COLLECTED, SOURCE_WORKFLOW_RUN);
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_CURRENT_NODE_CODE, FactAvailability.NOT_COLLECTED, SOURCE_WORKFLOW_RUN);
        } else {
            facts.addTextOrMissing(
                    DiagnosisFactCodes.WORKFLOW_RUN_STATUS, workflowRun.runStatus(), SOURCE_WORKFLOW_RUN);
            facts.addTextOrMissing(
                    DiagnosisFactCodes.WORKFLOW_CURRENT_NODE_CODE, workflowRun.currentNodeCode(), SOURCE_WORKFLOW_RUN);
        }

        if (nodeRunCollection == null) {
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_TOTAL_NODE_COUNT,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_WORKFLOW_NODE_RUN);
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_FAILED_NODE_COUNT,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_WORKFLOW_NODE_RUN);
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_RUNNING_NODE_COUNT,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_WORKFLOW_NODE_RUN);
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_WAITING_NODE_COUNT,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_WORKFLOW_NODE_RUN);
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_SKIPPED_NODE_COUNT,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_WORKFLOW_NODE_RUN);
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_FAILED_NODE_CODE,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_WORKFLOW_NODE_RUN);
            facts.addUnavailable(
                    DiagnosisFactCodes.WORKFLOW_FAILED_NODE_ERROR_CODE,
                    FactAvailability.NOT_COLLECTED,
                    SOURCE_WORKFLOW_NODE_RUN);
            return;
        }

        List<ConsoleWorkflowNodeRunResponse> nodeRuns = nodeRunCollection.nodes();
        long failedCount = 0L;
        long runningCount = 0L;
        long waitingCount = 0L;
        long skippedCount = 0L;
        String firstFailedNodeCode = null;
        String firstFailedErrorCode = null;

        for (ConsoleWorkflowNodeRunResponse node : nodeRuns) {
            if (node == null) {
                continue;
            }
            String status = node.nodeStatus() == null ? "" : node.nodeStatus().trim();
            if (FAILED_STEP_STATUSES.contains(status)) {
                failedCount++;
                if (firstFailedNodeCode == null && EmptyValues.hasText(node.nodeCode())) {
                    firstFailedNodeCode = node.nodeCode().trim();
                }
                if (firstFailedErrorCode == null && EmptyValues.hasText(node.errorCode())) {
                    firstFailedErrorCode = node.errorCode().trim();
                }
            } else if (WORKFLOW_RUNNING_NODE_STATUSES.contains(status)) {
                runningCount++;
            } else if (WORKFLOW_WAITING_NODE_STATUSES.contains(status)) {
                waitingCount++;
            } else if (WORKFLOW_SKIPPED_NODE_STATUSES.contains(status)) {
                skippedCount++;
            }
        }

        facts.addKnown(
                DiagnosisFactCodes.WORKFLOW_TOTAL_NODE_COUNT,
                String.valueOf(nodeRunCollection.totalCount()),
                SOURCE_WORKFLOW_NODE_RUN);
        facts.addKnown(
                DiagnosisFactCodes.WORKFLOW_FAILED_NODE_COUNT, String.valueOf(failedCount), SOURCE_WORKFLOW_NODE_RUN);
        facts.addKnown(
                DiagnosisFactCodes.WORKFLOW_RUNNING_NODE_COUNT, String.valueOf(runningCount), SOURCE_WORKFLOW_NODE_RUN);
        facts.addKnown(
                DiagnosisFactCodes.WORKFLOW_WAITING_NODE_COUNT, String.valueOf(waitingCount), SOURCE_WORKFLOW_NODE_RUN);
        facts.addKnown(
                DiagnosisFactCodes.WORKFLOW_SKIPPED_NODE_COUNT, String.valueOf(skippedCount), SOURCE_WORKFLOW_NODE_RUN);
        facts.addTextOrMissing(
                DiagnosisFactCodes.WORKFLOW_FAILED_NODE_CODE, firstFailedNodeCode, SOURCE_WORKFLOW_NODE_RUN);
        facts.addTextOrMissing(
                DiagnosisFactCodes.WORKFLOW_FAILED_NODE_ERROR_CODE, firstFailedErrorCode, SOURCE_WORKFLOW_NODE_RUN);
    }

    private static void appendAllWorkflowFactsWithStatus(FactAccumulator facts, FactAvailability availability) {
        facts.addUnavailable(DiagnosisFactCodes.WORKFLOW_RUN_STATUS, availability, SOURCE_WORKFLOW_RUN);
        facts.addUnavailable(DiagnosisFactCodes.WORKFLOW_CURRENT_NODE_CODE, availability, SOURCE_WORKFLOW_RUN);
        facts.addUnavailable(DiagnosisFactCodes.WORKFLOW_TOTAL_NODE_COUNT, availability, SOURCE_WORKFLOW_NODE_RUN);
        facts.addUnavailable(DiagnosisFactCodes.WORKFLOW_FAILED_NODE_COUNT, availability, SOURCE_WORKFLOW_NODE_RUN);
        facts.addUnavailable(DiagnosisFactCodes.WORKFLOW_RUNNING_NODE_COUNT, availability, SOURCE_WORKFLOW_NODE_RUN);
        facts.addUnavailable(DiagnosisFactCodes.WORKFLOW_WAITING_NODE_COUNT, availability, SOURCE_WORKFLOW_NODE_RUN);
        facts.addUnavailable(DiagnosisFactCodes.WORKFLOW_SKIPPED_NODE_COUNT, availability, SOURCE_WORKFLOW_NODE_RUN);
        facts.addUnavailable(DiagnosisFactCodes.WORKFLOW_FAILED_NODE_CODE, availability, SOURCE_WORKFLOW_NODE_RUN);
        facts.addUnavailable(
                DiagnosisFactCodes.WORKFLOW_FAILED_NODE_ERROR_CODE, availability, SOURCE_WORKFLOW_NODE_RUN);
    }

    private ConsoleWorkflowRunResponse fetchWorkflowRun(
            ConsoleQueryApplicationService queryService, DiagnosisRequest request) {
        if (queryService == null) {
            return null;
        }
        try {
            ConsoleWorkflowRunResponse workflowRun = queryService.workflowRun(request.tenantId(), request.targetId());
            if (workflowRun == null || !request.tenantId().equals(workflowRun.tenantId())) {
                return null;
            }
            return workflowRun;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private WorkflowNodeRunCollection fetchWorkflowNodeRuns(
            ConsoleQueryApplicationService queryService, DiagnosisRequest request) {
        if (queryService == null) {
            return null;
        }
        try {
            List<ConsoleWorkflowNodeRunResponse> allNodes = new ArrayList<>();
            long reportedTotal = -1L;
            for (int pageNo = 1; pageNo <= WORKFLOW_NODE_MAX_PAGES; pageNo++) {
                WorkflowNodeRunQueryRequest query = new WorkflowNodeRunQueryRequest();
                query.setTenantId(request.tenantId());
                query.setWorkflowRunId(request.targetId());
                query.setPageNo(pageNo);
                query.setPageSize(WORKFLOW_NODE_QUERY_LIMIT);
                PageResponse<ConsoleWorkflowNodeRunResponse> page = queryService.workflowNodeRuns(query);
                if (page == null || EmptyValues.isEmpty(page.items())) {
                    break;
                }
                allNodes.addAll(page.items());
                if (page.total() > reportedTotal) {
                    reportedTotal = page.total();
                }
                boolean reachedTotal = page.total() > 0L && allNodes.size() >= page.total();
                boolean partialPage = page.items().size() < WORKFLOW_NODE_QUERY_LIMIT;
                if (reachedTotal || partialPage) {
                    break;
                }
            }
            long totalCount = Math.max(allNodes.size(), reportedTotal);
            return new WorkflowNodeRunCollection(allNodes, totalCount);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private record WorkflowNodeRunCollection(List<ConsoleWorkflowNodeRunResponse> nodes, long totalCount) {}

    private ConsoleJobInstanceResponse fetchJobInstance(
            ConsoleQueryApplicationService queryService, DiagnosisRequest request, Set<String> scopes) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE) || queryService == null) {
            return null;
        }
        try {
            ConsoleJobInstanceResponse instance = queryService.jobInstance(request.tenantId(), request.targetId());
            if (instance == null || !request.tenantId().equals(instance.tenantId())) {
                return null;
            }
            return instance;
        } catch (RuntimeException ex) {
            // 采集失败按缺测处理，不抛异常栈也不填 0。
            return null;
        }
    }

    private StepFacts fetchStepFacts(
            ConsoleQueryApplicationService queryService, DiagnosisRequest request, Set<String> scopes) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE) || queryService == null) {
            return StepFacts.EMPTY;
        }
        JobStepInstanceQueryRequest stepQuery = new JobStepInstanceQueryRequest();
        stepQuery.setTenantId(request.tenantId());
        stepQuery.setJobInstanceId(request.targetId());
        stepQuery.setPageNo(1);
        stepQuery.setPageSize(STEP_QUERY_LIMIT);
        try {
            PageResponse<ConsoleJobStepInstanceResponse> page = queryService.jobStepInstances(stepQuery);
            if (page == null || EmptyValues.isEmpty(page.items())) {
                return StepFacts.EMPTY;
            }
            return extractStepFacts(page.items());
        } catch (RuntimeException ex) {
            // 步骤查询异常按缺测处理，禁止透传异常栈。
            return StepFacts.EMPTY;
        }
    }

    private static StepFacts extractStepFacts(List<ConsoleJobStepInstanceResponse> steps) {
        String failedStepCode = null;
        String errorCode = null;
        for (ConsoleJobStepInstanceResponse step : steps) {
            if (step == null) {
                continue;
            }
            boolean isFailedStep =
                    (EmptyValues.hasText(step.stepStatus()) && FAILED_STEP_STATUSES.contains(step.stepStatus()))
                            || EmptyValues.hasText(step.errorCode());
            if (isFailedStep) {
                if (failedStepCode == null && EmptyValues.hasText(step.stepCode())) {
                    failedStepCode = step.stepCode();
                }
                if (errorCode == null && EmptyValues.hasText(step.errorCode())) {
                    errorCode = step.errorCode();
                }
            }
        }
        return new StepFacts(failedStepCode, errorCode);
    }

    private ConsoleQueryApplicationService.JobInstanceAttemptFact fetchAttemptFact(
            ConsoleQueryApplicationService queryService, DiagnosisRequest request, Set<String> scopes) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE) || queryService == null) {
            return null;
        }
        try {
            Optional<ConsoleQueryApplicationService.JobInstanceAttemptFact> result =
                    queryService.jobInstanceAttemptFact(request.tenantId(), request.targetId());
            if (result == null || result.isEmpty()) { // empty-check: allow - Optional absence check
                return null;
            }
            return result.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Boolean detectNewerAttempt(
            ConsoleQueryApplicationService queryService,
            DiagnosisRequest request,
            ConsoleJobInstanceResponse instance,
            ConsoleQueryApplicationService.JobInstanceAttemptFact attemptFact,
            Set<String> scopes) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE) || queryService == null || instance == null) {
            return null;
        }
        if (attemptFact != null) {
            return attemptFact.hasNewerAttempt();
        }
        if (EmptyValues.isBlank(instance.jobCode()) || instance.bizDate() == null) {
            return null;
        }
        JobInstanceQueryRequest peerQuery = new JobInstanceQueryRequest();
        peerQuery.setTenantId(request.tenantId());
        peerQuery.setExactJobCode(instance.jobCode());
        peerQuery.setBizDate(instance.bizDate().toString());
        peerQuery.setPageNo(1);
        peerQuery.setPageSize(PEER_ATTEMPT_QUERY_LIMIT);
        try {
            PageResponse<ConsoleJobInstanceResponse> page = queryService.jobInstances(peerQuery);
            if (page == null) {
                return null;
            }
            List<ConsoleJobInstanceResponse> peers = page.items();
            if (EmptyValues.isEmpty(peers)) {
                return Boolean.FALSE;
            }
            for (ConsoleJobInstanceResponse peer : peers) {
                if (peer == null
                        || !request.tenantId().equals(peer.tenantId())
                        || Objects.equals(peer.id(), request.targetId())) {
                    continue;
                }
                boolean isChildRetry = peer.parentInstanceId() != null && peer.parentInstanceId() == request.targetId();
                if (isChildRetry) {
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        } catch (RuntimeException ex) {
            // 同业务日重试查询异常按缺测处理，不默认判定为 false。
            return null;
        }
    }

    private ConsoleInstanceDiagnosisResponse fetchClusterDiagnosis(String tenantId, long instanceId) {
        ConsoleClusterDiagnosticService service =
                clusterDiagnosticServiceProvider == null ? null : clusterDiagnosticServiceProvider.getIfAvailable();
        if (service == null) {
            return null;
        }
        try {
            ConsoleInstanceDiagnosisResponse response = service.instanceDiagnosis(tenantId, instanceId);
            if (response == null) {
                return null;
            }
            if (EmptyValues.hasText(response.tenantId()) && !tenantId.equals(response.tenantId())) {
                return null;
            }
            return response;
        } catch (RuntimeException ex) {
            // 深度诊断采集异常按缺测处理，绝不填 0 或泄露异常栈。
            return null;
        }
    }

    private static void appendBasicFacts(
            FactAccumulator facts,
            Set<String> scopes,
            ConsoleJobInstanceResponse instance,
            ConsoleQueryApplicationService.JobInstanceAttemptFact attemptFact,
            StepFacts stepFacts,
            Boolean hasNewerAttempt) {
        if (!scopes.contains(DiagnosisFieldScopes.BASIC_INSTANCE)) {
            facts.addUnavailable(
                    DiagnosisFactCodes.INSTANCE_STATUS, FactAvailability.UNAUTHORIZED, SOURCE_JOB_INSTANCE);
            facts.addUnavailable(
                    DiagnosisFactCodes.CURRENT_ATTEMPT_NO, FactAvailability.UNAUTHORIZED, SOURCE_JOB_INSTANCE);
            facts.addUnavailable(DiagnosisFactCodes.FAILURE_CLASS, FactAvailability.UNAUTHORIZED, SOURCE_JOB_INSTANCE);
            facts.addUnavailable(
                    DiagnosisFactCodes.ERROR_CODE, FactAvailability.UNAUTHORIZED, SOURCE_JOB_STEP_INSTANCE);
            facts.addUnavailable(
                    DiagnosisFactCodes.FAILED_STEP_CODE, FactAvailability.UNAUTHORIZED, SOURCE_JOB_STEP_INSTANCE);
            facts.addUnavailable(
                    DiagnosisFactCodes.HAS_NEWER_ATTEMPT, FactAvailability.UNAUTHORIZED, SOURCE_JOB_INSTANCE);
            return;
        }
        facts.addTextOrMissing(
                DiagnosisFactCodes.INSTANCE_STATUS,
                instance == null ? null : instance.instanceStatus(),
                SOURCE_JOB_INSTANCE);
        facts.addNumberOrMissing(
                DiagnosisFactCodes.CURRENT_ATTEMPT_NO,
                attemptFact == null ? null : attemptFact.runAttempt(),
                SOURCE_JOB_INSTANCE);
        facts.addTextOrMissing(
                DiagnosisFactCodes.FAILURE_CLASS,
                instance == null ? null : instance.failureClass(),
                SOURCE_JOB_INSTANCE);
        facts.addTextOrMissing(DiagnosisFactCodes.ERROR_CODE, stepFacts.errorCode(), SOURCE_JOB_STEP_INSTANCE);
        facts.addTextOrMissing(
                DiagnosisFactCodes.FAILED_STEP_CODE, stepFacts.failedStepCode(), SOURCE_JOB_STEP_INSTANCE);
        facts.addBooleanOrMissing(DiagnosisFactCodes.HAS_NEWER_ATTEMPT, hasNewerAttempt, SOURCE_JOB_INSTANCE);
    }

    private static void appendClusterFacts(
            FactAccumulator facts, boolean clusterAuthorized, ConsoleInstanceDiagnosisResponse clusterDiag) {
        if (!clusterAuthorized) {
            appendAllClusterFactsWithStatus(facts, FactAvailability.UNAUTHORIZED);
            return;
        }
        if (clusterDiag == null || clusterDiag.summary() == null) {
            appendAllClusterFactsWithStatus(facts, FactAvailability.NOT_COLLECTED);
            return;
        }
        DiagnosisSummary summary = clusterDiag.summary();
        List<StatusCount> taskCounts = summary.taskStatusCounts();
        if (taskCounts == null) {
            facts.addUnavailable(
                    DiagnosisFactCodes.READY_TASK_COUNT, FactAvailability.NOT_COLLECTED, SOURCE_CLUSTER_DIAGNOSTIC);
            facts.addUnavailable(
                    DiagnosisFactCodes.RUNNING_TASK_COUNT, FactAvailability.NOT_COLLECTED, SOURCE_CLUSTER_DIAGNOSTIC);
            facts.addUnavailable(
                    DiagnosisFactCodes.FAILED_TASK_COUNT, FactAvailability.NOT_COLLECTED, SOURCE_CLUSTER_DIAGNOSTIC);
        } else {
            long readyCount = sumStatusCounts(taskCounts, Set.of("READY"));
            long runningCount = sumStatusCounts(taskCounts, Set.of("RUNNING"));
            long failedCount = sumStatusCounts(taskCounts, FAILED_TASK_STATUSES);
            facts.addKnown(DiagnosisFactCodes.READY_TASK_COUNT, String.valueOf(readyCount), SOURCE_CLUSTER_DIAGNOSTIC);
            facts.addKnown(
                    DiagnosisFactCodes.RUNNING_TASK_COUNT, String.valueOf(runningCount), SOURCE_CLUSTER_DIAGNOSTIC);
            facts.addKnown(
                    DiagnosisFactCodes.FAILED_TASK_COUNT, String.valueOf(failedCount), SOURCE_CLUSTER_DIAGNOSTIC);
        }

        // ConsoleClusterDiagnosticMapper 未按租约到期时间做全量聚合且返回上限 20 条，不能将空列表或 Worker 异常误判为租约过期数。
        if (clusterDiag.findings() == null) {
            facts.addUnavailable(
                    DiagnosisFactCodes.EXPIRED_LEASE_COUNT, FactAvailability.NOT_COLLECTED, SOURCE_CLUSTER_DIAGNOSTIC);
        } else {
            long expiredLeaseCount = countExpiredLeaseFindings(clusterDiag.findings());
            if (expiredLeaseCount > 0) {
                facts.addKnown(
                        DiagnosisFactCodes.EXPIRED_LEASE_COUNT,
                        String.valueOf(expiredLeaseCount),
                        SOURCE_CLUSTER_DIAGNOSTIC);
            } else {
                facts.addUnavailable(
                        DiagnosisFactCodes.EXPIRED_LEASE_COUNT,
                        FactAvailability.NOT_COLLECTED,
                        SOURCE_CLUSTER_DIAGNOSTIC);
            }
        }

        List<OutboxStatusCount> outboxCounts = summary.outboxStatusCounts();
        if (outboxCounts == null) {
            facts.addUnavailable(
                    DiagnosisFactCodes.OUTBOX_PENDING_COUNT, FactAvailability.NOT_COLLECTED, SOURCE_CLUSTER_DIAGNOSTIC);
            facts.addUnavailable(
                    DiagnosisFactCodes.OUTBOX_FAILED_COUNT, FactAvailability.NOT_COLLECTED, SOURCE_CLUSTER_DIAGNOSTIC);
        } else {
            facts.addKnown(
                    DiagnosisFactCodes.OUTBOX_PENDING_COUNT,
                    String.valueOf(sumOutboxCounts(outboxCounts, PENDING_OUTBOX_STATUSES)),
                    SOURCE_CLUSTER_DIAGNOSTIC);
            facts.addKnown(
                    DiagnosisFactCodes.OUTBOX_FAILED_COUNT,
                    String.valueOf(sumOutboxCounts(outboxCounts, FAILED_OUTBOX_STATUSES)),
                    SOURCE_CLUSTER_DIAGNOSTIC);
        }

        facts.addNumberOrMissing(
                DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS,
                summary.onlineWorkersForGroup(),
                SOURCE_CLUSTER_DIAGNOSTIC);
        facts.addUnavailable(
                DiagnosisFactCodes.SHARED_POOL_FALLBACK_ONLINE_WORKERS,
                FactAvailability.NOT_COLLECTED,
                SOURCE_CLUSTER_DIAGNOSTIC);
    }

    private static void appendAllClusterFactsWithStatus(FactAccumulator facts, FactAvailability availability) {
        facts.addUnavailable(DiagnosisFactCodes.READY_TASK_COUNT, availability, SOURCE_CLUSTER_DIAGNOSTIC);
        facts.addUnavailable(DiagnosisFactCodes.RUNNING_TASK_COUNT, availability, SOURCE_CLUSTER_DIAGNOSTIC);
        facts.addUnavailable(DiagnosisFactCodes.FAILED_TASK_COUNT, availability, SOURCE_CLUSTER_DIAGNOSTIC);
        facts.addUnavailable(DiagnosisFactCodes.EXPIRED_LEASE_COUNT, availability, SOURCE_CLUSTER_DIAGNOSTIC);
        facts.addUnavailable(DiagnosisFactCodes.OUTBOX_PENDING_COUNT, availability, SOURCE_CLUSTER_DIAGNOSTIC);
        facts.addUnavailable(DiagnosisFactCodes.OUTBOX_FAILED_COUNT, availability, SOURCE_CLUSTER_DIAGNOSTIC);
        facts.addUnavailable(DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS, availability, SOURCE_CLUSTER_DIAGNOSTIC);
        facts.addUnavailable(
                DiagnosisFactCodes.SHARED_POOL_FALLBACK_ONLINE_WORKERS, availability, SOURCE_CLUSTER_DIAGNOSTIC);
    }

    private static long sumStatusCounts(List<StatusCount> rows, Set<String> statuses) {
        long total = 0L;
        for (StatusCount row : rows) {
            if (row != null && row.status() != null && statuses.contains(row.status()) && row.count() != null) {
                total += row.count();
            }
        }
        return total;
    }

    private static long sumOutboxCounts(List<OutboxStatusCount> rows, Set<String> statuses) {
        long total = 0L;
        for (OutboxStatusCount row : rows) {
            if (row != null && row.status() != null && statuses.contains(row.status()) && row.count() != null) {
                total += row.count();
            }
        }
        return total;
    }

    private static long countExpiredLeaseFindings(List<Finding> findings) {
        long count = 0L;
        for (Finding finding : findings) {
            if (finding != null
                    && EmptyValues.hasText(finding.reasonCode())
                    && EXPIRED_LEASE_REASON_CODES.contains(finding.reasonCode())) {
                count++;
            }
        }
        return count;
    }

    private static boolean isAttemptConflict(
            ConsoleJobInstanceResponse instance,
            Boolean hasNewerAttempt,
            ConsoleInstanceDiagnosisResponse clusterDiag) {
        if (Boolean.TRUE.equals(hasNewerAttempt)) {
            return true;
        }
        if (instance == null || clusterDiag == null || clusterDiag.instance() == null) {
            return false;
        }
        String basicStatus = instance.instanceStatus();
        String clusterStatus = clusterDiag.instance().instanceStatus();
        return EmptyValues.hasText(basicStatus)
                && EmptyValues.hasText(clusterStatus)
                && !basicStatus.equals(clusterStatus);
    }

    private record StepFacts(String failedStepCode, String errorCode) {
        private static final StepFacts EMPTY = new StepFacts(null, null);
    }

    private static final class FactAccumulator {

        private final Instant collectedAt;
        private final Instant validUntil;
        private final List<EvidenceFact> facts = new ArrayList<>();
        private int sequence = 1;

        private FactAccumulator(Instant collectedAt, Instant validUntil) {
            this.collectedAt = collectedAt;
            this.validUntil = validUntil;
        }

        private void addKnown(String code, String value, String source) {
            facts.add(new EvidenceFact(
                    nextId(), code, FactAvailability.KNOWN, value, source, collectedAt, collectedAt, validUntil));
        }

        private void addUnavailable(String code, FactAvailability availability, String source) {
            facts.add(
                    new EvidenceFact(nextId(), code, availability, null, source, collectedAt, collectedAt, validUntil));
        }

        private void addTextOrMissing(String code, String value, String source) {
            if (EmptyValues.hasText(value)) {
                addKnown(code, value.trim(), source);
            } else {
                addUnavailable(code, FactAvailability.NOT_COLLECTED, source);
            }
        }

        private void addNumberOrMissing(String code, Number value, String source) {
            if (value != null) {
                addKnown(code, String.valueOf(value), source);
            } else {
                addUnavailable(code, FactAvailability.NOT_COLLECTED, source);
            }
        }

        private void addBooleanOrMissing(String code, Boolean value, String source) {
            if (value != null) {
                addKnown(code, String.valueOf(value), source);
            } else {
                addUnavailable(code, FactAvailability.NOT_COLLECTED, source);
            }
        }

        private String nextId() {
            return "E" + sequence++;
        }

        private List<EvidenceFact> build() {
            return List.copyOf(facts);
        }
    }
}
