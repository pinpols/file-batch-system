-- 订阅规则绑定同租户渠道。保留订阅记录，历史已停用或软删除渠道的规则保持停用。
SET LOCAL lock_timeout = '5s';

CREATE INDEX idx_subscription_rule_tenant_channel
    ON batch.subscription_rule (tenant_id, channel_code);

ALTER TABLE batch.subscription_rule
    ADD CONSTRAINT fk_subscription_rule_channel_tenant
        FOREIGN KEY (tenant_id, channel_code)
        REFERENCES batch.notification_channel (tenant_id, channel_code)
        ON DELETE RESTRICT
        NOT VALID;

ALTER TABLE batch.subscription_rule
    VALIDATE CONSTRAINT fk_subscription_rule_channel_tenant;

UPDATE batch.subscription_rule r
   SET enabled = FALSE, updated_at = CURRENT_TIMESTAMP
  FROM batch.notification_channel c
 WHERE c.tenant_id = r.tenant_id AND c.channel_code = r.channel_code
   AND r.enabled AND (NOT c.enabled OR c.is_deleted);

COMMENT ON CONSTRAINT fk_subscription_rule_channel_tenant ON batch.subscription_rule IS
    '订阅规则绑定同租户通知渠道；仍被订阅的渠道不能物理删除。';
