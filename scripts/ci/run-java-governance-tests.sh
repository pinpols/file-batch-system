#!/usr/bin/env bash
# 用途：Java 架构与约定检查。
# 用法：在仓库根目录执行 bash scripts/ci/run-java-governance-tests.sh；参数与前置环境见下方说明及所属 README。
# Java 架构/约定守卫统一入口：供本地 pre-push 与 PR/Full/Staging Gate 共用。
set -euo pipefail

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)"
cd "$ROOT"

MODULES="$(python3 scripts/ci/check-java-governance-test-coverage.py --print-modules)"
# 本地重推同一提交时复用编译产物，测试报告仍须由本轮生成。
MVN_GOALS=(clean test)
report_options=(--verify-reports)
if [[ "${BATCH_GOVERNANCE_LOCAL:-0}" == "1" ]]; then
  # 本地 pre-push 排除 E2E/容器模块；PR、Full、Staging 等在线门禁仍使用完整模块清单。
  # 报告校验沿用同一排除范围，避免把未执行的模块误判为漏跑。
  MODULES="$(printf '%s' "$MODULES" | tr ',' '\n' | grep -v '^batch-e2e-tests$' | paste -sd, -)"
  report_options+=(--exclude-module batch-e2e-tests)
fi
printf 'Java 治理测试 Maven 模块：%s\n' "$MODULES"
if [[ "${BATCH_GOVERNANCE_INCREMENTAL:-0}" == "1" ]]; then
  MVN_GOALS=(test)
  report_options+=(--reports-after-ns "$(python3 -c 'import time; print(time.time_ns())')")
fi
bash scripts/ci/run-maven-with-resolution-retry.sh -- ./mvnw "${MVN_GOALS[@]}" -pl "$MODULES" -am \
  -Dtest='*ArchTest,*ConventionTest' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dspotless.check.skip=true -Dpmd.skip=true -fae -B
python3 scripts/ci/check-java-governance-test-coverage.py "${report_options[@]}"
