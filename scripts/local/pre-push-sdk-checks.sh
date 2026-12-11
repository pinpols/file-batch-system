#!/usr/bin/env bash
# 用途：SDK 路线图 PR 推送前自查 — 拦截高频被 CI 拦截的问题:。
# 用法：在仓库根目录执行 bash scripts/local/pre-push-sdk-checks.sh；参数与前置环境见下方说明及所属 README。
# =========================================================
# pre-push-sdk-checks.sh
#
# SDK 路线图 PR 推送前自查 — 拦截高频被 CI 拦截的问题:
#   1. Java 编码反例(docs/agent-baseline.md 「Java 编码细则」10 条)
#   2. API 文档对齐(Controller API 契约改了但 OpenAPI / protocol.md 没改)
#   3. 轻量契约门禁(EmptyChecks、readiness 文档同步、Trivy ignore 到期)
#
# 设计原则:
#   - 静态项只检查本 PR 改过的文件；Java 相关变更额外运行全量架构/约定守卫
#   - 无 Java 变更通常 < 30s；Java 治理测试走并行 reactor，跨提交只在编译输入未变时复用产物
#   - 独立检查失败后继续其余门禁，最后汇总失败项
#   - 门禁模式由 scripts/ci/run-gate.sh 统一控制
#   - CI=1 时关闭颜色 + 简化输出
#
# 用法:
#   bash scripts/local/pre-push-sdk-checks.sh                    # 默认对比 origin/main
#   bash scripts/local/pre-push-sdk-checks.sh --base origin/dev  # 自定义 base
#   bash scripts/local/pre-push-sdk-checks.sh --skip-build       # 跳过 Maven 治理与编译(快速预检)
#
# 集成方式:
#   由仓库 .githooks/pre-push 调用
# =========================================================

set -uo pipefail

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)"
cd "$ROOT" || exit 2
# shellcheck source=../lib/python-runtime.sh
source "$ROOT/scripts/lib/python-runtime.sh"
# shellcheck source=../lib/gate-result.sh
source "$ROOT/scripts/lib/gate-result.sh"
batch_require_python

# ── 参数解析 ─────────────────────────────────────────────
BASE_REF="origin/main"
SKIP_BUILD=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --base)
      if [[ $# -lt 2 ]]; then
        echo "缺少 --base 参数值" >&2
        exit 2
      fi
      BASE_REF="$2"
      shift 2
      ;;
    --base=*)
      BASE_REF="${1#--base=}"
      shift
      ;;
    --skip-build)
      SKIP_BUILD=1
      shift
      ;;
    --help|-h)
      sed -n '2,30p' "$0"
      exit 0
      ;;
    *)
      echo "未知参数:$1" >&2
      exit 2
      ;;
  esac
done

# ── 颜色 ─────────────────────────────────────────────────
if [[ "${CI:-0}" = "1" ]] || [[ ! -t 1 ]]; then
  RED=""; YELLOW=""; GREEN=""; BLUE=""; RESET=""
else
  RED='\033[0;31m'; YELLOW='\033[0;33m'; GREEN='\033[0;32m'; BLUE='\033[0;34m'; RESET='\033[0m'
fi

failures=()
fail()  {
  printf "${RED}❌ %s${RESET}\n" "$*" >&2
  errors=$((errors + 1))
  failures+=("$*")
}
warn()  { printf "${YELLOW}⚠️  %s${RESET}\n" "$*"; }
ok()    { printf "${GREEN}✅ %s${RESET}\n" "$*"; }
info()  { printf "${BLUE}→  %s${RESET}\n" "$*"; }

# ── 前置：所有增量检查共用同一个分支点 ────────────────────
# pre-push hook 会传入实际待推提交与比较基线；直接调用时回退到当前 HEAD 与 --base 分支的合并基点。
# 决策模式：记录"是否执行+原因"后短路本轮检查；预检计划直接消费这份输出。
decision() {
  if [[ "${PRE_PUSH_DECISION_ONLY:-0}" == "1" ]]; then
    if declare -f gate_decision_record >/dev/null; then
      gate_decision_record "$1" planned "${2:-}"
    fi
    return 1
  fi
  return 0
}

HEAD_COMMIT="${PRE_PUSH_HEAD:-$(git rev-parse HEAD)}"
if [[ "${PRE_PUSH_DECISION_ONLY:-0}" == "1" && -n "${PRE_PUSH_PLAN_FILES:-}" ]]; then
  CHANGED_FILES="$(cat "$PRE_PUSH_PLAN_FILES")"
  BASE_REF="${PRE_PUSH_BASE:-$BASE_REF}"
else
  if ! git rev-parse --verify --end-of-options "${HEAD_COMMIT}^{commit}" >/dev/null 2>&1; then
    printf '❌ 不通过 | code=PRE_PUSH_SCOPE | gate=推送变更范围识别 | group=governance | mode=enforce | exit_code=2 | action=fix_and_retry | reason=无法解析待推提交 %s\n' "$HEAD_COMMIT" >&2
    exit 2
  fi
  if [[ -n "${PRE_PUSH_BASE:-}" ]]; then
    BASE_COMMIT=$(git rev-parse --verify --end-of-options "${PRE_PUSH_BASE}^{commit}") || BASE_COMMIT=""
    BASE_REF="$BASE_COMMIT"
  else
    BASE_COMMIT=$(git rev-parse --verify --end-of-options "${BASE_REF}^{commit}") || BASE_COMMIT=""
    [[ -n "$BASE_COMMIT" ]] && BASE_REF=$(git merge-base "$BASE_COMMIT" "$HEAD_COMMIT")
  fi
  if [[ -n "${BASE_REF:-}" ]] && ! git merge-base --is-ancestor "$BASE_REF" "$HEAD_COMMIT" 2>/dev/null; then
    printf '❌ 不通过 | code=PRE_PUSH_SCOPE | gate=推送变更范围识别 | group=governance | mode=enforce | exit_code=2 | action=fix_and_retry | reason=比较基线 %s 不是待推提交 %s 的祖先，请先同步目标分支\n' "$BASE_REF" "$HEAD_COMMIT" >&2
    exit 2
  fi
  if [[ -z "${BASE_REF:-}" ]] || ! CHANGED_FILES=$(git diff --no-renames --name-only "$BASE_REF" "$HEAD_COMMIT" --); then
    printf '❌ 不通过 | code=PRE_PUSH_SCOPE | gate=推送变更范围识别 | group=governance | mode=enforce | exit_code=2 | action=fix_and_retry | reason=无法计算分支差异，请同步目标分支或传入可用的 --base\n' >&2
    exit 2
  fi
