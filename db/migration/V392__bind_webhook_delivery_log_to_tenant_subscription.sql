-- Webhook 投递日志引用同租户订阅。保留软删除与日志留存，不做级联删除。

CREATE UNIQUE INDEX uq_webhook_subscription_tenant_id_id
    ON batch.webhook_subscription (tenant_id, id);

ALTER TABLE batch.webhook_delivery_log
    DROP CONSTRAINT webhook_delivery_log_subscription_id_fkey,
    ADD CONSTRAINT fk_webhook_delivery_log_subscription_tenant
        FOREIGN KEY (tenant_id, subscription_id)
        REFERENCES batch.webhook_subscription (tenant_id, id)
        ON DELETE RESTRICT
        NOT VALID;

ALTER TABLE batch.webhook_delivery_log
    VALIDATE CONSTRAINT fk_webhook_delivery_log_subscription_tenant;

COMMENT ON CONSTRAINT fk_webhook_delivery_log_subscription_tenant ON batch.webhook_delivery_log IS
    'Webhook 投递日志绑定同租户订阅；保留软删除与历史日志，禁止跨租户关联或物理删除仍被引用的订阅。';
