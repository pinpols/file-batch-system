package io.github.pinpols.batch.worker.dispatchs.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.testing.TestPostgresContainers;
import io.github.pinpols.batch.worker.dispatchs.domain.PendingReceiptPollRow;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.FileDispatchRepository;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollAckParam;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollClaimByIdsParam;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollDeferParam;

/**
 * 回执轮询领取语义（BF-20261208-01）：慢渠道未确认时按退避改期并让出批次，快渠道下一轮即可被领取。
 *
 * <p>原实现按 dispatched_at 取最早一批且未确认行保持原排序，50 条慢渠道记录可以永久占住批次。改造后领取使用
 * {@code receipt_poll_due_at} 排序并在未确认时释放领取、按退避改期，因此同一批 50 慢 + 1 快的输入在第二轮就能选到快渠道；
 * 迟到回执按领取标识 CAS，旧领取无法回写。
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("回执轮询领取:慢渠道改期后让出批次,快渠道下一轮可见")
class FileDispatchReceiptPollClaimIntegrationTest {

    private static final int BATCH_LIMIT = 50;
    private static final long MAX_AGE_SECONDS = 604_800;
    private static final String SENT = "SENT";
    private static final String PENDING = "PENDING";
    private static final String SLOW_TENANT = "tenant-slow-channel";
    private static final String FAST_TENANT = "tenant-fast-channel";

    @Container
    private static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create();

    private JdbcTemplate jdbc;
    private SqlSessionFactory sqlSessionFactory;
    private Configuration mybatisConfiguration;

    @BeforeEach
    void setUp() throws Exception {
        DataSource dataSource =
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        final String dropSchemaSql = "drop schema if exists batch cascade";
        jdbc.execute(dropSchemaSql);
        final String createSchemaSql = "create schema batch";
        jdbc.execute(createSchemaSql);
        final String createDispatchRecordSql = """
        create table batch.file_dispatch_record (
          id bigserial primary key,
          tenant_id varchar(64) not null,
          file_id bigint not null,
          channel_code varchar(128) not null,
          external_request_id varchar(128),
          dispatch_status varchar(32) not null,
          dispatch_attempt integer default 0,
          receipt_status varchar(32) not null,
          receipt_code varchar(128),
          error_code varchar(64),
          error_message varchar(1024),
          dispatched_at timestamptz,
          ack_at timestamptz,
          receipt_poll_due_at timestamptz,
          receipt_poll_attempt integer default 0,
          receipt_poll_claim_token varchar(64),
          receipt_poll_claim_until timestamptz,
          updated_at timestamptz default now()
        )
        """;
        jdbc.execute(createDispatchRecordSql);
        // 与 V398 相同的部分索引：用于验证强制通用计划时的实际领取计划。
        String createReceiptPollDueIndexSql = """
        create index idx_file_dispatch_record_receipt_poll_due
            on batch.file_dispatch_record (
                receipt_poll_due_at asc nulls first, dispatched_at asc,
                tenant_id, file_id, channel_code)
            where dispatch_status = 'SENT' and receipt_status = 'PENDING'
        """;
        jdbc.execute(createReceiptPollDueIndexSql);
        Configuration configuration =
                new Configuration(new Environment("it", new JdbcTransactionFactory(), dataSource));
        try (InputStream xml = Resources.getResourceAsStream("mapper/FileDispatchMapper.xml")) {
            new XMLMapperBuilder(xml, configuration, "mapper/FileDispatchMapper.xml", configuration.getSqlFragments())
                    .parse();
        }
        mybatisConfiguration = configuration;
        sqlSessionFactory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    @DisplayName("50 条慢渠道未确认改期后,第 51 条快渠道在下一轮即被领取,旧领取无法回写")
    void shouldClaimFastChannelNextRound_whenSlowChannelDefers() {
        seedSlowTenantBatch();
        seedFastTenantRecord();
        assertThat(pendingCount()).isEqualTo(BATCH_LIMIT + 1);

        List<PendingReceiptPollRow> firstRound = claim(BATCH_LIMIT, "claim-round-1", 180);
        assertThat(firstRound).hasSize(BATCH_LIMIT);
        assertThat(firstRound).allMatch(row -> SLOW_TENANT.equals(row.tenantId()));

        // 慢渠道本轮全部未确认：释放领取并按退避改期，后排让出批次。
        for (PendingReceiptPollRow row : firstRound) {
            assertThat(defer(row, "claim-round-1")).isEqualTo(1);
        }

        List<PendingReceiptPollRow> secondRound = claim(BATCH_LIMIT, "claim-round-2", 180);
        assertThat(secondRound).hasSize(1);
        assertThat(secondRound.get(0).tenantId()).isEqualTo(FAST_TENANT);

        // 迟到回执使用已被释放的旧领取标识：0 行，不能把记录改回 ACKED。
        PendingReceiptPollRow slowRow = firstRound.get(0);
        assertThat(ack(slowRow, "claim-round-1", "stale")).isZero();

        // 当前领取者确认成功：只有它能把记录推进到 ACKED。
        PendingReceiptPollRow fastRow = secondRound.get(0);
        assertThat(ack(fastRow, "claim-round-2", "fast-0")).isEqualTo(1);
        assertThat(pendingCount()).isEqualTo(BATCH_LIMIT);
    }

    @Test
    @DisplayName("领取租约到期后其他副本可以重新领取同一批记录")
    void shouldReclaim_whenClaimLeaseExpires() {
        seedSlowTenantBatch();

        List<PendingReceiptPollRow> firstClaim = claim(BATCH_LIMIT, "claim-lease-a", 0);
        assertThat(firstClaim).hasSize(BATCH_LIMIT);
        // 零秒租约立即到期：另一个副本可再次领取，进程退出后也能被接管。
        List<PendingReceiptPollRow> secondClaim = claim(BATCH_LIMIT, "claim-lease-b", 180);
        assertThat(secondClaim).hasSize(BATCH_LIMIT);
        assertThat(secondClaim.get(0).fileId()).isEqualTo(firstClaim.get(0).fileId());
    }

    @Test
    @DisplayName("重发换成新请求号后,旧领取的回执不能确认新投递")
    void shouldRejectLateAck_whenRedeliveryUsesNewRequestId() {
        Long fileId = seedPendingRecord("file-redeliver-new", "request-A", 0);
        List<PendingReceiptPollRow> firstClaim = claim(1, "claim-old", 180);
        assertThat(firstClaim).hasSize(1);
        PendingReceiptPollRow oldDelivery = firstClaim.get(0);

        // 补偿后重试并以新请求号重发：轮询状态必须被清空。
        withRepository(r -> r.markCompensated(SLOW_TENANT, fileId, oldDelivery.channelCode(), "COMPENSATION", null));
        withRepository(r -> r.beginAttempt(SLOW_TENANT, fileId, oldDelivery.channelCode()));
        withRepository(r -> r.markSent(SLOW_TENANT, fileId, oldDelivery.channelCode(), "request-B", null, PENDING));

        assertThat(ack(oldDelivery, "claim-old", "receipt-A")).isZero();
        assertThat(defer(oldDelivery, "claim-old")).isZero();

        List<PendingReceiptPollRow> newClaim = claim(1, "claim-new", 180);
        assertThat(newClaim).hasSize(1);
        assertThat(newClaim.get(0).externalRequestId()).isEqualTo("request-B");
        assertThat(ack(newClaim.get(0), "claim-new", "receipt-B")).isEqualTo(1);
        assertThat(dispatchStatus(newClaim.get(0))).isEqualTo("ACKED");
    }

    @Test
    @DisplayName("重发复用同一请求号时,旧代次的回执仍被投递代次挡住")
    void shouldRejectLateAck_whenRedeliveryReusesRequestId() {
        Long fileId = seedPendingRecord("file-redeliver-same", "request-A", 0);
        List<PendingReceiptPollRow> firstClaim = claim(1, "claim-old", 180);
        assertThat(firstClaim).hasSize(1);
        PendingReceiptPollRow oldDelivery = firstClaim.get(0);

        withRepository(r -> r.markCompensated(SLOW_TENANT, fileId, oldDelivery.channelCode(), "COMPENSATION", null));
        withRepository(r -> r.beginAttempt(SLOW_TENANT, fileId, oldDelivery.channelCode()));
        withRepository(r -> r.markSent(SLOW_TENANT, fileId, oldDelivery.channelCode(), "request-A", null, PENDING));

        // 请求号相同，但旧领取与旧代次都不再匹配当前投递。
        assertThat(ack(oldDelivery, "claim-old", "receipt-A")).isZero();

        List<PendingReceiptPollRow> newClaim = claim(1, "claim-new", 180);
        assertThat(newClaim).hasSize(1);
        assertThat(newClaim.get(0).dispatchAttempt()).isGreaterThan(oldDelivery.dispatchAttempt());
        assertThat(ack(newClaim.get(0), "claim-new", "receipt-A")).isEqualTo(1);
    }

    @Test
    @DisplayName("即时确认渠道的同步 ACK 路径不受轮询领取标识约束")
    void shouldAcknowledge_whenImmediateAckPathRuns() {
        Long fileId = seedPendingRecord("file-immediate-ack", "request-sync", 1);

        int updated = withRepository(r -> r.markAcked(SLOW_TENANT, fileId, "CH-SLOW", "receipt-sync"));

        assertThat(updated).isEqualTo(1);
        String selectDispatchStatusSql = """
        select dispatch_status from batch.file_dispatch_record
        where tenant_id = ? and file_id = ? and channel_code = ?
        """;
        String dispatchStatus =
                jdbc.queryForObject(selectDispatchStatusSql, String.class, SLOW_TENANT, fileId, "CH-SLOW");
        assertThat(dispatchStatus).isEqualTo("ACKED");
    }

    @Test
    @DisplayName("强制通用计划时,领取候选查询与按主键回写都不扫全表")
    void shouldUseIndexForClaim_whenGenericPlanForced() throws Exception {
        final String insertBulkRowsSql = """
        insert into batch.file_dispatch_record(
          tenant_id, file_id, channel_code, external_request_id,
          dispatch_status, dispatch_attempt, receipt_status, dispatched_at, receipt_poll_due_at)
        select 'bulk-' || (? % 50), 100000 + g, 'CH-BULK', 'bulk-' || g,
               'SENT', 1, 'PENDING',
               now() - make_interval(secs => g), now() - make_interval(secs => g)
        from generate_series(1, 10000) g
        """;
        jdbc.update(insertBulkRowsSql, 1);
        final String insertClaimedRowSql = """
        insert into batch.file_dispatch_record(
          tenant_id, file_id, channel_code, external_request_id,
          dispatch_status, dispatch_attempt, receipt_status, dispatched_at,
          receipt_poll_due_at, receipt_poll_claim_token, receipt_poll_claim_until)
        values ('bulk-claimed', 999999, 'CH-BULK', 'bulk-claimed', 'SENT', 1, 'PENDING',
                now(), now(), 'other-claim', now() + interval '10 minutes')
        """;
        jdbc.update(insertClaimedRowSql);
        final String analyzeSql = "analyze batch.file_dispatch_record";
        jdbc.execute(analyzeSql);

        String candidatePlan = explainCandidateSelectionUnderGenericPlan();
        assertThat(candidatePlan).doesNotContain("Seq Scan on file_dispatch_record");
        assertThat(candidatePlan).contains("idx_file_dispatch_record_receipt_poll_due");

        String claimPlan = explainClaimByIdsUnderGenericPlan();
        assertThat(claimPlan).doesNotContain("Seq Scan on file_dispatch_record");
    }

    private String explainCandidateSelectionUnderGenericPlan() throws Exception {
        MappedStatement statement = mybatisConfiguration.getMappedStatement(
                FileDispatchMapper.class.getName() + ".selectReceiptPollCandidateIds");
        Map<String, Object> parameters = Map.of("limit", 4, "maxAgeSeconds", MAX_AGE_SECONDS);
        BoundSql boundSql = statement.getBoundSql(parameters);
        return explainPrepared(
                "claim_candidates",
                boundSql,
                List.of("integer", "bigint"),
                List.of("4", String.valueOf(MAX_AGE_SECONDS)));
    }

    private String explainClaimByIdsUnderGenericPlan() throws Exception {
        List<Long> ids = jdbc.queryForList(
                "select id from batch.file_dispatch_record where tenant_id like 'bulk-%' limit 4", Long.class);
        FileDispatchReceiptPollClaimByIdsParam claim = FileDispatchReceiptPollClaimByIdsParam.builder()
                .ids(ids)
                .claimToken("claim-plan")
                .claimLeaseSeconds(180)
                .build();
        MappedStatement statement =
                mybatisConfiguration.getMappedStatement(FileDispatchMapper.class.getName() + ".claimReceiptPollByIds");
        BoundSql boundSql = statement.getBoundSql(claim);
        List<String> types = new ArrayList<>();
        List<String> values = new ArrayList<>();
        int idIndex = 0;
        for (ParameterMapping mapping : boundSql.getParameterMappings()) {
            String property = mapping.getProperty();
            if ("claimToken".equals(property)) {
                types.add("text");
                values.add("'claim-plan'");
            } else if ("claimLeaseSeconds".equals(property)) {
                types.add("bigint");
                values.add("180");
            } else if (property.startsWith("__frch_id_")) {
                // foreach 生成的属性名为 __frch_id_N，按出现顺序绑定对应主键。
                types.add("bigint");
                values.add(String.valueOf(ids.get(idIndex++)));
            } else {
                throw new IllegalStateException("unsupported claim parameter: " + property);
            }
        }
        return explainPrepared("claim_by_ids", boundSql, types, values);
    }

    private String explainPrepared(String name, BoundSql boundSql, List<String> types, List<String> values)
            throws Exception {
        String preparedSql = toPositionalSql(boundSql.getSql());
        StringBuilder plan = new StringBuilder();
        try (Connection connection = DriverManager.getConnection(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("set plan_cache_mode = force_generic_plan");
            statement.execute("prepare " + name + "(" + String.join(", ", types) + ") as " + preparedSql);
            try (ResultSet resultSet = statement.executeQuery(
                    "explain (costs off) execute " + name + "(" + String.join(", ", values) + ")")) {
                while (resultSet.next()) {
                    plan.append(resultSet.getString(1)).append('\n');
                }
            }
        }
        return plan.toString();
    }

    private static String toPositionalSql(String sql) {
        StringBuilder positional = new StringBuilder();
        int parameterIndex = 0;
        for (char character : sql.toCharArray()) {
            if (character == '?') {
                parameterIndex++;
                positional.append('$').append(parameterIndex);
            } else {
                positional.append(character);
            }
        }
        return positional.toString();
    }

    @Test
    @DisplayName("两个真实事务竞争同一条记录时,只有一个事务能领取")
    void shouldAllowOnlyOneClaim_whenTwoTransactionsCompete() throws Exception {
        seedPendingRecord("tx-compete", "request-tx", 1);
        try (SqlSession first = sqlSessionFactory.openSession(false);
                SqlSession second = sqlSessionFactory.openSession(false)) {
            FileDispatchRepository firstRepository =
                    new FileDispatchRepository(first.getMapper(FileDispatchMapper.class));
            FileDispatchRepository secondRepository =
                    new FileDispatchRepository(second.getMapper(FileDispatchMapper.class));

            List<Long> firstCandidates = firstRepository.selectReceiptPollCandidateIds(1, MAX_AGE_SECONDS);
            assertThat(firstCandidates).hasSize(1);
            assertThat(secondRepository.selectReceiptPollCandidateIds(1, MAX_AGE_SECONDS))
                    .isEmpty();

            List<PendingReceiptPollRow> claimed =
                    firstRepository.claimReceiptPollByIds(FileDispatchReceiptPollClaimByIdsParam.builder()
                            .ids(firstCandidates)
                            .claimToken("claim-a")
                            .claimLeaseSeconds(180)
                            .build());
            assertThat(claimed).hasSize(1);
            first.commit();

            // 第一个事务已提交领取：第二个事务锁释放后仍不可见，因为领取到期时间在未来。
            assertThat(secondRepository.selectReceiptPollCandidateIds(1, MAX_AGE_SECONDS))
                    .isEmpty();
            second.rollback();
        }
    }

    @Test
    @DisplayName("领取回写事务回滚后,同一记录可被下一轮重新领取")
    void shouldReclaim_whenClaimTransactionRollsBack() {
        Long fileId = seedPendingRecord("tx-rollback", "request-rollback", 1);
        try (SqlSession first = sqlSessionFactory.openSession(false)) {
            FileDispatchRepository repository = new FileDispatchRepository(first.getMapper(FileDispatchMapper.class));
            List<Long> candidates = repository.selectReceiptPollCandidateIds(1, MAX_AGE_SECONDS);
            assertThat(candidates).hasSize(1);
            assertThat(repository.claimReceiptPollByIds(FileDispatchReceiptPollClaimByIdsParam.builder()
                            .ids(candidates)
                            .claimToken("claim-rollback")
                            .claimLeaseSeconds(180)
                            .build()))
                    .hasSize(1);
            first.rollback();
        }

        final String selectRowIdSql = "select id from batch.file_dispatch_record where tenant_id = ? and file_id = ?";
        Long rowId = jdbc.queryForObject(selectRowIdSql, Long.class, SLOW_TENANT, fileId);
        try (SqlSession second = sqlSessionFactory.openSession(true)) {
            FileDispatchRepository repository = new FileDispatchRepository(second.getMapper(FileDispatchMapper.class));
            List<Long> candidates = repository.selectReceiptPollCandidateIds(1, MAX_AGE_SECONDS);
            assertThat(candidates).containsExactly(rowId);
            assertThat(repository.claimReceiptPollByIds(FileDispatchReceiptPollClaimByIdsParam.builder()
                            .ids(candidates)
                            .claimToken("claim-retry")
                            .claimLeaseSeconds(180)
                            .build()))
                    .hasSize(1);
        }
    }

    private List<PendingReceiptPollRow> claim(int limit, String claimToken, long leaseSeconds) {
        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            FileDispatchRepository repository = new FileDispatchRepository(session.getMapper(FileDispatchMapper.class));
            List<Long> candidateIds = repository.selectReceiptPollCandidateIds(limit, MAX_AGE_SECONDS);
            if (candidateIds.isEmpty()) {
                return List.of();
            }
            return repository.claimReceiptPollByIds(FileDispatchReceiptPollClaimByIdsParam.builder()
                    .ids(candidateIds)
                    .claimToken(claimToken)
                    .claimLeaseSeconds(leaseSeconds)
                    .build());
        }
    }

    private int defer(PendingReceiptPollRow row, String claimToken) {
        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            return new FileDispatchRepository(session.getMapper(FileDispatchMapper.class))
                    .deferReceiptPoll(FileDispatchReceiptPollDeferParam.builder()
                            .tenantId(row.tenantId())
                            .fileId(row.fileId())
                            .channelCode(row.channelCode())
                            .externalRequestId(row.externalRequestId())
                            .dispatchAttempt(row.dispatchAttempt())
                            .claimToken(claimToken)
                            .backoffBaseSeconds(60)
                            .backoffMaxSeconds(1_800)
                            .build());
        }
    }

    private int ack(PendingReceiptPollRow row, String claimToken, String receiptCode) {
        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            return new FileDispatchRepository(session.getMapper(FileDispatchMapper.class))
                    .markReceiptPollAcked(FileDispatchReceiptPollAckParam.builder()
                            .tenantId(row.tenantId())
                            .fileId(row.fileId())
                            .channelCode(row.channelCode())
                            .externalRequestId(row.externalRequestId())
                            .dispatchAttempt(row.dispatchAttempt())
                            .claimToken(claimToken)
                            .receiptCode(receiptCode)
                            .dispatchStatus("ACKED")
                            .receiptStatus("SUCCESS")
                            .build());
        }
    }

    private <T> T withRepository(java.util.function.Function<FileDispatchRepository, T> action) {
        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            return action.apply(new FileDispatchRepository(session.getMapper(FileDispatchMapper.class)));
        }
    }

    private Long seedPendingRecord(String label, String externalRequestId, int dispatchAttempt) {
        final String insertRecordSql = """
        insert into batch.file_dispatch_record(
          tenant_id, file_id, channel_code, external_request_id, dispatch_attempt,
          dispatch_status, receipt_status, dispatched_at, receipt_poll_due_at)
        values (?, ?, 'CH-SLOW', ?, ?, ?, ?, now(), now())
        """;
        long fileId = 30_000L + Math.abs(label.hashCode() % 1_000L) + dispatchAttempt;
        jdbc.update(insertRecordSql, SLOW_TENANT, fileId, externalRequestId, dispatchAttempt, SENT, PENDING);
        return fileId;
    }

    private String dispatchStatus(PendingReceiptPollRow row) {
        final String selectStatusSql = """
        select dispatch_status from batch.file_dispatch_record
        where tenant_id = ? and file_id = ? and channel_code = ?
        """;
        return jdbc.queryForObject(selectStatusSql, String.class, row.tenantId(), row.fileId(), row.channelCode());
    }

    private Integer pendingCount() {
        final String countPendingSql = """
        select count(*) from batch.file_dispatch_record
        where dispatch_status = ? and receipt_status = ?
        """;
        return jdbc.queryForObject(countPendingSql, Integer.class, SENT, PENDING);
    }

    private void seedSlowTenantBatch() {
        final String insertSlowRecordSql = """
        insert into batch.file_dispatch_record(
          tenant_id, file_id, channel_code, external_request_id,
          dispatch_status, receipt_status, dispatched_at)
        values (?, ?, 'CH-SLOW', ?, ?, ?,
                now() - interval '10 hours' + (? * interval '1 second'))
        """;
        for (int i = 0; i < BATCH_LIMIT; i++) {
            jdbc.update(insertSlowRecordSql, SLOW_TENANT, 10_000L + i, "slow-" + i, SENT, PENDING, i);
        }
    }

    private void seedFastTenantRecord() {
        // 比全部慢渠道记录更晚投递，因此在 dispatched_at 升序下排在最后一条。
        final String insertFastRecordSql = """
        insert into batch.file_dispatch_record(
          tenant_id, file_id, channel_code, external_request_id,
          dispatch_status, receipt_status, dispatched_at)
        values (?, 20_000, 'CH-FAST', 'fast-0', ?, ?, now() - interval '1 minute')
        """;
        jdbc.update(insertFastRecordSql, FAST_TENANT, SENT, PENDING);
    }
}
