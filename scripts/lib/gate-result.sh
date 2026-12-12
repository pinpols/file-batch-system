#!/usr/bin/env bash
# 用途：本地提交检查与 CI 门禁共用的分组、模式控制和结果输出格式。
# 用法：由调用脚本 source scripts/lib/gate-result.sh 后使用公共变量或函数。
# 本地提交检查与 CI 门禁共用的分组、模式控制和结果输出格式。

gate_mode_valid() {
  case "$1" in
    enforce|report|ignore) return 0 ;;
    *) return 1 ;;
  esac
}

gate_group_valid() {
  [[ "$1" =~ ^[a-z0-9][a-z0-9-]*$ ]]
}

gate_local_group_for_code() {
  case "$1" in
    PRE_COMMIT_DIFF_CHECK|PRE_COMMIT_UTF8_ENCODING*|PRE_COMMIT_COMMENT_LANGUAGE)
      printf 'hygiene'
      ;;
    PRE_COMMIT_*DOC*)
      printf 'docs'
      ;;
    PRE_COMMIT_*CONFIG*|PRE_COMMIT_*ENV*|PRE_COMMIT_*HELM*|PRE_COMMIT_FEATURE_SWITCH*|PRE_COMMIT_INFRASTRUCTURE_UTF8|PRE_COMMIT_PRODUCTION_OVERLAY)
      printf 'config'
      ;;
    PRE_COMMIT_*SBOM*|PRE_COMMIT_DEPENDENCY_*)
      printf 'supply-chain'
      ;;
    PRE_COMMIT_*JAVA*|PRE_COMMIT_*SHELL*|PRE_COMMIT_*MYBATIS*|PRE_COMMIT_MAPOF*|PRE_COMMIT_PIPELINE*|PRE_COMMIT_TEST_CONVENTIONS*)
      printf 'quality'
      ;;
    PRE_COMMIT_*|GATE_COLLECTION_SUMMARY)
      printf 'governance'
      ;;
    *) printf '%s' "${BATCH_GATE_GROUP:-general}" ;;
  esac
}

gate_control_error() {
  gate_result FAIL GATE_MODE_INVALID "门禁模式控制" 2 governance enforce "$1"
}

gate_mode_from_map() {
  local mapping="$1"
  local expected_key="$2"
  local entry
  local key
  local mode
  local matched=""
  local old_ifs="$IFS"
  IFS=','
  for entry in $mapping; do
    IFS="$old_ifs"
    if [[ "$entry" != *=* ]]; then
      gate_control_error "控制项缺少等号: ${entry}"
      return 2
    fi
    key="${entry%%=*}"
    mode="${entry#*=}"
    if [[ ! "$key" =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || ! gate_mode_valid "$mode"; then
      gate_control_error "无效控制项: ${entry}"
      return 2
    fi
    if [[ "$key" == "$expected_key" ]]; then
      matched="$mode"
    fi
    IFS=','
  done
  IFS="$old_ifs"
  printf '%s' "$matched"
}

# Bash 3.2（macOS 自带）不支持 ${var,,}，统一用 tr 归一化大小写。
gate_lowercase() {
  printf '%s' "$1" | tr '[:upper:]' '[:lower:]'
}

gate_resolve_mode() {
  local code="$1"
  local group="$2"
  local enabled
  local mode="${BATCH_GATE_MODE:-enforce}"
  local group_mode
  local code_mode

  enabled="$(gate_lowercase "${BATCH_GATE_ENABLED:-1}")"
  case "$enabled" in
    0|false|no|off) printf 'ignore'; return 0 ;;
    1|true|yes|on) ;;
    *)
      gate_control_error "BATCH_GATE_ENABLED=${enabled}"
      return 2
      ;;
  esac
  if ! gate_mode_valid "$mode"; then
    gate_control_error "BATCH_GATE_MODE=${mode}"
    return 2
  fi
  group_mode="$(gate_mode_from_map "${BATCH_GATE_GROUP_MODES:-}" "$group")" || return $?
  code_mode="$(gate_mode_from_map "${BATCH_GATE_MODES:-}" "$code")" || return $?
  [[ -z "$group_mode" ]] || mode="$group_mode"
  [[ -z "$code_mode" ]] || mode="$code_mode"
  printf '%s' "$mode"
}

gate_escape_field() {
  local value="${1:-}"
  value="${value//%/%25}"
  value="${value//|/%7C}"
  value="${value//$'\r'/%0D}"
  value="${value//$'\n'/%0A}"
  value="${value//$'\t'/%09}"
  printf '%s' "$value"
}

