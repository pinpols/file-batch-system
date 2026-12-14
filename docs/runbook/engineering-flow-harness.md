# 工程流程 Harness

本页固定项目结构、变更预检、生成物同步、本地运行态、PR 收尾和批量调度验收的只读入口。目标不是替代领域判断，而是让同一输入得到同一结论，并让 Agent 和人复用同一份证据。

## 1. 项目结构与模块归属

```bash
python3 scripts/ci/report-project-structure.py                 # 目录树 + 模块 + 资产域
python3 scripts/ci/report-project-structure.py --json          # 机器可读
python3 scripts/ci/report-project-structure.py --check         # POM/目录/索引漂移检查
python3 scripts/ci/report-project-structure.py --path <path>   # 单路径归属与构建入口
```

- reactor 模块从根 POM 递归发现；`batch-worker/**`、`sdk/java/**` 按实际 POM 展开
- `load-tests/`、`security-scan/` 标记为独立 reactor；SDK 各语言和部署/文档/脚本等按资产域登记
- 未登记的顶层路径、被 Git 跟踪的 `target/`/`build/` 产物、缺失 POM 会让 `--check` 失败
- 模块职责、依赖方向和例外仍以 [项目结构](../architecture/project-structure.md) 与依赖边界检查器为权威，本报告只回答“文件归哪里”

## 2. 变更预检计划

```bash
python3 scripts/ci/plan-change-precheck.py --staged
python3 scripts/ci/plan-change-precheck.py --base origin/main --head HEAD --json
```

输出：

- 命中路径与统一变更范围
- 受影响 Maven 模块
- 提交阶段、推送阶段、PR 阶段应跑门禁及原因
- 需要同步的生成物（LOC、可读性清单、配置注册表、fresh schema、前端生成类型、SBOM）
- 建议命令

提交与推送门禁来自实际执行器的决策模式：`pre-commit-checks.sh` 与
`pre-push-sdk-checks.sh` 在 `PRE_COMMIT_DECISION_ONLY=1` / `PRE_PUSH_DECISION_ONLY=1`
下复用自身条件路由，只输出门禁 ID、`planned`/`skipped` 决策和原因，不执行检查、不写索引。
计划通过 `BATCH_GATE_DECISIONS_FILE` 直接消费该输出，因此报告不会声明不存在的门禁。
`--staged` 的推送预检读取索引与 `HEAD`，显式 `--base/--head` 则按指定提交树判断配置注解。
两种预检均只输出配置默认值与 Helm 环境变量同步的门禁决策。

PR job 由工作流范围路由决定，仍是计划的一部分；未知路径沿用保守路由，不静默跳过。
测试覆盖：`scripts/ci/tests/test_change_precheck_plan.py` 用文档、共享 Mapper、共享 Action、
新模块、改名、删除、配置注解增删及工作区与索引不一致等用例对账预检与执行 ID。

## 3. 生成物与双仓契约

```bash
python3 scripts/ci/check-generated-contract-drift.py
python3 scripts/ci/check-generated-contract-drift.py --check --json
```

检查项：

- 后端 `docs/api/console-api.openapi.yaml` → 配对前端 `../batch-console/src/types/api.generated.ts`
- `@ConfigurationProperties` → 配置治理登记表
- 源码 → LOC 快照
- 生产 Java → 可读性清单
- `db/migration` → fresh schema 资产

前端仓库缺失时默认状态为 `not_checked`。后端 PR 涉及 API 时，优先解析 `pinpols/batch-console` 同名分支的提交 SHA，分支不存在时解析该仓库 `main` 的提交 SHA。网络或查询错误会阻断检查。PR 摘要记录实际检出的 SHA。Full 门禁对照前端 `main`，两仓契约同步后以各自主干检查签收。CI 要求前端输入时传入 `--require-frontend`。比较使用当前后端 checkout 的 OpenAPI。

## 4. 本地运行态

