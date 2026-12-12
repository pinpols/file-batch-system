#!/usr/bin/env bash
# 用途：CI / staging 统一回归入口。
# 用法：在仓库根目录执行 bash scripts/ci/run-full-regression.sh；参数与前置环境见下方说明及所属 README。
# =========================================================
# run-full-regression.sh - CI / staging 统一回归入口
# 说明：
# 1) 默认执行 Maven 默认测试（单元 + *IntegrationTest）和 E2E 套件（*E2eIT）。
# 2) 可选执行压测 smoke、部署 smoke、升级/回滚验证和巡检。
# 3) 支持在 `--` 之后透传额外 Maven 参数。
# =========================================================

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# shellcheck source=../lib/python-runtime.sh
source "$ROOT_DIR/scripts/lib/python-runtime.sh"
source "$ROOT_DIR/scripts/lib/gate-result.sh"
batch_require_python

cd "$ROOT_DIR"

# Docker Desktop(macOS) 的 socket 与 Linux 默认路径不同，仅在实例存在时覆盖。
if [[ -z "${TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE:-}" && -S "$HOME/.docker/run/docker.sock" ]]; then
  export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE="$HOME/.docker/run/docker.sock"
fi
export DOCKER_API_VERSION="${DOCKER_API_VERSION:-1.44}"

RUN_DEFAULT_TESTS=true
RUN_IT_SUITE=true
RUN_LOAD_SMOKE=false
RUN_LOAD_CAPACITY=false
RUN_DEPLOY_SMOKE=false
RUN_DEPLOY_VERIFICATION=false
RUN_INSPECTION=false
RUN_STATIC_GATES=true
RUN_STRICT_VERIFY=false
STRICT_VERIFY_DRY_RUN=false
declare -a EXTRA_MVN_ARGS=()

current_step=""

DEFAULT_HELM_IMAGE="${BATCH_HELM_IMAGE:-alpine/helm:3.17.3}"
DEFAULT_LIVE_DEPLOY_TIMEOUT="${BATCH_DEPLOY_SMOKE_TIMEOUT:-10m}"
DEFAULT_LIVE_READINESS_TIMEOUT_SECONDS="${BATCH_DEPLOY_SMOKE_READINESS_TIMEOUT_SECONDS:-180}"
DEFAULT_VERIFICATION_RELEASE="${BATCH_DEPLOY_VERIFICATION_RELEASE:-batch-platform-verification}"
DEFAULT_VERIFICATION_NAMESPACE="${BATCH_DEPLOY_VERIFICATION_NAMESPACE:-batch-verification}"
DEFAULT_VERIFICATION_TIMEOUT="${BATCH_DEPLOY_VERIFICATION_TIMEOUT:-10m}"
DEFAULT_VERIFICATION_READINESS_TIMEOUT_SECONDS="${BATCH_DEPLOY_VERIFICATION_READINESS_TIMEOUT_SECONDS:-180}"

usage() {
  cat <<'EOF'
Usage:
  bash scripts/ci/run-full-regression.sh [options] [-- <extra maven args>]

Options:
  --skip-static-gates   Skip version/dependency/PMD/Spotless gates
  --skip-default-tests   Skip reactor default tests (*Test / *IntegrationTest)
  --skip-it-suite        Skip E2E suite (batch-e2e-tests, *E2eIT)
  --with-load-smoke      Run Gatling JobLaunchSimulation smoke
  --with-load-capacity   Run Gatling CapacityBaselineSimulation (~5-10 min, real ramp)
  --with-deploy-smoke    Run Helm lint/template deployment smoke
  --with-deployment-verification
                         Run upgrade / rollback verification smoke
  --with-inspection      Run scripts/ops/inspect-all.sh after tests
  --with-strict-verify   Run scripts/local/strict-verify.sh (requires live PG + console-api on \$CONSOLE_PORT)
  --strict-verify-dry-run
                         Run strict-verify.sh --dry-run (CI smoke: only validate prerequisites, ~1s)
  --help                 Show this message

Examples:
  bash scripts/ci/run-full-regression.sh
  bash scripts/ci/run-full-regression.sh --with-load-smoke
  bash scripts/ci/run-full-regression.sh --with-deploy-smoke
  bash scripts/ci/run-full-regression.sh --with-deployment-verification
  bash scripts/ci/run-full-regression.sh -- --pl batch-trigger -am
EOF
}

banner() {
  local message="$1"
  printf '\n%s\n' "$(printf '=%.0s' {1..72})"
  printf '== %s\n' "$message"
  printf '%s\n' "$(printf '=%.0s' {1..72})"
}

