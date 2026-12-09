package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.pinpols.batch.console.BatchConsoleApiApplication;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * C03（V392/V393）：Webhook 投递日志只保留 {@code (tenant_id, subscription_id)} 复合外键。
 * V393 删除 V45 的 {@code subscription_id} 单列外键，避免它先于同租户约束报错。
 * 复合外键拒绝跨租户关联、缺失订阅及物理删除/改租户仍被引用的订阅，并保留软停用后的历史日志。
 */
@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@DisplayName("Webhook 投递日志同租户订阅引用: 拒绝跨租户与物理删父, 保留软停用历史与双事务并发护栏")
class WebhookDeliveryLogTenantReferenceIntegrationTest extends AbstractIntegrationTest {

    private static final String FK_NAME = "fk_webhook_delivery_log_subscription_tenant";
    /** V393 删除的 V45 单列外键。目录断言确认它已不存在，拒绝路径只报同租户复合外键。 */
    private static final String LEGACY_FK_NAME = "webhook_delivery_log_subscription_id_fkey";

    private final JdbcTemplate jdbcTemplate;
    private final DataSource dataSource;

    @Autowired
    WebhookDeliveryLogTenantReferenceIntegrationTest(JdbcTemplate jdbcTemplate, DataSource dataSource) {
        this.jdbcTemplate = jdbcTemplate;
        this.dataSource = dataSource;
    }

