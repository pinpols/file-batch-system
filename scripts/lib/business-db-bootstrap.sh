#!/usr/bin/env bash
# 用途：业务库初始化公共入口。只能被 source，不要直接执行。
# 用法：由调用脚本 source scripts/lib/business-db-bootstrap.sh 后使用公共变量或函数。
# 业务库初始化公共入口。只能被 source，不要直接执行。

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  echo "scripts/lib/business-db-bootstrap.sh must be sourced, not executed" >&2
  exit 2
fi

# shellcheck source=runtime-defaults.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/runtime-defaults.sh"

batch_bootstrap_business_database() {
  local root="$1"
  local compose_env_file="$2"
  local compose_project_name="$3"
  local pg_container="${PG_CONTAINER:-$BATCH_DEFAULT_POSTGRES_CONTAINER}"

  echo "==> 启动 PostgreSQL，准备业务库 DDL/RLS..."
  COMPOSE_IGNORE_ORPHANS=1 docker compose \
    --project-name "$compose_project_name" \
    --env-file "$compose_env_file" \
    -f "$root/docker-compose.yml" \
    up -d --no-recreate postgres-primary >/dev/null

  local attempt
  for attempt in $(seq 1 60); do
    # PostgreSQL 官方镜像执行 initdb 脚本时会先启动只监听 Unix socket 的临时服务。
    # 必须等待最终 TCP 服务，避免在 batch_business 尚未创建时提前执行 DDL。
    if docker exec "$pg_container" pg_isready -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" >/dev/null 2>&1; then
      break
    fi
    if [[ "$attempt" -eq 60 ]]; then
      echo "ERROR: PostgreSQL 在业务库 bootstrap 超时: $pg_container" >&2
      return 1
    fi
    sleep 2
  done

  echo "==> 确认业务数据库存在（${BUSINESS_DB}）..."
  if ! docker exec -i "$pg_container" psql -X -U "$PGUSER" -d "$POSTGRES_DB" \
      -v ON_ERROR_STOP=1 \
      -v database_name="$BUSINESS_DB" \
      -v database_owner="$POSTGRES_USER" \
      -f /dev/stdin < "$root/scripts/local/sql/ensure-business-database.sql" >/dev/null; then
    echo "ERROR: 业务数据库创建失败（${BUSINESS_DB}）" >&2
    return 1
  fi

  echo "==> 应用业务库 DDL（biz.* + batch.process_staging）..."
  if ! docker exec -i "$pg_container" psql -U "$PGUSER" -d "$BUSINESS_DB" -v ON_ERROR_STOP=1 \
      < "$root/scripts/db/business/create_biz_tables.sql" >/dev/null; then
    echo "ERROR: 业务库 DDL apply 失败（详见 docker logs ${pg_container}）" >&2
    return 1
  fi

  echo "==> 应用业务库 RLS（roles / grants / tenant policies）..."
  if ! docker exec -i "$pg_container" psql -U "$PGUSER" -d "$BUSINESS_DB" \
      -v ON_ERROR_STOP=1 \
      -v writer_password="${BIZ_WRITER_PASSWORD:-$POSTGRES_PASSWORD}" \
      -v admin_password="${BIZ_ADMIN_PASSWORD:-$POSTGRES_PASSWORD}" \
      < "$root/scripts/db/business/rls-phase-a.sql" >/dev/null; then
    echo "ERROR: 业务库 RLS apply 失败" >&2
    return 1
  fi

  # 本地 worker-process 以仅 DML 的 batch_business_writer 连接，无权执行分区 DDL（PG-R5）。
  # 由 owner 侧预建一段日分区：应用侧维护遇到已合规分区直接跳过，不再每轮 WARN，数据也不再全部落 DEFAULT。
  # 本地栈连续运行超过该窗口时，重新执行启动脚本即可续建。
  local days_ahead="${BIZ_PROCESS_STAGING_DAYS_AHEAD:-30}"
  echo "==> 预建 process_staging 日分区（owner 侧，days_ahead=${days_ahead}）..."
  if ! docker exec -i "$pg_container" psql -X -U "$PGUSER" -d "$BUSINESS_DB" \
      -v ON_ERROR_STOP=1 \
      -v days_ahead="$days_ahead" \
      -v writer_role=batch_business_writer \
      -f /dev/stdin < "$root/scripts/db/business/add-future-process-staging-partitions.sql" >/dev/null; then
    echo "ERROR: process_staging 日分区预建失败" >&2
    return 1
  fi
}
