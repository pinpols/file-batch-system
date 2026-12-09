# 工程成熟度路线图

本文持续维护当前工程路线和对应证据入口；不沿用旧成熟度评分或已完成路线图中的固定数量。
本文把 Java 后端、数据库、运维、CI 和配对前端协作的长期治理目标收敛为一个当前入口。旧评估与路线图中的有效要求已并入现行治理规则，当前事项按 待办总表 和对应专项方案维护。

## 成熟度目标

| 维度 | 当前口径 | 目标口径 |
|---|---|---|
| Java 服务边界 | 多模块 + bounded context + ArchUnit | 领域边界、应用端口、基础设施适配和测试证据同步收敛 |
| API 契约 | OpenAPI、协议文档和前端生成类型联动 | Controller DTO、错误码、权限、审计和前端 fixture 同步变更 |
| 数据库治理 | Flyway、SQL 安全门禁和只读 schema 巡检 | 表、索引、分区、归档、RLS、初始化卷和真实库版本形成固定巡检 |
| 批处理可靠性 | Outbox、DLQ、claim/report、重试和补偿已成体系 | 业务 SLO、积压阈值、文件到达准点率、重放成功率和告警闭环 |
| CI / 发布 | PR gate、Full Gate、staging、镜像构建分层 | 按变更域聚合失败,发布前证据可复查,main 失败可追责 |
| 运维与灾备 | Runbook 覆盖部署、HA、备份、观测 | 恢复演练、容量压测、故障注入和依赖降级成为定期证据 |

## 工程化借鉴清单

以下内容作为后续治理 PR 的固定判断口径,不是要求一次性重构。

| 领域 | 借鉴做法 | 本项目落点 |
|---|---|---|
| 契约链 | Controller DTO、OpenAPI、前端生成类型、权限矩阵、错误码和审计字段组成强契约链 | 改 `/api/console/**` 必须同步 `docs/api/`、配对前端生成类型、测试 fixture 和协议说明 |
| 数据库治理 | Flyway、表结构、索引、分区、归档、清理脚本、初始化卷和测试库版本进入固定巡检 | `scripts/db/inspect-schema-governance.sh` 输出治理报告,后续可接 nightly 或 full gate |
| 可观测性 | TraceId、JobId、TenantId、BatchDay、StepId、InstanceId 在日志、接口、审计和前端提示中一致 | 排障目标是 3 分钟内从用户报错定位到租户、实例、步骤和模块 |
| 批处理 SLO | 不只看服务可用性,还看调度延迟、批次日完成率、重试恢复、积压深度、文件准点和 Worker 心跳 | [`../runbook/slo-sli-catalog.md`](../runbook/slo-sli-catalog.md) 作为指标口径入口 |
| 防误操作 | 重放、批量取消、配置导入、权限变更、密码重置和租户级操作需要 dry-run、影响预览、二次确认、审计和补偿说明 | 高危能力先在服务端定义影响范围和审计字段,前端只做表达和确认 |
| 主干保护 | 小 PR、变更影响清单、按需门禁、main full gate 追踪 | PR 描述必须明确 API、DB、权限、迁移、脚本、文档和发布影响 |
| 本地重建 | 一条权威路径清理容器、重建卷、启动基础件、后端、前端和 smoke | 本地脚本和 runbook 不互相复制;命令漂移由文档/脚本门禁拦截 |

## P0: 生产准入底座

1. **接口契约链**
   - 修改 `/api/console/**` 时同步 OpenAPI、前端生成类型、权限矩阵、错误码和测试 fixture。
   - 内部 `/internal/**` 保持明确协议,不被 Console 包络规则误套。
   - TraceId、tenantId、bizDate、jobInstanceId、stepInstanceId 等定位字段应在接口、日志、审计和前端错误提示中保持一致。

2. **数据库与 SQL 治理**
   - DDL 只走 Flyway migration;运维和巡检 SQL 进入 `scripts/db/` 对应目录。
   - 表职责、索引依据、分区策略、归档策略和 RLS 边界需要文档入口。
   - 低使用索引、分区膨胀和 pending migration 只能作为候选证据;DROP 或迁移必须结合 staging/生产统计、查询计划和回滚窗口。

