-- V45 用 inline REFERENCES 生成 webhook_delivery_log_subscription_id_fkey，只检查 subscription_id 是否存在。
-- V392 的复合外键已经覆盖存在性、同租户绑定和 ON DELETE RESTRICT。
-- 单列外键的触发器创建更早，缺失订阅、物理删除和并发插入会先报旧约束名，掩盖同租户约束。
-- subscription_id 是全局主键，删掉单列外键不会放宽租户隔离；uq_webhook_subscription_tenant_id_id 仍是复合外键的目标。

ALTER TABLE batch.webhook_delivery_log
    DROP CONSTRAINT webhook_delivery_log_subscription_id_fkey;
