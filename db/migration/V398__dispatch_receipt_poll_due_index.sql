-- flyway:executeInTransaction=false
-- 回执领取只扫 SENT/PENDING 的行，按下次可查时间与投递时间排序。
-- 首列显式 NULLS FIRST 与领取查询的 ORDER BY 表达式一致（历史/混跑行 due_at 为空时立即可查）。
-- CONCURRENTLY 避免在 dispatch 热表上阻塞写入；squawk/迁移安全要求单独事务执行。
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_file_dispatch_record_receipt_poll_due
    ON batch.file_dispatch_record (
        receipt_poll_due_at ASC NULLS FIRST, dispatched_at ASC, tenant_id, file_id, channel_code)
    WHERE dispatch_status = 'SENT' AND receipt_status = 'PENDING';
