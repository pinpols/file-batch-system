-- 用途：以业务库实际运行账号只读复核 PG-R5 受限角色前提：父表属主、schema 权限、DML、RLS 与日分区覆盖。
-- 用法：psql -X -v ON_ERROR_STOP=1 -U <业务运行账号> -d batch_business -v days_ahead=7 \
--         -f scripts/db/business/check-process-staging-partition-privileges.sql
-- 只读：不创建、修改或删除任何对象；任一前提不满足时汇总并以非零状态退出。
-- 前提：目标日分区应由 owner 侧 add-future-process-staging-partitions.sql 预建并启用 strict RLS。
-- 边界：仅验证权限与分区结构，不读取 process_staging 业务行，不替代目标环境的连接、凭据和调度验证。
\set ON_ERROR_STOP on

\if :{?days_ahead}
\else
  \set days_ahead 7
\endif

SELECT set_config('batch.process_staging_check_days_ahead', :'days_ahead'::text, false);

SELECT current_user AS checked_role,
       current_database() AS checked_database,
       current_setting('server_version') AS server_version;

DO $$
DECLARE
    days_ahead INT := current_setting('batch.process_staging_check_days_ahead')::int;
    parent_oid OID := to_regclass('batch.process_staging');
    default_oid OID := to_regclass('batch.process_staging_default');
    parent_owner NAME;
    parent_kind "char";
    is_super BOOLEAN;
    bypass_rls BOOLEAN;
    day DATE;
    partition_name TEXT;
    child_oid OID;
    expected_bound TEXT;
    -- 归一化后的 strict 谓词：忽略空白、括号与 text 转换，只接受租户 + generation 同时收窄
    expected_predicate CONSTANT TEXT :=
        'tenant_id=current_setting''app.tenant_id'',trueand'
        || 'staging_generation_id=current_setting''app.process_staging_generation_id'',true';
    failures TEXT[] := ARRAY[]::TEXT[];
    d INT;
