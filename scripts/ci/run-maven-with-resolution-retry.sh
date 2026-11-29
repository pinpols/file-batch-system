#!/usr/bin/env bash
# 用途：为 CI 中的 Maven 命令增加「仅针对依赖解析类瞬态失败」的重试，避免 Maven Central 抖动把测试分片判红。
# 用法：bash scripts/ci/run-maven-with-resolution-retry.sh -- ./mvnw test -pl batch-common -B
#       重试次数与退避可用 MAVEN_RESOLUTION_RETRY_ATTEMPTS / MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS 覆盖。
set -uo pipefail

if [[ "${1:-}" != "--" || $# -lt 2 ]]; then
    echo "usage: $0 -- <maven command...>" >&2
    exit 2
fi
shift

attempts="${MAVEN_RESOLUTION_RETRY_ATTEMPTS:-3}"
backoff_seconds="${MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS:-30}"
if [[ ! "$attempts" =~ ^[1-9][0-9]?$ || ! "$backoff_seconds" =~ ^(0|[1-9][0-9]{0,2})$ ]]; then
    echo "Maven 重试参数无效：次数须为 1–99，退避须为 0–999 秒" >&2
    exit 2
fi

# Maven 的解析诊断同时包含传输对象和可恢复的 HTTP/网络原因。
transfer_pattern='Could not transfer (artifact|metadata)|failed to transfer'
transient_pattern='(status( code)?[:= ]+|HTTP[/0-9.]* +)(429|500|502|503|504)([^0-9]|$)|Too Many Requests|Bad Gateway|Service Unavailable|Gateway Timeout|Connection (reset|refused)|([Cc]onnect|[Rr]ead) timed out|UnknownHostException|Temporary failure in name resolution'
build_failure_pattern='\[ERROR\].*(COMPILATION (ERROR|FAILURE)|There are test failures|Tests run:.*(Failures|Errors): [1-9][0-9]*)'

log_file="$(mktemp)" || exit 2
trap 'rm -f "$log_file"' EXIT
maven_args="${MAVEN_ARGS:-}"

for ((attempt = 1; attempt <= attempts; attempt++)); do
    MAVEN_ARGS="$maven_args" "$@" 2>&1 | tee "$log_file"
    pipeline_status=("${PIPESTATUS[@]}")
    status="${pipeline_status[0]}"
    if [[ "${pipeline_status[1]}" -ne 0 ]]; then
        exit "${pipeline_status[1]}"
    fi
    if [[ "$status" -eq 0 ]]; then
        exit 0
    fi
    if grep -Eiq "$build_failure_pattern" "$log_file" ||
       ! grep -Eiq "\[ERROR\].*($transfer_pattern).*($transient_pattern)" "$log_file"; then
        exit "$status"
    fi
    if [[ "$attempt" -ge "$attempts" ]]; then
        echo "依赖解析在 ${attempts} 次尝试后仍失败，放弃重试" >&2
        exit "$status"
    fi
    wait_seconds=$((backoff_seconds * attempt))
    echo "依赖解析类瞬态失败（第 ${attempt}/${attempts} 次），${wait_seconds}s 后重试" >&2
    sleep "$wait_seconds" || exit "$status"
    # 强制重新检查失配的 release 和快照，让 Maven 自己管理本地解析标记。
    maven_args="${MAVEN_ARGS:+$MAVEN_ARGS }-U"
done
