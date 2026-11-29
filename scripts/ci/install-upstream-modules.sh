#!/usr/bin/env bash
# 用途：安装 E2E 与治理测试依赖的上游 Maven 模块。
# 用法：在仓库根目录执行 bash scripts/ci/install-upstream-modules.sh；参数与前置环境见下方说明及所属 README。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export MAVEN_RESOLUTION_RETRY_ATTEMPTS="${MAVEN_RESOLUTION_RETRY_ATTEMPTS:-4}"
export MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS="${MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS:-15}"

bash "$SCRIPT_DIR/run-maven-with-resolution-retry.sh" -- ./mvnw -B -ntp install \
  -DskipTests -Dspring-boot.repackage.skip=true -pl '!batch-e2e-tests'

# 恢复用例后续离线打包 worker，需要 Spring Boot 插件及其传递依赖。
bash "$SCRIPT_DIR/run-maven-with-resolution-retry.sh" -- ./mvnw -B -q -ntp \
  -pl batch-worker/dispatch spring-boot:help
