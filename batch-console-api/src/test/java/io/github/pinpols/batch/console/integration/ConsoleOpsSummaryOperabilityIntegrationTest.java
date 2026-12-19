package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.pinpols.batch.console.BatchConsoleApiApplication;
import io.github.pinpols.batch.console.application.ops.ConsoleOpsSummaryPort;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse.IntakeDigestSummary;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * 业务可运营性专项本地真实 PostgreSQL 联验（OPS-20261219-01/02/03）：
 * 覆盖 O1 双日历/前日遗留/Workflow 启动不变式与补跑、O3 告警与 SLA 违约隔离、
 * O4 result_version 结果生效聚合、O5 五组负载排空估算校准。
 */
@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@DisplayName("业务可运营性专项真实 PostgreSQL 联验 (O1 / O3 / O4 / O5)")
class ConsoleOpsSummaryOperabilityIntegrationTest extends AbstractIntegrationTest {

    private static final LocalDate BIZ_DATE = LocalDate.of(2026, 12, 19);
    private static final LocalDate PREV_BIZ_DATE = LocalDate.of(2026, 12, 18);

    private final JdbcTemplate jdbcTemplate;
    private final ConsoleOpsSummaryPort opsSummaryPort;
    private final ConsoleQueryCacheService cacheService;

    @Autowired
    ConsoleOpsSummaryOperabilityIntegrationTest(
            JdbcTemplate jdbcTemplate, ConsoleOpsSummaryPort opsSummaryPort, ConsoleQueryCacheService cacheService) {
        this.jdbcTemplate = jdbcTemplate;
        this.opsSummaryPort = opsSummaryPort;
        this.cacheService = cacheService;
    }

