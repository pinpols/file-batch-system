# 开发环境 Console 演示数据方案

> 2026-12-04 基础能力已实施并在本机实跑，逐页完整场景继续补齐。核对基线为后端 `7b5690078`、前端 `04a34fe1d`。目标是本机开发环境能够重复生成、保留、切换和清理演示数据。联合候选发布验收仍使用[全场景验收清单](full-scenario-acceptance-plan-2026-12-04.md)。

## 当前可看范围

本机 Console 与七个后端服务的健康端点返回 200，Vite 通过本机代理接通 Console。以 Chromium 读取现有 ta 数据，控制面板、作业定义、工作流定义、文件列表、作业运行和工作流运行可打开。五个列表均实际渲染数据，从工作流运行列表打开运行 `672677` 的详情。同一行的 Trace 链接发起 ta 租户的 trace-snapshot 查询，响应包含同一个运行 ID。该检查覆盖应用内的追踪查询，采集端及全部路由、页签、角色和写操作尚未复核。

PostgreSQL 只读盘点的作业定义、工作流定义、作业实例、工作流运行和文件数，ta 分别为 13、23、6036、6025、6034，tb 为 12、16、34、25、34，tc 为 12、18、0、8、0。计数是当时本机表中的数量，页面还受状态、时间及权限筛选影响。检查使用已有记录，未导入或删除数据。

## 数据来源

| 页面场景 | 生成方式 | 验收证据 |
| --- | --- | --- |
| 租户、角色、日历、队列、渠道、模板、作业定义和工作流定义 | 用已有 Console 管理接口和配置包的上传、预检、应用接口准备。保留一个浏览器手动导入的示范，批量初始化复用同一服务契约。 | 由页面/API 分别回读同一租户、业务键、版本和引用，检查角色可见性。 |
| 文件、作业运行、Workflow DAG、任务进度、结果版本、重试、补跑、审批、审计和 Trace | 复用覆盖 harness 的有效输入，经真实上传、触发、调度、Worker、审批及故障恢复流程产生。准备一条可随时重跑的短链供查看实时进度。 | 从入口取得请求身份，沿 WorkflowRun、JobInstance、Task、文件与业务结果核对。界面提供 Trace 时，检查同一 ID 的跳转、审计以及采集端可查询性。 |
| 业务源表与隔离依赖 | 仅为输入准备确定性 SQL、文件、模拟对端回执和时间条件。依赖被启用时，通过实际接口生成该页面观测记录。 | 固定业务键、行数、文件校验和及返回结果。成功、拒绝和失败样本都走真实状态迁移。 |
| 平台级、操作型及详情页 | 平台管理员查看 Worker、队列与真实环境状态，按需用本地通知接收器触发事件。导入、触发、编辑等操作页准备可执行的合法输入和前置对象。详情和隐藏路由用真实对象 ID 进入。 | 平台数据按真实依赖核对。操作页完成一次有效交互，详情能回看关联对象。列表页保留有数据和有意义的空态。 |