gate_decode_field() {
  local value="$2"
  value="${value//%09/$'\t'}"
  value="${value//%0D/$'\r'}"
  value="${value//%0A/$'\n'}"
  value="${value//%7C/|}"
  # 百分号最后还原，保留原文字面量%0A而不进行二次解码。
  value="${value//%25/%}"
  printf -v "$1" '%s' "$value"
}

gate_decision_file() {
  printf '%s\n' "${BATCH_GATE_DECISIONS_FILE:-}"
}

# 门禁决策记录：实际执行器在运行时输出 ID、是否执行和原因，供只读预检计划消费。
gate_decision_record() {
  local code="$1" decision="$2" reason="${3:-}"
  local decision_file
  decision_file="$(gate_decision_file)"
  [[ -n "$decision_file" ]] || return 0
  reason="${reason//$'\n'/ }"
  reason="${reason//$'\t'/ }"
  mkdir -p "$(dirname "$decision_file")" 2>/dev/null || return 0
  printf '%s\t%s\t%s\n' "$code" "$decision" "$reason" >>"$decision_file"
}

gate_emit_decision() {
  local code="$1" mode="$2"
  case "$mode" in
    ignore) gate_decision_record "$code" skipped "统一控制配置未执行该门禁" ;;
    *) gate_decision_record "$code" executed "" ;;
  esac
}

gate_result() {
  local status="$1" code="$2" name="$3" detail="${4:-0}"
  local group="${5:-${BATCH_GATE_GROUP:-general}}"
  local mode="${6:-${BATCH_GATE_MODE:-enforce}}" reason="${7:-}"
  local label action exit_code=0 result_exit=0 line
  case "$status" in
    PASS) label='✅ 通过'; action=none ;;
    FAIL) label='❌ 不通过'; action=fix_and_retry; exit_code="$detail" ;;
    REPORT) label='⚠️ 报告'; action=review_report; mode=report; exit_code="$detail" ;;
    SKIP)
      label='⏭️ 跳过'; action=none; mode=conditional
      reason="$detail"
      [[ "$reason" != 0 ]] || reason='未满足执行条件'
      ;;
    IGNORE)
      label='⏭️ 忽略'; action=none; mode=ignore
      if [[ -z "$reason" ]]; then
        if [[ "$detail" != 0 ]]; then reason="$detail"; else reason='统一控制配置未执行该门禁'; fi
      fi
      ;;
    *)
      status=FAIL; label='❌ 不通过'; action=fix_and_retry
      code=GATE_RESULT_INVALID_STATUS; mode=enforce; exit_code=2; result_exit=2
      reason='使用 PASS、FAIL、SKIP、REPORT 或 IGNORE 状态'
      ;;
  esac
  # 字段保持单行，不能让诊断中的管道或换行伪造第二条结果。
  line="${label} | code=$(gate_escape_field "$code") | gate=$(gate_escape_field "$name") | group=$(gate_escape_field "$group") | mode=$(gate_escape_field "$mode") | exit_code=$(gate_escape_field "$exit_code") | action=${action}"
  [[ -z "$reason" ]] || line+=" | reason=$(gate_escape_field "$reason")"
  if [[ "$status" == FAIL ]]; then printf '%s\n' "$line" >&2; else printf '%s\n' "$line"; fi
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then printf -- '- %s\n' "$line" >>"$GITHUB_STEP_SUMMARY"; fi
  return "$result_exit"
}

gate_filter_legacy_status_lines() {
  local line
  while IFS= read -r line || [[ -n "$line" ]]; do
    case "$line" in
      '✅ 通过 | code='*|'❌ 不通过 | code='*|'⚠️ 报告 | code='*|'⏭️ 忽略 | code='*|'⏭️ 跳过 | code='*)
        if [[ "$line" != *' | group='* || "$line" != *' | mode='* ]]; then
          # 旧失败、报告和跳过仍可能携带唯一原因，作为诊断保留而非权威结果。
          [[ "$line" == '✅ 通过 | code='* ]] || printf '诊断 | %s\n' "$line"
          continue
        fi
        ;;
    esac
    printf '%s\n' "$line"
  done
}

gate_stats_file() {
  printf '%s\n' "${BATCH_GATE_STATS_FILE:-}"
}

gate_section() {
  local num="$1" title="$2"
  local prefix="" reset=""
  if [[ "${CI:-0}" != "1" && -t 1 ]]; then
    prefix='\033[1;34m'
    reset='\033[0m'
  fi
  printf '\n%b━━ [%s] %s ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━%b\n' "$prefix" "$num" "$title" "$reset"
}

