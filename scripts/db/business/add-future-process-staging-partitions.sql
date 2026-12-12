-- 用途：由业务库 owner 侧按日预建 batch.process_staging 分区，并启用/强制 strict RLS（PG-R5）。
-- 用法：psql -X -v ON_ERROR_STOP=1 -d batch_business -v days_ahead=7 \
--         -v writer_role=batch_business_writer -f scripts/db/business/add-future-process-staging-partitions.sql
-- 必须由执行过 rls-phase-a.sql 中 ALTER DEFAULT PRIVILEGES 的同一 owner 角色运行；否则新分区不会自动获得 writer DML。
-- 幂等：已存在且 RLS/FORCE/strict policy 均合规的日分区只做只读校验，不再执行 ALTER/POLICY；
--       仅新建或不合规的分区才修正，避免每日对正在写入的热分区申请 ACCESS EXCLUSIVE 锁。
-- 锁等待：建分区需要父表与 DEFAULT 分区的排他锁，脚本设 lock_timeout（默认 5s，-v lock_timeout=… 可调），
--         遇长事务时快速失败并非零退出，由调度重试，而不是排队阻塞后续读写。
-- 失败：任一目标日创建或授权校验失败时汇总并以非零状态退出，本轮 DO 内已建分区整体回滚；已提交分区不受影响。
-- DEFAULT 冲突：目标日数据已落入 process_staging_default 时 attach 会失败。脚本不自动 DETACH/迁移数据，
--             须按 docs/runbook/pg-table-partitioning.md 保存边界与行数证据后走受控数据库变更。
-- 调度：建议每日执行一次，days_ahead 覆盖最长停机窗口；cron/告警必须检查退出码，失败不得静默。
\set ON_ERROR_STOP on

\if :{?days_ahead}
\else
  \set days_ahead 7
\endif

\if :{?writer_role}
\else
  \set writer_role batch_business_writer
\endif

\if :{?lock_timeout}
\else
  \set lock_timeout 5s
\endif

SELECT set_config('lock_timeout', :'lock_timeout'::text, false);

SELECT set_config('batch.process_staging_days_ahead', :'days_ahead'::text, false);
SELECT set_config('batch.process_staging_writer_role', :'writer_role'::text, false);

DO $$
DECLARE
    days_ahead INT := current_setting('batch.process_staging_days_ahead')::int;
    writer_role_name TEXT := current_setting('batch.process_staging_writer_role');
    parent_oid OID := 'batch.process_staging'::regclass;
    parent_owner NAME;
    day DATE;
    partition_name TEXT;
    from_ts TEXT;
    to_ts TEXT;
    child_oid OID;
    expected_bound TEXT;
    -- 归一化后的 strict 谓词：忽略空白、括号与 text 转换，只接受租户 + generation 同时收窄
    expected_predicate CONSTANT TEXT :=
        'tenant_id=current_setting''app.tenant_id'',trueand'
        || 'staging_generation_id=current_setting''app.process_staging_generation_id'',true';
    is_compliant BOOLEAN;
    created_count INT := 0;
    repaired_count INT := 0;
    unchanged_count INT := 0;
    failed INT := 0;
    failed_list TEXT := '';
    state TEXT;
    message TEXT;
    d INT;
