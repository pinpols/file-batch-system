#!/usr/bin/env bash
# 用途：为 CI 中的 Maven 命令增加「仅针对依赖解析类瞬态失败」的重试，避免 Maven Central 抖动把测试分片判红。
# 用法：bash scripts/ci/run-maven-with-resolution-retry.sh -- ./mvnw test -pl batch-common -B
#       MAVEN_RESOLUTION_RETRY_{ATTEMPTS,BACKOFF_SECONDS} 配置次数和退避。
#       MAVEN_RESOLUTION_RETRY_BUDGET_SECONDS 启用累计预算和指数退避，JITTER_SECONDS 配置随机抖动上限。
set -uo pipefail

if [[ "${1:-}" != "--" || $# -lt 2 ]]; then
    echo "usage: $0 -- <maven command...>" >&2
    exit 2
fi
shift

attempts="${MAVEN_RESOLUTION_RETRY_ATTEMPTS:-3}"
backoff_seconds="${MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS:-30}"
budget_seconds="${MAVEN_RESOLUTION_RETRY_BUDGET_SECONDS:-0}"
jitter_seconds="${MAVEN_RESOLUTION_RETRY_JITTER_SECONDS:-0}"
if [[ ! "$attempts" =~ ^[1-9][0-9]?$ || ! "$backoff_seconds" =~ ^(0|[1-9][0-9]{0,2})$ ||
      ! "$budget_seconds" =~ ^(0|[1-9][0-9]{0,3})$ || ! "$jitter_seconds" =~ ^(0|[1-9][0-9]?)$ ]]; then
    echo "Maven 重试参数无效：次数须为 1–99，退避 0–999 秒，预算 0–9999 秒，抖动 0–99 秒" >&2
    exit 2
fi
if ((jitter_seconds > 0 && budget_seconds == 0)); then
    echo "Maven 重试抖动要求启用时间预算" >&2
    exit 2
fi

# Maven 的解析诊断同时包含传输对象和可恢复的 HTTP/网络原因，同时覆盖 mvnw 自身下载 Maven 发行包失败。
transfer_pattern='Could not transfer (artifact|metadata)|failed to transfer'
transient_pattern='(status( code)?[:= ]+|HTTP[/0-9.]* +)(429|500|502|503|504)([^0-9]|$)|Too Many Requests|Bad Gateway|Service Unavailable|Gateway Timeout|Connection (reset|refused)|([Cc]onnect|[Rr]ead) timed out|UnknownHostException|Temporary failure in name resolution'
wrapper_download_pattern='(wget|curl):.*Failed to fetch|Failed to download .*apache-maven|cannot download .*apache-maven'
build_failure_pattern='\[ERROR\].*(COMPILATION (ERROR|FAILURE)|There are test failures|Tests run:.*(Failures|Errors): [1-9][0-9]*)'

log_file="$(mktemp)" || exit 2
trap 'rm -f "$log_file"' EXIT
maven_args="${MAVEN_ARGS:-}"
command=("$@")
deadline=0
next_backoff="$backoff_seconds"
last_transient_status=0

exhausted() {
    printf 'TRANSIENT_RESOLUTION_EXHAUSTED reason=%s attempt=%s/%s exit_code=%s，放弃重试\n' \
        "$1" "$attempt" "$attempts" "$last_transient_status" >&2
    exit "$last_transient_status"
}

for ((attempt = 1; attempt <= attempts; attempt++)); do
    if ((deadline > 0)); then
        remaining=$((deadline - SECONDS))
        ((remaining > 0)) || exhausted retry_budget
        command=(env LC_ALL=C "$timeout_bin" --verbose --kill-after=5 "$remaining" "$@")
    fi
    MAVEN_ARGS="$maven_args" "${command[@]}" 2>&1 | tee "$log_file"
    pipeline_status=("${PIPESTATUS[@]}")
    status="${pipeline_status[0]}"
    if [[ "${pipeline_status[1]}" -ne 0 ]]; then
        exit "${pipeline_status[1]}"
    fi
    if [[ "$status" -eq 0 ]]; then
        exit 0
    fi
    if grep -Eiq "$build_failure_pattern" "$log_file"; then
        exit "$status"
    fi
    if ((deadline > 0 && (status == 124 || status == 137))) &&
       grep -Eq '^(.*\/)?g?timeout: sending signal (TERM|KILL) to command' "$log_file"; then
        exhausted retry_timeout
    fi
    if ! grep -Eiq "\[(ERROR|FATAL)\].*($transfer_pattern).*($transient_pattern)" "$log_file" &&
       ! grep -Eiq "$wrapper_download_pattern" "$log_file"; then
        exit "$status"
    fi
    last_transient_status="$status"
    ((attempt < attempts)) || exhausted attempts

    wait_seconds=$((backoff_seconds * attempt))
    if ((budget_seconds > 0)); then
        # 首次构建仍受 job 自身超时约束。总重试预算从首个瞬态失败开始。
        if ((deadline == 0)); then
            deadline=$((SECONDS + budget_seconds))
        fi
        wait_seconds=$((next_backoff + RANDOM % (jitter_seconds + 1)))
        ((wait_seconds < deadline - SECONDS)) || exhausted retry_budget
        if ((attempt == 1)); then
            timeout_bin="$(command -v gtimeout || command -v timeout)" || {
                echo "有时间预算的 Maven 重试需要 GNU timeout" >&2
                exit 2
            }
        fi
        next_backoff=$((2 * next_backoff))
    fi
    echo "依赖解析类瞬态失败（第 ${attempt}/${attempts} 次），${wait_seconds}s 后重试" >&2
    sleep "$wait_seconds" || exit "$status"
    # 强制重新检查失配的 release 和快照，让 Maven 自己管理本地解析标记。
    maven_args="${MAVEN_ARGS:+$MAVEN_ARGS }-U"
done
