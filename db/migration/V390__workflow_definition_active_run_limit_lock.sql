-- Workflow 活跃运行上限（ADR-050）并发边界：
-- Orchestrator 运行角色对 batch.workflow_definition 无 UPDATE 权限，PostgreSQL 行锁
-- （SELECT ... FOR SHARE）要求对目标表至少一列具备 UPDATE 权限。
-- 本函数仅按 (tenant_id, id) 获取该定义行的 FOR SHARE 锁并返回当前 max_active_runs_per_biz_date，
-- 不开放任何写权限；撤销 PUBLIC EXECUTE，仅经最小权限脚本授予 Orchestrator 运行角色。

CREATE OR REPLACE FUNCTION batch.lock_workflow_active_run_limit(
    p_tenant_id VARCHAR,
    p_definition_id BIGINT
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, batch
AS $$
DECLARE
    v_limit INTEGER;
BEGIN
    SELECT d.max_active_runs_per_biz_date
      INTO v_limit
      FROM batch.workflow_definition d
     WHERE d.tenant_id = p_tenant_id
       AND d.id = p_definition_id
       FOR SHARE;
    RETURN v_limit;
END;
$$;

REVOKE ALL ON FUNCTION batch.lock_workflow_active_run_limit(VARCHAR, BIGINT) FROM PUBLIC;

COMMENT ON FUNCTION batch.lock_workflow_active_run_limit(VARCHAR, BIGINT) IS
    '按 (tenant_id, definition_id) 对 workflow_definition 加 FOR SHARE 行锁并返回 max_active_runs_per_biz_date；用于 Orchestrator 占槽与 Console 降额串行化。';