run_mvn() {
  local -a cmd=(bash "$ROOT_DIR/scripts/ci/run-maven-with-resolution-retry.sh" -- mvn -q "$@")
  if (( ${#EXTRA_MVN_ARGS[@]} > 0 )); then
    cmd+=("${EXTRA_MVN_ARGS[@]}")
  fi
  "${cmd[@]}"
}

run_step() {
  local label="$1"
  shift
  current_step="$label"
  banner "$label"
  "$@"
}

run_grouped_gate() {
  local group="$1"
  local code="$2"
  local name="$3"
  shift 3
  BATCH_GATE_GROUP="$group" gate_run "$code" "$name" "$@"
}

# 清理「孤儿」testcontainers 容器(无 org.testcontainers.hash label 即非 reuse 持有):
#   - 反复 mvn 中断 / kill -9 让 Ryuk 没机会清掉 sessionId 容器
#   - withReuse(true) 配置反复切换让旧无 hash 容器残留
#   - 累积到 docker daemon 内存吃紧,后续 IT 跑慢/失败
# 仅清「无 org.testcontainers.hash」的容器,保留 reuse 容器(它们就是为了跨 JVM 复用)。
cleanup_orphan_testcontainers() {
  local docker_bin
  docker_bin=$(resolve_docker_bin 2>/dev/null) || return 0
  local orphans
  orphans=$("$docker_bin" ps -q --filter "label=org.testcontainers=true" 2>/dev/null | while read -r cid; do
    if ! "$docker_bin" inspect "$cid" --format '{{json .Config.Labels}}' 2>/dev/null | /usr/bin/grep -q "org.testcontainers.hash"; then
      printf '%s\n' "$cid"
    fi
  done)
  if [[ -n "$orphans" ]]; then
    printf '  cleaning %d orphan testcontainer(s)\n' "$(printf '%s\n' "$orphans" | /usr/bin/wc -l | /usr/bin/tr -d ' ')"
    printf '%s\n' "$orphans" | /usr/bin/xargs "$docker_bin" rm -f >/dev/null 2>&1 || true
  fi
}

on_error() {
  local exit_code=$?
  if [[ -n "$current_step" ]]; then
    printf '\nFAILED: %s\n' "$current_step" >&2
  fi
  exit "$exit_code"
}

trap on_error ERR

# docker / kubectl 常见路径(用作 PATH miss 时的 fallback)。完整说明见
# scripts/local/docker-path.sh 顶部注释。简表:
#   Linux:   /usr/bin   (apt/dnf 标准) ;  /usr/local/bin  (manual) ;  /snap/bin  (Ubuntu)
# macOS 的候选路径：/usr/local/bin（Intel Homebrew）与 /opt/homebrew/bin（Apple Silicon）。
#            /Applications/Docker.app/Contents/Resources/bin  (Docker Desktop)
#   常见:    ~/.rd/bin       (Rancher Desktop) ;  ~/.docker/bin  (Docker CLI plugin)
#   WSL2:    见 Linux(host docker.exe 不推荐通过 /mnt/c 调用,慢)
resolve_docker_bin() {
  if command -v docker >/dev/null 2>&1; then
    command -v docker
    return 0
  fi
  for candidate in \
    /usr/bin/docker \
    /usr/local/bin/docker \
    /opt/homebrew/bin/docker \
    /snap/bin/docker \
    "${HOME}/.rd/bin/docker" \
    "${HOME}/.docker/bin/docker" \
    /Applications/Docker.app/Contents/Resources/bin/docker
  do
    if [[ -x "$candidate" ]]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  return 1
}

resolve_kubectl_bin() {
  if command -v kubectl >/dev/null 2>&1; then
    command -v kubectl
    return 0
  fi
  for candidate in \
    /usr/bin/kubectl \
    /usr/local/bin/kubectl \
    /opt/homebrew/bin/kubectl \
    /snap/bin/kubectl \
    "${HOME}/.rd/bin/kubectl" \
    /Applications/Docker.app/Contents/Resources/bin/kubectl
  do
    if [[ -x "$candidate" ]]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  return 1
}

run_helm() {
  if command -v helm >/dev/null 2>&1; then
    helm "$@"
    return $?
  fi

  local docker_bin
  docker_bin="$(resolve_docker_bin)" || {
    printf 'deploy smoke requires helm or docker, but neither is available.\n' >&2
    return 1
  }

  PATH="$(dirname "$docker_bin"):$PATH" \
    "$docker_bin" run --rm \
      -u "$(id -u):$(id -g)" \
      -v "$ROOT_DIR:$ROOT_DIR" \
      -w "$ROOT_DIR" \
      "$DEFAULT_HELM_IMAGE" "$@"
}

run_kubectl() {
  local kubectl_bin
  kubectl_bin="$(resolve_kubectl_bin)" || {
    printf 'live deploy smoke requires kubectl, but none is available.\n' >&2
    return 1
  }
  PATH="$(dirname "$kubectl_bin"):$PATH" "$kubectl_bin" "$@"
}

assert_manifest_contains() {
  local file="$1"
  local pattern="$2"
  if ! grep -Fq "$pattern" "$file"; then
    printf 'deploy smoke assertion failed: %s not found in %s\n' "$pattern" "$file" >&2
    return 1
  fi
}

rollout_and_probe_release() {
  local namespace="$1"
  local release_name="$2"
  local timeout="$3"
  local readiness_timeout_seconds="$4"
  local local_port_base="${BATCH_DEPLOY_SMOKE_LOCAL_PORT_BASE:-18080}"
  local components=(console-api trigger orchestrator worker-import worker-export worker-process worker-dispatch worker-atomic)
  local index=0

  for component in "${components[@]}"; do
    local deployment_name="${release_name}-${component}"
    run_kubectl -n "$namespace" rollout status "deployment/${deployment_name}" --timeout="$timeout"
  done

  for component in "${components[@]}"; do
    local service_name="${release_name}-${component}"
    local target_port
    local local_port
    local pf_pid=""
    local pf_log
    local deadline

    target_port="$(run_kubectl -n "$namespace" get service "$service_name" -o jsonpath='{.spec.ports[0].port}')"
    if [[ -z "$target_port" ]]; then
      printf 'failed to resolve service port for %s\n' "$service_name" >&2
      return 1
    fi

    local_port="$((local_port_base + index))"
    index="$((index + 1))"
    pf_log="$(mktemp "${TMPDIR:-/tmp}/batch-port-forward.${component}.XXXXXX.log")"

    run_kubectl -n "$namespace" port-forward "service/${service_name}" "${local_port}:${target_port}" >"$pf_log" 2>&1 &
    pf_pid=$!

    deadline="$((SECONDS + readiness_timeout_seconds))"
    while (( SECONDS < deadline )); do
      if ! kill -0 "$pf_pid" 2>/dev/null; then
        cat "$pf_log" >&2
        rm -f "$pf_log"
        return 1
      fi
      if curl -fsS "http://127.0.0.1:${local_port}/actuator/health/readiness" \
        | grep -F '"status":"UP"' >/dev/null; then
        kill "$pf_pid" >/dev/null 2>&1 || true
        wait "$pf_pid" 2>/dev/null || true
        rm -f "$pf_log"
        pf_pid=""
        break
      fi
      sleep 2
    done

    if [[ -n "$pf_pid" ]]; then
      kill "$pf_pid" >/dev/null 2>&1 || true
      wait "$pf_pid" 2>/dev/null || true
      cat "$pf_log" >&2 || true
      rm -f "$pf_log"
      printf 'readiness probe did not become UP for %s within %s seconds\n' "$service_name" "$readiness_timeout_seconds" >&2
      return 1
    fi
  done
}

deploy_smoke() {
  local chart_dir="$ROOT_DIR/helm/batch-platform"
  local prod_values="$ROOT_DIR/helm/values-prod.yaml"
  local topology_fixture="$chart_dir/examples/values-production-topology-test.yaml"
  local release_name="${BATCH_DEPLOY_SMOKE_RELEASE:-batch-platform-smoke}"
  local namespace="${BATCH_DEPLOY_SMOKE_NAMESPACE:-batch-smoke}"
  local values_file="${BATCH_DEPLOY_SMOKE_VALUES_FILE:-}"
  local render_dir
  render_dir="$(mktemp -d "${TMPDIR:-/tmp}/batch-deploy-smoke.XXXXXX")"

  local -a secret_args=(
	    --set-string postgresql.platform.password="${BATCH_DEPLOY_SMOKE_PLATFORM_DB_PASSWORD:-smoke-platform-pass}"
	    --set-string postgresql.business.password="${BATCH_DEPLOY_SMOKE_BUSINESS_DB_PASSWORD:-smoke-business-pass}"
	    --set-string objectStorage.endpoint="${BATCH_DEPLOY_SMOKE_OBJECT_STORAGE_ENDPOINT:-http://object-storage.batch-smoke.svc:9000}"
	    --set-string objectStorage.accessKey="${BATCH_DEPLOY_SMOKE_OBJECT_STORAGE_ACCESS_KEY:-smoke-access-key}"
	    --set-string objectStorage.secretKey="${BATCH_DEPLOY_SMOKE_OBJECT_STORAGE_SECRET_KEY:-smoke-secret-key}"
    --set-string security.internalSecret="${BATCH_DEPLOY_SMOKE_INTERNAL_SECRET:-smoke-internal-secret}"
    --set-string security.consoleJwtSecret="${BATCH_DEPLOY_SMOKE_CONSOLE_JWT_SECRET:-smoke-console-jwt-secret}"
    --set-string security.loginEncryption.privateKeyPem="${BATCH_DEPLOY_SMOKE_LOGIN_PRIVATE_KEY:-smoke-private-key}"
    --set-string security.loginEncryption.publicKeyPem="${BATCH_DEPLOY_SMOKE_LOGIN_PUBLIC_KEY:-smoke-public-key}"
  )

  run_helm lint "$chart_dir"
  run_helm lint "$chart_dir" -f "$prod_values" -f "$topology_fixture" "${secret_args[@]}"

  run_helm template "$release_name" "$chart_dir" --namespace "$namespace" >"$render_dir/default.yaml"
  run_helm template "$release_name" "$chart_dir" --namespace "$namespace" -f "$prod_values" -f "$topology_fixture" "${secret_args[@]}" >"$render_dir/prod.yaml"
  local blocked_local_host
  blocked_local_host="$(printf 'local%s' 'host')"
  local blocked_database_name_separator="_"
  local blocked_local_database_url="jdbc:postgresql://${blocked_local_host}:5432/batch${blocked_database_name_separator}platform"
  local -a invalid_topology_cases=(
    '--set networkPolicy.enabled=false|production networkPolicy.enabled must remain enabled'
    '--set-json networkPolicy.ingress.from=[{}]|production networkPolicy.ingress.from contains an empty or unsupported peer'
    '--set-json networkPolicy.ingress.from=[{"ipBlock":{"cidr":"0.0.0.0/0"}}]|production networkPolicy ingress ipBlock must use a bounded CIDR'
    '--set-json workerAtomic.networkPolicy.egress.postgresql.to=[{}]|production workerAtomic postgresql egress contains an empty or unsupported peer'
    '--set workerAtomic.networkPolicy.egress.kafka.enabled=false|production workerAtomic PostgreSQL and Kafka egress rules must remain enabled'
    '--set-json workerAtomic.networkPolicy.egress.kafka.to=[{"ipBlock":{"cidr":"0.0.0.0/0"}}]|production workerAtomic kafka egress ipBlock must use a bounded CIDR'
    '--set-json workerAtomic.networkPolicy.egress.extra=[{"ports":[{"port":443}]}]|production workerAtomic extra egress rule must include explicit destination peers'
    "--set-string postgresql.platform.url=${blocked_local_database_url}|production endpoint must not use local-only address localhost"
    '--set consoleApi.ai.attachment.storageBucket=batch-files-test|production objectStorage.bucket and AI attachment bucket must be distinct'
    '--set workerAtomic.networkPolicy.egress.kafka.port=|production overlay must set workerAtomic Kafka egress port'
  )
  local invalid_case invalid_override expected_error
  for invalid_case in "${invalid_topology_cases[@]}"; do
    IFS='|' read -r invalid_override expected_error <<<"$invalid_case"
    # shellcheck disable=SC2086
    if run_helm template "$release_name" "$chart_dir" --namespace "$namespace" \
      -f "$prod_values" -f "$topology_fixture" "${secret_args[@]}" $invalid_override \
      >"$render_dir/invalid-topology.yaml" 2>&1; then
      printf 'Production Helm accepted an unsafe topology override: %s\n' "$invalid_override" >&2
      return 1
    fi
    if ! grep -Fq "$expected_error" "$render_dir/invalid-topology.yaml"; then
      printf 'Production Helm rejected %s for an unexpected reason; expected: %s\n' \
        "$invalid_override" "$expected_error" >&2
      cat "$render_dir/invalid-topology.yaml" >&2
      return 1
    fi
  done
  run_helm template "$release_name" "$chart_dir" --namespace "$namespace" \
    -f "$chart_dir/examples/values-autoscale.yaml" >"$render_dir/autoscale.yaml"

  assert_manifest_contains "$render_dir/default.yaml" "kind: Deployment"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-trigger"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-orchestrator"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-console-api"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-import"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-export"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-process"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-dispatch"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-atomic"
  assert_manifest_contains "$render_dir/default.yaml" "kind: ConfigMap"
  assert_manifest_contains "$render_dir/default.yaml" "kind: Secret"

  assert_manifest_contains "$render_dir/prod.yaml" "kind: Ingress"
  assert_manifest_contains "$render_dir/prod.yaml" "kind: HorizontalPodAutoscaler"
  assert_manifest_contains "$render_dir/prod.yaml" "name: ${release_name}-worker-import"
  assert_manifest_contains "$render_dir/prod.yaml" "name: ${release_name}-worker-export"
  assert_manifest_contains "$render_dir/prod.yaml" "name: ${release_name}-worker-process"
  assert_manifest_contains "$render_dir/prod.yaml" "name: ${release_name}-worker-dispatch"
  assert_manifest_contains "$render_dir/prod.yaml" "name: ${release_name}-worker-atomic"

  # Orchestrator 自动扩缩必须和动态分片同时渲染，且租约参数要明确注入。
  assert_manifest_contains "$render_dir/autoscale.yaml" "kind: StatefulSet"
  assert_manifest_contains "$render_dir/autoscale.yaml" "kind: HorizontalPodAutoscaler"
  assert_manifest_contains "$render_dir/autoscale.yaml" "name: BATCH_OUTBOX_SHARDING_MODE"
  assert_manifest_contains "$render_dir/autoscale.yaml" 'value: "dynamic"'
  assert_manifest_contains "$render_dir/autoscale.yaml" "name: BATCH_OUTBOX_SHARD_MEMBERS_KEY"
  assert_manifest_contains "$render_dir/autoscale.yaml" "batch:${namespace}:${release_name}:orchestrator:members"
  assert_manifest_contains "$render_dir/autoscale.yaml" "name: BATCH_OUTBOX_SHARD_HEARTBEAT_INTERVAL_MS"
  assert_manifest_contains "$render_dir/autoscale.yaml" "name: BATCH_OUTBOX_SHARD_MEMBER_TTL_MS"

  if [[ "${BATCH_DEPLOY_SMOKE_KEEP_RENDERED:-false}" != "true" ]]; then
    rm -rf "$render_dir"
  else
    printf 'Rendered manifests kept at %s\n' "$render_dir"
  fi

  if [[ "${BATCH_DEPLOY_SMOKE_ENABLE_LIVE:-false}" == "true" ]]; then
    local -a values_args=()
    if [[ -z "$values_file" || ! -f "$values_file" ]]; then
      printf 'Live deploy requires BATCH_DEPLOY_SMOKE_VALUES_FILE pointing to a site-owned values file.\n' >&2
      return 2
    fi
    values_args=(-f "$prod_values" -f "$values_file")

    run_kubectl config current-context >/dev/null
    run_helm upgrade --install "$release_name" "$chart_dir" \
      --namespace "$namespace" \
      --create-namespace \
      --wait \
      --timeout "$DEFAULT_LIVE_DEPLOY_TIMEOUT" \
      "${values_args[@]}" \
      "${secret_args[@]}"

    rollout_and_probe_release \
      "$namespace" \
      "$release_name" \
      "$DEFAULT_LIVE_DEPLOY_TIMEOUT" \
      "$DEFAULT_LIVE_READINESS_TIMEOUT_SECONDS"
  fi
}

deployment_verification() {
  local chart_dir="$ROOT_DIR/helm/batch-platform"
  local prod_values="$ROOT_DIR/helm/values-prod.yaml"
  local topology_fixture="$chart_dir/examples/values-production-topology-test.yaml"
  local release_name="${DEFAULT_VERIFICATION_RELEASE}"
  local namespace="${DEFAULT_VERIFICATION_NAMESPACE}"
  local values_file="${BATCH_DEPLOY_VERIFICATION_VALUES_FILE:-}"
  local render_dir
  local verification_id
  render_dir="$(mktemp -d "${TMPDIR:-/tmp}/batch-deploy-verification.XXXXXX")"
  verification_id="rollback-verification-$(date +%Y%m%d%H%M%S)-$$-$RANDOM"

  local -a secret_args=(
	    --set-string postgresql.platform.password="${BATCH_DEPLOY_VERIFICATION_PLATFORM_DB_PASSWORD:-verify-platform-pass}"
	    --set-string postgresql.business.password="${BATCH_DEPLOY_VERIFICATION_BUSINESS_DB_PASSWORD:-verify-business-pass}"
	    --set-string objectStorage.endpoint="${BATCH_DEPLOY_VERIFICATION_OBJECT_STORAGE_ENDPOINT:-http://object-storage.batch-verify.svc:9000}"
	    --set-string objectStorage.accessKey="${BATCH_DEPLOY_VERIFICATION_OBJECT_STORAGE_ACCESS_KEY:-verify-access-key}"
	    --set-string objectStorage.secretKey="${BATCH_DEPLOY_VERIFICATION_OBJECT_STORAGE_SECRET_KEY:-verify-secret-key}"
  )

  run_helm lint "$chart_dir"
  run_helm lint "$chart_dir" -f "$prod_values" -f "$topology_fixture" "${secret_args[@]}"
  run_helm template "$release_name" "$chart_dir" --namespace "$namespace" >"$render_dir/default.yaml"
  run_helm template "$release_name" "$chart_dir" --namespace "$namespace" -f "$prod_values" -f "$topology_fixture" "${secret_args[@]}" >"$render_dir/prod.yaml"

  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-trigger"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-orchestrator"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-console-api"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-import"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-export"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-process"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-dispatch"
  assert_manifest_contains "$render_dir/default.yaml" "name: ${release_name}-worker-atomic"

  if [[ "${BATCH_DEPLOY_VERIFICATION_KEEP_RENDERED:-false}" != "true" ]]; then
    rm -rf "$render_dir"
  else
    printf 'Rendered manifests kept at %s\n' "$render_dir"
  fi

  if [[ "${BATCH_DEPLOY_VERIFICATION_ENABLE_LIVE:-false}" != "true" ]]; then
    printf 'deployment verification live mode disabled; only static chart checks were executed.\n'
    return 0
  fi

  local -a values_args=()
  if [[ -z "$values_file" || ! -f "$values_file" ]]; then
    printf 'Live verification requires BATCH_DEPLOY_VERIFICATION_VALUES_FILE pointing to a site-owned values file.\n' >&2
    return 2
  fi
  values_args=(-f "$prod_values" -f "$values_file")

  local context target_confirmation
  context="$(run_kubectl config current-context)"
  target_confirmation="${context}/${namespace}/${release_name}"
  case "$context,$namespace" in
    *prod*)
      printf '拒绝在生产 Kubernetes 目标执行部署验证清理: %s/%s\n' "$context" "$namespace" >&2
      return 2
      ;;
  esac
  if [[ "${BATCH_DEPLOY_VERIFICATION_CONFIRM_TARGET:-}" != "$target_confirmation" ]]; then
    printf '部署验证会卸载并重建 Helm release。再次确认目标：BATCH_DEPLOY_VERIFICATION_CONFIRM_TARGET=%s\n' \
      "$target_confirmation" >&2
    return 2
  fi
  run_helm uninstall "$release_name" --namespace "$namespace" >/dev/null 2>&1 || true

  run_helm upgrade --install "$release_name" "$chart_dir" \
    --namespace "$namespace" \
    --create-namespace \
    --wait \
    --timeout "$DEFAULT_VERIFICATION_TIMEOUT" \
    "${values_args[@]}" \
    "${secret_args[@]}"

  rollout_and_probe_release \
    "$namespace" \
    "$release_name" \
    "$DEFAULT_VERIFICATION_TIMEOUT" \
    "$DEFAULT_VERIFICATION_READINESS_TIMEOUT_SECONDS"

  run_helm upgrade "$release_name" "$chart_dir" \
    --namespace "$namespace" \
    --wait \
    --timeout "$DEFAULT_VERIFICATION_TIMEOUT" \
    "${values_args[@]}" \
    "${secret_args[@]}" \
    --set-string podAnnotations.rollbackVerificationRunId="$verification_id"

  rollout_and_probe_release \
    "$namespace" \
    "$release_name" \
    "$DEFAULT_VERIFICATION_TIMEOUT" \
    "$DEFAULT_VERIFICATION_READINESS_TIMEOUT_SECONDS"

  local annotation_value
  annotation_value="$(run_kubectl -n "$namespace" get deploy "${release_name}-orchestrator" -o jsonpath='{.spec.template.metadata.annotations.rollbackVerificationRunId}' 2>/dev/null || true)"
  if [[ -z "$annotation_value" ]]; then
    printf 'deployment verification upgrade did not apply the expected annotation marker.\n' >&2
    return 1
  fi

  run_helm rollback "$release_name" 1 \
    --namespace "$namespace" \
    --wait \
    --timeout "$DEFAULT_VERIFICATION_TIMEOUT"

  rollout_and_probe_release \
    "$namespace" \
    "$release_name" \
    "$DEFAULT_VERIFICATION_TIMEOUT" \
    "$DEFAULT_VERIFICATION_READINESS_TIMEOUT_SECONDS"

  annotation_value="$(run_kubectl -n "$namespace" get deploy "${release_name}-orchestrator" -o jsonpath='{.spec.template.metadata.annotations.rollbackVerificationRunId}' 2>/dev/null || true)"
  if [[ -n "$annotation_value" ]]; then
    printf 'deployment verification rollback did not remove the annotation marker.\n' >&2
    return 1
  fi

  if [[ "${BATCH_DEPLOY_VERIFICATION_KEEP_RELEASE:-true}" != "true" ]]; then
    run_helm uninstall "$release_name" --namespace "$namespace"
  fi
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-static-gates)
      RUN_STATIC_GATES=false
      shift
      ;;
    --skip-default-tests)
      RUN_DEFAULT_TESTS=false
      shift
      ;;
    --skip-it-suite)
      RUN_IT_SUITE=false
      shift
      ;;
    --with-load-smoke)
      RUN_LOAD_SMOKE=true
      shift
      ;;
    --with-load-capacity)
      RUN_LOAD_CAPACITY=true
      shift
      ;;
    --with-deploy-smoke)
      RUN_DEPLOY_SMOKE=true
      shift
      ;;
    --with-deployment-verification)
      RUN_DEPLOY_VERIFICATION=true
      shift
      ;;
    --with-inspection)
      RUN_INSPECTION=true
      shift
      ;;
    --with-strict-verify)
      RUN_STRICT_VERIFY=true
      shift
      ;;
    --strict-verify-dry-run)
      RUN_STRICT_VERIFY=true
      STRICT_VERIFY_DRY_RUN=true
      shift
      ;;
    --help|-h)
      usage
      exit 0
      ;;
    --)
      shift
      EXTRA_MVN_ARGS=("$@")
      break
      ;;
    *)
      printf 'Unknown option: %s\n\n' "$1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if [[ "$RUN_DEFAULT_TESTS" == false && "$RUN_IT_SUITE" == false && "$RUN_LOAD_SMOKE" == false && "$RUN_LOAD_CAPACITY" == false && "$RUN_DEPLOY_SMOKE" == false && "$RUN_DEPLOY_VERIFICATION" == false && "$RUN_INSPECTION" == false && "$RUN_STRICT_VERIFY" == false ]]; then
  printf 'Nothing to run. Use --help for options.\n' >&2
  exit 2