```bash
python3 scripts/local/report-runtime-state.py --json
python3 scripts/local/report-runtime-state.py --record
python3 scripts/local/report-runtime-state.py --smoke http://127.0.0.1:18082/actuator/health
```

记录源码 SHA、工作区状态、`build/runtime-jars` 的 SHA-256、应用 JAR 的构建 SHA、Actuator 健康、本地 Compose 容器镜像 revision 与显式 smoke。应用 JAR 由 Java 的 `-jar` 参数与 `lsof` 的打开记录共同确认。读取 manifest 时核对 inode，文件已替换或构建 SHA 缺失时保留 `source_sha_verified=false`。前端记录配对仓库 SHA、包版本、dist 修改时间和 Node 进程。

`--record` 追加一条带 `observed_at` 的 JSONL 到 `build/runtime-state/runtime-state-YYYY-MM.jsonl`，保留每次查询时的源码、进程启动时间、JAR 摘要、容器镜像和前端版本，用于回答“某个时间跑的是哪个版本”。该目录只做本地留痕，不进入版本控制。

后端构建 SHA 由 `scripts/local/build-apps.sh` 注入 `Implementation-Build-SHA`，工作区有未提交改动时标记 `-dirty`；直接执行 `mvnw package` 或手工镜像构建未传 `BUILD_REVISION` 时为 `unknown`。应用就绪后会输出一行 `build identity app=... version=... commit=... pid=... host=...`，可直接在 `logs/current/app/<module>.log` 与容器日志中检索。

`scripts/local/start-all.sh`、`restart.sh`、`stop-all.sh` 还把每次启动/停止追加到 `logs/current/app/lifecycle.jsonl`（UTC 时间、模块、pid、JAR 摘要、源码 commit、脏标记），用于还原本地启动历史。

## 5. PR 收尾

```bash
python3 scripts/ci/report-pr-closure.py --pr <N>
python3 scripts/ci/report-pr-closure.py --pr <N> --check --json
```

核对 PR head、必需检查、合并 SHA 是否在最新 `origin/main`、合并提交的主干 Full CI、PR 来源仓库、精确 ref、本地和远端 tip 与 worktree 占用。来源仓库必须与 `origin` 一致。现存分支的 tip 必须等于 PR head，且工作树确认未占用，才给出清理候选。主干刷新或工作树查询失败时，`--check` 返回失败并保留证据缺失原因。

## 6. 批量调度业务验收

```bash
python3 scripts/local/run-business-acceptance.py --list
python3 scripts/local/run-business-acceptance.py --scenario lease-loss-recovery --dry-run
python3 scripts/local/run-business-acceptance.py --scenario duplicate-report --json
```

固定场景复用既有 Maven 测试：

| 场景 | 覆盖 |
|---|---|
| `lease-loss-recovery` | 失租恢复、回收调度、旧持有者续约/完成被拒绝 |
| `duplicate-report` | 重复回报、节点派发幂等、HTTP 派发幂等 |
| `cross-tenant-rejection` | 多租户隔离、跨租户调度拒绝 |
| `dual-tenant-routing` | 双租户正常查询/派发、越权拒绝、告警与等待分区隔离 |
| `lease-reclaim-old-report-rejected` | 失租重领后旧 invocation 不得执行或上报 |
| `batch-day-close-catch-up` | 业务日关闭后的结算调度与补跑申请/审批 |

每次运行记录源码 SHA、工作区状态、Docker 可用性、命令、耗时、Surefire 用例统计和原始日志。Surefire 报告按独立运行标识与指定模块归集，每个指定测试类须有至少一个实际执行的用例。退出非零、报告损坏或用例失败都会使验收失败。日志位于 `build/business-acceptance/`。

## 边界

- 结构报告不替代模块职责评审；预检计划不替代门禁本身
- 双仓契约检查只覆盖已登记的生成物；新增生成器时需同步本页和检查脚本
- 运行态与业务验收依赖本机环境，不能把本地通过等同于 CI/预发布/生产通过
- 所有入口默认只读；合并、删除、启停、部署沿用现有授权
