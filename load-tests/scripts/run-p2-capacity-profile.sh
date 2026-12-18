#!/usr/bin/env bash
# 用途：执行 P2 容量画像并采集吞吐与资源证据。
# 用法：在仓库根目录执行 bash load-tests/scripts/run-p2-capacity-profile.sh；参数与前置环境见下方说明及所属 README。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
LOAD_DIR="$ROOT_DIR/load-tests"
# shellcheck source=env.sh
source "$LOAD_DIR/scripts/env.sh"
# shellcheck source=../../scripts/lib/process.sh
source "$ROOT_DIR/scripts/lib/process.sh"

RUN_ID="${RUN_ID:-p2-capacity-$(date +%Y%m%d%H%M%S)}"
# 该画像会核对固定 compose 服务、容器资源和 Kafka 分区，只支持仓库提供的本地 Docker
# benchmark 拓扑。远程/staging 使用 Gatling 环境 profile，不能伪装成同一容量基线。
CAPACITY_RUNTIME_PROFILE="${CAPACITY_RUNTIME_PROFILE:-local-docker}"
CAPACITY_EXPECT_APP_IMAGE_REVISION="${CAPACITY_EXPECT_APP_IMAGE_REVISION:-$(git -C "$ROOT_DIR" rev-parse HEAD)}"
CAPACITY_REQUIRE_CLEAN_WORKTREE="${CAPACITY_REQUIRE_CLEAN_WORKTREE:-1}"
CAPACITY_REQUIRE_ISOLATED_APP_TOPOLOGY="${CAPACITY_REQUIRE_ISOLATED_APP_TOPOLOGY:-1}"
RUN_10W_STORM="${RUN_10W_STORM:-1}"
RUN_FAIRNESS="${RUN_FAIRNESS:-1}"
STORM_TOTAL_REQUESTS="${STORM_TOTAL_REQUESTS:-100000}"
STORM_RPS="${STORM_RPS:-200}"
STORM_WAIT_SECONDS="${STORM_WAIT_SECONDS:-2400}"
# 容量画像允许请求进入速度高于单机最终完成速度，因此尾部实例可能在队列中等待数分钟。
# 使用独立测试租户的显式硬超时，避免继承演示作业的 300s 超时后把容量排队误判为业务超时。
CAPACITY_JOB_TIMEOUT_SECONDS="${CAPACITY_JOB_TIMEOUT_SECONDS:-3600}"
# 夹具准备会集中写入业务/平台表。正式吞吐计时前等待 WAL 与自动清理回稳，避免将
# 非业务入口负载错误归因到 trigger launch 延迟。
STORM_POST_PREPARE_SETTLE_SECONDS="${STORM_POST_PREPARE_SETTLE_SECONDS:-30}"
FAIRNESS_TOTAL_REQUESTS="${FAIRNESS_TOTAL_REQUESTS:-6000}"
FAIRNESS_CONCURRENCY="${FAIRNESS_CONCURRENCY:-96}"
# 高并发公平画像使用的共享组硬上限。默认 96 与 6000/1200s 的画像预算匹配；
# 12 槽位是用于小规模原子 admission 验证的专用 profile，不应混入吞吐画像。
FAIRNESS_GROUP_SHARED_MAX_RUNNING_JOBS="${FAIRNESS_GROUP_SHARED_MAX_RUNNING_JOBS:-96}"
# 测试数据采用固定准入策略 ta:tb:tc = 3:1:1。默认让各租户提交相同请求量，
# 否则无法区分配置份额效果与租户提交量差异。
FAIRNESS_LAUNCH_WEIGHTS="${FAIRNESS_LAUNCH_WEIGHTS:-p2fa:1,p2fb:1,p2fc:1}"
FAIRNESS_WAIT_SECONDS="${FAIRNESS_WAIT_SECONDS:-1200}"
# 默认使用真实 Trigger 入口，使每个请求在异步 Orchestrator 启动前都创建对应 trigger_request。
# Workflow 根运行必须通过 Trigger 创建并持久化 admission request。
FAIRNESS_MODE="${FAIRNESS_MODE:-trigger}"
# 10w 画像用于测量容量上限，响应时间可能超过低延迟断言。默认只生成报告；
# CI 或发布检查可将实测失败设为硬失败，而不必修改画像配置。
CAPACITY_STRICT="${CAPACITY_STRICT:-0}"
# 容量画像验证的是入口完整性而非普通接口可用性：任何 4xx/5xx 都意味着目标请求没有进入
# trigger_request，不能沿用通用混压画像允许 20% 错误的阈值。
CAPACITY_MAX_ERROR_PCT="${CAPACITY_MAX_ERROR_PCT:-0.0}"
# 容量画像衡量持续吞吐与端到端排空，不复用常规接口的 500ms 低延迟门槛。5s 是本机
# 单节点高压下的硬上限；更严格的交互延迟仍由常规 control-plane profile 守护。
CAPACITY_WRITE_P95_MS="${CAPACITY_WRITE_P95_MS:-5000}"
# 业务窗口截止时刻（ISO 时间），用于计算窗口内成功率；默认未配置，报告标为 NOT_EVALUATED。
CAPACITY_WINDOW_DEADLINE="${CAPACITY_WINDOW_DEADLINE:-}"
PG_SAMPLE_INTERVAL_SECONDS="${PG_SAMPLE_INTERVAL_SECONDS:-5}"
# SQL 画像需显式开启，并要求 PostgreSQL 已预加载 pg_stat_statements 且打开 I/O 计时。
# 默认关闭，保证普通容量基线与历史口径一致。
CAPACITY_PG_STATEMENTS_PROFILE_ENABLED="${CAPACITY_PG_STATEMENTS_PROFILE_ENABLED:-0}"
if [[ "$CAPACITY_PG_STATEMENTS_PROFILE_ENABLED" == "1" ]]; then
  CAPACITY_EXPECT_PG_STATEMENTS_TRACK="${CAPACITY_EXPECT_PG_STATEMENTS_TRACK:-top}"
  CAPACITY_EXPECT_TRACK_IO_TIMING="${CAPACITY_EXPECT_TRACK_IO_TIMING:-on}"
else
  # 容量基线默认对齐 2026-09-12 的无 SQL 画像口径。仅关闭报告生成不会停止
  # pg_stat_statements 采集，必须在应用连接建立前关闭并让连接池重连。
  CAPACITY_EXPECT_PG_STATEMENTS_TRACK="${CAPACITY_EXPECT_PG_STATEMENTS_TRACK:-none}"
  CAPACITY_EXPECT_TRACK_IO_TIMING="${CAPACITY_EXPECT_TRACK_IO_TIMING:-off}"
fi
CAPACITY_EXPECT_SYNCHRONOUS_COMMIT="${CAPACITY_EXPECT_SYNCHRONOUS_COMMIT:-on}"
CAPACITY_EXPECT_WAL_COMPRESSION="${CAPACITY_EXPECT_WAL_COMPRESSION:-off}"
CAPACITY_EXPECT_MAX_WAL_SIZE_BYTES="${CAPACITY_EXPECT_MAX_WAL_SIZE_BYTES:-1073741824}"
CAPACITY_EXPECT_CHECKPOINT_TIMEOUT_SECONDS="${CAPACITY_EXPECT_CHECKPOINT_TIMEOUT_SECONDS:-300}"
CAPACITY_EXPECT_CHECKPOINT_COMPLETION_TARGET="${CAPACITY_EXPECT_CHECKPOINT_COMPLETION_TARGET:-0.9}"
CAPACITY_MAX_HOST_LOAD_PER_CPU="${CAPACITY_MAX_HOST_LOAD_PER_CPU:-2.5}"
# 8 核历史基线要求 load1 <= 6；执行门槛放宽到 load1 <= 20 只用于允许稳定性/过载画像继续取证，
# 不会放宽历史对比资格。只有低于本门槛的轮次才具备与标准基线直接比较性能增减的资格。
CAPACITY_COMPARABLE_MAX_HOST_LOAD_PER_CPU="${CAPACITY_COMPARABLE_MAX_HOST_LOAD_PER_CPU:-0.75}"
# 单点 load average 容易在后台任务短暂回落时误放行。正式画像要求连续多次采样都满足
# 阈值；需要等待宿主机回稳时应在脚本外等待，不能降低阈值绕过基线约束。
CAPACITY_HOST_LOAD_STABLE_SAMPLES="${CAPACITY_HOST_LOAD_STABLE_SAMPLES:-5}"
CAPACITY_HOST_LOAD_SAMPLE_INTERVAL_SECONDS="${CAPACITY_HOST_LOAD_SAMPLE_INTERVAL_SECONDS:-5}"
# 历史 10 万基线使用 Docker Desktop 8 CPU / 约 8 GiB。CPU 会直接改变吞吐，必须精确
# 匹配；内存允许 Docker Desktop 的保留开销形成小幅波动，但不能让 16 GiB 环境冒充 8 GiB
# 基线。需要在另一容量等级上测试时应显式覆盖这些值，并建立新的基线报告。
CAPACITY_EXPECT_DOCKER_CPUS="${CAPACITY_EXPECT_DOCKER_CPUS:-8}"
CAPACITY_MIN_DOCKER_MEMORY_BYTES="${CAPACITY_MIN_DOCKER_MEMORY_BYTES:-8053063680}"
CAPACITY_MAX_DOCKER_MEMORY_BYTES="${CAPACITY_MAX_DOCKER_MEMORY_BYTES:-9663676416}"
CAPACITY_MIN_PG_DATA_FREE_KIB="${CAPACITY_MIN_PG_DATA_FREE_KIB:-20971520}"
# 容量吞吐基线默认用代表性业务键基数：1 会把所有运行压到同一 result_version 业务键，
# 由 pg_advisory_xact_lock 串行化完成路径，只能作为热点键画像，不能当吞吐结论。
# 需要热点键画像时显式传 CAPACITY_BIZ_DATE_CARDINALITY=1。
CAPACITY_BIZ_DATE_CARDINALITY="${CAPACITY_BIZ_DATE_CARDINALITY:-100}"
# 大容量画像不需要以 2 秒频率反复扫描整轮实例。降低轮询频率可避免观测 SQL 与被测写链路争抢 I/O。
CAPACITY_TERMINAL_POLL_INTERVAL_SECONDS="${CAPACITY_TERMINAL_POLL_INTERVAL_SECONDS:-10}"
CAPACITY_ISOLATED_TENANT_ENABLED="${CAPACITY_ISOLATED_TENANT_ENABLED:-1}"
CAPACITY_TENANT_ID="${CAPACITY_TENANT_ID:-p2capacity}"
# 基准画像会有意提高隔离 Trigger 中继的预算；检查基准容器时不要继承 .env.local 中的本地生产基线。
CAPACITY_ATOMIC_DISPATCH_PARTITIONS="${CAPACITY_ATOMIC_DISPATCH_PARTITIONS:-24}"
CAPACITY_TRIGGER_LAUNCH_PARTITIONS="${CAPACITY_TRIGGER_LAUNCH_PARTITIONS:-12}"
# 每个 Orchestrator 的 launch listener 数；topic 分区数应 >= replicas × 该值。
CAPACITY_TRIGGER_CONSUMER_CONCURRENCY="${CAPACITY_TRIGGER_CONSUMER_CONCURRENCY:-6}"
CAPACITY_ATOMIC_CONCURRENCY="${CAPACITY_ATOMIC_CONCURRENCY:-24}"
CAPACITY_ATOMIC_MAX_POLL_RECORDS="${CAPACITY_ATOMIC_MAX_POLL_RECORDS:-5}"
CAPACITY_EXPECT_ATOMIC_BATCH_CLAIM_ENABLED="${CAPACITY_EXPECT_ATOMIC_BATCH_CLAIM_ENABLED:-1}"
CAPACITY_ATOMIC_MAX_CONCURRENT_TASKS="${CAPACITY_ATOMIC_MAX_CONCURRENT_TASKS:-480}"
CAPACITY_WAITING_DISPATCH_BATCH_SIZE="${CAPACITY_WAITING_DISPATCH_BATCH_SIZE:-1000}"
CAPACITY_WAITING_DISPATCH_INTERVAL_MILLIS="${CAPACITY_WAITING_DISPATCH_INTERVAL_MILLIS:-1000}"
CAPACITY_TRIGGER_API_MAX_CONCURRENCY="${CAPACITY_TRIGGER_API_MAX_CONCURRENCY:-32}"
CAPACITY_TRIGGER_PLATFORM_DB_POOL_SIZE="${CAPACITY_TRIGGER_PLATFORM_DB_POOL_SIZE:-40}"
CAPACITY_ATOMIC_TASK_CLIENT_BASE_URLS="${CAPACITY_ATOMIC_TASK_CLIENT_BASE_URLS:-http://orchestrator:18082}"
CAPACITY_ATOMIC_WORKER_CODE="${CAPACITY_ATOMIC_WORKER_CODE:-atomic-node-1}"
# ADR-050：同一 Workflow + 业务日的活跃根运行上限。默认 1 保持历史口径；
# 需要测量“业务日 × 上限”容量时显式调高，报告会记录该值。
CAPACITY_MAX_ACTIVE_RUNS_PER_BIZ_DATE="${CAPACITY_MAX_ACTIVE_RUNS_PER_BIZ_DATE:-1}"
SKIP_AUTO_CLEANUP="${SKIP_AUTO_CLEANUP:-0}"
CAPACITY_REQUIRE_TRIGGER_BUDGET="${CAPACITY_REQUIRE_TRIGGER_BUDGET:-1}"
# 被测 Trigger 的 Relay 发布上限。默认对齐隔离 benchmark 的 400/s；A/B 轮次必须显式声明，
# 避免容器未按实验参数重启却仍生成错误容量结论。
CAPACITY_EXPECT_TRIGGER_RELAY_RATE="${CAPACITY_EXPECT_TRIGGER_RELAY_RATE:-400}"
# Bucket4j 会持久化桶配置；容量画像必须核对阈值和配置版本，避免容器环境已改但 Redis 仍沿用旧桶。
CAPACITY_EXPECT_RATE_LIMIT_CONFIGURATION_VERSION="${CAPACITY_EXPECT_RATE_LIMIT_CONFIGURATION_VERSION:-2}"
CAPACITY_EXPECT_CLAIM_RATE_LIMIT_PER_MINUTE="${CAPACITY_EXPECT_CLAIM_RATE_LIMIT_PER_MINUTE:-12000}"
CAPACITY_EXPECT_REPORT_RATE_LIMIT_PER_MINUTE="${CAPACITY_EXPECT_REPORT_RATE_LIMIT_PER_MINUTE:-30000}"
# 设为 1 时，preflight 额外确认 Trigger 已启用 lag 自适应释放且相关指标可采集。
# 默认 0 保持既有固定 Relay 容量画像不变。
CAPACITY_EXPECT_TRIGGER_ADAPTIVE_RELEASE="${CAPACITY_EXPECT_TRIGGER_ADAPTIVE_RELEASE:-0}"
# 压测前必须确认 launch consumer 没有上一轮遗留消息，否则清理数据库后旧 Kafka 消息会被
# 当前轮消费成 request_not_found，导致实例关联率和失败率失真。
CAPACITY_REQUIRE_EMPTY_TRIGGER_LAG="${CAPACITY_REQUIRE_EMPTY_TRIGGER_LAG:-1}"
# 仅验证 benchmark 容器预算，不创建 fixture、不获取压测锁、也不执行清理逻辑。
PREFLIGHT_ONLY="${PREFLIGHT_ONLY:-0}"
validate_load_test_run_id "$RUN_ID"
if [[ "$RUN_10W_STORM" == "1" ]]; then
  validate_load_test_run_id "${RUN_ID}-10w" "10w derived RUN_ID"