fi

if [[ -z "$CHANGED_FILES" ]]; then
  info "本次 push 无文件变更,跳过自查"
  exit 0
fi

if [[ "${PRE_PUSH_DECISION_ONLY:-0}" == "1" && -n "${PRE_PUSH_PLAN_SCOPES+x}" ]]; then
  CHANGE_SCOPES="${PRE_PUSH_PLAN_SCOPES}"
else
  if ! SCOPE_JSON="$("$PYTHON_BIN" scripts/ci/detect-change-scope.py \
    --base "$BASE_REF" --head "$HEAD_COMMIT" --event-name pull_request --json)"; then
    printf '❌ 不通过 | code=PRE_PUSH_SCOPE | gate=推送变更范围识别 | group=governance | mode=enforce | exit_code=2 | action=fix_and_retry | reason=无法安全计算增量门禁范围\n' >&2
    exit 2
  fi
  CHANGE_SCOPES="$(printf '%s' "$SCOPE_JSON" | "$PYTHON_BIN" -c 'import json,sys; print(" ".join(json.load(sys.stdin)["scopes"]))')"
fi
scope_has() {
  [[ " ${CHANGE_SCOPES} " == *" $1 "* ]]
}

CHANGED_JAVA=$(echo "$CHANGED_FILES" | grep -E "\.java$" || true)
CHANGED_CTL=$(echo "$CHANGED_FILES" | grep -E "Controller\.java$" || true)
CHANGED_YAML=$(echo "$CHANGED_FILES" | grep -E "openapi\.yaml$" || true)
CHANGED_PROTOCOL=$(echo "$CHANGED_FILES" | grep -E "console-api-protocol\.md$" || true)
CHANGED_FLYWAY=$(echo "$CHANGED_FILES" | grep -E "db/migration/V[0-9]+__" || true)
CHANGED_SHELL=$(echo "$CHANGED_FILES" | grep -E "\.sh$" || true)
CHANGED_DOCKER_BUILD=$(echo "$CHANGED_FILES" | grep -E "(^|/)(Dockerfile[^/]*|docker-bake.*\.hcl|docker-compose.*\.ya?ml)$|^deploy/docker/|^helm/" || true)
CHANGED_CONFIG_DEFAULTS=$(echo "$CHANGED_FILES" | grep -E "(^|/)(application[^/]*\.ya?ml|docker-compose.*\.ya?ml|\.env[^/]*|values[^/]*\.ya?ml)$|^deploy/docker/|^helm/" || true)
CHANGED_FEATURE_SWITCH=$(echo "$CHANGED_FILES" | grep -E "^docs/runbook/feature-switch|(^|/)(application[^/]*\.ya?ml|docker-compose.*\.ya?ml|values[^/]*\.ya?ml)$|^helm/" || true)
CHANGED_CONFIG_GOVERNANCE=$(echo "$CHANGED_FILES" | grep -E "(docs/runbook/config-governance-registry\.yml|batch-console-api/src/main/resources/config-governance-registry\.json|pom\.xml$)" || true)
configuration_source_matches() {
  local pattern='@ConfigurationProperties|@RefreshScope|ConfigurationPropertiesRebinder'
  local pathspec=":(literal)$1"
  if [[ "${PRE_PUSH_DECISION_ONLY:-0}" == "1" && "${PRE_PUSH_PLAN_STAGED:-0}" == "1" ]]; then
    if git grep --cached -qE "$pattern" -- "$pathspec"; then
      return 0
    elif [[ $? -ne 1 ]]; then
      return 2
    fi
    git grep -qE "$pattern" "$HEAD_COMMIT" -- "$pathspec"
  else
    git grep -qE "$pattern" "$HEAD_COMMIT" "$BASE_REF" -- "$pathspec"
  fi
}
while IFS= read -r java_file; do
  [[ -n "$java_file" ]] || continue
  # 对照待推树和基线，包含新增文件、删除和移除配置注解。
  if configuration_source_matches "$java_file"; then
    CHANGED_CONFIG_GOVERNANCE+="$java_file"$'\n'
    break
  elif [[ $? -ne 1 ]]; then
    printf '无法读取待推提交或基线的配置源码：%s\n' "$java_file" >&2
    exit 2
  fi
done <<< "$CHANGED_JAVA"
CHANGED_ENV_GOVERNANCE=$(echo "$CHANGED_FILES" | grep -E "^(\.env\.example|docs/runbook/(environment-variable-governance|feature-switch|config-ops-tiering)|scripts/ci/check-(feature-switch-registry|config-defaults-sync|helm-env-sync|config-governance)\.py|deploy/docker/compose/|helm/)" || true)
CHANGED_RUNTIME_CONFIG=$(echo "$CHANGED_FILES" | grep -E "^((scripts|load-tests/scripts)/.*\.sh|deploy/docker/|helm/|docker-compose.*\.ya?ml|Makefile|batch-.*/src/(main|test)/.*\.(java|ya?ml)|\.env[^/]*)$" || true)
CHANGED_TEST_CONFIG_SOURCE=$(echo "$CHANGED_FILES" | grep -E "^(batch-.*/src/test/.*\.(java|ya?ml)|batch-test-support/src/main/resources/batch-test-defaults\.yml|scripts/ci/check-test-config-sources\.py)$" || true)
CHANGED_RELEASE_SENSITIVE=$(echo "$CHANGED_FILES" | grep -E "^(db/migration/|deploy/docker/|deploy/ha/|helm/batch-platform/(templates|files)/|docs/api/sdk-contract-fixtures/|pom\.xml|\.env\.example|docker-compose(\.kafka-ha)?\.yml|helm/batch-platform/(Chart|values|values-canary)\.yaml|helm/values-prod\.yaml|docs/api/(console-api\.openapi|orchestrator-internal\.openapi|sdk-shared-constants)\.yaml|docs/agent-baseline\.md|docs/architecture/adr/)" || true)
CHANGED_JAVA_GOVERNANCE=""
if scope_has java || scope_has maven; then
  CHANGED_JAVA_GOVERNANCE=$(echo "$CHANGED_FILES" | grep -E '(^|/)(pom\.xml|.*\.java)$' || true)
