#!/usr/bin/env bash
# 用途：按不可变 release manifest 与发布状态机执行后端 Compose 分波次受控替换、独立预迁移与条件回滚。
# 用法：bash scripts/deploy/compose-release.sh plan <manifest.json>；deploy/migrate/verify/rollback/status/pause/cancel 参数见 --help。
# 按不可变 release manifest 与发布状态机执行后端 Compose 分波次受控替换、独立预迁移与条件回滚。

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# shellcheck source=../lib/python-runtime.sh
source "$ROOT/scripts/lib/python-runtime.sh"

readonly MANIFEST_TOOL="$ROOT/scripts/deploy/release_manifest.py"
readonly STATE_TOOL="$ROOT/scripts/deploy/release_state.py"
readonly BASE_COMPOSE="$ROOT/docker-compose.yml"
readonly APP_COMPOSE="$ROOT/deploy/docker/compose/app.yml"
readonly APP_DEPLOY_COMPOSE="$ROOT/deploy/docker/compose/app.deploy.yml"
readonly EXTERNAL_APP_COMPOSE="$ROOT/deploy/docker/compose/app.external.deploy.yml"
readonly DEFAULT_FRONTEND_DIR="$ROOT/../batch-console"
readonly DEFAULT_STATE_DIR="/var/lib/batch-platform/releases"
readonly CONTROL_PLANE_SERVICES=(orchestrator trigger)
readonly WORKER_SERVICES=(worker-import worker-export worker-process worker-dispatch worker-atomic)
readonly CONSOLE_SERVICES=(console-api frontend)
readonly SERVICES=(
  "${CONTROL_PLANE_SERVICES[@]}"
  "${WORKER_SERVICES[@]}"
  "${CONSOLE_SERVICES[@]}"
)

DEPLOY_LOCK_DIR=""

cleanup_deploy_lock() {
  if [[ -n "$DEPLOY_LOCK_DIR" ]]; then
    rmdir "$DEPLOY_LOCK_DIR" 2>/dev/null || true
    DEPLOY_LOCK_DIR=""
  fi
}

trap cleanup_deploy_lock EXIT

usage() {
  cat <<'EOF'
Usage:
  compose-release.sh plan MANIFEST
  compose-release.sh migrate MANIFEST ENVIRONMENT
  compose-release.sh deploy MANIFEST ENVIRONMENT
  compose-release.sh verify MANIFEST ENVIRONMENT
  compose-release.sh rollback ENVIRONMENT
  compose-release.sh status ENVIRONMENT
  compose-release.sh pause ENVIRONMENT [NOTE]
  compose-release.sh cancel ENVIRONMENT [NOTE]
  compose-release.sh mark-recovery ENVIRONMENT [NOTE]

Required for migrate/deploy/verify/rollback:
  BATCH_RELEASE_ENV_FILE                    Compose env file on the deployment host
  BATCH_RELEASE_FRONTEND_COMPOSE_FILE       Frontend docker-compose.yml
  BATCH_RELEASE_FRONTEND_DEPLOY_COMPOSE_FILE Frontend docker-compose.deploy.yml

Optional:
  BATCH_RELEASE_COMPOSE_MODE                external (default for CD) or local (include root infrastructure)
  BATCH_RELEASE_STATE_DIR                   Release state directory (default /var/lib/batch-platform/releases)
  BATCH_RELEASE_PROJECT_NAME                Compose project name (default batch-platform-ENVIRONMENT)
  BATCH_RELEASE_MODE                        STANDARD (default) | CANARY | COORDINATED | MAINTENANCE
  BATCH_RELEASE_ROLLOUT_ORDER               control-first (default) | worker-first
  BATCH_RELEASE_HEALTH_TIMEOUT              Health wait seconds (default 180)
  BATCH_RELEASE_HEALTH_URLS                 Comma-separated HTTP health URLs
  BATCH_RELEASE_RETENTION                   Number of successful manifests retained (default 10)
  BATCH_RELEASE_STAGED_ROLLOUT              1 (default: staged controlled replacement) or 0
  BATCH_RELEASE_PRE_MIGRATE                 1 to run one-shot Flyway migration container before rollout (default 0)
  BATCH_RELEASE_MIGRATE_LOCK_TIMEOUT        PostgreSQL lock_timeout for Flyway migration (default 5s)
  BATCH_RELEASE_MIGRATE_STATEMENT_TIMEOUT   PostgreSQL statement_timeout for Flyway migration (default 60s)
  BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL      Optional internal orchestrator base URL for pre-rollout drain
  BATCH_RELEASE_INTERNAL_SECRET             Optional X-Internal-Secret header for orchestrator drain endpoint
  BATCH_RELEASE_DRAIN_TIMEOUT               Drain wait seconds (default 60)
  BATCH_RELEASE_DRAIN_FAIL_OPEN             0 (default: pause/fail on drain timeout) or 1
  BATCH_RELEASE_ALLOW_AUTO_ROLLBACK         1 (default) or 0 (pause at PAUSED instead of auto-rollback)
  BATCH_RELEASE_OPERATOR                    Operator name recorded in release state audit history
EOF
}

