#!/usr/bin/env bash
# 用途：PR 创建前自动盘点开放 PR 文件重叠，并支持自动 rebase 到最新目标分支及重生成快照冲突。
# 用法：bash scripts/local/pr-preflight-sync.sh [--base origin/main] [--rebase] [--no-fetch] [--help]
set -euo pipefail

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)"
cd "$ROOT"
# shellcheck source=../lib/python-runtime.sh
source "$ROOT/scripts/lib/python-runtime.sh"
batch_require_python

BASE_REF="origin/main"
DO_FETCH=1
DO_REBASE=0

usage() {
  cat <<'EOF'
用法：bash scripts/local/pr-preflight-sync.sh [选项]

选项：
  --base <ref>   目标基线引用（默认：origin/main）
  --rebase       拉取后自动将当前分支 rebase 到目标基线；仅对自动生成快照冲突尝试自动重生成，
                 源码语义冲突会安全中止并列出冲突文件
  --no-fetch     跳过 git fetch
  -h, --help     显示帮助信息
EOF
}

while (($# > 0)); do
  case "$1" in
    --base)
      BASE_REF="${2:?--base requires a ref}"
      shift 2
      ;;
    --rebase)
      DO_REBASE=1
      shift
      ;;
    --no-fetch)
      DO_FETCH=0
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "❌ 未知参数：$1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

CURRENT_BRANCH="$(git branch --show-current)"
if [[ -z "$CURRENT_BRANCH" ]]; then
  echo "❌ 当前处于 detached HEAD，请先切到特性分支。" >&2
  exit 1
fi

if ((DO_FETCH == 1)); then
  REMOTE_NAME="${BASE_REF%%/*}"
  REMOTE_BRANCH="${BASE_REF#*/}"
  if [[ "$REMOTE_NAME" != "$BASE_REF" ]]; then
    echo "🔄 正在拉取最新 ${REMOTE_NAME}/${REMOTE_BRANCH} ..."
    git fetch "$REMOTE_NAME" "$REMOTE_BRANCH" --prune
  fi
fi

BEHIND_COUNT="$(git rev-list --count "HEAD..${BASE_REF}" 2>/dev/null || echo 0)"
AHEAD_COUNT="$(git rev-list --count "${BASE_REF}..HEAD" 2>/dev/null || echo 0)"
echo "📌 当前分支：${CURRENT_BRANCH}（领先 ${BASE_REF} ${AHEAD_COUNT} 个提交，落后 ${BEHIND_COUNT} 个提交）"

# 1. 盘点开放 PR 并检查文件重叠
if command -v gh >/dev/null 2>&1; then
  OPEN_PRS_JSON="$(gh pr list --state open --limit 50 --json number,title,headRefName,headRefOid,baseRefName,files,mergeable,url 2>/dev/null || echo '[]')"
  CHANGED_FILES="$(
    {
      git diff --name-only "${BASE_REF}...HEAD" 2>/dev/null || true
      git diff --cached --name-only 2>/dev/null || true
      git diff --name-only 2>/dev/null || true
      git ls-files --others --exclude-standard 2>/dev/null || true
    } | sort -u
  )"
  "$PYTHON_BIN" - "$CURRENT_BRANCH" "$OPEN_PRS_JSON" "$CHANGED_FILES" <<'PY'
import json, sys

current_branch = sys.argv[1]
open_prs = json.loads(sys.argv[2] or "[]")
local_files = {line.strip() for line in sys.argv[3].splitlines() if line.strip()}
generated_snapshots = {
    "docs/stats/loc-current-lean.md",
    "docs/stats/java-readability-inventory.md",
}

other_prs = [pr for pr in open_prs if pr.get("headRefName") != current_branch]
if not other_prs:
    print("✅ 当前仓库无其他开放 PR，无前置冲突风险。")
    sys.exit(0)