fi
if [[ "$RUN_10W_STORM" == "1" || "${STORM_TOTAL_REQUESTS:-0}" -ge 100000 ]]; then
  require_load_test_disk_headroom "P2 capacity profile" "${LOAD_TEST_MIN_FREE_GIB:-20}"
else
  require_load_test_disk_headroom "P2 capacity profile" "${LOAD_TEST_MIN_FREE_GIB:-5}"
fi
export RUN_ID BIZ_DATE PGHOST PGPORT PGUSER PGPASSWORD PLATFORM_DB BUSINESS_DB

REPORT="$LOAD_DIR/target/p2-capacity-profile-${RUN_ID}.md"
LOG_DIR="$LOAD_DIR/target/p2-capacity-profile-logs/${RUN_ID}"
FAIRNESS_LOCK_DIR="$LOAD_DIR/target/.p2-multitenant-fairness.lock"
FAIRNESS_LOCK_HELD=0
CAPACITY_LOCK_DIR="$LOAD_DIR/target/.p2-capacity.lock"
CAPACITY_LOCK_HELD=0
mkdir -p "$LOG_DIR"
PROFILE_RC=0
STORM_TERMINAL_VERIFIED=0
FAIRNESS_STARTED=0
ORCHESTRATOR_CONTAINERS=(batch-orchestrator batch-orchestrator-benchmark-replica)
KAFKA_CONTAINER_NAME="${KAFKA_CONTAINER_NAME:-$BATCH_DEFAULT_KAFKA_CONTAINER}"
PG_CONTAINER_NAME="${PG_CONTAINER_NAME:-$BATCH_DEFAULT_POSTGRES_CONTAINER}"
APPLICATION_STABILITY_CONTAINERS=(
  batch-trigger
  batch-orchestrator
  batch-orchestrator-benchmark-replica
  batch-worker-atomic
  "$PG_CONTAINER_NAME"
)
APPLICATION_RESTART_COUNTS_BEFORE=()
KAFKA_RESTART_COUNT_BEFORE=""
KAFKA_PROFILE_STARTED_AT=""
DOCKER_ENVIRONMENT_SIGNATURE=""
LOAD_GENERATOR_ENVIRONMENT_SIGNATURE=""
RUNNING_CONTAINER_SIGNATURE=""
HOST_LOAD_PREFLIGHT_SAMPLES=""
CAPACITY_ENVIRONMENT_COMPARABLE=1

psql_platform() {
  psql -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PLATFORM_DB" -v ON_ERROR_STOP=1 "$@"
}

require_pg_statement_profile() {
  if [[ "$CAPACITY_PG_STATEMENTS_PROFILE_ENABLED" != "1" ]]; then
    return
  fi
  local profile_state preload_libraries track_io_timing extension_installed statement_track
  profile_state="$(
    psql_platform -tA -F '|' -f "$LOAD_DIR/sql/verify-control-pg-statement-profile.sql"
  )"
  IFS='|' read -r preload_libraries track_io_timing extension_installed statement_track \
    <<< "$profile_state"
  if [[ ",$preload_libraries," != *,pg_stat_statements,* \
      || "$track_io_timing" != "on" \
      || "$extension_installed" != "1" \
      || "$statement_track" != "top" ]]; then
    echo "PostgreSQL statement profile is not ready:" >&2
    echo "  required: shared_preload_libraries contains pg_stat_statements, track_io_timing=on, extension installed, pg_stat_statements.track=top" >&2
    echo "  actual: shared_preload_libraries=${preload_libraries:-empty}, track_io_timing=${track_io_timing:-unknown}, extension=${extension_installed:-0}, statement_track=${statement_track:-unknown}" >&2
    echo "  local start: POSTGRES_SHARED_PRELOAD_LIBRARIES=pg_stat_statements POSTGRES_TRACK_IO_TIMING=on docker compose --env-file .env.local up -d --force-recreate --no-deps postgres-primary postgres-replica" >&2
    exit 2
  fi
}

host_cpu_count() {
  getconf _NPROCESSORS_ONLN 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 0
}

host_load_one_minute() {
  if [[ -r /proc/loadavg ]]; then
    awk '{ print $1 }' /proc/loadavg
    return
  fi
  if command -v sysctl >/dev/null 2>&1; then
    local sysctl_load
    sysctl_load="$(sysctl -n vm.loadavg 2>/dev/null || true)"
    if [[ "$sysctl_load" =~ \{[[:space:]]*([0-9]+([.][0-9]+)?) ]]; then
      printf '%s\n' "${BASH_REMATCH[1]}"
      return
    fi
  fi
  LC_ALL=C uptime 2>/dev/null \
    | sed -E 's/.*load averages?:[[:space:]]*([0-9]+([.][0-9]+)?).*/\1/'
}

host_total_memory_bytes() {
  if [[ -r /proc/meminfo ]]; then
    awk '/^MemTotal:/ { printf "%.0f\n", $2 * 1024; exit }' /proc/meminfo
    return
  fi
  sysctl -n hw.memsize 2>/dev/null || echo 0
}

host_cpu_model() {
  if [[ -r /proc/cpuinfo ]]; then
    awk -F ': ' '/^(model name|Hardware)/ { print $2; exit }' /proc/cpuinfo
    return
  fi
  sysctl -n machdep.cpu.brand_string 2>/dev/null \
    || sysctl -n hw.model 2>/dev/null \
    || uname -m
}

capture_load_generator_environment() {
  local host_os host_arch host_release host_memory cpu_model java_runtime
  host_os="$(uname -s 2>/dev/null || echo unknown)"
  host_arch="$(uname -m 2>/dev/null || echo unknown)"
  host_release="$(uname -r 2>/dev/null || echo unknown)"
  host_memory="$(host_total_memory_bytes)"
  cpu_model="$(host_cpu_model | tr ';\n' '  ' | sed -E 's/[[:space:]]+/ /g; s/^ //; s/ $//')"
  java_runtime="$(java -version 2>&1 \
    | awk 'NR == 1 { first = $0 } END { if (NR > 0) print first }' \
    | tr ';' ',' || echo unavailable)"
  LOAD_GENERATOR_ENVIRONMENT_SIGNATURE="host-v1;os=${host_os};release=${host_release};arch=${host_arch};cpus=$(host_cpu_count);memory=${host_memory};cpu=${cpu_model};java=${java_runtime}"
}

require_supported_capacity_runtime() {
  if [[ "$CAPACITY_RUNTIME_PROFILE" != "local-docker" ]]; then
    echo "Unsupported capacity runtime profile: ${CAPACITY_RUNTIME_PROFILE}" >&2
    echo "  run-p2-capacity-profile.sh supports only the repository local-docker benchmark topology" >&2
    echo "  use Maven -Pstaging/-Pprod-probe Gatling profiles for remote environments" >&2
    exit 2
  fi
}

require_application_image_provenance() {
  local container actual_revision
  if [[ "$CAPACITY_REQUIRE_CLEAN_WORKTREE" == "1" ]] \
      && [[ -n "$(git -C "$ROOT_DIR" status --porcelain --untracked-files=normal)" ]]; then
    echo "Capacity benchmark requires a clean Git worktree" >&2
    echo "  commit or remove local changes before building and measuring application images" >&2
    exit 2
  fi
  for container in batch-trigger "${ORCHESTRATOR_CONTAINERS[@]}" batch-worker-atomic; do
    actual_revision="$(docker inspect "$container" \
      --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' 2>/dev/null || true)"
    if [[ "$actual_revision" != "$CAPACITY_EXPECT_APP_IMAGE_REVISION" ]]; then
      echo "Capacity application image revision does not match the declared source:" >&2
      echo "  container=${container}" >&2
      echo "  expected=${CAPACITY_EXPECT_APP_IMAGE_REVISION}" >&2
      echo "  actual=${actual_revision:-missing}" >&2
      echo "  rebuild: ./scripts/docker/build-apps.sh trigger orchestrator worker-atomic" >&2
      exit 2
    fi
  done
}

require_isolated_application_topology() {
  if [[ "$CAPACITY_REQUIRE_ISOLATED_APP_TOPOLOGY" != "1" ]]; then
    return
  fi
  local container running=""
  for container in \
    batch-worker-import \
    batch-worker-export \
    batch-worker-process \
    batch-worker-dispatch; do
    if [[ "$(docker inspect "$container" --format '{{.State.Running}}' 2>/dev/null || true)" == "true" ]]; then
      running="${running}${running:+,}${container}"
    fi
  done
  if [[ -n "$running" ]]; then
    echo "Capacity benchmark requires unrelated application workers to be stopped: ${running}" >&2
    echo "  stop: docker stop batch-worker-import batch-worker-export batch-worker-process batch-worker-dispatch" >&2
    echo "  these workers consume Docker memory, CPU and PostgreSQL connections but are outside the Atomic profile" >&2
    exit 2
  fi
}

# 宿主模式（scripts/local/start-all.sh）的 JVM 用同一组 worker_code 注册，并可与容器各自绑定 IPv4/IPv6
# 的同一端口：docker 检查看不到它们，但它们会共享 CPU、PostgreSQL 连接和注册状态，把容量画像和真实队列搅在一起。
require_no_host_application_listeners() {
  if [[ "$CAPACITY_REQUIRE_ISOLATED_APP_TOPOLOGY" != "1" ]]; then
    return
  fi
  local ports="${CAPACITY_APP_PORTS:-}"
  if [[ -z "$ports" ]]; then
    ports="${BATCH_DEFAULT_CONSOLE_PORT},${BATCH_DEFAULT_TRIGGER_PORT},${BATCH_DEFAULT_ORCHESTRATOR_PORT},${BATCH_DEFAULT_WORKER_IMPORT_PORT},${BATCH_DEFAULT_WORKER_EXPORT_PORT},${BATCH_DEFAULT_WORKER_DISPATCH_PORT},${BATCH_DEFAULT_WORKER_PROCESS_PORT},${BATCH_DEFAULT_WORKER_ATOMIC_PORT}"
  fi
  local port pid command running=""
  IFS=',' read -r -a port_list <<< "$ports"
  for port in "${port_list[@]}"; do
    if [[ ! "$port" =~ ^[0-9]+$ ]]; then
      continue
    fi
    for pid in $(process_listen_pids "$port"); do
      command="$(ps -p "$pid" -o command= 2>/dev/null || true)"
      case "$command" in
        # 容器端口发布由 docker 代理持有（macOS 为 com.docker.backend），是预期的监听者。
        *docker*) continue ;;
        "") continue ;;
        *) running="${running}${running:+,}${port}(pid=${pid})" ;;
      esac
    done
  done
  if [[ -n "$running" ]]; then
    echo "Capacity benchmark requires the host application stack to be stopped: ${running}" >&2
    echo "  stop: bash scripts/local/stop-all.sh" >&2
    echo "  host JVMs register the same worker_code and share CPU/PostgreSQL with the benchmark containers" >&2
    exit 2
  fi
}

