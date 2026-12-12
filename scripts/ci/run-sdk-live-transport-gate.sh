#!/usr/bin/env bash
# 用途：执行五语言 SDK 真实传输层契约门禁。
# 用法：bash scripts/ci/run-sdk-live-transport-gate.sh；按下方要求准备各语言工具链。
set -euo pipefail

# 多语言 SDK live transport gate。
# 预期外部已经启动 Kafka(CI 用 apache/kafka KRaft 单节点),并通过 BATCH_SDK_KAFKA_BOOTSTRAP
# 暴露 PLAINTEXT broker。
# 覆盖:
# Java 使用 EmbeddedKafka 与 HTTP 测试替身。
# Python 使用真实 Kafka 与 aiohttp FakeBatchPlatform。
# TypeScript 验证真实 kafkajs 适配器。
# Go 验证真实 segmentio/kafka-go 适配器。
# Rust 验证启用 gated feature 的真实 rdkafka 适配器。

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# shellcheck source=../lib/env-common.sh
source "$ROOT/scripts/lib/env-common.sh"
SDK_KAFKA_BOOTSTRAP="${BATCH_SDK_KAFKA_BOOTSTRAP:-$(batch_format_host_port "${KAFKA_HOST:-localhost}" "${KAFKA_HOST_PORT:-19092}")}"
# live broker 地址只应注入 Kafka 集成测试。先清除步骤级环境变量，避免普通
# lifecycle/HTTP 单测意外启用 Kafka 路径并留下无法退出的后台连接。
unset BATCH_SDK_KAFKA_BOOTSTRAP
PYTHON_BIN="${PYTHON:-}"
if [[ -z "$PYTHON_BIN" ]]; then
  for candidate in python3.12 python3 python; do
    if command -v "$candidate" >/dev/null 2>&1; then
      PYTHON_BIN="$candidate"
      break
    fi
  done
fi

echo "[sdk-live] BATCH_SDK_KAFKA_BOOTSTRAP=${SDK_KAFKA_BOOTSTRAP}"
echo "[sdk-live] Python=$("$PYTHON_BIN" -c 'import sys; print(sys.executable)')"

# Broker 就绪等待仅用于 READINESS WAIT，不重试测试请求；真正的 Broker/SDK 缺陷仍须明确失败。
# 下方各语言实时测试要求 BATCH_SDK_KAFKA_BOOTSTRAP 已提供 Kafka API。CI 工作流会在容器内
# 轮询 kafka-broker-api-versions.sh；此处再通过宿主机 TCP 检查防止 Broker 尚未就绪时出现
# 误导性的 waitFor 超时，也让手动启动 Broker 的本地运行避免与首次 Kafka 调用发生竞态。
wait_for_kafka() {
  local hostport="$1" host port deadline
  batch_parse_host_port "$hostport"
  host="$BATCH_PARSED_HOST"
  port="$BATCH_PARSED_PORT"
  if [[ -z "$port" ]]; then
    echo "[sdk-live] ERROR: Kafka bootstrap 缺少端口: ${hostport}" >&2
    return 1
  fi
  deadline="${KAFKA_READY_TIMEOUT:-120}"
  echo "[sdk-live] waiting for Kafka at $(batch_format_host_port "$host" "$port") (timeout ${deadline}s)"
  while (( deadline > 0 )); do
    if (exec 3<>"/dev/tcp/${host}/${port}") 2>/dev/null; then
      exec 3>&- 2>/dev/null || true
      echo "[sdk-live] Kafka reachable at $(batch_format_host_port "$host" "$port")"
      return 0
    fi
    sleep 2
    deadline=$((deadline - 2))
  done
  echo "[sdk-live] ERROR: Kafka not reachable at $(batch_format_host_port "$host" "$port") within timeout" >&2
  return 1
}
wait_for_kafka "$SDK_KAFKA_BOOTSTRAP"
"$PYTHON_BIN" - <<'PY'
import sys