require_command() {
  local command_name="$1"
  if ! command -v "$command_name" >/dev/null 2>&1; then
    echo "ERROR: required command not found: $command_name" >&2
    return 2
  fi
}

validate_environment() {
  case "$1" in
    staging | production) ;;
    *)
      echo "ERROR: environment must be staging or production" >&2
      return 2
      ;;
  esac
}

normalize_release_mode() {
  local raw="${1:-STANDARD}"
  local upper
  upper="$(printf '%s' "$raw" | tr '[:lower:]' '[:upper:]')"
  case "$upper" in
    STANDARD | CANARY | COORDINATED | MAINTENANCE)
      printf '%s' "$upper"
      ;;
    *)
      echo "ERROR: BATCH_RELEASE_MODE must be STANDARD, CANARY, COORDINATED, or MAINTENANCE" >&2
      return 2
      ;;
  esac
}

normalize_rollout_order() {
  local raw="${1:-control-first}"
  local lower
  lower="$(printf '%s' "$raw" | tr '[:upper:]' '[:lower:]')"
  case "$lower" in
    control-first | worker-first)
      printf '%s' "$lower"
      ;;
    *)
      echo "ERROR: BATCH_RELEASE_ROLLOUT_ORDER must be control-first or worker-first" >&2
      return 2
      ;;
  esac
}

manifest_value() {
  local manifest="$1"
  local field="$2"
  "$PYTHON_BIN" - "$manifest" "$field" <<'PY'
import json
import sys

value = json.load(open(sys.argv[1], encoding="utf-8"))
for segment in sys.argv[2].split("."):
    value = value[segment]
print(value)
PY
}

validate_manifest() {
  "$PYTHON_BIN" "$MANIFEST_TOOL" validate "$1" >/dev/null
}

render_overlay() {
  "$PYTHON_BIN" "$MANIFEST_TOOL" render-compose "$1" --output "$2"
}

release_state_dir() {
  local environment="$1"
  printf '%s/%s' "${BATCH_RELEASE_STATE_DIR:-$DEFAULT_STATE_DIR}" "$environment"
}

release_state_file() {
  local state_dir="$1"
  printf '%s/release-state.json' "$state_dir"
}

acquire_deploy_lock() {
  local state_dir="$1"
  mkdir -p "$state_dir/releases"
  DEPLOY_LOCK_DIR="$state_dir/.deploy-lock"
  if ! mkdir "$DEPLOY_LOCK_DIR" 2>/dev/null; then
    echo "ERROR: another release operation holds $DEPLOY_LOCK_DIR" >&2
    DEPLOY_LOCK_DIR=""
    return 3
  fi
}

state_init() {
  local state_file="$1"
  local environment="$2"
  local release_id="$3"
  local mode="$4"
  local order="$5"
  local force_flag="${6:-}"
  local -a args=(
    "$PYTHON_BIN" "$STATE_TOOL" init
    --state-file "$state_file"
    --environment "$environment"
    --release-id "$release_id"
    --mode "$mode"
    --rollout-order "$order"
  )
  if [[ -n "$force_flag" ]]; then
    args+=(--force)
  fi
  "${args[@]}" >/dev/null
}

state_transition() {
  local state_file="$1"
  local target="$2"
  local note="${3:-}"
  "$PYTHON_BIN" "$STATE_TOOL" transition \
    --state-file "$state_file" \
    --to "$target" \
    --note "$note" >/dev/null
}

state_fail_and_pause() {
  local state_file="$1"
  local reason="$2"
  "$PYTHON_BIN" "$STATE_TOOL" fail --state-file "$state_file" --reason "$reason" >/dev/null || true
  "$PYTHON_BIN" "$STATE_TOOL" pause --state-file "$state_file" --note "paused after failure: $reason" >/dev/null || true
}

compose_project_name() {
  local environment="$1"
  printf '%s' "${BATCH_RELEASE_PROJECT_NAME:-batch-platform-$environment}"
}