fi
# 治理入口自身的改动需要本地复跑架构/约定测试。PR/Full 工作流的接线改动不再触发本地全量
# 治理：这些 YAML 不参与 Java 编译或测试执行，对应的在线 job 会在同一 PR 里真实运行。
CHANGED_JAVA_GOVERNANCE_EXPLICIT=$(echo "$CHANGED_FILES" | grep -E "^scripts/ci/(check-java-governance-test-coverage\.py|run-java-governance-tests\.sh)$|^.*/src/main/resources/mapper/.*\.xml$" || true)
if [[ -n "$CHANGED_JAVA_GOVERNANCE_EXPLICIT" ]]; then
  if [[ -n "$CHANGED_JAVA_GOVERNANCE" ]]; then
    CHANGED_JAVA_GOVERNANCE+=$'\n'"$CHANGED_JAVA_GOVERNANCE_EXPLICIT"
  else
    CHANGED_JAVA_GOVERNANCE="$CHANGED_JAVA_GOVERNANCE_EXPLICIT"
  fi
fi

info "本次 push 涉及:"
info "  统一变更分组: ${CHANGE_SCOPES}"
[[ -n "$CHANGED_JAVA" ]]     && info "  Java 文件 $(echo "$CHANGED_JAVA" | wc -l | tr -d ' ') 个"
[[ -n "$CHANGED_CTL" ]]      && info "  Controller $(echo "$CHANGED_CTL" | wc -l | tr -d ' ') 个"
[[ -n "$CHANGED_YAML" ]]     && info "  OpenAPI yaml $(echo "$CHANGED_YAML" | wc -l | tr -d ' ') 个"
[[ -n "$CHANGED_FLYWAY" ]]   && info "  Flyway migration $(echo "$CHANGED_FLYWAY" | wc -l | tr -d ' ') 个"
[[ -n "$CHANGED_SHELL" ]]    && info "  Shell 脚本 $(echo "$CHANGED_SHELL" | wc -l | tr -d ' ') 个"
[[ -n "$CHANGED_CONFIG_DEFAULTS" ]] && info "  配置 / Helm / Compose 相关文件 $(echo "$CHANGED_CONFIG_DEFAULTS" | wc -l | tr -d ' ') 个"
echo ""

errors=0
if declare -f gate_decision_record >/dev/null; then
  gate_decision_record PRE_PUSH_SCOPE planned "按待推提交与基线计算差异"
fi

# 所有读取源码/工作树的静态检查在待推提交的隔离快照中执行，避免“当前工作树通过、待推提交失败”
# 或反之。Maven 构建随后复用独立的构建工作树。
if [[ "${PRE_PUSH_DECISION_ONLY:-0}" == "1" ]]; then
  SNAPSHOT_WORKTREE=""
else
SNAPSHOT_WORKTREE="$(mktemp -d "${TMPDIR:-/tmp}/fbs-pre-push.XXXXXX")" || exit 2
if ! git worktree add --detach -q "$SNAPSHOT_WORKTREE" "$HEAD_COMMIT"; then
  rmdir "$SNAPSHOT_WORKTREE" 2>/dev/null || true
  printf '无法创建待推提交快照工作树：%s\n' "$HEAD_COMMIT" >&2
  exit 2
fi
cleanup_snapshot_worktree() {
  local status=$?
  cd "$ROOT" || exit 2
  if ! git worktree remove --force "$SNAPSHOT_WORKTREE"; then
    printf '无法移除本次待推快照：%s\n' "$SNAPSHOT_WORKTREE" >&2
    if ((status == 0)); then status=2; fi
  fi
  exit "$status"
}
trap cleanup_snapshot_worktree EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
info "静态检查快照: $HEAD_COMMIT"
cd "$SNAPSHOT_WORKTREE" || exit 2
fi

# ═════════════════════════════════════════════════════════
# 检查 0:轻量契约门禁(与 CI static-checks 对齐)
# ═════════════════════════════════════════════════════════
info "──────────────────────────────────────"
info "检查 0:轻量契约门禁"
info "──────────────────────────────────────"

CHANGED_JAVA_STATIC_GUARDS=$(echo "$CHANGED_FILES" | grep -E "^scripts/ci/check-(empty-checks|java-control-flow|infrastructure-abstraction-boundaries|direct-client-boundaries)\.py$" || true)
if [[ -n "$CHANGED_JAVA" || -n "$CHANGED_JAVA_STATIC_GUARDS" ]]; then
  if decision PRE_PUSH_EMPTY_CHECKS "空值判断写法（diff）" && ! "$PYTHON_BIN" scripts/ci/check-empty-checks.py --base "$BASE_REF"; then
    fail "EmptyChecks diff 门禁失败"
  fi
  if decision PRE_PUSH_JAVA_CONTROL_FLOW "Java 控制流可读性（diff）" && ! "$PYTHON_BIN" scripts/ci/check-java-control-flow.py --base "$BASE_REF"; then
    fail "控制流可读性门禁失败"
  fi
  if decision PRE_PUSH_INFRASTRUCTURE_BOUNDARIES "基础设施抽象边界（diff）" && ! "$PYTHON_BIN" scripts/ci/check-infrastructure-abstraction-boundaries.py --base "$BASE_REF"; then
    fail "Infrastructure abstraction boundary 门禁失败"
  fi
  if decision PRE_PUSH_DIRECT_CLIENT_BOUNDARIES "直接客户端依赖边界" && ! "$PYTHON_BIN" scripts/ci/check-direct-client-boundaries.py; then
    fail "Direct client boundary 门禁失败"
  fi
