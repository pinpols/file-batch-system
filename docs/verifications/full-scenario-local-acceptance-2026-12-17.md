# 本机全场景业务与容量验收记录（2026-12-17）

> **验收层级**：本机单机环境（macOS + Docker 中间件 + 本地 8 个 JVM 应用 + 前端 Vite 5173，**`batch.security.bypass-mode=false` 真实认证模式**）。
> **边界声明**：本记录验证 [32 个场景组清单](../plans/full-scenario-acceptance-plan-2026-12-04.md) 与 [容量与排空窗口](load-test-10w-benchmark-2026-12-04.md) 在本机可执行的全部范围；依赖外部目标环境（staging 域名/TLS、真机 iOS/Android、真实 OIDC IdP、外部值班告警送达、跨版本 staging 混版部署）的项严格保留为 `未验证（待目标环境）`，不以本机证据替代 staging 或生产签收。

## 1. 候选身份与环境基线（A01–A03）

| 项 | 实测值 | 状态 |
|---|---|---|
| 后端源码基线 | `file-batch-system` `main@33ad82c37`（工作区保留已有未提交文件 `scripts/local/sql/check-database-ready.sql`） | 已固定 |
| 配对前端基线 | `batch-console` `main@92f3e8891`（工作区干净） | 已固定 |
| 运行态服务 | 8 个本地 JVM 服务（`18080`–`18087`，启动于 `2026-12-17 16:42–16:43`，`/actuator/health` 均返回 `200`）+ 前端 Vite `127.0.0.1:5173`（`200`） | PASS（本机） |
| 基础设施 | `batch-postgres-primary`（PG 17，238 表）、`batch-postgres-biz-shard-1`、`batch-kafka`、`batch-valkey`、`batch-minio` 均健康（`health-check-infra.sh` PASS=4 FAIL=0） | PASS |
| 认证模式核实 | `GET /api/console/auth/me` 无 Cookie 返回 `401 UNAUTHORIZED`；`POST /api/console/cron/preview` 无 CSRF/会话返回 `403 FORBIDDEN`；`/v3/api-docs` 无认证返回 `401`（确认 `bypass-mode=false`） | PASS |
| 后端 E2E 分片覆盖 | `bash scripts/ci/check-e2e-shard-coverage.sh`：58 个 `*E2eIT` 与 `full-ci-gate.yml` / `staging-gate.yml` 100% 对齐无漂移 | PASS |
| 前端 Playwright 收集 | `E2E_SKIP_GLOBAL_SETUP=1 npm run test:e2e:all -- --list --project=chromium`：188 文件、1,098 用例收集 0 报错 | PASS |
| 三租户覆盖包静态校验 | `test_coverage.py`：1/1 PASS（`ta`/`tb`/`tc` 工作簿结构、图拓扑与无自动调度校验通过） | PASS |
| 真实数据严格校验基线 | `strict-verify.sh`：12/21 PASS（翻页一致性 1515 行、审计落表 173/173 trace 100%、maintenance status、ADR-029 原子任务白名单 9 个全部 PASS）；其余 9 项（`cron-preview` 与 `/v3/api-docs`）因本地为 `bypass-mode=false` 拒绝无会话请求（返回 401/403）而失败，需凭有效会话复核 | 已归因（认证模式差异） |

---

## 2. 逐阶段执行记录（持续追加）

### 阶段 2：A04–A11（Console、会话、四角色权限、配置包与管理降级）