compose_args() {
  local environment="$1"
  local overlay="$2"
  COMPOSE_ARGS=(
    --project-name "$(compose_project_name "$environment")"
    --env-file "$BATCH_RELEASE_ENV_FILE"
    --profile apps
    --profile replica
  )
  case "${BATCH_RELEASE_COMPOSE_MODE:-external}" in
    external)
      COMPOSE_ARGS+=( -f "$APP_COMPOSE" -f "$APP_DEPLOY_COMPOSE" -f "$EXTERNAL_APP_COMPOSE" )
      ;;
    local)
      COMPOSE_ARGS+=( -f "$BASE_COMPOSE" -f "$APP_COMPOSE" -f "$APP_DEPLOY_COMPOSE" )
      ;;
    *)
      echo "ERROR: BATCH_RELEASE_COMPOSE_MODE must be external or local" >&2
      return 2
      ;;
  esac
  COMPOSE_ARGS+=(
    -f "${BATCH_RELEASE_FRONTEND_COMPOSE_FILE:-$DEFAULT_FRONTEND_DIR/docker-compose.yml}"
    -f "${BATCH_RELEASE_FRONTEND_DEPLOY_COMPOSE_FILE:-$DEFAULT_FRONTEND_DIR/docker-compose.deploy.yml}"
    -f "$overlay"
  )
}

precheck() {
  local manifest="$1"
  require_command docker
  batch_require_python
  docker compose version >/dev/null
  [[ -f "$manifest" ]] || {
    echo "ERROR: release manifest not found: $manifest" >&2
    return 2
  }
  [[ -f "$APP_COMPOSE" && -f "$APP_DEPLOY_COMPOSE" && -f "$EXTERNAL_APP_COMPOSE" ]] || {
    echo "ERROR: backend deployment Compose files are missing" >&2
    return 2
  }
  if [[ "${BATCH_RELEASE_COMPOSE_MODE:-external}" == local && ! -f "$BASE_COMPOSE" ]]; then
    echo "ERROR: local Compose mode requires the root docker-compose.yml" >&2
    return 2
  fi
  [[ -f "${BATCH_RELEASE_FRONTEND_COMPOSE_FILE:-$DEFAULT_FRONTEND_DIR/docker-compose.yml}" ]] \
    && [[ -f "${BATCH_RELEASE_FRONTEND_DEPLOY_COMPOSE_FILE:-$DEFAULT_FRONTEND_DIR/docker-compose.deploy.yml}" ]] || {
    echo "ERROR: frontend deployment Compose files are missing" >&2
    return 2
  }
  [[ "${BATCH_RELEASE_COMPOSE_MODE:-external}" == external || "${BATCH_RELEASE_COMPOSE_MODE:-external}" == local ]] || {
    echo "ERROR: BATCH_RELEASE_COMPOSE_MODE must be external or local" >&2
    return 2
  }
  [[ -n "${BATCH_RELEASE_ENV_FILE:-}" && -f "$BATCH_RELEASE_ENV_FILE" ]] || {
    echo "ERROR: BATCH_RELEASE_ENV_FILE must point to an existing env file" >&2
    return 2
  }
  validate_manifest "$manifest"
}

container_matches_manifest() {
  local service="$1"
  local expected_image="$2"
  local container_id
  container_id="$(docker compose "${COMPOSE_ARGS[@]}" ps -q "$service")"
  [[ -n "$container_id" ]] || return 1

  local actual_image status health
  actual_image="$(docker inspect --format '{{.Config.Image}}' "$container_id")"
  status="$(docker inspect --format '{{.State.Status}}' "$container_id")"
  health="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$container_id")"
  [[ "$actual_image" == "$expected_image" && "$status" == "running" ]] || return 1
  [[ "$health" == "none" || "$health" == "healthy" ]]
}

health_urls_ready() {
  local raw_urls="${BATCH_RELEASE_HEALTH_URLS:-}"
  [[ -z "$raw_urls" ]] && return 0
  require_command curl
  local urls url
  IFS=',' read -r -a urls <<< "$raw_urls"
  for url in "${urls[@]}"; do
    [[ -z "$url" ]] && continue
    curl --fail --silent --show-error --max-time 10 "$url" >/dev/null || return 1
  done
}

