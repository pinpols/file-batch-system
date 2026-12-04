#!/usr/bin/env bash
# 用途：启动本地 Compose 应用服务并检查启动结果。
# 用法：在仓库根目录执行 bash scripts/docker/up-apps.sh；参数与前置环境见下方说明及所属 README。
# =========================================================
# up-apps.sh - 统一启动本地基础依赖 + 应用容器
# 说明：
# 1) 默认使用 .env.local。
# 2) 默认启动 docker-compose.yml + deploy/docker/compose/app.yml 的 apps + replica profile
#    （read-replica 默认 enabled=true，必须把 postgres-replica 一起拉起来才不会 unhealthy）。
# 3) 可透传额外 docker compose 参数，例如：
#    ./scripts/docker/up-apps.sh console-api
#    默认只重建目标服务(--no-deps)。CI/冷启动场景可设
#    BATCH_UP_APPS_WITH_DEPS=1，让 Compose 同步拉起目标服务的健康依赖。
# 4) 隔离容量压测：COMPOSE_BENCHMARK=1 ./scripts/docker/up-apps.sh
#    若只重建控制面，须显式包含 trigger orchestrator orchestrator-benchmark-replica。
# =========================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

_DOCKER_SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=../local/docker-path.sh
source "${_DOCKER_SCRIPT_DIR}/../local/docker-path.sh"
ensure_docker_on_path
unset _DOCKER_SCRIPT_DIR

COMPOSE_ENV_FILE="${COMPOSE_ENV_FILE:-.env.local}"
REQUESTED_COMPOSE_PROJECT_NAME="${COMPOSE_PROJECT_NAME:-}"
COMPOSE_BENCHMARK="${COMPOSE_BENCHMARK:-0}"
BATCH_UP_APPS_WITH_DEPS="${BATCH_UP_APPS_WITH_DEPS:-0}"

# env-common 的默认值服务于宿主机脚本，因此 S3 默认指向 localhost:19000。
# 容器启动入口只保留调用方或 env 文件显式提供的 endpoint；未显式配置时 unset，
# 让 compose 使用 minio:9000。这样外部 S3 配置仍可覆盖，默认本地拓扑也不会串线。
_batch_s3_endpoint_explicit=0
if [[ -n "${BATCH_S3_ENDPOINT+x}" ]]; then
  _batch_s3_endpoint_explicit=1
else
  for _env_file in "$ROOT/.env" "$COMPOSE_ENV_FILE"; do
    if [[ -f "$_env_file" ]] && grep -Eq '^[[:space:]]*(export[[:space:]]+)?BATCH_S3_ENDPOINT=' "$_env_file"; then
      _batch_s3_endpoint_explicit=1
      break
    fi
  done
fi
# shellcheck source=../lib/env-common.sh
source "$ROOT/scripts/lib/env-common.sh"
# shellcheck source=../lib/business-db-bootstrap.sh
source "$ROOT/scripts/lib/business-db-bootstrap.sh"
if [[ -n "$REQUESTED_COMPOSE_PROJECT_NAME" ]]; then
  COMPOSE_PROJECT_NAME="$REQUESTED_COMPOSE_PROJECT_NAME"
fi
COMPOSE_PROJECT_NAME="${COMPOSE_PROJECT_NAME:-batch-platform}"
export COMPOSE_PROJECT_NAME
unset REQUESTED_COMPOSE_PROJECT_NAME
if [[ "$_batch_s3_endpoint_explicit" -eq 0 ]]; then
  unset BATCH_S3_ENDPOINT
fi
unset _batch_s3_endpoint_explicit _env_file
APP_NETWORK_NAME="${COMPOSE_PROJECT_NAME}_batch-network"

export DOCKER_BUILDKIT="${DOCKER_BUILDKIT:-1}"
export COMPOSE_DOCKER_CLI_BUILD="${COMPOSE_DOCKER_CLI_BUILD:-1}"

if ! docker network inspect "$APP_NETWORK_NAME" >/dev/null 2>&1; then
  docker network create "$APP_NETWORK_NAME" >/dev/null
fi

# Docker Compose 的 postgres init 只负责建库和 process staging；应用 worker 的 RLS
# fail-fast 还要求 biz.* 与 batch.process_staging 已完成 DDL/RLS。先 bootstrap 再启动
# 应用，避免全新 Compose 项目因 worker 反复重启而表现为部署失败。
batch_bootstrap_business_database "$ROOT" "$COMPOSE_ENV_FILE" "$COMPOSE_PROJECT_NAME"

echo "应用容器日志通过 docker compose logs 查询，并由 local driver 限量轮转。"

compose_files=(
  -f docker-compose.yml
  -f deploy/docker/compose/app.yml
)
if [[ "$COMPOSE_BENCHMARK" == "1" ]]; then
  compose_files+=(-f deploy/docker/compose/benchmark.yml)
fi

# 指定应用服务时默认使用 --no-deps，Compose 因而不会重新执行已退出的 kafka-init；
# CI/冷启动场景可设 BATCH_UP_APPS_WITH_DEPS=1，显式让 Compose 拉起健康依赖。
# benchmark 会提高既有 topic 的分区数，必须先完成这一步再重启 producer/consumer，
# 否则应用会缓存旧拓扑，压测结果不可比较。Kafka 分区只能增加，回到普通 local 后
# 仍可由较低并发的消费者继续使用，无需也不能自动缩容。
if [[ "$COMPOSE_BENCHMARK" == "1" && "$#" -gt 0 ]]; then
  docker compose \
    --project-name "$COMPOSE_PROJECT_NAME" \
    --env-file "$COMPOSE_ENV_FILE" \
    "${compose_files[@]}" \
    --profile apps \
    --profile replica \
    run --rm --no-deps kafka-init
fi

if [[ "$#" -gt 0 && "$BATCH_UP_APPS_WITH_DEPS" != "1" ]]; then
  for service in "$@"; do
    if [[ "$service" == "minio" || "$service" == "minio-init" ]]; then
      docker compose \
        --project-name "$COMPOSE_PROJECT_NAME" \
        --env-file "$COMPOSE_ENV_FILE" \
        "${compose_files[@]}" \
        run --rm --no-deps minio-volume-init
      break
    fi
  done
fi

up_args=(up -d --force-recreate)
if [[ "$#" -gt 0 && "$BATCH_UP_APPS_WITH_DEPS" != "1" ]]; then
  # 指定服务时只重建目标，避免为一次 profile / 镜像更新连带滚动其健康依赖。
  # 全量启动（无位置参数）仍由 Compose 根据 depends_on 拉起完整应用栈。
  up_args+=(--no-deps)
fi

docker compose \
  --project-name "$COMPOSE_PROJECT_NAME" \
  --env-file "$COMPOSE_ENV_FILE" \
  "${compose_files[@]}" \
  --profile apps \
  --profile replica \
  "${up_args[@]}" "$@"