    @Test
    @DisplayName("只保留已验证的同租户复合外键，不再保留 subscription_id 单列外键")
    void shouldKeepOnlyValidatedTenantSubscriptionForeignKey() {
        String selectForeignKeySql = """
                select c.convalidated, c.confdeltype::text as delete_action,
                       pg_get_constraintdef(c.oid) as definition
                  from pg_constraint c
                 where c.conrelid = 'batch.webhook_delivery_log'::regclass
                   and c.conname = ?
                """;
        Map<String, Object> constraint = jdbcTemplate.queryForMap(selectForeignKeySql, FK_NAME);
        assertThat(constraint).containsEntry("convalidated", true).containsEntry("delete_action", "r");
        assertThat(constraint.get("definition").toString())
                .contains(
                        "FOREIGN KEY (tenant_id, subscription_id)",
                        "REFERENCES batch.webhook_subscription(tenant_id, id)",
                        "ON DELETE RESTRICT");

        String countLegacyForeignKeysSql = """
                select count(*)
                  from pg_constraint
                 where conrelid = 'batch.webhook_delivery_log'::regclass
                   and conname = ?
                """;
        Long legacyConstraints = jdbcTemplate.queryForObject(countLegacyForeignKeysSql, Long.class, LEGACY_FK_NAME);
        assertThat(legacyConstraints).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("投递日志写入拒绝异租户与不存在的订阅 ID")
    void shouldRejectDeliveryLog_whenTenantSubscriptionIsMissing(boolean foreignSubscription) {
        String ownerTenant = "wh-owner-" + UUID.randomUUID();
        String otherTenant = "wh-other-" + UUID.randomUUID();
        long subscriptionId = foreignSubscription ? insertSubscription(ownerTenant) : Long.MAX_VALUE;

        assertThatThrownBy(() -> insertDeliveryLog(otherTenant, subscriptionId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining(FK_NAME);
    }

    @Test
    @DisplayName("同租户投递日志写入成功，软停用订阅保留历史日志，物理删除或改写租户被外键拒绝")
    void shouldProtectSubscriptionIdentity_whenDeliveryLogRemains() {
        String tenantId = "wh-owner-" + UUID.randomUUID();
        long subscriptionId = insertSubscription(tenantId);
        long logId = insertDeliveryLog(tenantId, subscriptionId);
        assertThat(logId).isPositive();

        // 软停用保留历史日志
        int disabled = jdbcTemplate.update(
                "update batch.webhook_subscription set enabled = false where tenant_id = ? and id = ?",
                tenantId,
                subscriptionId);
        assertThat(disabled).isEqualTo(1);
        Integer remainingLogs = jdbcTemplate.queryForObject(
                "select count(*) from batch.webhook_delivery_log where tenant_id = ? and id = ?",
                Integer.class,
                tenantId,
                logId);
        assertThat(remainingLogs).isEqualTo(1);

        // 物理删除或跨租户移动仍被引用的订阅必须被 RESTRICT 复合外键拒绝
        String deleteSub = "delete from batch.webhook_subscription where tenant_id = ? and id = ?";
        String moveSub = "update batch.webhook_subscription set tenant_id = ? where tenant_id = ? and id = ?";
        assertThatThrownBy(() -> jdbcTemplate.update(deleteSub, tenantId, subscriptionId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining(FK_NAME);
        assertThatThrownBy(
                        () -> jdbcTemplate.update(moveSub, "wh-moved-" + UUID.randomUUID(), tenantId, subscriptionId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining(FK_NAME);
    }

    @Test
    @DisplayName("双事务并发：父订阅删除提交后，阻塞中的子投递日志写入按外键约束 23503 拒绝")
    void shouldRejectConcurrentDeliveryInsert_whenParentSubscriptionDeletesFirst() throws Exception {
        String tenantId = "wh-race-" + UUID.randomUUID();
        long subscriptionId = insertSubscription(tenantId);

        CountDownLatch parentDeletedUncommitted = new CountDownLatch(1);
        CountDownLatch childStarted = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> parentDelete = pool.submit(() -> {
                try (Connection conn = dataSource.getConnection();
                        PreparedStatement ps = conn.prepareStatement(
                                "delete from batch.webhook_subscription where tenant_id = ? and id = ?")) {
                    conn.setAutoCommit(false);
                    ps.setString(1, tenantId);
                    ps.setLong(2, subscriptionId);
                    assertThat(ps.executeUpdate()).isEqualTo(1);
                    parentDeletedUncommitted.countDown();
                    assertThat(childStarted.await(5, TimeUnit.SECONDS)).isTrue();
                    // 给子事务短暂时间进入 FK 行锁等待，随后提交父删除
                    Thread.sleep(150);
                    conn.commit();
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            });

            Future<SQLException> childInsert = pool.submit(() -> {
                assertThat(parentDeletedUncommitted.await(5, TimeUnit.SECONDS)).isTrue();
                try (Connection conn = dataSource.getConnection();
                        PreparedStatement ps = conn.prepareStatement("insert into batch.webhook_delivery_log "
                                + "(tenant_id, subscription_id, event_type, payload_json, delivery_status) "
                                + "values (?, ?, 'JOB_FAILED', '{}'::jsonb, 'PENDING')")) {
                    conn.setAutoCommit(false);
                    ps.setString(1, tenantId);
                    ps.setLong(2, subscriptionId);
                    childStarted.countDown();
                    ps.executeUpdate();
                    conn.commit();
                    return null;
                } catch (SQLException ex) {
                    return ex;
                }
            });

            parentDelete.get(10, TimeUnit.SECONDS);
            SQLException childError = childInsert.get(10, TimeUnit.SECONDS);
            assertThat((Throwable) childError).isNotNull();
            assertThat(childError.getSQLState()).isEqualTo("23503");
            assertThat(childError.getMessage()).contains(FK_NAME);
        }
    }

    private long insertSubscription(String tenantId) {
        String insertWebhookSubscriptionSql = """
                insert into batch.webhook_subscription
                    (tenant_id, name, callback_url, event_types, enabled)
                values (?, ?, 'https://example.invalid/webhook', 'JOB_FAILED', true)
                returning id
                """;
        Long id = jdbcTemplate.queryForObject(
                insertWebhookSubscriptionSql, Long.class, tenantId, "sub-" + UUID.randomUUID());
        return id == null ? 0L : id;
    }

    private long insertDeliveryLog(String tenantId, long subscriptionId) {
        String insertWebhookDeliverySql = """
                insert into batch.webhook_delivery_log
                    (tenant_id, subscription_id, event_type, payload_json, delivery_status)
                values (?, ?, 'JOB_FAILED', '{}'::jsonb, 'PENDING')
                returning id
                """;
        Long id = jdbcTemplate.queryForObject(insertWebhookDeliverySql, Long.class, tenantId, subscriptionId);
        return id == null ? 0L : id;
    }
}