3. **批处理主链路可靠性**
   - Trigger → Orchestrator → Outbox → Kafka → Worker claim/report → Console 查询链路必须有真实 E2E 或集成测试证据。
   - 重试、取消、补偿、重放和审批不得只测 happy path。
   - READY / WAITING / terminal / failed terminal 等状态分类必须由领域枚举或专项测试守护。

4. **安全与租户隔离**
   - 四角色 RBAC、tenant guard、RLS、对象存储路径、密钥注入和审计字段必须 fail-closed。
   - 本地兼容开关不得静默进入生产 profile。
   - 对象存储、AI 附件、批量文件和系统文档的物理隔离边界需要在配置和文档中一致。

## P1: 大厂工程实践对齐

1. **可观测性和 SLO**
   - 将调度延迟、批次日完成率、Outbox 积压、Kafka lag、文件到达准点率、重试成功率和 Worker 心跳漂移列入 SLI。
   - 告警阈值需要能反查到业务 SLO 或容量假设,避免只有技术指标。
   - 线上排障目标是通过 TraceId / tenantId / bizDate / instanceId 在 3 分钟内定位到模块与关键状态。

2. **防误操作**
   - 高危操作默认提供 dry-run、影响范围预览、二次确认、审计记录和补偿说明。
   - 配置导入、批次日重放、批量取消、密码重置、租户级权限变更和对象清理必须有回滚或恢复边界。

3. **测试分层**
   - 单测验证纯逻辑和边界分类。
   - 集成测试验证事务、DB、Kafka、MinIO、Redis 和配置 profile。
   - E2E / staging 验证跨服务真实链路,不得用 mock 结果替代。
   - 性能结论必须带环境、负载、数据规模、指标和未覆盖项。

4. **CI 失败聚合**
   - 可独立执行的检查应汇总后再失败,一次 PR 暴露全部问题。
   - 基础环境、依赖安装、checkout 和无法继续的步骤仍应 fail-fast。
   - required job 不应因变更域跳过而丢失状态,skip 需要有明确 reason。

## P2: 长期维护成本

1. **自动化优先**
   - 能从权威源确定生成的内容才自动生成,例如 SBOM、许可证清单和 LOC 快照。
   - 需要语义判断的内容由 CI 提示漂移,不自动改写,例如 changelog、架构决策、环境 owner 和 release note。

2. **文档单一事实源**
   - 架构、设计、runbook、testing、analysis、archive 分工明确。
   - 长期规范不固化易漂移数量;带日期的报告可以记录当时证据。
   - 当前待办必须指向代码、测试、门禁或外部阻塞,不保留已完成问题的伪待办。

3. **本地可复现**
   - 本地重建基础件、后端 jar、前端 dev server、镜像和 smoke 应有固定脚本。
   - 换机器时 Java、Maven、Node、Docker、PostgreSQL、Kafka、MinIO、Valkey 等版本来源可追踪。

## 可固化的工程流程

以下为待评估的自动化增量。确定性步骤应产出可复验结果，Agent 负责解释异常、判断业务风险和设计验证场景。

| 优先级 | 流程 | 复用来源与验收条件 |
|---|---|---|
| 1 | 项目结构与模块归属 | 递归读取 Maven reactor，结合 Git 跟踪文件和各类资产已有索引，产出稳定目录树和结构差异。独立 reactor 与运行时角色从相应权威源读取，职责说明保留人工维护。移动模块或遗漏子模块时要定位具体路径，构建产物不得进入清单。先以只读报告验证，稳定后在 POM、目录或索引变更时检查漂移。 |
| 1 | 变更预检计划 | 在现有分类器与选测器上补充只读执行计划，输入暂存索引或 base/head，输出命中的路径、受影响模块、生成物、门禁、建议命令和原因。用 Mapper XML、文档、共享 Action、新模块及重命名验证本地与 PR 路由，未知路径沿用保守规则。 |
| 2 | 生成物与双仓契约同步 | 复用现有 SBOM、配置目录、错误码和 OpenAPI 生成器，按权威输入识别受影响输出。CI 对同输入执行差异检查。涉及前端生成类型时记录两仓 SHA 及检查状态。破坏性契约变更由相应负责人审阅。 |
| 2 | 本地重启与验收 | 复用后端构建、启停和健康检查命令，记录前后端 revision、运行包摘要、进程与端口、健康检查和一条业务 smoke 的独立结果。只针对获授权的目标执行启停。 |
| 2 | PR、主干与发布证据 | 从 GitHub 和现有发布清单读取 head SHA、检查状态、合并 SHA、主干运行及制品摘要。自动报告缺失证据与未执行项。合并、删除分支和部署遵守现有授权。 |
| 3 | 业务验收与演练 | 复用 SIM、strict 和恢复验收入口，固定场景、fixture 隔离、可观察断言及报告字段。业务状态语义、容量目标和目标环境放行条件由领域负责人确认。 |

