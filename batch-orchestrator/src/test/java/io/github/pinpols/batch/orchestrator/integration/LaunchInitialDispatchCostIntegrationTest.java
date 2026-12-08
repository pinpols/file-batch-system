package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.dto.LaunchResponse;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.orchestrator.BatchOrchestratorApplication;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunLaunchService;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * 根启动首派发的容量与结构回归：{@code workflow_run.current_node_code} 保存全部首节点编码的逗号拼接。
 *
 * <p>对应 {@code docs/plans/distributed-batch-remediation-2026-12-08.md} §1 (BF-20261208-03)：V396 把该列与归档镜像
 * 扩为 TEXT 后，宽编码扇出与 127/128/129 字符边界都应成功启动，且同一请求重投仍只产生一个根运行。另一组用例在同一环境
 * 测量首层宽度 1/8/32 的单次启动墙钟，用于判断“首派发是否值得拆出消费线程”。绝对毫秒只代表本机容器，不能替代生产测量。
 */
@Tag("integration")
@SpringBootTest(classes = BatchOrchestratorApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DisplayName("根启动首派发:宽编码扇出可启动,单次占用随首层宽度增长")
class LaunchInitialDispatchCostIntegrationTest extends AbstractIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(LaunchInitialDispatchCostIntegrationTest.class);

    private static final String TENANT = "t1";
    private static final LocalDate BIZ_DATE = LocalDate.of(2026, 2, 10);
    private static final int[] FANOUT_WIDTHS = {1, 8, 32};

    private final WorkflowRunLaunchService workflowRunLaunchService;

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    LaunchInitialDispatchCostIntegrationTest(
            WorkflowRunLaunchService workflowRunLaunchService, JdbcTemplate jdbcTemplate) {
        this.workflowRunLaunchService = workflowRunLaunchService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @BeforeEach
    void prepareTenantRows() {
        final String insertCalendarSql = """
        insert into batch.business_calendar(
          tenant_id, calendar_code, calendar_name, timezone, enabled)
        values (?, 'JOB_CALENDAR', 'Integration Job Calendar', 'UTC', true)
        on conflict (tenant_id, calendar_code) do nothing
        """;
        jdbcTemplate.update(insertCalendarSql, TENANT);
    }

    @Test
    @DisplayName("宽度 1/8/32 的根启动都完成首派发,耗时随宽度增长")
    void shouldGrowLaunchWallClock_whenInitialFanOutWidens() {
        long[] elapsedMillis = new long[FANOUT_WIDTHS.length];
        for (int i = 0; i < FANOUT_WIDTHS.length; i++) {
            elapsedMillis[i] = launchAndMeasure(widthFanOutCodes(FANOUT_WIDTHS[i]), "width-" + FANOUT_WIDTHS[i]);
        }

        for (int i = 0; i < FANOUT_WIDTHS.length; i++) {
            log.info(
                    "initial dispatch width {} nodes -> {} ms ({} ms/node)",
                    FANOUT_WIDTHS[i],
                    elapsedMillis[i],
                    String.format("%.2f", (double) elapsedMillis[i] / FANOUT_WIDTHS[i]));
        }

        // 不做脆弱的时间阈值断言；只固定“宽度越大不会更快”的方向，并核对派发完整性。
        assertThat(elapsedMillis[FANOUT_WIDTHS.length - 1]).isGreaterThanOrEqualTo(elapsedMillis[0]);
    }

    @Test
    @DisplayName("32 个长编码首节点拼接远超旧列宽时仍完整启动,重投不产生第二个根运行")
    void shouldLaunchWideFanOut_whenJoinedNodeCodesExceedLegacyWidth() {
        List<String> longCodes = new ArrayList<>();
        for (int i = 1; i <= 32; i++) {
            longCodes.add("FANOUT_NODE_" + i);
        }
        String joined = String.join(",", longCodes);
        assertThat(joined.length()).isGreaterThan(128);

        Seed seed = seedWorkflow(longCodes, "legacy-width");
        LaunchResponse response = workflowRunLaunchService.launch(launchRequestFor(seed));

        assertThat(response.instanceNo()).isNotBlank();
        assertThat(storedCurrentNodeCode(seed.requestId())).isEqualTo(joined);
        assertThat(dispatchedNodes(seed.requestId())).isEqualTo(32);
        assertColumnTypesAreText();

        // 同一请求重投：仍只有一个根运行，且首节点没有被重复派发。
        workflowRunLaunchService.launch(launchRequestFor(seed));
        assertThat(workflowRunCount(seed.requestId())).isEqualTo(1);
        assertThat(dispatchedNodes(seed.requestId())).isEqualTo(32);
    }

    @Test
    @DisplayName("拼接长度 127/128/129 字符的边界输入都能启动并原样保存")
    void shouldAcceptJoinedNodeCodes_whenLengthAtLegacyBoundary() {
        int[] boundaries = {127, 128, 129};
        for (int targetLength : boundaries) {
            // 两个首节点编码：长度 targetLength-65 与 64，加一个逗号恰好等于目标长度。
            int firstCodeLength = targetLength - 65;
            List<String> codes = List.of("N".repeat(firstCodeLength), "M".repeat(64));
            String joined = String.join(",", codes);
            assertThat(joined.length()).isEqualTo(targetLength);

            Seed seed = seedWorkflow(codes, "boundary-" + targetLength);
            LaunchResponse response = workflowRunLaunchService.launch(launchRequestFor(seed));

            assertThat(response.instanceNo()).isNotBlank();
            assertThat(storedCurrentNodeCode(seed.requestId())).isEqualTo(joined);
            assertThat(dispatchedNodes(seed.requestId())).isEqualTo(2);
        }
    }

    private long launchAndMeasure(List<String> nodeCodes, String label) {
        Seed seed = seedWorkflow(nodeCodes, label);

        long startNanos = System.nanoTime();
        LaunchResponse response = workflowRunLaunchService.launch(launchRequestFor(seed));
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;

        assertThat(response.instanceNo()).isNotBlank();
        assertThat(dispatchedNodes(seed.requestId())).isEqualTo(nodeCodes.size());
        return elapsedMillis;
    }

    private static List<String> widthFanOutCodes(int width) {
        List<String> codes = new ArrayList<>();
        for (int i = 1; i <= width; i++) {
            codes.add("J" + i);
        }
        return codes;
    }

    private LaunchRequest launchRequestFor(Seed seed) {
        return LaunchRequest.builder()
                .tenantId(TENANT)
                .workflowDefinitionId(seed.workflowDefinitionId())
                .bizDate(BIZ_DATE)
                .triggerType(TriggerType.API)
                .requestId(seed.requestId())
                .traceId("trace-" + seed.requestId())
                .params(Map.of())
                .build();
    }

    private String storedCurrentNodeCode(String requestId) {
        final String selectCurrentNodeCodeSql = """
        select run.current_node_code
        from batch.workflow_run run
        join batch.trigger_request request on request.id = run.trigger_request_id
        where request.tenant_id = ? and request.request_id = ?
        """;
        return jdbcTemplate.queryForObject(selectCurrentNodeCodeSql, String.class, TENANT, requestId);
    }

    private Integer dispatchedNodes(String requestId) {
        final String countDispatchedNodesSql = """
        select count(*)
        from batch.workflow_node_run node_run
        join batch.workflow_run run on run.id = node_run.workflow_run_id
        join batch.trigger_request request on request.id = run.trigger_request_id
        where request.tenant_id = ? and request.request_id = ?
          and node_run.node_type = 'JOB'
          and node_run.job_instance_id is not null
        """;
        return jdbcTemplate.queryForObject(countDispatchedNodesSql, Integer.class, TENANT, requestId);
    }

    private Integer workflowRunCount(String requestId) {
        final String countRunsSql = """
        select count(*)
        from batch.workflow_run run
        join batch.trigger_request request on request.id = run.trigger_request_id
        where request.tenant_id = ? and request.request_id = ?
        """;
        return jdbcTemplate.queryForObject(countRunsSql, Integer.class, TENANT, requestId);
    }

    private void assertColumnTypesAreText() {
        final String selectColumnTypeSql = """
        select data_type from information_schema.columns
        where table_schema = ? and table_name = ? and column_name = 'current_node_code'
        """;
        String hotType = jdbcTemplate.queryForObject(selectColumnTypeSql, String.class, "batch", "workflow_run");
        String archiveType =
                jdbcTemplate.queryForObject(selectColumnTypeSql, String.class, "archive", "workflow_run_archive");
        assertThat(hotType).isEqualTo("text");
        assertThat(archiveType).isEqualTo("text");
    }

    private Seed seedWorkflow(List<String> nodeCodes, String label) {
        String suffix = Long.toUnsignedString(System.nanoTime()) + "-"
                + UUID.randomUUID().toString().substring(0, 8);
        String jobCode = "IT_FANOUT_" + suffix;
        String workflowCode = "WF_FANOUT_" + label + "_" + suffix;
        String requestId = "req-fanout-" + label + "-" + suffix;
        String workerGroup = "wg-fanout-" + suffix;

        final String insertJobDefinitionSql = """
        insert into batch.job_definition(
          tenant_id, job_code, job_name, job_type, biz_type, schedule_type, timezone,
          calendar_code, priority, queue_code, worker_group, trigger_mode, dag_enabled,
          shard_strategy, retry_policy, retry_max_count, timeout_seconds, enabled, version)
        values (?, ?, ?, 'IMPORT', 'IT', 'MANUAL', 'UTC', 'JOB_CALENDAR',
          5, 'q-it', ?, 'API', false, 'NONE', 'NONE', 0, 0, true, 1)
        """;
        jdbcTemplate.update(insertJobDefinitionSql, TENANT, jobCode, "fanout " + jobCode, workerGroup);

        final String insertWorkflowDefinitionSql = """
        insert into batch.workflow_definition(
          tenant_id, workflow_code, workflow_name, workflow_type, version, enabled, calendar_code)
        values (?, ?, ?, 'DAG', 1, true, 'JOB_CALENDAR')
        returning id
        """;
        Long workflowDefinitionId = jdbcTemplate.queryForObject(
                insertWorkflowDefinitionSql, Long.class, TENANT, workflowCode, "fanout " + label);

        final String insertBoundaryNodesSql = """
        insert into batch.workflow_node(
          tenant_id, workflow_definition_id, node_code, node_name, node_type,
          related_job_code, node_order, retry_policy, retry_max_count, timeout_seconds, enabled)
        values (?, ?, 'START', 'Start', 'START', null, 0, 'NONE', 0, 0, true),
               (?, ?, 'END', 'End', 'END', null, ?, 'NONE', 0, 0, true)
        """;
        jdbcTemplate.update(
                insertBoundaryNodesSql,
                TENANT,
                workflowDefinitionId,
                TENANT,
                workflowDefinitionId,
                nodeCodes.size() + 1);

        final String insertJobNodeSql = """
        insert into batch.workflow_node(
          tenant_id, workflow_definition_id, node_code, node_name, node_type,
          related_job_code, node_order, retry_policy, retry_max_count, timeout_seconds, enabled)
        values (?, ?, ?, ?, 'JOB', ?, ?, 'NONE', 0, 0, true)
        """;
        final String insertFanOutEdgesSql = """
        insert into batch.workflow_edge(
          tenant_id, workflow_definition_id, from_node_code, to_node_code, edge_type, enabled)
        values (?, ?, 'START', ?, 'ALWAYS', true), (?, ?, ?, 'END', 'SUCCESS', true)
        """;
        for (int i = 0; i < nodeCodes.size(); i++) {
            String nodeCode = nodeCodes.get(i);
            jdbcTemplate.update(
                    insertJobNodeSql, TENANT, workflowDefinitionId, nodeCode, "Fanout job " + (i + 1), jobCode, i + 1);
            jdbcTemplate.update(
                    insertFanOutEdgesSql,
                    TENANT,
                    workflowDefinitionId,
                    nodeCode,
                    TENANT,
                    workflowDefinitionId,
                    nodeCode);
        }

        final String insertAcceptedRequestSql = """
        insert into batch.trigger_request(
          tenant_id, request_id, trigger_type, workflow_definition_id, biz_date,
          dedup_key, request_status, trace_id)
        values (?, ?, ?, ?, ?, ?, 'ACCEPTED', ?)
        """;
        jdbcTemplate.update(
                insertAcceptedRequestSql,
                TENANT,
                requestId,
                TriggerType.API.code(),
                workflowDefinitionId,
                BIZ_DATE,
                "dedup-" + requestId,
                "trace-" + label);

        final String insertWorkerSql = """
        insert into batch.worker_registry(
          tenant_id, worker_code, worker_group, capability_tags, status, heartbeat_at, current_load)
        values (?, ?, ?, '[]'::jsonb, 'ONLINE', now(), 0)
        """;
        jdbcTemplate.update(insertWorkerSql, TENANT, "wk-fanout-" + suffix, workerGroup);
        return new Seed(workflowDefinitionId, requestId);
    }

    private record Seed(Long workflowDefinitionId, String requestId) {}
}