BEGIN
    PERFORM set_config('TimeZone', 'UTC', true);
    IF days_ahead < 0 OR days_ahead > 90 THEN
        RAISE EXCEPTION 'days_ahead 必须在 0..90 之间，实际为 %', days_ahead;
    END IF;

    SELECT pg_get_userbyid(relowner) INTO parent_owner FROM pg_class WHERE oid = parent_oid;
    IF parent_owner <> current_user THEN
        RAISE EXCEPTION
            '必须由 batch.process_staging 的 owner 执行分区维护：current_user=%, owner=%',
            current_user, parent_owner;
    END IF;

    IF to_regrole(writer_role_name) IS NULL THEN
        RAISE EXCEPTION
            'writer 角色 % 不存在；先执行 rls-phase-a.sql，或用 -v writer_role=<实际业务角色> 指定',
            writer_role_name;
    END IF;

    FOR d IN 0..days_ahead LOOP
        day := (now() AT TIME ZONE 'UTC')::date + d;
        partition_name := 'process_staging_p' || to_char(day, 'YYYYMMDD');
        from_ts := day::text || ' 00:00:00+00';
        to_ts := (day + 1)::text || ' 00:00:00+00';
        expected_bound := format('FOR VALUES FROM (%L) TO (%L)', from_ts, to_ts);

        BEGIN
            child_oid := to_regclass(format('batch.%I', partition_name));
            IF child_oid IS NULL THEN
                EXECUTE format(
                    'CREATE TABLE batch.%I PARTITION OF batch.process_staging '
                        || 'FOR VALUES FROM (%L) TO (%L)',
                    partition_name, from_ts, to_ts);
                child_oid := format('batch.%I', partition_name)::regclass;
                is_compliant := false;
                created_count := created_count + 1;
            ELSE
                IF NOT EXISTS (
                        SELECT 1 FROM pg_inherits i
                         WHERE i.inhrelid = child_oid AND i.inhparent = parent_oid) THEN
                    RAISE EXCEPTION
                        '同名表 batch.% 已存在但不是 batch.process_staging 的分区；需人工处置，脚本不自动 ATTACH',
                        partition_name;
                END IF;
                IF NOT EXISTS (
                        SELECT 1 FROM pg_class c
                         WHERE c.oid = child_oid
                           AND (pg_get_expr(c.relpartbound, c.oid) = expected_bound
                                OR pg_get_expr(c.relpartbound, c.oid) LIKE '%MINVALUE%'
                                OR pg_get_expr(c.relpartbound, c.oid) LIKE '%MAXVALUE%')) THEN
                    RAISE EXCEPTION
                        '分区边界不匹配：batch.% 期望 %，实际对象被其他日期范围占用',
                        partition_name, expected_bound;
                END IF;
                -- 已存在分区只读判定是否合规：ENABLE + FORCE RLS、面向 PUBLIC 的 PERMISSIVE ALL strict policy
                -- 归一化后必须只约束租户与 generation，且不存在额外 PERMISSIVE 策略（会与 strict 做 OR 放行）。
                SELECT c.relrowsecurity
                       AND c.relforcerowsecurity
                       AND EXISTS (
                           SELECT 1 FROM pg_policy p
                            WHERE p.polrelid = child_oid
                              AND p.polname = 'tenant_isolation_strict'
                              AND p.polcmd = '*'
                              AND p.polpermissive
                              AND p.polroles = ARRAY[0::oid]
                              AND lower(regexp_replace(
                                      pg_get_expr(p.polqual, p.polrelid),
                                      '[[:space:]()]|::text', '', 'g')) = expected_predicate
                              AND lower(regexp_replace(
                                      pg_get_expr(p.polwithcheck, p.polrelid),
                                      '[[:space:]()]|::text', '', 'g')) = expected_predicate)
                       AND NOT EXISTS (
                           SELECT 1 FROM pg_policy p
                            WHERE p.polrelid = child_oid AND p.polpermissive
                              AND p.polname <> 'tenant_isolation_strict')
                  INTO is_compliant
                  FROM pg_class c
                 WHERE c.oid = child_oid;
                IF is_compliant THEN
                    unchanged_count := unchanged_count + 1;
                ELSE
                    repaired_count := repaired_count + 1;
                END IF;
            END IF;

            IF NOT is_compliant THEN
                -- 额外 PERMISSIVE 策略无法安全自动处置（删错会改变其他访问路径），必须人工确认。
                IF EXISTS (
                        SELECT 1 FROM pg_policy p
                         WHERE p.polrelid = child_oid
                           AND p.polpermissive
                           AND p.polname NOT IN ('tenant_isolation_strict', 'tenant_isolation_transition')) THEN
                    RAISE EXCEPTION
                        '日分区 batch.% 存在额外 PERMISSIVE 策略；需人工确认后删除，脚本不自动放行',
                        partition_name;
                END IF;
                EXECUTE format('ALTER TABLE batch.%I ENABLE ROW LEVEL SECURITY', partition_name);
                EXECUTE format('ALTER TABLE batch.%I FORCE ROW LEVEL SECURITY', partition_name);
                EXECUTE format(
                    'DROP POLICY IF EXISTS tenant_isolation_transition ON batch.%I', partition_name);
                EXECUTE format(
                    'DROP POLICY IF EXISTS tenant_isolation_strict ON batch.%I', partition_name);
                EXECUTE format(
                    'CREATE POLICY tenant_isolation_strict ON batch.%I AS PERMISSIVE FOR ALL TO PUBLIC '
                        || 'USING (tenant_id = current_setting(''app.tenant_id'', true) '
                        || 'AND staging_generation_id::text = current_setting(''app.process_staging_generation_id'', true)) '
                        || 'WITH CHECK (tenant_id = current_setting(''app.tenant_id'', true) '
                        || 'AND staging_generation_id::text = current_setting(''app.process_staging_generation_id'', true))',
                    partition_name);
            END IF;

            IF NOT has_table_privilege(writer_role_name, child_oid, 'INSERT')
                    OR NOT has_table_privilege(writer_role_name, child_oid, 'SELECT')
                    OR NOT has_table_privilege(writer_role_name, child_oid, 'UPDATE')
                    OR NOT has_table_privilege(writer_role_name, child_oid, 'DELETE') THEN
                RAISE EXCEPTION
                    '新分区 batch.% 未自动获得角色 % 的 DML；确认脚本由执行过 ALTER DEFAULT PRIVILEGES 的同一 owner 运行',
                    partition_name, writer_role_name;
            END IF;
        EXCEPTION WHEN OTHERS THEN
            GET STACKED DIAGNOSTICS state = RETURNED_SQLSTATE, message = MESSAGE_TEXT;
            failed := failed + 1;
            IF state = '55P03' THEN
                failed_list := failed_list || format(
                    E'\n  - %s [%s~%s): 锁等待超时（lock_timeout），存在长事务持有 process_staging 或 DEFAULT 分区锁；稍后重试，必要时排查 pg_locks',
                    partition_name, from_ts, to_ts);
            ELSIF state = '23514' OR position('default partition' IN message) > 0 THEN
                failed_list := failed_list || format(
                    E'\n  - %s [%s~%s): DEFAULT 分区冲突（%s）；先按 docs/runbook/pg-table-partitioning.md 处置 DEFAULT 中该范围的行，脚本不自动迁移',
                    partition_name, from_ts, to_ts, message);
            ELSE
                failed_list := failed_list || format(
                    E'\n  - %s [%s~%s): [%s] %s',
                    partition_name, from_ts, to_ts, state, message);
            END IF;
        END;
    END LOOP;

    IF failed > 0 THEN
        RAISE EXCEPTION 'process_staging 分区维护失败 % 个：%', failed, failed_list;
    END IF;

    RAISE NOTICE 'process_staging 分区维护完成：created=%, repaired=%, unchanged=%',
        created_count, repaired_count, unchanged_count;
END $$;

\echo '=== batch.process_staging 最近分区 ==='
SELECT child.relname AS partition,
       pg_get_expr(child.relpartbound, child.oid) AS bound,
       child.relrowsecurity AS rls,
       child.relforcerowsecurity AS force_rls
  FROM pg_inherits inheritance
  JOIN pg_class parent ON parent.oid = inheritance.inhparent
  JOIN pg_class child ON child.oid = inheritance.inhrelid
 WHERE parent.oid = 'batch.process_staging'::regclass
 ORDER BY child.relname DESC
 LIMIT 15;