require_capacity_docker_environment() {
  local docker_state docker_cpus docker_memory docker_arch docker_os docker_version
  local compose_version pg_data_free_kib container state health restart_count memory
  local container_memory_signature=""
  docker_state="$(docker info --format '{{.NCPU}}|{{.MemTotal}}|{{.Architecture}}|{{.OSType}}|{{.ServerVersion}}' 2>/dev/null || true)"
  IFS='|' read -r docker_cpus docker_memory docker_arch docker_os docker_version <<< "$docker_state"
  compose_version="$(docker compose version --short 2>/dev/null || true)"

  if [[ "$docker_os" != "linux" || ! "$docker_cpus" =~ ^[1-9][0-9]*$ \
      || ! "$docker_memory" =~ ^[1-9][0-9]*$ || -z "$docker_arch" || -z "$docker_version" \
      || -z "$compose_version" ]]; then
    echo "Capacity benchmark requires a healthy Linux Docker engine with Compose v2+" >&2
    echo "  actual: cpus=${docker_cpus:-unknown}, memory=${docker_memory:-unknown}, arch=${docker_arch:-unknown}, os=${docker_os:-unknown}, engine=${docker_version:-unknown}, compose=${compose_version:-unknown}" >&2
    exit 2
  fi
  if [[ "$docker_cpus" != "$CAPACITY_EXPECT_DOCKER_CPUS" \
      || "$docker_memory" -lt "$CAPACITY_MIN_DOCKER_MEMORY_BYTES" \
      || "$docker_memory" -gt "$CAPACITY_MAX_DOCKER_MEMORY_BYTES" ]]; then
    echo "Docker capacity does not match the declared benchmark class:" >&2
    echo "  expected: cpus=${CAPACITY_EXPECT_DOCKER_CPUS}, memory=${CAPACITY_MIN_DOCKER_MEMORY_BYTES}..${CAPACITY_MAX_DOCKER_MEMORY_BYTES} bytes" >&2
    echo "  actual: cpus=${docker_cpus}, memory=${docker_memory} bytes" >&2
    echo "  resize Docker or override the expected class and establish a separate baseline; do not compare mixed capacity classes" >&2
    exit 2
  fi

  for container in \
    batch-trigger \
    batch-orchestrator \
    batch-orchestrator-benchmark-replica \
    batch-worker-atomic \
    batch-kafka; do
    IFS='|' read -r state health restart_count memory <<< "$(docker inspect "$container" \
      --format '{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}|{{.RestartCount}}|{{.HostConfig.Memory}}' \
      2>/dev/null || true)"
    if [[ "$state" != "running" || "$health" != "healthy" \
        || ! "$restart_count" =~ ^[0-9]+$ || ! "$memory" =~ ^[1-9][0-9]*$ ]]; then
      echo "Capacity container does not match the benchmark topology:" >&2
      echo "  container=${container}, state=${state:-missing}, health=${health:-missing}, restarts=${restart_count:-missing}" >&2
      echo "  memory=${memory:-missing}; every measured container must have an explicit non-zero limit" >&2
      exit 2
    fi
    container_memory_signature="${container_memory_signature}${container_memory_signature:+,}${container}=${memory}"
  done

  pg_data_free_kib="$(docker exec "$PG_CONTAINER_NAME" df -Pk /var/lib/postgresql/data \
    2>/dev/null | awk 'NR == 2 { print $4 }' || true)"
  if [[ ! "$pg_data_free_kib" =~ ^[0-9]+$ || "$pg_data_free_kib" -lt "$CAPACITY_MIN_PG_DATA_FREE_KIB" ]]; then
    echo "PostgreSQL data volume has insufficient free space for the capacity profile:" >&2
    echo "  expected >= ${CAPACITY_MIN_PG_DATA_FREE_KIB} KiB, actual=${pg_data_free_kib:-unknown} KiB" >&2
    exit 2
  fi

  DOCKER_ENVIRONMENT_SIGNATURE="local-docker-v1;cpus=${docker_cpus};memory=${docker_memory};arch=${docker_arch};os=${docker_os};engine=${docker_version};compose=${compose_version};limits=${container_memory_signature}"
  RUNNING_CONTAINER_SIGNATURE="$(docker ps --format '{{.Names}}={{.Image}}' | LC_ALL=C sort | paste -sd ',' -)"
}

require_capacity_environment_alignment() {
  local state statement_track track_io_timing synchronous_commit wal_compression
  local max_wal_size_bytes checkpoint_timeout_seconds checkpoint_completion_target
  local cpu_count load_one_minute sample
  state="$(psql_platform -tA -F '|' -f "$LOAD_DIR/sql/verify-pg-capacity-environment.sql")"
  IFS='|' read -r statement_track track_io_timing synchronous_commit wal_compression \
    max_wal_size_bytes checkpoint_timeout_seconds checkpoint_completion_target <<< "$state"
  if [[ "$statement_track" == "unavailable" && "$CAPACITY_EXPECT_PG_STATEMENTS_TRACK" == "none" ]]; then
    statement_track="none"
  fi
  if [[ "$statement_track" != "$CAPACITY_EXPECT_PG_STATEMENTS_TRACK" \
      || "$track_io_timing" != "$CAPACITY_EXPECT_TRACK_IO_TIMING" \
      || "$synchronous_commit" != "$CAPACITY_EXPECT_SYNCHRONOUS_COMMIT" \
      || "$wal_compression" != "$CAPACITY_EXPECT_WAL_COMPRESSION" \
      || "$max_wal_size_bytes" != "$CAPACITY_EXPECT_MAX_WAL_SIZE_BYTES" \
      || "$checkpoint_timeout_seconds" != "$CAPACITY_EXPECT_CHECKPOINT_TIMEOUT_SECONDS" \
      || "$checkpoint_completion_target" != "$CAPACITY_EXPECT_CHECKPOINT_COMPLETION_TARGET" ]]; then
    echo "Capacity environment does not match the declared benchmark baseline:" >&2
    echo "  pg_stat_statements.track: expected=${CAPACITY_EXPECT_PG_STATEMENTS_TRACK}, actual=${statement_track}" >&2
    echo "  track_io_timing: expected=${CAPACITY_EXPECT_TRACK_IO_TIMING}, actual=${track_io_timing}" >&2
    echo "  synchronous_commit: expected=${CAPACITY_EXPECT_SYNCHRONOUS_COMMIT}, actual=${synchronous_commit}" >&2
    echo "  wal_compression: expected=${CAPACITY_EXPECT_WAL_COMPRESSION}, actual=${wal_compression}" >&2
    echo "  max_wal_size_bytes: expected=${CAPACITY_EXPECT_MAX_WAL_SIZE_BYTES}, actual=${max_wal_size_bytes}" >&2
    echo "  checkpoint_timeout_seconds: expected=${CAPACITY_EXPECT_CHECKPOINT_TIMEOUT_SECONDS}, actual=${checkpoint_timeout_seconds}" >&2
    echo "  checkpoint_completion_target: expected=${CAPACITY_EXPECT_CHECKPOINT_COMPLETION_TARGET}, actual=${checkpoint_completion_target}" >&2
    echo "  Change the benchmark profile explicitly and reconnect application pools; do not compare mixed environments." >&2
    exit 2
  fi

  cpu_count="$(host_cpu_count)"
  if [[ ! "$cpu_count" =~ ^[1-9][0-9]*$ \
      || ! "$CAPACITY_HOST_LOAD_STABLE_SAMPLES" =~ ^[1-9][0-9]*$ \
      || ! "$CAPACITY_HOST_LOAD_SAMPLE_INTERVAL_SECONDS" =~ ^[0-9]+$ ]]; then
    echo "Unable to determine host CPU/load for capacity preflight" >&2
    exit 2
  fi
  capture_load_generator_environment
  HOST_LOAD_PREFLIGHT_SAMPLES=""
  CAPACITY_ENVIRONMENT_COMPARABLE=1
  for ((sample = 1; sample <= CAPACITY_HOST_LOAD_STABLE_SAMPLES; sample++)); do
    load_one_minute="$(host_load_one_minute)"
    if [[ ! "$load_one_minute" =~ ^[0-9]+([.][0-9]+)?$ ]]; then
      echo "Unable to determine host CPU/load for capacity preflight" >&2
      exit 2
    fi
    HOST_LOAD_PREFLIGHT_SAMPLES="${HOST_LOAD_PREFLIGHT_SAMPLES}${HOST_LOAD_PREFLIGHT_SAMPLES:+,}${load_one_minute}"
    if ! awk -v load="$load_one_minute" -v cpus="$cpu_count" \
        -v limit="$CAPACITY_MAX_HOST_LOAD_PER_CPU" 'BEGIN { exit !((load / cpus) <= limit) }'; then
      echo "Capacity host is already busy: load1=${load_one_minute}, cpus=${cpu_count}, max_load_per_cpu=${CAPACITY_MAX_HOST_LOAD_PER_CPU}" >&2
      echo "  stable samples required=${CAPACITY_HOST_LOAD_STABLE_SAMPLES}, observed=${HOST_LOAD_PREFLIGHT_SAMPLES}" >&2
      exit 2
    fi
    if ! awk -v load="$load_one_minute" -v cpus="$cpu_count" \
        -v limit="$CAPACITY_COMPARABLE_MAX_HOST_LOAD_PER_CPU" \
        'BEGIN { exit !((load / cpus) <= limit) }'; then
      CAPACITY_ENVIRONMENT_COMPARABLE=0
    fi
    if (( sample < CAPACITY_HOST_LOAD_STABLE_SAMPLES )); then
      sleep "$CAPACITY_HOST_LOAD_SAMPLE_INTERVAL_SECONDS"
    fi
  done
}

append_pg_statement_profile() {
  if [[ "$CAPACITY_PG_STATEMENTS_PROFILE_ENABLED" != "1" ]]; then
    return
  fi
  local output_file="$LOG_DIR/pg-statement-profile.txt"
  psql_platform -P pager=off -F ' | ' -A \
    -f "$LOAD_DIR/sql/control-pg-statement-profile.sql" > "$output_file"
  {
    echo "## PostgreSQL Statement Profile"
    echo
    echo "- Source: ${output_file}"
    echo
    echo '```text'
    cat "$output_file"
    echo '```'
    echo
  } >> "$REPORT"
}

append_host_load_summary() {
  local benchmark_run_id="$1"
  local sample_file="$LOAD_DIR/target/control-plane-worker-logs/${benchmark_run_id}/pg-pressure-samples.csv"
  local cpu_count peak_load load_per_cpu
  if [[ ! -s "$sample_file" ]]; then
    echo "Host load samples are missing: ${sample_file}" >&2
    return 1
  fi
  if [[ "$(head -n 1 "$sample_file")" != *"|host_load_1m" ]]; then
    echo "Host load sample header is stale: ${sample_file}" >&2
    return 1
  fi
  cpu_count="$(host_cpu_count)"
  peak_load="$(
    awk -F '|' '
      NR > 1 && $NF ~ /^[0-9]+([.][0-9]+)?$/ && $NF > peak { peak = $NF }
      END { if (peak != "") print peak }
    ' "$sample_file"
  )"
  if [[ ! "$cpu_count" =~ ^[1-9][0-9]*$ || ! "$peak_load" =~ ^[0-9]+([.][0-9]+)?$ ]]; then
    echo "Host load samples are invalid: ${sample_file}" >&2
    return 1
  fi
  load_per_cpu="$(awk -v load="$peak_load" -v cpus="$cpu_count" 'BEGIN { printf "%.3f", load / cpus }')"
  {
    echo "## Load-Generator Host Pressure"
    echo
    echo "- Logical CPUs: ${cpu_count}"
    echo "- Peak 1-minute load: ${peak_load}"
    echo "- Peak load per CPU: ${load_per_cpu}"
    echo "- Preflight reference limit per CPU: ${CAPACITY_MAX_HOST_LOAD_PER_CPU}"
    echo "- Interpretation: runtime load includes the measured workload and is diagnostic only"
    echo
  } >> "$REPORT"
  # 运行中的 load 包含被测 Docker/JVM/PostgreSQL 自身产生的有效压力，不能据此硬判环境污染。
  # 是否允许发压只看运行前的空闲负载；运行峰值保留在报告中用于跨轮次解释。
}

storm_reached_terminal_state() {
  local storm_run_id="$1"
  local counts total terminal trigger_requests linked_terminal
  counts="$(
    psql_platform -tA -v tenant_id="$CAPACITY_TENANT_ID" \
      -v run_id="$storm_run_id" \
      -v biz_date="$BIZ_DATE" -v biz_date_cardinality="$CAPACITY_BIZ_DATE_CARDINALITY" \
      -f "$LOAD_DIR/sql/control-run-terminal-counts.sql"
  )"
  total="${counts%%|*}"
  counts="${counts#*|}"
  terminal="${counts%%|*}"
  counts="${counts#*|}"
  trigger_requests="${counts%%|*}"
  linked_terminal="${counts##*|}"
  echo "10w storm terminal evidence: instances=${terminal}/${total}, trigger_requests=${linked_terminal}/${trigger_requests}" >&2
  [[ "$total" -eq "$STORM_TOTAL_REQUESTS" \
    && "$terminal" -eq "$total" \
    && "$trigger_requests" -eq "$STORM_TOTAL_REQUESTS" \
    && "$linked_terminal" -eq "$STORM_TOTAL_REQUESTS" ]]
}