结构盘点以 [项目结构](project-structure.md) 为入口，变更路由以 [变更范围契约](../runbook/change-scope-contract.md) 为准。

### 2026-12-09 实施记录

| 流程 | 状态 | 入口与证据 |
|---|---|---|
| 项目结构与模块归属 | 已实施只读报告与 `--check` | `scripts/ci/report-project-structure.py`；`docs/architecture/project-structure.md`；6 例单测 |
| 变更预检计划 | 已实施只读计划 | `scripts/ci/plan-change-precheck.py`；复用 `detect-change-scope.py`；5 例单测 |
| 生成物与双仓契约同步 | 已实施漂移报告 | `scripts/ci/check-generated-contract-drift.py`；OpenAPI→前端类型、配置、LOC、可读性、schema 五项 |
| 本地重启与验收 | 已实施只读运行态报告；启停仍复用 `restart.sh` | `scripts/local/report-runtime-state.py` |
| PR、主干与发布证据 | 已实施只读收尾报告 | `scripts/ci/report-pr-closure.py --pr <N>` |
| 业务验收与演练 | 已实施固定场景 runner；2026-12-09 执行 3 场景 58 例通过 | `scripts/local/run-business-acceptance.py`；`build/business-acceptance/` 日志 |

边界：运行态、业务验收和远端 PR 证据依赖环境；本地未执行的项目在待办中保留。流程说明见[工程流程 Harness](../runbook/engineering-flow-harness.md)。

### 对标实践的采纳条件与落地顺序

以下为评估结论。先补现有链路的缺口，再根据证据决定是否扩大。

| 建议 | 必要性与现状 | 实施范围与关闭条件 |
|---|---|---|
| 统一 CI 路由与预检计划 | **优先做。** PR 与本地已共用范围分类器，预检报告仍单独维护钩子选测条件。本轮评审曾发现报告声明了不存在的推送门禁。 | 先由实际执行器输出门禁 ID、决策和原因，让只读计划消费该输出。用同一索引或 base/head 测试文档、共享 Mapper、共享 Action、新模块、改名和删除，并对账预检和执行结果。首批保持 required contexts 与现有执行范围。 |
| 测试应跑与实跑对账 | **按缺口做。** E2E 分片已校验静态覆盖和实际报告，Java 治理与业务验收也有报告完整性检查。普通测试分片是否遗漏关键用例需要定向验证。 | 先盘点 Worker 及 Console 的关键测试是否已有执行证据。对确有缺口的分片，复用既有报告检查器，用本轮 SHA、分片和预期测试身份对账。缺报告、全跳过、错模块或旧报告必须失败。已覆盖分片沿用原检查。 |
| Java 架构与可读性防腐化 | **持续维护，按反例新增。** 已有架构规则、依赖检查和基线扩张审批。机械可判的不变量适合阻断，表达质量需要结合职责和调用链。 | 沿 Controller、Worker、SDK、Mapper 四个边界检查现行守卫。只有发现规则未拦住的真实反例才补一条规则，同步验证违规、合法例外及增量范围。薄壳转发、过度防御和重复判断列为人工复核候选。 |
| 多租户及恢复 E2E | **发布前必做。** Harness 已有失租、重复回报和跨租拒绝场景。本地结果支持回归，目标环境的接入身份、路由、真实依赖及业务副作用仍需独立签收。 | 沿用 G03、G07 和租户路由验收，优先用同一候选覆盖双租户正常路径及越权拒绝、失租重领后旧回报拒绝、业务日关闭及补跑。按请求、实例、租户和批日对账状态、数据、文件或回执。定向回归走 PR，目标拓扑验证走已有验收阶段。 |
| 可选 CI 的集中配置 | **暂缓扩展。** 四个独立工作流已有仓库变量。开关增加或出现开关与 Ruleset 漂移时再引入集中登记。 | 集中登记工作流 ID、负责人、默认状态、可停用条件和影响，验证配置只能停用已登记的可选项。检查结果显示跳过原因，恢复后能运行原步骤。 |

