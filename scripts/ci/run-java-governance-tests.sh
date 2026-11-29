#!/usr/bin/env bash
# 用途：Java 架构与约定检查。
# 用法：在仓库根目录执行 bash scripts/ci/run-java-governance-tests.sh；参数与前置环境见下方说明及所属 README。
# Java 架构/约定守卫统一入口：供本地 pre-push 与 PR/Full/Staging Gate 共用。
set -euo pipefail

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)"
cd "$ROOT"

MODULES="batch-test-support,batch-orchestrator,batch-trigger,batch-worker/core,batch-worker/import,batch-worker/export,batch-worker/process,batch-worker/dispatch,batch-worker/atomic,batch-console-api,batch-e2e-tests"

python3 scripts/ci/check-java-governance-test-coverage.py
# 本地 pre-push 复用持久化 worktree 时可通过 BATCH_GOVERNANCE_INCREMENTAL=1 跳过 clean，
# 复用 target/ 增量编译缓存；CI 与默认调用保持完整 clean test。
MVN_GOALS=(clean test)
if [[ "${BATCH_GOVERNANCE_INCREMENTAL:-0}" == "1" ]]; then
  MVN_GOALS=(test)
fi
bash scripts/ci/run-maven-with-resolution-retry.sh -- ./mvnw "${MVN_GOALS[@]}" -pl "$MODULES" -am \
  -Dtest='*ArchTest,*ConventionTest' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dspotless.check.skip=true -Dpmd.skip=true -fae -B
python3 scripts/ci/check-java-governance-test-coverage.py --verify-reports