fi
if decision PRE_PUSH_READINESS_DOC_SYNC "readiness 文档/API/测试同步（diff）" && ! "$PYTHON_BIN" scripts/ci/check-readiness-doc-sync.py --base "$BASE_REF"; then
  fail "Readiness 文档同步门禁失败"
fi
if [[ -f scripts/ci/check-guard-boundaries.py ]] && decision PRE_PUSH_GUARD_BOUNDARIES "Controller/Worker/Mapper/SDK 守卫登记" && ! "$PYTHON_BIN" scripts/ci/check-guard-boundaries.py; then
  fail "四边界治理守卫登记检查失败"
fi

if [[ -f ".trivyignore" ]] && decision PRE_PUSH_TRIVY_IGNORE_EXPIRY "Trivy ignore 到期"; then
  if ! "$PYTHON_BIN" scripts/ci/check-trivy-ignore-expiry.py; then
    fail "Trivy ignore 到期检查失败"
  fi
fi

if decision PRE_PUSH_ENV_FILE_SHELL_SAFETY ".env 文件 Shell 安全" && ! "$PYTHON_BIN" scripts/ci/check-env-file-shell-safety.py; then
  fail "环境文件 shell 安全检查失败"
fi
if decision PRE_PUSH_SDK_CONFIG_ENV_PARITY "SDK 配置环境变量一致性" && ! "$PYTHON_BIN" scripts/ci/check-sdk-config-env-parity.py; then
  fail "SDK 配置环境变量一致性检查失败"
fi

if [[ -n "$CHANGED_CONFIG_DEFAULTS" ]]; then
  if decision PRE_PUSH_CONFIG_DEFAULTS_SYNC "配置默认值同步" && ! "$PYTHON_BIN" scripts/ci/check-config-defaults-sync.py --check; then
    fail "配置默认值同步检查失败"
  fi
  if decision PRE_PUSH_HELM_ENV_SYNC "Helm 环境变量同步" && ! "$PYTHON_BIN" scripts/ci/check-helm-env-sync.py; then
    fail "Helm 环境变量同步检查失败"
  fi
fi

if [[ -n "$CHANGED_FEATURE_SWITCH" ]] && decision PRE_PUSH_FEATURE_SWITCH_REGISTRY "功能开关注册表"; then
  if ! "$PYTHON_BIN" scripts/ci/check-feature-switch-registry.py; then
    fail "Feature switch 注册表检查失败"
  fi
fi

if [[ -n "$CHANGED_CONFIG_GOVERNANCE" ]] && decision PRE_PUSH_CONFIG_GOVERNANCE "配置治理登记表"; then
  if ! "$PYTHON_BIN" scripts/ci/check-config-governance.py; then
    fail "配置治理检查失败"
  fi
fi

if [[ -n "$CHANGED_ENV_GOVERNANCE" ]] && decision PRE_PUSH_ENV_VARIABLE_GOVERNANCE "环境变量治理"; then
  if ! gate_run PRE_PUSH_ENV_VARIABLE_GOVERNANCE "环境变量治理" "$PYTHON_BIN" scripts/ci/check-env-variable-governance.py; then
    fail "环境变量治理检查失败"
  fi
fi

if [[ -n "$CHANGED_RUNTIME_CONFIG" ]] && decision PRE_PUSH_RUNTIME_CONFIG_BOUNDARIES "运行时配置集中管理"; then
  if ! gate_run PRE_PUSH_RUNTIME_CONFIG_BOUNDARIES "运行时配置集中管理" bash scripts/ci/check-hardcoded-runtime-config.sh; then
    fail "硬编码运行时配置检查失败"
  fi
fi

if [[ -n "$CHANGED_TEST_CONFIG_SOURCE" ]] && decision PRE_PUSH_TEST_CONFIG_SOURCES "测试配置事实来源"; then
  if ! gate_run PRE_PUSH_TEST_CONFIG_SOURCES "测试配置事实来源" "$PYTHON_BIN" scripts/ci/check-test-config-sources.py; then
    fail "测试配置事实来源检查失败"
  fi
fi

if [[ -n "$CHANGED_RELEASE_SENSITIVE" ]] && decision PRE_PUSH_CHANGELOG_SYNC "Changelog 同步"; then
  if ! gate_run PRE_PUSH_CHANGELOG_SYNC "Changelog 同步" "$PYTHON_BIN" scripts/ci/check-changelog-sync.py --base "$BASE_REF"; then
    fail "Changelog 同步检查失败"
  fi
fi

READABILITY_INVENTORY="docs/stats/java-readability-inventory.md"
if [[ -n "$CHANGED_JAVA" || "$CHANGED_FILES" == *"$READABILITY_INVENTORY"* ]] && decision PRE_PUSH_READABILITY_INVENTORY "Java 可读性清单同步"; then
  if [[ -f "scripts/ci/report-java-readability-inventory.py" && -f "$READABILITY_INVENTORY" ]]; then
    # 仅在当前工作树检出待推提交且清单无本地修改时回写。
    if ( cd "$SNAPSHOT_WORKTREE" && "$PYTHON_BIN" scripts/ci/report-java-readability-inventory.py \
        --output "$READABILITY_INVENTORY" ); then
      if git -C "$SNAPSHOT_WORKTREE" diff --quiet -- "$READABILITY_INVENTORY"; then
        ok "Java readability inventory 已同步"
      else
        if [[ "$(git -C "$ROOT" rev-parse HEAD)" == "$HEAD_COMMIT" ]] &&
           git -C "$ROOT" diff --quiet -- "$READABILITY_INVENTORY" &&
           git -C "$ROOT" diff --cached --quiet -- "$READABILITY_INVENTORY" &&
           cp "$SNAPSHOT_WORKTREE/$READABILITY_INVENTORY" "$ROOT/$READABILITY_INVENTORY"; then
          fail "Java readability inventory 已刷新，请暂存并提交后再推送：$READABILITY_INVENTORY"
        else
          fail "Java readability inventory 有漂移，请在待推分支重新生成并提交：$READABILITY_INVENTORY"
        fi
      fi
    else
      fail "Java readability inventory 生成失败"
    fi
  fi