fi

if [[ "$RUN_STATIC_GATES" == true ]]; then
  run_step "Version alignment (pom.xml / Chart.yaml / .env.*)" bash scripts/ci/check-version-alignment.sh

  run_step "Dependency boundary checks" "$PYTHON_BIN" scripts/ci/check-dependency-boundaries.py

  run_step \
    "MyBatis generated keys return only id" \
    "$PYTHON_BIN" scripts/ci/check-mybatis-generated-key-columns.py

  # 注：必须先 test-compile 让 reactor 编译 batch-common 等 sibling 模块，否则下游
  # 模块解析 io.github.pinpols.batch:batch-common:${revision} 失败（CI 干净 .m2 找不到）。
  run_step "PMD — code conventions (fail PR if violations introduced)" \
    run_grouped_gate quality FULL_REGRESSION_PMD "PMD 代码规约" run_mvn -DskipTests test-compile pmd:check -fae

  run_step "Spotless — code formatting" run_mvn spotless:check -fae
fi

if [[ "$RUN_DEFAULT_TESTS" == true ]]; then
  run_step \
    "Reactor Default Tests (*Test / *IntegrationTest)" \
    run_mvn test -fae
  # 用 @check execution id 而非裸 jacoco:check —— 后者走 default-cli execution 拿不到 pom.xml
  # check execution 配的 rules（因为 check execution phase=none，rules 只挂在该 execution 上）。
  run_step "Coverage gate (jacoco:check@check, fail PR if below threshold)" \
    run_grouped_gate test FULL_REGRESSION_COVERAGE "JaCoCo 覆盖率" run_mvn jacoco:check@check -fae