gate_record_stat() {
  local stats_file status code name group mode exit_code duration
  stats_file="$(gate_stats_file)"
  [[ -n "$stats_file" ]] || return 0
  status="$1"
  code="$(gate_escape_field "$2")"
  name="$(gate_escape_field "$3")"
  group="$(gate_escape_field "${4:-${BATCH_GATE_GROUP:-general}}")"
  mode="$(gate_escape_field "${5:-enforce}")"
  exit_code="${6:-0}"
  duration="${7:-0}"
  mkdir -p "$(dirname "$stats_file")" 2>/dev/null || return 0
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$status" "$code" "$name" "$group" "$mode" "$exit_code" "$duration" >>"$stats_file"
}

gate_print_summary() {
  local title="${1:-本地门禁汇总}"
  local stats_file
  stats_file="$(gate_stats_file)"
  [[ -n "$stats_file" && -s "$stats_file" ]] || return 0

  local total=0 pass_count=0 fail_count=0 report_count=0 skip_count=0 ignore_count=0 total_sec=0
  local status code name group mode exit_code duration badge
  while IFS=$'\t' read -r status code name group mode exit_code duration; do
    total=$((total + 1))
    total_sec=$((total_sec + ${duration:-0}))
    case "$status" in
      PASS) pass_count=$((pass_count + 1)) ;;
      FAIL) fail_count=$((fail_count + 1)) ;;
      REPORT) report_count=$((report_count + 1)) ;;
      SKIP) skip_count=$((skip_count + 1)) ;;
      IGNORE) ignore_count=$((ignore_count + 1)) ;;
    esac
  done <"$stats_file"

  local color_head="" color_reset=""
  if [[ "${CI:-0}" != "1" && -t 1 ]]; then
    if ((fail_count > 0)); then
      color_head='\033[1;31m'
    else
      color_head='\033[1;32m'
    fi
    color_reset='\033[0m'
  fi

  printf '\n%b┌──────────────────────────────────────────────────────────────────────────────┐%b\n' "$color_head" "$color_reset"
  printf '%b│ %s · 共 %d 项 · 通过 %d · 失败 %d · 报告 %d · 跳过 %d · 忽略 %d · 耗时 %ds%b\n' \
    "$color_head" "$title" "$total" "$pass_count" "$fail_count" "$report_count" "$skip_count" "$ignore_count" "$total_sec" "$color_reset"
  printf '%b├────┬──────────┬───────────────────────────────────────────┬────────────┬──────┤%b\n' "$color_head" "$color_reset"
  printf '│ ## │ 状态     │ 检查项 (CODE)                             │ 分组       │ 耗时 │\n'
  printf '├────┼──────────┼───────────────────────────────────────────┼────────────┼──────┤\n'

  local idx=0
  while IFS=$'\t' read -r status code name group mode exit_code duration; do
    idx=$((idx + 1))
    gate_decode_field code "$code"
    gate_decode_field name "$name"
    gate_decode_field group "$group"
    case "$status" in
      PASS) badge='✅ 通过' ;;
      FAIL) badge='❌ 不通过' ;;
      REPORT) badge='⚠️ 报告' ;;
      SKIP) badge='⏭️ 跳过' ;;
      IGNORE) badge='⏭️ 忽略' ;;
      *) badge="$status" ;;
    esac
    printf '│ %02d │ %-8s │ %s (%s) │ %-10s │ %3ds │\n' "$idx" "$badge" "$name" "$code" "$group" "${duration:-0}"
  done <"$stats_file"
  printf '%b└────┴──────────┴───────────────────────────────────────────┴────────────┴──────┘%b\n' "$color_head" "$color_reset"
}

