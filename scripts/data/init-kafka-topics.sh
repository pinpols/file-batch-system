#!/bin/sh
# 用途：初始化 Kafka topics。
# 用法：在仓库根目录执行 bash scripts/data/init-kafka-topics.sh；参数与前置环境见下方说明及所属 README。
# =========================================================
# init-kafka-topics.sh - 初始化 Kafka topics
# 说明：
# 1) 等待 Kafka 可用后创建平台需要的 topics。
# 2) 生产 / 测试 / 托管 Kafka 必须显式传入 KAFKA_BOOTSTRAP_SERVER 和 CLI 路径；
#    未传时才回退到仓库本地 Compose 默认值。
# =========================================================
#   - topic 列表: batch.task.dispatch.import,batch.task.dispatch.export,batch.task.dispatch.process,
#                batch.task.dispatch.dispatch,batch.task.dispatch.atomic,batch.task.result,
#                batch.task.retry,batch.task.dead-letter
#   - 分区数：默认全部 4；可通过 KAFKA_PARTITIONS_DISPATCH / _RESULT / _RETRY / _DEAD_LETTER 单独覆盖
#   - 副本因子：默认 1（dev）；prod 设 KAFKA_TOPIC_REPLICATION_FACTOR=3 + KAFKA_TOPIC_MIN_INSYNC_REPLICAS=2
#   - 保留期：默认不覆盖；需要环境级治理时设 KAFKA_TOPIC_RETENTION_MS 或分类型变量
#
# 使用方法（显式连接外部或本地端口）：
#   KAFKA_BOOTSTRAP_SERVER=localhost:19092 \
#   KAFKA_TOPICS=batch.task.dispatch.import,batch.task.result \
#     bash scripts/data/init-kafka-topics.sh
#
# 外部环境：
#   - 安装 Kafka CLI，并设置 KAFKA_BIN_DIR=/path/to/kafka/bin；或
#   - 直接设置 KAFKA_TOPICS_BIN=/path/to/kafka-topics.sh。
#
# 生产环境配置示例（10 实例 × 4 并发，3 节点 Kafka 集群）：
#   KAFKA_TOPIC_REPLICATION_FACTOR=3
#   KAFKA_TOPIC_MIN_INSYNC_REPLICAS=2      # ← 配 RF=3 + producer acks=all，在途事件 0 丢
#   KAFKA_PARTITIONS_DISPATCH=40
#   KAFKA_PARTITIONS_RESULT=20
#
# 副本因子 / min.insync.replicas 均可配，默认值保持 dev 单 broker 行为不变：
#   - KAFKA_TOPIC_REPLICATION_FACTOR：默认 1；prod 设 3。
#   - KAFKA_TOPIC_MIN_INSYNC_REPLICAS：默认空（不下发 topic 级 min.insync，沿用 broker 默认 1）；
#     prod 设 2，则建 topic 时随 `--config min.insync.replicas=2` 一并落地，不依赖
#     “运维记得单独在 broker 上配”。RF=1 时若设 min.insync>1 会让该 topic 无法写入，故 dev 默认留空。
#
# 副本拓扑校验（RF>1 或显式设置 min.insync 时生效）：
#   - RF 或 min.insync 不是正整数、min.insync 大于 RF → 退出码 2，不创建任何 topic。
#   - RF 大于 broker 数 → 退出码 2，不创建任何 topic。
#   - broker 数 ≥ 3 且 RF<3 或 min.insync 为空 → 输出 WARN，仍按显式配置执行。
#   - broker 数来自 kafka-broker-api-versions.sh；可用 KAFKA_BROKER_API_VERSIONS_BIN 指定，
#     缺失该 CLI 时只 WARN，不阻断。
#   - 自定义 worker 直连 topic 需写入 KAFKA_DIRECT_WORKER_TOPICS，切换步骤见
#     docs/runbook/kafka-cluster-cutover.md。
set -eu

SCRIPT_DIR=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
# shellcheck source=scripts/lib/runtime-defaults.sh
. "$SCRIPT_DIR/../lib/runtime-defaults.sh"

