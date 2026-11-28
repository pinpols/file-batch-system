package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.BatchConsoleApiApplication;
import io.github.pinpols.batch.console.domain.ops.mapper.ConfigApprovalMapper;
import io.github.pinpols.batch.console.domain.ops.param.ConfigApprovalInsertParam;
import io.github.pinpols.batch.console.domain.ops.param.ConfigApprovalTransitionParam;
import io.github.pinpols.batch.console.domain.ops.view.ConfigApprovalRow;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@DisplayName("配置审批查询映射: 结果键保持驼峰形态,审批通过只影响一行")
class ConfigApprovalMapperIntegrationTest extends AbstractIntegrationTest {

    private final ConfigApprovalMapper configApprovalMapper;
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    ConfigApprovalMapperIntegrationTest(ConfigApprovalMapper configApprovalMapper, JdbcTemplate jdbcTemplate) {
        this.configApprovalMapper = configApprovalMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Test
    @DisplayName("查询与审批: 最新记录与按主键查询都保留驼峰键,审批写入返回一行")
    void shouldPreserveCamelCaseKeysForPostgresMapResults() {
        long suffix = BatchDateTimeSupport.utcEpochMillis();
        String tenantId = "t-config-approval-" + suffix;
        long releaseId = insertDraftRelease(tenantId);
        String insertConfigApprovalSql = """
        INSERT INTO batch.config_approval
          (tenant_id, release_id, approval_status, requested_by, review_comment,
           created_at, updated_at)
        VALUES (?, ?, 'PENDING', 'requester', 'integration test', now(), now())
        """;
        jdbcTemplate.update(insertConfigApprovalSql, tenantId, releaseId);

        ConfigApprovalRow latest = configApprovalMapper.selectLatestByRelease(tenantId, releaseId);
        assertThat(latest).isNotNull();
        assertThat(latest.tenantId()).isEqualTo(tenantId);
        assertThat(latest.releaseId()).isEqualTo(releaseId);
        assertThat(latest.approvalStatus()).isEqualTo("PENDING");
        assertThat(latest.requestedBy()).isEqualTo("requester");
        assertThat(latest.requestedAt()).isNotNull();
        assertThat(latest.createdAt()).isNotNull();
        assertThat(latest.updatedAt()).isNotNull();

        long approvalId = latest.id();
        ConfigApprovalRow byId = configApprovalMapper.selectById(tenantId, approvalId);
        assertThat(byId).isNotNull();
        assertThat(byId.releaseId()).isEqualTo(releaseId);
        assertThat(byId.approvalStatus()).isEqualTo("PENDING");

        int updated = configApprovalMapper.transition(
                ConfigApprovalTransitionParam.approved(tenantId, approvalId, "reviewer", "approved"));
        assertThat(updated).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("审批 Mapper 拒绝异租户与不存在的发布记录")
    void shouldRejectApproval_whenTenantReleaseIsMissing(boolean foreignRelease) {
        String owner = "approval-owner-" + UUID.randomUUID();
        String otherTenant = "approval-other-" + UUID.randomUUID();
        long releaseId = foreignRelease ? insertDraftRelease(owner) : Long.MAX_VALUE;
        ConfigApprovalInsertParam approval =
                new ConfigApprovalInsertParam(otherTenant, releaseId, "requester", null, null);

        assertThatThrownBy(() -> configApprovalMapper.insert(approval))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("fk_config_approval_release_tenant");
    }

    @Test
    @DisplayName("拒绝删除或改写仍被已审核记录引用的发布身份")
    void shouldProtectReleaseIdentity_whenReviewedApprovalRemains() {
        String tenantId = "approval-owner-" + UUID.randomUUID();
        long releaseId = insertDraftRelease(tenantId);
        configApprovalMapper.insert(new ConfigApprovalInsertParam(tenantId, releaseId, "requester", null, null));
        ConfigApprovalRow pending = configApprovalMapper.selectLatestByRelease(tenantId, releaseId);
        configApprovalMapper.transition(
                ConfigApprovalTransitionParam.rejected(tenantId, pending.id(), "reviewer", "rejected"));

        String deleteRelease = "delete from batch.config_release where tenant_id = ? and id = ?";
        String moveRelease = "update batch.config_release set tenant_id = ? where tenant_id = ? and id = ?";
        assertThatThrownBy(() -> jdbcTemplate.update(deleteRelease, tenantId, releaseId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("fk_config_approval_release_tenant");
        assertThatThrownBy(() -> jdbcTemplate.update(moveRelease, "other-tenant", tenantId, releaseId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("fk_config_approval_release_tenant");

        ConfigApprovalRow preserved = configApprovalMapper.selectLatestByRelease(tenantId, releaseId);
        assertThat(preserved.approvalStatus()).isEqualTo("REJECTED");
        assertThat(preserved.id()).isEqualTo(pending.id());
    }

    private long insertDraftRelease(String tenantId) {
        String insertRelease = """
        insert into batch.config_release (tenant_id, config_type, config_key, config_name)
        values (?, 'WORKFLOW', ?, 'Approval integration test')
        returning id
        """;
        return jdbcTemplate.queryForObject(
                insertRelease, Long.class, tenantId, UUID.randomUUID().toString());
    }
}