fi

if [[ -n "$CHANGED_SHELL" ]] && decision PRE_PUSH_SHELL_SCRIPTS "Shell 语法与 ShellCheck"; then
  if [[ -x "scripts/ci/check-shell-scripts.sh" ]]; then
    if ! gate_run PRE_PUSH_SHELL_SCRIPTS "Shell 语法与 ShellCheck" bash scripts/ci/check-shell-scripts.sh; then
      fail "完整 Shell 脚本检查失败"
    fi
  fi
  while IFS= read -r script; do
    [[ -z "$script" || ! -f "$script" ]] && continue
    if ! bash -n "$script"; then
      fail "Shell 语法检查失败:$script"
    fi
  done <<< "$CHANGED_SHELL"
fi

if [[ -n "$CHANGED_DOCKER_BUILD" ]] && decision PRE_PUSH_DOCKER_BAKE "Docker bake 配置解析"; then
  if command -v docker >/dev/null 2>&1 && docker buildx version >/dev/null 2>&1; then
    if ! docker buildx bake -f docker-bake.hcl -f docker-bake.ci.hcl --print >/tmp/pre-push-docker-bake.json 2>/tmp/pre-push-docker-bake.log; then
      fail "Docker bake 配置解析失败:"
      sed 's/^/    /' /tmp/pre-push-docker-bake.log
    else
      ok "Docker bake 配置解析通过"
    fi
  else
    warn "检测到 Docker/Helm 构建配置变更,但本机 docker buildx 不可用;CI 会继续校验"
  fi
fi

# ═════════════════════════════════════════════════════════
# 检查 1:Java 编码反例(docs/agent-baseline.md 「Java 编码细则」10 条节选)
#   关键:只扫"本 PR 真新增的行"(+ 开头的 diff 行),不扫全文件历史代码
# ═════════════════════════════════════════════════════════
if [[ -n "$CHANGED_JAVA" ]] && decision PRE_PUSH_JAVA_SELF_CHECK "Java 编码反例（新增行）"; then
  info "──────────────────────────────────────"
  info "检查 1:Java 编码反例自查(仅扫本 PR 新增行)"
  info "──────────────────────────────────────"

  # 临时 diff 随本次快照清理，保留工作树的 EXIT trap。
  TMP_DIFF=$(mktemp "$SNAPSHOT_WORKTREE/.pre-push-java-diff.XXXXXX") || exit 2
  # 用 git diff -w -U0 + 解析 hunk header 得到"文件:行号:内容"；-w 忽略纯空白变更
  # (整仓格式化不应把既有代码判成"新增违规")。
  # 只保留 + 行(新增),过滤掉 +++ 头部
  for f in $CHANGED_JAVA; do
    [[ -f "$f" ]] || continue
    # 跳过 test 文件的某些检查会单独标记
    git diff -w -U0 "$BASE_REF...$HEAD_COMMIT" -- "$f" 2>/dev/null | \
      awk -v file="$f" '
        /^@@/ {
          # @@ -a,b +c,d @@ 格式
          match($0, /\+[0-9]+/)
          line = substr($0, RSTART+1, RLENGTH-1) + 0
          line--
          next
        }
        /^\+\+\+/ { next }
        /^\+/ {
          line++
          content = substr($0, 2)
          # 过滤纯注释行(*、//、空)
          if (content ~ /^[[:space:]]*(\*|\/\/|\/\*|$)/) next
          print file ":" line ":" content
        }
        /^-/ { next }
        /^ / { line++ }
      '
  done > "$TMP_DIFF"

  ADDED_LINES_COUNT=$(wc -l < "$TMP_DIFF" | tr -d ' ')
  info "  本 PR 新增 $ADDED_LINES_COUNT 行有效代码(去注释)"

  if [[ "$ADDED_LINES_COUNT" -eq 0 ]]; then
    info "  无新增代码,跳过反例扫描"
    echo ""
  else
    # 用辅助函数扫,避免 src/test/ 的某些检查
    scan() {
      local pattern="$1"
      local desc="$2"
      local exclude_test="${3:-no}"
      local hits
      if [[ "$exclude_test" = "yes" ]]; then
        hits=$(grep -E "$pattern" "$TMP_DIFF" | grep -vE "/src/test/" | head -10 || true)
      else
        hits=$(grep -E "$pattern" "$TMP_DIFF" | head -10 || true)
      fi
      if [[ -n "$hits" ]]; then
        fail "$desc"
        echo "$hits" | sed 's/^/    /'
        return 1
      fi
      return 0
    }

    # 规约 #1:FQN(只看新增行的真实代码,排除 import/package 行)
    fqn_status=0
    fqn_hits=$("$PYTHON_BIN" scripts/ci/check-java-fqn-diff.py "$TMP_DIFF") || fqn_status=$?
    if [[ "$fqn_status" -ne 0 ]]; then
      fail "规约 #1 全限定类型扫描执行失败"
    fi
    if [[ -n "$fqn_hits" ]]; then
      fail "规约 #1 违反 — FQN(必走 import)"
      echo "$fqn_hits" | sed 's/^/    /'
    else
      ok "规约 #1 FQN 通过"
    fi

    # 规约 #3:@Autowired field/setter 注入(test 也守)。
    # 构造器上的 @Autowired 合法(多构造器歧义消解必需),按"注解后首个非注解行是否
    # 以 <文件名>( 开头的构造器声明"区分,是则放行。
    autowired_hits=$(grep -E ":[0-9]+:[[:space:]]*@Autowired[[:space:]]*$" "$TMP_DIFF" || true)
    autowired_bad=""
    if [[ -n "$autowired_hits" ]]; then
      while IFS= read -r awhit; do
        [[ -z "$awhit" ]] && continue
        awfile="${awhit%%:*}"
        awrest="${awhit#*:}"
        awline="${awrest%%:*}"
        awbase=$(basename "$awfile" .java)
        awnext=""
        if [[ -f "$awfile" ]]; then
          awnext=$(awk -v n="$awline" 'NR>n && $0 !~ /^[[:space:]]*(@|$)/ {print; exit}' "$awfile")
        fi
        if ! printf '%s' "$awnext" | grep -qE "^[[:space:]]*(public|protected|private)?[[:space:]]*${awbase}[[:space:]]*\("; then
          autowired_bad+="$awhit"$'\n'
        fi
      done <<< "$autowired_hits"
    fi
    if [[ -n "$(printf '%s' "$autowired_bad" | tr -d '[:space:]')" ]]; then
      fail "规约 #3 违反 — @Autowired field/setter 注入(只允许构造器)"
      printf '%s' "$autowired_bad" | sed '/^$/d;s/^/    /' | awk 'NR <= 10 { print }'
    else
      ok "规约 #3 @Autowired 通过"
    fi

    # 规约 #4:@Transactional 在 Controller/Mapper(只看真注解,非 javadoc)
    trans_hits=$(grep -E "(Controller|Mapper)\.java:[0-9]+:[[:space:]]*@Transactional" "$TMP_DIFF" | head -5 || true)
    if [[ -n "$trans_hits" ]]; then
      fail "规约 #4 违反 — @Transactional 出现在 Controller / Mapper:"
      echo "$trans_hits" | sed 's/^/    /'
    else
      ok "规约 #4 @Transactional 位置通过"
    fi

    # 规约 #5:禁 throw new RuntimeException(test 跳过 — fixture 故意抛)
    scan ":[[:space:]]*throw[[:space:]]+new[[:space:]]+RuntimeException[[:space:]]*\(" \
         "规约 #5 违反 — 禁 throw new RuntimeException(用 BizException.of)" "yes" \
      && ok "规约 #5 RuntimeException 通过"

    # 规约 #7:日志拼接
    scan ":[[:space:]]*log\.(trace|debug|info|warn|error)\([^\"]*\"[^\"]*\"[[:space:]]*\+" \
         "规约 #7 违反 — 日志用占位符,禁字符串拼接" "no" \
      && ok "规约 #7 日志拼接通过"

    # 红线:ZoneId.systemDefault()(test 也守)
    scan "ZoneId\.systemDefault[[:space:]]*\(" \
         "红线违反 — ZoneId.systemDefault() 禁用(用 BatchTimezoneProvider)" "no" \
      && ok "红线 ZoneId.systemDefault 通过"

    # 红线:Charset.forName("UTF-8")
    scan "Charset\.forName[[:space:]]*\([[:space:]]*\"UTF-?8\"" \
         "红线违反 — Charset.forName(\"UTF-8\") 禁用(用 StandardCharsets.UTF_8)" "no" \
      && ok "红线 Charset.forName 通过"

    echo ""
  fi