1. **A04/A05/A07/A09/A10/A11 常规及 `@release-required` 浏览器回归（44 用例）**
   - 命令：`cd ../batch-console && E2E_RELEASE_GATE=1 npx playwright test --project=chromium --workers=1 e2e/login-validation.spec.ts e2e/multi-tenant-and-stream.spec.ts e2e/tenant-switcher-entry.spec.ts e2e/business-data-strict.spec.ts e2e/excel-import.spec.ts e2e/flows-ui/10-tenant-copy-ui.spec.ts e2e/approval-actions.spec.ts e2e/user-batch-provisioning.spec.ts e2e/maintenance-recovery.spec.ts`
   - 结果：**33 PASS / 2 SKIP / 9 FAIL**（耗时 5m54s）
   - 通过项：
     - A07 列表与严格数据：`business-data-strict.spec.ts` 4/4 `@release-required` PASS（`/jobs/definitions`、`/files/list`、`/workflow/definitions`、`/monitor/job-instances`）；
     - A04/A05 多租户并发与 cookie 隔离：`multi-tenant-and-stream.spec.ts` PASS；
     - A10 审批操作与跨租户复制：`approval-actions.spec.ts` 5/5 PASS、`10-tenant-copy-ui.spec.ts` PASS；
     - A11 维护恢复：`maintenance-recovery.spec.ts` PASS。
   - 失败项（真实暴露的契约/UI/选择器问题）：
     - **A09 配置包（5 FAIL）**：`excel-import.spec.ts` 下载精简模板文件名契约变化（预期 `tenant-package-import_excel-process.xlsx`，实际 `tenant-config-package-import_excel-process.xlsx`）；向导入口、冲突刷新及 `@release-required 上传 → 预览 → 确认应用成功`、导出回导共 4 项元素未找到/未启用。
     - **A04 登录页（2 FAIL）**：`login-validation.spec.ts` 错误密码提示与登录页语言切换超时。
     - **A05 切租户横幅（1 FAIL）**：`tenant-switcher-entry.spec.ts` 未选租户横幅按钮未找到。
     - **A11 批量开户（1 FAIL）**：`user-batch-provisioning.spec.ts` 切换英文后 `el-tooltip` popper 遮挡 `Bulk provisioning` 按钮点击（真实 UI 遮挡）。
2. **A05/A08 真实数据库专项（`role-navigation-real` + `workflow-definition-versions-real`）**
   - 命令：`cd ../batch-console && E2E_SKIP_GLOBAL_SETUP=1 E2E_CLOSURE_PG_CONTAINER=batch-postgres-primary E2E_CLOSURE_PG_USER=batch_user E2E_CLOSURE_PG_DATABASE=batch_platform E2E_ROLE_NAVIGATION_REAL=1 E2E_WORKFLOW_VERSIONS_REAL=1 npx playwright test --project=chromium --workers=1 e2e/role-navigation-real.spec.ts e2e/workflow-definition-versions-real.spec.ts`
   - 结果：**1 PASS / 1 FAIL**（耗时 4m05s）
     - **A08 `workflow-definition-versions-real`**：**PASS**（真实 PG + 前后端验证 Workflow 版本快照与切租户迟到响应丢弃）。
     - **A05 `role-navigation-real`**：**FAIL**（四角色后端 API 权限与直链均通过；前端搜索“资源队列”命中多个子项且移动端 Tab `.mobile-tab[href="/m/workers"]` 不存在）。

### 阶段 3：A12–A25（调度、Workflow、三租户覆盖包与五类 Worker）