wait_for_service_group() {
  local manifest="$1"
  shift
  local -a group_services=("$@")
  local timeout="${BATCH_RELEASE_HEALTH_TIMEOUT:-180}"
  local deadline=$((SECONDS + timeout))
  while ((SECONDS < deadline)); do
    local ready=true service expected_image
    for service in "${group_services[@]}"; do
      expected_image="$(manifest_value "$manifest" "images.$service")"
      if ! container_matches_manifest "$service" "$expected_image"; then
        ready=false
        break
      fi
    done
    if [[ "$ready" == true ]]; then
      return 0
    fi
    sleep 5
  done
  echo "ERROR: service group (${group_services[*]}) did not become healthy within ${timeout}s" >&2
  return 1
}

drain_orchestrator_if_configured() {
  local base_url="${BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL:-}"
  [[ -z "$base_url" ]] && return 0
  require_command curl
  local drain_base="${base_url%/}/internal/orchestrator/drain"
  local enable_url="${drain_base}/enable"
  local status_url="${drain_base}/status"
  local fail_open="${BATCH_RELEASE_DRAIN_FAIL_OPEN:-0}"
  local -a curl_headers=()
  if [[ -n "${BATCH_RELEASE_INTERNAL_SECRET:-}" ]]; then
    curl_headers+=(-H "X-Internal-Secret: ${BATCH_RELEASE_INTERNAL_SECRET}")
  fi
  echo "draining orchestrator before controlled replacement: $enable_url"
  if ! curl --fail --silent --show-error --max-time 10 -X POST "${curl_headers[@]}" "$enable_url" >/dev/null 2>&1; then
    if [[ "$fail_open" == "1" ]]; then
      echo "WARN: orchestrator drain enable endpoint unreachable ($enable_url); continuing because BATCH_RELEASE_DRAIN_FAIL_OPEN=1" >&2
      return 0
    fi
    echo "ERROR: orchestrator drain enable endpoint unreachable ($enable_url); refusing forced replacement" >&2
    return 1
  fi
  local timeout="${BATCH_RELEASE_DRAIN_TIMEOUT:-60}"
  local deadline=$((SECONDS + timeout))
  while ((SECONDS < deadline)); do
    local body
    body="$(curl --fail --silent --max-time 10 "${curl_headers[@]}" "$status_url" 2>/dev/null || true)"
    if [[ -n "$body" ]]; then
      local check_rc=0
      "$PYTHON_BIN" - "$body" <<'PY' || check_rc=$?
import json
import sys

try:
    data = json.loads(sys.argv[1])
except Exception:
    sys.exit(2)
payload = data.get("data", data) if isinstance(data, dict) else None
if not isinstance(payload, dict):
    sys.exit(2)
draining = payload.get("draining")
in_flight = payload.get("inFlightLaunches")
drained = payload.get("drained")
if draining is not True or type(in_flight) is not int or in_flight < 0:
    sys.exit(2)
if drained is not None and type(drained) is not bool:
    sys.exit(2)
is_done = (in_flight == 0) and (drained is True if drained is not None else True)
sys.exit(0 if is_done else 1)
PY
      if ((check_rc == 0)); then
        echo "orchestrator drain complete"
        return 0
      fi
      if ((check_rc == 2)); then
        echo "ERROR: orchestrator drain status payload missing required fields (draining=true, int inFlightLaunches) from $status_url" >&2
        return 1
      fi
    fi
    sleep 2
  done
  if [[ "$fail_open" == "1" ]]; then
    echo "WARN: orchestrator drain wait reached ${timeout}s; continuing because BATCH_RELEASE_DRAIN_FAIL_OPEN=1" >&2
    return 0
  fi
  echo "ERROR: orchestrator drain wait reached ${timeout}s; pausing release instead of forcing replacement" >&2
  return 1
}

resume_orchestrator_if_configured() {
  local base_url="${BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL:-}"
  [[ -z "$base_url" ]] && return 0
  require_command curl
  local disable_url="${base_url%/}/internal/orchestrator/drain/disable"
  local -a curl_headers=()
  if [[ -n "${BATCH_RELEASE_INTERNAL_SECRET:-}" ]]; then
    curl_headers+=(-H "X-Internal-Secret: ${BATCH_RELEASE_INTERNAL_SECRET}")
  fi
  echo "resuming orchestrator after controlled replacement: $disable_url"
  curl --fail --silent --show-error --max-time 10 -X POST "${curl_headers[@]}" "$disable_url" >/dev/null
}