assert_no_residue() {
  local cleanup_run_id="$1"
  local remaining
  remaining="$(psql_platform -tA -v run_id="$cleanup_run_id" \
    -f "$LOAD_DIR/sql/p2-run-instance-residue-count.sql" 2>/dev/null || echo unknown)"
  remaining="${remaining//[[:space:]]/}"
  if [[ "$remaining" != "0" ]]; then
    echo "capacity cleanup left ${remaining} job_instance rows for RUN_ID=${cleanup_run_id}" >&2
    return 1
  fi
}

cleanup() {
  local rc=$?
  if [[ "$SKIP_AUTO_CLEANUP" == "1" ]]; then
    # 保留 fixture 只用于人工取证，不能遗留本地执行锁，否则后续 profile 会被永久误判为并发运行。
    release_fairness_lock
    release_capacity_lock
    echo "SKIP_AUTO_CLEANUP=1, leaving RUN_ID=${RUN_ID} data in place"
    exit "$rc"
  fi
  if [[ "$RUN_10W_STORM" == "1" && "$STORM_TERMINAL_VERIFIED" != "1" ]]; then
      # 失败或被中断时，Kafka 中可能仍有 launch 消息。先删除 trigger_request 会让这些消息在
      # orchestrator 重启后全部变成 request_not_found，并掩盖原始失败现场；保留隔离租户数据，
      # 由人工在消费排空后执行清理。
    echo "10w storm did not reach terminal verification; preserving RUN_ID=${RUN_ID}-10w data for investigation" >&2
    release_capacity_lock
  elif [[ "$RUN_10W_STORM" == "1" ]]; then
    # 负载发生器停止后，Trigger 消费者仍可能创建实例。先清理 Trigger/Outbox 源记录，
    # 再由 Worker 清理流程等待并删除这部分滞后实例。
    if ! psql_platform -v run_id="${RUN_ID}-10w" \
        -f "$LOAD_DIR/sql/cleanup-control-plane-worker.sql" >&2; then
      rc=1
    fi
    if ! RUN_ID="${RUN_ID}-10w" "$LOAD_DIR/scripts/cleanup-worker-load-data.sh" >&2; then
      rc=1
    fi
  fi
  if [[ "$RUN_10W_STORM" == "1" && "$STORM_TERMINAL_VERIFIED" == "1" && "$CAPACITY_LOCK_HELD" == "1" ]]; then
    if ! evict_capacity_config_cache >&2; then
      rc=1
    fi
    if ! psql_platform -v capacity_tenant_id="$CAPACITY_TENANT_ID" \
        -f "$LOAD_DIR/sql/cleanup-p2-capacity-policy.sql" >&2; then
      rc=1
    fi
    release_capacity_lock
  fi
  # 公平性画像直接使用 profile run id，与压力测试的 -10w 后缀分开。
  if [[ "$FAIRNESS_STARTED" == "1" ]] \
      && ! psql_platform -v run_id="$RUN_ID" -f "$LOAD_DIR/sql/cleanup-control-plane-worker.sql" >&2; then
    rc=1
  fi
  if [[ "$FAIRNESS_STARTED" == "1" && "$FAIRNESS_LOCK_HELD" == "1" ]]; then
    if ! evict_fairness_config_cache >&2; then
      rc=1
    fi
    if ! psql_platform -f "$LOAD_DIR/sql/cleanup-p2-multitenant-fairness-policy.sql" >&2; then
      rc=1
    fi
    release_fairness_lock
  fi
  if [[ "$FAIRNESS_STARTED" == "1" ]] && ! assert_no_residue "$RUN_ID"; then
    rc=1
  fi
  if [[ "$RUN_10W_STORM" == "1" && "$STORM_TERMINAL_VERIFIED" == "1" ]] \
      && ! assert_no_residue "${RUN_ID}-10w"; then
    rc=1
  fi
  exit "$rc"
}
acquire_fairness_lock() {
  # p2fa/p2fb/p2fc 是共享的短生命周期 fixture；并发 profile 的 cleanup 会误删另一轮数据。
  # 该锁只约束同一工作区的本地执行，CI 应为每个 job 使用独立 worktree / database。
  if ! mkdir "$FAIRNESS_LOCK_DIR" 2>/dev/null; then
    echo "another P2 multi-tenant fairness profile is already running: $FAIRNESS_LOCK_DIR" >&2
    return 1
  fi
  FAIRNESS_LOCK_HELD=1
}

acquire_capacity_lock() {
  if ! mkdir "$CAPACITY_LOCK_DIR" 2>/dev/null; then
    echo "another P2 capacity profile is already running: $CAPACITY_LOCK_DIR" >&2
    return 1
  fi
  CAPACITY_LOCK_HELD=1
}

release_fairness_lock() {
  if [[ "$FAIRNESS_LOCK_HELD" == "1" ]]; then
    rmdir "$FAIRNESS_LOCK_DIR" 2>/dev/null || true
    FAIRNESS_LOCK_HELD=0
  fi
}

release_capacity_lock() {
  if [[ "$CAPACITY_LOCK_HELD" == "1" ]]; then
    rmdir "$CAPACITY_LOCK_DIR" 2>/dev/null || true
    CAPACITY_LOCK_HELD=0
  fi
}

require_tooling() {
  command -v curl >/dev/null || { echo "curl is required" >&2; exit 2; }
  command -v jq >/dev/null || { echo "jq is required" >&2; exit 2; }
  command -v docker >/dev/null || { echo "docker is required" >&2; exit 2; }
  type psql >/dev/null 2>&1 || { echo "the shared PostgreSQL client wrapper is unavailable" >&2; exit 2; }
  batch_require_python
}

require_exact_storm_shape() {
  if [[ "$RUN_10W_STORM" != "1" ]]; then
    return
  fi
  if ! [[ "$STORM_TOTAL_REQUESTS" =~ ^[1-9][0-9]*$ ]]; then
    echo "STORM_TOTAL_REQUESTS must be a positive integer, got: ${STORM_TOTAL_REQUESTS}" >&2
    exit 2
  fi
  if ! [[ "$STORM_RPS" =~ ^[1-9][0-9]*$ ]]; then
    echo "STORM_RPS must be a positive integer, got: ${STORM_RPS}" >&2
    exit 2
  fi
  if ! [[ "$STORM_WAIT_SECONDS" =~ ^[1-9][0-9]*$ ]]; then
    echo "STORM_WAIT_SECONDS must be a positive integer, got: ${STORM_WAIT_SECONDS}" >&2
    exit 2
  fi
  if ! [[ "$CAPACITY_JOB_TIMEOUT_SECONDS" =~ ^[1-9][0-9]*$ ]]; then
    echo "CAPACITY_JOB_TIMEOUT_SECONDS must be a positive integer, got: ${CAPACITY_JOB_TIMEOUT_SECONDS}" >&2
    exit 2
  fi
  if ! [[ "$CAPACITY_BIZ_DATE_CARDINALITY" =~ ^[1-9][0-9]*$ ]]; then
    echo "CAPACITY_BIZ_DATE_CARDINALITY must be a positive integer, got: ${CAPACITY_BIZ_DATE_CARDINALITY}" >&2
    exit 2
  fi
  if ! [[ "$CAPACITY_TERMINAL_POLL_INTERVAL_SECONDS" =~ ^[1-9][0-9]*$ ]]; then
    echo "CAPACITY_TERMINAL_POLL_INTERVAL_SECONDS must be a positive integer, got: ${CAPACITY_TERMINAL_POLL_INTERVAL_SECONDS}" >&2
    exit 2
  fi
  if (( STORM_TOTAL_REQUESTS % STORM_RPS != 0 )); then
    echo "STORM_TOTAL_REQUESTS (${STORM_TOTAL_REQUESTS}) must be divisible by STORM_RPS (${STORM_RPS})" >&2
    echo "constant-rate injection uses whole seconds; a non-divisible shape would send more requests than declared" >&2
    exit 2
  fi
}