print(f"🔎 当前开放 PR 共 {len(other_prs)} 个，逐一比对文件重叠（本地变更 {len(local_files)} 个文件）：")
overlap_found = False
for pr in other_prs:
    pr_files = {f["path"] for f in pr.get("files", []) if "path" in f}
    overlaps = sorted(local_files & pr_files)
    if not overlaps:
        print(f"  - #{pr['number']} ({pr['headRefName']}, {pr.get('mergeable', 'UNKNOWN')}): 无文件重叠")
        continue
    overlap_found = True
    code_overlaps = [p for p in overlaps if p not in generated_snapshots]
    gen_overlaps = [p for p in overlaps if p in generated_snapshots]
    tag = "⚠️ 含源码/文档重叠" if code_overlaps else "ℹ️ 仅生成快照重叠"
    print(f"  - #{pr['number']} ({pr['headRefName']}, {pr.get('mergeable', 'UNKNOWN')}): {tag}")
    for path in code_overlaps:
        print(f"      [代码/文档] {path}")
    for path in gen_overlaps:
        print(f"      [生成快照] {path}")
if not overlap_found:
    print("✅ 与全部开放 PR 均无文件重叠，可直接基于目标基线创建独立 PR。")
PY
else
  echo "⚠️ 未安装 gh CLI，跳过开放 PR 盘点。" >&2
fi

# 2. 按需自动 rebase 到最新目标基线
if ((DO_REBASE == 0)); then
  if ((BEHIND_COUNT > 0)); then
    echo "ℹ️ 当前分支落后 ${BASE_REF} ${BEHIND_COUNT} 个提交；可加 --rebase 自动同步。"
  fi
  exit 0
fi

if ((BEHIND_COUNT == 0)); then
  echo "✅ 当前分支已基于最新 ${BASE_REF}，无需 rebase。"
  exit 0
fi

if [[ -n "$(git status --porcelain)" ]]; then
  echo "❌ 工作区存在未提交改动，无法自动 rebase；请先提交或暂存后再运行 --rebase。" >&2
  exit 1
fi

echo "🔄 开始 rebase ${CURRENT_BRANCH} -> ${BASE_REF} ..."
if git rebase "$BASE_REF"; then
  echo "✅ rebase 无冲突完成。"
  exit 0
fi

# 仅对白名单自动生成快照尝试自动解决冲突，源码冲突严禁机械选边
while [[ -d "$(git rev-parse --git-path rebase-merge)" || -d "$(git rev-parse --git-path rebase-apply)" ]]; do
  CONFLICTED="$(git diff --name-only --diff-filter=U)"
  if [[ -z "$CONFLICTED" ]]; then
    GIT_EDITOR=true git rebase --continue || break
    continue
  fi
  ONLY_GENERATED=1
  while IFS= read -r file; do
    [[ -z "$file" ]] && continue
    case "$file" in
      docs/stats/loc-current-lean.md|docs/stats/java-readability-inventory.md)
        ;;
      *)
        ONLY_GENERATED=0
        ;;
    esac
  done <<< "$CONFLICTED"

  if ((ONLY_GENERATED == 0)); then
    echo "❌ 检测到源码/文档语义冲突，已停止自动解决，请人工语义合并后执行 git rebase --continue：" >&2
    printf '   %s\n' "$CONFLICTED" >&2
    exit 1
  fi

  echo "🛠️ 仅生成快照冲突，正在自动重生成并继续 rebase ..."
  while IFS= read -r file; do
    [[ -z "$file" ]] && continue
    if [[ "$file" == "docs/stats/loc-current-lean.md" ]]; then
      git checkout --ours -- "$file" || true
      "$PYTHON_BIN" scripts/dev/lean-loc-report.py --write "$file"
      git add "$file"
    elif [[ "$file" == "docs/stats/java-readability-inventory.md" ]]; then
      git checkout --ours -- "$file" || true
      "$PYTHON_BIN" scripts/ci/report-java-readability-inventory.py --output "$file"
      git add "$file"
    fi
  done <<< "$CONFLICTED"
  GIT_EDITOR=true git rebase --continue || true
done

echo "✅ rebase 及生成快照自动同步完成。"
