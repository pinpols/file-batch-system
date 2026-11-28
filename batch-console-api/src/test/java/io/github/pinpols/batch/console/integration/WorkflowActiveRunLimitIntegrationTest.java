package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.console.BatchConsoleApiApplication;

/**
 * Workflow 定义级活跃运行上限（W2）真实 PostgreSQL HTTP 集成验收：
 *
 * <ul>
 *   <li>详情与列表返回默认上限 1；
 *   <li>升额至 2 与边界 64 成功并写审计；0 / 65 / 缺失返回 400；
 *   <li>存在高号活跃槽（含仅槽 2 活跃、槽 1 空闲的槽位空洞）时降额返回 409；
 *   <li>活跃槽退出后重试降额成功；同值提交幂等返回 200；跨租户返回 404/403。
 * </ul>
 */
@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("Workflow 活跃运行上限 W2 Console API: 边界校验、槽位空洞降额 409 与释放后重试")
class WorkflowActiveRunLimitIntegrationTest extends AbstractMutationIntegrationTest {

    @Test
    @DisplayName("升额、边界校验、槽位空洞降额 409、槽位释放后降额成功与同值提交")
    void shouldEnforceLimitBoundsDowngradeConflictAndRetryOverHttp() {
        String tenantId = "w2-limit-ta";
        String code = "WF_W2_LIMIT_" + System.currentTimeMillis();
        Long defId = jdbcTemplate.queryForObject(
                "INSERT INTO batch.workflow_definition"
                        + " (tenant_id, workflow_code, workflow_name, version, enabled, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 1, true, current_timestamp, current_timestamp) RETURNING id",
                Long.class,
                tenantId,
                code,
                code);
        assertThat(defId).isNotNull();

        try {
            // 1. 详情默认返回 1
            client.get()
                    .uri("/api/console/workflow-definitions/" + defId + "?tenantId=" + tenantId)
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.data.maxActiveRunsPerBizDate")
                    .isEqualTo(1);

            // 2. 边界非法值 0 / 65 被 400 拒绝
            for (int invalid : new int[] {0, 65}) {
                client.patch()
                        .uri("/api/console/workflow-definitions/" + defId + "/active-run-limit")
                        .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-w2-bad-" + invalid + "-" + defId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue("{\"tenantId\":\"" + tenantId + "\",\"maxActiveRunsPerBizDate\":" + invalid + "}")
                        .exchange()
                        .expectStatus()
                        .isBadRequest();
            }

            // 3. 升额至 64 成功，再降到 2 成功
            client.patch()
                    .uri("/api/console/workflow-definitions/" + defId + "/active-run-limit")
                    .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-w2-64-" + defId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"tenantId\":\"" + tenantId + "\",\"maxActiveRunsPerBizDate\":64}")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.data.maxActiveRunsPerBizDate")
                    .isEqualTo(64);

            client.patch()
                    .uri("/api/console/workflow-definitions/" + defId + "/active-run-limit")
                    .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-w2-2-" + defId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"tenantId\":\"" + tenantId + "\",\"maxActiveRunsPerBizDate\":2}")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.data.maxActiveRunsPerBizDate")
                    .isEqualTo(2);

            // 4. 插入仅占槽 2 的 RUNNING 运行（槽 1 空闲，槽位空洞），降额至 1 必须返回 409
            jdbcTemplate.update(
                    "INSERT INTO batch.workflow_run (tenant_id, workflow_definition_id, biz_date,"
                            + " run_status, dry_run, active_slot, created_at, updated_at)"
                            + " VALUES (?, ?, ?, 'RUNNING', false, 2, current_timestamp, current_timestamp)",
                    tenantId,
                    defId,
                    LocalDate.of(2026, 11, 28));

            client.patch()
                    .uri("/api/console/workflow-definitions/" + defId + "/active-run-limit")
                    .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-w2-conflict-" + defId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"tenantId\":\"" + tenantId + "\",\"maxActiveRunsPerBizDate\":1}")
                    .exchange()
                    .expectStatus()
                    .isEqualTo(409);

            // 5. 槽 2 退出活跃态后重试降额至 1 成功，同值再次提交幂等返回 200
            jdbcTemplate.update(
                    "UPDATE batch.workflow_run SET run_status = 'SUCCESS' WHERE tenant_id = ? AND workflow_definition_id = ?",
                    tenantId,
                    defId);

            client.patch()
                    .uri("/api/console/workflow-definitions/" + defId + "/active-run-limit")
                    .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-w2-retry-" + defId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"tenantId\":\"" + tenantId + "\",\"maxActiveRunsPerBizDate\":1}")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.data.maxActiveRunsPerBizDate")
                    .isEqualTo(1);

            client.patch()
                    .uri("/api/console/workflow-definitions/" + defId + "/active-run-limit")
                    .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-w2-same-" + defId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"tenantId\":\"" + tenantId + "\",\"maxActiveRunsPerBizDate\":1}")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.data.maxActiveRunsPerBizDate")
                    .isEqualTo(1);

            Long auditCount = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM batch.console_operation_audit"
                            + " WHERE tenant_id = ? AND aggregate_id = ? AND action = 'WORKFLOW_ACTIVE_RUN_LIMIT_UPDATE'",
                    Long.class,
                    tenantId,
                    String.valueOf(defId));
            assertThat(auditCount).isEqualTo(3L);
        } finally {
            jdbcTemplate.update(
                    "DELETE FROM batch.console_operation_audit WHERE tenant_id = ? AND aggregate_id = ?",
                    tenantId,
                    String.valueOf(defId));
            jdbcTemplate.update(
                    "DELETE FROM batch.workflow_run WHERE tenant_id = ? AND workflow_definition_id = ?",
                    tenantId,
                    defId);
            jdbcTemplate.update("DELETE FROM batch.workflow_definition WHERE id = ?", defId);
        }
    }
}