    @Test
    @DisplayName("O1: 双日历并行 + 前日遗留隔离 + Workflow 3 节点启动不变式 (3->3->3) 与补跑 (+1->4)")
    void shouldKeepPlannedTotalInvariantAcrossDualCalendarsAndWorkflowLaunchStages() {
        String tenantId = unique("ops-o1");
        String calA = unique("CAL_A");
        String calB = unique("CAL_B");
        Instant cutoff = Instant.now().plus(4, ChronoUnit.HOURS);

        insertCalendar(tenantId, calA);
        insertCalendar(tenantId, calB);
        insertOpenBatchDay(tenantId, calA, BIZ_DATE, cutoff);
        insertOpenBatchDay(tenantId, calB, BIZ_DATE, cutoff);

        String jobCode1 = unique("J1");
        String jobCode2 = unique("J2");
        String jobCode3 = unique("J3");
        Long jobDef1 = insertJobDefinition(tenantId, calA, jobCode1);
        Long jobDef2 = insertJobDefinition(tenantId, calA, jobCode2);
        Long jobDef3 = insertJobDefinition(tenantId, calA, jobCode3);
        Long prevJobDef = insertJobDefinition(tenantId, calB, unique("J_PREV"));

        // 前日遗留未结实例 + 当日 dry-run 实例，均不得污染当日 bizDateTotalJobs
        insertJobInstance(tenantId, prevJobDef, "J_PREV", PREV_BIZ_DATE, "WAITING", false, null, null, null);
        insertJobInstance(tenantId, jobDef1, jobCode1, BIZ_DATE, "RUNNING", true, null, null, null);

        Long wfDefId = insertWorkflowDefinition(tenantId, calA, unique("WF_O1"));
        insertWorkflowJobNode(tenantId, wfDefId, "N1", jobCode1);
        insertWorkflowJobNode(tenantId, wfDefId, "N2", jobCode2);
        insertWorkflowJobNode(tenantId, wfDefId, "N3", jobCode3);

        String requestId = unique("req-o1");
        Long occurrenceId = insertScheduledOccurrence(tenantId, wfDefId, "WF_O1", calA, BIZ_DATE, null, "PLANNED");

        // 阶段 0：尚未启动任何节点 -> 应办总数 3，未实例化 3，开放业务日 2
        evictSummaryCache(tenantId);
        ConsoleOpsSummaryResponse stage0 = opsSummaryPort.summary(tenantId);
        assertThat(stage0.activeBizDate()).isEqualTo(BIZ_DATE);
        assertThat(stage0.openBatchDayCount()).isEqualTo(2L);
        assertThat(stage0.uninstantiatedPlannedJobs()).isEqualTo(3L);
        assertThat(stage0.bizDateTotalJobs()).isEqualTo(3L);

        // 阶段 1：Workflow 已触发，仅 N1 实例化 -> 应办总数仍为 3（1 已建 + 2 未建）
        Long triggerReqId = insertTriggerRequest(tenantId, requestId, wfDefId, BIZ_DATE);
        linkOccurrenceRequest(tenantId, occurrenceId, requestId);
        Long wfRunId = insertWorkflowRun(tenantId, wfDefId, triggerReqId, BIZ_DATE);
        Long inst1 = insertJobInstance(tenantId, jobDef1, "J1", BIZ_DATE, "RUNNING", false, null, null, null);
        insertWorkflowNodeRun(tenantId, wfRunId, "N1", inst1);

        evictSummaryCache(tenantId);
        ConsoleOpsSummaryResponse stage1 = opsSummaryPort.summary(tenantId);
        assertThat(stage1.uninstantiatedPlannedJobs()).isEqualTo(2L);
        assertThat(stage1.bizDateTotalJobs()).isEqualTo(3L);

        // 阶段 2：N2/N3 全部实例化 + 1 条补跑实例 -> 未实例化归零，应办总数 4
        Long inst2 = insertJobInstance(tenantId, jobDef2, "J2", BIZ_DATE, "WAITING", false, null, null, null);
        Long inst3 = insertJobInstance(tenantId, jobDef3, "J3", BIZ_DATE, "SUCCESS", false, null, null, null);
        insertWorkflowNodeRun(tenantId, wfRunId, "N2", inst2);
        insertWorkflowNodeRun(tenantId, wfRunId, "N3", inst3);
        insertJobInstance(tenantId, jobDef1, "J1", BIZ_DATE, "CREATED", false, null, null, null);

        evictSummaryCache(tenantId);
        ConsoleOpsSummaryResponse stage2 = opsSummaryPort.summary(tenantId);
        assertThat(stage2.uninstantiatedPlannedJobs()).isZero();
        assertThat(stage2.bizDateTotalJobs()).isEqualTo(4L);
        assertThat(stage2.waitingJobs()).isEqualTo(1L);
        assertThat(stage2.notStartedJobs()).isEqualTo(1L);
    }

    @Test
    @DisplayName("O3: 普通告警、严重告警与 SLA 违约四样本严格隔离，不交叉污染")
    void shouldIsolateSlaBreachesFromOrdinaryOpenAlerts() {
        String tenantId = unique("ops-o3");
        String cal = unique("CAL_O3");
        insertCalendar(tenantId, cal);
        insertOpenBatchDay(tenantId, cal, BIZ_DATE, Instant.now().plus(4, ChronoUnit.HOURS));
        Long jobDef = insertJobDefinition(tenantId, cal, unique("J_O3"));

        // 2 条普通 OPEN 告警 + 1 条 CRITICAL OPEN 告警 + 1 条已关闭 CLOSED 告警
        insertAlertEvent(tenantId, "JOB_FAILED", "WARN", "OPEN");
        insertAlertEvent(tenantId, "WORKER_OFFLINE", "WARN", "OPEN");
        insertAlertEvent(tenantId, "JOB_DURATION_SLA_BREACH", "CRITICAL", "OPEN");
        insertAlertEvent(tenantId, "WORKFLOW_DEADLINE_SLA_BREACH", "CRITICAL", "CLOSED");

        // 1 条在途且已超 SLA 截止时间的作业 + 1 条已恢复成功的超期作业（不应计入当前 SLA 违约）
        Instant pastDeadline = Instant.now().minus(1, ChronoUnit.HOURS);
        insertJobInstance(tenantId, jobDef, "J_O3", BIZ_DATE, "RUNNING", false, pastDeadline, null, null);
        insertJobInstance(tenantId, jobDef, "J_O3", BIZ_DATE, "SUCCESS", false, pastDeadline, null, null);

        evictSummaryCache(tenantId);
        ConsoleOpsSummaryResponse summary = opsSummaryPort.summary(tenantId);
        assertThat(summary.openAlerts()).isEqualTo(3L);
        assertThat(summary.criticalAlerts()).isEqualTo(1L);
        assertThat(summary.slaBreaches()).isEqualTo(1L);
    }

