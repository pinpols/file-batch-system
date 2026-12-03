-- 为租户表增加共享 Worker 池回退开关，默认允许回退（true）。
-- 生效需同时满足平台级 batch.resource-scheduler.shared-tenant-fallback 非空且本列为 true。

ALTER TABLE batch.tenant
    ADD COLUMN IF NOT EXISTS allow_shared_worker_fallback BOOLEAN NOT NULL DEFAULT TRUE;

COMMENT ON COLUMN batch.tenant.allow_shared_worker_fallback IS
    '是否允许本租户在无专属 ONLINE Worker 时回退到平台共享 Worker 池；需平台已配置 shared-tenant-fallback 才生效';