run_pre_migration() {
  local lock_timeout="${BATCH_RELEASE_MIGRATE_LOCK_TIMEOUT:-5s}"
  local statement_timeout="${BATCH_RELEASE_MIGRATE_STATEMENT_TIMEOUT:-60s}"
  local pg_options="-c lock_timeout=${lock_timeout} -c statement_timeout=${statement_timeout}"
  echo "running one-shot Flyway pre-migration (lock_timeout=${lock_timeout}, statement_timeout=${statement_timeout})"
  docker compose "${COMPOSE_ARGS[@]}" run --rm --no-deps \
    -e SPRING_MAIN_WEB_APPLICATION_TYPE=none \
    -e SPRING_QUARTZ_AUTO_STARTUP=false \
    -e SPRING_KAFKA_LISTENER_AUTO_STARTUP=false \
    -e SPRING_FLYWAY_ENABLED=true \
    -e "PGOPTIONS=${pg_options}" \
    orchestrator
}

verify_release() {
  local manifest="$1"
  local timeout="${BATCH_RELEASE_HEALTH_TIMEOUT:-180}"
  local deadline=$((SECONDS + timeout))
  while ((SECONDS < deadline)); do
    local ready=true service expected_image
    for service in "${SERVICES[@]}"; do
      expected_image="$(manifest_value "$manifest" "images.$service")"
      if ! container_matches_manifest "$service" "$expected_image"; then
        ready=false
        break
      fi
    done
    if [[ "$ready" == true ]] && health_urls_ready; then
      return 0
    fi
    sleep 5
  done
  echo "ERROR: release did not become healthy within ${timeout}s" >&2
  return 1
}

capture_failure_snapshot() {
  local state_dir="$1"
  local timestamp
  timestamp="$(date -u +%Y%m%dT%H%M%SZ)"
  mkdir -p "$state_dir/failures/$timestamp"
  docker compose "${COMPOSE_ARGS[@]}" ps -a \
    > "$state_dir/failures/$timestamp/compose-ps.txt" 2>&1 || true
  docker compose "${COMPOSE_ARGS[@]}" logs --no-color --tail 300 "${SERVICES[@]}" \
    > "$state_dir/failures/$timestamp/compose-logs.txt" 2>&1 || true
}

append_audit() {
  local state_dir="$1"
  local environment="$2"
  local release_id="$3"
  local result="$4"
  "$PYTHON_BIN" - "$state_dir/deployments.jsonl" "$environment" "$release_id" "$result" <<'PY'
import json
import sys
from datetime import datetime, timezone
from pathlib import Path

path = Path(sys.argv[1])
record = {
    "recordedAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
    "environment": sys.argv[2],
    "releaseId": sys.argv[3],
    "result": sys.argv[4],
}
with path.open("a", encoding="utf-8") as output:
    output.write(json.dumps(record, separators=(",", ":")) + "\n")
PY
}

retain_manifests() {
  local state_dir="$1"
  local keep="${BATCH_RELEASE_RETENTION:-10}"
  "$PYTHON_BIN" - "$state_dir/releases" "$keep" <<'PY'
import sys
from pathlib import Path

root = Path(sys.argv[1])
keep = int(sys.argv[2])
manifests = sorted(root.glob("*.json"), key=lambda path: path.stat().st_mtime, reverse=True)
for stale in manifests[max(keep, 1):]:
    stale.unlink()
PY
}

rollout_service_waves() {
  local manifest="$1"
  local rollout_order="$2"
  local staged="${BATCH_RELEASE_STAGED_ROLLOUT:-1}"

  if [[ "$staged" != "1" ]]; then
    docker compose "${COMPOSE_ARGS[@]}" up -d --no-build "${SERVICES[@]}"
    return $?
  fi

  if [[ "$rollout_order" == "worker-first" ]]; then
    echo "staged controlled replacement 1/3 (worker-first): workers (${WORKER_SERVICES[*]})"
    docker compose "${COMPOSE_ARGS[@]}" up -d --no-build "${WORKER_SERVICES[@]}" \
      && wait_for_service_group "$manifest" "${WORKER_SERVICES[@]}" || return 1

    echo "staged controlled replacement 2/3 (worker-first): control plane (${CONTROL_PLANE_SERVICES[*]})"
    docker compose "${COMPOSE_ARGS[@]}" up -d --no-build "${CONTROL_PLANE_SERVICES[@]}" \
      && wait_for_service_group "$manifest" "${CONTROL_PLANE_SERVICES[@]}" || return 1
  else
    echo "staged controlled replacement 1/3 (control-first): control plane (${CONTROL_PLANE_SERVICES[*]})"
    docker compose "${COMPOSE_ARGS[@]}" up -d --no-build "${CONTROL_PLANE_SERVICES[@]}" \
      && wait_for_service_group "$manifest" "${CONTROL_PLANE_SERVICES[@]}" || return 1

    echo "staged controlled replacement 2/3 (control-first): workers (${WORKER_SERVICES[*]})"
    docker compose "${COMPOSE_ARGS[@]}" up -d --no-build "${WORKER_SERVICES[@]}" \
      && wait_for_service_group "$manifest" "${WORKER_SERVICES[@]}" || return 1
  fi

  echo "staged controlled replacement 3/3: console and frontend (${CONSOLE_SERVICES[*]})"
  docker compose "${COMPOSE_ARGS[@]}" up -d --no-build "${CONSOLE_SERVICES[@]}"
}

