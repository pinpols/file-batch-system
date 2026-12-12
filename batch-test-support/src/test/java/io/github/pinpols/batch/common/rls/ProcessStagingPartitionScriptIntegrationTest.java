package io.github.pinpols.batch.common.rls;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import io.github.pinpols.batch.testing.TestPostgresContainers;

/** owner 侧分区维护脚本与受限角色复核脚本的真实 PostgreSQL 回归。 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("process_staging 分区维护脚本：错位边界、恒真策略、额外放行策略与合规跳过")
class ProcessStagingPartitionScriptIntegrationTest {

    private static final String ADD_FUTURE = "add-future-process-staging-partitions.sql";
    private static final String CHECK_PRIVILEGES = "check-process-staging-partition-privileges.sql";
    private static final String WRITER = "batch_business_writer";
    private static final String TEST_PASSWORD = "rls-script-fixture-password";
    private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);

    @Container
    private final PostgreSQLContainer postgres =
            TestPostgresContainers.business().withInitScript("db/create_biz_tables.sql");

    private JdbcTemplate admin;

    @BeforeEach
    void installRlsRoles() throws Exception {
        admin = new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        assertThat(runScriptAsAdmin("rls-phase-a.sql").getExitCode()).isEqualTo(0);
    }

    @Test
    @DisplayName("日分区名称与实际覆盖日期错位时，维护脚本与运行时复核都以非零退出")
    void shouldRejectMisalignedDailyPartitionInBothScripts() throws Exception {
        final String wrongBoundsPartitionSql = """
        create table batch.%s partition of batch.process_staging
        for values from ('%s 00:00:00+00') to ('%s 00:00:00+00')
        """.formatted(partitionName(), TODAY.plusDays(10), TODAY.plusDays(11));
        admin.execute(wrongBoundsPartitionSql);

        ExecResult maintain = runAddFuture(0);
        ExecResult check = runCheckAsWriter(0);

        assertThat(maintain.getExitCode())
                .as(maintain.getStdout() + maintain.getStderr())
                .isNotZero();
        assertThat(maintain.getStderr() + maintain.getStdout()).contains("分区边界不匹配");
        assertThat(check.getExitCode())
                .as(check.getStdout() + check.getStderr())
                .isNotZero();
        assertThat(check.getStderr() + check.getStdout()).contains("边界与日期不一致");
    }

    @Test
    @DisplayName("恒真 strict 策略被运行时复核拒绝，owner 维护脚本重建为租户与 generation 收窄")
    void shouldRejectTautologyPolicyAndRepairIt() throws Exception {
        ExecResult firstMaintain = runAddFuture(0);
        assertThat(firstMaintain.getExitCode())
                .as(firstMaintain.getStdout() + firstMaintain.getStderr())
                .isZero();

        admin.execute(weakenStrictPolicySql());

        ExecResult checkBeforeRepair = runCheckAsWriter(0);
        assertThat(checkBeforeRepair.getExitCode())
                .as(checkBeforeRepair.getStdout() + checkBeforeRepair.getStderr())
                .isNotZero();
        assertThat(checkBeforeRepair.getStderr() + checkBeforeRepair.getStdout())
                .contains("strict 策略缺失或未按租户与 generation 收窄");

        ExecResult repair = runAddFuture(0);
        assertThat(repair.getExitCode())
                .as(repair.getStdout() + repair.getStderr())
                .isZero();
        assertThat(strictPolicyPredicate())
                .contains("app.tenant_id")
                .contains("app.process_staging_generation_id")
                .doesNotContain("USING (true)");
        assertThat(runCheckAsWriter(0).getExitCode()).isZero();
    }

    @Test
    @DisplayName("额外 PERMISSIVE 策略会被脚本识别并拒绝，不会与 strict 做 OR 放行")
    void shouldRejectExtraPermissivePolicyInBothScripts() throws Exception {
        ExecResult firstMaintain = runAddFuture(0);
        assertThat(firstMaintain.getExitCode())
                .as(firstMaintain.getStdout() + firstMaintain.getStderr())
                .isZero();
        final String extraPermissivePolicySql = """
        create policy unrelated_permit on batch.%s as permissive for select to public using (true)
        """.formatted(partitionName());
        admin.execute(extraPermissivePolicySql);

        ExecResult maintain = runAddFuture(0);
        ExecResult check = runCheckAsWriter(0);

        assertThat(maintain.getExitCode())
                .as(maintain.getStdout() + maintain.getStderr())
                .isNotZero();
        assertThat(maintain.getStderr() + maintain.getStdout()).contains("额外 PERMISSIVE");
        assertThat(check.getExitCode())
                .as(check.getStdout() + check.getStderr())
                .isNotZero();
        assertThat(check.getStderr() + check.getStdout()).contains("额外 PERMISSIVE");
    }

    @Test
    @DisplayName("已合规的日分区再次维护时不重建策略，运行时复核通过")
    void shouldSkipDdlForCompliantPartition() throws Exception {
        assertThat(runAddFuture(0).getExitCode()).isZero();
        Map<String, Object> before = policyAndRelFileNode();

        ExecResult again = runAddFuture(0);
        ExecResult check = runCheckAsWriter(0);

        assertThat(again.getExitCode())
                .as(again.getStdout() + again.getStderr())
                .isZero();
        assertThat(check.getExitCode())
                .as(check.getStdout() + check.getStderr())
                .isZero();
        assertThat(policyAndRelFileNode()).isEqualTo(before);
        assertThat(again.getStderr() + again.getStdout())
                .contains("created=0")
                .contains("repaired=0")
                .contains("unchanged=1");
    }

    private String partitionName() {
        return "process_staging_p" + TODAY.format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    private String weakenStrictPolicySql() {
        return """
        alter policy tenant_isolation_strict on batch.%s
        using (true) with check (true)
        """.formatted(partitionName());
    }

    private String strictPolicyPredicate() {
        final String predicateSql = """
        select qual from pg_policies
        where schemaname = 'batch' and tablename = ? and policyname = 'tenant_isolation_strict'
        """;
        return admin.queryForObject(predicateSql, String.class, partitionName());
    }

    private Map<String, Object> policyAndRelFileNode() {
        final String snapshotSql = """
        select (select oid::bigint from pg_policy
                 where polrelid = c.oid and polname = 'tenant_isolation_strict') as policy_oid,
               c.relfilenode
        from pg_class c join pg_namespace n on n.oid = c.relnamespace
        where n.nspname = 'batch' and c.relname = ?
        """;
        return admin.queryForMap(snapshotSql, partitionName());
    }

    private ExecResult runAddFuture(int daysAhead) throws Exception {
        copyScript(ADD_FUTURE);
        return postgres.execInContainer(
                "psql",
                "-X",
                "-v",
                "ON_ERROR_STOP=1",
                "-U",
                postgres.getUsername(),
                "-d",
                postgres.getDatabaseName(),
                "-v",
                "writer_role=" + WRITER,
                "-v",
                "days_ahead=" + daysAhead,
                "-f",
                "/tmp/partition-script-probe.sql");
    }

    private ExecResult runCheckAsWriter(int daysAhead) throws Exception {
        copyScript(CHECK_PRIVILEGES);
        return postgres.execInContainer(
                "bash",
                "-lc",
                "PGPASSWORD='%s' psql -X -v ON_ERROR_STOP=1 -U %s -d %s -v days_ahead=%d -f %s"
                        .formatted(
                                TEST_PASSWORD,
                                WRITER,
                                postgres.getDatabaseName(),
                                daysAhead,
                                "/tmp/partition-script-probe.sql"));
    }

    private ExecResult runScriptAsAdmin(String script) throws Exception {
        copyScript(script);
        return postgres.execInContainer(
                "psql",
                "-X",
                "-v",
                "ON_ERROR_STOP=1",
                "-U",
                postgres.getUsername(),
                "-d",
                postgres.getDatabaseName(),
                "-v",
                "writer_password=" + TEST_PASSWORD,
                "-v",
                "admin_password=" + TEST_PASSWORD,
                "-f",
                "/tmp/partition-script-probe.sql");
    }

    private void copyScript(String script) {
        Path repository = Path.of(System.getProperty("user.dir")).getParent();
        postgres.copyFileToContainer(
                MountableFile.forHostPath(
                        repository.resolve("scripts/db/business/" + script).toString()),
                "/tmp/partition-script-probe.sql");
    }
}