require_trigger_capacity_budget() {
  if [[ "$CAPACITY_REQUIRE_TRIGGER_BUDGET" != "1" ]]; then
    return
  fi
  command -v docker >/dev/null || {
    echo "docker is required to verify the local trigger capacity budget" >&2
    exit 2
  }
  local configured profiles limit pool relay
  local orchestrator_configured replica_configured
  local consumer pool_max replica_consumer replica_pool_max atomic_configured
  local waiting_batch waiting_interval replica_waiting_batch replica_waiting_interval
  local rate_limit_version claim_rate_limit report_rate_limit
  local replica_rate_limit_version replica_claim_rate_limit replica_report_rate_limit
  local atomic_concurrency atomic_max_poll_records atomic_batch_claim atomic_batch_claim_expected
  local atomic_max_concurrent atomic_task_client_base_urls
  local atomic_execution_pool atomic_topic_partitions trigger_topic_partitions
  local atomic_health atomic_registered_max_concurrent adaptive minimum metrics effective lag
  configured="$(docker inspect batch-trigger --format '{{range .Config.Env}}{{println .}}{{end}}' 2>/dev/null || true)"
  orchestrator_configured="$(docker inspect batch-orchestrator --format '{{range .Config.Env}}{{println .}}{{end}}' 2>/dev/null || true)"
  replica_configured="$(docker inspect batch-orchestrator-benchmark-replica --format '{{range .Config.Env}}{{println .}}{{end}}' 2>/dev/null || true)"
  atomic_configured="$(docker inspect batch-worker-atomic --format '{{range .Config.Env}}{{println .}}{{end}}' 2>/dev/null || true)"
  atomic_health="$(docker inspect batch-worker-atomic --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' 2>/dev/null || true)"
  profiles="$(printf '%s\n' "$configured" | sed -n 's/^SPRING_PROFILES_ACTIVE=//p' | tail -1)"
  relay="$(printf '%s\n' "$configured" | sed -n 's/^BATCH_TRIGGER_OUTBOX_MAX_PUBLISH_EVENTS_PER_SECOND=//p' | tail -1)"
  adaptive="$(printf '%s\n' "$configured" | sed -n 's/^BATCH_TRIGGER_OUTBOX_ADAPTIVE_RELEASE_ENABLED=//p' | tail -1)"
  minimum="$(printf '%s\n' "$configured" | sed -n 's/^BATCH_TRIGGER_OUTBOX_MIN_PUBLISH_EVENTS_PER_SECOND=//p' | tail -1)"
  local trigger_mgmt_port
  trigger_mgmt_port="$(printf '%s\n' "$configured" | sed -n 's/^MANAGEMENT_SERVER_PORT=//p' | tail -1)"
  trigger_mgmt_port="${trigger_mgmt_port:-${TRIGGER_PORT}}"
  if [[ -n "$configured" ]]; then
    metrics="$(docker exec batch-trigger curl --fail --silent --show-error "http://localhost:${trigger_mgmt_port}/actuator/prometheus")"
  else
    metrics="$(curl --fail --silent --show-error "http://localhost:${TRIGGER_PORT}/actuator/prometheus")"
  fi
  consumer="$(printf '%s\n' "$orchestrator_configured" | sed -n 's/^BATCH_TRIGGER_CONSUMER_CONCURRENCY=//p' | tail -1)"
  pool_max="$(printf '%s\n' "$orchestrator_configured" | sed -n 's/^BATCH_ORCHESTRATOR_PLATFORM_DB_MAX_POOL_SIZE=//p' | tail -1)"
  replica_consumer="$(printf '%s\n' "$replica_configured" | sed -n 's/^BATCH_TRIGGER_CONSUMER_CONCURRENCY=//p' | tail -1)"
  replica_pool_max="$(printf '%s\n' "$replica_configured" | sed -n 's/^BATCH_ORCHESTRATOR_PLATFORM_DB_MAX_POOL_SIZE=//p' | tail -1)"
  waiting_batch="$(printf '%s\n' "$orchestrator_configured" | sed -n 's/^BATCH_RESOURCE_SCHEDULER_WAITING_DISPATCH_BATCH_SIZE=//p' | tail -1)"
  waiting_interval="$(printf '%s\n' "$orchestrator_configured" | sed -n 's/^BATCH_RESOURCE_SCHEDULER_WAITING_DISPATCH_INTERVAL_MILLIS=//p' | tail -1)"
  replica_waiting_batch="$(printf '%s\n' "$replica_configured" | sed -n 's/^BATCH_RESOURCE_SCHEDULER_WAITING_DISPATCH_BATCH_SIZE=//p' | tail -1)"
  replica_waiting_interval="$(printf '%s\n' "$replica_configured" | sed -n 's/^BATCH_RESOURCE_SCHEDULER_WAITING_DISPATCH_INTERVAL_MILLIS=//p' | tail -1)"
  rate_limit_version="$(printf '%s\n' "$orchestrator_configured" | sed -n 's/^BATCH_RATE_LIMIT_BUCKET_CONFIGURATION_VERSION=//p' | tail -1)"
  claim_rate_limit="$(printf '%s\n' "$orchestrator_configured" | sed -n 's/^BATCH_RATE_LIMIT_MAX_CLAIM_REQUESTS_PER_TENANT_PER_MINUTE=//p' | tail -1)"
  report_rate_limit="$(printf '%s\n' "$orchestrator_configured" | sed -n 's/^BATCH_RATE_LIMIT_MAX_REPORT_REQUESTS_PER_TENANT_PER_MINUTE=//p' | tail -1)"
  replica_rate_limit_version="$(printf '%s\n' "$replica_configured" | sed -n 's/^BATCH_RATE_LIMIT_BUCKET_CONFIGURATION_VERSION=//p' | tail -1)"
  replica_claim_rate_limit="$(printf '%s\n' "$replica_configured" | sed -n 's/^BATCH_RATE_LIMIT_MAX_CLAIM_REQUESTS_PER_TENANT_PER_MINUTE=//p' | tail -1)"
  replica_report_rate_limit="$(printf '%s\n' "$replica_configured" | sed -n 's/^BATCH_RATE_LIMIT_MAX_REPORT_REQUESTS_PER_TENANT_PER_MINUTE=//p' | tail -1)"
  atomic_concurrency="$(printf '%s\n' "$atomic_configured" | sed -n 's/^BATCH_WORKER_ATOMIC_KAFKA_CONCURRENCY=//p' | tail -1)"
  atomic_max_poll_records="$(printf '%s\n' "$atomic_configured" | sed -n 's/^BATCH_WORKER_ATOMIC_KAFKA_MAX_POLL_RECORDS=//p' | tail -1)"
  atomic_batch_claim="$(printf '%s\n' "$atomic_configured" | sed -n 's/^BATCH_WORKER_BATCH_CLAIM_ENABLED=//p' | tail -1)"
  # 旧 compose 未显式传入这两个键时，运行时仍采用 application.yml 的 5/false 默认值。
  atomic_max_poll_records="${atomic_max_poll_records:-5}"
  atomic_batch_claim="${atomic_batch_claim:-false}"
  atomic_batch_claim_expected="false"
  if [[ "$CAPACITY_EXPECT_ATOMIC_BATCH_CLAIM_ENABLED" == "1" ]]; then
    atomic_batch_claim_expected="true"
  fi
  atomic_max_concurrent="$(printf '%s\n' "$atomic_configured" | sed -n 's/^BATCH_WORKER_ATOMIC_MAX_CONCURRENT_TASKS=//p' | tail -1)"
  atomic_task_client_base_urls="$(printf '%s\n' "$atomic_configured" | sed -n 's/^BATCH_WORKER_TASK_CLIENT_BASE_URLS=//p' | tail -1)"
  atomic_execution_pool="$(printf '%s\n' "$atomic_configured" | sed -n 's/^BATCH_WORKER_EXECUTION_POOL_SIZE=//p' | tail -1)"
  atomic_topic_partitions="$(docker exec "$KAFKA_CONTAINER_NAME" "$KAFKA_CONTAINER_BIN_DIR/kafka-topics.sh" \
      --bootstrap-server "$KAFKA_CONTAINER_BOOTSTRAP" \
      --describe --topic "batch.task.dispatch.atomic.node.${CAPACITY_ATOMIC_WORKER_CODE}" 2>/dev/null \
    | awk -F'PartitionCount: ' 'NF > 1 && !found { split($2, values, " "); result=values[1]; found=1 } END { print result }')"
  trigger_topic_partitions="$(docker exec "$KAFKA_CONTAINER_NAME" "$KAFKA_CONTAINER_BIN_DIR/kafka-topics.sh" \
      --bootstrap-server "$KAFKA_CONTAINER_BOOTSTRAP" \
      --describe --topic "batch.trigger.launch.v1" 2>/dev/null \
    | awk -F'PartitionCount: ' 'NF > 1 && !found { split($2, values, " "); result=values[1]; found=1 } END { print result }')"
  atomic_registered_max_concurrent="$(
    psql_platform -At -v worker_code="$CAPACITY_ATOMIC_WORKER_CODE" \
      -f "$LOAD_DIR/sql/p2-online-worker-capacity.sql"
  )"
  limit="$(printf '%s\n' "$metrics" \
    | awk '/^batch_trigger_api_launch_admission_limit / && !found { print int($2); found=1 }')"
  pool="$(printf '%s\n' "$metrics" \
    | awk '/^hikaricp_connections_max\{pool="HikariPool-1"\}/ && !found { print int($2); found=1 }')"
  effective="$(printf '%s\n' "$metrics" \
    | awk '/^batch_trigger_outbox_release_budget_limit / && !found { print int($2); found=1 }')"
  lag="$(printf '%s\n' "$metrics" \
    | awk '/^batch_trigger_launch_consumer_lag / && !found { print int($2); found=1 }')"
  if [[ ",$profiles," != *,benchmark,* \
      || "$pool" != "$CAPACITY_TRIGGER_PLATFORM_DB_POOL_SIZE" \
      || "$limit" != "$CAPACITY_TRIGGER_API_MAX_CONCURRENCY" \
      || "$relay" != "$CAPACITY_EXPECT_TRIGGER_RELAY_RATE" \
      || "$consumer" != "$CAPACITY_TRIGGER_CONSUMER_CONCURRENCY" || "$pool_max" != "50" \
      || "$replica_consumer" != "$CAPACITY_TRIGGER_CONSUMER_CONCURRENCY" || "$replica_pool_max" != "50" \
      || "$waiting_batch" != "$CAPACITY_WAITING_DISPATCH_BATCH_SIZE" \
      || "$waiting_interval" != "$CAPACITY_WAITING_DISPATCH_INTERVAL_MILLIS" \
      || "$replica_waiting_batch" != "$CAPACITY_WAITING_DISPATCH_BATCH_SIZE" \
      || "$replica_waiting_interval" != "$CAPACITY_WAITING_DISPATCH_INTERVAL_MILLIS" \
      || "$rate_limit_version" != "$CAPACITY_EXPECT_RATE_LIMIT_CONFIGURATION_VERSION" \
      || "$claim_rate_limit" != "$CAPACITY_EXPECT_CLAIM_RATE_LIMIT_PER_MINUTE" \
      || "$report_rate_limit" != "$CAPACITY_EXPECT_REPORT_RATE_LIMIT_PER_MINUTE" \
      || "$replica_rate_limit_version" != "$CAPACITY_EXPECT_RATE_LIMIT_CONFIGURATION_VERSION" \
      || "$replica_claim_rate_limit" != "$CAPACITY_EXPECT_CLAIM_RATE_LIMIT_PER_MINUTE" \
      || "$replica_report_rate_limit" != "$CAPACITY_EXPECT_REPORT_RATE_LIMIT_PER_MINUTE" \
      || "$atomic_concurrency" != "$CAPACITY_ATOMIC_CONCURRENCY" \
      || "$atomic_max_poll_records" != "$CAPACITY_ATOMIC_MAX_POLL_RECORDS" \
      || "$atomic_batch_claim" != "$atomic_batch_claim_expected" \
      || "$atomic_max_concurrent" != "$CAPACITY_ATOMIC_MAX_CONCURRENT_TASKS" \
      || "$atomic_task_client_base_urls" != "$CAPACITY_ATOMIC_TASK_CLIENT_BASE_URLS" \
      || "$atomic_execution_pool" != "$CAPACITY_ATOMIC_MAX_CONCURRENT_TASKS" \
      || "$atomic_topic_partitions" != "$CAPACITY_ATOMIC_DISPATCH_PARTITIONS" \
      || "$trigger_topic_partitions" != "$CAPACITY_TRIGGER_LAUNCH_PARTITIONS" \
      || "$atomic_registered_max_concurrent" != "$CAPACITY_ATOMIC_MAX_CONCURRENT_TASKS" \
      || "$atomic_health" != "healthy" ]]; then
    echo "trigger benchmark profile is not active or its capacity budget does not match; restart before P2:" >&2
    echo "  required: profiles include benchmark, admission=${CAPACITY_TRIGGER_API_MAX_CONCURRENCY}, pool=${CAPACITY_TRIGGER_PLATFORM_DB_POOL_SIZE}, reserve=8, relay=${CAPACITY_EXPECT_TRIGGER_RELAY_RATE}, launch partitions=${CAPACITY_TRIGGER_LAUNCH_PARTITIONS}, two orchestrators each consumers=${CAPACITY_TRIGGER_CONSUMER_CONCURRENCY}/db pool=50/waiting=${CAPACITY_WAITING_DISPATCH_BATCH_SIZE}@${CAPACITY_WAITING_DISPATCH_INTERVAL_MILLIS}ms/rate-limit-v${CAPACITY_EXPECT_RATE_LIMIT_CONFIGURATION_VERSION}/claim=${CAPACITY_EXPECT_CLAIM_RATE_LIMIT_PER_MINUTE}/report=${CAPACITY_EXPECT_REPORT_RATE_LIMIT_PER_MINUTE}, atomic consumers=${CAPACITY_ATOMIC_CONCURRENCY}/max-poll=${CAPACITY_ATOMIC_MAX_POLL_RECORDS}/batch-claim=${atomic_batch_claim_expected}/permits=${CAPACITY_ATOMIC_MAX_CONCURRENT_TASKS}/registered-capacity=${CAPACITY_ATOMIC_MAX_CONCURRENT_TASKS}/partitions=${CAPACITY_ATOMIC_DISPATCH_PARTITIONS}/task-client=${CAPACITY_ATOMIC_TASK_CLIENT_BASE_URLS}" >&2
    echo "  actual: profiles=${profiles:-missing} admission=${limit:-missing} pool=${pool:-missing} relay=${relay:-missing} launch partitions=${trigger_topic_partitions:-missing}, primary consumers=${consumer:-missing}/pool=${pool_max:-missing}/waiting=${waiting_batch:-missing}@${waiting_interval:-missing}ms/rate-limit-v${rate_limit_version:-missing}/claim=${claim_rate_limit:-missing}/report=${report_rate_limit:-missing} replica consumers=${replica_consumer:-missing}/pool=${replica_pool_max:-missing}/waiting=${replica_waiting_batch:-missing}@${replica_waiting_interval:-missing}ms/rate-limit-v${replica_rate_limit_version:-missing}/claim=${replica_claim_rate_limit:-missing}/report=${replica_report_rate_limit:-missing} atomic health=${atomic_health:-missing}/consumers=${atomic_concurrency:-missing}/max-poll=${atomic_max_poll_records:-missing}/batch-claim=${atomic_batch_claim:-false}/permits=${atomic_max_concurrent:-missing}/registered-capacity=${atomic_registered_max_concurrent:-missing}/pool=${atomic_execution_pool:-missing}/partitions=${atomic_topic_partitions:-missing}/task-client=${atomic_task_client_base_urls:-missing}" >&2
    echo "  start: COMPOSE_BENCHMARK=1 ./scripts/docker/up-apps.sh trigger orchestrator orchestrator-benchmark-replica worker-atomic" >&2
    exit 2
  fi
  if [[ "$CAPACITY_EXPECT_TRIGGER_ADAPTIVE_RELEASE" == "1" ]]; then
    if [[ "$adaptive" != "true" \
      || ! "$minimum" =~ ^[1-9][0-9]*$ \
      || ! "$effective" =~ ^[1-9][0-9]*$ \
      || ! "$lag" =~ ^-?[0-9]+$ \
      || "$effective" -lt "$minimum" \
      || "$effective" -gt "$relay" ]]; then
      echo "trigger adaptive release is not active or its metrics are invalid:" >&2
      echo "  required: adaptive=true, min <= effective <= max, lag metric present" >&2
      echo "  actual: adaptive=${adaptive:-missing} min=${minimum:-missing} effective=${effective:-missing} max=${relay:-missing} lag=${lag:-missing}" >&2
      echo "  restart with BATCH_TRIGGER_OUTBOX_ADAPTIVE_RELEASE_ENABLED=true" >&2
      exit 2
    fi
  elif [[ "$adaptive" == "true" ]]; then
    echo "trigger adaptive release is enabled but CAPACITY_EXPECT_TRIGGER_ADAPTIVE_RELEASE is not 1" >&2
    echo "set CAPACITY_EXPECT_TRIGGER_ADAPTIVE_RELEASE=1 to make the measured mode explicit" >&2
    exit 2
  fi
}

require_empty_trigger_lag() {
  if [[ "$CAPACITY_REQUIRE_EMPTY_TRIGGER_LAG" != "1" ]]; then
    return
  fi
  command -v docker >/dev/null || {
    echo "docker is required to verify trigger consumer lag before P2" >&2
    exit 2
  }
  local lag_stats assigned_partitions lag
  lag_stats="$(docker exec "$KAFKA_CONTAINER_NAME" "$KAFKA_CONTAINER_BIN_DIR/kafka-consumer-groups.sh" \
      --bootstrap-server "$KAFKA_CONTAINER_BOOTSTRAP" \
      --describe --group orchestrator-trigger-launch 2>/dev/null \
    | awk '$2 == "batch.trigger.launch.v1" && $3 ~ /^[0-9]+$/ {
        partitions[$3] = 1
        if ($6 ~ /^[0-9]+$/) total_lag += $6
      }
      END {
        for (partition in partitions) partition_count++
        print partition_count + 0 "|" total_lag + 0
      }')"
  assigned_partitions="${lag_stats%%|*}"
  lag="${lag_stats##*|}"
  if [[ -z "$lag_stats" || ! "$assigned_partitions" =~ ^[0-9]+$ || ! "$lag" =~ ^[0-9]+$ ]]; then
    echo "cannot inspect orchestrator-trigger-launch lag; drain or verify Kafka before P2" >&2
    exit 2
  fi
  if [[ "$assigned_partitions" != "$CAPACITY_TRIGGER_LAUNCH_PARTITIONS" ]]; then
    echo "orchestrator-trigger-launch owns ${assigned_partitions}/${CAPACITY_TRIGGER_LAUNCH_PARTITIONS} partitions" >&2
    echo "restart every orchestrator consumer after increasing topic partitions, then rerun the profile" >&2
    exit 2
  fi
  if [[ "$lag" != "0" ]]; then
    echo "trigger launch consumer lag is ${lag}; drain it before P2 to keep the profile isolated" >&2
    exit 2
  fi
}