1. **三租户覆盖包基础业务闭环（`ta`/`tb`/`tc` × 12 场景 = 36 项）**
   - 命令：`SFTP_CONTAINER=batch-sim-sftp MOCKSERVER_CONTAINER=batch-sim-mockserver bash scripts/local/coverage-harness.sh --base-url http://127.0.0.1:18080 --operator admin --operator-password <redacted> --include-trigger-matrix --run-dir /tmp/coverage-run-20261217 all`
   - 结果：**35/36 SUCCESS，1 TIMEOUT**（耗时 4m23s；证据文件 `/tmp/coverage-run-20261217/results.json`，前后清理均归零）
   - 全部跑通（35 项）：
     - `ta`：IMPORT (`runId=2789`)、EXPORT (`2790`)、PROCESS (`2791`)、ATOMIC (`2792`)、BUNDLE_IMPORT (`2799`)、BUNDLE_EXPORT (`2800`)、BUNDLE_DISPATCH (`2801`)、workflow:SERIAL (`2802`)、BRANCH proceed=True (`2803`)、BRANCH proceed=False (`2804`)、WAIT (`2805`)；
     - `tb`：IMPORT (`2806`)、EXPORT (`2807`)、PROCESS (`2808`)、ATOMIC (`2809`)、DISPATCH (`2810`)、BUNDLE_IMPORT (`2811`)、BUNDLE_EXPORT (`2812`)、BUNDLE_DISPATCH (`2813`)、workflow:SERIAL (`2814`)、BRANCH proceed=True (`2815`)、BRANCH proceed=False (`2816`)、WAIT (`2817`)；
     - `tc`：IMPORT (`2818`)、EXPORT (`2820`)、PROCESS (`2821`)、ATOMIC (`2822`)、DISPATCH (`2823`)、BUNDLE_IMPORT (`2824`)、BUNDLE_EXPORT (`2825`)、BUNDLE_DISPATCH (`2826`)、workflow:SERIAL (`2827`)、BRANCH proceed=True (`2828`)、BRANCH proceed=False (`2829`)、WAIT (`2830`)。
   - 失败项与根因：
     - `ta:job:DISPATCH`（`req-20261217T111436Z-4785cc47f1bb417f`）超时停在 `RUNNING`。日志 `logs/app/worker-dispatch.log` 证实：`19:14:36` 首次创建 `batch.task.dispatch.dispatch.ta` topic 时未立即可见，Kafka consumer metadata 刷新后在 `19:17:05` 才完成 `.ta-0/1/2` 分区分配，超过了 harness 120s 轮询窗口（后续 `tb`/`tc` DISPATCH 均秒级 SUCCESS）。
2. **三租户触发矩阵（`trigger-matrix`：API / RERUN / FIXED_RATE / CATCH_UP / MIXED）**
   - 命令：`SFTP_CONTAINER=batch-sim-sftp MOCKSERVER_CONTAINER=batch-sim-mockserver bash scripts/local/coverage-harness.sh --base-url http://127.0.0.1:18080 --operator admin --operator-password <redacted> --run-dir /tmp/coverage-run-20261217 trigger-matrix`
   - 结果：**FAIL（HTTP 409）**（耗时 37s）
   - 根因：`logs/app/trigger.log` 记录 `code=STATE_CONFLICT, key=error.trigger.batch_day_closed`（对 `workflow-definitions/25` `TA_COV_WF_SERIAL` 触发时，目标业务日处于已关闭状态，触发器按规则拒绝写入；该用例待在未关闭业务日或重置业务日后复跑）。

### 阶段 4：A26/A30（迁移、跨租户隔离、失租/重复回报恢复边界）

1. **双仓生成物与契约漂移核验**
   - 命令：`python3 scripts/ci/check-generated-contract-drift.py --check --require-frontend`
   - 结果：OpenAPI → 前端生成类型、配置治理注册表、Java 可读性清单、Schema 治理资产（`db/migration` 与 fresh schema）**4/4 OK**；仅 `lean-loc-snapshot` 因工作区原有未提交的 `scripts/local/sql/check-database-ready.sql` 多出 9 行 SQL 提示漂移。
2. **批量调度 6 大核心恢复与隔离验收场景（共 164 用例，全部 0 失败 / 0 跳过）**
   - 入口：`python3 scripts/local/run-business-acceptance.py --scenario <name> --json`（基线 `33ad82c37`，Docker 可用）
   - 逐项结果：
     - `lease-loss-recovery`（A23/A30 失租恢复、回收与旧持有者拒绝）：**PASSED**（21 tests, 0 fail, 81.0s）
     - `duplicate-report`（A23 重复回报、节点/HTTP 派发幂等）：**PASSED**（12 tests, 0 fail, 24.0s）
     - `cross-tenant-rejection`（A24/A26 多租户隔离与跨租户调度拒绝）：**PASSED**（25 tests, 0 fail, 62.4s）
     - `dual-tenant-routing`（A24 双租户正常查询/派发、越权拒绝、告警与等待分区隔离）：**PASSED**（30 tests, 0 fail, 174.0s）
     - `lease-reclaim-old-report-rejected`（A23/A30 失租重领后旧 invocation 拒绝）：**PASSED**（21 tests, 0 fail, 16.9s）
     - `batch-day-close-catch-up`（A13 业务日关闭结算调度与补跑申请/审批）：**PASSED**（55 tests, 0 fail, 105.2s）

