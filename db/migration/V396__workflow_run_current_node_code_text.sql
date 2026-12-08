-- =========================================================
-- V396：将 workflow_run.current_node_code 从 VARCHAR(128) 扩为 TEXT。
--
-- 依据: docs/plans/distributed-batch-remediation-2026-12-08.md §1 (BF-20261208-03)
--
-- 背景:
--   启动根运行时把全部首节点编码按逗号拼接写入 current_node_code。
--   宽 DAG 的拼接长度会超过 VARCHAR(128), 触发 value too long 使根启动整体失败。
--   单个节点编码仍受 workflow_node.node_code VARCHAR(128) 约束, 这里只放宽汇总列,
--   运行快照、活动节点顺序和 TaskOutcomeStatePolicy 的逗号拆分语义均不变。
--   PG 中 VARCHAR(n) -> TEXT 是二进制兼容的类型放宽, 不重写表、不丢数据。
--   归档镜像 archive.workflow_run_archive 由 V71 的 LIKE 复制结构, 必须同步放宽,
--   否则冷归档写入长编码时再次失败。
--
-- 影响:
--   纯放宽结构。Console 对 current_node_code 的精确匹配查询不受影响;
--   应用回退时保留 TEXT 结构, 避免压缩已有长值。
-- =========================================================

ALTER TABLE batch.workflow_run
    ALTER COLUMN current_node_code TYPE TEXT;

ALTER TABLE archive.workflow_run_archive
    ALTER COLUMN current_node_code TYPE TEXT;

COMMENT ON COLUMN batch.workflow_run.current_node_code IS
    '当前推进或等待的节点编码；首派发时为全部首节点编码的逗号拼接，长度不受单个节点编码宽度限制。';
