-- =========================================================
-- V397：Dispatch 回执轮询改为「按下次可查时间领取 + 租约」，避免慢渠道长期占满整个批次。
--
-- 依据: docs/plans/distributed-batch-remediation-2026-12-08.md §2 (BF-20261208-01)
--
-- 背景:
--   原轮询按 dispatched_at 取最早一批，未确认记录保持原排序并可长期占住整批；
--   一个慢渠道就能让其他租户的回执永远读不到。
--
-- 结构:
--   receipt_poll_due_at       下次可查询时间；NULL 视为立即可查（兼容历史待查行）。
--   receipt_poll_attempt      已发起的查询次数，用于有上限的指数退避。
--   receipt_poll_claim_token  本轮领取标识；迟到回执按该标识做 CAS，旧领取不能回写。
--   receipt_poll_claim_until  领取到期时间；进程退出后到期即可被其他副本重新领取。
--
-- 影响:
--   只新增可空列与部分索引，旧版本应用仍按原查询工作；新列由新版本写入。
--   归档镜像同步增列，满足启动期 archive schema 漂移检查；冷归档读取路径不受影响。
-- =========================================================

ALTER TABLE batch.file_dispatch_record
    ADD COLUMN IF NOT EXISTS receipt_poll_due_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS receipt_poll_attempt INTEGER DEFAULT 0,
    ADD COLUMN IF NOT EXISTS receipt_poll_claim_token VARCHAR(64),
    ADD COLUMN IF NOT EXISTS receipt_poll_claim_until TIMESTAMPTZ;

COMMENT ON COLUMN batch.file_dispatch_record.receipt_poll_due_at IS
    '回执下次可查询时间；NULL 表示立即可查（历史待查行兼容）';
COMMENT ON COLUMN batch.file_dispatch_record.receipt_poll_attempt IS
    '回执查询累计次数，用于有上限的指数退避';
COMMENT ON COLUMN batch.file_dispatch_record.receipt_poll_claim_token IS
    '回执查询领取标识；迟到回执按该标识做 CAS，旧领取不能回写';
COMMENT ON COLUMN batch.file_dispatch_record.receipt_poll_claim_until IS
    '回执查询领取到期时间；进程退出后到期即可被其他副本重新领取';

-- 历史待查行不在此迁移回填：迁移持有 ACCESS EXCLUSIVE 锁期间更新热表会阻塞该表读写。
-- 领取查询已支持 receipt_poll_due_at IS NULL（视为立即可查），历史行首次领取/改期时会写入实际时间。
-- 若后续需要显式回填，应作为独立的非事务脚本或分批任务执行，不放进结构迁移。

-- 归档镜像由 V71 的 LIKE 复制结构，必须同步增列，否则启动期 archive schema 漂移检查会拒绝启动。
ALTER TABLE archive.file_dispatch_record_archive
    ADD COLUMN IF NOT EXISTS receipt_poll_due_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS receipt_poll_attempt INTEGER DEFAULT 0,
    ADD COLUMN IF NOT EXISTS receipt_poll_claim_token VARCHAR(64),
    ADD COLUMN IF NOT EXISTS receipt_poll_claim_until TIMESTAMPTZ;