gate_run() {
  if (($# < 2)); then gate_control_error 'gate_run 缺少 CODE 或名称'; return 2; fi
  local code="$1"
  local name="$2"
  shift 2
  local group="${BATCH_GATE_GROUP:-general}"
  local mode
  local start_sec=$SECONDS
  local elapsed=0
  if (($# > 0)) && [[ "$1" == --group ]]; then
    if (($# < 2)); then gate_control_error '--group 缺少值'; return 2; fi
    group="$2"; shift 2
  fi
  if [[ "$group" == local-pre-commit ]]; then
    group="$(gate_local_group_for_code "$code")"
  fi
  if ! gate_group_valid "$group"; then
    gate_control_error "无效门禁分组: ${group}"
    return 2
  fi
  if (($# == 0)); then
    gate_control_error "${code} 缺少执行命令"
    return 2
  fi
  mode="$(gate_resolve_mode "$code" "$group")" || return $?

  gate_emit_decision "$code" "$mode"
  if [[ "$mode" == ignore ]]; then
    gate_record_stat IGNORE "$code" "$name" "$group" "$mode" 0 0
    gate_result IGNORE "$code" "$name" "统一控制配置未执行该门禁" "$group" "$mode"
    return 0
  fi
  if "$@" > >(gate_filter_legacy_status_lines) 2> >(gate_filter_legacy_status_lines >&2); then
    elapsed=$((SECONDS - start_sec))
    gate_record_stat PASS "$code" "$name" "$group" "$mode" 0 "$elapsed"
    gate_result PASS "$code" "$name" 0 "$group" "$mode"
  else
    local exit_code=$?
    elapsed=$((SECONDS - start_sec))
    if [[ "$mode" == report ]]; then
      gate_record_stat REPORT "$code" "$name" "$group" "$mode" "$exit_code" "$elapsed"
      gate_result REPORT "$code" "$name" "$exit_code" "$group" "$mode"
      return 0
    fi
    gate_record_stat FAIL "$code" "$name" "$group" "$mode" "$exit_code" "$elapsed"
    gate_result FAIL "$code" "$name" "$exit_code" "$group" "$mode"
    if [[ "${BATCH_GATE_COLLECT:-0}" == "1" ]]; then
      gate_record_failure "$code" "$name" "$exit_code" "$group" "$mode"
      return 0
    fi
    return "$exit_code"
  fi
}

gate_failure_file() {
  printf '%s\n' "${BATCH_GATE_FAILURE_FILE:-${RUNNER_TEMP:-${TMPDIR:-/tmp}}/batch-gate-failures.tsv}"
}

gate_record_failure() {
  local failure_file encoded_code encoded_name encoded_group encoded_mode
  failure_file="$(gate_failure_file)"
  encoded_code="$(gate_escape_field "$1")"
  encoded_name="$(gate_escape_field "$2")"
  encoded_group="$(gate_escape_field "${4:-${BATCH_GATE_GROUP:-general}}")"
  encoded_mode="$(gate_escape_field "${5:-enforce}")"
  mkdir -p "$(dirname "$failure_file")"
  printf '%s\t%s\t%s\t%s\t%s\n' "$encoded_code" "$3" "$encoded_name" "$encoded_group" "$encoded_mode" >>"$failure_file"
}

gate_reset_collected() {
  rm -f "$(gate_failure_file)"
}

gate_assert_collected() {
  local failure_file
  failure_file="$(gate_failure_file)"
  gate_print_summary "${BATCH_GATE_SUMMARY_TITLE:-本地门禁汇总}"
  if [[ ! -s "$failure_file" ]]; then
    gate_result PASS GATE_COLLECTION_SUMMARY "门禁失败汇总" 0 "${BATCH_GATE_GROUP:-general}"
    return 0
  fi
  local count=0 code exit_code name group mode
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then printf '### 门禁失败汇总\n\n' >>"$GITHUB_STEP_SUMMARY"; fi
  while IFS=$'\t' read -r code exit_code name group mode; do
    gate_decode_field code "$code"
    gate_decode_field name "$name"
    gate_decode_field group "$group"
    gate_decode_field mode "$mode"
    ((count += 1))
    gate_result FAIL "$code" "$name" "$exit_code" "${group:-general}" "${mode:-enforce}"
  done <"$failure_file"
  gate_result FAIL GATE_COLLECTION_SUMMARY "门禁失败汇总" 1 "${BATCH_GATE_GROUP:-general}" enforce "${count} 项门禁失败"
  return 1
}

gate_skip() {
  gate_decision_record "$1" skipped "${3:-${2:-}}"
  gate_record_stat SKIP "$1" "$2" "${BATCH_GATE_GROUP:-general}" conditional 0 0
  gate_result SKIP "$1" "$2" "$3"
}

gate_report_on_exit() {
  GATE_RESULT_CODE="$1"
  GATE_RESULT_NAME="$2"
  trap 'gate_report_exit "$?"' EXIT
}

gate_report_exit() {
  local exit_code="$1"
  trap - EXIT
  if ((exit_code == 0)); then
    gate_result PASS "$GATE_RESULT_CODE" "$GATE_RESULT_NAME"
  else
    gate_result FAIL "$GATE_RESULT_CODE" "$GATE_RESULT_NAME" "$exit_code"
  fi
  exit "$exit_code"
}