activate_manifest() {
  local manifest="$1"
  local environment="$2"
  local state_dir="$3"
  local allow_rollback="$4"
  local track_state="${5:-true}"
  local release_mode rollout_order release_id overlay state_file
  release_mode="$(normalize_release_mode "${BATCH_RELEASE_MODE:-STANDARD}")"
  rollout_order="$(normalize_rollout_order "${BATCH_RELEASE_ROLLOUT_ORDER:-control-first}")"
  release_id="$(manifest_value "$manifest" releaseId)"
  overlay="$state_dir/release.compose.yml"
  state_file="$(release_state_file "$state_dir")"

  render_overlay "$manifest" "$overlay"
  compose_args "$environment" "$overlay"

  if [[ "$track_state" == true ]]; then
    state_init "$state_file" "$environment" "$release_id" "$release_mode" "$rollout_order"
    state_transition "$state_file" "PRECHECK" "validating compose configuration and pulling images"
  fi

  if ! docker compose "${COMPOSE_ARGS[@]}" config --quiet \
    || ! docker compose "${COMPOSE_ARGS[@]}" pull "${SERVICES[@]}"; then
    capture_failure_snapshot "$state_dir"
    append_audit "$state_dir" "$environment" "$release_id" FAILED
    if [[ "$track_state" == true ]]; then
      state_fail_and_pause "$state_file" "compose config or image pull failed"
    fi
    return 1
  fi

  local pre_migrate="${BATCH_RELEASE_PRE_MIGRATE:-0}"
  local rollout_ok=true
  local failure_reason=""
  local skip_auto_rollback=false

  if [[ "$release_mode" == "CANARY" ]]; then
    local canary_verified="${BATCH_RELEASE_CANARY_VERIFIED:-0}"
    local canary_evidence="${BATCH_RELEASE_CANARY_EVIDENCE_FILE:-}"
    if [[ "$canary_verified" != "1" || -z "$canary_evidence" || ! -s "$canary_evidence" ]]; then
      if [[ "$track_state" == true ]]; then
        state_transition "$state_file" "CANARY" "canary mode entered"
        state_transition "$state_file" "VERIFYING" "awaiting canary verification evidence before full promotion"
      fi
      echo "ERROR: CANARY mode refuses automatic full promotion without explicit canary verification evidence (set BATCH_RELEASE_CANARY_VERIFIED=1 and a non-empty BATCH_RELEASE_CANARY_EVIDENCE_FILE)" >&2
      rollout_ok=false
      skip_auto_rollback=true
      failure_reason="canary verification evidence missing; refusing automatic full promotion"
    fi
  fi

  if [[ "$rollout_ok" == true && "$track_state" == true ]]; then
    case "$release_mode" in
      COORDINATED)
        state_transition "$state_file" "QUIESCING" "coordinated release quiescing entrypoints"
        state_transition "$state_file" "DRAINING" "draining in-flight work before replacement"
        ;;
      MAINTENANCE)
        state_transition "$state_file" "MAINTENANCE_ENTERING" "entering maintenance window"
        state_transition "$state_file" "DRAINING" "draining in-flight work before maintenance migration"
        ;;
    esac
  fi

  if [[ "$rollout_ok" == true && "$allow_rollback" == true ]]; then
    if [[ "$release_mode" == "COORDINATED" || "$release_mode" == "MAINTENANCE" ]] && [[ -z "${BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL:-}" ]]; then
      echo "ERROR: $release_mode mode requires BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL to quiesce and drain orchestrator" >&2
      rollout_ok=false
      skip_auto_rollback=true
      failure_reason="$release_mode mode requires BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL"
    elif ! drain_orchestrator_if_configured; then
      rollout_ok=false
      failure_reason="orchestrator drain failed or timed out"
    fi
  fi

  if [[ "$rollout_ok" == true && "$pre_migrate" == "1" ]]; then
    if [[ "$track_state" == true ]]; then
      state_transition "$state_file" "MIGRATING" "running one-shot Flyway pre-migration"
    fi
    if ! run_pre_migration; then
      rollout_ok=false
      failure_reason="pre-migration failed"
    fi
  fi

  if [[ "$rollout_ok" == true && "$release_mode" == "CANARY" ]]; then
    if [[ "$track_state" == true ]]; then
      state_transition "$state_file" "CANARY" "canary mode entered"
      state_transition "$state_file" "VERIFYING" "canary verification evidence confirmed before full promotion"
    fi
  fi

  if [[ "$rollout_ok" == true ]]; then
    if [[ "$track_state" == true ]]; then
      state_transition "$state_file" "PROMOTING" "staged controlled replacement (order=${rollout_order})"
    fi
    if ! rollout_service_waves "$manifest" "$rollout_order"; then
      rollout_ok=false
      failure_reason="staged controlled replacement failed"
    fi
  fi

  if [[ "$rollout_ok" == true ]]; then
    if [[ "$track_state" == true ]]; then
      state_transition "$state_file" "POSTCHECK" "verifying container digests and health endpoints"
    fi
    if verify_release "$manifest"; then
      if [[ "$release_mode" == "COORDINATED" || "$release_mode" == "MAINTENANCE" ]]; then
        if [[ "$track_state" == true ]]; then
          if [[ "$release_mode" == "COORDINATED" ]]; then
            state_transition "$state_file" "RESUMING" "resuming coordinated release entrypoints"
          else
            state_transition "$state_file" "MAINTENANCE_EXITING" "exiting maintenance window"
          fi
        fi
        if ! resume_orchestrator_if_configured; then
          rollout_ok=false
          failure_reason="orchestrator drain disable failed during resume"
        fi
      fi
      if [[ "$rollout_ok" == true ]]; then
        cp "$manifest" "$state_dir/releases/$release_id.json"
        cp "$manifest" "$state_dir/stable.json"
        append_audit "$state_dir" "$environment" "$release_id" PASSED
        retain_manifests "$state_dir"
        if [[ "$track_state" == true ]]; then
          state_transition "$state_file" "COMPLETED" "release verified and persisted as stable"
        fi
        echo "release deployed: environment=$environment releaseId=$release_id mode=$release_mode order=$rollout_order"
        return 0
      fi
    else
      failure_reason="postcheck health verification failed"
    fi
  fi

  capture_failure_snapshot "$state_dir"
  append_audit "$state_dir" "$environment" "$release_id" FAILED
  if [[ "$track_state" == true ]]; then
    state_fail_and_pause "$state_file" "${failure_reason:-release failed}"
  fi

  local auto_rollback="${BATCH_RELEASE_ALLOW_AUTO_ROLLBACK:-1}"
  if [[ "$allow_rollback" == true && "$skip_auto_rollback" == false && "$auto_rollback" == "1" && -f "$state_dir/previous.json" ]]; then
    echo "deployment failed; restoring previous stable release" >&2
    local prev_release_id
    prev_release_id="$(manifest_value "$state_dir/previous.json" "releaseId")"
    if [[ "$track_state" == true ]]; then
      "$PYTHON_BIN" "$STATE_TOOL" begin-rollback \
        --state-file "$state_file" \
        --target-release-id "$prev_release_id" \
        --source-release-id "$release_id" \
        --note "auto-rolling back (${release_id} -> ${prev_release_id})" >/dev/null
    fi
    if activate_manifest "$state_dir/previous.json" "$environment" "$state_dir" false false; then
      if [[ "$track_state" == true ]]; then
        state_transition "$state_file" "ROLLED_BACK" "auto-rollback verified (active=${prev_release_id})"
      fi
    else
      if [[ "$track_state" == true ]]; then
        state_transition "$state_file" "RECOVERY_REQUIRED" "auto-rollback failed (target=${prev_release_id}); manual recovery required"
      fi
    fi
  fi
  return 1
}