bootstrap_server="${KAFKA_BOOTSTRAP_SERVER:-$BATCH_DEFAULT_KAFKA_CONTAINER_BOOTSTRAP}"
kafka_container_bin_dir="${KAFKA_CONTAINER_BIN_DIR:-$BATCH_DEFAULT_KAFKA_CONTAINER_BIN_DIR}"
topic_namespace="${BATCH_KAFKA_NAMESPACE:-}"
batch_validate_kafka_namespace "$topic_namespace"
default_topics="batch.task.dispatch.import,batch.task.dispatch.export,batch.task.dispatch.process,batch.task.dispatch.dispatch,batch.task.dispatch.atomic,batch.task.result,batch.task.retry,batch.task.dead-letter,batch.trigger.launch.v1,batch.verifier.failure.v1,batch.workflow.terminal.v1,batch.job.terminal.v1"
default_direct_topics="batch.task.dispatch.import.node.import-node-1,batch.task.dispatch.export.node.export-node-1,batch.task.dispatch.process.node.process-node-1,batch.task.dispatch.dispatch.node.dispatch-node-1,batch.task.dispatch.atomic.node.atomic-node-1"
# 平台核心 topic 和内置 worker direct topic 永远必须存在。KAFKA_TOPICS 与
# KAFKA_DIRECT_WORKER_TOPICS 都只追加自定义 topic，不能因旧的 gitignored .env 覆盖而漏掉
# direct / trigger / verifier topic。direct topic 若由 broker 自动创建，会继承 broker 默认分区数，
# 导致 worker 并发预算与初始化声明不一致。
topics_csv="${default_topics},${default_direct_topics}"
if [ -n "${KAFKA_DIRECT_WORKER_TOPICS:-}" ]; then
  topics_csv="${topics_csv},${KAFKA_DIRECT_WORKER_TOPICS}"
fi
if [ -n "${KAFKA_TOPICS:-}" ]; then
  topics_csv="${topics_csv},${KAFKA_TOPICS}"
fi
default_partitions="${KAFKA_TOPIC_PARTITIONS:-4}"
replication_factor="${KAFKA_TOPIC_REPLICATION_FACTOR:-1}"
# 空 = 不下发 topic 级 min.insync.replicas（dev 默认，沿用 broker 默认）；prod 设 2。
min_insync_replicas="${KAFKA_TOPIC_MIN_INSYNC_REPLICAS:-}"
kafka_topics_bin="${KAFKA_TOPICS_BIN:-}"
if [ -z "${kafka_topics_bin}" ] && [ -n "${KAFKA_BIN_DIR:-}" ]; then
  kafka_topics_bin="${KAFKA_BIN_DIR%/}/kafka-topics.sh"
fi
if [ -z "${kafka_topics_bin}" ]; then
  if command -v kafka-topics.sh >/dev/null 2>&1; then
    kafka_topics_bin="$(command -v kafka-topics.sh)"
  else
    kafka_topics_bin="${kafka_container_bin_dir}/kafka-topics.sh"
  fi
fi
if ! command -v "${kafka_topics_bin}" >/dev/null 2>&1; then
  echo "kafka-topics.sh not found: set KAFKA_BIN_DIR or KAFKA_TOPICS_BIN" >&2
  exit 2
fi
kafka_configs_bin="${KAFKA_CONFIGS_BIN:-}"
if [ -z "${kafka_configs_bin}" ] && [ -n "${KAFKA_BIN_DIR:-}" ]; then
  kafka_configs_bin="${KAFKA_BIN_DIR%/}/kafka-configs.sh"
fi
if [ -z "${kafka_configs_bin}" ]; then
  if command -v kafka-configs.sh >/dev/null 2>&1; then
    kafka_configs_bin="$(command -v kafka-configs.sh)"
  else
    kafka_configs_bin="${kafka_container_bin_dir}/kafka-configs.sh"
  fi
fi
if ! command -v "${kafka_configs_bin}" >/dev/null 2>&1; then
  kafka_configs_bin=""
fi

# 各 topic 类型分区数（未设置则回退到 default_partitions）
partitions_dispatch="${KAFKA_PARTITIONS_DISPATCH:-${default_partitions}}"
partitions_result="${KAFKA_PARTITIONS_RESULT:-${default_partitions}}"
partitions_retry="${KAFKA_PARTITIONS_RETRY:-${default_partitions}}"
partitions_dead_letter="${KAFKA_PARTITIONS_DEAD_LETTER:-${default_partitions}}"
partitions_trigger_launch="${KAFKA_PARTITIONS_TRIGGER_LAUNCH:-12}"

# 根据 topic 名称后缀匹配分区数
resolve_partitions() {
  topic="$1"
  case "${topic}" in
    *.dispatch.import|*.dispatch.export|*.dispatch.process|*.dispatch.dispatch|*.dispatch.atomic|*.node.*)
      echo "${partitions_dispatch}" ;;
    *.task.result)
      echo "${partitions_result}" ;;
    *.task.retry)
      echo "${partitions_retry}" ;;
    *.dead-letter)
      echo "${partitions_dead_letter}" ;;
    *.trigger.launch.v1)
      echo "${partitions_trigger_launch}" ;;
    *)
      echo "${default_partitions}" ;;
  esac
}