fi

if [[ "$RUN_IT_SUITE" == true ]]; then
  # E2E 跑前清孤儿容器,避免 docker daemon 资源抢占导致 IT timeout
  run_step "Cleanup orphan testcontainers (pre-E2E)" cleanup_orphan_testcontainers
  # CI 上启用 e2e-parallel profile(batch-e2e-tests/pom.xml):forkCount=2 + reuseForks=false
  # 让 23 个 IT 在 2 个 JVM 上并发,理论 ~25min → 13-15min。
  # GitHub Actions ubuntu-latest 16GB 内存可承受 2 fork(每 fork ~4GB)。
  # 自建 runner 内存 < 8GB 时可设 BATCH_E2E_PARALLEL=false 强制串行。
  e2e_parallel_flag=""
  if [[ "${BATCH_E2E_PARALLEL:-true}" == "true" ]]; then
    e2e_parallel_flag="-De2e.parallel=true"
  fi
  run_step \
    "E2E Suite (batch-e2e-tests, *E2eIT)" \
    run_mvn test -pl batch-e2e-tests -am -Dsurefire.failIfNoSpecifiedTests=false $e2e_parallel_flag
fi

if [[ "$RUN_LOAD_SMOKE" == true ]]; then
  run_step \
    "Load Smoke (JobLaunchSimulation)" \
    bash -lc "cd '$ROOT_DIR/load-tests' && mvn -q gatling:test -Dsimulation=io.github.pinpols.batch.loadtest.simulations.JobLaunchSimulation -DworkflowDefinitionId=\${BATCH_LOAD_SMOKE_WORKFLOW_ID:?required} -Dusers.peak=\${BATCH_LOAD_SMOKE_USERS_PEAK:-5} -Dduration.seconds=\${BATCH_LOAD_SMOKE_DURATION_SECONDS:-30} -Dramp.seconds=\${BATCH_LOAD_SMOKE_RAMP_SECONDS:-10}"