fi

# ═════════════════════════════════════════════════════════
# 检查 2:API 文档对齐(docs/agent-baseline.md 「API 文档同步」)
# ═════════════════════════════════════════════════════════
if [[ -n "$CHANGED_CTL" ]] && decision PRE_PUSH_API_CONTRACT_ALIGNMENT "Console API 契约文档对齐"; then
  info "──────────────────────────────────────"
  info "检查 2:API 文档对齐"
  info "──────────────────────────────────────"

  # 只对 batch-console-api 的 controller 强制要求(/internal/* 不入主 OpenAPI)
  CONSOLE_CTL=$(echo "$CHANGED_CTL" | grep "batch-console-api/" || true)

  # 排除纯 /internal controller(类级 @RequestMapping("/internal...") 且无 /api 公开映射)——
  # 内网端点(AM webhook / 内部推送)不入 console 主 OpenAPI,与本段注释意图一致。
  if [[ -n "$CONSOLE_CTL" ]]; then
    FILTERED_CTL=""
    while IFS= read -r ctl; do
      [[ -z "$ctl" ]] && continue
      if [[ -f "$ctl" ]] && grep -qE '@RequestMapping\("/internal' "$ctl" && ! grep -qE '"/api' "$ctl"; then
        info "  跳过纯 /internal controller(不入主 OpenAPI):$ctl"
        continue
      fi
      FILTERED_CTL+="$ctl"$'\n'
    done <<< "$CONSOLE_CTL"
    CONSOLE_CTL=$(printf '%s' "$FILTERED_CTL" | sed '/^$/d')
  fi

  # 只有映射、请求绑定或公开端点方法签名变化才是 API 契约变更。依赖注入、变量或服务类型的
  # 内部重构不应强制制造 OpenAPI/协议文档噪声。
  API_CONTRACT_CTL=""
  while IFS= read -r ctl; do
    [[ -z "$ctl" ]] && continue
    if git diff -w -U0 "$BASE_REF...$HEAD_COMMIT" -- "$ctl" | grep -E \
          '^[+-][^+-].*@(RequestMapping|GetMapping|PostMapping|PutMapping|PatchMapping|DeleteMapping|RequestBody|PathVariable|RequestParam|RequestHeader)|^[+-][^+-].*public[[:space:]]+(void|[A-Za-z_][A-Za-z0-9_]*(<[^(){};]*>)?(\[\])?)[[:space:]]+[A-Za-z_][A-Za-z0-9_]*[[:space:]]*\(' \
          >/dev/null; then
      API_CONTRACT_CTL+="$ctl"$'\n'
    else
      info "  跳过无 API 契约变化的 Controller 内部重构:$ctl"
    fi
  done <<< "$CONSOLE_CTL"
  CONSOLE_CTL=$(printf '%s' "$API_CONTRACT_CTL" | sed '/^$/d')

  if [[ -n "$CONSOLE_CTL" ]]; then
    info "Console-api API 契约变更:"
    echo "$CONSOLE_CTL" | sed 's/^/    /'

    if [[ -z "$CHANGED_YAML" ]] || ! echo "$CHANGED_YAML" | grep -q "console-api.openapi.yaml"; then
      fail "controller 改了但 docs/api/console-api.openapi.yaml 没改 — CI pr-gate 会拦"
      info "  修复:同步更新 docs/api/console-api.openapi.yaml(补 path + schema)"
    else
      ok "OpenAPI yaml 同步更新了"
    fi

    if [[ -z "$CHANGED_PROTOCOL" ]]; then
      fail "controller 改了但 docs/api/console-api-protocol.md Changelog 没追加"
      info "  修复:在 protocol.md 的 Changelog 表追加 日期 + 摘要(日期倒序)"
    else
      ok "protocol.md Changelog 同步更新了"
    fi
  fi

  # /internal/* controller 提示(不强制,但建议)
  INTERNAL_CTL=$(echo "$CHANGED_CTL" | grep -E "batch-orchestrator/.*Controller" || true)
  if [[ -n "$INTERNAL_CTL" ]]; then
    warn "orchestrator /internal/* controller 变更(SDK 准客户):"
    echo "$INTERNAL_CTL" | sed 's/^/    /'
    info "  建议同步 docs/api/orchestrator-internal.openapi.yaml(若已立 — Phase 0 项)"
  fi

  echo ""
