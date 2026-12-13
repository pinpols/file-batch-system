package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.test.context.TestConstructor;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.BatchConsoleApiApplication;
import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver;
import io.github.pinpols.batch.console.application.audit.ConsoleAiTools;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationDecision;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationPort;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisFieldScopes;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisRequest;
import io.github.pinpols.batch.console.application.contract.request.auth.AiPageContextRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiConversationMapper;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * AI-SEC-02 回归：真实 PostgreSQL 上的对象、字段与租户授权。
 *
 * <p>本类分两层。业务层使用生产查询、对象解析器、诊断编排与授权端口，验证跨租户对象与不存在对象不可区分、管理员与审计员字段范围不同。数据库层用
 * {@code NOSUPERUSER NOBYPASSRLS} 普通角色执行同一事务，验证 {@code console_ai_conversation} 的 FORCE RLS：未绑定
 * {@code app.tenant_id} 或绑定其他租户时读不到行。两层不能互相替代。
 */
@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("Console AI 双租户授权与 RLS 集成回归")
class ConsoleAiTenantAuthorizationIntegrationTest extends AbstractIntegrationTest {

    private static final String APPLICATION_ROLE = "ai_tenant_authorization_app_test";

    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final ConsoleQueryApplicationService queryService;
    private final ConsoleAiObjectContextResolver objectContextResolver;
    private final ConsoleAiDiagnosisOrchestrator diagnosisOrchestrator;
    private final DiagnosisAuthorizationPort authorizationPort;
    private final ConsoleAiConversationMapper conversationMapper;

    private String alphaTenant;
    private String betaTenant;
    private long alphaInstanceId;
    private long betaInstanceId;
    private String alphaConversationId;
    private String betaConversationId;

