package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;

import io.github.pinpols.batch.orchestrator.BatchOrchestratorApplication;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * Workflow 活跃运行上限（W1）真实 PostgreSQL 并发边界与受限角色验收：
 *
 * <ul>
 *   <li>受限角色（仅 SELECT + 函数 EXECUTE，无 UPDATE）可调用 {@code batch.lock_workflow_active_run_limit}，不可直接锁表或改表；
 *   <li>无 EXECUTE 权限的普通角色被拒绝（{@code REVOKE ALL FROM PUBLIC} 生效），跨租户参数返回 NULL；
 *   <li>两种并发顺序：准入先持有 {@code FOR SHARE} 占高槽时降额阻塞并发现高槽冲突；降额先提交时 {@code REPEATABLE READ} 准入收到 {@code 40001}；
 *   <li>槽位空洞（仅槽 2 活跃、槽 1 空闲）仍阻断降额至 1。
 * </ul>
 */
@SpringBootTest(classes = BatchOrchestratorApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("Workflow 活跃运行上限 W1: FOR SHARE 函数权限边界与降额双事务并发验收")
class WorkflowActiveRunLimitConcurrencyIntegrationTest extends AbstractIntegrationTest {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    WorkflowActiveRunLimitConcurrencyIntegrationTest(DataSource dataSource, JdbcTemplate jdbcTemplate) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Test
    @DisplayName("受限角色仅能通过 SECURITY DEFINER 函数加共享锁，跨租户返回空且未授权角色被拒")
    void shouldEnforceRestrictedRoleAndTenantBoundary_forLockFunction() throws Exception {
        String tenantId = "w1-role-" + System.currentTimeMillis();
        Long defId = insertDefinition(tenantId, "WF_W1_ROLE", 4);
        String orchRole = "w1_orch_" + System.currentTimeMillis();
        String otherRole = "w1_other_" + System.currentTimeMillis();

        jdbcTemplate.execute("CREATE ROLE " + orchRole + " NOSUPERUSER NOBYPASSRLS NOLOGIN");
        jdbcTemplate.execute("CREATE ROLE " + otherRole + " NOSUPERUSER NOBYPASSRLS NOLOGIN");
        jdbcTemplate.execute("GRANT USAGE ON SCHEMA batch TO " + orchRole + ", " + otherRole);
        jdbcTemplate.execute("GRANT SELECT ON batch.workflow_definition TO " + orchRole + ", " + otherRole);
        jdbcTemplate.execute(
                "GRANT EXECUTE ON FUNCTION batch.lock_workflow_active_run_limit(VARCHAR, BIGINT) TO " + orchRole);

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                conn.createStatement().execute("SET LOCAL ROLE " + orchRole);
                assertThat(queryInt(conn, "SELECT batch.lock_workflow_active_run_limit(?, ?)", tenantId, defId))
                        .isEqualTo(4);
                assertThat(queryInt(conn, "SELECT batch.lock_workflow_active_run_limit(?, ?)", "wrong-tenant", defId))
                        .isNull();
                assertThatThrownBy(() -> queryInt(
                                conn,
                                "SELECT max_active_runs_per_biz_date FROM batch.workflow_definition"
                                        + " WHERE tenant_id = ? AND id = ? FOR SHARE",
                                tenantId,
                                defId))
                        .isInstanceOf(SQLException.class);
            } finally {
                conn.rollback();
            }

            conn.setAutoCommit(false);
            try {
                conn.createStatement().execute("SET LOCAL ROLE " + otherRole);
                assertThatThrownBy(() ->
                                queryInt(conn, "SELECT batch.lock_workflow_active_run_limit(?, ?)", tenantId, defId))
                        .isInstanceOf(SQLException.class);
            } finally {
                conn.rollback();
            }
        } finally {
            jdbcTemplate.update("DELETE FROM batch.workflow_definition WHERE id = ?", defId);
            jdbcTemplate.execute(
                    "REVOKE ALL ON FUNCTION batch.lock_workflow_active_run_limit(VARCHAR, BIGINT) FROM " + orchRole);
            jdbcTemplate.execute("REVOKE ALL ON batch.workflow_definition FROM " + orchRole + ", " + otherRole);
            jdbcTemplate.execute("REVOKE USAGE ON SCHEMA batch FROM " + orchRole + ", " + otherRole);
            jdbcTemplate.execute("DROP ROLE " + orchRole);
            jdbcTemplate.execute("DROP ROLE " + otherRole);
        }
    }

    @Test
    @DisplayName("双事务并发: 准入先占槽 2 时降额阻塞并检出槽位空洞冲突，降额先提交时 REPEATABLE READ 准入收到 40001")
    void shouldSerializeAdmissionAndDowngradeInBothOrders() throws Exception {
        String tenantId = "w1-race-" + System.currentTimeMillis();
        Long defId = insertDefinition(tenantId, "WF_W1_RACE", 2);
        LocalDate bizDate = LocalDate.of(2026, 11, 28);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            // 顺序 A: 准入先持 FOR SHARE 并占用槽 2（槽 1 空闲，形成槽位空洞），降额 FOR NO KEY UPDATE 阻塞并在提交后检出高槽。
            CountDownLatch shareLocked = new CountDownLatch(1);
            CompletableFuture<Integer> downgradeBackendPid = new CompletableFuture<>();
            Future<Integer> highSlotAfterWait = pool.submit(() -> {
                assertThat(shareLocked.await(5, TimeUnit.SECONDS)).isTrue();
                try (Connection consoleConn = dataSource.getConnection()) {
                    consoleConn.setAutoCommit(false);
                    consoleConn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                    downgradeBackendPid.complete(queryInt(consoleConn, "SELECT pg_backend_pid()", null, null));
                    queryInt(
                            consoleConn,
                            "SELECT max_active_runs_per_biz_date FROM batch.workflow_definition"
                                    + " WHERE tenant_id = ? AND id = ? FOR NO KEY UPDATE",
                            tenantId,
                            defId);
                    Integer maxSlot = queryInt(
                            consoleConn,
                            "SELECT max(active_slot) FROM batch.workflow_run"
                                    + " WHERE tenant_id = ? AND workflow_definition_id = ?"
                                    + " AND run_status IN ('CREATED', 'RUNNING') AND active_slot > 1",
                            tenantId,
                            defId);
                    consoleConn.rollback();
                    return maxSlot;
                }
            });

            try (Connection orchConn = dataSource.getConnection()) {
                orchConn.setAutoCommit(false);
                orchConn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                assertThat(queryInt(orchConn, "SELECT batch.lock_workflow_active_run_limit(?, ?)", tenantId, defId))
                        .isEqualTo(2);
                Integer admissionBackendPid = queryInt(orchConn, "SELECT pg_backend_pid()", null, null);
                shareLocked.countDown();
                Integer blockedBackendPid = downgradeBackendPid.get(5, TimeUnit.SECONDS);
                String isBlockedByAdmissionSql = "SELECT ? = ANY(pg_blocking_pids(?))";
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                    Boolean blockedByAdmission = jdbcTemplate.queryForObject(
                            isBlockedByAdmissionSql, Boolean.class, admissionBackendPid, blockedBackendPid);
                    assertThat(blockedByAdmission)
                            .as("降额连接 %s 正在等待准入连接 %s 持有的锁", blockedBackendPid, admissionBackendPid)
                            .isTrue();
                });
                // 仅插入槽 2（槽 1 空闲），验证空洞场景仍被降额检出。
                try (PreparedStatement ps = orchConn.prepareStatement(
                        "INSERT INTO batch.workflow_run (tenant_id, workflow_definition_id, biz_date,"
                                + " run_status, dry_run, active_slot, created_at, updated_at)"
                                + " VALUES (?, ?, ?, 'RUNNING', false, 2, current_timestamp, current_timestamp)")) {
                    ps.setString(1, tenantId);
                    ps.setLong(2, defId);
                    ps.setObject(3, bizDate);
                    ps.executeUpdate();
                }
                orchConn.commit();
            }
            assertThat(highSlotAfterWait.get(10, TimeUnit.SECONDS)).isEqualTo(2);

            // 清理槽 2 后验证顺序 B: 降额在 REPEATABLE READ 快照之后提交 2 -> 1，准入加 FOR SHARE 必须报 40001 触发整事务重试。
            jdbcTemplate.update(
                    "DELETE FROM batch.workflow_run WHERE tenant_id = ? AND workflow_definition_id = ?",
                    tenantId,
                    defId);
            try (Connection orchConn = dataSource.getConnection();
                    Connection consoleConn = dataSource.getConnection()) {
                orchConn.setAutoCommit(false);
                orchConn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                // 固定 REPEATABLE READ 快照
                assertThat(queryInt(orchConn, "SELECT 1", null, null)).isEqualTo(1);

                consoleConn.setAutoCommit(false);
                consoleConn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                queryInt(
                        consoleConn,
                        "SELECT max_active_runs_per_biz_date FROM batch.workflow_definition"
                                + " WHERE tenant_id = ? AND id = ? FOR NO KEY UPDATE",
                        tenantId,
                        defId);
                try (PreparedStatement upd = consoleConn.prepareStatement(
                        "UPDATE batch.workflow_definition SET max_active_runs_per_biz_date = 1"
                                + " WHERE tenant_id = ? AND id = ?")) {
                    upd.setString(1, tenantId);
                    upd.setLong(2, defId);
                    upd.executeUpdate();
                }
                consoleConn.commit();

                assertThatThrownBy(() -> queryInt(
                                orchConn, "SELECT batch.lock_workflow_active_run_limit(?, ?)", tenantId, defId))
                        .isInstanceOf(SQLException.class)
                        .satisfies(ex ->
                                assertThat(((SQLException) ex).getSQLState()).isEqualTo("40001"));
                orchConn.rollback();

                // 新快照重试后读取到降额后的上限 1
                assertThat(queryInt(orchConn, "SELECT batch.lock_workflow_active_run_limit(?, ?)", tenantId, defId))
                        .isEqualTo(1);
                orchConn.rollback();
            }
        } finally {
            pool.shutdownNow();
            jdbcTemplate.update(
                    "DELETE FROM batch.workflow_run WHERE tenant_id = ? AND workflow_definition_id = ?",
                    tenantId,
                    defId);
            jdbcTemplate.update("DELETE FROM batch.workflow_definition WHERE id = ?", defId);
        }
    }

    private Long insertDefinition(String tenantId, String code, int maxActiveRuns) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO batch.workflow_definition"
                        + " (tenant_id, workflow_code, workflow_name, version, enabled, max_active_runs_per_biz_date,"
                        + " created_at, updated_at)"
                        + " VALUES (?, ?, ?, 1, true, ?, current_timestamp, current_timestamp) RETURNING id",
                Long.class,
                tenantId,
                code,
                code,
                maxActiveRuns);
    }

    private static Integer queryInt(Connection conn, String sql, String tenantId, Long defId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (tenantId != null) {
                ps.setString(1, tenantId);
            }
            if (defId != null) {
                ps.setLong(2, defId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int value = rs.getInt(1);
                return rs.wasNull() ? null : value;
            }
        }
    }
}