deploy_release() {
  local manifest="$1"
  local environment="$2"
  validate_environment "$environment"
  precheck "$manifest"
  local state_dir
  state_dir="$(release_state_dir "$environment")"
  acquire_deploy_lock "$state_dir"
  if [[ -f "$state_dir/stable.json" ]]; then
    cp "$state_dir/stable.json" "$state_dir/previous.json"
  fi
  activate_manifest "$manifest" "$environment" "$state_dir" true true
}

migrate_command() {
  local manifest="$1"
  local environment="$2"
  validate_environment "$environment"
  precheck "$manifest"
  local state_dir overlay
  state_dir="$(release_state_dir "$environment")"
  acquire_deploy_lock "$state_dir"
  overlay="$state_dir/migrate.compose.yml"
  render_overlay "$manifest" "$overlay"
  compose_args "$environment" "$overlay"
  docker compose "${COMPOSE_ARGS[@]}" config --quiet
  docker compose "${COMPOSE_ARGS[@]}" pull orchestrator
  run_pre_migration
}

verify_command() {
  local manifest="$1"
  local environment="$2"
  validate_environment "$environment"
  precheck "$manifest"
  local state_dir overlay
  state_dir="$(release_state_dir "$environment")"
  overlay="$state_dir/verify.compose.yml"
  mkdir -p "$state_dir"
  render_overlay "$manifest" "$overlay"
  compose_args "$environment" "$overlay"
  verify_release "$manifest"
}