fi

# ═════════════════════════════════════════════════════════
# 检查 3:Flyway 版本号唯一(防止双人同 V160 冲突)
# ═════════════════════════════════════════════════════════
if [[ -n "$CHANGED_FLYWAY" ]] && decision PRE_PUSH_FLYWAY_MIGRATION "Flyway 版本与 archive 镜像"; then
  info "──────────────────────────────────────"
  info "检查 3:Flyway 版本号"
  info "──────────────────────────────────────"

  for f in $CHANGED_FLYWAY; do
    [[ -f "$f" ]] || continue
    version=$(basename "$f" | grep -oE "V[0-9]+" | head -1)
    info "  新 migration: $f (版本 $version)"

    # 找同版本号的其他 migration(本次 PR 没改但已存在)
    dup=$(find . -path "*db/migration/${version}__*" -not -path "*/target/*" 2>/dev/null \
      | grep -v "$f" | awk 'NR <= 3 { print }')
    if [[ -n "$dup" ]]; then
      fail "Flyway $version 已被占用:"
      echo "$dup" | sed 's/^/    /'
      info "  修复:本 PR 改用下一个版本号(V$(echo "$version" | tr -d V | awk '{print $1+1}'))"
    fi
  done

  # archive 镜像守护(批表必须有 archive 镜像)
  for f in $CHANGED_FLYWAY; do
    [[ -f "$f" ]] || continue
    # 只对显式 batch schema 的表结构变更提示；同一 migration 已同步 archive 时无需另找文件。
    if grep -qiE "(CREATE|ALTER)[[:space:]]+TABLE[[:space:]]+batch\." "$f" 2>/dev/null; then
      version=$(basename "$f" | grep -oE "V[0-9]+" | head -1)
      # 找对应 archive migration
      arch_mig=$(find . -path "*archive*migration*${version}__*" -not -path "*/target/*" 2>/dev/null \
        | awk 'NR == 1 { first = $0 } END { if (NR > 0) print first }')
      if ! grep -qiE "(CREATE|ALTER)[[:space:]]+TABLE[[:space:]]+archive\." "$f" 2>/dev/null \
          && [[ -z "$arch_mig" ]]; then
        warn "  $version 含批表 DDL,但未找到 archive 镜像 migration(docs/agent-baseline.md「archive 冷表对齐」红线)"
        warn "  请人工确认是否需要补 archive 镜像(ArchiveSchemaDriftCheck 启动期会拦截)"
      fi
    fi
  done

  echo ""
fi

# 静态检查结束，回到主工作树执行 Maven 构建。
cd "$ROOT" || exit 2

# ═════════════════════════════════════════════════════════
# 检查 4：增量编译与架构/约定守卫
# ═════════════════════════════════════════════════════════
prepare_cached_maven_worktree() {
  local worktree="$1" common_dir="$2" revision="$3" current_revision git_dir changes
  MAVEN_REUSED_BUILD=0
  if [[ -e "$worktree" || -L "$worktree" ]]; then
    [[ ! -L "$worktree" && -f "$worktree/.git" ]] || return 1
    [[ "$(git -C "$worktree" rev-parse --show-toplevel)" == "$worktree" ]] || return 1
    [[ "$(git -C "$worktree" rev-parse --path-format=absolute --git-common-dir)" == "$common_dir" ]] || return 1
    git_dir=$(git -C "$worktree" rev-parse --absolute-git-dir) || return 1
    [[ -f "$git_dir/pre-push-maven-cache" ]] || return 1
    if git -C "$worktree" symbolic-ref -q HEAD >/dev/null; then
      return 1
    fi
    changes=$(git -C "$worktree" status --porcelain) || return 1
    [[ -z "$changes" ]] || return 1
    current_revision=$(git -C "$worktree" rev-parse HEAD) || return 1
    if [[ "$current_revision" == "$revision" ]]; then
      MAVEN_REUSED_BUILD=1
      return 0
    fi
    # 跨提交复用：新旧提交只要在编译输入上没有差异，已有 target/ 仍然有效，
    # 可以省掉 clean 重新编译；有 Java/POM 变化时仍重建，避免陈旧 class 掩盖错误。
    if compiled_inputs_unchanged "$current_revision" "$revision" &&
       git -C "$worktree" checkout --detach "$revision" >/dev/null 2>&1; then
      MAVEN_REUSED_BUILD=1
      return 0
    fi
    # 只通过 Git 移除同仓库已注册的干净缓存，换提交后必须从空 target 构建。
    git worktree remove "$worktree" || return 1
  fi
  git worktree add --detach "$worktree" "$revision" || return 1
  git_dir=$(git -C "$worktree" rev-parse --absolute-git-dir) || return 1
  touch "$git_dir/pre-push-maven-cache"
}

# 编译输入：Java 源码、POM、Maven Wrapper 与质量规则配置。
compiled_inputs_unchanged() {
  local old_revision="$1" new_revision="$2"
  local changed
  changed=$(git diff --no-renames --name-only "$old_revision" "$new_revision" -- \
    '*.java' '*pom.xml' '.mvn/**' 'mvnw' 'mvnw.cmd' 'config/quality/**') || return 1
  [[ -z "$changed" ]]
}