BEGIN
    PERFORM set_config('TimeZone', 'UTC', true);
    IF days_ahead < 0 OR days_ahead > 90 THEN
        RAISE EXCEPTION 'days_ahead 必须在 0..90 之间，实际为 %', days_ahead;
    END IF;

    IF parent_oid IS NULL THEN
        RAISE EXCEPTION 'batch.process_staging 不存在；先执行 create_biz_tables.sql';
    END IF;

    SELECT pg_get_userbyid(relowner), relkind INTO parent_owner, parent_kind
      FROM pg_class WHERE oid = parent_oid;

    IF parent_kind <> 'p' THEN
        failures := array_append(failures, format('batch.process_staging 不是分区表（relkind=%s）', parent_kind));
    END IF;

    SELECT rolsuper, rolbypassrls INTO is_super, bypass_rls
      FROM pg_roles WHERE rolname = current_user;
    IF is_super THEN
        failures := array_append(failures, '运行角色是超级用户，不是受限业务角色');
    END IF;
    IF bypass_rls THEN
        failures := array_append(failures, '运行角色带 BYPASSRLS，不满足受限业务角色前提');
    END IF;

    IF current_user = parent_owner THEN
        failures := array_append(failures, format('运行角色 %s 是父表属主，可绕过 RLS 并持有 DDL', current_user));
    ELSIF pg_has_role(current_user, parent_owner, 'MEMBER') THEN
        failures := array_append(failures, format('运行角色 %s 是父表属主 %s 的成员', current_user, parent_owner));
    END IF;

    IF NOT has_schema_privilege(current_user, 'batch', 'USAGE') THEN
        failures := array_append(failures, '运行角色缺少 batch schema USAGE');
    END IF;
    IF has_schema_privilege(current_user, 'batch', 'CREATE') THEN
        failures := array_append(failures, '运行角色仍持有 batch schema CREATE，应只由 owner 执行分区 DDL');
    END IF;

    IF NOT has_table_privilege(current_user, parent_oid, 'INSERT')
            OR NOT has_table_privilege(current_user, parent_oid, 'SELECT')
            OR NOT has_table_privilege(current_user, parent_oid, 'UPDATE')
            OR NOT has_table_privilege(current_user, parent_oid, 'DELETE') THEN
        failures := array_append(failures, '运行角色缺少父表 INSERT/SELECT/UPDATE/DELETE');
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_class
         WHERE oid = parent_oid AND relrowsecurity AND relforcerowsecurity) THEN
        failures := array_append(failures, '父表未同时 ENABLE/FORCE ROW LEVEL SECURITY');
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_policy p
         WHERE p.polrelid = parent_oid
           AND p.polname = 'tenant_isolation_strict'
           AND p.polcmd = '*'
           AND p.polpermissive
           AND p.polroles = ARRAY[0::oid]
           AND lower(regexp_replace(pg_get_expr(p.polqual, p.polrelid),
                   '[[:space:]()]|::text', '', 'g')) = expected_predicate
           AND lower(regexp_replace(pg_get_expr(p.polwithcheck, p.polrelid),
                   '[[:space:]()]|::text', '', 'g')) = expected_predicate) THEN
        failures := array_append(failures, '父表 tenant_isolation_strict 缺失或未按租户与 generation 收窄');
    END IF;
    IF EXISTS (
        SELECT 1 FROM pg_policy p
         WHERE p.polrelid = parent_oid
           AND p.polpermissive
           AND p.polname <> 'tenant_isolation_strict') THEN
        failures := array_append(failures, '父表存在额外 PERMISSIVE 策略，会与 strict 做 OR 放行');
    END IF;

    IF default_oid IS NULL THEN
        failures := array_append(failures, 'batch.process_staging_default 不存在');
    ELSE
        IF NOT EXISTS (
            SELECT 1 FROM pg_class
             WHERE oid = default_oid AND relrowsecurity AND relforcerowsecurity) THEN
            failures := array_append(failures, 'DEFAULT 分区未同时 ENABLE/FORCE ROW LEVEL SECURITY');
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_policy p
             WHERE p.polrelid = default_oid
               AND p.polname = 'tenant_isolation_strict'
               AND p.polcmd = '*'
               AND p.polpermissive
               AND p.polroles = ARRAY[0::oid]
               AND lower(regexp_replace(pg_get_expr(p.polqual, p.polrelid),
                       '[[:space:]()]|::text', '', 'g')) = expected_predicate
               AND lower(regexp_replace(pg_get_expr(p.polwithcheck, p.polrelid),
                       '[[:space:]()]|::text', '', 'g')) = expected_predicate) THEN
            failures := array_append(failures, 'DEFAULT 分区 tenant_isolation_strict 缺失或未按租户与 generation 收窄');
        END IF;
        IF EXISTS (
            SELECT 1 FROM pg_policy p
             WHERE p.polrelid = default_oid
               AND p.polpermissive
               AND p.polname <> 'tenant_isolation_strict') THEN
            failures := array_append(failures, 'DEFAULT 分区存在额外 PERMISSIVE 策略，会与 strict 做 OR 放行');
        END IF;
        IF NOT has_table_privilege(current_user, default_oid, 'INSERT')
                OR NOT has_table_privilege(current_user, default_oid, 'SELECT')
                OR NOT has_table_privilege(current_user, default_oid, 'UPDATE')
                OR NOT has_table_privilege(current_user, default_oid, 'DELETE') THEN
            failures := array_append(failures, '运行角色缺少 DEFAULT 分区 INSERT/SELECT/UPDATE/DELETE');
        END IF;
    END IF;

    FOR d IN 0..days_ahead LOOP
        day := (now() AT TIME ZONE 'UTC')::date + d;
        partition_name := 'process_staging_p' || to_char(day, 'YYYYMMDD');
        expected_bound := format('FOR VALUES FROM (%L) TO (%L)', day::timestamptz, (day + 1)::timestamptz);
        child_oid := to_regclass(format('batch.%I', partition_name));

        IF child_oid IS NULL THEN
            failures := array_append(failures, format('缺少日分区 batch.%s', partition_name));
            CONTINUE;
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_inherits
             WHERE inhparent = parent_oid AND inhrelid = child_oid) THEN
            failures := array_append(failures, format('batch.%s 未挂接到 batch.process_staging', partition_name));
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_class
             WHERE oid = child_oid AND relrowsecurity AND relforcerowsecurity) THEN
            failures := array_append(failures, format('日分区 batch.%s 未同时 ENABLE/FORCE RLS', partition_name));
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_class c
             WHERE c.oid = child_oid
               AND pg_get_expr(c.relpartbound, c.oid) = expected_bound) THEN
            failures := array_append(failures, format(
                '日分区 batch.%s 边界与日期不一致：期望 %s', partition_name, expected_bound));
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM pg_policy p
             WHERE p.polrelid = child_oid
               AND p.polname = 'tenant_isolation_strict'
               AND p.polcmd = '*'
               AND p.polpermissive
               AND p.polroles = ARRAY[0::oid]
               AND lower(regexp_replace(pg_get_expr(p.polqual, p.polrelid),
                       '[[:space:]()]|::text', '', 'g')) = expected_predicate
               AND lower(regexp_replace(pg_get_expr(p.polwithcheck, p.polrelid),
                       '[[:space:]()]|::text', '', 'g')) = expected_predicate) THEN
            failures := array_append(failures, format(
                '日分区 batch.%s 的 strict 策略缺失或未按租户与 generation 收窄', partition_name));
        END IF;
        IF EXISTS (
            SELECT 1 FROM pg_policy p
             WHERE p.polrelid = child_oid
               AND p.polpermissive
               AND p.polname <> 'tenant_isolation_strict') THEN
            failures := array_append(failures, format(
                '日分区 batch.%s 存在额外 PERMISSIVE 策略，会与 strict 做 OR 放行', partition_name));
        END IF;
        IF NOT has_table_privilege(current_user, child_oid, 'INSERT')
                OR NOT has_table_privilege(current_user, child_oid, 'SELECT')
                OR NOT has_table_privilege(current_user, child_oid, 'UPDATE')
                OR NOT has_table_privilege(current_user, child_oid, 'DELETE') THEN
            failures := array_append(failures, format('日分区 batch.%s 缺少运行角色 DML', partition_name));
        END IF;
    END LOOP;

    IF array_length(failures, 1) > 0 THEN
        RAISE EXCEPTION 'PG-R5 受限角色前提未满足（% 项）：%',
            array_length(failures, 1), array_to_string(failures, E'\n  - ');
    END IF;

    RAISE NOTICE 'PG-R5 受限角色前提通过：role=%, owner=%, days_ahead=%',
        current_user, parent_owner, days_ahead;
END $$;