resolve_retention_ms() {
  topic="$1"
  case "${topic}" in
    *.dispatch.import|*.dispatch.export|*.dispatch.process|*.dispatch.dispatch|*.dispatch.atomic|*.node.*)
      echo "${KAFKA_TOPIC_RETENTION_MS_DISPATCH:-${KAFKA_TOPIC_RETENTION_MS:-}}" ;;
    *.task.result)
      echo "${KAFKA_TOPIC_RETENTION_MS_RESULT:-${KAFKA_TOPIC_RETENTION_MS:-}}" ;;
    *.task.retry)
      echo "${KAFKA_TOPIC_RETENTION_MS_RETRY:-${KAFKA_TOPIC_RETENTION_MS:-}}" ;;
    *.dead-letter)
      echo "${KAFKA_TOPIC_RETENTION_MS_DEAD_LETTER:-${KAFKA_TOPIC_RETENTION_MS:-}}" ;;
    *.trigger.launch.v1)
      echo "${KAFKA_TOPIC_RETENTION_MS_TRIGGER_LAUNCH:-${KAFKA_TOPIC_RETENTION_MS:-}}" ;;
    *)
      echo "${KAFKA_TOPIC_RETENTION_MS:-}" ;;
  esac
}

kafka_command_config="${KAFKA_COMMAND_CONFIG:-${BATCH_KAFKA_COMMAND_CONFIG:-}}"
kafka_wait_timeout_seconds="${KAFKA_WAIT_TIMEOUT_SECONDS:-120}"
kafka_wait_interval_seconds="${KAFKA_WAIT_INTERVAL_SECONDS:-2}"

run_kafka_cli() {
  cli_bin="$1"
  shift
  if [ -n "${kafka_command_config}" ]; then
    "${cli_bin}" --bootstrap-server "${bootstrap_server}" --command-config "${kafka_command_config}" "$@"
  else
    "${cli_bin}" --bootstrap-server "${bootstrap_server}" "$@"
  fi
}

apply_topic_config() {
  topic="$1"
  key="$2"
  value="$3"
  [ -n "${value}" ] || return 0
  if [ -z "${kafka_configs_bin}" ]; then
    echo "kafka-configs.sh not found: set KAFKA_BIN_DIR or KAFKA_CONFIGS_BIN before applying ${key}" >&2
    exit 2
  fi
  run_kafka_cli "${kafka_configs_bin}" \
    --entity-type topics \
    --entity-name "${topic}" \
    --alter \
    --add-config "${key}=${value}" >/dev/null
}

echo "Waiting for Kafka at ${bootstrap_server} (timeout=${kafka_wait_timeout_seconds}s) ..."
wait_elapsed=0
last_probe_err=""
while true; do
  if last_probe_err="$(run_kafka_cli "${kafka_topics_bin}" --list 2>&1 >/dev/null)"; then
    break
  fi
  if [ "${wait_elapsed}" -ge "${kafka_wait_timeout_seconds}" ]; then
    sanitized_err="$(printf '%s' "${last_probe_err}" | tr '\n' ' ' | sed -E 's/(password|secret|token|key)[[:space:]]*=[[:space:]]*[^[:space:];,]+/\1=***REDACTED***/gi' | cut -c 1-240)"
    echo "ERROR: Kafka readiness timed out after ${kafka_wait_timeout_seconds}s at ${bootstrap_server}: ${sanitized_err}" >&2
    exit 1
  fi
  sleep "${kafka_wait_interval_seconds}"
  wait_elapsed=$((wait_elapsed + kafka_wait_interval_seconds))
done

resolve_broker_count() {
  broker_api_bin="${KAFKA_BROKER_API_VERSIONS_BIN:-}"
  if [ -z "${broker_api_bin}" ] && [ -n "${KAFKA_BIN_DIR:-}" ]; then
    broker_api_bin="${KAFKA_BIN_DIR%/}/kafka-broker-api-versions.sh"
  fi
  if [ -z "${broker_api_bin}" ]; then
    if command -v kafka-broker-api-versions.sh >/dev/null 2>&1; then
      broker_api_bin="$(command -v kafka-broker-api-versions.sh)"
    else
      broker_api_bin="${kafka_container_bin_dir}/kafka-broker-api-versions.sh"
    fi
  fi
  if ! command -v "${broker_api_bin}" >/dev/null 2>&1; then
    return 1
  fi
  count="$(run_kafka_cli "${broker_api_bin}" 2>/dev/null \
    | awk '/\(id: [0-9]+/ { count++ } END { print count + 0 }')"
  # 0 表示 CLI 没有输出可识别的 broker 行（权限、版本或输出格式差异），按“无法确认”处理，不据此判定 RF 超限。
  if [ -z "${count}" ] || [ "${count}" -eq 0 ]; then
    return 1
  fi
  echo "${count}"
}