require_capacity_tenant_runtime_clean() {
  if [[ "$CAPACITY_ISOLATED_TENANT_ENABLED" != "1" ]]; then
    return
  fi
  local counts total
  counts="$(
    psql_platform -tA -v capacity_tenant_id="$CAPACITY_TENANT_ID" \
      -f "$LOAD_DIR/sql/p2-capacity-tenant-runtime-counts.sql"
  )"
  total="$(printf '%s\n' "$counts" | awk -F'|' '{ total = 0; for (i = 1; i <= NF; i++) total += $i; print total }')"
  if [[ "$total" != "0" ]]; then
    echo "capacity tenant ${CAPACITY_TENANT_ID} contains runtime residue: job_instance|trigger_request|outbox_event|result_version|job_instance_ledger|outbox_ledger=${counts}" >&2
    echo "clean or preserve the previous failed profile explicitly before starting a comparable run" >&2
    return 1
  fi
}

capture_kafka_stability_baseline() {
  local health
  health="$(docker inspect "$KAFKA_CONTAINER_NAME" \
    --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' 2>/dev/null || true)"
  KAFKA_RESTART_COUNT_BEFORE="$(docker inspect "$KAFKA_CONTAINER_NAME" \
    --format '{{.RestartCount}}' 2>/dev/null || true)"
  KAFKA_PROFILE_STARTED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  if [[ "$health" != "healthy" || ! "$KAFKA_RESTART_COUNT_BEFORE" =~ ^[0-9]+$ ]]; then
    echo "Kafka must be healthy before the capacity profile: container=${KAFKA_CONTAINER_NAME}, health=${health:-missing}, restarts=${KAFKA_RESTART_COUNT_BEFORE:-missing}" >&2
    exit 2
  fi
}

capture_application_stability_baseline() {
  local container health restart_count
  APPLICATION_RESTART_COUNTS_BEFORE=()
  for container in "${APPLICATION_STABILITY_CONTAINERS[@]}"; do
    health="$(docker inspect "$container" \
      --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' 2>/dev/null || true)"
    restart_count="$(docker inspect "$container" --format '{{.RestartCount}}' 2>/dev/null || true)"
    if [[ "$health" != "healthy" || ! "$restart_count" =~ ^[0-9]+$ ]]; then
      echo "Application container must be healthy before the capacity profile: container=${container}, health=${health:-missing}, restarts=${restart_count:-missing}" >&2
      exit 2
    fi
    APPLICATION_RESTART_COUNTS_BEFORE+=("$restart_count")
  done
}

verify_application_stability() {
  local index container health restart_count_before restart_count_after stable=1
  {
    echo "## Application Container Stability"
    echo
    echo "| Container | Health after | Restarts before | Restarts after | Stable |"
    echo "|---|---|---:|---:|---|"
    for index in "${!APPLICATION_STABILITY_CONTAINERS[@]}"; do
      container="${APPLICATION_STABILITY_CONTAINERS[$index]}"
      restart_count_before="${APPLICATION_RESTART_COUNTS_BEFORE[$index]}"
      health="$(docker inspect "$container" \
        --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' 2>/dev/null || true)"
      restart_count_after="$(docker inspect "$container" --format '{{.RestartCount}}' 2>/dev/null || true)"
      if [[ "$health" == "healthy" && "$restart_count_after" =~ ^[0-9]+$ \
          && "$restart_count_after" == "$restart_count_before" ]]; then
        echo "| ${container} | ${health} | ${restart_count_before} | ${restart_count_after} | yes |"
      else
        echo "| ${container} | ${health:-missing} | ${restart_count_before} | ${restart_count_after:-missing} | no |"
        stable=0
      fi
    done
    echo
  } >> "$REPORT"
  [[ "$stable" == "1" ]]
}

verify_kafka_stability() {
  local health restart_count_after stable instability_log instability_events
  health="$(docker inspect "$KAFKA_CONTAINER_NAME" \
    --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' 2>/dev/null || true)"
  restart_count_after="$(docker inspect "$KAFKA_CONTAINER_NAME" \
    --format '{{.RestartCount}}' 2>/dev/null || true)"
  instability_log="$LOG_DIR/kafka-instability.log"
  docker logs --since "$KAFKA_PROFILE_STARTED_AT" "$KAFKA_CONTAINER_NAME" 2>&1 \
    | grep -E 'Unable to send a heartbeat because the RPC got timed out|NotLeaderOrFollowerException|NOT_LEADER_OR_FOLLOWER|This is not the correct coordinator|Renouncing .*leadership|broker.*fenced|fenced.*broker' \
    > "$instability_log" || true
  instability_events="$(wc -l < "$instability_log" | tr -d '[:space:]')"
  stable="no"
  if [[ "$health" == "healthy" \
      && "$restart_count_after" =~ ^[0-9]+$ \
      && "$restart_count_after" == "$KAFKA_RESTART_COUNT_BEFORE" \
      && "$instability_events" == "0" ]]; then
    stable="yes"
  fi
  {
    echo "## Kafka Stability"
    echo
    echo "- Container: ${KAFKA_CONTAINER_NAME}"
    echo "- Restart count before: ${KAFKA_RESTART_COUNT_BEFORE}"
    echo "- Restart count after: ${restart_count_after:-unknown}"
    echo "- Final health: ${health:-unknown}"
    echo "- Broker instability events: ${instability_events}"
    echo "- Instability evidence: ${instability_log}"
    echo "- Stable during profile: ${stable}"
    echo
  } >> "$REPORT"
  if [[ "$stable" != "yes" ]]; then
    echo "Kafka restarted, became unhealthy, or lost broker/controller leadership during the capacity profile; the result is invalid" >&2
    return 1
  fi
}

evict_fairness_config_cache() {
  local tenant_id workflow_id workflow_code
  for tenant_id in p2fa p2fb p2fc; do
    workflow_id="$(resolve_single_job_workflow_id "$tenant_id" atomic_sql_demo)"
    workflow_code="$(psql_platform -At -v tenant_id="$tenant_id" -v workflow_id="$workflow_id" \
      -f "$ROOT_DIR/scripts/sim/sql/select-workflow-code-by-id.sql")"
    curl --fail --silent --show-error --request POST \
      "${CONSOLE_BASE_URL}/api/console/ops/cache/evict-job-definition?tenantId=${tenant_id}&jobCode=atomic_sql_demo" \
      >/dev/null
    curl --fail --silent --show-error --request POST \
      "${CONSOLE_BASE_URL}/api/console/ops/cache/evict-workflow-definition?tenantId=${tenant_id}&workflowCode=${workflow_code}" \
      >/dev/null
    curl --fail --silent --show-error --request POST \
      "${CONSOLE_BASE_URL}/api/console/ops/cache/evict-quota-policies?tenantId=${tenant_id}" \
      >/dev/null
  done
}

evict_capacity_config_cache() {
  local workflow_id workflow_code
  workflow_id="$(resolve_single_job_workflow_id "$CAPACITY_TENANT_ID" atomic_sql_demo)"
  workflow_code="$(psql_platform -At -v tenant_id="$CAPACITY_TENANT_ID" -v workflow_id="$workflow_id" \
    -f "$ROOT_DIR/scripts/sim/sql/select-workflow-code-by-id.sql")"
  curl --fail --silent --show-error --request POST \
    "${CONSOLE_BASE_URL}/api/console/ops/cache/evict-job-definition?tenantId=${CAPACITY_TENANT_ID}&jobCode=atomic_sql_demo" \
    >/dev/null
  curl --fail --silent --show-error --request POST \
    "${CONSOLE_BASE_URL}/api/console/ops/cache/evict-workflow-definition?tenantId=${CAPACITY_TENANT_ID}&workflowCode=${workflow_code}" \
    >/dev/null
  curl --fail --silent --show-error --request POST \
    "${CONSOLE_BASE_URL}/api/console/ops/cache/evict-quota-policies?tenantId=${CAPACITY_TENANT_ID}" \
    >/dev/null
}

write_report_header() {
  local database_observability_state statement_track track_io_timing synchronous_commit
  local wal_compression max_wal_size checkpoint_timeout checkpoint_completion_target
  local cpu_count host_load git_revision
  local container container_revision
  database_observability_state="$(psql_platform -tA -F '|' -f "$LOAD_DIR/sql/capture-pg-capacity-settings.sql")"
  IFS='|' read -r statement_track track_io_timing synchronous_commit wal_compression \
    max_wal_size checkpoint_timeout checkpoint_completion_target <<< "$database_observability_state"
  cpu_count="$(host_cpu_count)"
  host_load="$(uptime 2>/dev/null | sed 's/^[[:space:]]*//' || echo unavailable)"
  git_revision="$(git -C "$ROOT_DIR" rev-parse HEAD 2>/dev/null || echo unavailable)"
  {
    echo "# P2 Worker Capacity Profile - ${RUN_ID}"
    echo
    echo "- Time UTC start: ${RUN_STARTED_AT}"
    echo "- Capacity runtime profile: ${CAPACITY_RUNTIME_PROFILE}"
    echo "- Logs: ${LOG_DIR}"
    echo "- Auto cleanup: $([[ "$SKIP_AUTO_CLEANUP" == "1" ]] && echo disabled || echo enabled)"
    echo "- Strict capacity validation: $([[ "$CAPACITY_STRICT" == "1" ]] && echo enabled || echo disabled)"
    echo "- Maximum failed request rate: ${CAPACITY_MAX_ERROR_PCT}%"
    echo "- Capacity write p95 budget: ${CAPACITY_WRITE_P95_MS}ms"
    echo "- Capacity window deadline: ${CAPACITY_WINDOW_DEADLINE:-<unset>}"
    echo "- Capacity job hard timeout: ${CAPACITY_JOB_TIMEOUT_SECONDS}s"
    echo "- PostgreSQL pressure sample interval: ${PG_SAMPLE_INTERVAL_SECONDS}s"
    echo "- PostgreSQL statement report: $([[ "$CAPACITY_PG_STATEMENTS_PROFILE_ENABLED" == "1" ]] && echo enabled || echo disabled)"
    echo "- PostgreSQL runtime tracking: pg_stat_statements.track=${statement_track}, track_io_timing=${track_io_timing}"
    echo "- PostgreSQL durability/WAL: synchronous_commit=${synchronous_commit}, wal_compression=${wal_compression}, max_wal_size=${max_wal_size}, checkpoint_timeout=${checkpoint_timeout}, checkpoint_completion_target=${checkpoint_completion_target}"
    echo "- Orchestrator rate-limit contract: configuration-version=${CAPACITY_EXPECT_RATE_LIMIT_CONFIGURATION_VERSION}, claim=${CAPACITY_EXPECT_CLAIM_RATE_LIMIT_PER_MINUTE}/min, report=${CAPACITY_EXPECT_REPORT_RATE_LIMIT_PER_MINUTE}/min"
    echo "- Git revision: ${git_revision}"
    echo "- Expected application image revision: ${CAPACITY_EXPECT_APP_IMAGE_REVISION}"
    echo "- Atomic task-control endpoints: ${CAPACITY_ATOMIC_TASK_CLIENT_BASE_URLS}"
    echo "- Docker environment signature: ${DOCKER_ENVIRONMENT_SIGNATURE}"
    echo "- Load-generator environment signature: ${LOAD_GENERATOR_ENVIRONMENT_SIGNATURE}"
    echo "- Running container signature: ${RUNNING_CONTAINER_SIGNATURE}"
    echo "- Docker capacity class: ${CAPACITY_EXPECT_DOCKER_CPUS} CPU, ${CAPACITY_MIN_DOCKER_MEMORY_BYTES}..${CAPACITY_MAX_DOCKER_MEMORY_BYTES} bytes"
    echo "- Minimum PostgreSQL data-volume free space: ${CAPACITY_MIN_PG_DATA_FREE_KIB} KiB"
    echo "- Load-generator host CPUs: ${cpu_count}"
    echo "- Preflight host load samples: ${HOST_LOAD_PREFLIGHT_SAMPLES}"
    echo "- Standard-baseline comparable: $([[ "$CAPACITY_ENVIRONMENT_COMPARABLE" == "1" ]] && echo yes || echo no)"
    echo "- Comparable host-load limit per CPU: ${CAPACITY_COMPARABLE_MAX_HOST_LOAD_PER_CPU}"
    echo "- Load-generator host load snapshot: ${host_load}"
    for container in batch-trigger "${ORCHESTRATOR_CONTAINERS[@]}" batch-worker-atomic "$KAFKA_CONTAINER_NAME" "$PG_CONTAINER_NAME"; do
      container_revision="$(docker inspect "$container" --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' 2>/dev/null || true)"
      echo "- Container image ${container}: $(docker inspect "$container" --format '{{.Image}}' 2>/dev/null || echo unavailable), revision=${container_revision:-unavailable}"
    done
    echo "- Result business-key cardinality: ${CAPACITY_BIZ_DATE_CARDINALITY}"
    echo "- Terminal polling interval: ${CAPACITY_TERMINAL_POLL_INTERVAL_SECONDS}s"
    echo "- Post-prepare settle seconds: $STORM_POST_PREPARE_SETTLE_SECONDS"
    echo "- Trigger adaptive release expected: $([[ "$CAPACITY_EXPECT_TRIGGER_ADAPTIVE_RELEASE" == "1" ]] && echo enabled || echo disabled)"
    echo "- Kafka restart count before: ${KAFKA_RESTART_COUNT_BEFORE}"
    for index in "${!APPLICATION_STABILITY_CONTAINERS[@]}"; do
      echo "- Container restart count before ${APPLICATION_STABILITY_CONTAINERS[$index]}: ${APPLICATION_RESTART_COUNTS_BEFORE[$index]}"
    done
    echo
  } > "$REPORT"
}