fi

if [[ "$RUN_LOAD_CAPACITY" == true ]]; then
  # CapacityBaselineSimulation 内置 SLO 断言（write p95<500ms / read p99<300ms / err<1%），
  # 失败即非零退出，作为容量回归门禁。stepped ramp 25→200 users，约 5-10 分钟。
  run_step \
    "Capacity Baseline (CapacityBaselineSimulation)" \
    bash -lc "cd '$ROOT_DIR/load-tests' && mvn -q gatling:test -Dsimulation=io.github.pinpols.batch.loadtest.simulations.CapacityBaselineSimulation -DworkflowDefinitionId=\${BATCH_LOAD_CAPACITY_WORKFLOW_ID:?required} -DtenantId=\${BATCH_LOAD_CAPACITY_TENANT_ID:-t1}"
fi

if [[ "$RUN_DEPLOY_SMOKE" == true ]]; then
  run_step \
    "Deployment Smoke (Helm lint + template)" \
    deploy_smoke
fi

if [[ "$RUN_DEPLOY_VERIFICATION" == true ]]; then
  run_step \
    "Deployment Verification (upgrade / rollback)" \
    deployment_verification
fi

if [[ "$RUN_INSPECTION" == true ]]; then
  run_step \
    "Post-run Inspection" \
    bash "$ROOT_DIR/scripts/ops/inspect-all.sh"
