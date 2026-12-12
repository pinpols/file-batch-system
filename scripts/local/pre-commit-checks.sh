#!/usr/bin/env bash
# 用途：提交前轻量门禁：只对暂存区命中的文件域执行对应检查。
# 用法：在仓库根目录执行 bash scripts/local/pre-commit-checks.sh；参数与前置环境见下方说明及所属 README。
# 提交前轻量门禁：只对暂存区命中的文件域执行对应检查。
set -euo pipefail

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)"
cd "$ROOT"
# shellcheck source=../lib/python-runtime.sh
source "$ROOT/scripts/lib/python-runtime.sh"
source "$ROOT/scripts/lib/gate-result.sh"
# 只读决策模式：复用本脚本的条件路由，只记录门禁 ID 与原因，不执行检查、不写索引。
if [[ "${PRE_COMMIT_DECISION_ONLY:-0}" == "1" ]]; then
  gate_run() { gate_decision_record "$1" planned "${2:-}"; }
  gate_skip() { gate_decision_record "$1" skipped "${3:-${2:-}}"; }
fi
batch_require_python
export BATCH_GATE_GROUP="${BATCH_GATE_GROUP:-local-pre-commit}"

# 门禁自测会创建临时 Git 仓库，不能继承提交 hook 的仓库与索引变量。
run_python_unit_tests() (
  unset BATCH_GATE_STATS_FILE BATCH_GATE_FAILURE_FILE BATCH_GATE_SUMMARY_TITLE
  while IFS= read -r variable; do
    unset "$variable"
  done < <(git rev-parse --local-env-vars)
  "$PYTHON_BIN" -m unittest "$@"
)

staged_files=()
if [[ "${PRE_COMMIT_DECISION_ONLY:-0}" == "1" && -n "${PRE_COMMIT_PLAN_FILE:-}" ]]; then
  while IFS= read -r file; do
    [[ -n "$file" ]] && staged_files+=("$file")
  done < "$PRE_COMMIT_PLAN_FILE"
else
  while IFS= read -r -d '' file; do
    staged_files+=("$file")
  done < <(git diff --cached --name-only --diff-filter=ACMRD --no-renames -z)
fi