if sys.version_info < (3, 12):
    raise SystemExit(f"Python SDK live test requires Python >= 3.12, got {sys.version}")
PY

echo "[sdk-live] Java testkit"
(cd "$ROOT" && bash "$ROOT/scripts/ci/run-maven-with-resolution-retry.sh" -- mvn -B -pl sdk/java/testkit -am \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=FakeBatchPlatformSelfTest \
  test)

echo "[sdk-live] Python live Kafka + HTTP fake"
(
  cd "$ROOT/sdk/python"
  PYTHON_VENV_DIR="${PYTHON_VENV_DIR:-${TMPDIR:-/tmp}/batch-sdk-python-live-venv}"
  rm -rf "$PYTHON_VENV_DIR"
  "$PYTHON_BIN" -m venv "$PYTHON_VENV_DIR"
  VENV_PYTHON="$PYTHON_VENV_DIR/bin/python"
  "$VENV_PYTHON" -m pip install --upgrade pip
  "$VENV_PYTHON" -m pip install -e .[dev]
  BATCH_SDK_KAFKA_BOOTSTRAP="$SDK_KAFKA_BOOTSTRAP" "$VENV_PYTHON" -m pytest tests/test_kafka_live_integration.py -v
)

echo "[sdk-live] TypeScript live Kafka adapter"
(
  cd "$ROOT/sdk/typescript"
  npm ci --include=optional --ignore-scripts --no-audit --no-fund
  node --test --test-concurrency=1 --test-timeout=30000 --experimental-strip-types \
    'tests/lifecycle.test.ts' 'tests/transport.test.ts'
  BATCH_SDK_KAFKA_BOOTSTRAP="$SDK_KAFKA_BOOTSTRAP" \
    node --test --test-timeout=60000 --experimental-strip-types 'kafka/*.integration.test.ts'
)

echo "[sdk-live] Go client lifecycle + HTTP transport"
(
  cd "$ROOT/sdk/go"
  go test ./...
)

echo "[sdk-live] Go live Kafka adapter"
(
  cd "$ROOT/sdk/go/kafka"
  BATCH_SDK_KAFKA_BOOTSTRAP="$SDK_KAFKA_BOOTSTRAP" go test ./...
)

echo "[sdk-live] Rust client lifecycle + HTTP transport"
(
  cd "$ROOT/sdk/rust"
  cargo test --features http
)

echo "[sdk-live] Rust live Kafka adapter"
(
  cd "$ROOT/sdk/rust"
  if ! command -v cmake >/dev/null 2>&1; then
    CMAKE_VENV_DIR="${CMAKE_VENV_DIR:-${TMPDIR:-/tmp}/batch-sdk-cmake-venv}"
    if [[ ! -x "$CMAKE_VENV_DIR/bin/cmake" ]]; then
      rm -rf "$CMAKE_VENV_DIR"
      "$PYTHON_BIN" -m venv "$CMAKE_VENV_DIR"
      "$CMAKE_VENV_DIR/bin/python" -m pip install --upgrade pip
      "$CMAKE_VENV_DIR/bin/python" -m pip install cmake
    fi
    export PATH="$CMAKE_VENV_DIR/bin:$PATH"
  fi
  cargo clean
  BATCH_SDK_KAFKA_BOOTSTRAP="$SDK_KAFKA_BOOTSTRAP" cargo test --features kafka end_to_end_consume_against_real_broker -- --nocapture
)

echo "[sdk-live] Five-language Happy Eyeballs real socket matrix"
SDK_HE_PYTHON="${PYTHON_VENV_DIR:-${TMPDIR:-/tmp}/batch-sdk-python-live-venv}/bin/python" \
  bash "$ROOT/scripts/ci/run-sdk-happy-eyeballs-gate.sh"

echo "[sdk-live] all SDK live transport checks passed"