    ConsoleAiTenantAuthorizationIntegrationTest(
            JdbcTemplate jdbc,
            DataSource dataSource,
            ConsoleQueryApplicationService queryService,
            ConsoleAiObjectContextResolver objectContextResolver,
            ConsoleAiDiagnosisOrchestrator diagnosisOrchestrator,
            DiagnosisAuthorizationPort authorizationPort,
            ConsoleAiConversationMapper conversationMapper) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.queryService = queryService;
        this.objectContextResolver = objectContextResolver;
        this.diagnosisOrchestrator = diagnosisOrchestrator;
        this.authorizationPort = authorizationPort;
        this.conversationMapper = conversationMapper;
    }

    @BeforeEach
    void seedTenantsAndPermissions() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        alphaTenant = "ai-auth-alpha-" + suffix;
        betaTenant = "ai-auth-beta-" + suffix;
        alphaConversationId = "conversation-alpha-" + suffix;
        betaConversationId = "conversation-beta-" + suffix;

        alphaInstanceId = insertJobInstance(alphaTenant, "ALPHA_JOB_" + suffix, "trace-alpha");
        betaInstanceId = insertJobInstance(betaTenant, "BETA_JOB_" + suffix, "trace-beta");
        insertConversation(alphaTenant, alphaConversationId, "owner-alpha");
        insertConversation(betaTenant, betaConversationId, "owner-beta");

        String createRoleSql = """
                DO $$ BEGIN
                  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '%s') THEN
                    CREATE ROLE %s NOSUPERUSER NOBYPASSRLS;
                  END IF;
                END $$
                """.formatted(APPLICATION_ROLE, APPLICATION_ROLE);
        jdbc.execute(createRoleSql);
        jdbc.execute("GRANT USAGE ON SCHEMA batch TO " + APPLICATION_ROLE);
        jdbc.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA batch TO " + APPLICATION_ROLE);
        jdbc.execute("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA batch TO " + APPLICATION_ROLE);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("delete from batch.console_ai_conversation where tenant_id in (?, ?)", alphaTenant, betaTenant);
        jdbc.update("delete from batch.job_instance where tenant_id in (?, ?)", alphaTenant, betaTenant);
        jdbc.update("delete from batch.job_definition where tenant_id in (?, ?)", alphaTenant, betaTenant);
    }

    @Test
    @DisplayName("对象解析与只读工具按当前租户读取，跨租户对象与不存在对象同样拒绝")
    void shouldIsolateObjectResolverAndToolsByTenant() {
        AiPageContextRequest alphaContext = pageContext("JOB_INSTANCE", String.valueOf(alphaInstanceId));
        AiPageContextRequest betaContext = pageContext("JOB_INSTANCE", String.valueOf(betaInstanceId));

        ConsoleAiObjectContextResolver.ResolvedObjectContext resolved =
                objectContextResolver.resolve(alphaTenant, alphaContext, null).orElseThrow();
        assertThat(resolved.promptSnapshot()).contains("objectRef=JOB_INST_REF").doesNotContain("ALPHA_JOB_");
        assertThat(resolved.diagnosis().blockedNodes()).anyMatch(node -> node.startsWith("ALPHA_JOB_"));

        assertThat(objectContextResolver.resolve(alphaTenant, betaContext, null))
                .isEmpty();
        assertThat(objectContextResolver.resolve(alphaTenant, pageContext("JOB_INSTANCE", "999999"), null))
                .isEmpty();

        ConsoleAiTools alphaTools = objectContextResolver.createTools(alphaTenant, queryService, null, 5, false);
        assertThat(alphaTools.getJobInstance(alphaInstanceId))
                .contains("objectRef=JOB_INST_REF")
                .contains("status=FAILED")
                .doesNotContain("ALPHA_JOB_");
        assertThat(alphaTools.getClusterDiagnostics()).contains("仅管理员");

        ConsoleAiTools adminTools = objectContextResolver.createTools(alphaTenant, queryService, null, 5, true);
        assertThat(adminTools.getClusterDiagnostics()).doesNotContain("仅管理员");

        assertThatThrownBy(() -> alphaTools.getJobInstance(betaInstanceId))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getCode()).isEqualTo(ResultCode.NOT_FOUND));
    }

    @Test
    @DisplayName("诊断授权按角色区分字段范围，跨租户与不存在目标返回同一不可用结果")
    void shouldAuthorizeDiagnosisByTenantAndFieldScope() {
        DiagnosisOutcome admin = diagnosisOrchestrator.diagnoseFacts(
                request(alphaTenant, "alpha-admin", Set.of(ConsoleRoles.ADMIN), alphaInstanceId));
        DiagnosisOutcome auditor = diagnosisOrchestrator.diagnoseFacts(
                request(alphaTenant, "alpha-auditor", Set.of(ConsoleRoles.AUDITOR), alphaInstanceId));
        DiagnosisOutcome crossTenant = diagnosisOrchestrator.diagnoseFacts(
                request(betaTenant, "beta-admin", Set.of(ConsoleRoles.ADMIN), alphaInstanceId));
        DiagnosisOutcome missing = diagnosisOrchestrator.diagnoseFacts(
                request(betaTenant, "beta-admin", Set.of(ConsoleRoles.ADMIN), 999_999L));

        assertThat(admin.snapshot()).isNotNull();
        assertThat(auditor.snapshot()).isNotNull();
        assertThat(admin.modelInvoked()).isFalse();
        assertThat(auditor.modelInvoked()).isFalse();

        assertThat(crossTenant).isEqualTo(missing);
        assertThat(crossTenant.snapshot()).isNull();
        assertThat(crossTenant.degraded()).isTrue();
        assertThat(crossTenant.modelInvoked()).isFalse();
        assertThat(crossTenant.matchedKnowledgeRefs()).isEmpty();

        DiagnosisAuthorizationDecision adminDecision = authorizationPort.authorize(
                request(alphaTenant, "alpha-admin", Set.of(ConsoleRoles.ADMIN), alphaInstanceId));
        DiagnosisAuthorizationDecision auditorDecision = authorizationPort.authorize(
                request(alphaTenant, "alpha-auditor", Set.of(ConsoleRoles.AUDITOR), alphaInstanceId));
        DiagnosisAuthorizationDecision crossTenantDecision = authorizationPort.authorize(
                request(betaTenant, "beta-admin", Set.of(ConsoleRoles.ADMIN), alphaInstanceId));
        DiagnosisAuthorizationDecision noRoleDecision = authorizationPort.authorize(
                request(alphaTenant, "alpha-reader", Set.of("ROLE_READONLY"), alphaInstanceId));

        assertThat(adminDecision.allowed()).isTrue();
        assertThat(adminDecision.allowedFieldScopes())
                .contains(DiagnosisFieldScopes.BASIC_INSTANCE, DiagnosisFieldScopes.CLUSTER_DEEP);
        assertThat(auditorDecision.allowed()).isTrue();
        assertThat(auditorDecision.allowedFieldScopes())
                .contains(DiagnosisFieldScopes.BASIC_INSTANCE)
                .doesNotContain(DiagnosisFieldScopes.CLUSTER_DEEP);
        assertThat(crossTenantDecision.allowed()).isFalse();
        assertThat(crossTenantDecision.denialCode()).isEqualTo(noRoleDecision.denialCode());
        assertThat(crossTenantDecision.allowedFieldScopes()).isEmpty();
        assertThat(noRoleDecision.allowed()).isFalse();
    }

    @Test
    @DisplayName("普通数据库角色在 FORCE RLS 下只能读到绑定租户的 AI 会话")
    void shouldEnforceConversationRlsUnderNonBypassRole() {
        assertThat(totalConversationsAsRole(alphaTenant)).isEqualTo(1);
        assertThat(totalConversationsAsRole(betaTenant)).isEqualTo(1);
        assertThat(totalConversationsAsRole("")).isZero();
    }

    @Test
    @DisplayName("生产会话 Mapper 在普通角色下必须绑定租户上下文才能读到会话")
    void shouldRequireTenantBindingForConversationMapperUnderRls() {
        executeWithApplicationRole("", () -> {
            // 显式租户条件命中，但尚未绑定 GUC：FORCE RLS 必须返回空。
            assertThat(conversationMapper.selectActiveByOwner(alphaTenant, alphaConversationId, "owner-alpha"))
                    .isNull();
        });

        executeWithApplicationRole("", () -> {
            conversationMapper.setTenantContext(alphaTenant);
            assertThat(conversationMapper.selectActiveByOwner(alphaTenant, alphaConversationId, "owner-alpha"))
                    .isNotNull();
            assertThat(conversationMapper.selectActiveByOwner(alphaTenant, betaConversationId, "owner-beta"))
                    .isNull();
        });
    }

    private void executeWithApplicationRole(String boundTenant, Runnable action) {
        TransactionTemplate transaction = transactionTemplate();
        transaction.executeWithoutResult(status -> {
            Connection connection = DataSourceUtils.getConnection(dataSource);
            try {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("SET LOCAL ROLE " + APPLICATION_ROLE);
                }
                try (PreparedStatement statement =
                        connection.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
                    statement.setString(1, boundTenant);
                    statement.execute();
                }
                action.run();
            } catch (Exception failure) {
                throw new IllegalStateException("failed to execute as application role", failure);
            } finally {
                DataSourceUtils.releaseConnection(connection, dataSource);
            }
        });
    }

    private TransactionTemplate transactionTemplate() {
        // 使用与 Mapper 相同的 DataSource 构造事务，确保 SET LOCAL ROLE 与 MyBatis 使用同一连接。
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    private long totalConversationsAsRole(String boundTenant) {
        return countConversationsAsRole(boundTenant, "select count(*) from batch.console_ai_conversation");
    }

    private long countConversationsAsRole(String boundTenant, String countSql) {
        TransactionTemplate transaction = transactionTemplate();
        Long count = transaction.execute(status -> {
            Connection connection = DataSourceUtils.getConnection(dataSource);
            try {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("SET LOCAL ROLE " + APPLICATION_ROLE);
                }
                try (PreparedStatement statement =
                        connection.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
                    statement.setString(1, boundTenant);
                    statement.execute();
                }
                try (PreparedStatement statement = connection.prepareStatement(countSql)) {
                    try (ResultSet result = statement.executeQuery()) {
                        return result.next() ? result.getLong(1) : 0L;
                    }
                }
            } catch (Exception failure) {
                throw new IllegalStateException("failed to read conversations as application role", failure);
            } finally {
                DataSourceUtils.releaseConnection(connection, dataSource);
            }
        });
        return count == null ? 0L : count;
    }

    private void insertConversation(String tenantId, String conversationId, String ownerUserId) {
        jdbc.update(
                "insert into batch.console_ai_conversation "
                        + "(id, tenant_id, owner_user_id, context_version, expires_at) "
                        + "values (?, ?, ?, 'v1', now() + interval '1 day')",
                conversationId,
                tenantId,
                ownerUserId);
    }

    private long insertJobInstance(String tenantId, String jobCode, String traceId) {
        Long definitionId = jdbc.query(
                "insert into batch.job_definition "
                        + "(tenant_id, job_code, job_name, job_type, schedule_type, timezone, created_at, updated_at) "
                        + "values (?, ?, ?, 'GENERAL', 'MANUAL', 'Asia/Shanghai', now(), now()) returning id",
                rs -> rs.next() ? rs.getLong(1) : null,
                tenantId,
                jobCode,
                jobCode + " name");
        Long instanceId = jdbc.query(
                "insert into batch.job_instance "
                        + "(tenant_id, job_definition_id, job_code, instance_no, biz_date, trigger_type, "
                        + "instance_status, priority, dedup_key, trace_id, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, 'MANUAL', 'FAILED', 5, ?, ?, now(), now()) returning id",
                rs -> rs.next() ? rs.getLong(1) : null,
                tenantId,
                definitionId,
                jobCode,
                "1",
                java.sql.Date.valueOf(LocalDate.now()),
                tenantId + ":" + jobCode,
                traceId);
        return instanceId == null ? 0L : instanceId;
    }

    private static AiPageContextRequest pageContext(String type, String id) {
        AiPageContextRequest request = new AiPageContextRequest();
        request.setObjectType(type);
        request.setObjectId(id);
        return request;
    }

    private static DiagnosisRequest request(String tenantId, String userId, Set<String> roles, long instanceId) {
        return new DiagnosisRequest(
                tenantId,
                userId,
                roles,
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                instanceId,
                Instant.now());
    }
}