# RF 大于 broker 数时建 topic 必然失败；集群达到 3 broker 仍用单副本或未设 min.insync 时给出告警。
# 仅在 RF>1 或显式设置 min.insync 时探测，保持 dev 单 broker 的既有行为不变。
validate_replication_topology() {
  needs_broker_count=false
  if [ "${replication_factor}" -gt 1 ] || [ -n "${min_insync_replicas}" ]; then
    needs_broker_count=true
  fi
  if [ "${needs_broker_count}" = false ]; then
    return 0
  fi
  broker_count="$(resolve_broker_count || true)"
  if [ -z "${broker_count}" ]; then
    echo "WARN: 无法获取 Kafka broker 数（缺少 kafka-broker-api-versions.sh），请人工确认 KAFKA_TOPIC_REPLICATION_FACTOR=${replication_factor} 不超过 broker 数" >&2
    return 0
  fi
  if [ "${replication_factor}" -gt "${broker_count}" ]; then
    echo "ERROR: KAFKA_TOPIC_REPLICATION_FACTOR=${replication_factor} 超过当前 broker 数 ${broker_count}，建 topic 将失败" >&2
    exit 2
  fi
  if [ "${broker_count}" -ge 3 ] &&
    { [ "${replication_factor}" -lt 3 ] || [ -z "${min_insync_replicas}" ]; }; then
    echo "WARN: Kafka 当前有 ${broker_count} 个 broker，但 RF=${replication_factor}、min.insync.replicas='${min_insync_replicas}'；生产建议 RF=3 且 min.insync.replicas=2" >&2
  fi
}

case "${replication_factor}" in
  ''|*[!0-9]*|0)
    echo "ERROR: KAFKA_TOPIC_REPLICATION_FACTOR 必须是正整数，当前为 '${replication_factor}'" >&2
    exit 2
    ;;
esac
if [ -n "${min_insync_replicas}" ]; then
  case "${min_insync_replicas}" in
    *[!0-9]*|0)
      echo "ERROR: KAFKA_TOPIC_MIN_INSYNC_REPLICAS 必须是正整数，当前为 '${min_insync_replicas}'" >&2
      exit 2
      ;;
  esac
  if [ "${min_insync_replicas}" -gt "${replication_factor}" ]; then
    echo "ERROR: KAFKA_TOPIC_MIN_INSYNC_REPLICAS=${min_insync_replicas} 不能大于 KAFKA_TOPIC_REPLICATION_FACTOR=${replication_factor}" >&2
    exit 2
  fi
fi
validate_replication_topology

topic_partitions() {
  topic="$1"
  run_kafka_cli "${kafka_topics_bin}" \
    --describe \
    --topic "${topic}" 2>/dev/null \
    | awk -F'PartitionCount: ' '
        !found && NF > 1 {
          split($2, a, " ")
          partitions = a[1]
          found = 1
        }
        END {
          if (found) print partitions
        }'
}

ensure_topic() {
  topic="$1"
  partitions="$2"
  current="$(topic_partitions "${topic}")"
  if [ -z "${current}" ]; then
    # min.insync.replicas 为空则不下发该 --config（dev 行为不变）。
    if [ -n "${min_insync_replicas}" ]; then
      run_kafka_cli "${kafka_topics_bin}" \
        --create \
        --if-not-exists \
        --topic "${topic}" \
        --partitions "${partitions}" \
        --replication-factor "${replication_factor}" \
        --config "min.insync.replicas=${min_insync_replicas}"
    else
      run_kafka_cli "${kafka_topics_bin}" \
        --create \
        --if-not-exists \
        --topic "${topic}" \
        --partitions "${partitions}" \
        --replication-factor "${replication_factor}"
    fi
    return
  fi
  if [ "${current}" -lt "${partitions}" ]; then
    echo "Increasing ${topic} partitions ${current} -> ${partitions}"
    run_kafka_cli "${kafka_topics_bin}" \
      --alter \
      --topic "${topic}" \
      --partitions "${partitions}"
  fi
}

old_ifs=$IFS
IFS=','
for raw_topic in $topics_csv; do
  topic="$(echo "${raw_topic}" | tr -d '[:space:]')"
  [ -n "${topic}" ] || continue

  topic="$(batch_namespace_kafka_name "$topic" "$topic_namespace")"

  partitions="$(resolve_partitions "${topic}")"
  retention_ms="$(resolve_retention_ms "${topic}")"

  ensure_topic "${topic}" "${partitions}"
  apply_topic_config "${topic}" "retention.ms" "${retention_ms}"
  apply_topic_config "${topic}" "cleanup.policy" "${KAFKA_TOPIC_CLEANUP_POLICY:-}"
  apply_topic_config "${topic}" "min.insync.replicas" "${min_insync_replicas}"
done
IFS=$old_ifs

echo "Kafka topics ready."
exit 0