append_sql_summary() {
  local title="$1"
  local run_id="$2"
  {
    echo "## ${title}"
    echo
    echo '```text'
    psql_platform -P pager=off -F ' | ' -A \
      -v run_id="$run_id" \
      -f "$LOAD_DIR/sql/p2-run-instance-summary.sql"
    echo '```'
    echo
    echo '```text'
    psql_platform -P pager=off -F ' | ' -A \
      -v run_id="$run_id" \
      -f "$LOAD_DIR/sql/p2-run-task-summary.sql"
    echo '```'
    echo
    echo '```text'
    psql_platform -P pager=off -F ' | ' -A \
      -v run_id="$run_id" \
      -v tenant_id="$CAPACITY_TENANT_ID" \
      -v biz_date="$BIZ_DATE" \
      -v biz_date_cardinality="$CAPACITY_BIZ_DATE_CARDINALITY" \
      -v deadline="$CAPACITY_WINDOW_DEADLINE" \
      -f "$LOAD_DIR/sql/p2-run-end-to-end-summary.sql"
    echo '```'
    echo
  } >> "$REPORT"
}

capture_trigger_partition_offsets() {
  local stage="$1"
  docker exec "$KAFKA_CONTAINER_NAME" "$KAFKA_CONTAINER_BIN_DIR/kafka-get-offsets.sh" \
    --bootstrap-server "$KAFKA_CONTAINER_BOOTSTRAP" \
    --topic batch.trigger.launch.v1 \
    --time -1 \
    | sort -t: -k2,2n > "$LOG_DIR/trigger-launch-offsets-${stage}.txt"
}

append_trigger_partition_summary() {
  local before_file="$LOG_DIR/trigger-launch-offsets-before.txt"
  local after_file="$LOG_DIR/trigger-launch-offsets-after.txt"
  local active_partitions
  active_partitions="$(awk -F: '
    FNR == NR { before[$2] = $3; next }
    { if (($3 - before[$2]) > 0) active++ }
    END { print active + 0 }
  ' "$before_file" "$after_file")"
  {
    echo "## Trigger Launch Partition Distribution"
    echo
    echo "- Active partitions: ${active_partitions}/${CAPACITY_TRIGGER_LAUNCH_PARTITIONS}"
    echo
    echo "| Partition | Message delta |"
    echo "|---:|---:|"
    awk -F: '
      FNR == NR { before[$2] = $3; next }
      { printf "| %s | %.0f |\n", $2, $3 - before[$2] }
    ' "$before_file" "$after_file"
    echo
  } >> "$REPORT"
  if [[ "$active_partitions" -lt "$CAPACITY_TRIGGER_LAUNCH_PARTITIONS" ]]; then
    echo "trigger producer used only ${active_partitions}/${CAPACITY_TRIGGER_LAUNCH_PARTITIONS} launch partitions; restart the producer after topic topology changes and rerun" >&2
    return 1
  fi
}

capture_launch_phase_metrics() {
  local stage="$1"
  local container output_file
  for container in "${ORCHESTRATOR_CONTAINERS[@]}"; do
    output_file="$LOG_DIR/${container}-launch-phase-${stage}.prom"
    if ! docker exec "$container" curl --fail --silent --show-error \
        "http://localhost:${ORCHESTRATOR_PORT}/actuator/prometheus" \
        | grep '^batch_orchestrator_launch_phase_duration_' > "$output_file"; then
      echo "cannot capture launch phase metrics from ${container} at ${stage}" >&2
      return 1
    fi
  done
}

capture_task_claim_metrics() {
  local stage="$1"
  local container output_file
  for container in "${ORCHESTRATOR_CONTAINERS[@]}"; do
    output_file="$LOG_DIR/${container}-task-claim-${stage}.prom"
    docker exec "$container" curl --fail --silent --show-error \
      "http://localhost:${ORCHESTRATOR_PORT}/actuator/prometheus" \
      | grep -E '^batch_task_(claim_duration_seconds_count|batch_claim_size_(count|sum))|^http_server_requests_seconds_count\{.*uri="/internal/tasks/\{taskId\}/report"' \
      > "$output_file" || true
  done
}

append_task_claim_metric_summary() {
  local container before_file after_file
  {
    echo "## Worker Claim Request Metrics"
    echo
    echo "| Instance | Single claim calls | Batch claim calls | Batch claim items | Report calls | Effective batch size |"
    echo "|---|---:|---:|---:|---:|---:|"
    for container in "${ORCHESTRATOR_CONTAINERS[@]}"; do
      before_file="$LOG_DIR/${container}-task-claim-before.prom"
      after_file="$LOG_DIR/${container}-task-claim-after.prom"
      awk -v container="$container" '
        function metric_value(line, value_parts, part_count) {
          part_count = split(line, value_parts, " ")
          return value_parts[part_count] + 0
        }
        FILENAME == ARGV[1] {
          if ($0 ~ /^batch_task_claim_duration_seconds_count/ && $0 ~ /method="claim"/) {
            before_single += metric_value($0)
          } else if ($0 ~ /^batch_task_batch_claim_size_count/) {
            before_batch_calls += metric_value($0)
          } else if ($0 ~ /^batch_task_batch_claim_size_sum/) {
            before_batch_items += metric_value($0)
          } else if ($0 ~ /^http_server_requests_seconds_count/ && $0 ~ /uri="\/internal\/tasks\/.*\/report"/) {
            before_report_calls += metric_value($0)
          }
          next
        }
        {
          if ($0 ~ /^batch_task_claim_duration_seconds_count/ && $0 ~ /method="claim"/) {
            after_single += metric_value($0)
          } else if ($0 ~ /^batch_task_batch_claim_size_count/) {
            after_batch_calls += metric_value($0)
          } else if ($0 ~ /^batch_task_batch_claim_size_sum/) {
            after_batch_items += metric_value($0)
          } else if ($0 ~ /^http_server_requests_seconds_count/ && $0 ~ /uri="\/internal\/tasks\/.*\/report"/) {
            after_report_calls += metric_value($0)
          }
        }
        END {
          single_delta = after_single - before_single
          batch_calls_delta = after_batch_calls - before_batch_calls
          batch_items_delta = after_batch_items - before_batch_items
          report_calls_delta = after_report_calls - before_report_calls
          effective = batch_calls_delta > 0 ? batch_items_delta / batch_calls_delta : 0
          printf "| %s | %.0f | %.0f | %.0f | %.0f | %.2f |\n", container, single_delta, batch_calls_delta, batch_items_delta, report_calls_delta, effective
        }
      ' "$before_file" "$after_file"
    done
    echo
  } >> "$REPORT"
}

capture_trigger_admission_metrics() {
  local stage="$1"
  local configured trigger_mgmt_port output_file
  output_file="$LOG_DIR/batch-trigger-admission-${stage}.prom"
  configured="$(docker inspect batch-trigger --format '{{range .Config.Env}}{{println .}}{{end}}' 2>/dev/null || true)"
  trigger_mgmt_port="$(printf '%s\n' "$configured" | sed -n 's/^MANAGEMENT_SERVER_PORT=//p' | tail -1)"
  trigger_mgmt_port="${trigger_mgmt_port:-${TRIGGER_PORT}}"
  if [[ -n "$configured" ]]; then
    docker exec batch-trigger curl --fail --silent --show-error \
      "http://localhost:${trigger_mgmt_port}/actuator/prometheus" \
      | grep '^batch_trigger_api_launch_admission_' > "$output_file" || true
  else
    curl --fail --silent --show-error "http://localhost:${TRIGGER_PORT}/actuator/prometheus" \
      | grep '^batch_trigger_api_launch_admission_' > "$output_file" || true
  fi
}

append_trigger_admission_metric_summary() {
  local before_file="$LOG_DIR/batch-trigger-admission-before.prom"
  local after_file="$LOG_DIR/batch-trigger-admission-after.prom"
  if [[ ! -s "$before_file" || ! -s "$after_file" ]]; then
    return 0
  fi
  {
    echo "## Trigger Admission Guard Metrics"
    echo
    echo "| Rejected total | Queue full | Queue timeout | Interrupted | Queue wait samples | Avg queue wait | Limit (before -> after) |"
    echo "|---:|---:|---:|---:|---:|---:|---|"
    awk '
      function metric_value(line, parts, n) {
        n = split(line, parts, " ")
        return parts[n] + 0
      }
      FILENAME == ARGV[1] {
        if ($1 ~ /^batch_trigger_api_launch_admission_rejected_total/) b_rej = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_queue_full_rejected_total/) b_full = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_queue_timeout_rejected_total/) b_timeout = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_interrupted_rejected_total/) b_int = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_wait_duration_seconds_count/) b_wcnt = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_wait_duration_seconds_sum/) b_wsum = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_limit/) b_lim = metric_value($0)
        next
      }
      {
        if ($1 ~ /^batch_trigger_api_launch_admission_rejected_total/) a_rej = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_queue_full_rejected_total/) a_full = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_queue_timeout_rejected_total/) a_timeout = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_interrupted_rejected_total/) a_int = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_wait_duration_seconds_count/) a_wcnt = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_wait_duration_seconds_sum/) a_wsum = metric_value($0)
        else if ($1 ~ /^batch_trigger_api_launch_admission_limit/) a_lim = metric_value($0)
      }
      END {
        wcnt = a_wcnt - b_wcnt
        wsum = a_wsum - b_wsum
        avg_ms = wcnt > 0 ? (wsum * 1000 / wcnt) : 0
        printf "| %.0f | %.0f | %.0f | %.0f | %.0f | %.3f ms | %.0f -> %.0f |\n",
          a_rej - b_rej, a_full - b_full, a_timeout - b_timeout, a_int - b_int, wcnt, avg_ms, b_lim, a_lim
      }
    ' "$before_file" "$after_file"
    echo
  } >> "$REPORT"
}