    @Test
    @DisplayName("O4: 真实 result_version 聚合区分 EFFECTIVE / PENDING / SUPERSEDED / 无版本行")
    void shouldAggregateEffectiveAndPendingEffectiveAgainstResultVersion() {
        String tenantId = unique("ops-o4");
        String cal = unique("CAL_O4");
        insertCalendar(tenantId, cal);
        insertOpenBatchDay(tenantId, cal, BIZ_DATE, Instant.now().plus(4, ChronoUnit.HOURS));
        Long jobDef = insertJobDefinition(tenantId, cal, unique("J_O4"));

        Long effectiveInst = insertJobInstance(tenantId, jobDef, "J_O4", BIZ_DATE, "SUCCESS", false, null, null, null);
        Long pendingInst = insertJobInstance(tenantId, jobDef, "J_O4", BIZ_DATE, "SUCCESS", false, null, null, null);
        Long supersededInst = insertJobInstance(tenantId, jobDef, "J_O4", BIZ_DATE, "SUCCESS", false, null, null, null);
        insertJobInstance(tenantId, jobDef, "J_O4", BIZ_DATE, "SUCCESS", false, null, null, null);

        insertResultVersion(tenantId, unique("bk-eff"), 1, effectiveInst, "EFFECTIVE");
        insertResultVersion(tenantId, unique("bk-pend"), 1, pendingInst, "PENDING");
        insertResultVersion(tenantId, unique("bk-sup"), 1, supersededInst, "SUPERSEDED");

        evictSummaryCache(tenantId);
        ConsoleOpsSummaryResponse summary = opsSummaryPort.summary(tenantId);
        assertThat(summary.bizDateTotalJobs()).isEqualTo(4L);
        // EFFECTIVE (1) + 无 result_version 行 (1) = 2；PENDING (1) 计入待生效；SUPERSEDED 既不计有效也不计待审
        assertThat(summary.completedEffective()).isEqualTo(2L);
        assertThat(summary.succeededPendingEffective()).isEqualTo(1L);
    }