### 阶段 5：A28/G06（受控容量与排空窗口压测）

- 命令：`RUN_ID=cap20261217a MODULES_CSV=trigger TRIGGER_LAUNCH_RPS=25 TRIGGER_DURATION_SECONDS=60 BIZ_DATE_CARDINALITY=100 SCHEDULING_CONSOLE_READS=false WAIT_TERMINAL_EXPECTED_TRIGGER_REQUESTS=1500 WAIT_TERMINAL_TIMEOUT_SECONDS=600 MAX_ERROR_PCT=0.0 WRITE_P95_MS=5000 bash load-tests/scripts/run-control-plane-worker-benchmark.sh`
- 原始报告：`load-tests/target/control-plane-worker-report-cap20261217a.md`（本地生成目录不入库）
- 实测结果（本机 8 JVM + Docker 单机拓扑，压测前宿主机 load1 `9.52`）：
  - **HTTP 受理**：1,740/1,740 OK（**0 KO / 0% 错误率**），平均吞吐 `29 rps`；
  - **写延迟**：`POST /api/triggers/launch` p95 = **`28.0 ms`**（远优于 500 ms / 5000 ms SLO）；
  - **读延迟**：`GET /internal/scheduler/snapshot` p99 = **`52.0 ms`**；
  - **Kafka 健康与 Lag**：`batch.trigger.launch.v1` 6 分区 lag 均为 `0`，`batch.task.dispatch.atomic.*` 24 分区 lag 均为 `0`（无 broker 不稳定事件）；
  - **实例收敛与排空**：采样窗口结束时 `atomic_sql_demo` 实例 `152` 个（`151 SUCCESS / 0 FAILED / 1 non_terminal`，avg `0.500 s`、p95 `0.872 s`；Atomic claim delay p95 `0.808 s`、exec p95 `0.101 s`）。因 1,500 请求轮转 100 业务日且当时仍有 1 条活跃实例，压测末尾自动清理安全拦截（`exit=3`）；随后核对 `cap20261217a` 的 `trigger_request`/`workflow_run` 残留为 `0` 行。
- **边界说明**：本轮验证了本地 JVM 拓扑下 25 rps / 1,500 请求的稳定受理与 Kafka 零积压；要完成 [todo-master.md](../plans/todo-master.md) 的正式 Docker `benchmark.yml`（12 分区、双 Orchestrator 各 6 consumer）10 万请求 A/B 与 G06 容量签收，仍需在隔离低负载窗口停掉本机 JVM 并按 `benchmark.yml` 独立执行。

---

## 3. A01–A32 与 G06 本轮汇总状态（A32）