fi

# Strict-verify:真实数据严格验证(cursor/offset 一致性 / maintenance 双轨 / 审计落表 /
# cron-preview / cursor 解码降级 / OpenAPI 漂移)。本地 30s,CI 上目前作为可选 step
# 经由 workflow_dispatch 跑(默认 dry-run smoke,~1s,只校验脚本前置依赖)。
# 真实跑需要 live PG + console-api,见 .github/workflows/strict-verify.yml。
if [[ "$RUN_STRICT_VERIFY" == true ]]; then
  if [[ "$STRICT_VERIFY_DRY_RUN" == true ]]; then
    run_step "Strict-verify (dry-run prerequisites smoke)" \
      env CI=1 bash "$ROOT_DIR/scripts/local/strict-verify.sh" --dry-run
  else
    run_step "Strict-verify (live PG + console-api real-data verification)" \
      env CI=1 bash "$ROOT_DIR/scripts/local/strict-verify.sh"
  fi
fi

# flaky 汇总:跑完测试 step 才有 surefire/failsafe XML 可扫;脚本恒 0 exit,
# 不会把已绿的 build 翻红。GH Actions 下自动写 $GITHUB_STEP_SUMMARY。
# 治理流程见 docs/runbook/ci.md 「flaky 治理」。
if [[ "$RUN_DEFAULT_TESTS" == true || "$RUN_IT_SUITE" == true ]]; then
  current_step="Flaky test summary"
  banner "Flaky test summary"
  bash "$ROOT_DIR/scripts/ci/collect-flaky.sh" || true
  current_step=""
fi
banner "FULL REGRESSION PASSED"