    @Test
    @DisplayName("O5: 五组负载场景排空估算与默认兜底依据校准")
    void shouldCalibrateIntakeDigestAcrossFiveLoadScenarios() {
        // 场景 1：空负载（0 待办）
        String tenantEmpty = unique("ops-o5-empty");
        setupTenantWithWindowAndWorkers(tenantEmpty, 4, 180, 120);
        IntakeDigestSummary s1 = opsSummaryPort.summary(tenantEmpty).intakeDigest();
        assertThat(s1.backlogCount()).isZero();
        assertThat(s1.estimatedDrainMinutes()).isZero();
        assertThat(s1.avgJobMinutes()).isEqualTo(2);
        assertThat(s1.usedDefaultAvgDuration()).isFalse();
        assertThat(s1.usedDefaultCutoff()).isFalse();
        assertThat(s1.onlineMaxConcurrentSlots()).isEqualTo(4);

        // 场景 2：轻载（2 待办 / 4 槽 / 均值 2 分钟 / 距截止 180 分钟）-> 预计 ceil(2*2/4)=1 分钟
        String tenantLight = unique("ops-o5-light");
        Long lightJob = setupTenantWithWindowAndWorkers(tenantLight, 4, 180, 120);
        for (int i = 0; i < 2; i++) {
            insertJobInstance(tenantLight, lightJob, "J_O5", BIZ_DATE, "WAITING", false, null, null, null);
        }
        IntakeDigestSummary s2 = opsSummaryPort.summary(tenantLight).intakeDigest();
        assertThat(s2.backlogCount()).isEqualTo(2);
        assertThat(s2.estimatedDrainMinutes()).isEqualTo(1);
        assertThat(s2.suggestBackpressureReview()).isFalse();

        // 场景 3：中载（8 待办 / 4 槽 / 均值 5 分钟 / 距截止 60 分钟）-> 预计 10 分钟
        String tenantMedium = unique("ops-o5-med");
        Long medJob = setupTenantWithWindowAndWorkers(tenantMedium, 4, 60, 300);
        for (int i = 0; i < 8; i++) {
            insertJobInstance(tenantMedium, medJob, "J_O5", BIZ_DATE, "CREATED", false, null, null, null);
        }
        IntakeDigestSummary s3 = opsSummaryPort.summary(tenantMedium).intakeDigest();
        assertThat(s3.backlogCount()).isEqualTo(8);
        assertThat(s3.avgJobMinutes()).isEqualTo(5);
        assertThat(s3.estimatedDrainMinutes()).isEqualTo(10);

        // 场景 4：重载（20 待办 / 2 槽 / 均值 5 分钟 / 距截止 30 分钟）-> 预计 50 分钟，触发高压预警
        String tenantHeavy = unique("ops-o5-heavy");
        Long heavyJob = setupTenantWithWindowAndWorkers(tenantHeavy, 2, 30, 300);
        for (int i = 0; i < 20; i++) {
            insertJobInstance(tenantHeavy, heavyJob, "J_O5", BIZ_DATE, "WAITING", false, null, null, null);
        }
        IntakeDigestSummary s4 = opsSummaryPort.summary(tenantHeavy).intakeDigest();
        assertThat(s4.backlogCount()).isEqualTo(20);
        assertThat(s4.estimatedDrainMinutes()).isEqualTo(50);
        assertThat(s4.suggestBackpressureReview()).isTrue();
        assertThat(s4.level()).isIn("HIGH", "CRITICAL");

        // 场景 5：默认兜底（无历史完成样本、无开放窗口截止时间）
        String tenantFallback = unique("ops-o5-fallback");
        IntakeDigestSummary s5 = opsSummaryPort.summary(tenantFallback).intakeDigest();
        assertThat(s5.usedDefaultAvgDuration()).isTrue();
        assertThat(s5.usedDefaultCutoff()).isTrue();
        assertThat(s5.avgJobMinutes()).isEqualTo(2);
        assertThat(s5.onlineMaxConcurrentSlots()).isZero();
    }

    private Long setupTenantWithWindowAndWorkers(
            String tenantId, int maxConcurrentSlots, int minutesToCutoff, int historicalDurationSeconds) {
        String cal = unique("CAL_O5");
        insertCalendar(tenantId, cal);
        insertOpenBatchDay(tenantId, cal, BIZ_DATE, Instant.now().plus(minutesToCutoff, ChronoUnit.MINUTES));
        insertOnlineWorker(tenantId, maxConcurrentSlots);
        Long jobDef = insertJobDefinition(tenantId, cal, unique("J_O5"));
        Instant finished = Instant.now().minus(1, ChronoUnit.HOURS);
        Instant started = finished.minus(historicalDurationSeconds, ChronoUnit.SECONDS);
        insertJobInstance(tenantId, jobDef, "J_O5", PREV_BIZ_DATE, "SUCCESS", false, null, started, finished);
        evictSummaryCache(tenantId);
        return jobDef;
    }