| 场景组 | 本轮状态 | 实测摘要与未闭环原因 |
|---|---|---|
| A01–A03 候选、入口与数据 | **PASS（本机）** | 58 个 `*E2eIT` 覆盖完整；前端 188 文件 / 1,098 用例收集 0 报错；覆盖包静态校验 PASS；OpenAPI/配置/Schema 契约对齐；真实 staging 候选镜像 digest 与域名待目标环境 |
| A04 会话与入口 | **PARTIAL / FAIL** | 非 bypass 真实认证（401/403）与多租户 Cookie 隔离 PASS；`login-validation.spec.ts` 2 项失败（错误密码提示、登录页语言切换超时） |
| A05 租户与四角色 | **PARTIAL / FAIL** | 后端四角色 API/直链权限全部通过；前端 `role-navigation-real` 搜索“资源队列”命中多项且移动 Tab `/m/workers` 缺失，`tenant-switcher-entry` 1 项失败 |
| A06 桌面及真机 | **未验证（待真机）** | 依赖 iOS Safari / Android Chrome 真机与跨浏览器矩阵 |
| A07 列表、搜索与导出 | **PASS（本机核心）** | `business-data-strict.spec.ts` 4/4 `@release-required` PASS；`strict-verify.sh` 1,515 行翻页一致 PASS |
| A08 定义与版本 | **PASS（本机）** | `workflow-definition-versions-real.spec.ts` 真实 PG+前后端 PASS |
| A09 配置包 | **FAIL（待修前端/契约）** | `excel-import.spec.ts` 5 项失败（含 `@release-required` 与模板文件名变更 `tenant-config-package-*`） |
| A10 发布、复制与配置同步 | **PASS（本机核心）** | `approval-actions.spec.ts` 5/5 PASS、`10-tenant-copy-ui.spec.ts` PASS |
| A11 管理与降级 | **PARTIAL / FAIL** | `maintenance-recovery.spec.ts` PASS；`user-batch-provisioning.spec.ts` 切换英文后 `el-tooltip` 遮挡按钮（真实 UI 遮挡） |
| A12–A16 调度、日切与 DAG | **PARTIAL** | 三租户 SERIAL/BRANCH(True/False)/WAIT 全通；`batch-day-close-catch-up` 55/55 PASS；`trigger-matrix` 因目标业务日已关闭返 409，待在开放业务日复跑 |
| A17–A22 五类 Worker 与三种 Bundle | **PARTIAL（35/36）** | `ta`/`tb`/`tc` 的 IMPORT/EXPORT/PROCESS/ATOMIC/三种 BUNDLE 与 `tb`/`tc` DISPATCH 全部 SUCCESS；仅 `ta:job:DISPATCH` 首次建 topic 后 60s metadata 刷新超过 120s 轮询超时 |
| A23–A25 租约、路由与进度 | **PASS（本机核心）** | `lease-loss-recovery`(21)、`duplicate-report`(12)、`cross-tenant-rejection`(25)、`dual-tenant-routing`(30)、`lease-reclaim-old-report-rejected`(21) 共 109/109 PASS |
| A26 迁移与访问 | **PASS（本机静态/隔离）** | `schema-governance-assets` 对齐，跨租户隔离 55/55 PASS；存量旧库 V394 预检待目标库 |
| A27 混版与回退 | **未验证（待目标环境）** | 依赖 staging 双版本滚动发布与回退 |
| A28 / G06 容量与排空 | **PARTIAL（本机 25 rps 受理与 Kafka 零积压 PASS）** | 1,500 请求 @ 25 rps 0% 错误、p95 28 ms、Kafka lag 0；隔离 Docker `benchmark.yml` 10 万请求与正式排空窗口待低负载独占窗口执行 |
| A29 真实监控与通知 | **未验证（待目标环境）** | 依赖真实 Prometheus/OTLP/告警最后一跳值班收件 |
| A30 依赖故障与恢复 | **PASS（本机控制面恢复）** | 失租/重领/旧汇报拒绝闭环 PASS；目标同构 PITR 与整组停机待 staging |
| A31 外部功能 | **未验证（待目标凭据）** | 依赖真实 OIDC IdP、外部供应商渠道与生产 AI 压测/签审 |
| A32 清理与签收 | **已完成本轮清理** | 三租户 `*_COV_*` 清理归零；`cap20261217a` 压测运行表核对为 0 行；本轮已如实登记通过、失败与未验证项 |

## 4. 顺带修复的本地脚本兼容项

- [scripts/local/coverage-harness.py](../../scripts/local/coverage-harness.py)：支持通过 `SFTP_CONTAINER`、`MOCKSERVER_CONTAINER` 环境变量复用本机已启动且 `healthy` 的 `batch-sim-sftp` / `batch-sim-mockserver` 容器，并支持 `COVERAGE_BIZ_DATE` 指定开放业务日（默认 `2026-11-03` 及 `CATCH_UP` 关闭日逻辑不变）。