release_maven_cache_lock() {
  rmdir "$1" 2>/dev/null || true
}

run_maven_checks() {
  local common_dir cache_worktree lock_dir worktree="" revision
  local modules module pending governance_passed=0 standalone=0 governance_incremental=0
  # 隔离 worktree 要么新建（没有 target/），要么通过编译输入校验后复用，均不需要 clean。
  local mvn_compile_goals=(test-compile)

  # 本地并行 reactor：模块之间没有共享写，缩短治理与编译阶段的墙钟耗时。
  if [[ "${MAVEN_ARGS:-}" != *"-T"* ]]; then
    export MAVEN_ARGS="${MAVEN_ARGS:-} -T 1C"
  fi

  revision="$HEAD_COMMIT"
  common_dir=$(git rev-parse --path-format=absolute --git-common-dir) || { fail "无法定位 Git 公共目录"; return; }
  common_dir=$(cd "$common_dir" && pwd -P) || { fail "无法访问 Git 公共目录"; return; }
  cache_worktree="$common_dir/pre-push-maven-worktree"
  lock_dir="$common_dir/pre-push-maven-worktree.lock"

  # 复用已构建的缓存 worktree；仅重推相同提交或编译输入未变时走增量。
  if ! scope_has maven && [[ "${BATCH_PRE_PUSH_CLEAN:-0}" != "1" ]] && mkdir "$lock_dir" 2>/dev/null; then
    if prepare_cached_maven_worktree "$cache_worktree" "$common_dir" "$revision"; then
      worktree="$cache_worktree"
      if [[ "${MAVEN_REUSED_BUILD:-0}" == "1" ]]; then
        governance_incremental=1
      fi
    else
      release_maven_cache_lock "$lock_dir"
    fi
  fi
  if [[ -z "$worktree" ]]; then
    worktree=$(mktemp -d) || { fail "无法创建 Maven 检查目录"; return; }
    if ! git worktree add --detach "$worktree" "$revision"; then
      fail "Maven 检查隔离 worktree 创建失败：$worktree"
      rmdir "$worktree" 2>/dev/null || true
      return
    fi
  fi

  if [[ -n "$CHANGED_JAVA_GOVERNANCE" ]]; then
    if (cd "$worktree" && BATCH_GOVERNANCE_BASE_SHA="$BASE_REF" BATCH_GOVERNANCE_INCREMENTAL="${governance_incremental}" \
        bash scripts/ci/run-java-governance-tests.sh); then
      governance_passed=1
      ok "Java 架构/约定守卫通过（隔离 worktree，incremental=${governance_incremental}）"
    else
      fail "Java 架构/约定守卫失败"
    fi
  fi

  if ! modules=$(cd "$worktree" && "$PYTHON_BIN" scripts/ci/select-pre-push-maven-modules.py <<< "$CHANGED_FILES"); then
    fail "Maven 编译范围识别失败"
  elif [[ "$modules" == "." ]]; then
    info "  根 reactor ${mvn_compile_goals[*]}（公共 Maven 输入变更）"
    (cd "$worktree" && ./mvnw -q "${mvn_compile_goals[@]}") || fail "根 reactor ${mvn_compile_goals[*]} 失败"
    standalone=1
  elif [[ -n "$modules" ]]; then
    pending=""
    while IFS= read -r module; do
      if ((governance_passed)) &&
         [[ -f "$worktree/$module/target/maven-status/maven-compiler-plugin/compile/default-compile/inputFiles.lst" ]]; then
        info "  $module 已在架构守卫中编译"
      else
        pending+="${pending:+,}$module"
      fi
    done <<< "$modules"
    if [[ -n "$pending" ]]; then
      info "  ${mvn_compile_goals[*]} -pl ${pending}（隔离 worktree）"
      (cd "$worktree" && ./mvnw -q "${mvn_compile_goals[@]}" -pl "$pending" -am) || fail "增量 ${mvn_compile_goals[*]} 失败"
    fi
  fi

  if ((standalone)) || grep -qE '^load-tests/(pom\.xml$|src/.*\.java$)' <<< "$CHANGED_FILES"; then
    info "  load-tests 独立 ${mvn_compile_goals[*]}（隔离 worktree）"
    (cd "$worktree" && ./mvnw -q -f load-tests/pom.xml "${mvn_compile_goals[@]}") || fail "load-tests ${mvn_compile_goals[*]} 失败"
  fi

  if [[ "$worktree" == "$cache_worktree" ]]; then
    release_maven_cache_lock "$lock_dir"
  elif ! git worktree remove "$worktree"; then
    fail "Maven 检查隔离 worktree 清理失败：$worktree"
  fi
}

if [[ $SKIP_BUILD -eq 0 ]] && { [[ -n "$CHANGED_JAVA" || -n "$CHANGED_JAVA_GOVERNANCE" ]] || scope_has maven; }; then
  if [[ -n "$CHANGED_JAVA_GOVERNANCE" ]]; then
    decision PRE_PUSH_JAVA_GOVERNANCE "Java 架构与约定守卫"
  fi
  decision PRE_PUSH_MAVEN_COMPILE "增量编译" && run_maven_checks
fi

# ═════════════════════════════════════════════════════════
# 总结
# ═════════════════════════════════════════════════════════
if [[ "${PRE_PUSH_DECISION_ONLY:-0}" == "1" ]]; then
  if declare -f gate_decision_record >/dev/null; then
    gate_decision_record PRE_PUSH_CHECKS planned "推送前静态预检（run-gate 包装）"
  fi
  exit 0
fi
if [[ $errors -eq 0 ]]; then
  ok "全部自查通过,可以 push"
  exit 0
else
  echo ""
  printf '%b❌ 自查发现 %d 个问题,请修复后再 push%b\n' "$RED" "$errors" "$RESET" >&2
  info "失败项汇总:"
  for failure in "${failures[@]}"; do
    printf '  - %s\n' "$failure" >&2
  done
  warn "如需显式报告/忽略本地 pre-push，请使用 BATCH_GATE_GROUP_MODES=local-pre-push=report 或 ignore"
  exit 1
fi
