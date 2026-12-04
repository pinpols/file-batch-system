-- 用途：核验并清理本机演示租户中精确租户清理 API 未覆盖的基础配置及 Atomic 产物。
-- 用法：仅由 scripts/local/console-demo.py 的 clean 调用，要求已匹配租户数值 ID 和创建者。
-- DANGER：仅限本地 dev-console-demo(-后缀) 演示租户，默认 ROLLBACK 预检，仅在显式 :apply=true 时按租户归属与已登记 fileIds 删除；禁止用于生产环境。
BEGIN;
SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '15s';

SELECT :'tenant' ~ '^dev-console-demo(-[a-z0-9]{1,16})?$' AS demo_tenant
\gset
\if :demo_tenant
\else
    \echo 拒绝非演示租户
    \quit
\endif

\if :after_api
    SELECT NOT EXISTS (SELECT 1 FROM batch.tenant WHERE tenant_id = :'tenant') AS tenant_removed
    \gset
    \if :tenant_removed
        DELETE FROM batch.file_audit_log WHERE tenant_id = :'tenant';
        DELETE FROM batch.file_record
        WHERE tenant_id = :'tenant'
          AND NULLIF(:'recorded_file_ids', '') IS NOT NULL
          AND id = ANY(string_to_array(:'recorded_file_ids', ',')::bigint[]);
        DELETE FROM batch.tenant_configuration_revision WHERE tenant_id = :'tenant';
        DELETE FROM batch.alert_event WHERE tenant_id = :'tenant';
        DELETE FROM batch.dead_letter_task WHERE tenant_id = :'tenant';
        COMMIT;
        \echo {}
    \else
        \echo 租户仍存在，停止清理配置修订残留
    \endif
    \quit
\endif

SELECT EXISTS (
    SELECT 1 FROM batch.tenant
    WHERE tenant_id = :'tenant' AND id = :'tenant_pk'::bigint AND created_by = :'operator'
) AS owned,
NOT EXISTS (
    SELECT 1 FROM batch.file_record
    WHERE tenant_id = :'tenant'
      AND (
          NULLIF(:'recorded_file_ids', '') IS NULL
          OR NOT (id = ANY(string_to_array(:'recorded_file_ids', ',')::bigint[]))
      )
)
AND NOT EXISTS (
    SELECT 1 FROM batch.trigger_request WHERE tenant_id = :'tenant'
    AND request_status IN ('PENDING', 'PROCESSING', 'ACCEPTED', 'WAITING', 'FORWARD_FAILED')
)
AND NOT EXISTS (
    SELECT 1 FROM batch.job_instance WHERE tenant_id = :'tenant'
    AND instance_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING', 'PAUSED')
) AS idle
\gset

\if :owned
\else
    \echo 租户归属与本机数据库不一致
    \quit
\endif
\if :idle
\else
    \echo 存在未登记文件记录、待处理请求或活跃作业
    \quit
\endif

-- 保留审计和历史用量。只清理自动演示创建的配置与执行记录。
SELECT json_build_object(
    'assetPartitions', (SELECT count(*) FROM batch.asset_partition WHERE tenant_id = :'tenant'),
    'resultVersions', (SELECT count(*) FROM batch.result_version WHERE tenant_id = :'tenant'),
    'calendars', (SELECT count(*) FROM batch.business_calendar WHERE tenant_id = :'tenant'),
    'queues', (SELECT count(*) FROM batch.resource_queue WHERE tenant_id = :'tenant'),
    'windows', (SELECT count(*) FROM batch.batch_window WHERE tenant_id = :'tenant'),
    'fileRecords', (SELECT count(*) FROM batch.file_record WHERE tenant_id = :'tenant'),
    'pipelineProgress', (SELECT count(*) FROM batch.pipeline_progress WHERE tenant_id = :'tenant'),
    'notificationChannels', (SELECT count(*) FROM batch.notification_channel WHERE tenant_id = :'tenant'),
    'subscriptionRules', (SELECT count(*) FROM batch.subscription_rule WHERE tenant_id = :'tenant'),
    'notificationDeliveryLogs', (SELECT count(*) FROM batch.notification_delivery_log WHERE tenant_id = :'tenant'),
    'jobMonitoringPolicies', (SELECT count(*) FROM batch.job_monitoring_policy WHERE tenant_id = :'tenant'),
    'resourceTags', (SELECT count(*) FROM batch.resource_tag WHERE tenant_id = :'tenant'),
    'systemParameters', (SELECT count(*) FROM batch.system_parameter WHERE tenant_id = :'tenant')
) AS scoped_counts
\gset
\echo :scoped_counts

\if :apply
    DELETE FROM batch.pipeline_progress WHERE tenant_id = :'tenant';
    DELETE FROM batch.notification_delivery_log WHERE tenant_id = :'tenant';
    DELETE FROM batch.subscription_rule WHERE tenant_id = :'tenant';
    DELETE FROM batch.notification_channel WHERE tenant_id = :'tenant';
    DELETE FROM batch.job_monitoring_policy WHERE tenant_id = :'tenant';
    DELETE FROM batch.resource_tag WHERE tenant_id = :'tenant';
    DELETE FROM batch.system_parameter WHERE tenant_id = :'tenant';
    DELETE FROM batch.asset_partition WHERE tenant_id = :'tenant';
    DELETE FROM batch.result_version WHERE tenant_id = :'tenant';
    DELETE FROM batch.data_asset WHERE tenant_id = :'tenant';
    DELETE FROM batch.calendar_dependency WHERE tenant_id = :'tenant';
    DELETE FROM batch.calendar_holiday WHERE tenant_id = :'tenant';
    DELETE FROM batch.batch_day_catchup_control WHERE tenant_id = :'tenant';
    DELETE FROM batch.batch_day_open_cursor WHERE tenant_id = :'tenant';
    DELETE FROM batch.batch_day_instance WHERE tenant_id = :'tenant';
    DELETE FROM batch.business_calendar WHERE tenant_id = :'tenant';
    DELETE FROM batch.batch_window WHERE tenant_id = :'tenant';
    DELETE FROM batch.resource_queue WHERE tenant_id = :'tenant';
    DELETE FROM batch.job_instance_dedup_key WHERE tenant_id = :'tenant';
    DELETE FROM batch.workflow_definition_version WHERE tenant_id = :'tenant';
    COMMIT;
\else
    ROLLBACK;
\endif