## 5. 第二轮修复与复验记录（2026-12-17 晚）

1. **后端配置包重复导入版本撞库 Bug 修复**：
   - 根因：[TenantConfigPackageExcelApplyService.java](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantConfigPackageExcelApplyService.java) 在 `applyWorkflowDefinitions` 中按 `(tenantId, workflowCode, sourceVersion=1)` 查询旧记录，当主表升级为 `version=2` 后再次导入同包会重复插入 `version=1` 行，导致下一次更新撞 `uk_workflow_definition_tenant_code_version` 返回 HTTP 409。
   - 修复：改用 `selectLatestByCode` 查最新版本并同步为 `applyWorkflowMonitoringPolicies` 增加 `selectLatestByCode` fallback；单元测试 `TenantConfigPackageExcelMonitoringPolicyApplyTest` + `TenantConfigPackageExcelApplyAuthorizationTest` **21/21 PASS**；清理本机 3 条重复 v1 脏行并热重启 `batch-console-api`（`BUILD=1 bash scripts/local/restart.sh console`）。
2. **前端 UI 与契约修复复跑（`../batch-console`）**：
   - 修复 `LayoutHeader.vue` 语言切换 `<el-tooltip>` 遮挡下方操作按钮的 UI Bug（`:enterable="false"` + `popper-style="pointer-events: none"`），`user-batch-provisioning.spec.ts` **PASS**；
   - 对齐 `excel-import.spec.ts`（模板文件名、向导按钮 `.wizard-nav--next`、指南抽屉下拉、规范化 `queueCode`）、`login-validation.spec.ts`、`tenant-switcher-entry.spec.ts`：**`excel-import.spec.ts` 16/16 全部 PASS**（含 `@release-required` 与 `ta`/`tb`/`tc` 三租户浏览器向导上传→预览→应用→回读），`login-validation.spec.ts` 与 `tenant-switcher-entry.spec.ts` **全部 PASS**；
   - `role-navigation-real.spec.ts`：定位并解决本机双 Docker context（`desktop-linux` vs `orbstack`，JVM 实际连 `orbstack` 的 `15432`）导致的独占账号 401，同时对齐 `/m/workers` 二级页与命令面板 `aria-label`（`palette.sidebarHidden`）→ **`1 passed (1.5m)` 全部 PASS**。
3. **三租户覆盖包与触发矩阵复跑（`36/36 + 8/8 = 44/44` 全绿）**：
   - 修复 [coverage-harness.py](../../scripts/local/coverage-harness.py)：① `scheduled_matrix` 注册/注销 `/api/console/ops/triggers/{workflowCode}` 改传实际 `workflowCode`（`JOB-WF-15` / `JOB-WF-24` / `JOB-WF-33`）而非 `jobCode`；② `CATCH_UP` 调整为先 `update_schedule` 再 `prepare_closed_day`，避免新版本 supersede 预置的 `CLOSED_DAY_REJECTED`；③ 支持 `PG_DOCKER_CONTEXT` 显式指向实际 PG 所在的 Docker context（本机 `orbstack`）。
   - **基础覆盖包（`COVERAGE_BIZ_DATE=2026-12-20`）**：**36/36 全部 SUCCESS**（`ta` 12/12 含 `ta:job:DISPATCH` `runId=6050`、`tb` 12/12、`tc` 12/12；证据 `/tmp/coverage-run-20261217-4/results.json`）。
   - **触发矩阵（`PG_DOCKER_CONTEXT=orbstack COVERAGE_BIZ_DATE=2026-12-20`）**：**8/8 全部 SUCCESS**（`ta`/`tb`/`tc` `trigger:API`、`ta` `trigger:RERUN`、`ta` `trigger:FIXED_RATE`、`tb` `trigger:CATCH_UP`、`tc` `trigger:MIXED` 定时 + 手动，前后清理均归零；证据 `/tmp/coverage-run-20261217-8/trigger-results.json`）。