    private void evictSummaryCache(String tenantId) {
        cacheService.evictDashboard(tenantId);
    }

    private void insertCalendar(String tenantId, String calendarCode) {
        String sql = "insert into batch.business_calendar (tenant_id, calendar_code, calendar_name, timezone) "
                + "values (?, ?, 'Operability Cal', 'Asia/Shanghai')";
        jdbcTemplate.update(sql, tenantId, calendarCode);
    }

    private void insertOpenBatchDay(String tenantId, String calendarCode, LocalDate bizDate, Instant cutoffAt) {
        String sql = "insert into batch.batch_day_instance (tenant_id, calendar_code, biz_date, day_status, "
                + "open_at, cutoff_at) values (?, ?, ?, 'OPEN', current_timestamp, ?)";
        jdbcTemplate.update(sql, tenantId, calendarCode, bizDate, Timestamp.from(cutoffAt));
    }

    private Long insertJobDefinition(String tenantId, String calendarCode, String jobCode) {
        String sql = "insert into batch.job_definition (tenant_id, job_code, job_name, job_type, schedule_type, "
                + "timezone, calendar_code) values (?, ?, 'Ops Test Job', 'GENERAL', 'MANUAL', 'Asia/Shanghai', ?) "
                + "returning id";
        return jdbcTemplate.queryForObject(sql, Long.class, tenantId, jobCode, calendarCode);
    }

    private Long insertJobInstance(
            String tenantId,
            Long definitionId,
            String jobCode,
            LocalDate bizDate,
            String status,
            boolean dryRun,
            Instant deadlineAt,
            Instant startedAt,
            Instant finishedAt) {
        String suffix = UUID.randomUUID().toString();
        String sql = """
                insert into batch.job_instance (
                  tenant_id, job_definition_id, job_code, instance_no, biz_date, trigger_type,
                  instance_status, priority, dedup_key, expected_partition_count,
                  success_partition_count, failed_partition_count, trace_id, dry_run,
                  calendar_code, deadline_at, started_at, finished_at
                ) values (
                  ?, ?, ?, ?, ?, 'MANUAL', ?, 5, ?, 0, 0, 0, ?, ?,
                  (select calendar_code from batch.job_definition where tenant_id = ? and id = ?),
                  ?, ?, ?
                ) returning id
                """;
        return jdbcTemplate.queryForObject(
                sql,
                Long.class,
                tenantId,
                definitionId,
                jobCode,
                "INST-" + suffix,
                bizDate,
                status,
                "DEDUP-" + suffix,
                "TRACE-" + suffix,
                dryRun,
                tenantId,
                definitionId,
                deadlineAt != null ? Timestamp.from(deadlineAt) : null,
                startedAt != null ? Timestamp.from(startedAt) : null,
                finishedAt != null ? Timestamp.from(finishedAt) : null);
    }

    private Long insertWorkflowDefinition(String tenantId, String calendarCode, String workflowCode) {
        String sql = "insert into batch.workflow_definition (tenant_id, workflow_code, workflow_name, workflow_type, "
                + "version, enabled, calendar_code) values (?, ?, ?, 'DAG', 1, true, ?) returning id";
        return jdbcTemplate.queryForObject(sql, Long.class, tenantId, workflowCode, workflowCode, calendarCode);
    }

    private void insertWorkflowJobNode(String tenantId, Long wfDefId, String nodeCode, String relatedJobCode) {
        String sql = "insert into batch.workflow_node (tenant_id, workflow_definition_id, node_code, node_name, "
                + "node_type, related_job_code) values (?, ?, ?, ?, 'JOB', ?)";
        jdbcTemplate.update(sql, tenantId, wfDefId, nodeCode, nodeCode, relatedJobCode);
    }