rollback_command() {
  local environment="$1"
  validate_environment "$environment"
  local state_dir manifest state_file stable_manifest
  state_dir="$(release_state_dir "$environment")"
  manifest="$state_dir/previous.json"
  stable_manifest="$state_dir/stable.json"
  state_file="$(release_state_file "$state_dir")"
  precheck "$manifest"
  acquire_deploy_lock "$state_dir"
  local target_release_id source_release_id=""
  target_release_id="$(manifest_value "$manifest" "releaseId")"
  if [[ -f "$stable_manifest" ]]; then
    source_release_id="$(manifest_value "$stable_manifest" "releaseId")"
  fi
  local expected_current="${BATCH_RELEASE_EXPECTED_CURRENT_RELEASE_ID:-}"
  if [[ -n "$expected_current" && "$source_release_id" != "$expected_current" ]]; then
    echo "ERROR: current stable releaseId (${source_release_id:-<none>}) does not match expected (${expected_current}); refusing rollback" >&2
    return 1
  fi
  if [[ -f "$state_file" ]]; then
    local -a rb_args=(
      "$PYTHON_BIN" "$STATE_TOOL" begin-rollback
      --state-file "$state_file"
      --target-release-id "$target_release_id"
      --note "rollback requested (${source_release_id:-unknown} -> ${target_release_id})"
    )
    if [[ -n "$source_release_id" ]]; then
      rb_args+=(--source-release-id "$source_release_id")
    fi
    "${rb_args[@]}" >/dev/null
  fi
  if activate_manifest "$manifest" "$environment" "$state_dir" false false; then
    if [[ -f "$state_file" ]]; then
      "$PYTHON_BIN" "$STATE_TOOL" transition \
        --state-file "$state_file" \
        --to "ROLLED_BACK" \
        --note "rollback verified (active=${target_release_id})" >/dev/null
    fi
    return 0
  fi
  if [[ -f "$state_file" ]]; then
    "$PYTHON_BIN" "$STATE_TOOL" transition \
      --state-file "$state_file" \
      --to "RECOVERY_REQUIRED" \
      --note "rollback failed (target=${target_release_id})" >/dev/null
  fi
  return 1
}

state_admin_command() {
  local action="$1"
  local environment="$2"
  local note="${3:-}"
  validate_environment "$environment"
  batch_require_python
  local state_dir state_file
  state_dir="$(release_state_dir "$environment")"
  state_file="$(release_state_file "$state_dir")"
  if [[ "$action" == "status" ]]; then
    "$PYTHON_BIN" "$STATE_TOOL" status --state-file "$state_file"
    return $?
  fi
  acquire_deploy_lock "$state_dir"
  "$PYTHON_BIN" "$STATE_TOOL" "$action" --state-file "$state_file" --note "$note"
}

main() {
  local command="${1:-}"
  case "$command" in
    plan)
      [[ $# -eq 2 ]] || { usage; return 2; }
      batch_require_python
      validate_manifest "$2"
      render_overlay "$2" /dev/stdout
      ;;
    migrate)
      [[ $# -eq 3 ]] || { usage; return 2; }
      migrate_command "$2" "$3"
      ;;
    deploy)
      [[ $# -eq 3 ]] || { usage; return 2; }
      deploy_release "$2" "$3"
      ;;
    verify)
      [[ $# -eq 3 ]] || { usage; return 2; }
      verify_command "$2" "$3"
      ;;
    rollback)
      [[ $# -eq 2 ]] || { usage; return 2; }
      rollback_command "$2"
      ;;
    status)
      [[ $# -eq 2 ]] || { usage; return 2; }
      state_admin_command status "$2"
      ;;
    pause | cancel | mark-recovery)
      [[ $# -eq 2 || $# -eq 3 ]] || { usage; return 2; }
      state_admin_command "$command" "$2" "${3:-}"
      ;;
    *)
      usage
      return 2
      ;;
  esac
}

main "$@"
