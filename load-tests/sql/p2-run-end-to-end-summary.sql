-- 根请求端到端统计：Workflow 入口按根请求关联 workflow_run，子 JOB 与直接 Job 入口分行计数。
-- 必需 psql 变量：run_id、tenant_id、biz_date、biz_date_cardinality；可选 deadline（截止时刻，ISO 时间，未配置时传空串）。
-- 新增口径：accepted 必须等于 not_admitted + rejected + non_terminal + success + failed；FORWARD_FAILED 视为可恢复等待；success_rate 为全量完成率；
-- window_success_rate 为截止时刻前完成率（未配置 deadline 时 window_success/window_success_rate 为 NULL，window_status=NOT_EVALUATED）；
-- completed_sample_coverage 为有完成时间样本占已受理请求的比例；oldest_pending_seconds 为未终态请求的最老等待秒数。
-- 只统计请求 ID 以 run_id 开头的根请求；派发 JOB 节点生成的 child-* 请求由 parent_workflow_run_id 单独汇总。
-- sample_status 非 ok 表示该行不能用于容量结论：根请求存在但没有匹配到 workflow_run，或没有任何完成样本。
WITH root_requests AS (
  SELECT
    request.id,
    request.tenant_id,
    request.created_at AS requested_at,
    request.workflow_definition_id,
    request.request_status
  FROM batch.trigger_request request
  WHERE request.request_id LIKE :'run_id' || '%'
    AND request.tenant_id = :'tenant_id'
    AND request.biz_date >= :'biz_date'::date
    AND request.biz_date < :'biz_date'::date + :'biz_date_cardinality'::integer
), workflow_roots AS (
  SELECT
    root.id,
    root.requested_at,
    workflow.created_at AS admitted_at,
    workflow.finished_at,
    CASE
      WHEN workflow.id IS NULL
        AND root.request_status IN ('REJECTED', 'GIVE_UP', 'DUPLICATE') THEN 'rejected'
      WHEN workflow.id IS NULL AND root.request_status = 'FORWARD_FAILED' THEN 'non_terminal'
      WHEN workflow.id IS NULL THEN 'not_admitted'
      WHEN workflow.run_status IN ('SUCCESS', 'SUCCESS_DRY_RUN') THEN 'success'
      WHEN workflow.run_status IN ('FAILED', 'FAILED_DRY_RUN', 'TERMINATED') THEN 'failed'
      ELSE 'non_terminal'
    END AS outcome
  FROM root_requests root
  LEFT JOIN batch.workflow_run workflow
    ON workflow.trigger_request_id = root.id
   AND workflow.tenant_id = root.tenant_id
  WHERE root.workflow_definition_id IS NOT NULL
), workflow_run_ids AS (
  SELECT workflow.id
  FROM root_requests root
  JOIN batch.workflow_run workflow
    ON workflow.trigger_request_id = root.id
   AND workflow.tenant_id = root.tenant_id
), child_jobs AS (
  SELECT
    'child_job' AS entry,
    request.id AS source_id,
    request.created_at AS requested_at,
    instance.created_at AS admitted_at,
    instance.finished_at,
    CASE
      WHEN instance.id IS NULL
        AND request.request_status IN ('REJECTED', 'GIVE_UP', 'DUPLICATE') THEN 'rejected'
      WHEN instance.id IS NULL AND request.request_status = 'FORWARD_FAILED' THEN 'non_terminal'
      WHEN instance.id IS NULL THEN 'not_admitted'
      WHEN instance.instance_status IN ('SUCCESS', 'SUCCESS_DRY_RUN') THEN 'success'
      WHEN instance.instance_status IN
        ('FAILED', 'FAILED_DRY_RUN', 'PARTIAL_FAILED', 'CANCELLED', 'TERMINATED', 'REJECTED')
        THEN 'failed'
      ELSE 'non_terminal'
    END AS outcome
  FROM batch.trigger_request request
  LEFT JOIN batch.job_instance instance
    ON instance.trigger_request_id = request.id
   AND instance.tenant_id = request.tenant_id
  WHERE request.parent_workflow_run_id IN (SELECT id FROM workflow_run_ids)
), direct_job_roots AS (
  SELECT
    'direct_job_root' AS entry,
    root.id AS source_id,
    root.requested_at,
    instance.created_at AS admitted_at,
    instance.finished_at,
    CASE
      WHEN instance.id IS NULL
        AND root.request_status IN ('REJECTED', 'GIVE_UP', 'DUPLICATE') THEN 'rejected'
      WHEN instance.id IS NULL AND root.request_status = 'FORWARD_FAILED' THEN 'non_terminal'
      WHEN instance.id IS NULL THEN 'not_admitted'
      WHEN instance.instance_status IN ('SUCCESS', 'SUCCESS_DRY_RUN') THEN 'success'
      WHEN instance.instance_status IN
        ('FAILED', 'FAILED_DRY_RUN', 'PARTIAL_FAILED', 'CANCELLED', 'TERMINATED', 'REJECTED')
        THEN 'failed'
      ELSE 'non_terminal'
    END AS outcome
  FROM root_requests root
  LEFT JOIN batch.job_instance instance
    ON instance.trigger_request_id = root.id
   AND instance.tenant_id = root.tenant_id
  WHERE root.workflow_definition_id IS NULL
    AND NOT EXISTS (
      SELECT 1
      FROM batch.workflow_run workflow
      WHERE workflow.trigger_request_id = root.id
        AND workflow.tenant_id = root.tenant_id
    )
), scoped AS (
  SELECT
    'workflow_root' AS entry,
    root.id AS source_id,
    root.requested_at,
    root.admitted_at,
    root.finished_at,
    root.outcome
  FROM workflow_roots root
  UNION ALL
  SELECT entry, source_id, requested_at, admitted_at, finished_at, outcome
  FROM child_jobs
  UNION ALL
  SELECT entry, source_id, requested_at, admitted_at, finished_at, outcome
  FROM direct_job_roots
)
SELECT
  entry,
  count(*) AS requests,
  count(DISTINCT source_id) AS distinct_requests,
  count(admitted_at) AS samples,
  count(*) FILTER (WHERE outcome = 'success') AS success,
  count(*) FILTER (WHERE outcome = 'failed') AS failed,
  count(*) FILTER (WHERE outcome = 'non_terminal') AS non_terminal,
  round(avg(extract(epoch FROM (admitted_at - requested_at)))::numeric, 3)
    AS avg_queue_seconds,
  round(percentile_cont(0.95) WITHIN GROUP (
    ORDER BY extract(epoch FROM (admitted_at - requested_at)))::numeric, 3)
    AS p95_queue_seconds,
  round(avg(extract(epoch FROM (finished_at - requested_at)))
    FILTER (WHERE finished_at IS NOT NULL)::numeric, 3)
    AS avg_end_to_end_seconds,
  round(percentile_cont(0.95) WITHIN GROUP (
    ORDER BY extract(epoch FROM (finished_at - requested_at)))
    FILTER (WHERE finished_at IS NOT NULL)::numeric, 3)
    AS p95_end_to_end_seconds,
  round(extract(epoch FROM (
    max(finished_at) FILTER (WHERE finished_at IS NOT NULL)
    - min(requested_at) FILTER (WHERE finished_at IS NOT NULL)))::numeric, 3)
    AS completion_window_seconds,
  round((count(finished_at) / nullif(extract(epoch FROM (
    max(finished_at) FILTER (WHERE finished_at IS NOT NULL)
    - min(requested_at) FILTER (WHERE finished_at IS NOT NULL))), 0))::numeric, 3)
    AS completed_per_second,
  count(*) FILTER (WHERE outcome = 'not_admitted') AS not_admitted,
  count(*) FILTER (WHERE outcome = 'rejected') AS rejected,
  round(count(*) FILTER (WHERE outcome = 'success')::numeric / nullif(count(*), 0), 4)
    AS success_rate,
  round(max(extract(epoch FROM (now() - requested_at)))
    FILTER (WHERE outcome IN ('not_admitted', 'non_terminal'))::numeric, 3)
    AS oldest_pending_seconds,
  round(count(finished_at)::numeric / nullif(count(*), 0), 4)
    AS completed_sample_coverage,
  CASE
    WHEN NULLIF(:'deadline', '') IS NULL THEN NULL
    ELSE count(*) FILTER (WHERE outcome = 'success'
      AND finished_at <= NULLIF(:'deadline', '')::timestamptz)
  END AS window_success,
  CASE
    WHEN NULLIF(:'deadline', '') IS NULL THEN NULL
    WHEN count(*) = 0 THEN NULL
    ELSE round(count(*) FILTER (WHERE outcome = 'success'
      AND finished_at <= NULLIF(:'deadline', '')::timestamptz)::numeric
      / nullif(count(*), 0), 4)
  END AS window_success_rate,
  CASE
    WHEN count(*) = 0 THEN 'EMPTY'
    WHEN count(admitted_at) = 0 THEN 'INVALID: no matched entry'
    WHEN count(finished_at) = 0 THEN 'INVALID: no completed sample'
    ELSE 'ok'
  END AS sample_status,
  CASE
    WHEN NULLIF(:'deadline', '') IS NULL THEN 'NOT_EVALUATED'
    WHEN count(*) = 0 THEN 'NO_SAMPLE'
    ELSE 'ok'
  END AS window_status,
  CASE
    WHEN count(*) = 0 THEN 'EMPTY'
    -- 同一请求因多个子实例/运行产生重复行时，分母与独立请求集合不一致，不能判为已对账。
    WHEN count(*) <> count(DISTINCT source_id) THEN 'MISMATCH: duplicate request rows'
    WHEN count(*) = count(*) FILTER (
      WHERE outcome IN ('not_admitted', 'rejected', 'non_terminal', 'success', 'failed'))
      THEN 'RECONCILED'
    ELSE 'MISMATCH'
  END AS request_reconciliation
FROM scoped
GROUP BY entry
ORDER BY CASE entry
  WHEN 'workflow_root' THEN 1
  WHEN 'child_job' THEN 2
  ELSE 3
END;