[覆盖包实施与 harness](tenant-coverage-packages-2026-11-03.md#harness-固化)可提供作业、工作流及真实执行素材。现有包绑定 ta/tb/tc。派生到开发演示租户时由生成入口重写租户与相关跨表引用，使用预检和读回校对。沿用现有工作簿、脚本和接口，确认缺口后再增加场景数据。

## 固化与清理

- 当前入口提供 `prepare`、`run`、`verify` 和 `clean`，复用现有脚本能力。演示数据使用自有的开发租户和独立身份。平台级演示对象同时登记精确 ID，无法明确归属的共享对象采用现有只读样本。
- `prepare` 按场景版本准备配置和有限的历史记录。保存清单版本、租户、业务键、对象 ID、文件路径和回执。重复执行以已有对象读回为准，批次更换走显式操作。查看时直接切入演示租户，离开时切回日常租户，需要释放数据时再执行清理。
- `verify` 以当前授权路由及导航、独立入口和关键页签为分母，维护页面、角色、示例键、操作和回读证据。每个启用页面至少有一项合法数据、可完成的操作或可查的真实状态。检查列表、详情、导航、筛选、授权、失败提示和持久化结果，记录无法启用的依赖及原因。
- `clean` 先展示精确命中范围，然后停用演示调度、等待演示任务到终态，按清单 ID 清理数据库、业务样本、本地对端和对象存储。复用现有精确租户清理能力前核对其实际覆盖表，额外产物按独立路径处理，最后对账残留。现有 ta/tb/tc 由系统保护，演示方案使用独立归属，不采用宽前缀清理。
- 当前覆盖 harness 包装器默认在每个子命令前后执行清理，包含 `preflight`。保留已生成运行供查看时应显式设置 `--cleanup never`。现有清理仅覆盖其固定三租户和部分样本范围，单独按批次清理的入口仍待实现。

## 已实施与验证

- [本机 Console 演示 Skill](../../.agents/skills/local-console-demo/SKILL.md)提供自然语言入口，[脚本索引](../../scripts/local/README.md#开发环境-console-演示)提供可重复执行的命令。基础示例面向专属 `dev-console-demo` 租户，自动挂载一份可导入工作簿，包含手动 DAG、只读 SQL 作业、日历、窗口和队列。
- 通过真实 Console API 完成上传、预检、应用、触发。在本机 Worker 完成运行 `703310`，从请求 ID 回读到终态和对应 Trace，并找到 Atomic 作业。此租户保留供查看。
- 临时专属租户 `dev-console-demo-cleancheck` 用相同流程验证清理。先看范围，再在终态下执行，包含平台精确租户 API 及补充配置和 Atomic 产物清理。保留历史审计与用量。原编码重建曾命中已删除数据资产的运行时缓存，孤立临时试验出现回报 500。每轮采用独立作业编码后，以相同临时租户重建并完成运行 703313，随后清理。

- 本机 Chromium 巡检当前管理员 53 个入口，并核验详情和 Trace 两个动作。4 个列表核对到指定演示样本，另 12 个入口观察到列表行，37 个入口仍需逐页明确样本或动作。记录在 `build/console-demo/dev-console-demo/pages.json`。文件、审批、其他 Worker 和外部投递的自动准备尚未覆盖。
- 同日通过 `python3 scripts/local/console-demo.py expand --allow-local-bypass` 在 `dev-console-demo` 补齐扩展链路真实样本（回执 `build/console-demo/dev-console-demo/samples.json`，复检报告 `build/console-demo/dev-console-demo/pages-expanded-2026-12-04.json`）：
  - **文件处理**：新增本地渠道 `demo-local-82`、导出模板 `DEMO_EXPORT_TPL_82` 与 Export 作业 `DEMO_EXPORT_82`，完成运行 `703315`（`SUCCESS`，Trace `f0240a4bb7944d85915df76239337e9d`），生成真实 CSV 文件 `15587`（下载校验含 `id,customer_no` / `1,DEMO-001`）与文件流水线 `15073`（流水线总计 2 条）。
  - **审批**：基于基础运行提交真实自助重跑审批 `apr-20261204T112547Z-6b49c552366043f5`（`/approvals` 可查，`ops/summary` 显示 `pendingApprovals=1`）。
  - **告警与本机通知**：新增失败作业 `DEMO_FAIL_82`（`SELECT 1 / 0`），完成失败运行 `703316`（`FAILED`，Trace `931c47f77d90406b8343700a695f80b5`），触发告警 `3878`（开放告警共 2 条，`ops/summary` 显示 `openAlerts=2`、`failedJobs=2`）；新增本机通知渠道 `demo-notify-82` 与订阅规则 `演示失败作业通知`，试发通知落库投递日志 `id=1`（`TEST`，因本机 SSRF 防护拦截 `127.0.0.1` 私有地址记为 `FAILED`，无外发流量）。
  - **复检结果**：Chromium 53 个菜单入口全量 0 API 报错，表格类实测有数据入口增至 22 个（含文件列表、文件模板、文件渠道、文件流水线、审批、通知）；非表格卡片页（如 `/observability/alerts`、`/ops/summary`、`/workers/management`）已通过对应 API 核实非空。
  - **扩展清理闭环验证**：`cleanup-console-demo.sql` 与 `console-demo.py clean` 已支持按 `samples.json` 登记的精确 `fileIds` 与 MinIO 导出路径清理（未登记文件仍拒绝清理）。在临时租户 `dev-console-demo-cleancheck` 上跑通 `prepare → run → expand → clean → clean --apply`：修复了 `pipeline_instance_file_id_fkey` 删除顺序与 `batch-minio` 容器 `mc --config-dir /tmp/mc` 权限问题；清理后业务配置、作业/工作流/流水线、文件、审批、告警、通知与 MinIO 导出对象全部归零，仅保留设计范围内的历史审计（`console_operation_audit`）、用量（`console_usage_daily*`）及配置缓存失效 outbox；原 `dev-console-demo` 完整保留。

## 完成条件

在开发环境执行一次准备、逐页核对、重复准备、切换租户、预览清理和实际清理。复跑不出现重复业务对象，清理后演示记录及实际产物归零，日常租户的对照对象保持可查。页面覆盖表、追踪记录、清理日志和前后计数留为本轮证据。

### 2026-12-17 契约对齐与全生命周期复验

- 修复 `scripts/local/console-demo.py` 在 `#1537` API 字段收口后的 3 处兼容问题：① 响应字段由旧 snake_case 对齐为 camelCase（`routeCode`/`tenantId`/`fileName`/`storageBucket`/`storagePath`/`channelCode`/`ruleName`/`eventType`/`deliveryStatus`）；② 移除对 `file-templates` 创建后冗余 `PUT`（避免幂等冲突 HTTP 409）；③ 新增 `--password-stdin` 非交互认证参数，并对本机严格 HTTPS/SSRF 拦截回环通知渠道的场景做受控降级登记（不中断失败作业、告警与审批样本生成）。
- 在临时租户 `dev-console-demo-verif` 实跑完整闭环 `prepare → run → expand → prepare（幂等复跑）→ verify → clean（预览）→ clean --apply`：基础 Atomic 运行 `runId=2`（`SUCCESS`）、CSV 导出运行 `runId=3`（`SUCCESS`，文件 `id=7` 校验含 `DEMO-001` 且回读流水线 `id=3`）、失败运行 `runId=4`（`FAILED`，告警 `id=1`）、自助重跑审批与配额/路由/标签/API Key/系统参数全部落库并回读；幂等复跑无重复对象；`clean --apply` 精确归零全部演示记录与 MinIO 导出对象，日常租户 `ta`/`tb`/`tc` 保持不变。