相关入口见[变更范围契约](../runbook/change-scope-contract.md)、[CI 检查索引](../../scripts/ci/README.md)和[联合上线验收](../runbook/go-live-readiness.md)。

### 2026-12-09 对标实践落地记录

| 建议 | 状态 | 入口与证据 |
|---|---|---|
| 统一 CI 路由与预检计划 | 已落地 | `pre-commit-checks.sh` / `pre-push-sdk-checks.sh` 新增决策模式，输出真实门禁 ID、`planned`/`skipped` 和原因；`plan-change-precheck.py` 直接消费，不再自建钩子条件。`test_change_precheck_plan.py` 覆盖文档、共享 Mapper、共享 Action、新模块、改名和删除 |
| 测试应跑与实跑对账 | 已落地关键分片 | `check-shard-test-execution.py` + `shard-critical-tests.json` 接入 PR 必需聚合 job `unit-it-a` / `unit-it-b1` / `unit-it-b2`；缺报告、全跳过、零用例、错模块、失败或旧报告均失败。豁免清单登记 fuzz 标签与实库门控类。`--all-classes` 在 batch-common 实测 140 类、780 例；本机 OpenTelemetry 依赖未解析导致 2 类失败，属环境问题 |
| Java 架构与可读性防腐化 | 已落地守卫登记校验 | `check-guard-boundaries.py` 核对 Controller、Worker、Mapper、SDK 四边界守卫仍存在且仍在治理执行范围；未发现需要新增的业务规则反例，薄壳转发、过度防御和重复判断继续按人工复核候选处理 |
| 多租户及恢复 E2E | 已落地本地场景，目标环境待签收 | `run-business-acceptance.py` 新增 `dual-tenant-routing`、`lease-reclaim-old-report-rejected`、`batch-day-close-catch-up`；复用既有集成测试并逐类校验 Surefire 报告。目标拓扑的身份、路由与真实副作用仍未验证 |
| 可选 CI 的集中配置 | 暂缓 | 维持四个仓库变量；开关增加或与 Ruleset 漂移时再登记 |

边界：本轮未运行完整 PR/Full CI，也未在目标环境执行多租户与恢复验收；分片对账的首次真实制品结果以 CI 为准。

## 近期执行顺序

| 优先级 | 动作 | 证据 |
|---|---|---|
| P0 | 把数据库治理巡检接入 nightly 或本地 full gate 的报告路径 | schema governance 输出 + 失败 / warn 规则 |
| P0 | 固化前后端上线准入矩阵 | 后端 go-live runbook + 前端 go-live readiness |
| P1 | 梳理 SLO / SLI 与告警阈值映射 | [`../runbook/slo-sli-catalog.md`](../runbook/slo-sli-catalog.md) + Prometheus/Grafana 引用 |
| P1 | 将真实全链路 smoke 输出机器可读结果 | JSON/JUnit 报告 + 失败定位 |
| P2 | 定期清理历史文档和已关闭待办 | docs 结构门禁 + changelog |

## PR 变更影响清单

每个后端 PR 至少判断一次:

- 是否改 Console API、内部 API、OpenAPI、错误码或响应字段。
- 是否改数据库 migration、初始化卷、测试种子、索引、分区、归档或清理脚本。
- 是否改四角色权限、租户隔离、RLS、对象存储桶或密钥注入。
- 是否改批处理状态机、重试、取消、补偿、重放、审批或幂等语义。
- 是否改运行脚本、Docker/Helm/Compose、环境变量、CI 门禁或发布路径。
- 是否需要配对前端生成类型、页面文案、mock、fixture、E2E 或用户文档同步。

## 不做边界

- 不为了“平台化”拆数据库或拆微服务;没有容量、组织和故障隔离证据前,优先保持单体控制面边界清晰。
- 不把业务调度职责推给前端或脚本。
- 不把本地测试库状态直接当成生产 schema 结论。
- 不把历史压测、历史验收或 SKIPPED CI 当作当前通过。