append_launch_phase_metric_summary() {
  local container before_file after_file
  {
    echo "## Orchestrator Launch Phase Metrics"
    echo
    echo "| Instance | Scope | Phase | Count delta | Average duration |"
    echo "|---|---|---|---:|---:|"
    for container in "${ORCHESTRATOR_CONTAINERS[@]}"; do
      before_file="$LOG_DIR/${container}-launch-phase-before.prom"
      after_file="$LOG_DIR/${container}-launch-phase-after.prom"
      awk -v container="$container" '
        function phase_of(line, match_start, match_text) {
          match_start = match(line, /phase="[^"]+"/)
          if (match_start == 0) {
            return "unknown"
          }
          match_text = substr(line, RSTART + 7, RLENGTH - 8)
          return match_text
        }
        FILENAME == ARGV[1] {
          phase = phase_of($1)
          if ($1 ~ /_count\{/) {
            before_count[phase] = $2
          } else if ($1 ~ /_sum\{/) {
            before_sum[phase] = $2
          }
          next
        }
        {
          phase = phase_of($1)
          if ($1 ~ /_count\{/) {
            after_count[phase] = $2
          } else if ($1 ~ /_sum\{/) {
            after_sum[phase] = $2
          }
        }
        END {
          split("workflow_root_launch workflow_root_validation workflow_root_admit_transaction workflow_root_initial_dispatch workflow_root_finalize validation prepare_transaction dispatch_transaction plan_build resource_schedule dispatch_materialize instance_transition", phases, " ")
          scope["workflow_root_launch"] = "workflow_root_total"
          scope["workflow_root_validation"] = "workflow_root_stage"
          scope["workflow_root_admit_transaction"] = "workflow_root_stage"
          scope["workflow_root_initial_dispatch"] = "workflow_root_stage"
          scope["workflow_root_finalize"] = "workflow_root_stage"
          scope["validation"] = "child_job_stage"
          scope["prepare_transaction"] = "child_job_stage"
          scope["dispatch_transaction"] = "child_job_stage"
          scope["plan_build"] = "dispatch_substage"
          scope["resource_schedule"] = "dispatch_substage"
          scope["dispatch_materialize"] = "dispatch_substage"
          scope["instance_transition"] = "dispatch_substage"
          for (phase_index = 1; phase_index <= 12; phase_index++) {
            phase = phases[phase_index]
            count_delta = after_count[phase] - before_count[phase]
            sum_delta = after_sum[phase] - before_sum[phase]
            average_ms = count_delta > 0 ? (sum_delta * 1000 / count_delta) : 0
            printf "| %s | %s | %s | %.0f | %.3f ms |\n", container, scope[phase], phase, count_delta, average_ms
          }
        }
      ' "$before_file" "$after_file"
    done
    echo
  } >> "$REPORT"
}

run_10w_storm() {
  local storm_run_id="${RUN_ID}-10w"
  local storm_tenant_id="$LOAD_TEST_TENANT_ID"
  local duration minimum_timeout_seconds
  duration="$((STORM_TOTAL_REQUESTS / STORM_RPS))"
  minimum_timeout_seconds="$((duration + STORM_WAIT_SECONDS))"
  if (( CAPACITY_JOB_TIMEOUT_SECONDS < minimum_timeout_seconds )); then
    echo "CAPACITY_JOB_TIMEOUT_SECONDS (${CAPACITY_JOB_TIMEOUT_SECONDS}) must be >= traffic duration + terminal wait (${minimum_timeout_seconds})" >&2
    PROFILE_RC=1
    return
  fi
  if [[ "$CAPACITY_BIZ_DATE_CARDINALITY" == "1" && "$STORM_TOTAL_REQUESTS" -ge 1000 ]]; then
    echo "==> WARNING: business-key cardinality=1 serializes result_version writes on one advisory lock; this run is a hot-key profile, not a throughput baseline" >&2
  fi
  if [[ "$CAPACITY_ISOLATED_TENANT_ENABLED" == "1" ]]; then
    if ! acquire_capacity_lock; then
      PROFILE_RC=1
      return
    fi
    if ! require_capacity_tenant_runtime_clean; then
      PROFILE_RC=1
      return
    fi
    echo "==> prepare isolated capacity tenant=${CAPACITY_TENANT_ID} with unbounded admission policy"
    psql_platform -v capacity_tenant_id="$CAPACITY_TENANT_ID" \
      -v capacity_job_timeout_seconds="$CAPACITY_JOB_TIMEOUT_SECONDS" \
      -f "$LOAD_DIR/sql/prepare-p2-capacity-atomic.sql"
    local prepared_job_count
    prepared_job_count="$(
      psql_platform -tA -v capacity_tenant_id="$CAPACITY_TENANT_ID" \
        -v capacity_job_timeout_seconds="$CAPACITY_JOB_TIMEOUT_SECONDS" \
        -f "$LOAD_DIR/sql/verify-p2-capacity-job.sql"
    )"
    prepared_job_count="${prepared_job_count//[[:space:]]/}"
    if [[ "$prepared_job_count" != "1" ]]; then
      echo "capacity fixture preparation produced ${prepared_job_count:-0}/1 usable atomic job definitions" >&2
      PROFILE_RC=1
      return
    fi
    psql_platform -v tenant_id="$CAPACITY_TENANT_ID" -v job_code=atomic_sql_demo \
      -v fixture_tag=p2-capacity \
      -f "$ROOT_DIR/scripts/local/sql/provision-single-job-workflow.sql"
    psql_platform -v capacity_tenant_id="$CAPACITY_TENANT_ID" \
      -v max_active_runs="$CAPACITY_MAX_ACTIVE_RUNS_PER_BIZ_DATE" \
      -f "$LOAD_DIR/sql/set-p2-capacity-active-runs.sql"
    evict_capacity_config_cache
    storm_tenant_id="$CAPACITY_TENANT_ID"
  fi
  echo "==> 10w storm run_id=${storm_run_id}, tenant=${storm_tenant_id}, total=${STORM_TOTAL_REQUESTS}, rps=${STORM_RPS}, duration=${duration}s"
  if ! capture_launch_phase_metrics before; then
    PROFILE_RC=1
    return
  fi
  if ! capture_trigger_partition_offsets before; then
    PROFILE_RC=1
    return
  fi
  capture_task_claim_metrics before
  capture_trigger_admission_metrics before
  set +e
  RUN_ID="$storm_run_id" \
  LOAD_TEST_TENANT_ID="$storm_tenant_id" \
  MODULES_CSV=atomic \
  CONTROL_PLANE_MODE=parallel \
  ATOMIC_LAUNCH_RPS="$STORM_RPS" \
  TRIGGER_DURATION_SECONDS="$duration" \
  WAIT_TERMINAL_TIMEOUT_SECONDS="$STORM_WAIT_SECONDS" \
  WAIT_TERMINAL_POLL_INTERVAL_SECONDS="$CAPACITY_TERMINAL_POLL_INTERVAL_SECONDS" \
  WAIT_TERMINAL_EXPECTED_TRIGGER_REQUESTS="$STORM_TOTAL_REQUESTS" \
  WAIT_TERMINAL_ABORT_ON_STABLE_SHORTFALL=1 \
  WAIT_TERMINAL_ALLOW_PARTIAL=0 \
  POST_PREPARE_SETTLE_SECONDS="$STORM_POST_PREPARE_SETTLE_SECONDS" \
  PRE_MEASURE_CHECKPOINT_ENABLED=1 \
  RESET_PG_STATEMENTS_BEFORE_MEASURE="$CAPACITY_PG_STATEMENTS_PROFILE_ENABLED" \
  WRITE_P95_MS="$CAPACITY_WRITE_P95_MS" \
  PG_SAMPLE_INTERVAL_SECONDS="$PG_SAMPLE_INTERVAL_SECONDS" \
  BIZ_DATE_CARDINALITY="$CAPACITY_BIZ_DATE_CARDINALITY" \
  MAX_ERROR_PCT="$CAPACITY_MAX_ERROR_PCT" \
  SKIP_AUTO_CLEANUP=1 \
    "$LOAD_DIR/scripts/run-control-plane-worker-benchmark.sh" \
    | tee "$LOG_DIR/10w-storm.log"
  local rc=${PIPESTATUS[0]}
  set -e
  if ! append_host_load_summary "$storm_run_id"; then
    PROFILE_RC=1
  fi
  append_pg_statement_profile
  if ! capture_launch_phase_metrics after; then
    PROFILE_RC=1
  else
    append_launch_phase_metric_summary
  fi
  capture_task_claim_metrics after
  append_task_claim_metric_summary
  capture_trigger_admission_metrics after
  append_trigger_admission_metric_summary
  if ! capture_trigger_partition_offsets after || ! append_trigger_partition_summary; then
    PROFILE_RC=1
  fi
  echo "10w storm exit_code=${rc}" | tee "$LOG_DIR/10w-storm.exit"
  if storm_reached_terminal_state "$storm_run_id"; then
    STORM_TERMINAL_VERIFIED=1
    # Worker 基准的有界等待可能在最后一批异步结果写入前结束。保留初始快照作为延迟证据，
    # 并在终态验证后补充快照，避免报告把中间完成数当成最终容量结果。
    append_sql_summary "10w Atomic Storm (final verification)" "$storm_run_id"
  elif [[ "$CAPACITY_STRICT" == "1" ]]; then
    PROFILE_RC=1
  else
    # 未完成终态验证不是可忽略的性能阈值偏差。继续运行 fairness 会让两种负载共享
    # PostgreSQL/Kafka 并相互污染，产出的公平性和容量结果都不可用于比较。
    PROFILE_RC=1
  fi
  if [[ "$rc" -ne 0 && "$CAPACITY_STRICT" == "1" ]]; then
    PROFILE_RC=1
  fi
  append_sql_summary "10w Atomic Storm" "$storm_run_id"
}

run_fairness() {
  if ! [[ "$FAIRNESS_GROUP_SHARED_MAX_RUNNING_JOBS" =~ ^[1-9][0-9]*$ ]]; then
    echo "FAIRNESS_GROUP_SHARED_MAX_RUNNING_JOBS must be a positive integer" >&2
    PROFILE_RC=1
    return
  fi
  if ! acquire_fairness_lock; then
    PROFILE_RC=1
    return
  fi
  FAIRNESS_STARTED=1
  echo "==> prepare isolated p2fa/p2fb/p2fc atomic job definitions"
  psql_platform -v fairness_group_cap="$FAIRNESS_GROUP_SHARED_MAX_RUNNING_JOBS" \
    -f "$LOAD_DIR/sql/prepare-p2-multitenant-atomic.sql"
  local prepared_job_count
  prepared_job_count="$(psql_platform -tA -f "$LOAD_DIR/sql/verify-p2-fairness-jobs.sql")"
  prepared_job_count="${prepared_job_count//[[:space:]]/}"
  if [[ "$prepared_job_count" != "3" ]]; then
    echo "fairness fixture preparation produced ${prepared_job_count:-0}/3 usable atomic job definitions" >&2
    PROFILE_RC=1
    return
  fi
  local fairness_tenant
  for fairness_tenant in p2fa p2fb p2fc; do
    psql_platform -v tenant_id="$fairness_tenant" -v job_code=atomic_sql_demo \
      -v fixture_tag=p2-fairness \
      -f "$ROOT_DIR/scripts/local/sql/provision-single-job-workflow.sql"
  done
  echo "==> evict p2fa/p2fb/p2fc job-definition and quota-policy caches after direct SQL setup"
  evict_fairness_config_cache
  echo "==> multi-tenant fairness run_id=${RUN_ID}, total=${FAIRNESS_TOTAL_REQUESTS}, group_cap=${FAIRNESS_GROUP_SHARED_MAX_RUNNING_JOBS}, policy_weights=p2fa:3,p2fb:1,p2fc:1, launch_weights=${FAIRNESS_LAUNCH_WEIGHTS}"
  set +e
  RUN_ID="$RUN_ID" \
  FAIRNESS_TOTAL_REQUESTS="$FAIRNESS_TOTAL_REQUESTS" \
  FAIRNESS_CONCURRENCY="$FAIRNESS_CONCURRENCY" \
  FAIRNESS_LAUNCH_WEIGHTS="$FAIRNESS_LAUNCH_WEIGHTS" \
  FAIRNESS_WAIT_SECONDS="$FAIRNESS_WAIT_SECONDS" \
  FAIRNESS_MODE="$FAIRNESS_MODE" \
  TRIGGER_BASE_URL="$TRIGGER_BASE_URL" \
  ORCHESTRATOR_BASE_URL="$ORCHESTRATOR_BASE_URL" \
  INTERNAL_SECRET="$INTERNAL_SECRET" \
  BIZ_DATE="$BIZ_DATE" \
  PGHOST="$PGHOST" PGPORT="$PGPORT" PGUSER="$PGUSER" PGPASSWORD="$PGPASSWORD" PLATFORM_DB="$PLATFORM_DB" \
    "$PYTHON_BIN" "$LOAD_DIR/scripts/p2_multitenant_fairness.py" \
    | tee "$LOG_DIR/multitenant-fairness.log"
  local rc=${PIPESTATUS[0]}
  set -e
  if [[ "$rc" -ne 0 ]]; then
    PROFILE_RC=1
  fi
  append_sql_summary "Multi-Tenant Fairness" "$RUN_ID"
}

require_tooling
require_exact_storm_shape
require_supported_capacity_runtime
require_application_image_provenance
require_isolated_application_topology
require_no_host_application_listeners
require_capacity_docker_environment
require_trigger_capacity_budget
require_pg_statement_profile
require_capacity_environment_alignment
capture_kafka_stability_baseline
capture_application_stability_baseline
require_empty_trigger_lag
if [[ "$PREFLIGHT_ONLY" == "1" ]]; then
  echo "P2 capacity profile preflight passed: trigger benchmark profile and capacity budget are ready"
  echo "  docker=${DOCKER_ENVIRONMENT_SIGNATURE}"
  echo "  load-generator=${LOAD_GENERATOR_ENVIRONMENT_SIGNATURE}"
  echo "  running-containers=${RUNNING_CONTAINER_SIGNATURE}"
  echo "  host-load-samples=${HOST_LOAD_PREFLIGHT_SAMPLES}"
  echo "  standard-baseline-comparable=$([[ "$CAPACITY_ENVIRONMENT_COMPARABLE" == "1" ]] && echo yes || echo no)"
  exit 0
fi
RUN_STARTED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
write_report_header
trap cleanup EXIT

if [[ "$RUN_10W_STORM" == "1" ]]; then
  run_10w_storm
fi

if [[ "$RUN_FAIRNESS" == "1" ]]; then
  if [[ "$RUN_10W_STORM" == "1" && "$STORM_TERMINAL_VERIFIED" != "1" ]]; then
    echo "==> skip multi-tenant fairness: 10w storm did not reach terminal verification" >&2
    {
      echo "## Multi-Tenant Fairness"
      echo
      echo "- Skipped: the preceding 10w storm did not reach terminal verification."
      echo
    } >> "$REPORT"
  else
    run_fairness
  fi
fi

if ! verify_kafka_stability; then
  PROFILE_RC=1
fi
if ! verify_application_stability; then
  PROFILE_RC=1
fi

{
  echo "## Finish"
  echo
  echo "- Time UTC finish: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
} >> "$REPORT"

echo "P2 capacity profile report written: $REPORT"
exit "$PROFILE_RC"