if ((${#staged_files[@]} == 0)); then
  gate_skip PRE_COMMIT_NO_STAGED_FILES pre-commit 暂存区为空
  exit 0
fi

if [[ "${PRE_COMMIT_DECISION_ONLY:-0}" == "1" && -n "${PRE_COMMIT_PLAN_FILE:-}" ]]; then
  staged_scopes="${PRE_COMMIT_PLAN_SCOPES:-}"
else
  staged_scopes_json="$($PYTHON_BIN scripts/ci/detect-change-scope.py --staged --json)"
  staged_scopes="$(printf '%s' "$staged_scopes_json" | "$PYTHON_BIN" -c 'import json,sys; print(" ".join(json.load(sys.stdin)["scopes"]))')"
fi
scope_has() {
  [[ " ${staged_scopes} " == *" $1 "* ]]
}

BATCH_GATE_COLLECT=1
BATCH_GATE_FAILURE_FILE="$(mktemp "${TMPDIR:-/tmp}/pre-commit-gates.XXXXXX")"
BATCH_GATE_STATS_FILE="$(mktemp "${TMPDIR:-/tmp}/pre-commit-stats.XXXXXX")"
BATCH_GATE_SUMMARY_TITLE="本地 pre-commit 门禁汇总"
export BATCH_GATE_COLLECT BATCH_GATE_FAILURE_FILE BATCH_GATE_STATS_FILE BATCH_GATE_SUMMARY_TITLE
trap 'rm -f "$BATCH_GATE_FAILURE_FILE" "$BATCH_GATE_STATS_FILE"' EXIT
gate_reset_collected
if [[ "${PRE_COMMIT_DECISION_ONLY:-0}" != "1" ]] && declare -f gate_section >/dev/null; then
  gate_section 01 "本地 pre-commit 提交前门禁"
fi

gate_run PRE_COMMIT_COMMENT_LANGUAGE "注释语言增量预检" \
  "$PYTHON_BIN" scripts/ci/check-comment-language.py --staged

gate_run PRE_COMMIT_DIFF_CHECK "暂存区空白与冲突标记" git diff --cached --check
gate_run PRE_COMMIT_UTF8_ENCODING "仓库文本 UTF-8 编码" \
  "$PYTHON_BIN" scripts/ci/check-utf8-encoding.py --staged

java_files=()
suppression_files=()
shell_files=()
mapper_resource_files=()
plan_head=""
if [[ "${PRE_COMMIT_DECISION_ONLY:-0}" == "1" ]]; then
  plan_head="${PRE_COMMIT_PLAN_HEAD:-}"
fi

source_exists() {
  if [[ -n "$plan_head" ]]; then
    git cat-file -e "$plan_head:$1" 2>/dev/null
  else
    [[ -f "$1" ]]
  fi
}

docs_changed=0
scripts_changed=0
contract_governance_changed=0
workflow_changed=0
loc_affecting_changed=0
env_file_changed=0
config_default_changed=0
sdk_changed=0
feature_switch_changed=0
env_governance_changed=0
maven_descriptor_changed=0
helm_changed=0
config_registry_changed=0
sim_xlsx_fixture_changed=0
worker_grants_changed=0
migration_changed=0
api_contract_changed=0
test_java_changed=0
biz_table_changed=0
sql_script_changed=0
baseline_changed=0
observability_changed=0
for file in "${staged_files[@]}"; do
  case "$file" in
    docs/governance/java-contract-governance*.json|scripts/ci/check-java-contract-governance.py|scripts/ci/tests/test_check_java_contract_governance.py)
      contract_governance_changed=1
      ;;
  esac
  if [[ "$file" == *.java ]] && source_exists "$file"; then
    java_files+=("$file")
    [[ "$file" == */src/test/* ]] && test_java_changed=1
  fi
  if [[ "$file" == batch-console-api/src/main/* || "$file" == docs/api/* || "$file" == scripts/ci/check-api-field-naming.py || "$file" == scripts/ci/check-console-openapi-paths.py ]]; then
    api_contract_changed=1
  fi
  if [[ "$file" == db/migration/* || "$file" == scripts/db/business/* || "$file" == scripts/ci/check-biz-table-tenant-rls.py ]]; then
    biz_table_changed=1
  fi
  if [[ "$file" == scripts/*.sql || "$file" == scripts/**/*.sql || "$file" == load-tests/sql/*.sql || "$file" == load-tests/sql/**/*.sql ]]; then
    sql_script_changed=1
  fi
  if [[ "$file" == scripts/ci/baselines/* || "$file" == docs/governance/*baseline* || "$file" == scripts/ci/check-governance-baseline-expansion.py ]]; then
    baseline_changed=1
  fi
  if [[ "$file" == deploy/docker/observability/* || "$file" == docker-compose*.yml || "$file" == helm/* || "$file" == scripts/ci/check-observability-contract.py ]]; then
    observability_changed=1
  fi
  if [[ "$file" == */src/main/resources/application*.yml || "$file" == */src/main/resources/application*.yaml ]] && source_exists "$file"; then
    suppression_files+=("$file")
  fi
  if [[ "$file" == *.sh || "$file" == .githooks/pre-commit || "$file" == .githooks/pre-push ]] && source_exists "$file"; then
    shell_files+=("$file")
  fi
  if [[ "$file" == */src/main/resources/mapper/*.xml || "$file" == */src/main/resources/mapper/**/*.xml ]]; then
    mapper_resource_files+=("$file")
  fi
  [[ "$file" == *.md || "$file" == docs/* ]] && docs_changed=1
  [[ "$file" == scripts/* || "$file" == load-tests/scripts/* || "$file" == .githooks/* ]] && scripts_changed=1
  [[ "$file" == .github/workflows/* || "$file" == .github/actions/* ]] && workflow_changed=1
  [[ "$file" == db/migration/V*__*.sql ]] && migration_changed=1
  [[ "$file" == .env* ]] && env_file_changed=1
  if [[ "$file" != .github/* ]]; then
    [[ "$file" == *.yml || "$file" == *.yaml || "$file" == docker-compose*.yml || "$file" == .env* ]] \
      && config_default_changed=1
    [[ "$file" == docs/runbook/feature-switch-registry.yml || "$file" == *.yml || "$file" == *.yaml || "$file" == docker-compose*.yml ]] \
      && feature_switch_changed=1
  fi
  [[ "$file" == sdk/* ]] && sdk_changed=1
  [[ "$file" == .env* || "$file" == docs/runbook/environment-variable-governance.md || "$file" == docs/runbook/feature-switches.md || "$file" == docs/runbook/config-ops-tiering.md || "$file" == scripts/ci/check-env-variable-governance.py ]] \
    && env_governance_changed=1
  [[ "$file" == pom.xml || "$file" == */pom.xml ]] && maven_descriptor_changed=1
  [[ "$file" == helm/* ]] && helm_changed=1
  # Worker 或控制面 SQL、授权生成器变化时重新校验平台库最小授权清单（ARCH-20261103-01）。
  [[ "$file" == batch-worker/*/src/main/* || "$file" == scripts/db/*platform-worker* \
    || "$file" == scripts/db/*platform-control-plane* || "$file" == batch-console-api/src/main/* \
    || "$file" == batch-trigger/src/main/* || "$file" == batch-orchestrator/src/main/* \
    || "$file" == batch-common/src/main/resources/mapper/BusinessTenantPlacementMapper.xml \
    || "$file" == batch-common/src/main/java/io/github/pinpols/batch/common/stateful/StatefulBackendGuard.java ]] \
    && worker_grants_changed=1
  [[ "$file" == test-data/tenant-config-packages/*.xlsx \
    || "$file" == batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/excel/ConfigPackageExcelSchema.java \
    || "$file" == scripts/sim/fix-fixture-xlsx.py \
    || "$file" == scripts/local/append-tenant-coverage.py \
    || "$file" == scripts/local/gen-default-tenant-excel.py ]] \
    && sim_xlsx_fixture_changed=1
  if [[ "$file" == */src/main/java/*.java ]] \
    && grep -Fq "${file}#" docs/runbook/config-governance-registry.yml; then
    config_registry_changed=1
  fi
  if [[ "$file" != docs/* && "$file" != db/migration/* ]]; then
    case "$file" in
      *.java|*.sh|*.py|*.yml|*.yaml|*.xml|*.ts|*.tsx|*.rs|*.go|*.toml|*.properties|*.sql)
        loc_affecting_changed=1
        ;;
    esac
  fi
done

if scope_has scripts; then
  scripts_changed=1
fi

# 测试与诊断入口：只验证暂存快照与触发域，不执行门禁、不调用 Maven。
if [[ "${PRE_COMMIT_DRY_RUN:-0}" == "1" ]]; then
  dry_run_partial=()
  for file in "${java_files[@]:-}"; do
    [[ -n "$file" ]] || continue
    if ! git diff --quiet -- "$file"; then
      dry_run_partial+=("$file")
    fi
  done
  if ((${#dry_run_partial[@]} > 0)); then
    printf '❌ PRE_COMMIT_PARTIAL_STAGE: %s\n' "${dry_run_partial[@]}"
    exit 1
  fi
  printf 'scopes=%s\n' "$staged_scopes"
  printf 'java=%s scripts=%s workflow=%s docs=%s config=%s migration=%s mapper=%s\n' \
    "${#java_files[@]}" "$scripts_changed" "$workflow_changed" "$docs_changed" \
    "$config_default_changed" "$migration_changed" "${#mapper_resource_files[@]}"
  exit 0
fi
if scope_has docs; then
  docs_changed=1
fi

config_diff=(--cached)
if [[ "${PRE_COMMIT_DECISION_ONLY:-0}" == "1" && -n "${PRE_COMMIT_PLAN_BASE:-}" ]]; then
  config_diff=("$PRE_COMMIT_PLAN_BASE" "$PRE_COMMIT_PLAN_HEAD")
fi
if git diff "${config_diff[@]}" -G'@ConfigurationProperties' --name-only -- '*.java' | grep . >/dev/null; then
  config_registry_changed=1
fi

if ((${#java_files[@]} > 0)); then
  suppression_files+=("${java_files[@]}")
  # 部分暂存时无法安全地把格式化结果回写到索引而不带入未暂存修改：明确失败并提示处置。
  partial_java=()
  if [[ -z "$plan_head" ]]; then
    for file in "${java_files[@]}"; do
      if ! git diff --quiet -- "$file"; then
        partial_java+=("$file")
      fi
    done
  fi
  if ((${#partial_java[@]} > 0)); then
    printf '❌ 不通过 | code=PRE_COMMIT_PARTIAL_STAGE | gate=暂存快照完整性 | group=quality | mode=enforce | exit_code=1 | action=fix_and_retry | reason=Java 文件存在同路径未暂存修改，格式化会污染暂存快照
' >&2
    printf '  %s\n' "${partial_java[@]}" >&2
    printf '请先 git add 该文件，或用 git stash push --keep-index 暂存后再提交。\n' >&2
    exit 1
  fi
  java_modules=()
  module_fallback=0
  for file in "${java_files[@]}"; do
    case "$file" in
      */src/*) java_modules+=("${file%%/src/*}") ;;
      *) module_fallback=1; break ;;
    esac
  done
  unique_java_modules=()
  if ((module_fallback == 0)); then
    while IFS= read -r module; do
      [[ -n "$module" ]] || continue
      unique_java_modules+=("$module")
    done < <(printf '%s\n' "${java_modules[@]}" | sort -u)
    for module in "${unique_java_modules[@]}"; do
      if ! source_exists "$module/pom.xml"; then
        module_fallback=1
        break
      fi
    done
  fi
  spotless_command=(./mvnw -q)
  if ((module_fallback == 0)); then
    for module in "${unique_java_modules[@]}"; do
      spotless_command+=(-pl "$module")
    done
    spotless_command+=(spotless:apply)
  else
    spotless_command=(./mvnw -q spotless:apply)
  fi
  # Spotless 对绝对路径匹配正则，逗号用于分隔多个路径。
  spotless_files=$("$PYTHON_BIN" -c '
import re
import sys
from pathlib import Path

print(",".join(re.escape(str(Path(path).absolute())).replace(",", r"\x2c") for path in sys.argv[1:]))
' "${java_files[@]}")
  gate_run PRE_COMMIT_SPOTLESS "Java Spotless 格式化（${#java_files[@]} 个文件）" \
    "${spotless_command[@]}" "-DspotlessFiles=$spotless_files"
  gate_run PRE_COMMIT_JAVA_LOGGING "Java 日志与异常输出治理" \
    "$PYTHON_BIN" scripts/ci/check-java-logging-governance.py "${java_files[@]}"
  gate_run PRE_COMMIT_JAVA_CONTRACT "Java 固定契约与协议值治理" \
    "$PYTHON_BIN" scripts/ci/check-java-contract-governance.py "${java_files[@]}"
  gate_run PRE_COMMIT_JAVA_READABILITY "Java 可读性约定" \
    "$PYTHON_BIN" scripts/ci/check-java-readability.py "${java_files[@]}"
  gate_run PRE_COMMIT_JAVA_FQN_DIFF "禁止新增 Java 全限定类型名" \
    "$PYTHON_BIN" scripts/ci/check-java-fqn-diff.py --staged
  gate_run PRE_COMMIT_KEY_LITERALS "关键业务键字面量治理" \
    "$PYTHON_BIN" scripts/ci/check-key-literals.py
  if ((test_java_changed == 1)); then
    gate_run PRE_COMMIT_NO_SILENT_DISABLED_TESTS "禁止裸 @Disabled 测试" \
      bash scripts/ci/check-no-silent-disabled-tests.sh
  fi
  gate_run PRE_COMMIT_JAVA_LOMBOK_INJECTION "Java Lombok 与依赖注入规约" \
    "$PYTHON_BIN" scripts/ci/check-java-lombok-injection.py --staged
  gate_run PRE_COMMIT_JAVA_TEXT_BLOCK_STYLE "Java 文本块格式" \
    "$PYTHON_BIN" scripts/ci/check-java-text-block-style.py "${java_files[@]}"
  gate_run PRE_COMMIT_JAVA_STRUCTURED_STRING_CONCAT "Java 结构化多行字符串" \
    "$PYTHON_BIN" scripts/ci/check-java-structured-string-concat.py "${java_files[@]}"
  gate_run PRE_COMMIT_JAVA_SUPPRESSION_REGISTRY "Java 抑制项注册表" \
    "$PYTHON_BIN" scripts/ci/check-java-suppression-registry.py "${suppression_files[@]}"
  gate_run PRE_COMMIT_MAPOF_NULL_VALUES "Map/List/Set.of 空值风险" \
    "$PYTHON_BIN" scripts/ci/check-mapof-null-values.py "${java_files[@]}"
  # 摘要键契约是跨文件的(回灌键 ↔ buildOutputSummary ↔ 前端计数键),不做单文件裁剪,直接全仓扫描。
  gate_run PRE_COMMIT_PIPELINE_SUMMARY_KEYS "Pipeline 摘要键契约" \
    "$PYTHON_BIN" scripts/ci/check-pipeline-summary-keys.py
  # 按 Git 测试源码清单扫描全仓，口径见 docs/coding-conventions.md §14。
  gate_run PRE_COMMIT_TEST_CONVENTIONS "测试代码约定" \
    "$PYTHON_BIN" scripts/ci/check-test-conventions.py --check-baseline docs/governance/test-conventions-baseline.txt
  if [[ "${PRE_COMMIT_DECISION_ONLY:-0}" != "1" ]]; then
    for file in "${java_files[@]}"; do
      [[ -f "$file" ]] && git add -- "$file"
    done
  fi
fi

if ((${#suppression_files[@]} > 0 && ${#java_files[@]} == 0)); then
  gate_run PRE_COMMIT_JAVA_SUPPRESSION_REGISTRY "静态检查抑制项注册表" \
    "$PYTHON_BIN" scripts/ci/check-java-suppression-registry.py "${suppression_files[@]}"
  gate_run PRE_COMMIT_JAVA_SUPPRESSION_REGISTRY_TEST "静态检查抑制项注册表门禁测试" \
    run_python_unit_tests scripts/ci/tests/test_check_java_suppression_registry.py
fi

if ((contract_governance_changed == 1)); then
  gate_run PRE_COMMIT_JAVA_CONTRACT_RESCAN "Java 契约治理规则全量复扫" \
    "$PYTHON_BIN" scripts/ci/check-java-contract-governance.py
  gate_run PRE_COMMIT_JAVA_CONTRACT_RESCAN_TEST "Java 契约治理门禁测试" \
    run_python_unit_tests scripts/ci/tests/test_check_java_contract_governance.py
fi

if ((config_registry_changed == 1)); then
  sync_config_governance_registry() {
    if ! git diff --quiet -- '**/src/main/java/**/*.java'; then
      echo "生产 Java 文件还有未暂存改动，拒绝自动生成配置治理登记表" >&2
      return 1
    fi
    if [[ -n "$(git ls-files --others --exclude-standard -- '**/src/main/java/**/*.java')" ]]; then
      echo "存在未暂存的新生产 Java 文件，拒绝自动生成配置治理登记表" >&2
      return 1
    fi
    if ! "$PYTHON_BIN" scripts/ci/check-config-governance.py --write; then
      return 1
    fi
    if ! git add -- docs/runbook/config-governance-registry.yml \
      batch-console-api/src/main/resources/config-governance-registry.json; then
      return 1
    fi
    "$PYTHON_BIN" scripts/ci/check-config-governance.py
  }
  gate_run PRE_COMMIT_CONFIG_GOVERNANCE_SYNC "配置治理登记表自动同步" \
    sync_config_governance_registry
fi

if ((worker_grants_changed == 1)); then
  gate_run PRE_COMMIT_PLATFORM_WORKER_GRANTS "平台库授权清单同步" \
    "$PYTHON_BIN" scripts/db/generate-platform-worker-grants.py
fi

if ((${#mapper_resource_files[@]} > 0)); then
  gate_run PRE_COMMIT_MYBATIS_GENERATED_KEYS "MyBatis generated key 列限制" \
    "$PYTHON_BIN" scripts/ci/check-mybatis-generated-key-columns.py "${mapper_resource_files[@]}"
  gate_run PRE_COMMIT_NO_POSITIONAL_INSERT_SELECT_STAR "禁止位置式 INSERT SELECT *" \
    "$PYTHON_BIN" scripts/ci/check-no-positional-insert-select-star.py "${mapper_resource_files[@]}"
  check_mapper_status_write_on_index() (
    local tree commit snapshot variable
    tree=$(git write-tree) || return 1
    commit=$(git commit-tree "$tree" -p HEAD -m "pre-commit mapper snapshot") || return 1
    # 树已从提交索引取出。后续 Git 和 Maven 子进程使用新工作树自己的索引。
    while IFS= read -r variable; do
      unset "$variable"
    done < <(git rev-parse --local-env-vars)
    snapshot="$(mktemp -d "${TMPDIR:-/tmp}/fbs-pre-commit-mapper.XXXXXX")" || return 1
    if ! git worktree add --detach -q "$snapshot" "$commit"; then
      rmdir "$snapshot" 2>/dev/null || true
      return 1
    fi
    cleanup_mapper_snapshot() {
      local status=$?
      cd "$ROOT" || exit 1
      if ! git worktree remove --force "$snapshot"; then
        printf '无法移除本次 Mapper 快照：%s\n' "$snapshot" >&2
        if ((status == 0)); then status=1; fi
      fi
      exit "$status"
    }
    trap cleanup_mapper_snapshot EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    cd "$snapshot" &&
      ./mvnw -q -pl batch-test-support -am \
        -Dtest=MapperStatusWriteConventionTest -Dsurefire.failIfNoSpecifiedTests=false test &&
      test -s batch-test-support/target/surefire-reports/TEST-io.github.pinpols.batch.common.arch.MapperStatusWriteConventionTest.xml
  )
  gate_run PRE_COMMIT_MAPPER_STATUS_WRITE "Mapper 状态写入约定（暂存快照）" \
    check_mapper_status_write_on_index
fi

if ((${#shell_files[@]} > 0)); then
  check_shell_files() {
    local failures=0
    command -v shellcheck >/dev/null 2>&1 || {
      echo "缺少 shellcheck，无法校验 Shell 变更" >&2
      return 1
    }
    for file in "${shell_files[@]}"; do
      [[ -f "$file" ]] || continue
      if ! bash -n "$file"; then
        failures=1
      fi
      if ! shellcheck -S warning "$file"; then
        failures=1
      fi
    done
    return "$failures"
  }
  gate_run PRE_COMMIT_SHELLCHECK "Shell 语法与 ShellCheck（${#shell_files[@]} 个文件）" \
    check_shell_files
  gate_run PRE_COMMIT_SHELL_PORTABILITY "Shell 可移植性（Bash 3.2 + Linux）" \
    "$PYTHON_BIN" scripts/ci/check-shell-portability.py "${shell_files[@]}"
fi

if ((workflow_changed == 1 || scripts_changed == 1)); then
  gate_run PRE_COMMIT_ACTION_PINNING "GitHub Actions SHA 固定" \
    "$PYTHON_BIN" scripts/ci/check-github-action-pinning.py
  gate_run PRE_COMMIT_ACTION_PINNING_TEST "GitHub Actions SHA 固定门禁测试" \
    run_python_unit_tests scripts/ci/tests/test_check_github_action_pinning.py
fi

if ((workflow_changed == 1)); then
  check_workflows() {
    command -v actionlint >/dev/null 2>&1 || {
      echo "缺少 actionlint，无法校验 Workflow 变更" >&2
      return 1
    }
    actionlint
  }
  gate_run PRE_COMMIT_ACTIONLINT "GitHub Actions lint" check_workflows
fi

if ((scripts_changed == 1 || workflow_changed == 1)); then
  gate_run PRE_COMMIT_SOFT_GATES "软门禁治理" \
    "$PYTHON_BIN" scripts/ci/check-soft-gate-governance.py
  gate_run PRE_COMMIT_FLAKY_QUARANTINE "flaky 测试隔离治理" \
    "$PYTHON_BIN" scripts/ci/check-flaky-test-governance.py
  gate_run PRE_COMMIT_JAVA_GOVERNANCE_INVENTORY "Java 治理测试清单" \
    "$PYTHON_BIN" scripts/ci/check-java-governance-test-coverage.py
fi

if ((scripts_changed == 1)); then
  # 脚本自测按“变更脚本 ↔ 对应测试/共享 helper 消费者”的关系选择，避免任何脚本改动都跑全量自测。
  selected_script_tests=()
  selection_matched=0
  add_script_test() {
    local candidate="$1"
    [[ -f "$candidate" ]] || return 0
    selection_matched=1
    local existing
    for existing in "${selected_script_tests[@]:-}"; do
      [[ "$existing" == "$candidate" ]] && return 0
    done
    selected_script_tests+=("$candidate")
  }
  fallback_script_tests=(
    scripts/ci/tests/test_validate_flyway_schema.py
    scripts/ci/tests/test_check_migration_safety.py
    scripts/ci/tests/test_check_github_action_pinning.py
    scripts/ci/tests/test_check_script_governance.py
    scripts/ci/tests/test_config_governance.py
    scripts/ci/tests/test_check_docs_structure.py
    scripts/ci/tests/test_document_naming_policy.py
    scripts/ci/tests/test_sql_config_boundaries.py
    scripts/ci/tests/test_detect_change_scope.py
    scripts/ci/tests/test_check_flaky_test_governance.py
    scripts/ci/tests/test_check_soft_gate_governance.py
    scripts/ci/tests/test_check_shell_portability.py
    scripts/ci/tests/test_check_diff_coverage.py
    scripts/ci/tests/test_check_java_governance_test_coverage.py
    scripts/ci/tests/test_check_java_control_flow.py
    scripts/ci/tests/test_daily_validation_workflow.py
    scripts/ci/tests/test_console_api_readiness.py
    scripts/ci/tests/test_pre_push_module_selection.py
    scripts/ci/tests/test_pre_push_environment.py
    scripts/ci/tests/test_pr_coverage_integration.py
    scripts/ci/tests/test_report_ci_quality_trends.py
    scripts/ci/tests/test_trim_codeql_sarif_related_locations.py
    scripts/ci/tests/test_install_upstream_modules.py
    scripts/ci/tests/test_run_maven_with_resolution_retry.py
    scripts/ci/tests/test_capture_sdk_test.py
    scripts/ci/tests/test_report_sdk_test_summary.py
    scripts/ci/tests/test_sdk_orchestrator_e2e_scripts.py
    scripts/ci/tests/test_control_plane_benchmark_cleanup.py
    scripts/ci/tests/test_control_plane_mixed_pressure.py
    scripts/ci/tests/test_dr_drill_rls_rebuild.py
    scripts/ci/tests/test_git_hooks.py
  )
  fallback_all_script_tests=0
  for file in "${staged_files[@]}"; do
    case "$file" in
      scripts/ci/tests/test_*.py)
        add_script_test "$file"
        continue
        ;;
      .githooks/*)
        add_script_test "scripts/ci/tests/test_git_hooks.py"
        add_script_test "scripts/ci/tests/test_pre_push_environment.py"
        continue
        ;;
      scripts/*|load-tests/scripts/*) ;;
      *) continue ;;
    esac
    selection_matched=0
    script_name="$(basename "$file")"
    script_stem="${script_name%.*}"
    normalized_stem="${script_stem//-/_}"
    case "$script_name" in
      pre-commit-checks.sh)
        add_script_test "scripts/ci/tests/test_git_hooks.py"
        ;;
      pre-push-sdk-checks.sh)
        add_script_test "scripts/ci/tests/test_pre_push_environment.py"
        add_script_test "scripts/ci/tests/test_git_hooks.py"
        ;;
    esac
    add_script_test "scripts/ci/tests/test_${normalized_stem}.py"
    # 非同名测试：check-config-governance.py ↔ test_config_governance.py 等。
    add_script_test "scripts/ci/tests/test_${normalized_stem#check_}.py"
    # 通过测试内容中的脚本文件名/共享 helper 名识别直接消费者。
    while IFS= read -r consumer_test; do
      add_script_test "$consumer_test"
    done < <(grep -rl --include='*.py' -- "$script_name" scripts/ci/tests 2>/dev/null | grep -v __pycache__ | sort)
    if ((selection_matched == 0)); then
      fallback_all_script_tests=1
    fi
  done
  if ((fallback_all_script_tests == 1)); then
    # 无法可靠建立配对关系时保守执行脚本与 CI 门禁自测清单，避免漏检且不扩大到业务契约测试。
    echo "未找到部分变更脚本的自测配对，回退执行脚本/CI 门禁自测清单" >&2
    for candidate_test in "${fallback_script_tests[@]}"; do
      add_script_test "$candidate_test"
    done
  fi
  gate_run PRE_COMMIT_SCRIPT_GOVERNANCE "脚本治理" \
    "$PYTHON_BIN" scripts/ci/check-script-governance.py
  if ((${#selected_script_tests[@]} > 0)); then
    gate_run PRE_COMMIT_SELECTED_SCRIPT_TESTS "变更脚本相关自测（${#selected_script_tests[@]} 个）" \
      run_python_unit_tests "${selected_script_tests[@]}"
  else
    gate_skip PRE_COMMIT_SELECTED_SCRIPT_TESTS pre-commit 本次脚本变更没有匹配的自测
  fi
  gate_run PRE_COMMIT_TESTCONTAINERS_REUSE_LABEL "Testcontainers 复用标签判定" \
    "$PYTHON_BIN" scripts/ci/check-testcontainers-reuse-label.py
  gate_run PRE_COMMIT_SCHEMA_GOVERNANCE_ASSETS "数据库结构治理资产" \
    "$PYTHON_BIN" scripts/ci/check-schema-governance-assets.py
  gate_run PRE_COMMIT_DESTRUCTIVE_OPS "破坏性操作基线治理" \
    "$PYTHON_BIN" scripts/ci/check-destructive-ops-governance.py
fi
if ((api_contract_changed == 1)); then
  gate_run PRE_COMMIT_API_FIELD_NAMING "API 字段 camelCase 命名" \
    "$PYTHON_BIN" scripts/ci/check-api-field-naming.py
  gate_run PRE_COMMIT_CONSOLE_OPENAPI_PATHS "Console OpenAPI 路径对齐" \
    "$PYTHON_BIN" scripts/ci/check-console-openapi-paths.py
fi
if ((biz_table_changed == 1)); then
  gate_run PRE_COMMIT_BIZ_TABLE_TENANT_RLS "业务表租户列与严格 RLS 覆盖" \
    "$PYTHON_BIN" scripts/ci/check-biz-table-tenant-rls.py
fi
if ((sql_script_changed == 1)); then
  gate_run PRE_COMMIT_DB_SCRIPTS_SAFETY "维护与仿真 SQL 安全标记" \
    bash scripts/ci/check-db-scripts-safety.sh
fi
if ((baseline_changed == 1)); then
  if git rev-parse --verify --quiet origin/main >/dev/null 2>&1; then
    gate_run PRE_COMMIT_GOVERNANCE_BASELINE_EXPANSION "治理基线扩张审批" \
      "$PYTHON_BIN" scripts/ci/check-governance-baseline-expansion.py --base-ref origin/main
  else
    gate_skip PRE_COMMIT_GOVERNANCE_BASELINE_EXPANSION pre-commit 缺少 origin/main 引用，交由 CI 校验
  fi
fi
if ((sdk_changed == 1)); then
  gate_run PRE_COMMIT_SDK_CONFIG_ENV_PARITY "SDK 配置环境一致性" \
    "$PYTHON_BIN" scripts/ci/check-sdk-config-env-parity.py
fi
if ((observability_changed == 1)); then
  gate_run PRE_COMMIT_OBSERVABILITY_CONTRACT "日志与遥测交付契约" \
    "$PYTHON_BIN" scripts/ci/check-observability-contract.py
fi
if ((maven_descriptor_changed == 1 || env_file_changed == 1 || helm_changed == 1)); then
  gate_run PRE_COMMIT_VERSION_ALIGNMENT "应用与基础设施版本对齐" \
    bash scripts/ci/check-version-alignment.sh
fi
if ((migration_changed == 1)); then
  # fresh schema 清单是确定性派生产物：迁移变更时由 hook 重生成并暂存，CI 仍只读校验。
  refresh_fresh_schema_manifest() {
    if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
      echo "Docker 不可用，跳过 fresh schema 清单刷新；请在具备 Docker 的环境执行 scripts/local/refresh-fresh-schema-manifest.sh" >&2
      return 1
    fi
    "$ROOT/scripts/local/refresh-fresh-schema-manifest.sh"
    git add batch-orchestrator/src/test/resources/db/fresh-platform-schema-manifest.sha256
  }
  gate_run PRE_COMMIT_SCHEMA_MANIFEST_SYNC "fresh schema 清单刷新" refresh_fresh_schema_manifest
fi
if ((sim_xlsx_fixture_changed == 1)); then
  gate_run PRE_COMMIT_SIM_XLSX_FIXTURES "Sim 配置包 Excel schema" \
    "$PYTHON_BIN" scripts/sim/fix-fixture-xlsx.py --check
  gate_run PRE_COMMIT_SIM_XLSX_FIXTURE_TEST "Sim 配置包 Excel schema 门禁测试" \
    run_python_unit_tests scripts/ci/tests/test_fix_fixture_xlsx.py
fi
if ((docs_changed == 1)); then
  gate_run PRE_COMMIT_DOCS_STRUCTURE "文档结构" \
    "$PYTHON_BIN" scripts/ci/check-docs-structure.py
  gate_run PRE_COMMIT_DOC_TIMESTAMP_POLICY "文档日期命名策略" \
    "$PYTHON_BIN" scripts/ci/check-doc-timestamp-policy.py
  gate_run PRE_COMMIT_CODE_DOC_REFERENCES "代码与文档路径引用" \
    "$PYTHON_BIN" scripts/ci/check-code-doc-references.py
  gate_run PRE_COMMIT_SCHEMA_GOVERNANCE_ASSETS_DOCS "数据库结构治理资产" \
    "$PYTHON_BIN" scripts/ci/check-schema-governance-assets.py
  gate_run PRE_COMMIT_SLO_SLI_CATALOG "SLO / SLI 目录治理" \
    "$PYTHON_BIN" scripts/ci/check-slo-sli-catalog.py
  gate_run PRE_COMMIT_TERMINOLOGY_DOC_SYNC "核心术语文档同步" \
    "$PYTHON_BIN" scripts/ci/check-terminology-doc-sync.py
fi
if ((env_file_changed == 1)); then
  gate_run PRE_COMMIT_ENV_FILE_SHELL_SAFETY ".env 文件 Shell 安全" \
    "$PYTHON_BIN" scripts/ci/check-env-file-shell-safety.py
fi
if ((config_default_changed == 1)); then
  gate_run PRE_COMMIT_CONFIG_DEFAULTS_SYNC "配置默认值同步" \
    "$PYTHON_BIN" scripts/ci/check-config-defaults-sync.py --check
fi
if ((config_default_changed == 1 || sdk_changed == 1 || ${#java_files[@]} > 0)); then
  gate_run PRE_COMMIT_INFRASTRUCTURE_UTF8 "基础设施 UTF-8 配置" \
    "$PYTHON_BIN" scripts/ci/check-infrastructure-utf8.py
fi
if ((feature_switch_changed == 1)); then
  gate_run PRE_COMMIT_FEATURE_SWITCH_REGISTRY "功能开关注册表" \
    "$PYTHON_BIN" scripts/ci/check-feature-switch-registry.py
fi
if ((env_governance_changed == 1)); then
  gate_run PRE_COMMIT_ENV_VARIABLE_GOVERNANCE "环境变量治理" \
    "$PYTHON_BIN" scripts/ci/check-env-variable-governance.py
fi
if ((maven_descriptor_changed == 1)); then
  sync_maven_compliance_snapshot() {
    if ! git diff --quiet -- '**/pom.xml' 'pom.xml'; then
      echo "POM 还有未暂存改动，拒绝自动生成 SBOM" >&2
      return 1
    fi
    if [[ -n "$(git ls-files --others --exclude-standard -- '**/pom.xml' 'pom.xml')" ]]; then
      echo "存在未暂存的新 POM，拒绝自动生成 SBOM" >&2
      return 1
    fi
    if ! ./mvnw -q -P compliance license:aggregate-add-third-party \
      cyclonedx:makeAggregateBom -DskipTests; then
      return 1
    fi
    if ! cp target/bom.json docs/compliance/sbom.json; then
      return 1
    fi
    if ! git add -- docs/compliance/sbom.json; then
      return 1
    fi
    bash scripts/ci/check-license-compliance.sh --reuse-generated
  }
  gate_run PRE_COMMIT_SBOM_SYNC "SBOM 与许可证自动同步" sync_maven_compliance_snapshot
  gate_run PRE_COMMIT_DEPENDENCY_BOUNDARIES "Maven 模块依赖边界" \
    "$PYTHON_BIN" scripts/ci/check-dependency-boundaries.py
fi
if ((helm_changed == 1)); then
  gate_run PRE_COMMIT_HELM_ENV_SYNC "Helm 环境变量同步" \
    "$PYTHON_BIN" scripts/ci/check-helm-env-sync.py
  gate_run PRE_COMMIT_PRODUCTION_OVERLAY "Helm 生产配置安全" \
    "$PYTHON_BIN" scripts/ci/check-production-overlay-safety.py
fi
if ((loc_affecting_changed == 1)); then
  update_loc_snapshot() {
    local staged_tree
    local snapshot_commit
    local tmp_dir
    local tmp_worktree
    local loc_python_bin="$PYTHON_BIN"

    if ! "$loc_python_bin" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 12) else 1)' >/dev/null 2>&1; then
      if command -v python3.12 >/dev/null 2>&1; then
        loc_python_bin="$(command -v python3.12)"
      else
        echo "LOC 快照要求 Python 3.12+；请安装 python3.12 或设置 PYTHON_BIN 指向 Python 3.12+" >&2
        return 1
      fi
    fi

    if ! staged_tree="$(git write-tree)"; then
      return 1
    fi
    if ! snapshot_commit="$(git commit-tree "$staged_tree" -p HEAD -m pre-commit-loc-snapshot)"; then
      return 1
    fi
    if ! tmp_dir="$(mktemp -d)"; then
      return 1
    fi
    tmp_worktree="$tmp_dir/worktree"
    cleanup_loc_worktree() {
      env -u GIT_INDEX_FILE -u GIT_DIR -u GIT_WORK_TREE \
        git worktree remove "$tmp_worktree" --force >/dev/null 2>&1 || true
      rm -rf "$tmp_dir"
    }
    if ! env -u GIT_INDEX_FILE -u GIT_DIR -u GIT_WORK_TREE \
      git worktree add --detach "$tmp_worktree" "$snapshot_commit" >/dev/null; then
      cleanup_loc_worktree
      return 1
    fi
    if ! (
      unset GIT_INDEX_FILE GIT_DIR GIT_WORK_TREE
      cd "$tmp_worktree" &&
        "$loc_python_bin" scripts/dev/lean-loc-report.py --write docs/stats/loc-current-lean.md >/dev/null &&
        "$loc_python_bin" scripts/ci/check-loc-snapshot.py
    ); then
      cleanup_loc_worktree
      return 1
    fi
    if ! cp "$tmp_worktree/docs/stats/loc-current-lean.md" docs/stats/loc-current-lean.md; then
      cleanup_loc_worktree
      return 1
    fi
    cleanup_loc_worktree
    git add docs/stats/loc-current-lean.md
  }
  gate_run PRE_COMMIT_LOC_SNAPSHOT "代码量快照同步" update_loc_snapshot
fi
gate_run PRE_COMMIT_REPOSITORY_HYGIENE "仓库卫生" \
  "$PYTHON_BIN" scripts/ci/check-repository-hygiene.py

if [[ "${PRE_COMMIT_DECISION_ONLY:-0}" == "1" ]]; then
  exit 0
fi

if ! gate_assert_collected; then
  exit 1
fi
gate_result PASS PRE_COMMIT_ALL "所有适用的 pre-commit 门禁"
