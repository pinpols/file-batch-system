package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.testing.TestPostgresContainers;

/**
 * 容量端到端汇总 SQL 的自动化回归：根 Workflow、子 Job 与直接 Job 入口分行计数，且根请求无运行/无完成样本时标为 INVALID。
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("容量端到端汇总 SQL 的真实 PostgreSQL 计数语义")
class EndToEndSummarySqlIntegrationTest {

    private static final LocalDate BIZ_DATE = LocalDate.of(2026, 11, 22);

    @Container
    private static final PostgreSQLContainer POSTGRES = TestPostgresContainers.platform();

    private static JdbcTemplate jdbc;
    private static String summarySql;

    private String tenantId;
    private String runPrefix;
    private Long workflowDefinitionId;
    private Long jobDefinitionId;

    @BeforeAll
    static void migrateAndLoadSql() throws Exception {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas("batch", "quartz")
                .defaultSchema("batch")
                .locations("classpath:db/migration")
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load()
                .migrate();
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        jdbc = new JdbcTemplate(source);
        Path sqlPath = Path.of("..", "load-tests", "sql", "p2-run-end-to-end-summary.sql");
        if (!Files.exists(sqlPath)) {
            sqlPath = Path.of("load-tests", "sql", "p2-run-end-to-end-summary.sql");
        }
        summarySql = Files.readString(sqlPath);
    }

    @BeforeEach
    void seedDefinitions() {
        String suffix = UUID.randomUUID().toString();
        tenantId = "summary-" + suffix;
        runPrefix = "run-" + suffix;
        jdbc.update(
                "insert into batch.tenant(tenant_id, tenant_name, status) values (?, ?, 'ACTIVE')", tenantId, tenantId);
        String insertWorkflowDefinitionSql = """
        insert into batch.workflow_definition(
          tenant_id, workflow_code, workflow_name, workflow_type, version, enabled,
          calendar_code)
        values (?, ?, ?, 'DAG', 1, true, 'CAL')
        returning id
        """;
        workflowDefinitionId = jdbc.queryForObject(
                insertWorkflowDefinitionSql, Long.class, tenantId, "WF-" + suffix, "Summary workflow");
        String insertJobDefinitionSql = """
        insert into batch.job_definition(
          tenant_id, job_code, job_name, job_type, schedule_type, timezone, enabled,
          created_by, updated_by)
        values (?, ?, ?, 'GENERAL', 'MANUAL', 'UTC', true, 'it', 'it')
        returning id
        """;
        jobDefinitionId =
                jdbc.queryForObject(insertJobDefinitionSql, Long.class, tenantId, "JOB-" + suffix, "Summary job");
    }

    @Test
    @DisplayName("根 Workflow、子 Job 与直接 Job 入口分行计数,根只计一次")
    void shouldCountWorkflowRootChildAndDirectEntriesSeparately() {
        Long rootRequestId = insertWorkflowRoot(runPrefix + "-1");
        Long runId = insertWorkflowRun(rootRequestId);
        insertChildJob(runId, "SUCCESS");
        insertChildJob(runId, "FAILED");
        finishWorkflowRun(runId);
        Long directRequestId = insertDirectJobRoot(runPrefix + "-2");
        insertJobInstance(directRequestId, "DIRECT_JOB", "API", "SUCCESS");

        List<Map<String, Object>> rows = querySummary();

        Map<String, Object> root = row(rows, "workflow_root");
        assertThat(root).containsEntry("requests", 1L).containsEntry("success", 1L);
        assertThat(root.get("sample_status")).isEqualTo("ok");

        Map<String, Object> child = row(rows, "child_job");
        assertThat(child).containsEntry("requests", 2L).containsEntry("success", 1L);
        assertThat(child).containsEntry("failed", 1L);

        Map<String, Object> direct = row(rows, "direct_job_root");
        assertThat(direct).containsEntry("requests", 1L).containsEntry("success", 1L);
    }

    @Test
    @DisplayName("根请求没有匹配运行或没有完成样本时输出 INVALID")
    void shouldMarkInvalidWhenRootHasNoMatchedRunOrNoCompletedSample() {
        insertWorkflowRoot(runPrefix + "-missing-run");

        List<Map<String, Object>> rows = querySummary();
        Map<String, Object> root = row(rows, "workflow_root");

        assertThat(root).containsEntry("requests", 1L).containsEntry("samples", 0L);
        assertThat(root.get("sample_status")).isEqualTo("INVALID: no matched entry");
    }

    @Test
    @DisplayName("已受理但未建根的请求不进入分母:1/100 完成时仍报 1 秒 p95 且样本状态为 ok(缺陷复现)")
    void shouldReportMisleadingP95_whenMostAcceptedRequestsHaveNoRootRun() {
        // 复现 docs/audit/distributed-batch-architecture-evolution-2026-12-08.md 第 1 节：
        // 100 个已受理根请求，只有 1 个建了 workflow_run 并在 1 秒完成，其余 99 个仍停在"已受理、未建根"。
        Instant requestedAt = Instant.now().minus(Duration.ofHours(1));
        for (int i = 0; i < 99; i++) {
            insertWorkflowRootAt(runPrefix + "-accepted-" + i, requestedAt);
        }
        Long completedRequestId = insertWorkflowRootAt(runPrefix + "-completed", requestedAt);
        Long completedRunId = insertWorkflowRunAt(completedRequestId, requestedAt.plusMillis(200));
        finishWorkflowRunAt(completedRunId, requestedAt.plusSeconds(1));

        Map<String, Object> root = row(querySummary(), "workflow_root");
        long requests = ((Number) root.get("requests")).longValue();
        long success = ((Number) root.get("success")).longValue();

        assertThat(requests).isEqualTo(100L);
        assertThat(((Number) root.get("samples")).longValue()).isEqualTo(1L);
        assertThat(success).isEqualTo(1L);
        assertThat(((Number) root.get("failed")).longValue()).isZero();
        // 未建根的 99 个请求 outcome 为 NULL，因此连 non_terminal 都不计——积压在该视图里完全不可见。
        assertThat(((Number) root.get("non_terminal")).longValue()).isZero();
        assertThat(root.get("sample_status")).isEqualTo("ok");
        assertThat(number(root, "p95_end_to_end_seconds")).isEqualTo(1.0);
        assertThat(number(root, "p95_queue_seconds")).isEqualTo(0.2);
        // 业务完成率仅 1%，却被 ok 的样本标记与 1 秒 p95 掩盖：这正是以 HTTP 成功率代替业务完成率的风险。
        assertThat((double) success / requests).isCloseTo(0.01, within(1e-9));

        // 新增口径把积压显式列出来：99 个未建根、1% 完成率、样本覆盖率 1%，且受理数可对账。
        assertThat(((Number) root.get("not_admitted")).longValue()).isEqualTo(99L);
        assertThat(number(root, "success_rate")).isEqualTo(0.01);
        assertThat(number(root, "completed_sample_coverage")).isEqualTo(0.01);
        assertThat(number(root, "oldest_pending_seconds")).isGreaterThan(3_500.0);
        assertThat(root.get("window_status")).isEqualTo("NOT_EVALUATED");
        assertThat(root.get("request_reconciliation")).isEqualTo("RECONCILED");
    }

    @Test
    @DisplayName("全部已受理但未建根时输出 100% 未建根、0 覆盖且样本状态不可用")
    void shouldReportAllAcceptedWithoutRoot_whenNoRunExists() {
        Instant requestedAt = Instant.now().minus(Duration.ofHours(2));
        for (int i = 0; i < 5; i++) {
            insertWorkflowRootAt(runPrefix + "-unrooted-" + i, requestedAt);
        }

        Map<String, Object> root = row(querySummary(), "workflow_root");

        assertThat(((Number) root.get("requests")).longValue()).isEqualTo(5L);
        assertThat(((Number) root.get("samples")).longValue()).isZero();
        assertThat(((Number) root.get("not_admitted")).longValue()).isEqualTo(5L);
        assertThat(((Number) root.get("success")).longValue()).isZero();
        assertThat(number(root, "success_rate")).isZero();
        assertThat(number(root, "completed_sample_coverage")).isZero();
        assertThat(number(root, "oldest_pending_seconds")).isGreaterThan(7_000.0);
        assertThat(root.get("sample_status")).isEqualTo("INVALID: no matched entry");
        assertThat(root.get("request_reconciliation")).isEqualTo("RECONCILED");
    }

    @Test
    @DisplayName("已拒绝的根请求归入 rejected,不再算作未建根或等待")
    void shouldClassifyRejectedRoot_whenRequestRejectedWithoutRun() {
        Instant requestedAt = Instant.now().minus(Duration.ofMinutes(10));
        Long completed = insertWorkflowRootAt(runPrefix + "-completed", requestedAt);
        finishWorkflowRunAt(insertWorkflowRunAt(completed, requestedAt), requestedAt.plusSeconds(1));
        Long rejectedId = insertWorkflowRootAt(runPrefix + "-rejected", requestedAt);
        markRequestStatus(rejectedId, "REJECTED");

        Map<String, Object> root = row(querySummary(), "workflow_root");

        assertThat(((Number) root.get("requests")).longValue()).isEqualTo(2L);
        assertThat(((Number) root.get("success")).longValue()).isEqualTo(1L);
        assertThat(((Number) root.get("rejected")).longValue()).isEqualTo(1L);
        assertThat(((Number) root.get("not_admitted")).longValue()).isZero();
        assertThat(((Number) root.get("failed")).longValue()).isZero();
        // 拒绝是终态：不进入最老等待，也不拉低窗口/样本以外的完成率。
        assertThat(root.get("oldest_pending_seconds")).isNull();
        assertThat(number(root, "success_rate")).isEqualTo(0.5);
        assertThat(root.get("request_reconciliation")).isEqualTo("RECONCILED");
        assertThat(root.get("window_success")).isNull();
        assertThat(root.get("window_success_rate")).isNull();
        assertThat(root.get("window_status")).isEqualTo("NOT_EVALUATED");
    }

    @Test
    @DisplayName("旧 Job 入口已受理但未建实例时仍计入分母,不再显示 100% 完成")
    void shouldCountAcceptedDirectJobWithoutInstance() {
        Long completedRequest = insertDirectJobRoot(runPrefix + "-direct-ok");
        insertJobInstance(completedRequest, "DIRECT_JOB", "API", "SUCCESS");
        insertDirectJobRootWithoutInstance(runPrefix + "-direct-pending");

        Map<String, Object> direct = row(querySummary(), "direct_job_root");

        assertThat(((Number) direct.get("requests")).longValue()).isEqualTo(2L);
        assertThat(((Number) direct.get("success")).longValue()).isEqualTo(1L);
        assertThat(((Number) direct.get("not_admitted")).longValue()).isEqualTo(1L);
        assertThat(number(direct, "success_rate")).isEqualTo(0.5);
        assertThat(number(direct, "completed_sample_coverage")).isEqualTo(0.5);
        assertThat(number(direct, "oldest_pending_seconds")).isGreaterThan(0.0);
        assertThat(direct.get("request_reconciliation")).isEqualTo("RECONCILED");
    }

    @Test
    @DisplayName("已放弃与重复请求按终态拒绝统计,不再计入积压等待")
    void shouldClassifyGiveUpAndDuplicateAsRejected() {
        Instant requestedAt = Instant.now().minus(Duration.ofHours(48));
        Long completed = insertWorkflowRootAt(runPrefix + "-completed", requestedAt);
        finishWorkflowRunAt(insertWorkflowRunAt(completed, requestedAt), requestedAt.plusSeconds(1));
        markRequestStatus(insertWorkflowRootAt(runPrefix + "-give-up", requestedAt), "GIVE_UP");
        markRequestStatus(insertWorkflowRootAt(runPrefix + "-duplicate", requestedAt), "DUPLICATE");

        Map<String, Object> root = row(querySummary(), "workflow_root");

        assertThat(((Number) root.get("requests")).longValue()).isEqualTo(3L);
        assertThat(((Number) root.get("rejected")).longValue()).isEqualTo(2L);
        assertThat(((Number) root.get("not_admitted")).longValue()).isZero();
        // 终态请求不产生最老等待，避免把 48 小时前的放弃请求算成积压。
        assertThat(root.get("oldest_pending_seconds")).isNull();
        assertThat(root.get("request_reconciliation")).isEqualTo("RECONCILED");
    }

    @Test
    @DisplayName("旧 Job 入口的演练成功与演练失败按终态统计,不再计入运行中")
    void shouldClassifyDirectJobDryRunTerminals() {
        Long successRequest = insertDirectJobRoot(runPrefix + "-dry-success");
        insertJobInstance(successRequest, "DIRECT_JOB", "API", "SUCCESS_DRY_RUN");
        Long failedRequest = insertDirectJobRoot(runPrefix + "-dry-failed");
        insertJobInstance(failedRequest, "DIRECT_JOB", "API", "FAILED_DRY_RUN");

        Map<String, Object> direct = row(querySummary(), "direct_job_root");

        assertThat(((Number) direct.get("requests")).longValue()).isEqualTo(2L);
        assertThat(((Number) direct.get("success")).longValue()).isEqualTo(1L);
        assertThat(((Number) direct.get("failed")).longValue()).isEqualTo(1L);
        assertThat(((Number) direct.get("non_terminal")).longValue()).isZero();
        assertThat(number(direct, "success_rate")).isEqualTo(0.5);
        assertThat(direct.get("request_reconciliation")).isEqualTo("RECONCILED");
    }

    @Test
    @DisplayName("历史 FORWARD_FAILED 仍视为可恢复等待,计入最老等待而非终态失败")
    void shouldTreatForwardFailedAsRecoverablePending() {
        Instant requestedAt = Instant.now().minus(Duration.ofHours(3));
        Long completed = insertWorkflowRootAt(runPrefix + "-completed", requestedAt);
        finishWorkflowRunAt(insertWorkflowRunAt(completed, requestedAt), requestedAt.plusSeconds(1));
        markRequestStatus(insertWorkflowRootAt(runPrefix + "-forward-failed", requestedAt), "FORWARD_FAILED");

        Map<String, Object> root = row(querySummary(), "workflow_root");

        assertThat(((Number) root.get("requests")).longValue()).isEqualTo(2L);
        assertThat(((Number) root.get("failed")).longValue()).isZero();
        assertThat(((Number) root.get("non_terminal")).longValue()).isEqualTo(1L);
        assertThat(number(root, "oldest_pending_seconds")).isGreaterThan(10_000.0);
        assertThat(root.get("request_reconciliation")).isEqualTo("RECONCILED");
    }

    @Test
    @DisplayName("同一根请求关联多个实例时,分母重复会被标记为 MISMATCH")
    void shouldFlagDuplicateRequestRows_whenRootHasMultipleInstances() {
        Long request = insertDirectJobRoot(runPrefix + "-direct-duplicate");
        insertJobInstance(request, "DIRECT_JOB", "API", "SUCCESS");
        insertJobInstance(request, "DIRECT_JOB", "API", "FAILED");

        Map<String, Object> direct = row(querySummary(), "direct_job_root");

        assertThat(((Number) direct.get("requests")).longValue()).isEqualTo(2L);
        assertThat(((Number) direct.get("distinct_requests")).longValue()).isEqualTo(1L);
        assertThat(direct.get("request_reconciliation")).isEqualTo("MISMATCH: duplicate request rows");
    }

    @Test
    @DisplayName("配置截止时刻后按窗口统计成功数与成功率,迟到的完成不计入窗口")
    void shouldComputeWindowSuccessRate_whenDeadlineConfigured() {
        Instant requestedAt = Instant.now().minus(Duration.ofHours(1));
        Long onTimeA = insertWorkflowRootAt(runPrefix + "-ontime-a", requestedAt);
        finishWorkflowRunAt(insertWorkflowRunAt(onTimeA, requestedAt), requestedAt.plusSeconds(1));
        Long onTimeB = insertWorkflowRootAt(runPrefix + "-ontime-b", requestedAt);
        finishWorkflowRunAt(insertWorkflowRunAt(onTimeB, requestedAt), requestedAt.plusSeconds(30));
        Long late = insertWorkflowRootAt(runPrefix + "-late", requestedAt);
        finishWorkflowRunAt(insertWorkflowRunAt(late, requestedAt), requestedAt.plusSeconds(90));

        String deadline = requestedAt.plusSeconds(60).toString();
        Map<String, Object> root = row(querySummary(deadline), "workflow_root");

        assertThat(((Number) root.get("success")).longValue()).isEqualTo(3L);
        assertThat(((Number) root.get("window_success")).longValue()).isEqualTo(2L);
        assertThat(number(root, "window_success_rate")).isEqualTo(0.6667);
        assertThat(number(root, "success_rate")).isEqualTo(1.0);
        assertThat(root.get("window_status")).isEqualTo("ok");
        assertThat(root.get("request_reconciliation")).isEqualTo("RECONCILED");
    }

    private static double number(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).doubleValue();
    }

    private List<Map<String, Object>> querySummary() {
        return querySummary("");
    }

    private List<Map<String, Object>> querySummary(String deadline) {
        String sql = summarySql
                .replace(":'run_id'", "'" + runPrefix + "'")
                .replace(":'tenant_id'", "'" + tenantId + "'")
                .replace(":'biz_date'", "'" + BIZ_DATE + "'")
                .replace(":'biz_date_cardinality'", "'1'")
                .replace(":'deadline'", "'" + deadline + "'");
        return jdbc.queryForList(sql);
    }

    private static Map<String, Object> row(List<Map<String, Object>> rows, String entry) {
        return rows.stream()
                .filter(candidate -> entry.equals(candidate.get("entry")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing summary row: " + entry));
    }

    private Long insertWorkflowRoot(String requestId) {
        String insertWorkflowTriggerRequestSql = """
        insert into batch.trigger_request(
          tenant_id, request_id, trigger_type, workflow_definition_id, biz_date,
          dedup_key, request_status, created_at)
        values (?, ?, 'API', ?, ?, ?, 'LAUNCHED', now() - interval '10 seconds')
        returning id
        """;
        return jdbc.queryForObject(
                insertWorkflowTriggerRequestSql,
                Long.class,
                tenantId,
                requestId,
                workflowDefinitionId,
                BIZ_DATE,
                requestId);
    }

    private Long insertWorkflowRun(Long requestId) {
        String insertWorkflowRunSql = """
        insert into batch.workflow_run(
          tenant_id, workflow_definition_id, biz_date, run_status, current_node_code,
          trace_id, trigger_request_id, created_at)
        values (?, ?, ?, 'RUNNING', 'START', ?, ?, now() - interval '9 seconds')
        returning id
        """;
        return jdbc.queryForObject(
                insertWorkflowRunSql,
                Long.class,
                tenantId,
                workflowDefinitionId,
                BIZ_DATE,
                "trace-" + requestId,
                requestId);
    }

    private Long insertWorkflowRootAt(String requestId, Instant requestedAt) {
        final String insertRootRequestSql = """
        insert into batch.trigger_request(
          tenant_id, request_id, trigger_type, workflow_definition_id, biz_date,
          dedup_key, request_status, created_at)
        values (?, ?, 'API', ?, ?, ?, 'LAUNCHED', ?)
        returning id
        """;
        return jdbc.queryForObject(
                insertRootRequestSql,
                Long.class,
                tenantId,
                requestId,
                workflowDefinitionId,
                BIZ_DATE,
                requestId,
                Timestamp.from(requestedAt));
    }

    private Long insertWorkflowRunAt(Long requestId, Instant admittedAt) {
        final String insertRunSql = """
        insert into batch.workflow_run(
          tenant_id, workflow_definition_id, biz_date, run_status, current_node_code,
          trace_id, trigger_request_id, created_at)
        values (?, ?, ?, 'RUNNING', 'START', ?, ?, ?)
        returning id
        """;
        return jdbc.queryForObject(
                insertRunSql,
                Long.class,
                tenantId,
                workflowDefinitionId,
                BIZ_DATE,
                "trace-" + requestId,
                requestId,
                Timestamp.from(admittedAt));
    }

    private void finishWorkflowRunAt(Long runId, Instant finishedAt) {
        final String finishRunSql = """
        update batch.workflow_run
        set run_status = 'SUCCESS', finished_at = ?
        where tenant_id = ? and id = ?
        """;
        jdbc.update(finishRunSql, Timestamp.from(finishedAt), tenantId, runId);
    }

    private void markRequestStatus(Long requestId, String requestStatus) {
        final String markRequestStatusSql = """
        update batch.trigger_request set request_status = ?
        where tenant_id = ? and id = ?
        """;
        jdbc.update(markRequestStatusSql, requestStatus, tenantId, requestId);
    }

    private Long insertDirectJobRootWithoutInstance(String requestId) {
        final String insertAcceptedDirectRequestSql = """
        insert into batch.trigger_request(
          tenant_id, request_id, trigger_type, job_code, biz_date, dedup_key,
          request_status, created_at)
        values (?, ?, 'API', 'DIRECT_JOB', ?, ?, 'ACCEPTED', now() - interval '5 minutes')
        returning id
        """;
        jdbc.execute("alter table batch.trigger_request disable trigger trg_trigger_request_batch_day_admission");
        try {
            return jdbc.queryForObject(
                    insertAcceptedDirectRequestSql, Long.class, tenantId, requestId, BIZ_DATE, requestId);
        } finally {
            jdbc.execute("alter table batch.trigger_request enable trigger trg_trigger_request_batch_day_admission");
        }
    }

    private void finishWorkflowRun(Long runId) {
        String finishWorkflowRunSql = """
        update batch.workflow_run
        set run_status = 'SUCCESS', finished_at = now() - interval '1 second'
        where tenant_id = ? and id = ?
        """;
        jdbc.update(finishWorkflowRunSql, tenantId, runId);
    }

    private void insertChildJob(Long rootRunId, String status) {
        String requestId = "child-" + UUID.randomUUID();
        String insertDirectJobRequestSql = """
            insert into batch.trigger_request(
              tenant_id, request_id, trigger_type, job_code, biz_date, dedup_key,
              request_status, parent_workflow_run_id, created_at)
            values (?, ?, 'EVENT', 'CHILD_JOB', ?, ?, 'LAUNCHED', ?,
                    now() - interval '8 seconds')
            returning id
            """;
        Long request = jdbc.queryForObject(
                insertDirectJobRequestSql, Long.class, tenantId, requestId, BIZ_DATE, requestId, rootRunId);
        insertJobInstance(request, "CHILD_JOB", "EVENT", status);
    }

    private Long insertDirectJobRoot(String requestId) {
        // 直接 Job 入口是历史/兼容路径：当前批次日围栏要求 Workflow 身份，这里只构造汇总 SQL 需要的遗留行。
        jdbc.execute("alter table batch.trigger_request disable trigger trg_trigger_request_batch_day_admission");
        try {
            String insertChildJobRequestSql = """
        insert into batch.trigger_request(
          tenant_id, request_id, trigger_type, job_code, biz_date, dedup_key,
          request_status, created_at)
        values (?, ?, 'API', 'DIRECT_JOB', ?, ?, 'LAUNCHED', now() - interval '6 seconds')
        returning id
        """;
            return jdbc.queryForObject(insertChildJobRequestSql, Long.class, tenantId, requestId, BIZ_DATE, requestId);
        } finally {
            jdbc.execute("alter table batch.trigger_request enable trigger trg_trigger_request_batch_day_admission");
        }
    }

    private void insertJobInstance(Long requestId, String jobCode, String triggerType, String status) {
        String dedupKey = "dedup-" + UUID.randomUUID();
        String insertJobInstanceSql = """
        insert into batch.job_instance(
          tenant_id, job_definition_id, trigger_request_id, job_code, instance_no,
          biz_date, trigger_type, instance_status, dedup_key, queue_code, worker_group,
          priority, run_attempt, version, expected_partition_count, success_partition_count,
          failed_partition_count, params_snapshot, created_at, finished_at)
        values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'q', 'wg', 5, 1, 0, 1, 1, 0, '{}'::jsonb,
                now() - interval '7 seconds', now() - interval '2 seconds')
        """;
        jdbc.update(
                insertJobInstanceSql,
                tenantId,
                jobDefinitionId,
                requestId,
                jobCode,
                "inst-" + UUID.randomUUID(),
                BIZ_DATE,
                triggerType,
                status,
                dedupKey);
    }
}