    private Long insertScheduledOccurrence(
            String tenantId,
            Long wfDefId,
            String wfCode,
            String calendarCode,
            LocalDate bizDate,
            String requestId,
            String status) {
        String sql = "insert into batch.scheduled_occurrence (tenant_id, workflow_definition_id, workflow_code, "
                + "schedule_version, calendar_code, scheduled_fire_time, biz_date, occurrence_status, request_id) "
                + "values (?, ?, ?, 1, ?, current_timestamp, ?, ?, ?) returning id";
        return jdbcTemplate.queryForObject(
                sql, Long.class, tenantId, wfDefId, wfCode, calendarCode, bizDate, status, requestId);
    }

    private void linkOccurrenceRequest(String tenantId, Long occurrenceId, String requestId) {
        String sql = "update batch.scheduled_occurrence set request_id = ?, occurrence_status = 'REQUESTED' "
                + "where tenant_id = ? and id = ?";
        jdbcTemplate.update(sql, requestId, tenantId, occurrenceId);
    }

    private Long insertTriggerRequest(String tenantId, String requestId, Long wfDefId, LocalDate bizDate) {
        String sql = "insert into batch.trigger_request (tenant_id, request_id, trigger_type, workflow_definition_id, "
                + "biz_date, dedup_key, request_status, dry_run) values (?, ?, 'SCHEDULED', ?, ?, ?, 'LAUNCHED', false) "
                + "returning id";
        return jdbcTemplate.queryForObject(sql, Long.class, tenantId, requestId, wfDefId, bizDate, unique("dk"));
    }

    private Long insertWorkflowRun(String tenantId, Long wfDefId, Long triggerRequestId, LocalDate bizDate) {
        String sql = "insert into batch.workflow_run (tenant_id, workflow_definition_id, workflow_version_snapshot, "
                + "trigger_request_id, run_status, biz_date, dry_run) values (?, ?, 1, ?, 'RUNNING', ?, false) "
                + "returning id";
        return jdbcTemplate.queryForObject(sql, Long.class, tenantId, wfDefId, triggerRequestId, bizDate);
    }

    private void insertWorkflowNodeRun(String tenantId, Long wfRunId, String nodeCode, Long jobInstanceId) {
        String sql = "insert into batch.workflow_node_run (workflow_run_id, node_code, node_type, "
                + "run_seq, node_status, job_instance_id) values (?, ?, 'JOB', 1, 'RUNNING', ?)";
        jdbcTemplate.update(sql, wfRunId, nodeCode, jobInstanceId);
    }

    private void insertAlertEvent(String tenantId, String alertType, String severity, String status) {
        String sql = "insert into batch.alert_event (tenant_id, service_name, alert_type, severity, title, "
                + "dedup_fingerprint, status) values (?, 'batch-orchestrator', ?, ?, 'Ops Alert', ?, ?)";
        jdbcTemplate.update(sql, tenantId, alertType, severity, unique("fp"), status);
    }

    private void insertResultVersion(
            String tenantId, String businessKey, int versionNo, Long jobInstanceId, String status) {
        String sql = """
                insert into batch.result_version (
                  tenant_id, business_key, version_no, job_instance_id, status, effective_at,
                  payload_storage, payload_json, generated_at, generated_by, promotion_policy
                ) values (
                  ?, ?, ?, ?, ?, case when ? = 'EFFECTIVE' then current_timestamp else null end,
                  'INLINE_JSON', '{"ok":true}'::jsonb, current_timestamp, 'it', 'AUTO_LATEST'
                )
                """;
        jdbcTemplate.update(sql, tenantId, businessKey, versionNo, jobInstanceId, status, status);
    }

    private void insertOnlineWorker(String tenantId, int maxConcurrent) {
        String sql = "insert into batch.worker_registry (tenant_id, worker_code, worker_group, status, heartbeat_at, "
                + "current_load, max_concurrent) values (?, ?, 'IMPORT', 'ONLINE', current_timestamp, 0, ?)";
        jdbcTemplate.update(sql, tenantId, unique("worker"), maxConcurrent);
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
