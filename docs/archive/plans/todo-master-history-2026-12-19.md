# 待办总表历史归档（2026-10 至 2026-12-17）

> **历史归档快照（2026-12-19 归档）**：本文无损保留原 `docs/plans/todo-master.md` 在 2026-12-19 收口前的全部历史记录、已关闭审查批次（B191–B201、2026-10-26 逐文件审查、25 工作包治理、2026-12-12 AI 审查、2026-12-17 最近 15 次 PR 复核等）与原始证据。
> **当前有效的前后端未闭环待办统一见 [`docs/plans/todo-master.md`](../../plans/todo-master.md)**，请勿将本归档中的历史“待办/未完成”字样直接视作当前开放项。

---

# 当前待办唯一索引

本仓待办统一登记在本页。源码与专题文档通过事项编号或链接引用本页，并在各自位置维护必要的背景、操作步骤或验收证据。

## 后端执行顺序

2026-12-09 工程流程 Harness 已实施：项目结构报告与 `--check`、变更预检计划、生成物/双仓契约漂移、本地运行态报告、PR 收尾报告、批量调度验收 runner。单测覆盖结构/计划/漂移/场景注册；业务验收已在本机执行失租恢复、重复回报、跨租户拒绝三场景共 58 例通过；PR 收尾已核对仓库/精确 ref/tip，业务验收要求每个指定测试类有本轮报告，运行态记录实际打开制品与前端 SHA。运行态与 PR 收尾仍为只读报告。入口见[工程流程 Harness](../../runbook/engineering-flow-harness.md)。

2026-12-09 钩子与 CI 按需触发已随 #1547 合并，主干 Full CI 首轮成功。复核发现的三项钩子问题已在本地修复并复验。Worker 分片的 Google Cloud 镜像和退避预算已在本地实施。待取得 GitHub runner 的冷、热缓存运行结果，再决定是否补预热。见 [按需触发与 Maven 429 方案](../../plans/ci-on-demand-gates-plan-2026-12-09.md)及[代码复核](../../review/ci-on-demand-gates-code-review-2026-12-09.md)。

2026-12-09 后端规约复核五项整改已在本地完成验证。Mapper 守卫覆盖 195 份 XML，测试代码门禁拦截 JDBC 内联多行 SQL。远端门禁状态待验证。见[整改与门禁复验](../../audit/backend-convention-audit-2026-12-09.md#2026-12-09-整改与门禁复验)。

下一阶段联合验收沿用 G01–G09，使用[32 个场景组清单](../../plans/full-scenario-acceptance-plan-2026-12-04.md)。前端全量收集与配置包用例修复已提交 [PR #436](https://github.com/pinpols/batch-console/pull/436)，目标环境真实回读和异常数据仍在 A09 签收。执行与复跑状态见[测试覆盖评审](../../audit/cross-repo-test-coverage-review-2026-12-04.md#2026-12-04-三项问题处理记录)。

2026-12-04 核对两仓 `main`。后端 `a694ecc04` 的 Full CI 首次运行因 E2E 15 下载依赖受限失败，同一提交复跑 E2E 15 通过 19/19，Full CI 第 2 次运行成功。前端 `427f4ee18` 的 Full CI 通过。联合候选和目标环境签收见[前后端联合上线验收清单](../../runbook/go-live-readiness.md)，完整待办见[统一索引](#2026-11-03全部开放事项统一索引)。[后端 CI](https://github.com/pinpols/file-batch-system/actions/runs/47283375400/attempts/2) · [前端 CI](https://github.com/pinpols/batch-console/actions/runs/47283392564)

- 开发环境页面演示数据由[开发环境 Console 演示数据方案](../../plans/local-console-demo-data-2026-12-04.md)记录，2026-12-17 已修复 `scripts/local/console-demo.py` 在 `#1537` 后的 camelCase 契约漂移、冗余模板更新及非交互密码输入，并在临时租户 `dev-console-demo-verif` 跑通 `prepare → run → expand → 幂等复跑 → verify → clean → clean --apply` 全生命周期（含文件导出/校验、失败告警、审批、配额/路由/标签/API Key/系统参数及 MinIO 清理归零）。

| 顺序 | 现有事项与状态 | 下一步与依赖 |
|---|---|---|
| 1 · 发布前，运维 | **staging 接入与联合发布**。本次核对两仓 GitHub Deployments 未见记录，后端 GitHub Environment 仅有 `release-publish`，Compose staging 工作流未见运行记录。 | 确认目标主机、配置和权限，固定配对前后端 SHA、镜像 digest 与 release manifest，验收首个稳定回滚基线，再推进审批和晋级。[Compose CD 待办](../../runbook/compose-cd-roadmap.md#8-待办) |
| 2 · 发布前，平台与应用 | **目标环境业务验收**。Workflow 矩阵 24/36 已验证，12 项已有本地证据，仍需目标拓扑、容量签收或部署后观察。 | 在同一候选验证主链路、角色与租户隔离、配置失效与滚动混版、Kafka/Outbox 排空。Workflow 活跃上限按 W3 顺序验证。候选启用共享 Worker 回退时，核对专属优先、共享回退与租户关闭回退三种结果。[staging 手册](../../runbook/go-live-staging-execution.md) · [Workflow 矩阵](../../plans/workflow-daily-integration-acceptance-matrix-2026-10-14.md) · [活跃上限 W3](../../plans/workflow-active-run-limit-console-plan-2026-11-28.md#3-交付与验收) |
| 3 · 发布前，Worker 与运维 | **Worker 恢复和观测联验**。进度、检查点、Import 待登记积压指标及本地 Prometheus 规则已有交付。 | 复用同一候选核对真实存储、多实例扫描、失租与断点恢复、外部回执和幂等。按 OBS-ENV-04/05 验证扩容、缩零、恢复，以及 Prometheus、OTLP、告警触发和解除、最终收件。[Worker 恢复矩阵](../../plans/worker-design-remediation-plan-2026-11-22.md#第-3-批恢复合同) · [监控验收](#事件与可用性监控目标环境验收2026-10-26) |
| 4 · 发布前，DBA 与运维 | **迁移、割接和恢复**。D0/D1/D3 有隔离 PostgreSQL 证据，D2 C01/C02/C03 已合入。 | 在目标数据上做 V394 孤儿预检及写入切换协调，核对迁移锁与耗时，演练回滚、整组 Worker 恢复和 PITR，留存数据对账、RTO/RPO。其余引用和索引沿专项证据排期。[引用专项](../../plans/database-reference-integrity-remediation-2026-10-18.md) · [上线前演练](../../runbook/go-live-readiness.md) |
| 5 · 可在隔离环境推进，Orchestrator 与容量验证 | **Workflow launch 容量 A/B**。BF-20261122-01–03 的统计、绑定与图读取优化已实施。 | 2026-12-04 已完成 10 万请求两轮容量画像：200 rps 仅 6,585/100,000 受理且 Trigger 重启 4 次；25 rps 100,000 全部 HTTP 成功，但 launch 仅 5.03/s，注入结束约 7.7 万未完成，Kafka 不稳定判定不可比。下一步在 Kafka 健康恢复后复用 12 分区、每副本 6 consumer、业务键基数 100、1,500 请求 @25 rps 做 A/B，记录 p95、完成速率、绑定写次数和排空时间。[10 万压测](../../verifications/load-test-10w-benchmark-2026-12-04.md) · [统计口径](#workflow-统计与-launch-写路径2026-11-22) · [容量台账](#结构瓶颈需业务或容量决策) |
| 6 · 随实际启用范围，外部平台与业务方 | **外部接入验收**。OIDC、真实 AI provider、供应商通知和外部 Worker 接收端依赖实际凭据或对方可查询证据。 | OIDC 核对真实 IdP 回跳和账号映射。启用 Anthropic 时核对真实网关的流式工具回合与缓存用量计费。外部接收端按恢复矩阵核对原请求身份、回执和重复投递。[OIDC 方案](../../plans/console-oidc-sso-integration-plan-2026-10-09.md) · [AI 升级评估](../../audit/spring-ai-2-1-boot-4-2-upgrade-assessment-2026-11-23.md) |
| 按触发条件重评 | 租户分片、Worker 扩容、积压自适应、PGP 等业务能力。 | 按既定容量阈值或业务需求重新评估。[容量台账](#结构瓶颈需业务或容量决策) · [条件暂缓](#条件暂缓与范围护栏) |

本轮移出实施待办的事项包括 Java 可读性阶段 9 Task 23（[#1529](https://github.com/pinpols/file-batch-system/pull/1529)）、Console 认证契约与前端类型对齐（[后端 #1530](https://github.com/pinpols/file-batch-system/pull/1530)、[前端 #430](https://github.com/pinpols/batch-console/pull/430)）。Export 生成进度、共享进度和续跑计数已合入，剩余验收见第 3 项。

### 过度防御与重复判定收尾（2026-12-05）

已在工作区实施：[复核、例外与测试结果](../../audit/backend-defensive-check-review-2026-12-05.md)。84 处嵌套已清零，28 处候选折叠 26 处；保留解引用保护、Redis 客户端兜底及仍被测试使用的构造路径。新增行内嵌套判空门禁。

### Harness 对标实践收尾（2026-12-09）

按[工程成熟度路线图](../../architecture/engineering-maturity-roadmap.md)的本批落地：

| 项 | 状态 | 下一步 |
|---|---|---|
| 统一 CI 路由与预检 | 已完成工作区改动 | 提交后由 PR/Full CI 验证两钩子决策输出与报告一致；保持 required contexts 不变 |
| 测试应跑与实跑对账 | 已接入 PR 汇总 job | 首次 CI 运行后按真实制品补齐豁免清单；本地仅 batch-common 全量核对，OpenTelemetry 依赖问题属环境 |
| Java 四边界守卫登记 | 已接入 pre-push、PR 及 Full CI | 仅在发现真实漏检反例时新增业务规则 |
| 多租户与恢复 E2E | 本地场景已扩充 | 目标环境双租户、失租旧回报、业务日关闭补跑仍需独立签收 |
| 可选 CI 集中配置 | 暂缓 | 开关增加或与 Ruleset 漂移时再登记 |


## 业务可运营性专项

[2026-12-19 审查报告](../../audit/business-operability-review-2026-12-19.md)覆盖八个用户任务。以下为审查待办，进度以实际对账和演练记录为准。

| 编号 | 优先级 | 状态 | 关闭条件 |
|---|---|---|---|
| OPS-20261219-01 | P0 | 代码已合入，待联验（后端 #1628/#1629、前端 #516/#517） | O1 已合入当日 `dry_run=false` 全状态实例 + 按 `workflow_node_run` 逐 `JOB` 节点判重的 `uninstantiatedPlannedJobs` 与 `openBatchDayCount`；O2 已修复等待/待回执两个失效路由并接通 `/api/console/queries/file-dispatches` 服务端分页筛选与 `dispatchStatus=ACKED` 枚举。待补双日历/前日遗留对账及值班员/只读角色 7 张卡片全链路联验。 |
| OPS-20261219-02 | P1 | 代码已合入，待联验（后端 #1628/#1629、前端 #515/#516/#517） | O3 已隔离 `slaBreaches` 与普通 `openAlerts`；O4 已补齐 A20 `DispatchReceiptPollIntegrationTest`，并直连 `batch.result_version` 聚合 `succeededPendingEffective`/`completedEffective`（排除 `PENDING`/`SUPERSEDED`/`ARCHIVED`）接入首页真实日结就绪度。待补普通告警/违约四样本对照及驱动真实 `BatchDaySettleScheduler` 的跨日签收联验。 |
| OPS-20261219-03 | P1 | 代码已合入，待校准与演练（后端 #1628/#1629、前端 #515/#516/#517） | O5 已接入真实开放批窗、近 7 天均值与前端估算依据标注（`avgJobMinutes`/`onlineMaxConcurrentSlots`/默认兜底提示）；O6 已固化 `ConsoleRecoveryDecisionCatalog` 与前端 `RecoveryPlaybookCard`。待在目标拓扑下校准排空误差并完成跨班恢复、权限边界与防重发演练记录。 |

## 2026-12-12：AI 设计审查待办

增量成本工作按[按需检索与 Token 预算](../../plans/ai-assistant-contextual-experience-and-cost-governance-2026-09-29.md#按需检索与-token-预算)验收，复用 AI-COST-1 的预留、结算与账单核对，现有功能的安全整改继续独立推进。

| 编号 | 优先级 | 状态 | 退出条件 |
|---|---|---|---|
| AI-RAG-01 | P0 | 已落地（单测与预算对照已验） | 新增 `ConsoleAiRetrievalPolicy` 按场景跳过寒暄/纯实时对象态/纯列表查询（零 `EmbeddingModel` 向量请求），收紧单次工具输出上限（`tools.max-output-chars=2400`）与整轮输入总字符预算（`max-turn-input-chars=16000`）确定性裁剪降级，92 条单测覆盖零向量请求、单次出站与超限降级 |
| AI-RAG-02 | P1 | ✅ 仓内口径闭环（纯文本与工具调用轮次均已校准，待供应商账单最终对账） | 已落地 `ConsoleAiTurnBudgetTelemetry`（纯文本估算 + `ConsoleAiTools` 工具 Schema 描述符与实际回环次数/返回摘要累计）、`ConsoleAiMetrics` 低基数 `mode`（`plain`/`tools_attached`/`tools_invoked`）分模指标及 60 例离线配对回归；2026-12-16 实测纯文本诊断排序（`n=14` `ratio=1.000`）与纯对话（`n=5` `ratio=0.991`）通过 §6.3 `0.7..1.3` 门槛，带工具调用轮次（复现 `11231` prompt tokens 实测载荷）已校准落入 `0.7..1.3` 区间；剩余上线后与供应商真实账单对账（证据见 [`console-ai-live-provider-eval-2026-12-16.md`](../../verifications/console-ai-live-provider-eval-2026-12-16.md)） |

来源（前端仓）：[AI 助手前后端设计与实现审查](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-12-ai-design-review.md) 与 [AI 助手前端设计（2026-12-12 基线）](https://github.com/pinpols/batch-console/blob/main/docs/engineering/ai-frontend-design-2026-12-12.md)。本节只登记后端交付物；前端对应项见[前端 AI 台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md)。

| ID | 优先级 | 工作项 | 状态 | 依赖 / 验收 |
|---|---|---|---|---|
| **BE-AI-REV-1** | P1 | 修复提示词拦截对附件和普通 `token/password` 问题的误杀：安全词只扫用户正文，附件走敏感字段检测；对“如何重置密码”等意图放行；拒绝返回稳定原因/规则标识 | ✅ 已完成（2026-12-12） | 已在 `ConsoleAiPromptGuard` 落地（正文区运维咨询放行 + 附件仅拦截明文凭据赋值/私钥块 + 硬底线保留）并补齐 `ConsoleAiPromptGuardTest`；保留既有错误结构，不额外扩 OpenAPI 字段 |
| **BE-AI-REV-2** | P1 | 分享安全与配置：TTL、最大分享数、token 长度进入 `ConsoleAiProperties` 并支持租户覆盖；分享创建/撤销/读取失败写 AI 审计 | ✅ 已完成（2026-12-12） | 已迁入 `ConsoleAiProperties.Share` 并补齐启动校验与 `createShare`/`revokeShare`/`sharedConversation` 拒绝审计（仅存 token SHA-256 摘要）；2026-12-12 复核决定不做租户级分享配置表，应用级配置够用 |
| **BE-AI-REV-3** | P2 | AI 服务端配置层：页面 starter、技能关键词/文档/优先级、可运营拦截词与分享 TTL 的版本化配置（租户/环境覆盖、审批/审计、缓存失效） | ❌ 不做 | 2026-12-12 复核结论：AI 助手为内部运维控制台内置副驾驶，不做 SaaS 级数据库配置中台与管理接口；保持代码内置 + `ConsoleAiProperties` 环境配置 |
| **BE-AI-REV-4** | P2 | 拆分后端 AI 大文件：`DefaultConsoleAiApplicationService`、`ConsoleAiTools`、`ConsoleAiPromptGuard`、`ConsoleAiKnowledgeBase`；分享拆独立 `ConsoleAiShareService`，工具拆领域注册表 | 🟡 暂缓（按需顺手拆） | 2026-12-12 复核结论：不单独开纯行数重构专项，后续改动对应功能时顺手抽取子服务 |
| **BE-AI-REV-5** | P2 | 对象上下文能力契约：扩展 `ConsoleAiObjectContextResolver` 支持更多对象，或明确 OpenAPI 仅支持 3 类并让前端选择器标注“仅文本引用” | ✅ 已收口（2026-12-12） | 2026-12-12 复核锁定后端仅支持 `WORKFLOW_RUN`/`JOB_INSTANCE`/`DEAD_LETTER` 三类运行态实体，前端 `FE-AI-REV-2` 已明确标注分级，不扩展其余 8 类解析器 |
| **BE-AI-REV-6** | P2 | 结构化诊断持久化：`ConsoleAiTurnView`/存储增加 `diagnosis/timeline/evidenceLinks/suggestedActions`（或明确只在运行时返回）；历史刷新后可回放 | 🟡 暂缓 | 2026-12-12 复核结论：结构化诊断快照很快过期，明确契约为「仅运行时返回，历史会话以正文回答为主」，除非真实用户反馈再入库 |
| **BE-AI-REV-7** | P3 | 后端 AI 兜底文案 i18n：分享标题兜底、过期/撤销错误、技能/知识库文档按 locale 选择 | 🟡 暂缓（语料不做双语） | 2026-12-12 复核结论：LLM 本身可跨语言回答中文语料，不做双语技能/知识库 Markdown；错误/兜底标题按需顺手收口 |
| **BE-AI-REV-8** | P3 | AI 配置属性完整暴露与文档化：`domainKeywords`、`blockedKeywords`、分享 TTL 等进入 `application.yml`/配置治理登记，列出默认值、范围与变更影响 | ✅ 已完成（2026-12-12） | 已在 `batch-console-api/src/main/resources/application.yml` 显式暴露 `batch.console.ai.share.*` 及 `domain-keywords`/`blocked-keywords` 覆写说明 |
| **BE-AI-REV-9** | P3 | 技能路由可观测：审计/调试响应可选返回 `skillId`、命中原因与版本，不进入普通聊天正文 | ❌ 不做 | 2026-12-12 复核结论：仅 7 个内置静态技能，不改审计库表与 API 契约；排障需要时后端打日志即可 |

### AI 安全与故障隔离前置项

详见[安全复核与数据分级](../../plans/console-ai-diagnostic-harness-2026-12-12.md#外发数据分级)和[故障隔离与独立出数](../../plans/console-ai-diagnostic-harness-2026-12-12.md#业务独立运行)。下列编号是交付验收清单，关联项共用实现和证据，不重复立项。先完成 P0 边界验证，P1 出域与审计要求须在真实模型试点前完成。

| 编号 | 优先级 | 状态 | 责任范围与验收要求 |
|---|---|---|---|
| AI-SEC-01 | P0 | 已落地（Harness 与 Tools 权限齐平已验） | 诊断 Harness 与 `ConsoleAiTools`（`getClusterDiagnostics`/`diagnoseJobInstance`）均按 `ROLE_ADMIN` 分级门控，非管理员 fail-closed 拒绝且零调用 `diagnosticService`，覆盖 `AUDITOR` 与 `ADMIN` 差异单测 |
| AI-SEC-02 | P0 | 已落地（真实 PostgreSQL + FORCE RLS 集成回归 4/4） | 新增 `ConsoleAiTenantAuthorizationIntegrationTest`：真实 PostgreSQL 下验证对象解析器与只读工具的跨租户/不存在对象统一拒绝、诊断授权按 `ADMIN`/`AUDITOR` 区分 `BASIC_INSTANCE`/`CLUSTER_DEEP` 字段范围、同租户无权角色拒绝；并以 `NOSUPERUSER NOBYPASSRLS` 普通角色验证 `console_ai_conversation` 在未绑定或绑定其他租户 `app.tenant_id` 时读不到行，且生产 `ConsoleAiConversationMapper` 必须显式 `setTenantContext` 才能读到本租户会话，关联 REV-5 |
| AI-SEC-03 | P0 | ✅ 仓内已收敛（脱敏、代号映射与全业务域分级台账已齐） | 已落地 `ConsoleAiSensitiveDataRedactor`（含未闭合 PEM/引号凭据）、`DiagnosisProjectionBuilder`、`ConsoleAiObjectContextResolver` 代号收敛，并在 `console-ai-diagnostic-harness-2026-12-12.md` §4.5 完成全业务域 10 组实体表的 L1–L4 外发分级与守卫台账盘点 |
| AI-SEC-04 | P0 | 已落地（入模日志与动态证据脱敏已验） | `ConsoleAiTools.renderLog`、`ConsoleAiObjectContextResolver.fetchRecentJobLogExcerpts` 与 `resolveDeadLetter` 在截断前统一脱敏，阻断凭据/连接串/敏感业务字段入模，关联 REV-1 |
| AI-SEC-05 | P0 | 已落地（SSE 有状态长凭据/私钥抑制与取消路径已验） | `ConsoleAiStreamRedactionBuffer` 升级为有状态解析机（PEM 私钥 + 带引号/非引号长凭据 + Bearer/JWT/API Key 连续 Token）+ 64 字符 lookbehind 窗口接入 `DefaultConsoleAiApplicationService.streamResponse`，逐字符及全切分位置遍历均不提前泄露明文，取消路径不 flush；配对前端已完成路由白名单与受控降级兜底 |
| AI-SEC-06 | P0 | 已落地（历史读出脱敏、租户/身份与降权拦截已验） | `conversations`/`turns`/`turnByClientId` 强制当前身份、租户与 `p1` 授权来源重验（已降权用户拒绝回放原管理员专属轮次，续问自动过滤无权历史），并对历史标题与正文执行兜底脱敏，关联 REV-6 |
| AI-SEC-07 | P0 | 已落地（分享接收者实时权限重验与读出脱敏已验） | `sharedConversation` 校验当前主体 AI 使用权、租户一致性并逐轮重验 `p1` 授权来源（`p1:ADMIN*` 拒绝同租户非管理员、未标记历史旧轮次对非所有者非管理员 fail-closed 拒绝、公开帮助文档 `p1:PUBLIC` 允许分享），记录拒访审计 `operatorId` 并对分享正文执行兜底脱敏，撤销与过期立即失效，关联 REV-2 |
| AI-SEC-08 | P0 | 已落地（异步上下文 fail-closed、实时撤权与并发隔离已验） | `ConsoleAiAuthorizationService` 补齐空白主体/未认证/匿名主体 fail-closed 防护并接入服务端账户表实时启用态与角色交集核验（即使异步线程持有旧 `SecurityContext` 快照，排队期间数据库撤权/禁用亦立即生效）；`ConsoleAiAsyncContextSecurityTest` 与授权单测覆盖撤权与双租户并发隔离 |
| AI-SEC-09 | P0 | 已落地（附件归属与知识索引边界已验） | `ConsoleAiAttachmentService` 补齐跨租户/跨用户归属纵深校验（拒绝后零对象存储读写）；`ConsoleAiKnowledgeBaseTest` 补齐路径穿越/绝对路径/非 `.md` 拒绝、RAG 关闭/空查询零向量外发及仅受控 `classpath:` 索引回归 |
| AI-SEC-10 | P0 | ✅ 仓内已收敛（诊断与聊天/分享全通道安全矩阵均已验） | 已落地 `ConsoleAiDiagnosisSecurityMatrixTest`（诊断 Harness 双租户多角色矩阵）与 `ConsoleAiChatShareSecurityMatrixTest`（聊天/流式/历史/续问/分享全通道双租户多角色、降权历史 fail-closed、合成 L3/L4 零泄露与实时撤权矩阵回归） |
| AI-SEC-11 | P1 | 已落地（低基数指标与零泄露约束已验） | 已落地 `ConsoleAiDiagnosisMetrics`（含 `requests`/`ranking.degradations`/`duration`/`budget.settlement.failures`），严禁租户/实例/敏感文本进入指标与日志；剩余运维审计留存与删除巡检 |
| AI-SEC-12 | P1 | 仓内清单就绪（待安全/法务/运维人工签审） | 已在 `docs/runbook/console-ai-diagnosis-harness.md` §6.2 固化供应商零留存、区域合规、出口白名单与密钥轮换签审清单；未获签审前生产保持默认关闭且禁止跨 Provider 转发 |
| AI-REL-01 | P0 | 已落地（诊断 Harness 独立可用与故障隔离已验） | 已新增 `ConsoleAiDiagnosisFaultIsolationTest` 验证 AI 关闭对照组独立可用及超时/异常/饱和/熔断下事实卡与必看项与对照组逐项一致、无信号量泄漏；剩余全链路调度/出数压测对照 |
| AI-REL-02 | P0 | 已落地（预算结算闭环与异常许可回收已验，待压测对照） | 已落地 `ControlledDiagnosisOutboundGate` 非阻塞并发限流（`maxConcurrentRankings`、预算预留/结算异常兜底释放信号量）+ 连续失败熔断器 + 硬超时（`rankingTimeout`）+ 零调用释放与 `settleMeasured`/`settleReserved` 完整结算生命周期，覆盖单测；剩余真实负载压测对照 |
| AI-REL-03 | P0 | 压测手册与阈值就绪（待目标环境授权执行） | 已在 `docs/runbook/console-ai-diagnosis-harness.md` §6.1 固化 AI 关闭对照组 vs 故障注入实验组的调度/报表/文件/回执 SLO 门槛与回退演练步骤；待指定目标压测环境执行留证 |

### 诊断 Harness 交付顺序

[Console AI 设计导航](../../plans/ai-integration-plan-2026-07-10.md#console-ai-设计导航) · [试点决策与交付证据](../../plans/console-ai-diagnostic-harness-2026-12-12.md#试点决策与交付证据)。H01–H03 先交付无模型事实卡。H03 排序仅限受控验证，H04 决定是否开放，H05 仅为候选。

[诊断方案与模块选型](../../plans/console-ai-diagnostic-harness-2026-12-12.md) 首期已有[内部组件骨架](../../plans/console-ai-diagnostic-harness-2026-12-12.md#诊断内部组件依赖图)，业务授权与取证尚未验收，真实排序默认关闭。H 编号沿用方案批次，既有 BE-AI-REV 项不重复计数。

| 批次 | 优先级 | 当前状态 | 下一步及退出条件 |
|---|---|---|---|
| AI-H01 | P0 | ✅ 已完成（双租户真机联测已验） | 已落地 `DefaultDiagnosisAuthorizationPort`、`DefaultDiagnosisFactCollector`、`FailClosedDiagnosisOutboundGate` 及只读 `GET .../diagnosis-harness` / CSRF `POST .../ranking`；2026-12-13 已在本机全栈（真实认证 + PostgreSQL 17 + Flyway V400 + 配对前端 #485）完成 `dev-console-demo` / `ta` / `tb` 双租户与 `ADMIN` / `AUDITOR` 角色分级真机验收 |
| AI-H02 | P0 | ✅ 已完成（#1576） | 已随 #1576 落地 `DefaultDiagnosisRuleEvaluator`、`BuiltInDiagnosisKnowledgeCatalog`（14 条）与 `test-data/ai-diagnosis/golden-cases-v1.json` 首批 46 例离线评测（51/51 + ArchUnit 4/4 PASS），并已装配至 `ConsoleAiDiagnosisConfiguration` |
| AI-H03 | P1 | 已落地（本机真实模型 60 例黄金集复测 14/14 校验全过，生产维持默认关闭） | 已落地 `ConsoleAiProperties.Diagnosis`（默认 `rankingEnabled=false`）、`ControlledDiagnosisOutboundGate` 与 `SpringAiDiagnosisRankingAdapter`；2026-12-16 本机真实模型（`deepseek-v4.1-flash-economy`）跑完 60 例黄金集并在收紧 `SYSTEM_PROMPT` 后复测（46 例零调用短路、14 例入模）：校验通过率由 `71.4%` 提升至 **`14/14`（`100%`）**、`UNKNOWN_SUPPORT_REF` 与 `>8s` 超时均清零、延迟 P50 `3.47s` / P95 `5.16s`、必看项保序 `14/14`（证据见 [`console-ai-live-provider-eval-2026-12-16.md`](../../verifications/console-ai-live-provider-eval-2026-12-16.md)） |
| AI-H04 | P1 | 已完成本机真实模型黄金集对照（结构化校验与延迟达标，待真实值班工单人工盲评） | 已通过 `ConsoleAiDiagnosisPairingBenchmarkTest` 固化 60 例离线配对基线，并在 2026-12-16 完成本机真实模型 60 例黄金集对照（复测校验通过 `14/14`、`4/14` 产生有效重排、P95 `5.16s`）；生产暂维持 `ranking-enabled=false`，待以真实脱敏工单完成人工盲评后决定试点放行（见 [`console-ai-live-provider-eval-2026-12-16.md`](../../verifications/console-ai-live-provider-eval-2026-12-16.md)） |
| AI-H05 | P2 | ✅ 已完成（全场景 + H08–H11 后端契约与本机全栈 E2E 已验） | 已完成 `WORKFLOW_RUN`、`DEAD_LETTER`、`FILE_PIPELINE` 及扩展的 `CONFIG_RELEASE_DIFF`（H08）、`DAILY_HANDOVER`（H09）只读诊断 Harness，补齐 `V401__console_ai_diagnosis_feedback.sql` 强制租户 RLS 结构化反馈表（H10：`POST .../diagnosis-harness/feedback`）与单租户 AI 成本/反馈/审计裁决治理汇总（H11：`GET .../diagnosis-harness/summary`），内置知识扩充至 30 条（`KB-11-*`/`KB-12-*`）；配对前端完成全量接入并通过真实 PostgreSQL + Console API + Chromium E2E |

配对前端以[前端诊断验收矩阵](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md#ai-诊断-harness-验收矩阵)为唯一逐项进度来源。FE-AI-H01–H11 已完成仓内实现与本机真实 PostgreSQL + Console API 全栈 E2E 验收；不重复统计为后端任务。

原有 AI 会话、成本、真实 provider 与目标环境验收项继续按[统一索引](#2026-11-03全部开放事项统一索引)跟踪；本节为 2026-12-12 静态设计审查新增的后端整改项。

## 2026-12-17：最近 15 次 PR（#1589–#1605）代码复核待办

针对 `8ad1bb6eb^..11c6c54e6`（`#1589`–`#1605`）合并代码的逐文件静态复核发现。功能缺陷与工程治理项分开登记；配对前端 `#480`–`#495` 复核事项见下方「前端 TODO」及前端对应台账。

| ID | 类别 / 优先级 | 关联 PR 与代码位置 | 问题机制与影响 | 退出与验收条件 |
|---|---|---|---|---|
| **BE-PR15-01** | 功能缺陷 · P1 | `#1594`、`#1595`、`#1596`<br>`DefaultDiagnosisAuthorizationPort`（`isDeadLetterVisibleInTenant`）、`DefaultDiagnosisFactCollector`（`fetchDeadLetter`、`fetchFileRecordSummary`、`fetchWorkflowNodeRuns`）、`ConsoleAiObjectContextResolver`（`resolveDeadLetter`） | 1. 死信无按 `id` 精确查询：诊断授权与事实采集拉取 `deadLetters(pageNo=1, pageSize=200)` 内存过滤，对象上下文解析拉取 `pageSize=50` 内存过滤；租户死信超过 200 条时历史死信被误判为 `DENY_UNAVAILABLE`（`available=false`），超过 50 条时聊天上下文丢失且 `DefaultConsoleAiApplicationService.isTurnAuthorizedForReader` 在历史/分享回放二次复核时误判 `403 FORBIDDEN`。<br>2. 文件摘要漏传过滤键：`fetchFileRecordSummary` 调 `fileChains(pageNo=1, pageSize=200)` 未传 `FileChainQueryRequest.setFileId(...)`（`ConsoleFileQueryService` 已支持），而 `ConsoleFileRecordDetailResponse` 不含顶层 `fileStatus`/`bizType`，超出最近 200 条后 `FILE_STATUS` 与 `FILE_BIZ_TYPE` 降级为 `MISSING`，使 `evaluateFilePipeline` 状态规则失效。<br>3. 长工作流节点截断：`fetchWorkflowNodeRuns` 限 `pageSize=200` 且以 `nodeRuns.size()` 而非 `page.total()` 写入 `WORKFLOW_TOTAL_NODE_COUNT`，超过 200 条节点运行记录（含重试）时总节点数与失败/等待计数被静默低估。 | ✅ 已完成（2026-12-17）<br>1. 已补齐死信按 `(tenantId, id)` 精确只读查询并替换 3 处首页扫描。<br>2. `fetchFileRecordSummary` 已显式传入 `fileId` 精确查询。<br>3. `fetchWorkflowNodeRuns` 已改为分页遍历聚合全部节点并取 `Math.max(allNodes.size(), reportedTotal)`，并补齐超 200 条回归单测。 |
| **BE-PR15-02** | 功能缺陷 · P1 | `#1601`<br>`ConsoleAiDiagnosisConfiguration`（`diagnosisFactCollector`）、`DefaultDiagnosisFactCollector`（`collectDailyHandoverFacts`）、`ConsoleAiDiagnosisController`（`resolveBizDateTargetId`） | 容器未注册全局 `Clock` Bean 时，`DefaultDiagnosisFactCollector` 回退到 `Clock.systemUTC()` 并用 `bizDate.equals(LocalDate.now(clock))` 判定当前业务日；而平台业务日与前端 `OpsSummary` 均遵循 `BatchTimezoneProvider`（默认 `Asia/Shanghai`，UTC+8）。每日北京时间 `00:00–08:00` 夜批与早班交接窗口内，当日 `bizDate` 与 UTC 日期差一天，6 项实时交接事实（`DAILY_SLA_BREACHES`/`DAILY_OPEN_ALERTS`/`DAILY_CRITICAL_ALERTS`/`DAILY_PENDING_APPROVALS`/`DAILY_OFFLINE_WORKERS`/`DAILY_OUTBOX_FAILURES`）全部被置为 `NOT_COLLECTED`，严重告警与离线 Worker 等发现漏报；同一窗口查看昨日日报反而误判为“当日”，串入当前实时告警。另 `resolveBizDateTargetId` 缺省 `bizDate` 时使用 `Clock.systemDefaultZone()`，在 `TZ=UTC` 容器中与业务时区不一致。 | ✅ 已完成（2026-12-17）<br>`resolveBizDateTargetId` 与 `collectDailyHandoverFacts` 已统一通过 `BatchTimezoneProvider` 业务时区结合 `clock.instant()` 解析当前业务日，并补齐跨 UTC 零点当日/昨日日报双用例单测。 |
| **BE-PR15-03** | 功能缺陷 · P1 | `#1594`、`#1600`<br>`ConsoleAiTools`（`getJobInstance`、`getWorkflowRunProgress`、`getClusterDiagnostics`、`diagnoseJobInstance`）、`DefaultConsoleAiApplicationService`（`callModel`） | 1. 未找到实例异常穿透：`getJobInstance` 假定不存在时返回 `null`，但 `ConsoleJobQueryService.jobInstance` 实际抛 `BizException(NOT_FOUND)`，导致模型查询不存在的 `jobInstanceId` 时整轮对话异常降级为“模型服务暂不可用”，而非向模型返回未找到提示。<br>2. 工具轮次预算漏计：`getWorkflowRunProgress` 与 `getClusterDiagnostics` 的权限拒绝/服务未就绪/未找到早退分支未走 `boundOutput(...)`，模型已发起工具调用并触发第二轮提示词重放但 `invokedToolCount` 仍为 `0`，`ConsoleAiTurnBudgetTelemetry` 误按单轮 `TOOLS_ATTACHED` 少算约一倍输入 Token。<br>3. 主备切换计数污染与代号遗漏：`callModel` 主 Provider 失败切 `fallback` 时复用同一 `ConsoleAiTools` 实例未重置工具计数/输出队列；`diagnoseJobInstance` 仍输出原始 `jobInstanceId=%s` 与未脱敏 `suggestedActions`，未与 `renderInstance` 的 `JOB_INST_REF` 对齐。 | ✅ 已完成（2026-12-17）<br>1. 工具方法已捕获 `BizException(NOT_FOUND)` 并转为安全文本返回。<br>2. 所有 `@Tool` 返回路径已统一经 `boundOutput(...)` 计入调用次数与输出队列，主备切换前已通过 `resetTelemetry()` 隔离状态。<br>3. `diagnoseJobInstance` 已对齐 `JOB_INST_REF` 代号并对 `suggestedActions` 脱敏，补齐单测。 |
| **BE-PR15-04** | 功能缺陷 · P2 | `#1598`<br>`ConsoleExcelStyles`（`createValidationSheet`） | `createValidationSheet` 开头刚调用 `applySheetTabColor(sheet, TAB_COLOR_ERROR)`（`0xDC2626` 错误红），函数末尾又重复调用 `applySheetTabColor(sheet, TAB_COLOR_GUIDE)`（`0x94A3B8` 说明页灰蓝），直接覆盖错误红标签，导致预览/校验工作表 Tab 颜色与设计不符。 | ✅ 已完成（2026-12-17）<br>已移除 `createValidationSheet` 末尾覆盖性的 `TAB_COLOR_GUIDE` 调用，并新增 `ConsoleExcelStylesTest` 断言错误红 Tab 色。 |
| **BE-PR15-05** | 治理与规约 · P2 | `#1601`、既有会话标题链路<br>`scripts/sim-4day/sql/clean-platform-runtime.sql`、`V401__console_ai_diagnosis_feedback.sql`、`ConsoleAiConversationService`（`deriveConversationTitle`） | 1. `V401` 新增的 `batch.console_ai_diagnosis_feedback` 已纳入 `wipe-tenants.sql` 与 `reset-platform-runtime.sql`，但遗漏了 `scripts/sim-4day/sql/clean-platform-runtime.sql`（该脚本已清理 `console_ai_audit_log`），且尚无过期保留清理策略（后续补保留任务时需同步评估 `platform-control-plane-grants.json` 中 `console_role` 的 `DELETE` 授权）。<br>2. `deriveConversationTitle` 在写入明文列 `console_ai_conversation.title` 前未先执行 `ConsoleAiSensitiveDataRedactor.redact`，28 字符截断会把 JWT/长凭据拦腰截断，导致既落库明文前缀又使读出侧正则因缺少完整结构而漏脱敏。 | ✅ 已完成（2026-12-17）<br>1. `clean-platform-runtime.sql` 已同步纳入 `batch.console_ai_diagnosis_feedback`（后续如需在线保留清理任务再评估受限角色授权）。<br>2. `deriveConversationTitle` 已先做 `ConsoleAiSensitiveDataRedactor.redact` 再裁剪长度，并补齐含凭据/手机号首句提问单测。 |

## 2026-11-28：三项后端整改

本节记录已合入的实施批次。仍在推进的是数据库其余引用关系和目标环境验收，以及 Workflow W3 滚动发布。

| 顺序 | 工作项 | 首批交付及继续条件 |
|---|---|---|
| 1 | Export 配置入口 P1 | ✅ 已随后端 `#1481`、`#1491` 合入 `main`。统一模板保存、启用和配置包导入的分页校验，补齐错误定位、复合游标重复键边界与兼容回归。[Worker 方案](../../plans/worker-design-remediation-plan-2026-11-22.md#console-配置入口补齐2026-11-28) |
| 并行 | 数据库完整性与分区 | D0/D1（叶子 RLS 与归档 75/75）及 D3（Process staging 双库恢复 22/22，`deletion-enabled` 默认关闭）本地真实 PG 17 已验收并合入 `#1481`。D2 C01（V391 配置审批→发布）已合入 `#1483`；C03（V392 同租户复合外键 + V393 清理 V45 单列外键）已合入 `#1486`、`#1489`、`#1490`。C02（V394 同租户渠道外键与停用策略）已随 [#1524](https://github.com/pinpols/file-batch-system/pull/1524) 合入，目标环境仍待预检。其余关系按引用专项跟踪，目标环境试启按独立变更推进。[数据库总方案](../../plans/database-integrity-index-partition-remediation-2026-10-18.md#2026-11-28-执行切分) |
| 2 | Workflow 活跃运行上限 | ✅ W1 并发保护（V390 `FOR SHARE` 函数 + 全占槽路径）与 W2 后端 Console API / OpenAPI 及配对前端分别已随后端 `#1481` 与前端 `#412` 合入 `main`；剩余 W3 滚动发布。[Workflow 配置方案](../../plans/workflow-active-run-limit-console-plan-2026-11-28.md) |

## 2026-11-03：全部开放事项统一索引

Worker P1 Export 分页及续跑、P2 Process 增量水位和 Console Export 配置入口已经实施。第 3 批的 Import 分块、API_PUSH 和 Atomic 独立进程恢复已取得本地证据。仍开放的目标环境开关、多副本回报、Export 上传后登记与回调、外部接收端幂等及外部执行身份按[恢复证据矩阵](../../plans/worker-design-remediation-plan-2026-11-22.md#第-3-批恢复合同)跟踪；本地实测见[恢复验收](../../verifications/local-recovery-acceptance-2026-11-29.md)。

同日复核 1,500 请求 A/B 样本，发现端到端汇总漏计根 Workflow 完成数，登记 BF-20261122-01；子 Job 与节点重复绑定、根启动事务图读取复用分别为 -02、-03。三项均已实施并通过定向测试与隔离 PostgreSQL 验证，见[容量复核](../../audit/backend-capacity-analysis-2026-11-22.md)。

本节是前后端当前待办的唯一导航层，前端 `batch-console/docs/README.md` 只链接到这里，不再另维护索引；不另造任务、不复制关闭条件。各事项的状态、优先级、证据和下一步以链接原文为准；历史快照中的“待办”字样不直接视为当前开放项。2026-11-10 复核：本表只保留仍然开放的事项。移动端渠道目的地、批量开关准入语义（DOC-BATCH-FLAG-1）和自助服务申请人自批已关闭，不再列在本表。2026-11-11：Java 控制流可读性阶段 8 批次 0–4 已随 #1342 合入 `main`，关闭并移出本表；结论见[控制流可读性审查](../../audit/control-flow-readability-2026-11-10.md)。2026-11-14：暂停被在途回报撤销（#1381）、原子 SQL 切分器抽取与 MySQL 方言（#1382）、剩余反射测试替换（#1384）、未用步骤注册表查询与不可达审批分支清理、R26 非长度与长度类数字命名（#1385、#1386）已合入 `main`，对应条目已从本表移除。 2026-11-18：暂停撤销修复与文档图 P3 完成条目已移出本表。 后端 25 包的两类逐项核对（51 个 Param/Query 词法候选、69 项公共返回）经维护者裁定为合理结构并关闭，全仓 CI 以 main Full CI 记录为准。 导入模板两个安全字段的导入上限已按列宽修正（`masking_rule_set` 256→128、`encryption_key_ref` 128→256），对应待办已移除。 2026-11-21：栅栏共享锁两批已随 #1434、#1438 合入。BF-20261120-01 的优先事项改为 #1441 合入后的 launch 容量复测，旧 Worker claim 归因保留在压测记录。

| 领域 | 当前开放事项与权威原文 |
|---|---|
| 后端导出恢复、SDK 幂等、告警与取证 | 导出恢复、SDK 凭据、告警 Outbox `claim_token` 与取证包共享卷已实施；导出模块 266 项单测、三语言 SDK 时序用例与 Console 通知单测通过，Helm 渲染通过。告警 Mapper 真库用例 10 项通过。仍开放：混版发布器退出顺序，以及双 Pod 生成/下载/重建后下载与 SHA-256/跨租户实测。详见[全后端架构审核](../../audit/backend-architecture-review-2026-11-22.md)和[整改状态](../../plans/backend-architecture-remediation-2026-11-22.md#实施状态2026-11-22)。 |
| 后端调度与投递恢复 | 补槽非阻塞协调、等待按实际空槽领取、人工恢复选槽、派发 Outbox 领取凭据均已实施；池并发 1/4 用例、上限 2 只释放 1 槽、原槽被占时恢复与两次领取回写用例通过。仍开放：真实新 launch 高并发竞争、Kafka ACK 与 DB 回写交错链路、目标环境多实例长稳观察。投递语义与归档槽位文档已校准。见[后端架构审核](../../audit/backend-architecture-review-2026-11-21.md)和[整改状态](../../plans/backend-architecture-remediation-2026-11-22.md#实施状态2026-11-22)。 |
| 三层整改完成度 | 性能容量、Worker、架构整改的本地代码与自动化验收已由 [PR4 收口审计](../../audit/three-layer-remediation-completion-audit-2026-11-22.md)核对；仍开放 12/6 同构建压测、JDBC 往返实测、第 3 批恢复的外部系统与目标环境验收、双 Pod 取证与混版旧发布器。 |
| 当前差异与跨账号 | 配置失效的部署/混版与容量验证、跨账号旧客户端/OIDC/目标环境仍开放。六项清单的第 1 项已定向核查，第 2–6 项自 2026-10-27 起仍为待执行，不属于本次容量收口。见[当前差异审查清单](#当前差异审查清单)和[统一问题记录](../../review/frontend-backend-bug-review-2026-10-27.md#2026-11-01本地关键边界与前后端联验续查)。复制与作业包未知结果已落地，见同清单。 |
| 文件等待与入口扫描 | 新记录已按渠道编码精确匹配，有界扫描会保存分页位置。无法识别来源的渠道不再回退匹配历史文件；当前 Full CI 的渠道匹配与数据库语义集成测试 9/9 通过。真实云存储、多 JVM、默认扫描窗口、托管上传 API/浏览器与目标环境验收仍开放。见[当前状态](#文件等待与入口扫描2026-11-09)及[系统设计核查记录](../../plans/system-design-capacity-validation-plan-2026-11-09.md#当前进度与下一步)。 |
| 系统设计与容量验收 | 已按用户选择以本地结果收口；完整容量与稳态、真实断链恢复、目标环境和混版验证另行验收。范围、具体缺口与本地证据见[系统设计与容量验证计划](../../plans/system-design-capacity-validation-plan-2026-11-09.md#当前进度与下一步)。2026-12-04 已完成 10 万请求两轮画像，见[10 万压测](../../verifications/load-test-10w-benchmark-2026-12-04.md)；完整容量仍以目标环境为准。候选负载场景见[负载测试草案](../../plans/load-test-plan-2026-11-09.md)，执行前须单独核对环境与阈值，不作为当前编码任务。 |
| 测试时间与业务日 | 共享 E2E 夹具、多次 launch/重试、系统时钟、时区、有效期及新 CI 分片实测，见[2026-11-01 复核](#2026-11-01-测试时间与业务日稳定性复核进行中)。 |
| Workflow 每日连续性 | R01–R36 的 EX-01–04、R25/R35、I1/I5/I6、最终新库与目标部署，见[共同整合门槛](#workflow-与每日连续性共同整合门槛2026-10-14-修订)、[唯一验收矩阵](../../plans/workflow-daily-integration-acceptance-matrix-2026-10-14.md)和[整合执行日志](../../plans/workflow-daily-integration-execution-log-2026-10-14.md)；前端目标 CI/预发布/生产及组合/容量边界见[前端 Workflow 实施方案](https://github.com/pinpols/batch-console/blob/main/docs/engineering/workflow-job-pipeline-unification-plan-2026-10-14.md)和[能力承接矩阵](https://github.com/pinpols/batch-console/blob/main/docs/engineering/backend-capability-alignment-plan-2026-10-25.md#关闭矩阵)；G07 结构化参数与凭据校验已于 2026-11-29 完成本地真实认证浏览器 + PostgreSQL 闭环，仅剩目标环境发布验收，见[G07 复验](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-11-29-atomic-config-validation.md)。 |
| 数据库完整性、索引与分区 | REF/RT/DBSAFE、IDX 候选实施、PART 多库/恢复/持续扩展，见[数据库总方案](../../plans/database-integrity-index-partition-remediation-2026-10-18.md)、[引用完整性方案](../../plans/database-reference-integrity-remediation-2026-10-18.md)、[索引方案](../../plans/database-index-review-remediation-2026-10-18.md)和[分区方案](../../plans/database-partition-lifecycle-remediation-2026-10-18.md)。 IDX-01（JobInstance 业务日列侧字符串转换）已于 2026-11-04 修复；IDX-02（Webhook 旧式重投 PENDING 无可用索引）已由 V376 修复。 |
| 前端界面与菜单 | 已交付功能继续按[界面与菜单验收台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md)做用户验收。手机端实施进度见[前端事项](#前端-todo)，桌面菜单密度和列表交互见[12 月 5 日核查](#桌面导航密度与运行列表交互2026-12-05)。 |
| 前端列表空态 | 2026-11-07 源码已按[列表空态](https://github.com/pinpols/batch-console/blob/main/docs/engineering/ui-interaction-conventions.md#列表空态)改完，待用户验收。逐页状态见[台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md#列表空态对齐2026-11-07)，审查证据见[审查](https://github.com/pinpols/batch-console/blob/main/docs/audits/ui-ux/list-empty-state-review-2026-11-07.md)。 |
| 前端产品信息架构整改 | 批次 1–4 已随前端 #394、#411 合入，后端菜单清理由 #1482 交付。前端 #414 已留档本地真实后端四角色联调与 E2E 回归；2026-12-17 已在本机真实后端 + Chromium 完成 P9-4 含真实 `CATCH_UP` 补跑审批数据的普通审批排除、补跑页签展示、详情抽屉及审批拒绝落库闭环复验（见[界面验收台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md#补跑审批环境验证)）；剩余目标环境发布验收。见[前端整改方案](https://github.com/pinpols/batch-console/blob/main/docs/engineering/product-ia-remediation-plan-2026-11-06.md#进度)。 |
| 产品旅程与租户配置 | 四角色/无障碍/完整旅程验收、TCFG 阶段 4、敏感信息分类、容量与多副本组合恢复，见[产品旅程审计](#产品用户旅程对抗审计2026-10-10)和[租户配置主线及旁支](#租户作业配置简化与旁支2026-10-11)。 |
| 告警与可观测性 | 六类时限告警的部署/供应商验收、OBS-ENV-01–06、生产容量与持续观察，见[时限告警](#作业与-workflow-六类时限告警2026-10-252026-10-26复核)、[监控目标环境验收](#事件与可用性监控目标环境验收2026-10-26)和[容量治理](../../runbook/production-capacity-governance.md)。 |
| AI、使用率与维护降级 | AI 原文留存/权限/成本与真实 provider、使用率业务对账（版本维度、业务租户切换、生产数据证据）、维护降级阈值与全量写按钮验收，以及前端移动软键盘、真实模型并发、provider 限流/超时、受控试生产、后置 HITL 和真实移动设备/其它下游恢复，见[AI 治理方案](../../plans/ai-assistant-contextual-experience-and-cost-governance-2026-09-29.md)、[使用率方案](../../plans/console-usage-statistics-plan-2026-09-29.md)、[维护降级方案](../../plans/maintenance-degradation-hardening-plan-2026-09-29.md)、[前端配套台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md)（2026-11-29 前端 76 项、后端 22 项本地复验通过，剩余仅真机软键盘、真实 provider 并发/限流超时、受控试生产、生产用量对账与真实移动设备恢复，见[本地收尾复验](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md#2026-11-29-本地收尾复验)）、[前端 AI 实施方案](https://github.com/pinpols/batch-console/blob/main/docs/engineering/ai-assistant-frontend.md)和[前端维护与降级方案](https://github.com/pinpols/batch-console/blob/main/docs/engineering/maintenance-degradation.md#2-当前实现与缺口)。2026-12-12 AI 设计与实现审查新增前端 8 项、后端 9 项待办，分别见[前端 AI 台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md)的 2026-12-12 节与本文「2026-12-12：AI 设计审查待办」。 |
| SDK 制品来源证明 | npm 发布已启用 provenance。统一 GitHub SLSA 证明随真实发布接入，见[接入条件](../../runbook/sdk-release.md#sdk-制品来源证明)。 |
| CI、发布与 GitOps | GDRIFT 的真实 PR/CI/staging、Actions 镜像证据、Compose CD 故障/回滚和 GitOps 接入，以及前端 staging release set、四角色/跨浏览器、故障阻断、回滚兼容和制品留存，见[漂移治理](#前后端约定与-ci-漂移治理2026-10-12)、[部署与持续交付](#部署与持续交付)、[Compose CD 路线](../../runbook/compose-cd-roadmap.md#8-待办)、[前端 Compose CD 目标环境验收](https://github.com/pinpols/batch-console/blob/main/docs/runbook/compose-cd-roadmap.md#目标环境待验收)和[前端上线准入清单](https://github.com/pinpols/batch-console/blob/main/docs/runbook/go-live-readiness-checklist.md)；main Full CI E2E 8 的 `WorkflowOccurrenceCatchUpApprovalE2eIT.triggerApiAdmissionRacingBatchDaySettlementShouldConverge[2]` 在 968e4adfd 偶发超时（同代码 e5d2d140e 通过，本地整类 36/36 未复现），超时诊断改进见 [#1315](https://github.com/pinpols/file-batch-system/pull/1315)；截至 2026-11-06，#1315 合入后 `main` Full CI 连续 8 次成功、未再复现，根因仍待下次失败的子进程证据。 |
| 集群、合规与 IPv6 | Worker drain/接管/force-offline 集群验证、SBOM 条件项、IPv6 staging，见[外部环境阻塞](#九-本地不能做需-ops--staging--dba--业务方-配合)和[IPv6 渐进路线](../../plans/ipv6-happy-eyeballs-rollout-2026-09-24.md)。 |
| 批量账号开户 | staging/前台的冲突、预览过期、多副本、丢包恢复与凭据交付，以及真实后端 PG/Redis 并发、审计检索和安全验收，见[批量账号开户](#批量账号开户bulk-user-provisioning)、[后端设计](../../design/bulk-user-provisioning.md)和[前端环境验收](https://github.com/pinpols/batch-console/blob/main/docs/backlog/bulk-user-provisioning.md#已交付能力与剩余验收)。 |
| 文档治理 | [双仓归档搜索降噪与仓库瘦身](#文档治理双仓归档搜索降噪与仓库瘦身)先隔离历史搜索结果，再评估大文件去重和外置。 |
| 文档站验收 | 搜索预算波动与浏览器复核仍开放，见[文档站体积复核](#文档站体积复核docs-size-2026-10-24)。 |
| launch 受理容量 | 2026-11-05 只读复核：本地 `ta` 压测积压已不存在（156 条请求全部 LAUNCHED、无 WAITING、运行全部终态），旧批次对账前置条件不再适用。仍开放：独立环境的小规模真实验证（成功链路与受控 429）、429 拒绝原因与排队耗时、画像业务键覆盖；按既定决定暂不在本地运行容量测试，见[本地容量压测](../../verifications/load-test-local-capacity-2026-10-31.md#2026-11-05-积压只读复核)。租户准入 advisory 锁保持事务级（`#1405` 已把幂等查询与资源选择移出锁外）；压测采样新增 `advisory_lock_waiters` 与最长等待秒数，若等待抬升 launch p99 再评估原子配额预留。 |
| 业务场景缺口（2026-11-13） | 对照[结算缺口路线图](../../plans/settlement-gap-remediation-roadmap-2026-06-20.md)的 BIZ-20261113-01 已于 2026-12-17 在独立分支落地：引入 `bcpg-jdk18on:1.86` 并在 `batch-common` 新增 `OpenPgpCryptoSupport`（AES-256 + MDC 完整性校验，支持二进制/ASCII Armor），`batch-worker/import` 的 `ImportPreprocessPipeline` 支持隐式 `encrypt_type=PGP` 与显式 `PGP_DECRYPT` 步骤，`batch-worker/export` 的 `StoreStep` 支持出站 `encrypt_type=PGP` 加密，`batch-console-api` 的 `ImportEncryptTypeValidation` 放行 `PGP` 并继续拒绝无显式流水线的 `CUSTOM`（单测 `OpenPgpCryptoSupportTest` 3/3、`ImportPreprocessPipelinePgpTest` 4/4、`StoreStepTest` 10/10、`ImportEncryptTypeTemplateValidationTest` 11/11 全绿）。BIZ-20261113-02：2026-11-14 已关闭。复核发现命令已随 `job_task.effective_parameters` 持久化并归档，缺的是查询入口；已新增只读接口 `GET /api/console/tasks/{taskId}/execution-audit`（ADMIN、AUDITOR，脱敏），不另建审计表（路线图 3.2）。人工数据修正接口（路线图 3.4）需先按 ADR-021 由决策者定边界，不在本项内。 |
| 后端安全与运行资源 | 2026-11-23 已审查。SDK 重定向凭据边界、Worker 非幂等接管与连接池饥饿已收口（Go/Rust 关闭自动跳转；接管与自动回收统一收口为结果不明；接管去外层事务、审计用量异步有界投影；探针候选只取到期渠道并设有界队列与单轮预算；Rust SDK/示例 `url` 已升到 2.5.9；API Key 节流状态改为有界过期；三个 SDK 响应读取设有 8 MiB 上限；执行凭据新增 `worker.ops`，运维入口与执行入口分离）。审查登记的 8 项整改均已完成，剩余目标环境/真实账号验收，见[审查及关闭条件](../../audit/backend-security-resource-audit-2026-11-23.md#整改2026-11-23)。 |
| 全面审查（安全、数据库、故障、部署、测试） | 2026-11-13 静态审查。`ARCH-20261113-09`（2026-11-14 收紧权限关闭）、`-10`（2026-11-29 拍板维持应用层租户守卫 + 受限 DB 角色 + 既有 RLS）、`-11`（2026-11-14 按空库部署复核关闭）、`-12`（2026-11-29 完成本地 Redis/ShedLock JDBC 实容器演练，[演练记录](../../verifications/redis-fault-drill-2026-11-29.md)，目标环境多副本切换归运维）、`-13`（2026-11-29 确认 `values-prod.yaml` 强制开启入/出站 NetworkPolicy，并在 `check-production-overlay-safety.py` 补齐 `worker-atomic` 入站策略与禁暴露 `loggers` 守卫关闭）、`-14`（2026-11-29 将 7 处固定时序 `Thread.sleep` 替换为 `Awaitility` 条件等待关闭）。至此 09–14 本地编码项全部清零；对象存储不可用本地实容器演练亦已于 2026-11-29 补齐（[演练记录](../../verifications/object-store-fault-drill-2026-11-29.md)）；Kafka、数据库主库不可用及多节点对象存储/PG/Kafka/Redis HA 与 PITR 见外部阻塞与专项演练。见[审查记录](../../audit/full-system-review-2026-11-13.md)。 |
| Console、前端与接口契约架构 | 2026-11-13 静态审查。`ARCH-20261113-01`（`#1485`）、`-02`（后端 `#1484` + 前端 `#419`）、`-06/-07/-08`（前端 `#419`）均已实施关闭；`-03`（Console 只读查询 Orchestrator 运行表，按 CQRS 只读模型 + 受限角色维持现状）与 `-05`（Console 包结构现状共存，不单开大规模搬包重构）已于 2026-11-29 拍板关闭；`-04` 已随 `#1487` 补齐 `OrchestratorSchedulerLockContractTest` 调度锁全量守护，仅保留目标容量观察。至此 01–08 无待编码项。见[审查记录](../../audit/architecture-review-console-frontend-contract-2026-11-13.md)。 |
| 持续硬化 | 索引治理观察窗口、ShedLock JDBC 切换演练及外部 AI provider。此前标注的两项未覆盖复核已于 2026-11-29 收口：五语言 SDK 实现与[对齐矩阵](../../sdk/sdk-parity-matrix.md)逐文件核对（修复 Java/Python 周期续租漏判 HTTP 409 缺陷并刷新全量行号与非阻断差异）、对象存储不可用本地 MinIO + Toxiproxy 故障演练（[演练记录](../../verifications/object-store-fault-drill-2026-11-29.md)）。见[hardening-backlog](../../plans/hardening-backlog.md#待办v7-活清单)。 |
| OIDC | 真实 IdP 试点、账号映射与生产启用；本地账号绑定通过不等于外部身份联测完成，见[OIDC SSO 方案](../../plans/console-oidc-sso-integration-plan-2026-10-09.md)和[前端能力矩阵 G08](https://github.com/pinpols/batch-console/blob/main/docs/engineering/backend-capability-alignment-plan-2026-10-25.md#关闭矩阵)。 |
| 状态所有权与模块边界 | ARCH-20261103-01 Worker 角色与 Helm 分账号已在仓库实现，本地受限角色演练四类 Worker 0 拒绝，Atomic SQL/存储过程任务回落平台库已改为生产类 profile 启动拒绝（见[演练记录](../../verifications/platform-worker-restricted-role-drill-2026-11-04.md#发现atomic-sql存储过程任务默认落到平台库)），尚待目标环境切换；Console/Trigger/Orchestrator 运行时角色、Flyway owner 账号与 Helm 分账号已在仓库实现，本地演练发现的 Console 作业依赖 RLS 问题已改为租户守卫集中绑定 `app.tenant_id` 修复，Orchestrator 测试数据清理接口仅在非生产 profile 以 owner 运行、不阻塞切换（见[控制面演练记录](../../verifications/platform-control-plane-restricted-role-drill-2026-11-05.md)）；-04（热路径与后台治理共池，待容量证据）仍开放；-02、-03 及 CONV-20261103-01..04 已随 #1307 合并，见[架构设计审查](../../audit/architecture-design-review-2026-11-03.md#优先级与实施顺序建议未授权实施)。 2026-11-22 新增 Workflow 定时开关与画布保存、文件归档与 Worker 回写两个 P2，以及 Trigger 定义列授权一个 P3；同日完成代码整改（画布保存不写开关、配置包显式才改，Worker 文件状态按前置态比较，Trigger 收窄为列级授权），本机单元与真实 PostgreSQL 用例通过，完整 E2E、拆分账号和目标环境验证仍待执行。见[模块职责边界审查](../../audit/backend-module-boundary-review-2026-11-22.md#整改2026-11-22)。 |
| 后端开源组件复用 | 2026-11-22 收口：1A Cron 缓存换 Caffeine 容量淘汰并完成回归；1B 判定不采纳、2A 决定不做、2B 暂缓，均记录理由与触发条件。AM 本地联验完成（契约 smoke、真实 AM 全链 E2E、租户分流与投递日志），目标环境实际送达仍待验收。见[方案](../../plans/backend-borrowings-and-improvements-2026-07-10.md#backend-oss-reuse-plan)、[改造量评估](../../plans/backend-borrowings-and-improvements-2026-07-10.md#76-改造量评估2026-11-22)和[联验记录](../../verifications/backend-oss-reuse-acceptance-2026-11-22.md)。2026-11-27 复核确定的 3 批可独立项已全部合入 `main`：SHA-256 收敛到 `Hashes`（`#1471`）、Console 限流熔断换 Resilience4j（`#1472`）、Webhook 重试抽取 `BurstRetryExecutor`（`#1473`）；`EmptyChecks` 整体替换判为不采纳，限流算法统一、Pipeline 进度缓存、时间源注入暂缓，见[复核方案](../../plans/backend-borrowings-and-improvements-2026-07-10.md#remaining-self-built-components-2026-11-27)。 |
| 基础设施客户端端口收敛 | 2026-12-12 评估完成；Kafka C1 与 MQ-R9 已实施，C2–C5 于 2026-12-12 实施并完成本地定向验证（C4 cluster 分支因目标环境未确定 cluster 未实施，C6 目标环境验证待执行）：对象存储有成熟端口但仍有 2 处业务直连；Redis 8 个业务 Store 已是单实现端口，实时推送/限流/配置广播订阅端仍直连；Kafka 生产端口无第二实现、消费端无端口；PG 引擎不可替换，只做 JdbcTemplate 白名单护栏。同协议替换核查：S3 可直接/配置换、Kafka 可换但需回归消费语义、Redis 已用 Valkey、托管同构 PG 可换而 PG 协议 NewSQL 不可换；必要性上 PG（备份/PITR 未在生产演练）最高，Redis 仅补驱逐策略自检、无需切换。同日按代码复核：内网自建换产品无需改代码；上托管云时 S3 对外 endpoint / default-chain 凭据、Kafka 消费端与 Admin 的 SASL/TLS 通道均已补齐，待目标环境验证；P1 已补 Redis 驱逐策略启动自检，仍开放 cluster 下 Bucket4j 启动失败、托管 PG 上 RLS 首次生效与副本监控已区分“无副本/不可观测”但目标环境待验、`pg_basebackup` 不可用。已确认并修复 orchestrator Kafka offset sensor 未装配：共享 `BatchKafkaAdminAutoConfiguration` + `KafkaOffsetSensorConfiguration` 显式装配，orchestrator/trigger/console/worker 消费者、生产者与 Admin 统一读取 `spring.kafka.properties.*`；Worker 强制关闭自动提交并补齐 Compose SASL/TLS 参数透传。升级前需配置 Kafka 位点探测的租户主题授权，见方案 §15。PG-R5 已按一次性容器演练确认：受限业务角色无 schema `CREATE`、非父表属主，分区 DDL 报 42501，未预建日期静默落 DEFAULT；已决策由 owner 预建分区（不授予属主），并已落地 owner 维护脚本、受限角色只读复核脚本与 `partition-maintenance-enabled` 关闭开关（默认 true），目标环境调度与账号复核待执行，见[演练记录](../../verifications/process-staging-partition-owner-drill-2026-12-12.md)。整改批次 C0（存量确认，已完成）→ C2/C3/C4（已实施）→ C1（Kafka 安全配置，已合入 #1565 并完成基线回归）→ C5（PG 代码已实施）→ C6（目标环境验证，待执行），原则为新增可选配置、不翻转默认值。切换前须过[检查清单](../../plans/infra-client-port-consolidation-2026-12-12.md#12-切换前检查清单)。端口收敛批次 B0（守卫）→ B1（对象存储）→ B2（Redis）→ B3（Kafka 生产端）已于 2026-12-17 在独立分支落地并通过定向守卫与单测（`batch-common` 23/23、`batch-orchestrator` 3/3、`batch-console-api` 10/10）；C4 Redis Cluster Bucket4j 分支继续按目标环境是否采用 Cluster 决策。见[评估方案](../../plans/infra-client-port-consolidation-2026-12-12.md)。 |
| 架构适配性候选 | 2026-11-02 评估提出、尚未排期的候选，均需先有业务 SLO 或目标负载再定范围：ASSESS-20261102-01 结果未知恢复合同（延续 ADR-049，逐类核对副作用确认与 REPORT Outbox 部署）；-02 积压容量与接纳语义（WAITING 硬上限、派发 lag gate 先定接纳/拒绝/公平语义）；-03 保留期与恢复窗口联动（Kafka retention、Outbox、去重账本、归档与重放窗口）；-04 以现有 Helm/HPA/KEDA 与 SLI 降低运维复杂度。候选 3（状态所有权）已由[架构设计审查](../../audit/architecture-design-review-2026-11-03.md)承接。ASSESS-20261102-DEC-01 已于 2026-11-04 裁定：保留为登记的受限复位例外，边界与守护见 [`core-model.md`](../../architecture/core-model.md) 及 `BoundedRetryResetCallerArchTest`、`BoundedRetryResetSqlContractTest`。见[评估](../../audit/architecture-suitability-assessment-2026-11-02.md#可考虑的架构优化顺序)与[复核](../../audit/architecture-suitability-assessment-review-2026-11-04.md)。 |
| 三租户覆盖验收 | 本机已通过（2026-11-03）：三包经真实 HTTP 导入回读，`coverage-harness.sh all --include-trigger-matrix` 基础 36 + 触发矩阵 8 个场景 SUCCESS、前后清理证据完整、`test_coverage_harness.py` 8/8。2026-12-17 已在前端 `e2e/excel-import.spec.ts` 补齐 `ta`/`tb`/`tc` 三租户覆盖包浏览器向导上传→预览→应用→回读 E2E（3/3 通过，14.9s），并在后端隔离容器复验 `WorkflowOccurrenceCatchUpApprovalE2eIT#settlementFirstScheduledQuartzCallback_doesNotReviveSkippedOccurrence`（1/1 通过，36.4s）。仍开放：staging/目标环境执行，见[覆盖包计划](../../plans/tenant-coverage-packages-2026-11-03.md#harness-固化)。 |
| 条件暂缓与业务触发项 | 只有满足所引业务/容量/合规条件才推进的事项，见[待做与暂缓](#三-待做)、[条件暂缓](#条件暂缓与范围护栏)和[延期复核入口](#文档收敛后保留的延期与历史复核入口2026-10-24)；不得当作当前编码 blocker 重复立项。 |
| Worker 生命周期与压测门禁（2026-11-18） | 三项可执行缺陷已修复/处理（drain 撤销接口、注册 CAS 可观测性、压测宿主监听门禁），一项复核关闭；同日单活跃运行已由 ADR-050 解决（#1428/#1429），批次日结算栅栏已由 #1434 拆分共享读者/独占写者并完成 1w 验证（BF-20261118-02 关闭），派发 outbox 延迟已按业务接受值关闭（2026-11-21）；端到端统计（BF-20261122-01）已修复，下一步复测 Workflow launch 容量（BF-20261120-01），再评估积压时单请求延迟和扩容条件，见[Worker 生命周期与压测门禁](#worker-生命周期与压测门禁2026-11-18)。 |
| API/Key 收口与门禁（2026-12-04） | 后端 PR [#1537](https://github.com/pinpols/file-batch-system/pull/1537)、前端 PR [#437](https://github.com/pinpols/batch-console/pull/437) 已提交；前端 required checks 全绿，后端 CI 修复提交 `f2aebb2f9`、`e8faefc91` 已推送；合并前以 PR required checks 为准。后端 10 个 Console schema 为 breaking，前端必须后合并。范围、验证和保留边界见[收口计划](../../plans/convention-closure-api-redis-governance-2026-12-04.md)。 |

### 前端 TODO

前端开放事项集中登记在本索引，详细条件和证据维护在对应原文。2026-12-04 以 `batch-console` 的 `eb888ce33` 和本轮本地变更复核移动端问题。

| 事项 | 当前状态和下一步 |
| --- | --- |
| 移动端 MUI-02、MUI-04、MUI-05、MUI-06、MUI-07 | 代码与验收记录见[前端 #433](https://github.com/pinpols/batch-console/pull/433)。Chromium 移动视口的 6 项浏览器用例通过，后续是真机复验与目标环境联调。 |
| 移动端 MUI-01、MUI-03、MUI-08 | ✅ 2026-12-17 已在前端 `e2e/mobile-accessibility.spec.ts` 按原条件补齐 Chromium 移动视口自动化复验（15/15 通过：320px 中英文 `99+` 筛选可触达、告警/作业详情跳 `/m/logs?traceId=...` 与返回、文件首屏加载骨架屏不闪 `0`），已登记至[界面验收台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md#手机端本地复验补充2026-12-17)；剩余仅真机与目标环境推送。 |
| 最近 15 次 PR 前端 AI 复核（`#480`–`#494`） | ✅ 2026-12-17 已完成 `FE-PR15-AI-01`～`03` 修复与单测验证，详见[前端 AI 台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md#2026-12-17-最近-15-次-pr480495ai-相关复核待办)。 |
| 最近 15 次 PR 前端配置包与横幅复核（`#490`–`#493`） | ✅ 2026-12-17 已完成 `FE-PR15-UI-01`～`02` 修复与单测验证，详见[界面验收台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md#2026-12-17-最近-15-次-pr480495界面与配置包复核待办)。 |

逐项条件和测试证据见[界面验收台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md#手机端-ui-验收条件)。Workflow、补跑审批、AI、发布和其他环境验收沿用上表的专项入口。

#### 桌面导航密度与运行列表交互（2026-12-05）

本轮对后端 `bf23b9608` 与前端 `ace7a2497` 进行默认菜单静态计数和代表页源码追踪。目标环境菜单覆盖、任务耗时、入口使用频次和浏览器表现待验证。

- **P2 · 运行列表筛选与空态（前端）**。作业运行页的 Trace ID 草稿直接写入查询对象，切换状态即带入查询。只按日期筛出零条、其他条件为空且计数为零时，列表走默认空态并引导去作业定义。工作流运行页的空态也直接读取输入值，未提交的草稿就能改变已有空态，实时刷新会读取同一组值。复验用例覆盖未提交草稿时切状态或刷新、已提交条件无结果、重置默认条件，以及保留表头。证据见[作业运行筛选](https://github.com/pinpols/batch-console/blob/ace7a24972be969448c806481dca85244d8a4122/src/views/monitor/JobInstanceList.vue#L736-L775)、[作业运行请求](https://github.com/pinpols/batch-console/blob/ace7a24972be969448c806481dca85244d8a4122/src/views/monitor/JobInstanceList.vue#L850-L862)和[工作流运行筛选](https://github.com/pinpols/batch-console/blob/ace7a24972be969448c806481dca85244d8a4122/src/views/monitor/WorkflowRunList.vue#L311-L372)。
- **P3 · 侧栏层级与入口可发现性（前端）**。默认后端菜单含 53 条路径，管理员桌面侧栏全部展开有 7 组、32 个链接。默认控制面板只展开工作台的 4 个链接，调度资源、运行监控、平台管理展开后分别有 8、6、6 个链接。建议先用管理员与租户管理员的典型任务验证候选低频入口，再判断是否从侧栏移到相关页面，并检验站内搜索、旧链接和权限。自助服务卡片、批次日日历和平台设置页签分别服务于任务选择、时间浏览和相关配置分组。证据见[后端菜单](../../../batch-console-api/src/main/resources/menu.yml)、[前端导航注册](https://github.com/pinpols/batch-console/blob/ace7a24972be969448c806481dca85244d8a4122/src/constants/navigation.ts)和[侧栏展开规则](https://github.com/pinpols/batch-console/blob/ace7a24972be969448c806481dca85244d8a4122/src/layout/LayoutSidebar.vue#L185-L239)。

同日实施记录（前端 `fix/console-navigation-run-filters`，基于 `ace7a2497`）。资源队列入口移到调度快照，批次窗口入口移到批次日与窗口。管理员调度资源组由 8 个链接减至 6 个，侧栏全部展开由 32 个减至 30 个。两项仍由原角色和菜单授权控制，并可从站内搜索或直接链接进入。运行列表的刷新、地址回显和空态基于已生效条件，作业按自选日期查到零条时可重置，多状态深链保留随后选择的日期。同步更新前端运行指南和作业与工作流指南，目标环境验收仍开放。

本地验收。定向 Vitest、前端类型检查和生产构建通过。Chromium 使用生产构建和模拟 Console API 验证管理员页面入口、站内搜索和侧栏高亮，租户管理员的入口限制，以及工作流运行的草稿、刷新、Enter 提交、表内空态和重置。浏览器用例未连接目标后端，入口使用频次尚未采样。前端改动已提交 [PR #438](https://github.com/pinpols/batch-console/pull/438)。

## Worker 生命周期与压测门禁（2026-11-18）

2026-11-18 修完 launch-wait 恢复串行与 Worker 重启卡 `DRAINING` 后复核。可执行缺陷已逐项复核并按结论收口（下方 A 组），结构瓶颈保留待决策（B 组）。前后对比与运行环境见[本地压测记录](../../verifications/load-test-local-2026-11-15.md)。本批代码改动已通过单测与两轮 1w（修复前 `ed5d28d57`、修复后），并已随 #1427、#1433 合入 `main`。

### 可执行缺陷

| 编号 | 缺陷 | 结论与证据 |
|---|---|---|
| **WL-20261118-01** | 运维 drain 不可撤销 | ✅ 2026-11-18 完成。新增 `POST /internal/workers/{code}/resume`：`DRAINING`/`DECOMMISSIONED`/`OFFLINE` → `ONLINE` 并清空 drain 标记，`ONLINE` 幂等；`DRAINING` 仍有在途任务时 409。单测覆盖四种状态与并发冲突，实测内部接口返回 200/`ONLINE`。文档见[滚动升级手册](../../runbook/rolling-upgrade-workers.md#撤销排空内部接口)。 |
| **WL-20261118-02** | 注册 CAS 静默失败 | ✅ 2026-11-18 处理，不重试。复核后确认“保留并发 drain 胜出”是正确语义，重试成 `ONLINE` 会撤销运维决定；只补了 WARN 日志便于排查。 |
| **WL-20261118-03** | 压测隔离门禁看不到宿主 JVM | ✅ 2026-11-18 完成。预检新增宿主监听检查（18080–18087，`CAPACITY_APP_PORTS` 可覆盖），非 Docker 监听者以 `host application stack to be stopped` 失败；实测用 18083 上的临时监听进程验证 exit 2，停止后预检恢复通过。 |
| **WL-20261118-04** | 容量脚本 PG 期望默认 local | ❌ 关闭（非缺陷）。脚本按 `CAPACITY_EXPECT_*` 严格比对并在不符时失败；默认值对齐 local 是刻意口径。benchmark 口径必须先按 `benchmark.env` 重建数据库并显式传期望值，已在[环境画像边界](../../runbook/environment-profile-boundaries.md)写明，两套口径不得混用。 |

### 结构瓶颈（需业务或容量决策）

BF-20261208-01 至 03 的分批修改、迁移和验收条件见[分布式批量调度整改方案](../../plans/distributed-batch-remediation-2026-12-08.md)。 [2026-12-08 代码复核](../../review/distributed-batch-remediation-code-review-2026-12-08.md)发现旧回执串单、预算超期、索引错配与报表分母偏差，原场景已有修订和反例用例。第三轮复核确认 V397 已移除锁内回填、ACK 回滚恢复纳入集成用例、放弃和演练终态统计已修。定向复核确认调用超时上限、兼容状态 FORWARD_FAILED 和 ACK 提交后计数已修。第四轮已拆分领取与主键更新，既有通用计划测试验证了外层扫描修正。PR 前复核另发现容量请求对账无法检测重复分母、领取事务并发用例及 Java 参数规范缺口，详见同一复核记录。

| 编号 | 项 | 现状与证据 |
|---|---|---|
| **BF-20261208-01** | Dispatch 慢回执占满轮询批次 | ✅ 2026-12-08 改为「按下次可查时间领取 + 租约 + 有上限指数退避」：V397 增列（不在锁内回填，空值立即可领）、V398 建与排序一致的 `NULLS FIRST` 部分索引；ACK/改期按「领取标识 + 外部请求号 + 投递代次」CAS，`beginAttempt`/`markSent`/补偿/失败均重置轮询状态；ACK 与文件状态同事务，失败回滚后可再领，成功计数提交后才累加；单次调用超时夹在 1–120 秒，单轮预算夹在「至少一次调用」与 150 秒锁余量之间，停机释放未开始行；领取改为同事务「候选查询 + 按主键回写」两步（事务由调度器持有，仓储不暴露无事务入口），状态条件为常量以匹配部分索引；通用计划下外层不再全表扫描（Mapper 集成用例验证），两事务竞争与回滚再领有真实事务用例。复核四项（串单、预算、索引、租约）已修复：`FileDispatchReceiptPollClaimIntegrationTest` 5 例覆盖 50 慢 + 1 快、重发换/复用请求号、同步 ACK、租约到期；调度单测 15 例；dispatch 全模块 303 例通过。双副本与真实渠道确认时延仍待目标环境验收。见[整改方案](../../plans/distributed-batch-remediation-2026-12-08.md)。 |
| **BF-20261208-02** | 容量报告区分可计算样本与批次完成率 | ✅ 2026-12-08 统计 SQL 增加未建根、拒绝、全量完成率、最老等待、样本覆盖率、截止窗口成功数与成功率、窗口状态与受理对账；根请求按 `request_status` 区分 REJECTED，旧 Job 入口改 LEFT JOIN 保留未建实例请求，未配置截止时间时窗口结果返回 NULL。`EndToEndSummarySqlIntegrationTest` 11 例通过（100 受理/1 完成、全未建根、拒绝/放弃/重复、旧入口未建实例、演练终态、截止窗口）。仪表盘接入与真实容量报告仍待后续。见[整改方案](../../plans/distributed-batch-remediation-2026-12-08.md)。 |
| **BF-20261208-03** | 宽 DAG 首节点编码拼接受列宽限制 | ✅ 2026-12-08 V396 将热表 `workflow_run.current_node_code` 与归档镜像扩为 TEXT；`LaunchInitialDispatchCostIntegrationTest` 覆盖 32 路长编码、127/128/129 边界、重投单根与列类型；迁移 lint 通过。生产大表锁等待演练未做。见[整改方案](../../plans/distributed-batch-remediation-2026-12-08.md)。 |
| **BF-20261118-01** | 单 Workflow × 业务日仅一个活跃运行 | ✅ 2026-11-18 按 [ADR-050](../../architecture/adr/ADR-050-multiple-active-runs-per-biz-date.md) 改为定义级 `max_active_runs_per_biz_date`（1..64，默认 1），用活跃槽位 + 唯一索引替代原唯一索引；默认值行为不变。Console API 与配对前端配置入口已随后端 `#1481` 与前端 `#412` 合入 `main`，详见 [配置方案](../../plans/workflow-active-run-limit-console-plan-2026-11-28.md)。 |
| **BF-20261118-02** | 批次日结算 advisory 栅栏 | ✅ 2026-11-20 按[栅栏共享锁改造](../../plans/batch-day-fence-shared-lock-2026-11-20.md)拆分：#1434 的 V387 新增共享读者锁，准入、节点派发与运行回报改为共享，开日/人工操作/结算保持独占；1w 验证 launch p95 2,408→457 ms、栅栏均值 417→2.5 ms、10,000/10,000 收敛，并发语义由 `BatchDayFenceLockModeIntegrationTest` 3/3 覆盖。第二批预期登记与 Bundle 到达已随 #1438 切换共享锁。文件驱动高峰容量仍待目标环境验收，结算窗口内读者排队是预期行为 |
| **BF-20261118-03** | 派发 outbox 发布延迟 | ✅ 2026-11-21 关闭（业务接受当前 SLO）。归因：干净运行（600 @10 rps）事件 p50 190–221 ms / p95 436–590 ms，单轮 39.7 ms（DB select 7 ms、Kafka+回写 32.7 ms）；洪峰（10,000 @25 rps）p50 718–813 ms / p95 3.47–3.92 s，单轮 357 ms（select 46 ms）。p50 ≈ 等待下一轮的一半间隔 + 单轮处理，p95 尾部来自自适应轮询（200 ms 起、×1.5 退避至 5 s）叠加单轮成本；不是 DB 查询或 Kafka 吞吐。业务接受洪峰 p95 ≈4 s，不调整空闲退避与生产默认；若未来要求 <2 s，再评估“写入后触发一轮发布”或收紧退避上限。见[压测记录](../../verifications/load-test-local-2026-11-15.md#2026-11-21-worker-claim-容量与-outbox-延迟归因) |
| **BF-20261119-02** | 控制面按租户分片 | **No-Go（2026-11-20）**：Tier 0.5/0.6 显示 PG CPU < 70%、Worker 空闲，不收敛来自业务槽位与 launch 管线，不是单库容量；按租户组分片不改善单租户吞吐。方案（按租户组整库分片，约 8 人月）保留备查，重新评估条件：多租户总量使 PG CPU 持续 > 80%、存储/备份窗口成为约束，或压缩 launch 事务后单租户仍不足 12 run/s。见[分片评估](../../plans/control-plane-sharding-assessment-2026-11-19.md) |
| **BF-20261120-01** | Workflow launch 容量复测 | 基数 100 的同轮对照中，12 分区、每副本 6 consumer 的完成速率为 11.43/s，24 分区、每副本 12 consumer 为 8.91/s。旧基数 1 样本放大了结果版本业务键锁等待。#1441 已合入，在隔离 PostgreSQL 微基准中减少多槽位插入往返。**A/B 前置**：BF-20261122-01 的端到端统计修复已完成，汇总改按根 Workflow 关联；旧口径把子 Job 请求号当作根请求前缀，1,500 个成功样本会显示为 0。**下一步**：在同一隔离拓扑对比 `d36342326` 与 `51c82f49b`。固定 12 分区、每副本 6 consumer、1 个 Worker、64 槽、业务键基数 100、1,500 请求 @25 rps。核对全部请求成功收敛、完成速率及平均值和 p95，分别记录根 Workflow 准入与子 Job launch。约 500 ms 是内部平均 launch 优化目标。Worker 扩容待 launch 吞吐逼近单 Worker 估算容量，或目标拓扑出现持续领取积压时复评。**2026-12-04 10 万请求画像**：200 rps 仅 6,585/100,000 受理且 Trigger 重启 4 次；25 rps 全部 HTTP 成功，采样时仍有 77,020 个根请求未创建运行。**2026-12-17 复核**，5.033/s 为根运行完成速率，子 Job 外层阶段均值合计约 1.71 s，根 launch 耗时待测。Kafka 稳定后先复跑 1 万请求观察积压斜率，再做上述 A/B 并采集 SQL 调用和等待。过载另测，先取退出事件，再分别对照排队预算、AIMD 与探针端口，核对拒绝、断连及同键重试落账。**2026-12-18 宿主 JAR P0/P1/P2 批次 1 实测**：已补齐 5 个根 Workflow 分段计时（闭合 12 阶段）、Trigger 排队耗时指标与 `benchmark.yml`/`app.yml` 过载参数透传；P0 1,500/10,000 请求 @25 rps 全部 100% SUCCESS（12.66/s、9.68/s，Kafka 0 重启），`EXPLAIN` 实锤 `attachJobInstance` 及 `job_instance` 更新在 37 个分区上全扫；P1 四组 200 rps 单变量对照确认 `32/3000ms` 排队预算降延迟 64%、独立管理端口 `19081` 探针 31/31 UP（max 110.5 ms）、0 幽灵单；P2 批次 1 落地 `bizDate` 分区裁剪与后台重复键扫描降频（30s→5m），1,500 请求 A/B 速率由 12.66 升至 17.21/s、根 launch 由 498.2 降至 331.8 ms（含 20 条预热）。Docker `benchmark.yml` 同拓扑复测与生产多宿主容量仍待验收。见[2026-12-18 P0/P1/P2 实测](../../verifications/launch-capacity-p0-p1-p2-2026-12-18.md)、[10 万压测](../../verifications/load-test-10w-benchmark-2026-12-04.md)、[业务键基数对照](../../verifications/load-test-local-2026-11-15.md#2026-11-21-业务键基数校准补充)、[12/6 和 24/12 对照](../../verifications/load-test-local-2026-11-15.md#2026-11-21-launch-126-vs-2412-对照业务键基数-100)和[槽位微基准](../../verifications/load-test-local-2026-11-15.md#2026-11-21-workflow-多槽位准入优化)。 |
| **BF-20261122-01** | 根请求统计与 launch 重复写/读 | **2026-11-22 已实施，待压测验收**：根请求汇总改为按 `workflow_run` 关联并单列子 Job 与直接 Job 入口；子 Job 返回后只核验绑定，已绑定同实例不再 UPDATE；根准入事务内一次读取节点和边供校验、START 路由和冻结快照复用。定向单测 7/7、11/11、32/32、35/35，`spotless:check` 与全仓编译通过；隔离 PostgreSQL 复现旧汇总 `completed=0`，新汇总为 2 个根 / 2 个子 Job / 1 个直接 Job，并确认同值重复 UPDATE 产生新行版本、只读核验不产生。剩余：12/6、基数 100 同构建 A/B，比较每个成功 Job 的绑定写次数、根请求 p95、任务完成速率和排空时间。见[容量复核](../../audit/backend-capacity-analysis-2026-11-22.md) |
| **BF-20261119-01** | 单 PostgreSQL 的 10w 拐点 | 2026-11-19 Tier 0.5/0.6：32/40 + outbox 2 分片下 1w 全量收敛（avg 4.09 s / p95 15.33 s、0 拒绝、PG 3.2 核）；100k 注入完成但窗口内不可能收敛——默认槽位 1 时限 4–5.5 run/s，槽位 8 时 launch 管线限 11–12.6 run/s 且随积压退化到 4/s，PG 始终 <6/8 核、Worker 空闲。单租户吞吐 = min(槽位/run 时长, launch 并发/事务时长)，分片不改变单租户上限。2026-11-19 夜间 24 分区 / 12 consumer 对照反而把 launch 降到 3.3/s（栅栏查询 30 会话争用），已回滚；下一步是压缩 launch 事务而不是加并发。2026-11-20 追加两次负结果：24/12 并发（3.3 run/s）与 launch 消息按业务日分区（5.9 run/s）都低于 12/6 基线，原因是批次日结算栅栏同时被准入、节点派发与运行回报使用，是生命周期锁而不是准入锁；单纯改准入顺序无效。**2026-11-20 已实施栅栏共享锁改造**（V387，读者共享/写者独占）：launch p95 2,408→457 ms、`job_instance` p95 15.33→11.96 s、栅栏均值 417→2.5 ms。24/12 在业务键基数 100 的复核中仍低于 12/6。基数 1 的样本不能把退化归因于单 Worker 的 claim。单租户约 11–12 run/s 为当时的局部结果，后续见 BF-20261120-01。方案与判据见[栅栏共享锁改造](../../plans/batch-day-fence-shared-lock-2026-11-20.md)。见[压测记录](../../verifications/load-test-local-2026-11-15.md) |
| **BF-20261118-04** | 积压时单请求延迟 | `parallelism=8` 时 launch p95 585 ms、实例 p95 5.97 s；`parallelism=4` 延迟更低但排空更慢。可考虑按 `workflow_launch_wait` 深度自适应，当前不建议 |
| **BF-20261119-03** | 过载时 Trigger 返回 500 | 100k 压测收尾阶段 Trigger 平台连接池耗尽（`CannotGetJdbcConnectionException`），被通用异常处理映射为 500（501 次）；客户端无法区分可重试背压。**2026-11-21 已随 #1437 合入，当前主干 Full CI 通过**：`AbstractApiExceptionHandler` 增加 `DataAccessResourceFailureException` → 503 + `Retry-After: 5`（覆盖连接池耗尽；Orchestrator 的 `TransientDataAccessException` 分支不受影响）；新增 `AbstractApiExceptionHandlerTest` 2/2，Trigger 模块测试、`OrchestratorApiExceptionHandlerTest` 7/7 通过。见[压测记录](../../verifications/load-test-local-2026-11-15.md#2026-11-19-tier-06100k-注入与两个硬上限) |

### 已合入修复（供追溯，#1427）

- launch-wait 恢复按 `parallelism` 并发、终态补槽异步并按租户合并、单次只处理 `resume-batch-size`
- Worker 重启复活：`DECOMMISSIONED` 不再被翻译成 `DRAINING`；注册对无 `drain_started_at` 的终止态按新进程复活，运维 drain 保留

### Workflow 统计与 launch 写路径（2026-11-22）

2026-11-22 对 BF-20261120-01 的 1,500 请求 A/B 样本复核发现三项问题，均已在容量专项 PR 实施：端到端汇总改按根 Workflow 关联、子 Job 返回后只核验绑定、根准入事务复用一份图定义。定向单测、全仓编译与隔离 PostgreSQL 验证通过，压测收益待 BF-20261120-01 A/B。责任边界：统计口径归容量脚本与 Orchestrator；绑定与图读取归 Orchestrator launch 路径。见[容量复核](../../audit/backend-capacity-analysis-2026-11-22.md)。

| 编号 | 项 | 状态与剩余验收 |
|---|---|---|
| **BF-20261122-01 / P1** | 根请求统计漏计 | ✅ 已实施。旧 SQL 在纯 Workflow 样本返回 0；新 SQL 返回 2 个根、2 个子 Job、1 个直接 Job，跨租户、其他业务日和其他根运行均被排除。剩余 1,500 请求真实样本对账。 |
| **BF-20261122-02 / P1** | 子 Job 重复绑定 | ✅ 已实施。已绑定同实例不再 UPDATE，未绑定补绑，冲突与租户校验保留；单测 7/7。剩余每个成功 Job 的绑定写次数 A/B。 |
| **BF-20261122-03 / P2** | 根启动复用图定义 | ✅ 已实施。准入事务一次读取节点和边，校验、START 路由与冻结快照共用；图相关 Mapper 调用 6→2。剩余 JDBC 往返与 launch p95 A/B。 |

## 文件等待与入口扫描（2026-11-09）

**2026-11-10 当前状态**：新文件按 `arrival_channel_code` 精确匹配；有界扫描把列表位置写入租约，后续轮次继续向后发现。未确认的托管上传占位不再命中 WAIT。隔离 MinIO 已覆盖清单匹配后的扫描登记、指定渠道 WAIT 和 Import 成功路径。仍开放：真实云存储、多 JVM、默认扫描窗口、目标环境，以及托管上传的真实 API 与浏览器路径。

**2026-11-10 本地修复**：渠道编码无法映射为 `SFTP`、`API` 或 `UPLOAD` 时，原历史回退会匹配任意来源的同名文件。现已将回退限定为能够识别来源类型的渠道；`BANK-SFTP` 等无法映射的渠道只匹配精确渠道编码。Mapper 的 3 项 JUnit 测试通过（使用已有测试类路径独立运行），隔离 PostgreSQL 条件验证通过；在集成用例加入了不同来源的历史诱饵，但完整用例因 Kafka 容器启动超时未进入断言，仍需复验。可映射前缀（如 `sftp_bank`）仍按来源类型回退。详见[系统设计核查记录](../../plans/system-design-capacity-validation-plan-2026-11-09.md#当前进度与下一步)。

**2026-11-21 CI 复核**：[当前 Full CI 的编排作业](https://github.com/pinpols/file-batch-system/actions/runs/44897666339/job/136826682104)中，`FileArrivalPatternIntegrationTest` 9 项通过，0 跳过，包含精确渠道匹配和历史来源回退。真实云存储、多 JVM、默认扫描窗口和托管上传业务链按目标环境继续验收。

以下是 2026-11-09 立项时的判断，后续实现已经取代，不再作为当前缺陷：

- **渠道口径**：当时 `channelCode` 只按前缀映射来源类型。新记录现已改为精确渠道匹配，并保留可识别来源类型的历史回退。
- **扫描上界**：当时每轮只从对象列表起点取 200 项，第 201 项连续两轮看不到。现保存分页位置；`ImportIngressScannerPaginationTest` 覆盖占满一页后的新文件。本轮未重跑该测试。
- **未确认占位**：当时托管上传占位会被 FILE_ARRIVAL WAIT 匹配。现要求已确认到达；隔离 PostgreSQL 定向测试此前 20 项通过，本轮未重跑。

原始复现与方案见[核查报告](../../review/file-wait-trigger-review-2026-11-09.md)。

## P1-A Stage 1 迁移收尾（2026-11-08 收尾完成）

2026-11-08 复核时残留 62 个旧包生产文件（`console/web` 15、`console/mapper` 13、`console/service` 5、`domain.entity|param|query|command` 29）和 2 个 SecretVersion 契约；同日完成迁移：新增 `config` 为第 10 个有界上下文，旧包全部清空，`BoundedContextDependencyArchTest` 增加 `config` 与旧包守卫，豁免改为运行时 `BoundedContextExemption`（唯一豁免 `ConsoleQueryController`，P1-B/P1-C 拆分只读聚合）。逐类归属、残余与验证证据见 [计划 §8](../../plans/p1a-stage1-migration-plan-2026-05-30.md#8-2026-11-08-stage-1-收尾记录)。

## 2026-10-31：治理台账快照与当时的推进顺序（历史记录）

2026-10-26 治理记录、10 月 27 日审查和本索引里的编号不能按条数当成独立缺陷。以下保留当次云代理核查的事实和当时的建议顺序；当前进度以现行台账及代码为准。

`f3d5e400d3b5bd737124b57cf0a38e685432aab2` 仍能从 origin 取到，它不是普通功能提交。这是 2026-10-24 18:41（Asia/Shanghai）的 stash，说明为 `On feature/workflow-daily-integration: wip-baseline-snapshot`。父提交是 `ee01e9751`（tag `v1.0.0`）和 index 提交 `6221f01a7`。没有第三父提交，未跟踪文件不在这个对象里。核对时没有远程分支指向它。现已推到 `cursor/wdi-wip-baseline-snapshot-387a`，只用来钉住对象，不合并进 `main`。

相对 `v1.0.0`：工作区树 4100 个文件，+273635 / -37347；index 树 2173 个文件，+211810 / -9930；工作区相对 index 还有 2973 个文件差异。相对当时 `origin/main` 的差异是 2846 个文件、+122109 / -59896。这是快照和当时主干的差距。`main` 比该快照多 13 个提交，快照比 `main` 多上述 2 个 stash 提交。

文档里 2026-10-26 的工作树计数（暂存 1440、未暂存 939、未跟踪 91）是这份 HEAD 之后的未提交内容。当次云代理环境未找到这些后续内容、`fix/wdi-current` 分支或 `logs/verification/`；stash 树也不含 `logs/`。当次未能从该环境和当时的 origin 找回 10 月 29 日验证日志及后续未提交编辑，不代表其他本地工作树不存在。

随后顺序：

1. 证据落盘。验证日志进入 `logs/verification/<date>/<case>/` 或制品存储，路径写回台账。临时目录里的首红不再当作现存证据。
2. 敏感信息出口。先定统一脱敏层和出口契约测试，再改各出口。
3. 派发快照。先写完整性不变量和一组集成反例，再改绑定。
4. 批量日。先写语义规格，显式作业码与日历归属、取消和普通失败交错、共享文件跨作业历史口径这三项先定，再补 SIM。当次核查时 `scripts/sim/` 未找到 batch-day 入口。
5. 数值窄化与游标首屏。等上面三组的规格或守卫落地后再批量改。
6. 台账映射。编号复用不等于独立缺陷。补独立缺陷映射，并把“首红、复验待证”收成一次真实数据库回归矩阵。

## 当前差异审查清单

- **配置失效与在途任务 / 本地部分修复**：失效已完成后的旧查询回填及事务快照污染已修复，隔离 Redis、真实 PG 和同 JVM 双缓存/Worker 定向验证通过。Redis 局部写入失败及不可用期间提交后旧值未失效已真实复现；V372 和 Console 持久重试已在开发工作区实现，隔离 PG/Valkey 故障恢复及丢广播对账定向通过；独立主库账号的队列授权/撤销 SQL 已在隔离 PG 验证；Spring 分账号部署、独立进程、版本回退和混版仍待验证。缓存新增读取/回源、队列投递的容量影响未测。见[统一记录](../../review/frontend-backend-bug-review-2026-10-27.md#2026-11-01本地关键边界与前后端联验续查)。
- **跨账号认证 / 本地部分修复**：登录页误登出、旧会话异步结果及换发成功响应判断已修复；同源当前版本浏览器锁场景通过。同版 Chromium 已验证当前参与协调的双标签切账号及旧登出确认框；未参与锁的旧标签/客户端仍有真实 Cookie 乱序首红，OIDC、其他业务确认框和目标环境尚未关闭。见[统一记录](../../review/frontend-backend-bug-review-2026-10-27.md#2026-11-01本地关键边界与前后端联验续查)。
- **复制与作业包未知结果 / 已落地（2026-11-08 复核）**：租户复制、作业包创建和导入按原 HTTP 身份登记（`batch.config_batch_operation.request_identity_hash`），目标顺序和重复项保留在 `targets_json`；逐目标回执与目标写入同事务（`batch.config_batch_target_receipt`）。回查只读、不重放。缺回执为 UNKNOWN，不自动换键重试。不保存原请求正文，权限和旧 wire 未改。同账号、原请求租户、同标签刷新回查已有本地证据；混版、跨标签和目标环境未覆盖。见[回查结论](../../review/frontend-backend-bug-review-2026-10-27.md#2026-11-01本地关键边界与前后端联验续查)和[浏览器验证](../../review/frontend-backend-bug-review-2026-10-27.md#2026-11-02租户复制未知结果的真实浏览器验证)。

WDI 合并后已移除已有 Flyway 迁移有效 SQL 漂移的临时例外；PR、merge queue 与其他分支均恢复严格阻断，旧开关不能重新放行。版本连续性和迁移安全扫描继续执行。

安全扫描编排单测此前不属于主 reactor，PR 和 Full CI 又均显式跳过；现本地工作流改为执行，独立模块构建与入口失败传播已验证，远端 CI 尚待验证。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

`workflow-lint` 已补 Zizmor 配置及工具依赖的 PR/main 触发路径，本地路由正反例通过；远端事件触发与联网审计尚待验证。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

Import 暂存文件完整性待验证：已拦截缺失、异常空文件和记录数漂移，单分区 LOAD 位点已绑定文件 SHA-256 并拒绝内容变化后的续跑；同内容重建后通过隔离环境独立 Worker 进程中断与租约回收验证；摘要计算后文件被修改、其他故障交错、受控位点处置及额外读取的性能容量仍待验证。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

Import 自定义 LOAD 插件待核对：插件须确认整个分块，返回数不一致时已改为失败且不推进位点；已有外部插件须核实幂等重放时会确认已处理记录，且不能仅返回新增行数。内置插件正常导入、模拟部分确认的 Worker 到调度器未知结果保护及隔离数据库验证见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)，外部插件、真实跨进程和目标环境仍未验证。

导出分片验收覆盖：SIM Stage 3b/3c 已补读取产物并核对跨分片业务键无重无漏；本地模拟两场景接线及同总数的重复/遗漏反例通过，隔离 MinIO 对象读取和校验亦通过。两种内置插件的多分片现统一哈希，旧区间配置不再触发边界探测；两种插件的真实 PostgreSQL 反例及旧配置、多页回归通过。真实 SIM 与 Worker 产物、故障恢复和跨分片数据快照仍未验证；性能与容量后续验证，详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

业务库结构快照待判定：Import Worker 启动时写入 `biz_table_schema`，当前仓库未找到 Console 读取及基于快照的列存在性校验；须核实外部消费者及多业务库部署后决定保留、完善或退役。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

2026-10-31 已收敛[前后端记录](../../review/frontend-backend-bug-review-2026-10-27.md)中的简单变量重复判空，共 71 处、45 个生产文件。同一天继续收敛同一取值的重复判空：20 处 getter 只求值一次，10 处等价的 `isNotBlank` 组合已折叠。随后 16 个生产文件把检查通过后还会再用的访问器改为先绑定一次；接收方仍先短路。`catchUpBatchDay` 的请求作业码清洗已抽成独立方法，使该方法 NCSS 低于 60，并已刷新 Java 可读性快照。私有薄包装和前端包装候选仍保留。

2026-10-27 按用户反馈收缩范围，替代下节的全工程逐文件执行方式。**现按用户指令恢复第1项的定向核查，限制为已有修复及直接影响；只对发现问题的类运行验证，不恢复全仓逐文件扫描。** 历史问题、首红、验证记录及逐文件台账保留，不重置为已审，也不再以全部文件数作为本轮完成分母。

### 范围与停止边界

- **工作位置**：现有配对 `wdi-current/file-batch-system`、`wdi-current/batch-console`，分支均为 `fix/wdi-current`；后端 HEAD `f3d5e400d3b5bd737124b57cf0a38e685432aab2`，前端 HEAD `662d254e2f8b97f93021de548815470d2291c997`。保留已有暂存、未暂存及未跟踪内容，不提交，不新建分支或工作树。
- **比较依据**：只读参考配对 `workflow-daily-integration` 工作树的实际内容，后端 HEAD `ee01e97515b04fd167ed17977535ec5cab8572f8`，前端 HEAD `662d254e2f8b97f93021de548815470d2291c997`。两边参考树均有未提交内容，不能用 HEAD 差异代替内容差异，也不沿用历史“177个文件”。恢复执行时先固定比较内容摘要，纳入相关未跟踪源码；原始差异数量不等于 Bug 数或必审工作量。
- **本轮必审**：已有 Bug 修复及其直接影响，先以[前后端统一报告](../../review/frontend-backend-bug-review-2026-10-27.md)为问题入口，按实际依赖引用更早证据；核对这些修复在当前源码中是否仍成立。累计历史功能差异只用于判定来源，不自动全部纳入本轮。
- **审查单位**：具体改动的方法、SQL、接口行为、配置或用户交互。读取能解释该改动的上下文和直接调用方，到已有且已核实的稳定契约即停止；只有证据表明契约受破坏或当前修复无法验收时才扩展。
- **不自动扩展**：全仓逐文件通读、规约治理、架构重构、全站美观审查、全部 SDK/数据库/部署环境重验、新技能或新门禁。范围外问题保留独立待办，不因发现候选就扩大本轮完成条件。

### 六项执行清单

本次核对原14项读取快照，未发现新增确认Bug，未跑业务测试；收尾13项内容未再变化，1份测试并发新增用例，另3项新来源变化独立登记。后续项目按实际影响安排，不自动展开全部范围。

| 顺序 | 检查项 | 具体检查与完成依据 | 当前状态 |
|---|---|---|---|
| 1 | 已有修复与证据核对 | 原14项指定风险片段核对及后续四项变化见[统一报告](../../review/frontend-backend-bug-review-2026-10-27.md)；未将文件全文标为已审，旧运行结果仍限原快照 | 原14项及后续四项已定向核查；后续源码变化需按实际影响重新判断 |
| 2 | 后端修复正确性 | 仅沿本轮修复核对输入/目标、状态与副作用；按实际涉及范围检查租户权限、事务/CAS、幂等重试、租约和资源关闭。明确正常路径与关键失败路径，不巡视无关模块 | 待执行 |
| 3 | 前端修复与直接消费者 | 仅检查对应组件、API和共享状态的目标归属、迟到响应、重复提交、错误及权限反馈；运行资源修复核对直接路由和缓存行为。契约变化才追生成类型及后端，不默认全站浏览器巡检 | 待执行 |
| 4 | 数据、配置、SDK及脚本的条件检查 | 本轮修复涉及 SQL/迁移才检查查询口径、约束及部署兼容；涉及配置才检查实际绑定和生效来源；涉及协议/传输才检查受影响 SDK；涉及脚本才检查退出码、转义、配置和环境适配。每项须记录涉及或不涉及及依据 | 待执行 |
| 5 | 整理改动的语义核对 | 仅处理本轮修复夹带的整理及会影响其结论的共享改动。纯注释/格式按批核对；FQN/import、局部变量或条件提取、判空和DTO映射须确认符号绑定、求值次数/顺序、短路、副作用及异常/序列化语义，不能直接归为无风险 | 待执行 |
| 6 | 必要回归与文档收口 | 先复用适用源码与环境前提未变化的既有结果；新增或受影响行为采用能区分错误的最小验证，SQL/事务/CAS需要真实数据库证据，配置需要实际绑定证据，前端按组件/HTTP/浏览器风险选择层级。修复集中完成后运行必要的受影响回归，不逐文件重复编译或全量测试；结论回写原报告 | 待执行 |

### 候选问题和完成条件

- URI查询/片段敏感信息、JDBC覆盖与自定义连接工厂、验证器计量异常隔离、Nginx Host/端口/OIDC及访问日志查询信息，均保留为**待判定与本轮修复关系的候选**。能给出本轮改动位置、具体失效路径和影响的才纳入；无关存量风险另记待办，不直接认定 Bug 或阻塞本轮。
- 每个纳入的改动点给出“无行为变化及依据 / 语义已核对 / 确认问题已修复并验证 / 未验证及原因”。实际执行时按这些改动点报告进度，不把已读片段、工具绿灯或整文件哈希相同单独当作通过。
- 本轮完成指纳入项已有结论、相关确认问题关闭、必要验证与未验证边界清楚。范围外待办独立列出；本轮完成不宣称全工程逐文件审核、完整CI或发布验收完成。

## 前后端全工程逐文件 Bug 续审（2026-10-26）

> **历史执行口径，已于2026-10-27停止并由[当前差异审查清单](#当前差异审查清单)替代。** 下文的文件分母、覆盖状态及“下一步”仅保留当时计划与证据，不再作为当前执行指令；没有将未审项改为已审。

- **原始目标**：补齐前后端全工程逐文件代码 Bug / 运行风险审查，确认问题直接修复、验证并留文档；不以规约修改代替 Bug 审查。
- **范围与基线**：现有配对 `fix/wdi-current` 工作树，后端 HEAD `f3d5e400d`、前端 `662d254`；保留暂存/未暂存/未跟踪改动，不新建工作树或分支，不提交/发布。生产、测试、SDK、SQL/Flyway、脚本及运行配置均纳入。
- **分母**：Git tracked + 未跟踪自有代码/配置；初始后端 6,328、前端 1,205，当前为 6,430 / 1,265。新增Boot连接信息绑定测试和Nginx HTTP回归，各计入一份来源。补入60/8份扩展名过滤遗漏的文本配置、注册、测试/摘要和治理资产（含本批4份新来源）；辅助文本显式纳入但不计已审。本批补齐原盘点漏掉的无后缀脚本、环境文件、Dockerfile 变体、模板、锁文件、HTML/CSS 和工具配置；缩略图不计代码。退役的 7 份 Trigger 日切专用来源在原报告保留路径及摘要，新增入口继续计入。排除文档/技能、依赖、构建和 IDE 产物；盘点不计语义审查。
- **权威进度**：[后端逐文件清单](../../review/backend-bug-file-coverage-2026-10-26.csv)、[前端逐文件清单](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-10-26-frontend-bug-file-coverage.csv)。每项保留内容摘要、状态和证据；文件变化使旧证据待复核。前轮 9+9 闭环保留其原日期报告，不自动销项所有文件。
- **验收**：审查必须追输入/目标、状态/副作用、事务/并发/重试和必要消费者；确认 Bug 有最小可区分的失败/成功回归。静态初筛、人工语义审查、真实依赖验证和环境未验分别标记。
- **停止前进度**：原全工程逐文件任务未完成，现已暂停并更换执行口径。原九项之后，确认后端 BUG-20261026-10..21、前端 FE-BUG-10..47，均有修复及分层证据；不与另一份规约治理报告中同编号的缺陷项混为同一计数。新增配置同步原命令恢复、目标身份、外部事件数字冻结集合重投和旧初始化未知提交/目标/结果及面板异步写入边界修复；26日配置关联 91 项通过（真实 PostgreSQL 21 项），事件接纳关联 36 项通过（真实 API Key/HTTP/PG 2 项），两批范围分别保留。26日结束前端本地 226 文件 / 1,389 用例、生产构建及受影响文件 lint/类型/i18n 通过；此前整仓 lint、文档、Changelog、432 路由及 API 漂移记录仍按原来源快照使用。Java 受影响 reactor Spotless 复查通过。较早 21:01 的全后端 17 模块生产/测试编译仅为当时快照，不沿用为当前全工程证据。所有首红、工具参数错误和共享来源变化均保留，不将局部验证写成发布或真实浏览器验收。
- **2026-10-27续审**：配置身份阶段确认后端八组问题，140项通过，其中真实PG61项；后续新增执行池强停Future与迟到心跳注册身份两项修复。随后修复回报领取CAS、不同执行互覆盖及后端身份语言问题，共十三项；V360按ADR-048只用于全新数据库，旧存储拒绝且保留。Worker Core当前全模块397项、全新PG迁移4项通过，上游755项通过、5项环境条件跳过（多分片2、外部S3活体3），两批范围分别保留。前端FE-BUG-41..47处理复制及作业包/向导的异步、关联选项、步骤和管理员契约边界；最新227文件/1,417项、生产构建、受影响lint及类型漂移通过。前端批次仅同步后端API说明，Worker批次只改本地生命周期，不增加API/SDK结构。维护预览继续服从服务端POST冻结契约。当日[审查](../../review/frontend-backend-bug-review-2026-10-27.md#backend-review-record)、[验证](../../review/frontend-backend-bug-review-2026-10-27.md#backend-validation-record)及[配对记录](../../review/frontend-backend-bug-review-2026-10-27.md#frontend-review-record)独立留档，26日原证据保留。
- **本批后续**：后端确认14..16号资源身份、可空致命错误码与Redis实际连接信息三项修复，13号语言根因扩展到对象存储/Quota。最新Worker Core402项、上游783项通过/5环境跳过；配额真实PG12、真实Redis6和守卫7项通过，独立批次不重复加总。Pipeline语言候选由两个反例排除，未机械修改。前端FE-BUG-48修复缺失静态制品返回SPA200；真实Nginx15个HTTP子场景全通过，未称为真实鉴权/浏览器或完整镜像验收。维护现有切换手册、ADR-030、配置读取说明、部署/测试指南和当日证据。
- **覆盖进度**：后端206已审、72部分审查、6,138待审、14待复核（共6,430）；前端102已审、38部分审查、1,125待审（共1,265）。已审按内容摘要固定；部分只覆盖记录的调用/SQL片段。14项并发变化来源保留旧摘要并待复核，未沿用旧通过结论。
- **门禁状态**：上段单列的 3 个方法名现已修正，原测试体保留，相关 3 项测试及全局命名守卫通过；原失败证据留在日期验证记录。最新完整检查结果以该记录为准。
- **原下一步（已停止，保留历史）**：继续未审生产模块及其测试/SQL/脚本/配置；追查各配置类别字段及目标环境保留、旧初始化/复制未知结果恢复、作业包完整字段映射和未审动作、Trigger接纳/归档查询契约，以及五类Worker完整执行/传输/共享关闭与SDK/脚本边界。源目标重合、源版本和当前已复现的身份问题本批修复；不将本轮验证替代SDK/迁移/脚本及全部文件审查，真实浏览器/目标环境另验。


## 后端代码规约与仓库卫生复扫（2026-10-26）

WDI 前后端阶段性交付的分支基线、未跟踪迁移及契约依赖见 [PR 交付准备](../../plans/wdi-pr-delivery-readiness-2026-10-30.md)；前端 PR 默认需要先能读取配对后端分支，否则回退 main 与当前生成类型不一致。该清单不代表全部治理完成或授权提交。

初轮问题和首次失败证据见[审计记录](../../audit/backend-code-convention-hygiene-scan-2026-10-26.md)，当前 25 包范围及后续未验项见[全仓治理进度](../../audit/backend-25-package-governance-2026-10-26.md)。下列 10 项已在本地修复并完成对应定向验证，未提交、未发布；不自动定性为系统 Bug，也不代表 25 包全部关闭。

本轮按 SQL 分离约定整理 9 个测试文件的 94 处 JDBC/Statement 直接 SQL，语句与参数不变；代表性数据库、SDK 和本地 Worker 测试 20 项通过。常见 Java JDBC 直接字面量及 MyBatis SQL 注解检索无源码命中，动态拼接、其他语言及未列调用形式不在该结论内。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

2026-10-26 晚间全 reactor `./mvnw -q test -fae` 退出 1；SDK、Export、Console 的已定位失败分别修正并完成定向验证，Console 两类可读性规约守卫也已定向通过。Trigger 日切所有权及 Mapper 失败已有后续定向通过，Quartz 两项应用上下文重启和暂停/停用恢复历史失败在 2026-10-30 定向复验 4/4 通过；其余失败及完整 reactor 仍待复核。失败模块、首红与定向结果见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)；不得将定向结果写作全仓通过。

2026-10-30 当前工作树根 reactor 的 `./mvnw -ntp -DskipTests test` 增量编译 17 个模块成功，日志 `/tmp/wdi-reactor-compile-current-20261030.log`；部分产物复用，测试未执行，独立 `security-scan` 不在该 reactor。完整测试和远端 CI 仍开放。

等待分片扫描首批阻塞导致后续租户饥饿按 BUG-20261028-21 修复；跨调度器共享水位已按 BUG-20261028-22 落地并验证同库实例切换及数据库 CAS。持续新增阻止回绕按 BUG-20261028-23 修复；游标提交后的同 JVM 注入中断和回绕恢复已定向验证，独立进程强杀、频繁 leader 切换、大规模积压和真实公平负载仍需验证。

Worker 新建 Pipeline 与父 Job 归档的竞争已按 BUG-20261029-PIPELINE-ARCHIVE-FENCE 增加父行引用锁并以两连接验证；补偿命令新增关联的归档竞争及失败审计已按 BUG-20261029-COMPENSATION-ARCHIVE 修复并定向验证。其他弱引用、真实多进程锁交错及目标环境仍待核验。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

血缘证据和文件详情、派发列表、回执别名中的已识别凭据分别按 BUG-20261029-LINEAGE-SENSITIVE-EVIDENCE / FILE-QUERY-SENSITIVE 在响应边界脱敏，真实 PostgreSQL 与 HTTP 已定向验证，原始库值及上传下载路径保留；其他读取入口、真实权限和目标环境仍待核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

血缘文件和投递证据已按 BUG-20261029-LINEAGE-MIXED-FILES / BUG-20261029-LINEAGE-MIXED-DISPATCH 合并冷热记录并定向验证；Pipeline 列表在恢复或异常状态下的回查，以及共享文件冷副本版本语义仍需核查；归档投递引用热 Pipeline 的 Mapper 租户隔离场景已定向验证。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

归档冷热冲突：Job 实例和任务已按 BUG-20261029-ARCHIVE-COLD-CONFLICT 增加复制后核对并定向验证；分区、步骤、Pipeline、Workflow、日志和补偿的复制后核对已按 BUG-20261029-ARCHIVE-TREE-CONFLICT 补齐；现有子行并发更新已按 BUG-20261029-ARCHIVE-CHILD-UPDATE-RACE 加锁并定向验证；新增关联、共享文件和目标环境仍待验证，不能关闭归档完整性缺口。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

演练重试在异常载荷或父作业、任务、载荷标记不一致时已按 BUG-20261029-RETRY-DRYRUN-PAYLOAD 阻止并回滚；合法重试的真实 Atomic Worker 验证未向 HTTP 目标发请求；受影响的租约回收、死信补偿、文件重派已定向回归，异常载荷的租约回收回滚并保留过期租约。异常数据来自隔离数据库夹具，实际生产来源及目标环境仍待核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

任务超时旧候选误取消新尝试已按 BUG-20261029-TASK-TIMEOUT-STALE 增加版本及当前超时条件复核；隔离数据库反例和定向回归通过，真实跨进程回收与目标环境仍待验证。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

文件重派的复位检查、未知外部结果阻断、重复事件身份和多任务错选已按 BUG-20261029-FILE-REDISPATCH-GUARDS / IDENTITY / TARGET 修复并定向验证；已知失败重派经实际 Outbox、Kafka 和 Worker 本地渠道闭环验证；非失败及未知结果的投递记录受数据库条件阻断。单任务缺少文件关联或任务载荷的文件、渠道与投递记录不一致时返回状态冲突并保留原数据；同文件多渠道任务现按文件与实际渠道确定唯一目标，并完成数据库及本地真实 Worker 定向验证；远端渠道和目标环境仍需核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

在途作业硬超时错误读取当前定义的问题已按 BUG-20261029-JOB-TIMEOUT-FROZEN 修复为使用实例冻结策略，并在终结时复核；本地真实数据库及 Worker 定向通过，目标环境仍待验证。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

死信自动重放中暂停项占满扫描批次已按 BUG-20261029-DEAD-LETTER-PAUSED-STARVATION 定向修复；暂停恢复、父终态、来源缺失与非分区来源分别验证，独立进程并发及目标环境仍待验证。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。

等待分片跨批次正式/演练排序已按 BUG-20261028-25 修复为每轮正式阶段先于演练阶段；演练阶段中新到的正式候选进入下一轮，真实混合负载下等待时间、Worker 物理容量和目标环境仍需验证。

等待分片公平分在极端加分配置下可能溢出，非正步长回退也与声明不符，已按 BUG-20261028-24 定向修复；目标负载及全局公平性仍待验。

Workflow 暂停时等待分片误释放已按 BUG-20261028-20 定向修复；全局等待候选查询已完成 10 万条合成数据的单机计划和结果核对，详见治理记录；完整 schema、真实积压/租户分布、并发、RLS 和目标环境延迟及调度公平性仍待核验。

后续 reactor 重跑因共享工作树的并行构建而中断（退出 143）；Trigger misfire 13 项、Orchestrator 咨询锁 2 项、束到达并发 7 项及其他定向失败已逐项处理和验证。待共享源码与构建产物稳定后重跑受影响模块和完整 reactor；定向通过不销掉 25 包逐文件审查缺口。

| ID / 优先级 | 初轮发现 | 当前本地处理与验证 |
|---|---|---|
| CONV-20261026-01 / P2 | Orchestrator 持久等待查询 Controller、Service、Mapper；PMD 4 处参数违规 | 已改具名 Query/Filter 并同步 XML；全 reactor PMD、真实 PG/Flyway V359 Mapper 与 Controller 定向测试通过 |
| CONV-20261026-02 / P2 | Console 文件上传和维护告警、Orchestrator 文件治理；新增生产判空 18 处 | 已按原短路位置改用 `EmptyChecks`；守卫及对应定向测试通过 |
| CONV-20261026-03 / P3 | Console 固定投影集成测试；Spotless 1 文件 | 已按 formatter 修正；全 reactor `spotless:check` 通过，另两份同期 WIP 文件的格式失败也已处理 |
| CONV-20261026-04 / P2 | 规约 §19.2 允许 Spring 配置类不写 Javadoc，但 Java 文档守卫强制要求；当前有 1 类被拦 | 已统一规约与现有守卫口径，为 Kafka 命名空间配置类补 WHY 注释；Javadoc 守卫通过 |
| CONV-20261026-05 / P3 | Console 作业执行查询新 Service；复杂职责缺类级 WHY 说明，18 位置参数响应构造难核对 | 已补职责/事实边界说明，响应改具名 Builder；相关 Service 测试通过 |
| CONV-20261026-06 / P2 | 两份新增 Console 测试共 6 个字段直接 `mock(...)`，违反测试规约 §14.2 | 已改 `MockitoExtension` 声明式 Mock，移除 strictness 发现的无用 stub；两类测试通过 |
| CONV-20261026-07 / P3 | 新增测试的 INVALID_ARGUMENT/NOT_FOUND 负例仅断言 `RuntimeException` | 已独立断言 `BizException.code/messageKey/args`，负例通过 |
| CONV-20261026-08 / P2 | 持久等待查询新增 Mapper 只有 XML 解析测试和 Mock Service 测试 | 已增真实 PG Mapper 集成测试，覆盖两来源、绑定、筛选、分页/计数及跨租户查询隔离并通过 |
| CONV-20261026-09 / P3 | Worker 执行包装器直接读取续租间隔，与已有 `WorkerLeaseProperties` 分离；批量报告测试未响应新的执行起点确认请求 | 续租间隔纳入类型化配置并在启动期校验正数；测试服务补执行起点续租响应和请求断言。先失败后通过，5 个相关测试类合计 70 项及 Worker core PMD/Spotless 通过 |
| CONV-20261026-10 / P3 | 文件治理三种具名 Mapper 投影经 Repository 转固定键 Map，又在 Service 转回记录 | Repository/Service 改为记录直传；40 项 Service、3 项租户引用测试及真实 PostgreSQL/Flyway V359 具名映射与租户隔离测试通过。细节见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项) |

## 后端 Bug 专项审查整改（2026-10-26）

**初轮 9/9 项本地修复完成**, 未提交或部署。原[审查报告](../../review/backend-bug-review-2026-10-26.md)保留旧实现证据,
当前代码、先失败后通过、实际命令及环境边界见[整改验证记录](../../verifications/backend-bug-remediation-2026-10-26.md)。
Java 定向 87 项、readiness 双服务 2 项通过; Python 502 通过/2 个默认环境门控跳过且本轮独立 Kafka 冒烟 1 项通过;
Go 三包及实际 Kafka 模块 race 回归通过, Helm 双 Release 2 项通过。全工程测试、外部网络矩阵与目标环境发布验收未运行。

| ID / 优先级 | 修复 / 责任边界 | 当前证据 |
|---|---|---|
| CONV-20261030-SQUAWK-SCOPE / 本地修复 | 纯注释变更的历史迁移被连同新增迁移误送至 Squawk | 真实 Squawk 隔离反例先红后绿；新增危险 SQL 和已有有效 SQL 改动仍被扫描，当前工作树 137 项扫描通过。详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| CONV-20261030-FLYWAY-GAP-GATE / 本地修复 | Flyway 静态守卫遇到版本缺号只警告仍返回通过，与连续版本约定不符 | V1/V3 及缺 V1 反例先红；修复后缺号与重复被拒、连续版本通过，当前 V1–V371 静态检查通过。未重复空库迁移测试；详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| BUG-20261030-DAST-SUMMARY-SECRET / 本地修复 | 认证 DAST 失败时汇总命令包含认证头值 | 受控扫描进程失败反例先红；修复后失败及演练结果隐藏认证配置，进程仍收到原值。扫描器自身输出及进程参数仍需按敏感信息控制访问；详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| BUG-20261030-SPARK-LOCAL-PREFIX / 本地修复 | Spark 本地资源通过 `..` 越出允许目录仍通过前缀校验 | 受控提交进程读取目录外文件的反例先红，修复后阻止；保留已允许目录内路径。符号链接及远端 URI 存储端解析未由本次证明；详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| BUG-20261030-STOREDPROC-SCHEMA / 本地修复 | 自动提交时未限定的存储过程名可能执行连接搜索路径中不在允许 schema 的同名过程 | 隔离 PostgreSQL 反例实际写入错误过程的标记，修复后执行允许 schema 的过程；相关 35 项通过，其中数据库集成 11 项。过程内部未限定对象的解析在自动提交模式仍取决于数据库会话配置；详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| BUG-20261030-SAST-EXIT / 本地修复 | 本地安全扫描汇总仅以 Semgrep 退出码判断成功，默认命中规则也可能退出 0 | 单次扫描保留完整报告，按报告级别及扫描错误判定汇总；受控测试与打包后的真实 Semgrep 干净/命中样本通过。独立模块 Spotless 与 PMD 已复验通过；完整仓库 SAST 的解析警告仍待处理，详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| BUG-20261030-NOTIFICATION-LOG-UI / 本地修复 | 通知投递日志页面展示和筛选使用错误字段 | 组件反例先红后绿；渠道编码、尝试次数和错误摘要按实际响应显示，组件及 API 适配测试通过。真实浏览器与后端同次联验未执行；详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| BUG-20261030-NOTIFICATION-JSONB-MASK / 本地修复 | 通知投递日志的 JSONB 文本未按对象遮罩，模拟凭据会随响应返回 | 修复后对象、数组和空参数验证通过；真实 PostgreSQL 与 HTTP 验证响应遮罩及查询租户过滤，载荷原值保留。测试认证旁路；真实浏览器、生产权限及现有规则未识别的秘密仍未验证；详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| BUG-20261030-ATOMIC-OUTPUT / 部分验证 | Atomic 执行成功结果未传入任务报告和 Workflow 节点输出 | 成功输出已进入报告，PostgreSQL JSON/JSONB 和整数数组的序列化已在真实数据库验证，真实 Worker→Workflow 的 JSONB 端到端验证通过。HTTP 失败后 SQLite 发件箱补报保留嵌套输出；本轮引入的步骤详情 HTTP JSON 正文凭据回显已修复并定向验证。其他 JDBC 类型、自定义插件输出、其他报告故障与生产访问边界仍待验证；详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。 |
| BUG-20261028-EXPORT-MIXED-SPLIT / 本地修复 | 多分片独立范围探测与回退可能产生重叠 | 已按用户决定将两种内置插件统一为哈希；两种插件真实 PostgreSQL 的旧配置、探测拦截及无重无漏反例通过。真实 Worker/SIM 故障恢复、跨分片数据快照和目标容量仍未验证；未来范围优化须使用共享计划，详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261026-01 / P1 | 空租约释放熔断 / Worker Core | 真实 SQLite 发件箱补报恢复, 不依赖新任务 |
| BUG-20261026-02 / P1 | 保留背压记录 / Go SDK | 真实 Kafka 单并发三消息完整执行回报, race 通过 |
| BUG-20261026-03 / P1 | CLAIM 确认后提交 / Python SDK | 认领失败不提交且 seek 原位, SDK 回归与真实 Kafka 冒烟 |
| BUG-20261026-04 / P1 | 冷热事实联合 / Orchestrator 监控 | PostgreSQL 中按时归档不误报、迟启动/迟完成与 dry-run 反例 |
| BUG-20261026-05 / P2 | ServiceMonitor 限定 Release / Helm | 双 Release 实际选择集合与维护范围回归 |
| BUG-20261026-06 / P2 | 受控 HTTP 有限超时 / Orchestrator 与 Trigger | 挂起超时后下次恢复、状态兼容及双服务 E2E |
| BUG-20261026-07 / P2 | 探测水位轮转 / Orchestrator | PostgreSQL 第 101 条在下一轮恢复; V359 已在测试库迁移 |
| BUG-20261026-08 / P2 | 禁用渠道拒发 / Console 通知 | sender 零调用、无成功回执, DISABLED 与真实失败语义分开 |
| BUG-20261026-09 / P2 | description 纳入 CAS / Console 配置包 | 实际 apply 后字段、版本与统计一致 |
| BUG-20261026-10 / P2 | 非空损坏游标拒绝查询 / Console 操作审计 | 两类负例先失败后通过；稳定 `INVALID_ARGUMENT`，Mapper 未查询；空游标仍表示第一页。细节见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项) |
| BUG-20261026-11 / P2 | 渠道探针并发阻塞时逐个等待 5 秒导致整轮时间累加 / Worker Dispatch | 8 个阻塞探针加第 9 项的测试旧实现先超时失败；现按线程池容量分批、共享截止时间，8 项超时只计 8 次。4 项单测、9 项真实 PG 集成测试及模块 PMD/Spotless 通过；网络 I/O 不响应中断的目标环境故障注入待验。细节见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项) |
| BUG-20261026-12 / P1 | 渠道探针、派发及阶段结果可能输出凭据 / Worker Dispatch、Import、Export、Process、Atomic、DLQ | 探针与 OSS 的 20 项、渠道结果的 17 项、网关日志的 16 项、Dispatch 阶段的 23 项、Import/Export/Process 阶段的 41 项测试分别通过；Import 收尾日志 9 项通过；Atomic 步骤边界 Core 12 项/公共工具 5 项、模板基类 7 项、五类具体执行器 119 项、方言状态服务 6 项、HTTP dry-run 2 项，以及 Shell/Spark/Console 参数拒入相关 59 项定向通过；DLQ `errorMessage` 发布边界 7 项、Worker 单条/批量消费器 38 项通过。关键凭据负例先红后绿，消费器 DLQ 发布失败与整批兜底另有绿色回归。其它结果构造、Job 定义等上游参数持久化、无标记秘密值、Spark 实际成功的输出 URI、DLQ 原始消息载荷、其它日志入口、存量日志/数据库历史值和真实协议故障注入仍待核查；Shell 配置前端提交前提示已补纯逻辑验证，真实浏览器尚待重验；见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项) |
| BUG-20261029-BATCHDAY-AUTO-PREVALIDATE / P2 | 自动批量补跑先提交前项，后续目标无效才失败 | 负例先红；整批目标先校验，合法批次保持顺序和逐项幂等键，服务测试 7/7。远程部分失败、人工审批和显式作业日历规则仍待核查；见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-BATCHDAY-NONE-CATCHUP / P2 | 批日历 NONE 策略仍误创建补跑审批 | 负例先红；服务测试 5/5、真实 PG 日历读取 1/1；真实 HTTP/PG 验证中英文 409 且无审批和触发持久副作用 1/1。安全旁路、远程认证及目标环境待验，见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| OPEN-20261030-BATCHDAY-REJECTED-BEFORE-PREPARE / P2 | 批量日补跑在建档前被拒绝后恢复 | 本地已实现管理员显式放弃围栏：V370 与首次冻结竞争同一唯一键，只有 `ABANDONED` 可确认清除原键；已有批次保持原状态。隔离 PG 并发、认证 HTTP 拒绝→围栏→同键拒绝、组件状态和迁移清单已验证；真实浏览器跨服务、崩溃与多实例故障仍待验证，详见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-BATCHDAY-MANUAL-IDENTITY / P2 | 批日人工审批载荷遗漏日历，执行快照无法计入批日 | 负例先红；审批载荷和批准后的触发参数保留批日历及作业，完整载荷绑定阻止篡改。真实服务与 PG 的本地组合验证审批前后计数 0→1；远程审批、触发客户端及 HTTP 联合链路待验，见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-BATCHDAY-CATCHUP-SUMMARY / P2 | Workflow 批日补跑请求无 Job code 导致作业汇总漏计 | 真实 PG 负例先红；按批日快照与自动恢复去重键计数并隔离日历、演练和状态。真实 PG 6/6、Mapper 契约 4/4；批日人工审批身份按上项补齐，通用人工审批不归属批日，真实联合链路待验；见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-FROZEN-CALENDAR-REPLAY / P1 | 批日统计及恢复依赖当前定义日历，演练实例可进入重放或自动补跑 | 三项真实 PG 负例先红；批日读取使用实例冻结日历，来源和恢复扫描排除演练。真实 PG 7/7、Mapper 契约 8/8，PMD 通过；目标环境及空日历历史数据边界见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-DRY-DISPATCH-CATCHUP / P1 | 演练派发拒绝记为正式失败并进入默认补跑候选 | 两项真实 PG 负例先红；收口按实例演练标记写终态，候选明确排除演练。真实 PG 4/4、Mapper 契约 3/3，目标模块 PMD 通过；完整派发、HTTP 权限和存量边界见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| CONV-20261029-ALERT-STATUS-CONTRACT / P3 | 告警恢复 SQL 三处作业终态分类缺少独立枚举对照 | 新增 Mapper XML 契约测试 1/1，三处均与 `JobInstanceStatus.terminalCodes()` 一致；未改 SQL。真实数据库及其它 Mapper 范围见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-CONTENT-JSON-PARSER-LIMIT / P1 | JSON 解析深度超限时退回文本规则而回显敏感字段 | 1100 层负例先红；解析器资源限制异常返回合法 JSON 掩码。组合测试 41/41，补充字符串包裹形式 1/1；其他损坏输入、目标环境及存量数据边界见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-NESTED-JSON-CONTENT / P1 | 历史 JSONB 字符串内嵌的 JSON 未按严格规则脱敏 | 负例先红；递归遮蔽内嵌结构并限制处理深度，相关测试 40/40，真实 PG 回读 1/1。未改写历史数据；损坏 JSON、认证和目标环境限制见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-IMPORT-MASKED-OUTPUT / P1 | Import 坏记录开启脱敏后 JSON 对象丢失结构，错误文件仍输出原始内容 | 真实 PG 和本地对象存储负例先红；两个出口共用模板策略并保留结构，校验问题预处理同步修复。相关测试 41/41，含最小 schema PG、本地文件存储及关闭规则、dry-run；目标环境和既存数据待核查，见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-JSON-CONTENT-MASK / P1 | 严格内容脱敏未遮蔽 JSON 字段姓名和地址 | 负例先红；公共工具按 JSON 结构递归遮蔽，Console JSONB 和 Import 坏记录均覆盖。相关组合测试 36/36，补充文本回退 1/1、真实 PG 1/1；识别范围和目标环境限制见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-FILE-ERROR-CONTENT-POLICY / P1 | 文件错误记录本地化和未指定文件 ID 的列表绕过内容脱敏 | 两项负例先红；按文件获取策略，并在本地化后遮蔽消息。模拟 Mapper 测试使用真实本地化渲染器 6/6；真实 PG、Mapper 和渲染器验证两文件各自模板 1/1。权限、缺失模板及容量边界见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261029-FILE-PIPELINE-SENSITIVE / P1 | 文件流水线步骤摘要及本地化错误消息回显凭据 | 真实 PG/HTTP 负例先红；响应按可识别凭据规则脱敏，原始记录保留模板策略。相关 Surefire 报告 9/9，进程最终退出码未保留；PMD、前端生成类型漂移检查通过。认证、浏览器、未识别秘密及目标环境仍待核查；详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-02 / P1 | Console 步骤摘要的内嵌 `taskPayload` 字符串回显密码 | 响应测试在旧实现先红并读到 `probe-secret`；步骤查询映射改为遮蔽内嵌 JSON，损坏载荷整字段遮蔽。定向 2/2 通过；前端字段结构不变，真实浏览器和其他回查出口仍待核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-03 / P1 | Trigger Outbox 发布失败日志与 `last_error` 回显异常中的凭据 | 模拟 `token=probe-secret` 的负例先在日志和入库参数中读到原值；现日志与持久化失败原因分别使用安全摘要和文本净化。此前 Trigger 单测 19/19、真实依赖集成 4/4、Trigger/Console PMD/Spotless 通过；异步发布失败进入重试的新增方法单独 1/1 通过，触及文件 Spotless 通过，未重复成功范围。无标记秘密值及目标环境留存仍待核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-04 / P1 | Console 步骤摘要的内嵌 Worker JSON `resultSummary` 回显凭据 | 响应用例先红读到 `worker-secret`；现解析结构化摘要并遮蔽，损坏 JSON 整字段遮蔽、普通文字不变。新增两方法 2/2，受影响的既有 `taskPayload` 两方法 2/2，步骤列表直接敏感键 1/1；Console PMD、触及文件 Spotless 及相关静态检查通过。本地已识别 JSON 键名范围外及浏览器/目标环境仍待核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-05 / P1 | Webhook 非成功响应正文写入日志并向租户用户回显凭据 | 本地 HTTP 503 与历史行 DTO 两项先红；写入先做 NFKC 规范化再净化；读取旧 HTML 实体时解码、规范化、净化、重新转义，全角 `ｔｏｋｅｎ` 绕过先红后绿。新增正文用例及 HTML 安全断言通过，受影响的既有 SSRF/载荷三方法 3/3 通过；已存原值未清洗，未识别秘密和目标环境仍待核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-06 / P1 | 通知中心发送器失败摘要写入 `notification_delivery_log.error_message` 并回显凭据 | 写入及 Map/行投影读取负例先红后绿；写入前解码、规范化、遮蔽再截断，读取历史值重新遮蔽并转义。新增两方法、受影响既有三方法及空值/HTML 断言均定向通过；Console PMD/Spotless 与相关静态检查通过。既存原值未改写、未识别秘密和目标环境仍待核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-07 / P1 | Alertmanager 失败摘要入库与 WARN、回执及审计异常堆栈输出凭据 | 三条模拟凭据负例先红；发送失败摘要统一净化后给审计、日志与结果，两条异常日志改用安全摘要。新增三方法分别通过，受影响既有三方法 3/3 通过；目标环境及未识别秘密仍待核查。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-08 / P1 | 通知渠道测试接口把发送器错误摘要原样入库并放入 `message`、`errorSummary` | HTML 实体密码与全角 token 负例先红后绿；写库前净化、响应展示转义，新增 1/1 与受影响既有 3/3 通过。OpenAPI 与配对前端生成类型说明同步，生成漂移检查通过；浏览器和目标环境未验。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-19 / P2 | 普通节点的显式汇聚配置绕过校验 | 前端、保存及启动图校验对齐；保留默认和整数文本语义，定向单测及真实数据库保存/启动验证通过。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-18 / P2 | GATEWAY 汇聚模式在分支保存和启动图验证中漏检 | 前后端及 Orchestrator 对缺失/未知模式对齐，相关单测及真实数据库保存、启动验证通过；目标环境待验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-17 / P1 | N_OF 汇聚阈值在保存、图校验和运行时解析不一致 | 精确整数解析贯通三层；82 项定向单测、真实 HTTP/PG 写入和同 JVM 真实依赖双分支运行通过，独立进程故障及目标环境待验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-16 / P1 | Kafka 等待分区数值溢出截断，可能匹配错误分区 | 图验证及运行时检查整数和非负范围，真实 Kafka 反例先红后绿；Console 保存及目标环境仍需核查。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-15 / P2 | 中文系统语言导致英文请求错误消息显示中文 | 共用配置关闭系统语言回退，真实 Console HTTP 双语及租户隔离验证通过；目标环境待验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-14 / P1 | WAIT 传感器错误参数可能持久化并回显凭据 | ERROR 结果边界净化已识别凭据；文件/HTTP/状态机 38 项单测与真实数据库错误落库回读 1 项通过；Console HTTP 已用独立 fixture 验证；历史值、Kafka 真实异常与跨应用端到端待验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-13 / P1 | 文件到达传感器误把 SQL 通配符当作文件名通配符 | 真实 PG 三项误命中先红，转义后四种特殊字符及 `*` 验证 4/4、策略单测 11/11；真实 PostgreSQL 上下文重建后的 Workflow WAIT 到 END 1/1，独立进程故障和目标环境待验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-12 / P2 | 关联文件查询失败被误显示为无文件 | 页面区分错误和空结果并支持刷新重试，标明归档范围；组件定向验证通过，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-11 / P2 | 作业详情展示其他作业文件，切换时旧响应覆盖新结果 | 按租户与作业的热表关联筛选和去重，页面隔离请求；真实 HTTP/PG、前端定向测试通过；合成计划验证并优化总数查询，归档和目标环境性能未验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-10 / P2 | 文件业务日期筛选被忽略，今日到达误用业务日期 | 日期条件和到达日贯通前后端；真实 HTTP/PG、前端交互及相关检查通过，认证和目标环境性能仍待验。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-09 / P2 | 出箱重试事件类型筛选无效、返回类型为空 | 通过租户/事件/时间完整身份读取父事件类型，真实HTTP/PG分页、筛选组合和长度回归4项通过；目标环境性能待验，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-08 / P2 | 出箱投递目标主题参数被静默忽略 | 请求、列表和计数已贯通字面子串筛选；真实HTTP/PG分页、租户及长度回归3项通过，目标环境查询容量待验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-07 / P1 | 出箱投递错误记录与历史回查泄露模拟凭据 | 写入前遮蔽可识别的错误文本/参数，查询渲染后保护历史值；8个不同定向用例通过，历史库值与目标环境仍待处理，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-06 / P2 | 多张审批单使补跑列表重复并挤掉其他请求 | V362索引及按请求分页后关联最新审批；真实PG筛选/租户/游标6项和真实HTTP 1项通过，目标环境性能及并发审批快照待验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| CONV-20261028-MAP03 | 审批详情固定 Map 往返 | 已改为具名映射，字段、空值和四个控制器入口定向回归通过；见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-05 / P2 | 作业分区和 Workflow 节点游标首屏排序导致漏数 | 两条真实HTTP/PG反例先红后绿；普通分页、租户及构造规约回归通过，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-04 / P2 | 告警和重试计划游标首屏与后续排序不同造成漏数 | 两条真实HTTP/PG反例先红后绿；普通分页、租户及构造规约回归通过，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-03 / P2 | 操作审计游标首屏与后续排序不同造成漏数 | 真实HTTP/PG先红后绿，冷热表、租户和普通分页回归通过；分区、Workflow节点、告警及重试的同类问题已另行验证修复，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-02 / P2 | 非整数或越界数值游标被截断/溢出并进入查询 | 共享方法及审计服务反例先红后绿，合法边界与真实HTTP定向验证通过；其余列表和目标环境未做全链验收，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261028-01 / P2 | 业务日历可保存无法解析的时区 | HTTP、初始化和Excel五个负例先红后绿；6项受影响正常及跳过/预演边界，以及严格事务和其他配置回归2项通过。发布与Excel预览/应用补充2项通过；已有脏数据和真实Quartz触发未验，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-25 / P2 | 订阅规则数据库预筛选漏掉小写事件和通配符 | HTTP/PG两负例先红后绿；保守预筛选的4项定向回归通过，本地5万规则对照返回量已收窄但数据库耗时仍高于旧SQL。目标环境容量待验证，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-24 / P2 | 订阅规则清洗后空名称或事件类型仍保存 | 创建和更新四个真实 HTTP/PG 反例先红后绿；另4项正常路径通过，契约与前端类型已同步。外部发送和目标环境未验，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-09 / P1 | 订阅规则非 Webhook 耗尽重试 WARN 原样输出发送器凭据 | 日志捕获负例先红后绿，耗尽日志复用既有净化方法；新增方法 1/1，通过范围及剩余目标环境缺口见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-10 / P1 | 可靠终态通知把发送器失败摘要写入投递日志错误列并打 WARN | RULE 来源的失败原因入库及日志负例先红后绿；新增 1/1、既有成功与中断后不重发 2/2 通过。历史值和目标环境未验，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-11 / P1 | 终态投递恢复查询向普通租户用户回显热表及归档错误凭据 | 真实 PG/HTTP 负例先红；响应构造时统一净化，RULE 热表与归档回查 1/1、空错误响应 1/1 通过。保留数据库原值，其他来源专项与浏览器未验，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-12 / P2 | 配置初始化在嵌套事务完成前登记成功，已回滚条目又计失败 | 真实 PG savepoint 首红证明库中1条但 created=2；成功统计移至子事务完成后，新增1/1与受影响六分支6/6通过。仅验证本地探针表事务及分支，见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-13 / P2 | 配置初始化与同步/作业包列表中的 null 元素绕过级联校验 | 直接入口12个、三封装27个负例先红；补两个DTO的非空元素约束，MVC14/14、级联33/33通过，合法省略/空列表仍接受。验证范围与限制见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-TRG-01 / P2 | Trigger Outbox 并发接管时误增 GIVE_UP 指标、误报已放弃日志 | `PUBLISHING` 条件更新返回 0/1 的双事件用例先红（计数 2，预期 1）后绿；另一个新方法验证未更新时不输出“GIVE_UP after”，两方法各 1/1，触及两文件 Spotless 与差异检查通过。真实两实例竞态和目标环境告警未验；未重复此前成功模块。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261027-TRG-02 / P1 | Trigger Outbox 旧领取者可覆盖回收后的新领取 | 真实 PG 反例中旧成功回写 1 行（预期 0）；V361 给主表/归档表增加领取 token，成功、失败与放弃回写匹配领取 token，状态离开 PUBLISHING 时清空 token；超时回收同时清空 token。当前 PG Mapper 1/1、Relay 定向 8/8、Mapper 守卫 2/2、真实 Kafka 2/2 通过；Flyway 连续性、迁移安全、字段注释、结构资产和触及模块 PMD/Spotless 通过。仅验空库，本地未注入真实两实例锁失效或测容量。详见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261026-16 / P2 | Dashboard SLA 把终态但无完成时间的实例误算按时 / Console | 真实 PostgreSQL/Flyway V359 测试先红（按时误计 2）、修复后正式按时/超时各 1、缺失完成时间留在 3 条分母中不分类；取消与 dry-run 诱饵不混入。SLA 三查询 1 项集成测试及 Orchestrator 终态 SQL 契约 3 项通过；按作业新增 `slaTotalWithSla` 并同步前端达标率，修复日趋势 `breached` 字段映射，前端 3 项回归与类型/契约检查通过。真实浏览器、目标环境容量和历史脏数据仍待专项核对。见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261026-17 / P2 | Pipeline dirty 发布失败及同时间戳分页会漏事件，异常日志可能回显凭据 / Console | 单测先红后绿覆盖同更新重试和跨页发布；真实 PostgreSQL/Flyway V359 以 3 条同时间戳、页大小 2 复现并验证不漏行；模拟凭据日志只输出净化摘要。定向单测 3、Mapper 集成 2、XML 解析 1 项通过；真实 SSE 收件与目标环境高并发扫描吞吐仍待验。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261026-18 / P2 | SFTP 断连池取消任务仍滞留队列 / Worker Dispatch | 双线程被模拟为不响应中断时，20 个已取消排队任务在旧实现全部滞留；启用取消即移除后，`SftpDispatchChannelAdapterTest` 5/5 通过且队列为空。目标 SFTP 在途断连能否终止、真实故障与高并发容量仍待环境验证。见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261026-15 / P1 | 多层列表中的敏感字段键可绕过拒入 / Common、Console、Worker | `args=[[{"token":"probe-secret"}]]` 在旧实现的布尔扫描返回 false；公共校验与 Console 写入入口的负例先红后绿，Map/Iterable 任意层级扫描并防自引用列表循环。Common 30 项、Console 13 项、Worker 注册 35 项、Atomic 执行器相关 125 项测试和定向 PMD/Spotless 通过。无标记秘密值及列表元素业务类型仍需专项约束；见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261026-14 / P1 | 敏感字段拒入时，原键名和 SDK descriptor code 进入异常参数/日志 | 两条带模拟令牌的负例先红后绿；拒入参数改固定标记和固定上下文，中英文 resolver 不回显原键名。`batch-common` 38 项、Worker 注册服务 35 项、Console 配置服务及五类 Atomic 执行器 133 项测试通过，定向 PMD/Spotless 通过。其它动态上下文、无标记秘密值及存量日志仍按 25 包审查；见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项)。 |
| BUG-20261026-13 / P2 | Atomic 已保存配置允许与 schema 不符的字段值入库 / Console | 字符串代替 list/map/number/boolean 的负例先在旧代码触达 Mapper，修复后写库前以 `INVALID_ARGUMENT` 拒绝且不回显原值。后端配置服务及 schema 测试 24 项、前端参数准备逻辑 4 项通过；前端 typecheck、ESLint、i18n 通过。完整 Console Spotless 被同期 Workflow 测试排版挡住，受影响文件已单独检查。后续补齐 Shell `args` 元素类型：Console 写库前及 Worker 执行前均拒绝非字符串项，分别 14/24 项定向测试、前端 5 项通过；真实浏览器与数据库回读尚未重验；见[25 包治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项) |

## 作业与 Workflow 六类时限告警（2026-10-25，2026-10-26复核）

仍在进行，完整范围见[专项计划](../../plans/job-workflow-sla-completion-plan-2026-10-25.md)。截至 2026-10-26，六类软时限已覆盖已建 Job、Workflow 根运行及尚未物化的 Workflow 子作业机会；来源事实自动解除和恢复重投已接入。Workflow 策略配置包、租户管理员读写与租户用户拒绝已有定向测试；修复默认 MyBatis 配置下查询返回默认值的问题后，API/RBAC 10 项通过，Mapper/Service 9 项通过，配置包校验/应用 23 项通过。Alertmanager 到本地 HTTP 收件端的 503 重试、发生/恢复回执及投递日志有真实 PostgreSQL 定向验证；Flyway 已从空库迁移至 V358。隔离测试已补真实 Orchestrator 告警服务→Alertmanager→Console HTTP→本地 Webhook 的发生失败重试及恢复回执；应用共进程、租户权限为替身。独立部署、Docker/Helm 目标环境 firing/resolved、真实供应商及外部可用性验收仍缺；定向通过不等于发布或生产验收。

- 历史批次（第五批）：四类条件复用原 SQL，按租户/实例复读策略，实例锁竞争非阻塞跳过且不写 claim；当批 50 个定向用例通过。当时未完成项已在后续批次更新，不能作为当前状态。
- 历史批次（第六批）：V356 逐实体/渠道隔离发生和恢复回执；当批 36 个定向用例通过，覆盖事务回滚、强制 RLS 和迁移。当时尚未完成的解除、CLOSED 补发与未建 Job 机会后续见第八至十二批。
- 历史批次（第七、八批）：V357 关闭意图、恢复重投和来源事实自动解除接入；当批 26 项通过，其中 21 项真实 PostgreSQL。未建 Job 机会和本地 HTTP 收件端随后在第十、十一批补入。

## 事件与可用性监控目标环境验收（2026-10-26）

代码及配置静态覆盖见[SLO/SLI 目录](../../runbook/slo-sli-catalog.md#批量调度告警覆盖矩阵)。2026-10-26 复核了观测契约及 Docker、Helm 规则一致性。2026-12-02 使用 Compose 同版本镜像完成本地 Prometheus 规则 fixture；实际部署的告警触发、解除与收件验证仍按下表执行。

| ID / 责任边界 | 当前缺口 | 关闭条件 |
|---|---|---|
| OBS-ENV-01 / 平台 SRE | Prometheus 或 Alertmanager 整体停止时，组件无法自报，需要独立于该栈的探测与通知路径 | 栈外探测能在目标环境发现进程/端点不可用，并通过独立渠道送达 |
| OBS-ENV-02 / Kubernetes 平台 | 尚无各部署环境必需 exporter/依赖 target 清单；现有 up=0 不能发现完全未注册的目标 | 提供按环境生效的预期 target 清单，对必需目标消失告警，并排除明确未启用的依赖 |
| OBS-ENV-03 / Kafka 平台 | Kafka 规则检测零 Broker；部分 Broker 故障阈值依赖站点拓扑，不能设通用数值 | 明确各环境 Broker 期望数及容忍阈值，并验证部分故障触发/恢复 |
| OBS-ENV-04 / 应用与运维 | Worker 四类文件 Pipeline 已补统一低基数 stage 执行数/耗时、受限失败类别指标与 P95 规则；Prometheus firing/resolved fixture 已在 Compose 同版本镜像通过。仍未在 Docker、Helm 目标环境完成 target、OTLP、规则 firing/resolved 到最终收件人的联合验收 | 在目标环境核对 Prometheus targets、Collector 接收/拒收、Alertmanager firing/resolved、Console 鉴权、渠道 delivery log 和最终收件回执；扩缩容覆盖有副本、缩零、恢复三态。流程见[观测栈验收](../../runbook/observability-stack.md#worker-可观测链路验收) |
| Worker 进度 / P2 / Worker 与 Console | 2026-12-02 已落实实时处理量、检查点与推进时间的分离，补齐各类 Worker 的可用计数或里程碑、回执和未知结果展示。采用既有心跳、SSE、日志与业务记录 | 按[阶段进度验收](../../design/pipeline-stage-progress-display.md#2026-12-02-五类-worker-进度细化)验证实际运行、阶段中断恢复及采集开销。 |
| OBS-ENV-05 / Import 与运维 | [#1523](https://github.com/pinpols/file-batch-system/pull/1523) 已合入扫描结果、最近成功、通知合并、登记结果及登记延迟告警。[#1526](https://github.com/pinpols/file-batch-system/pull/1526) 补齐待登记积压数量和最老等待时长。 | 剩余目标环境抓取及收件联验；按实际扫描窗口核对阈值，并验证对象迟于在途列表快照进入后续扫描的恢复时间。见[指标说明](../../runbook/event-driven-arrival.md#指标)。 |
| OBS-ENV-06 / 平台 SRE 与产品 | 服务级 5xx 告警不是用户可用性 SLO；未发现 DNS/Ingress/TLS/API 黑盒探测、通用 HTTP 延迟告警或量化目标/error-budget burn | 定义关键用户路径及可用性/延迟目标，部署端到端合成探测和延迟告警，验证依赖故障、路由/TLS 故障、恢复及独立通知 |

## 现行文档图整理（2026-10-25）

DOC-DIAGRAM / P3 已完成本轮范围：双仓59份图文、127图，亮暗渲染和文档静态检查通过；归档未被本任务写入。范围、语义修正、外部并发变化和验证限制见[报告](../../audit/document-diagram-refresh-2026-10-25.md)。统一站点编译/页面渲染成功，完整入口仍被两份未修改报告的体积预算阻断，该项不记为通过，也不改写产品验收进度。


## 当前本地集中收尾（2026-10-25，B199–B201）

本轮原六组及批量链路已按限定范围完成，B201代表性归档六臂及49个不同归档用例通过；目标容量/尾延迟及其它会话功能仍单独验收。B199已整合实际双仓fix/wdi-current；847个后端、103个模型/绑定、1030个前端单测、47个归档用例分别按各自范围留证。B199全量SIM28/28与strict21/21，B200实际接线136例、Java联合治理77例、PMD及受影响SIM10/10、REPORT开/关、最终strict21/21和真实认证浏览器3/3均已完成。范围、失败及并发身份见[本地收尾验证](../../verifications/wdi-local-closure-2026-10-25.md)。正式24/36已验证，12行仍按EX-01–EX-04保留部分验证；不宣称发布放行。

B200保留逐项claim/report、独立幂等及Outbox；按taskId核对claim/renew，接通同步有界report。生产默认关闭，本地显式开/关验证；批内仍串行，不新增整束事务/表或批量trigger端点。修复SIM核心恢复丢失阶段Worker模式的问题，阶段模式修复后22例及定向SIM通过；末次失败传播补丁新增三种真实helper负例，最终23个脚本用例通过。WARN启动12/12与故障、重发、其它会话产生的原始失败分别记录，不扩大白名单。

| 新增维护候选 | 当前状态和所有权 | 后续条件 |
|---|---|---|
| WDI-SSE-TICKET / P2 | 已修复：新票据发行独立键，同次HTTP重试保留原键 | 首红后44个相关用例、当前typecheck/API/lint、真实票据刷新及批量回执两场景通过；正向窗口WARN1/1，无UNKNOWN。仅承接票据问题，不代验其它会话的新DAG/今日统计 |
| WDI-GRAPH-INPUT / P3 | Console 输入诊断；缺节点名称的创建与全量保存现已在入口返回参数错误，契约与前端生成类型同步 | 日历相关输入路径仍需单独核查；节点名称的本地验证范围见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#已执行验证与未关闭项) |


## 当前功能收尾（2026-10-25，B198）

本批指定的三项问题、普通 Java SDK 故障边界和配置导入编译／行为验证已完成本地收尾。
readiness 实际移交的列名错误及恢复地址接线已修复；真实 Kafka 耗尽后恢复原请求且根运行唯一；
WR-04 已从候选推进为真实 PG 复现并修复，外部动作开始时按绑定根请求一次性消费授权，开始写入失败全回滚。
SDK 实际进程强杀、真实 REPORT 响应断连和原有恢复用例共 5 项通过，真实审批恢复 1 项通过。
配置导入 70 项与受影响回归 78 个不同用例均有证据，详见[本批验证](../../verifications/wdi-functional-closure-2026-10-25.md)。

B198当时正式计数为23/13；当前24/12以上方及验收矩阵为准。目标部署/多实例传播、发布门和其它会话的新增能力继续各按原范围执行。本批功能收尾待办为 0。

## 基础设施抽象边界收口（2026-10-25）

用户指定的6处SDK引用已按真实职责修复，见[记录](../../audit/infrastructure-abstraction-boundary-fix-2026-10-25.md)。原业务SQLState/约束识别及Quartz惰性枚举语义保留，未改门禁/基线，未提交或发布。

| ID / 优先级 | 当前状态 | 验证边界 |
|---|---|---|
| INFRA-SDK-BOUNDARY-6 / P3 | 已完成：应用服务不再直接引用SQLException/Quartz Trigger；同层/跨层约束匹配分别保留 | origin/main增量门禁0命中；相关Spotless和测试约定检查通过；152项编译/定向测试通过，含真实PostgreSQL；完整CI、重启崩溃场景和staging未运行 |


## 测试编码约定核查（2026-10-25）

原始核查及定位保留为历史输入；六项确认范围已在 B199 整改/裁定，见[本批验证](../../verifications/wdi-local-closure-2026-10-25.md)与[343 条后端裁定](../../audit/wdi-test-candidate-disposition-2026-10-25.csv)。本轮没有删除测试以换取通过。

| ID / 优先级 | 当前状态 | 验证边界 |
|---|---|---|
| TEST-SQL-ARGS / P3 | 已完成：21 处具名承接，保留两次 SQL 文件读取和回调作用域 | 本批 145 文件的 847 个不同执行用例通过，JDBC/事务受影响点含真实 PG |
| TEST-JDBC-ASSERT / P3 | 已完成：26 处结果/行数具名承接 | 保留轮询与异常回调内求值，查询和断言不提前 |
| TEST-MOCK-INIT / P3 | 已完成：11 openMocks、105 普通类的 252 字段 mock 迁移 | 依赖对象按原顺序在 BeforeEach 初始化；无用共享桩下沉，不新增 LENIENT |
| TEST-ASSERTJ / P3 | 已完成：8 文件的 30 个普通断言迁移 | 既有 security-scan legacy 与抢占式超时语义独立保留 |
| TEST-LENIENT-REASON / P3 | 已完成：17 项全部裁定，4 移除、13 保留有据理由 | 原 5 个缺理由项关闭，相关严格回归通过 |
| TEST-FRONTEND-STYLE / P3 | 已完成：标题、71 等待和 15 mock reset 候选逐项核对 | 1030 单测及 11 定向预览浏览器例通过；真实后端浏览器联验另列 |

## 当前专用工作树工程治理（2026-10-24）

用户19个工作包见[逐项台账](../../plans/development-worktree-governance-2026-10-24.md)，整体尚未完成。此前双仓去重快照为386个源码文件：后端362、前端24；本批模型Map后续整改的新增/修改路径与快照范围有重叠，当前全局并集尚未重算；Python守卫和回归源码单列。保留当前专用工作树及工作分支，不改main或提交。

前期[生产嵌套调用](../../audit/nested-callsite-closure-2026-10-24.md)与[287个复合判断](../../audit/compound-condition-readability-2026-10-24.md)完成所列静态范围；后续[测试SQL/断言](../../audit/test-sql-and-assertion-governance-2026-10-24.md)提取24个SQL实参与1504个JDBC结果；[模型阶段](../../audit/entity-and-constructor-governance-2026-10-24.md)改30个生产文件、48处构造和1处固定Map，并对101实体及123个多null构造逐项裁定为38整改/85保留；[后续阶段](../../audit/model-map-and-constructor-followup-2026-10-24.md)现改97个长构造调用点和24个固定Mapper Map。各批文件有重叠，不简单累加。

B199 已将 Shell 默认枚举的 3 个回归纳入 14 项脚本验证并通过。651 项模型候选逐项裁定完成，原宽构造/Map 剩余快照关闭；实际固定投影绑定与模板映射缺陷修复的 103 个不同用例通过，详见本地收尾验证。配置导入的两条主要写路径已补事务后缓存失效，并修复 dry-run 仍可能 provision 托管 Workflow 的缺口，详见[配置导入影响审计](../../audit/runtime-config-import-impact-2026-10-24.md)；2026-10-25 已编译并定向通过 70 项（含真实 PostgreSQL／Redis 15 项），多实例传播时延和目标部署验收仍独立保留。已完成的候选分类不再重复排队；Controller/Service 全工程设计债务与未纳入本批的审查仍按原边界保留，不把定向证据扩大为全工程审计。

## 功能收尾历史基线与会话归属（2026-10-24，B192）

用户已明确代码规约类由另一会话负责；当前R01–R36为23项已验证、13项部分验证，R03重新开放；B172的36/36保留历史范围。本会话停止相关扫描、整改和门禁，只推进功能缺陷及定向验证。当前功能清单及唯一关闭条件见[功能复核](../../audit/workflow-integration-functional-review-2026-10-24.md)：SDK相关111个不同用例组合通过（含WR-01/WR-03）；B195普通SDK真实恢复、独立进程重启、无位点消费和终态404保护共43个当前专项用例组合通过；B196已修复Error后同invocation迟到重投及已入队晚执行再入，59单测+3真实恢复共62项通过；审批 C01 首红5例、关联72项及真实PG4个不同场景组合通过，本地缺陷已关闭；调度S03日期/终态子项B194关联109个不同用例组合通过，B195容量等待冻结快照与密文持久化89个不同用例通过，B196调度元数据/回调保留51组件+6真实Quartz/JDBC用例通过；B197首次容量等待原子性已修复，95个不同定向/关联用例通过；完整Orchestrator readiness与截止时间移交仍待收口；C02按租户ID清理已在B193关闭，相关21项通过；WR-02及WR-04候选继续按证据排队。历史 36/36 不表示这些当前源码缺陷已关闭。R34 prefix 历史19例保留对应源码范围；B193清理关联21例含prefix回归，不与历史19重复累加。归档成本Probe 1/1不外推正式容量签收。

## Worker/Pipeline描述漂移核查（2026-10-24）

32个内容文件的说明已修正或标注历史范围，初轮78项相关回归通过。用户要求继续处理的摘要键和格式门禁已闭环：核实原5条命中为2条真实混用、3条误报；修复代码与检查器后，28项守卫测试、摘要键全仓检查、14文件Spotless及55项Java回归通过。见[完整记录](../../audit/worker-pipeline-description-drift-review-2026-10-24.md#后续摘要键与格式修复2026-10-24)，不推导全仓其他门禁或正式验收通过。

| 项目 / 所有权 | 当前状态 | 完成条件 |
|---|---|---|
| WORKER-SUMMARY-KEYS / Console、Orchestrator、Worker | 已完成：2处真实混用改用已有常量，3处误报按词法与引用来源修正检查器；28项守卫回归、全仓摘要键扫描及55项Java回归通过 | 已核对Map/SQL键值未变；真实混用正例仍拦截，无新豁免或模块依赖 |
| WORKER-COMMENT-FORMAT / Worker Core | 已完成：按用户授权修正布局，原13文件及新增分发仓库共14文件Spotless通过 | 当前范围apply/check退出0，消费路由/背压等55项Java定向测试通过；全仓其他文件未据此认定通过 |

## 数据库表必要性收尾（2026-10-24）

范围为当前开发工作树及V346平台/业务双库190张逻辑表，详见[本轮审查](../../audit/database-table-necessity-review-2026-10-24.md)和[逐表清单](../../audit/database-table-necessity-catalog-2026-10-24.csv)。已按用户决定实施退役和DQ归档收尾，本地定向验证完成；未修改运行库。后端276个不重复定向用例、前端8项为既有记录；本轮静态复核282个变更/新增迁移仍有73条Squawk发现位于未修改行，V336新增行定向检查0 issues；运维SQL头部检查410份资产WARN30/FAIL0，数据库注释覆盖通过。既有高风险操作预算问题仍开放；本轮未运行Flyway或数据库，详细边界见报告。后续只面向空库新部署，不新增旧库兼容。

| ID / 优先级 / 所有权 | 当前结论 | 完成条件 |
|---|---|---|
| TBL-01 / P2 / 配置、DQ、Workflow及归档 | 已裁定4张配置/版本镜像退役，DQ检查冷表保留并接通原子搬运、全行验证和冷热回查；本地定向验证完成 | 逐表裁定保留或退役；保留则验证幂等搬运、同租户冷读和热清理前置条件，退役则清理新库结构/策略/守护依赖；不因冷表存在宣称已保障留存 |
| TBL-02 / P3 / Trigger | 已在V347移除旧时间轮表及misfire旧列/约束，保持当前Workflow去重；本地定向验证完成，未执行运行库升级 | 一并清旧依赖和reset/检查引用，保留仍活跃的misfire表及Workflow去重；空库验证定时、readiness、misfire申请审批与补跑 |
| TBL-03 / P3 / 补偿 | V347退役未接通的checkpoint，清运维引用并更新手册；保留补偿命令，本地定向验证完成，未执行运行库升级 | 无明确checkpoint需求则退役预留表及运维引用；保留 `compensation_command`，不为保表扩建Saga体系；验证空库及现有补偿 |
| TBL-04 / P3 / PROCESS、数据库 | V347仅退役平台副本；业务库暂存与generation、续跑继续保留，本地定向验证完成，未执行运行库升级 | 仅清平台旧副本及初始化/清理/治理依赖；双库验证WAP、代际围栏和恢复，保留业务库2张基础表 |
| TBL-05 / P3 / Worker、Console | 旧API/页面/兼容别名/DB回退/定义ID及seed/模板引用已清理；固定系统阶段与Job参数继续保留，本地定向验证完成，未执行运行库升级 | 整体移除旧API/前端契约、步骤DB回退、seed/治理依赖和两表；保留Pipeline运行事实及step_registry；验证固定阶段、配置包与续跑 |
| TBL-06 / P3建议 / 配置治理 | 默认值表是约定的审计目录，非运行配置源；YAML/文档/种子人工维护，文档V23与实物V24漂移 | 裁定DB审计需求：需要则生成/校验目录并纠正来源，不需要则从新库去掉；保留动态 `system_parameter` 的独立用途 |
| TBL-07 / P3建议 / 通知、Console | 两套Webhook配置均有分发消费，存在功能交集；不是废表 | 只有确定统一通知入口时实施，保留订阅身份、凭据、重试、审计和终态回执语义；当前保留，不据此认定重复通知已发生 |

13张环境专用表是本地演示/验收资产，不列运行故障；生产初始化按真实业务契约隔离，当前不删除fixture。166张有保留依据不等于每个部署都必须启用全部功能。


## 架构与契约资产同步（2026-10-24）

五类目录原文、图和协议的适配见[逐文件核查](../../audit/architecture-and-contract-assets-review-2026-10-24.md)及[总方案](../../plans/workflow-daily-integration-plan-2026-10-14.md)。本次是文档核查，不改变R01–R36、EX或当前质量回归结论。

| 边界项 / 归属 | 当前结论 | 后续触发与完成条件 |
|---|---|---|
| SDK-REPLAY-CONTRACT / SDK与重放域 | 平台协议已有Replay能力/围栏，五语言通用SDK未消费；文档已纠正，保守不开放未知能力，不宣称本次已全部对齐 | 若要求通用SDK参与安全Replay，补声明上报、执行前核对、非幂等开始证据及结果未知恢复，并有跨语言契约与真实平台证据；不自动扩张本轮范围，不以普通claim/report通过替代 |
| WF-DESIGNER-CAPABILITY / Console | 画布目前START/END/JOB/GATEWAY；WAIT后端实现与前端编辑能力分开；旧TASK fanOut不作为新根能力 | 若需求包含画布WAIT或动态JOB mapping，先确认契约与范围，再实施/验收；当前文档只说明事实，不自行新增节点、子流程或抽象 |



## 脚本与CI索引治理复核（2026-10-24）

目录、头注释、中文说明及索引整理已实施，十项逐项证据见[本轮审计](../../audit/script-and-ci-governance-review-2026-10-24.md)。不据此宣称全部质量门禁通过。

| ID / 优先级 | 当前情况 | 完成条件 |
|---|---|---|
| SCRIPT-GATE-2026-10-24-01 / P2 | 已关闭：原 5 命中经 2 真实修复/3 精确误报修正，28 个守卫回归通过；B199 当前双仓摘要键全仓入口再次通过 | 持续保留正反例与前端 7 个计数键契约；不扩大白名单 |
| SCRIPT-GATE-2026-10-24-02 / P2 | B199 已逐项评审当前 22 路径/类别、30 操作并精确登记；守卫 663 操作/252 分组通过 | 保留逐项目标/恢复依据、9 条旧登记及原始失败；未全量刷新预算或扩大豁免 |


## 定向验收工具缺口（2026-10-22）

| ID / 归属 | 事项 | 处理边界与完成条件 |
|---|---|---|
| R34-CLEANUP / R34 | 管理员按前缀清理受管 Workflow 的请求及 Outbox 闭包 | 本地范围完成：真实首红后准确身份、依赖顺序、歧义拒绝、冷热邻居保留及中途异常回滚，共19个不同用例组合通过。by-ids真实闭包在B193按独立首红及21项关联回归关闭；详见功能复核及执行日志。 |

## B191 阶段记录（规约已移交，功能结论见上方 B192）

- B191状态写入与跨域收口已定向通过：Replay3类52项、空参守卫/行为2类17项、Console原10类82项已有组合通过证据（首轮1failure/1error，final-record夹具1/1与查询守卫3/3复验覆盖）。架构原30类已执行，后续两类E2E守卫、最新R34 XML与最终PMD/运行包仍需验证。R34真实API首红已确认请求外键阻断，补丁另被复核拦住同ID跨业务日过删风险，正补歧义拒绝和邻居保留；独立归档成本Probe已实现待运行。历史B184–B190 PMD0与本地36/36各自保留原快照范围，不冒充本批最终验收；格式暂缓、CI及EX独立。
- 数据库专项仍按既有 P0/P1/P2/P3 排序。租户隔离、归档丢失、引用身份或清理破坏恢复的已证实缺口必须处理；全表加外键、冗余索引和扩展分区治理不在本轮重启。PROCESS staging 删除仍默认关闭，不因局部证据开启。数据库专项整体未关闭，亦不把专项建议全部算成本轮发布阻断。
- R01–R36 本地范围完成 36/36 指 B172 冻结构建；正式 24 已验证/12 部分验证及 EX 例外不变。最新源码还需编译、受影响回归与质量门；暂缓格式、CI 与目标环境分别列示。

## 设计模式审查待办（2026-10-21）

证据与审查边界见[开发分支设计模式审查](../../audit/design-pattern-review-2026-10-21.md)。

| ID / 优先级 | 事项 | 最新落实与验证 |
|---|---|---|
| **DP-01 / P3（已完成）** | 初始化Job和Workflow规则分别归属支持组件，共同逐项模板保留 | 2026-10-27 WDI实施，原租户事务/savepoint、严格/部分成功、依赖顺序与dry-run保持；21项单测+23项PG/Redis通过，见治理记录CONV-20261027-DP01。结构建议关闭，不计为新增Bug |
| **DP-02 / P3（已完成）** | Trigger门面委派事件、定时补跑、查询及共享请求持久化协作者 | 2026-10-27 WDI实施，原事务/幂等/租户围栏/occurrence/Outbox保持；46项静态身份比对与72项定向运行通过，见治理记录CONV-20261027-DP02。其余全仓范围仍单列 |

## 开发分支代码、安全与性能审查（2026-10-21）

证据、定位、复现层级与验收条件见[本轮审查报告](../../audit/development-branch-code-review-2026-10-21.md)。各项按下表实际证据区分已修复、待验证和后续审查，不增加或关闭 R01–R36 验收项。

| ID / 优先级 | 事项 / 责任边界 | 当前状态与完成条件 |
|---|---|---|
| DEV-REVIEW-1 / P1 | 暂停期间失败节点恢复 / Orchestrator | ✅ 已按持久化的 SUCCESS/FAILED/SKIPPED 结果恢复边并保持 skip cascade；定向单测及真实 PostgreSQL 覆盖暂停失败回报、故障回滚、FAILURE/ALWAYS 分支各一次和重复恢复。完整分支发布验收仍由 R01–R36 矩阵独立判定 |
| DEV-REVIEW-2 / P1 | START 原始参数恢复 / Orchestrator | ✅ 根参数以 `SecretPayloadProtector` 加密存入 START 快照；真实 PostgreSQL 验证首次派发前暂停后按原参数和条件边恢复，且数据库未保存明文 |
| DEV-REVIEW-3 / P2 | CLAIM payload 替换语义 / Go SDK | ✅ 有 payload 时解码到新 map；定向覆盖旧键替换、空对象清空、非对象拒绝且旧 map 不变；`go test ./client` 通过 |
| DEV-REVIEW-4 / P2 | 归档诊断重复全量汇总 / Orchestrator、数据库 | 本地关闭重复扫描：B201每臂50000、批1000、三组交替全部完成，诊断50→1、完整行/50次提交/清理均通过；局部JIT设置及同连接提交/回滚复位已验。归档六类49个不同用例通过。吞吐有波动、尾延迟未证明改善，目标容量EX-03仍不签收；指标原值见本地收尾报告。 |
| DEV-REVIEW-5 / P2 | 停用定义后已接纳启动重投 / Orchestrator | ✅ 已有根运行按冻结快照恢复；新启动仍拒绝停用定义。真实 PostgreSQL 端到端覆盖 CREATED EVENT 根运行重投并结清既有预期；单测覆盖停用定义的新预期拒绝与不匹配请求拒绝；不扩展旧数据兼容 |
| DEV-REVIEW-6 / P3 | Push Mapper 位置参数 / Console API | ✅ 四个 5–8 参数 Mapper 方法改用语义参数 record；单测和真实 PostgreSQL Push 流程 28/28 通过，覆盖决定/设备写入、claim、finish 绑定 |
| DEV-REVIEW-SEC / 待维护项 | 工作区凭据、SAST、依赖与镜像 / E2E、安全治理 | B199 最新 7102 文件秘密扫描 raw4 均为审计 SHA 误报，exit1 保留；SAST raw18 已逐项审查，无新增 suppression；NVD 因数据输入不可用未通过。Python 两依赖已修；OpenSSL 修复冻结点 8 镜像 HIGH/CRITICAL/Secret 均0，另63 MEDIUM/16 LOW保留维护清单。B200八个构建检查点镜像已追加扫描，高危/严重/秘密均0；认证DAST四条受保护GET已执行，12条低危/信息发现导致策略exit2，SameSite留待维护；见[本地安全验证](../../verifications/wdi-local-security-validation-2026-10-25.md)。不宣称全安全通过。 |


## 跨模块设计闭环缺陷（2026-10-14）

证据与修复方向见[设计闭环复核](../../audit/design-closure-review-2026-10-14.md)。最后核查日期为 2026-10-16。SEAM-1 已完成两处代码修复及 PostgreSQL 定向回归，但并发交错和 Worker 报告/重派仍待验收；SEAM-2 已增加已登记对象复用与摘要漂移保护，真实对象存储/平台库重派闭环仍待验收；SEAM-3 已实现三种 RERUN 配置策略解析并固定到新 WorkflowRun 快照，定向数据库查询和 Orchestrator 全量回归通过，但实际 CLAIM 配置闭环仍待验收；SEAM-4 已修正 Worker 取消码识别且 Orchestrator 全量回归通过，跨 Worker 报告/无重派闭环仍待验收；SEAM-5 已完成真实 PostgreSQL 的取消/成功混合收口及两种 CLAIM 竞态验证；SEAM-6 已修正单条/批量 CLAIM 网络等待时间未计入租约年龄的问题，定向 32/32、Worker Core reactor 259/259、Stage 25 checkpoint/reclaim 业务 SIM 通过，但真实 DB 已回收租约后仍存活的旧 Worker invocation 被拒绝且无副作用的跨进程场景仍待验收。上述新增代码问题仍需按各自验收边界判断，不沿用历史条目的“只待环境验收”结论。未执行提交与发布。

| ID | 事项与负责人边界 | 当前证据 | 下一步 / 完成条件 |
|---|---|---|---|
| **SEAM-1** | PROCESS staging 清理与发布完整性；Process Worker / 业务库 | PostgreSQL 17.11 测试覆盖同 `ctid` 分区隔离、batchSize 上限、业务持锁时 SKIP LOCKED 清理及行迁移保留；WAP 发布数与快照不一致时事务回滚；Worker 阶段执行器将该错误记录为失败步骤 | 仍需真实平台库持久化失败步骤、完整 Worker→Orchestrator 报告/重派闭环及清理/发布负载证据；这些通过后关闭 |
| **SEAM-2** | Export 已登记产物的重试保护；Export Worker / 对象存储 | STORE 先查租户/桶/路径对应 file_record；登记摘要与对象 SHA-256 一致时沿用对象、摘要和登记安全元数据，不触发加密、上传或复制；摘要/对象异常时失败关闭。单测 2 项；`S3ExportStorageIntegrationTest` 真实 PostgreSQL 17.11 + MinIO 预置真实 AES-GCM 密文和 file_record 后重跑 STORE，确认密文可解密且摘要、记录、安全元数据不变 | 尚未实际运行 STORE→REGISTER→COMPLETE 前故障→worker/Orchestrator 重派的完整链路；该跨层重派场景验收后关闭 |
| **SEAM-3** | 补跑原配置/指定版本选择；Console 契约 / Orchestrator | 已在根 RERUN 新 WorkflowRun 的 execution snapshot 中固定被选中的完整 JobDefinition；原/指定版本从同租户、同 Job 的不可变 WorkflowRun 快照读取，支持组合 Workflow（其 single_job_definition_id 为空）；无快照、来源/版本不匹配和非整数版本拒绝 | 三种策略的实际 CLAIM 有效配置、真实 JobInstance/Task 执行、Console 原始配置与策略的端到端一致性仍需验收；当前没有可恢复快照的指定版本必须明确拒绝 |
| **SEAM-4** | 主动取消与失败重试协议；Worker Core / Orchestrator | Orchestrator 已识别 Worker `WORKER_EXECUTION_CANCELLED`，且仅在 `cancel_requested=true` 时记 Task CANCELLED 并跳过自动重试；定向结果/重试测试 35/35 通过。2026-10-16 新库 Stage 21 的真实 Atomic 取消已落库：task=106 CANCELLED、retry/dead-letter=0、仅初次派发事件 1 条。SEAM-5 修复后单跑 Stage 19 PROCESS 取消通过：实例 768、partition=FAILED、task=CANCELLED、`WORKER_EXECUTION_CANCELLED`；该结果见验证矩阵，不代表完整 SIM 通过 | 其它 Worker 的实际取消与无重派仍需验证。Atomic 父 partition/Job/Workflow 实际为 FAILED，需按 I6/R27 核定父终态与取消计数，不把 Task 取消等同于整流程取消；保留 R15 开放 |
| **SEAM-5** | 分区取消后的 task 与父实例收口；Orchestrator | PostgreSQL 17.11 空库迁移到 V284；一分区取消、另一分区成功后 task/partition/Job/Workflow 终态与计数一致，且无活跃分区；另以真实锁等待覆盖 CLAIM 先赢与取消先赢两种顺序。聚焦 41/41；Orchestrator reactor 1902/1902，0 failures/errors/skips | 本地数据库与 Orchestrator 收口闭环完成；Worker 跨进程主动取消/重派仍按 SEAM-4 验收，不归入本项 |
| **SEAM-6** | 批量 CLAIM 与续租/执行生命周期；Worker Core / Orchestrator | 单条和批量 CLAIM 现在在远程调用前采集单调时钟，并按该时刻登记成功 lease；同步确认过期 lease 后才允许产生业务副作用。新测试先红后绿；定向 32/32、`./mvnw -o -ntp -pl batch-worker/core -am test` 259/259，0 failures/errors/skips；最终 Worker 构建的真实 Stage 25 checkpoint/reclaim SIM 达到原 pipeline SUCCESS、5000/5000 行 | Stage 25 杀死旧进程后证明 lease 回收与 checkpoint 恢复，但尚未覆盖“真实 DB 已回收、旧 Worker 仍存活并恢复执行”的竞态。需补 Orchestrator/PostgreSQL 与 Worker 跨进程围栏证据，证明拒绝/超时均不产生旧 invocation 副作用。批量领取开关保持默认关闭，容量/负载验收通过前不启用 |

> **ALIGN-DB-REF 增量（2026-10-18）**：V296 为 misfire pending、V297 为 Trigger Outbox 增加同租户 `NO ACTION` 复合外键；V298 为 `job_dependency` 上游、V299 为 `job_monitoring_policy` 增加同租户复合外键；V300 为分区 `job_instance` 到 `trigger_request` 增加同租户复合外键并验证父删除保护；V301 在数据库触发器和 Console 校验间共享租户级事务锁，拒绝并发合成依赖环；V302 为日历依赖增加同租户上下游复合外键及数据库并发防环触发器，`MultiCalendarCoordinationIntegrationTest` 全类21/21通过。 V303将calendar_holiday升级为同租户复合外键，Console预检身份与数据库引用键一致，日历协调22/22、Console日历类5/5通过。 V304为business_calendar与calendar_holiday.group_code增加同租户calendar_group复合FK，并要求GROUP假期代表日历属于该组；`MultiCalendarCoordinationIntegrationTest` 当前23/23通过，见专题§2.19。V305为热 `workflow_node_run.job_instance_id` 与分区 JobInstance 添加子写父行锁及父删/改键触发器，Workflow归档双事务类7/7、管理清理2/2、冷归档类13/13，共22/22；应用成功实例归档仅延后本批不会删除的独立/其它 Workflow 热节点引用，旧 wrapper 仍同批归档，冷节点保留 Job ID 后再归档父实例，见专题§2.20。当前未发现 calendar_dependency 生产应用写入口，因此只记录数据库守护已验证；未来新增写入口必须与DB引用身份、租户锁和冲突错误契约对齐。V296 13/13、V297 outbox/Quartz 18/18、V298 Console 作业定义集成类15/15、V299同类16/16、V300空库迁移集成类2/2、V301双事务防环及作业定义集成类19/19通过。relatedFileId补偿入口新增真实 PostgreSQL 跨租户拒绝及无命令落库证明。V307为scheduled_occurrence_catch_up_audit与occurrence绑定相同五列请求/业务日身份，真实PG定向回归28/28通过。V308将batch_day_replay_entry的(tenant_id,session_id)绑定到同租户session，应用Service先检查相同租户、真实PG跨租户直写被拒，干跑/OUTPUTS_ONLY受影响回归38/38通过，见专题§2.22。V309为preview token与可空session_id建立同租户复合FK，Mapper关联时检查同租户session，过期token先清理再允许session清理；真实PG及应用入口定向回归42/42通过，见专题§2.23及验证矩阵。V310为batch_day_waiting_launch建立(tenant_id,request_id)到trigger_request同租户复合NO ACTION FK，应用同步核验tenant/request/job/Workflow/bizDate/dryRun及原请求状态；等待生命周期清理按子先父，真实PG应用与scheduler回归37/37通过，见专题§2.24和验证矩阵。V311为batch_day_catchup_control增加(tenant_id,calendar_code)到business_calendar同租户复合NO ACTION FK；应用预检相同自然键的启用日历，FK竞态23503映射409并回滚审计副作用，wipe/租户克隆按子先父清理。全部受影响的日历/清理fixture与控制服务回归189/189通过（首次发现并修复Quartz重启fixture违反既有V295子先父顺序）；随后新增真实父删/子写双事务竞态用例1/1通过，日历协调全类与服务单测28/28复跑通过，见专题§2.25和验证矩阵；这仍是REF-05局部证据，不关闭DBSAFE-3或R项。每条关系均须对照应用Guard/Mapper身份、实际数据库候选键/约束、NULL和生命周期语义、错误契约及全部写入口；局部通过不关闭REF-04/DBSAFE-3。完整 SIM、容量、跨服务故障和目标部署仍开放，不增加 R 项完成数。

> **ALIGN-DB-REF / RT-5 增量（2026-10-18）**：Excel 配置包 Apply 现在在事务内先取得与 V301 trigger 相同的租户依赖图 advisory lock，再锁配置 revision 并重验；真实 PostgreSQL 双事务用例观测到 Apply 在 `pg_locks/pg_stat_activity` 等待图锁，竞争边提交后重验拒绝整包且无 channel 副作用（1/1）。`ck_job_dependency_acyclic` 通过 JDBC PSQLException 的 ServerError constraint 字段精确映射为稳定 `INVALID_ARGUMENT`（Console 异常处理器14/14）。见数据库引用整改计划 §RT-5 和验证矩阵；配置同步其它入口、受管初始化/运维脚本、普通 RLS 角色及 `biz_date_alignment` 运行恢复仍开放，RT-5 不关闭。

> **ALIGN-DB-REF / REF-07 增量（2026-10-19）**：`resource_tag` 多 Workflow 版本并发新增/删除补充一组真实 PostgreSQL 17.11 屏障回归（1/1）：并发新增两版并删除旧版时标签保持，剩余版本并发删除后才清标签。证据见数据库引用完整性计划 §2.37 和整合验证矩阵；该单一交错不关闭 REF-07/08、DBSAFE-3，也不替代更广事务排列、锁容量、SIM或部署验收。

> **ALIGN-DB-REF / REF-05 增量（2026-10-19）**：V315 为 `file_channel_health(tenant_id,channel_code)` 增加到同租户 `file_channel_config` 的复合外键，软删除保留健康状态、物理删除级联清理；直接SQL真实PG覆盖合法写、错租户/孤儿拒绝及物理删除。网关在外部 adapter 已返回后把健康快照持久化失败作为辅助状态告警，保留真实投递结果，防止重复副作用。`DispatchChannelGatewayTest` 与 `DispatchChannelHealthServiceIntegrationTest` 定向回归24/24通过，空库迁移到V315；详见数据库引用完整性计划§2.38。REF-05/08、DBSAFE-3及整体验收仍开放。

## 前端与跨端设计闭环缺陷（2026-10-14）

按用户要求纳入“主线开发任务”的 `feature/workflow-daily-integration` 分支；证据与修复方向见[设计闭环复核的前端补充](../../audit/design-closure-review-2026-10-14.md#前端补充审查2026-10-14)。以下 UI-SEAM-1–9 分别对应报告 FE-1–9，使用独立编号避免与下文历史已完成 FE-1/2/3 混淆。九项原始问题均有源码证据；UI-SEAM-1–3 已补本地代码修复和单测，但真实浏览器、审批到执行及数据库逐类回读仍未验收，其余六项待实施。不得将局部单测描述为跨端问题关闭。

| ID / 优先级 | 事项与责任边界 | 当前证据 | 完成条件 |
|---|---|---|---|
| **UI-SEAM-1 / P1** | 通知渠道切租户后错写；Console UI / 通知配置 API | **本地关闭**：已增加租户请求 generation fence、切租户清除列表/编辑态、行与表单冻结租户身份；`NotificationChannelsTab.test.ts` 组件回归 4/4 覆盖校验 pending 时 A→B 不提交、未切换保存、同码迟到响应隔离和删除确认竞态；fence helper 3/3。新增真实浏览器场景在 A/B 创建同码不同名渠道，切到 B 编辑后经 API 分别回读，确认 A 不变、B 已更新；通知/订阅/Webhook E2E 4/4、租户隔离 E2E 1/1，ESLint/typecheck 通过。源 SHA 清单及限制见执行日志 | 本地问题与回归已闭环；未覆盖目标环境发布验证，纳入 R35/发布门槛，不阻止关闭本地 UI-SEAM-1 |
| **UI-SEAM-2 / P1** | 自助重跑目标错位；Console 表单 / 审批 / Orchestrator | 实例搜索绑定 tenant/job/date 请求快照，条件变化清空候选和选中实例并拒绝旧响应；前端组合式测试 3/3。Orchestrator 在实例号/ID解析后校验请求 job/date，新增 mismatch 拒绝及匹配目标启动测试；`DefaultCompensationServiceTest` 18/18 通过 | 补真实表单操作与审批执行链路；从请求到批准后核对实际 Workflow/Job/date 与选择一致，并验证 mismatch 时不启动、不产生业务副作用 |
| **UI-SEAM-3 / P1** | 配置同步导入遗漏五类配置；Console / 配置映射 | `DefaultConsoleConfigSyncApplicationService` 现在将九类当前配置完整映射到 batch init，summary/total 与审计类别同步覆盖九类；Console API/生成类型同步新增五个 summary 计数，前端移除已退役的 `PIPELINE` 选项。映射/汇总测试 2/2、控制器测试 4/4、前端选项测试 2/2、typecheck、API drift 通过 | 在空目标租户执行导出→导入，并逐类回读九类结果；证明真实 init 持久化、配置依赖和 API 返回统计与源 bundle 一致 |
| **UI-SEAM-4 / P2** | 标签行修改目标被筛选草稿替换；Console UI / 标签 API | Console 保存/删除改用加载结果的 tenant/resource 快照；筛选草稿不匹配时禁用行操作并在处理器再次校验，删除确认使用同一快照；迟到查询按 generation 丢弃。身份 helper 测试 5/5，相关三组前端测试 11/11、目标 ESLint 与 typecheck 通过 | 补真实组件或浏览器场景：A 结果切换为 B 草稿时保存/删除不发出 B 写请求；删除确认等待期间切换租户/资源不产生写入；并回读 A/B 数据证明目标正确 |
| **UI-SEAM-5 / P2** | Bundle 失败仍提示成功；Console UI / 创建和导入结果 | 三个入口现使用 OpenAPI 生成结果类型和统一逐租户/逐项失败判定；业务失败或计数不一致时不提示成功、不跳转并保留表单/导入内容。结果判定测试 4/4，目标 ESLint、i18n、typecheck 通过 | 补三入口组件/API 行为测试，断言 all-failure/partial failure 不关闭界面且提示失败租户；验证成功结果才关闭/跳转；确认部分成功后的失败租户可单独重试并持久化回读 |
| **UI-SEAM-6 / P2** | Job 编辑字段未持久化；表单 / DTO / Service / SQL | `executionHandler`、`paramSchema`、`priority` 已贯穿维护参数和 Mapper UPDATE；遗漏字段保留原值。Service 测试 8/8、真实 PostgreSQL Mapper 2/2 通过；priority 范围已统一为数据库/创建 DTO 的 1–9，并同步更新更新 DTO、OpenAPI 和 Console 输入范围 | Console HTTP/浏览器逐字段编辑并重新查询验证端到端回读后关闭 |
| **UI-SEAM-7 / P2** | 节点跳过准入条件相反；Console / Workflow 运行管理 | **本地关闭**：Console 仅对 FAILED 显示跳过按钮，状态 helper 单测 1/1、目标 ESLint 与 typecheck 通过；真实 JWT/CSRF Console HTTP + PostgreSQL/Worker E2E 验证 AUDITOR 对 FAILED 节点返回 403、ADMIN 跳过后进入 SKIPPED，RUNNING WAIT 节点的操作返回 409 且状态不变；WAIT 分支仍未释放时 Run 保持 RUNNING、不派发 Join 下游，释放后 WAIT 与 WorkflowRun 按 DAG 汇合为 SUCCESS（B33） | 本地 UI/API 准入、失败节点操作、Join 推进和非 FAILED 状态拒绝闭环；目标环境发布验证仍按 R35 发布门槛执行 |
| **UI-SEAM-8 / P2** | 自助补偿缺必要目标标识；Console / 审批 / 补偿执行 | 自助入口收敛为 JOB 实例补偿；前端按 tenant/job/bizDate 搜索并强制选择实例，后端再次解析校验并把实例 ID 同时绑定审批目标与 payload；STEP/PARTITION/FILE/BATCH/DLQ 请求被拒绝。后端服务/Controller 定向测试 8/8，前端实例搜索/相关 helper 测试 8/8；全量前端测试 156 文件 / 910 项、生产构建、typecheck、i18n、OpenAPI 生成漂移通过 | 增加真实 Console→审批→实际补偿的端到端验证；核对拒绝请求不创建审批、批准后只作用于所选实例，验证完成后关闭 |
| **UI-SEAM-9 / P2** | 业务 409 被误判为幂等重放；全局拦截器 / 操作反馈 | Console 对已完成重复键返回增加 `idempotentReplay: true`；进行中重复键不带此标记。前端仅据该标记静默，自动幂等键下 `STATE_CONFLICT` 仍记录并提示。后端幂等/补偿定向测试 16/16、前端拦截器集成测试 14/14、全量前端测试 156 文件 / 910 项、构建、typecheck、API 生成漂移通过 | 真实服务验收确认业务冲突展示、已完成重放静默后关闭 |

配对整合后端的 OpenAPI 一致性检查另有失败，沿用 **ALIGN-CONTRACT / I5** 跟踪，不增加重复缺陷编号。类型检查通过不能关闭上述任务；禁止以允许 400/500/503 或仅断言 HTTP 状态码小于 600 的用例作为业务闭环验收。

## Workflow 与每日连续性共同整合门槛（2026-10-14 修订）

用户确认不兼容旧系统、全新数据库部署；当前契约 `2026-10-14.2` 见 [ADR-048](../../architecture/adr/ADR-048-workflow-fresh-database-cutover.md)。按唯一[验收矩阵](../../plans/workflow-daily-integration-acceptance-matrix-2026-10-14.md) B171，36 个有限本地场景已完成，正式24已验证/12部分验证；12项只保留各行EX-01–04精确范围。B172冻结SIM28/28、strict21/21通过；WARN101条经原策略98条及本轮精确证据3条分类通过，默认首次失败保留；格式检查按用户要求暂缓。主计划§0.1.1已按用户裁定承接Workflow多选独立发起、逐项回执/失败重试，预检单独操作；B200真实认证浏览器已验证原键重放和唯一根，不保留混合预检/正式执行入口。B171属于历史本地快照，当前状态及外部例外以上方B201与唯一验收矩阵为准。

| ID | 事项 | 当前状态 / 完成条件 |
|---|---|---|
| **ALIGN-CONTRACT** | 新模型单一入口、DTO/调用方、旧入口拒绝 | 用户已裁定保留 Workflow 多选批量发起、预检分开。B173 完成独立 Job 预检的目标、权限与零运行副作用核对；B182 完成批量真实 JWT/CSRF 浏览器、HTTP、逐项运行与认证拒绝验证。旧 Job 根入口已退役，不声称旧混合预检与新模型等价。B184 起规约整理尚待当前源码统一编译/回归；I1 与质量、目标环境放行继续独立跟踪。 |
| **ALIGN-BULK-TRIGGER** | Workflow 多选独立启动、逐项结果及失败重试 | 范围已由用户确认；B182 已完成本地承接：每个 Workflow 使用独立稳定幂等键，逐项返回结果，明确失败只按原键重试该项，未知结果刷新后只查询核对。真实 JWT/CSRF 浏览器与 HTTP 验证每项恰好 1 请求/1 运行、重复提交、失败重试、收据核对及权限拒绝。预检单独操作。最新规约整理后仍须受影响契约回归；不能据此关闭全部 I1、CI 或目标环境条件。详见总计划 §0.1.1 及执行日志 B182。 |
| **ALIGN-DRY-RUN** | 独立预检与正式执行分开 | 已按用户确认取消批量混合预检/正式执行。B173 的独立 Job 预检通过 41 项定向用例及 5 项真实认证 API 检查，覆盖目标范围、权限、零运行表副作用；正式 Workflow 发起不携带 dry-run 模式。B182 保留独立多选正式发起。两者职责明确，不宣称与旧混合接口等价；后续按最新源码受影响测试回归，部署/发布条件独立。 |
| **ALIGN-WORKER-BATCH-REPORT** | Worker 与 Orchestrator 的批量领取、回报接入状态 | Worker 已有可选 `claim-batch` 和独立开关控制的同步 `report-batch` 微批，两个开关默认关闭；批量回报按项确认，未确认项进入单条重试及原有发件箱路径。此前“服务端批量回报没有 Worker 调用方”是 B200 接线前的历史结论。B200 本地验证了回报开/关各 4 个分区收口，开启场景实际为 4 次请求/4 项；另一次并发窗口观察到合批，不能据此推断容量或性能。具体证据见[本地收尾验证](../../verifications/wdi-local-closure-2026-10-25.md#b200-批量主链的实际接线)，当前工作树、生产容量和目标环境仍需按实际配置验证。 |
| **ALIGN-OBSERVABILITY** | Workflow 主链切换后的采集指标、告警、看板与 Runbook 口径 | B167按R27/R31/R36有限合同完成本地指标/告警身份对账；修复PROCESSING无根请求漏计及根启动时延，PG/指标16场景通过，Docker/Helm规则同步守护通过；B171实际负载保存root/node/job、队列、Kafka lag和资源采样。目标持续运行观察按EX-04，生产容量按EX-03；不宣称整仓观测专项全量审查通过。 |
| **ALIGN-TEST** | 恢复整合测试基线 | B168–B171 完成本轮有限缺口：真实认证人工结算/取证、ConfigSync提交事实核对、通知冷热保留与恢复、32调用方、运维四动作、跨构建/历史mixed与分区维护。精确命令、失败和回归见[执行日志](../../plans/workflow-daily-integration-execution-log-2026-10-14.md)；当前24正式/12部分，本地36/36。B172冻结SIM28/28、strict21/21及本轮限定WARN分类已完成，默认首次失败保留，B173 补独立 Job 预检目标缺陷，41个定向用例及5个真实HTTP检查通过、运行表计数不变。业务场景36/36不代表质量门禁或整个I1已关闭；格式检查暂缓，EX不降低发布门槛。 |
| **R35 / 恢复审批执行** | 审批动作/载荷绑定与任务、分区 RETRY 派发 | B26 已修复并有 59 个不同用例最终通过证据：运维端口校验批准动作和完整业务载荷、认证操作者出站、移除文件绑定关闭入口、补齐 RETRY 派发。真实 JWT 多角色→失败 JOB 节点跳过/自助补偿→正确 Run/Node/Job 持久结果与审计关联，以及 RETRY 的完整真实业务链，继续按 R35 收尾；B34 验证自助补偿审批后 active JobDefinition 从 v1 变为 v2 时，来源快照仍驱动真实新 Run/Job 执行 v1；B35 的真实 PostgreSQL 测试验证 Workflow 受理后共享 JobDefinition 变化不改写既有运行的冻结计划/SLA，并验证两个 Workflow 对共享 Job 保持各自定义版本快照；B36 又验证暂停期间失败报告后，即使已接纳 Workflow 的 JOB 出边和 WAIT 节点被停用，恢复仍按冻结 DAG 派发 FAILURE/ALWAYS 后继且只创建一次；B37 通过真实 JWT/CSRF Console→独立审批→Workflow/Outbox/Kafka/IMPORT Worker，验证真实失败来源 JobInstance 可自助补偿，修复同一对象存储键后按冻结 v1 完成新运行，原失败 Run/Node 不变（成功源/失败源参数场景 2/2，新增失败源场景 1 个）。B38 已验证 BatchDay replay 成功后仍可对原失败来源自助补偿，`run_mode=RERUN` 固定且同类 E2E 回归 3/3；R35 仍部分验证，其它独立验收条件未全部闭环，不提前销项 |
| **R25 / 审批恢复幂等** | 同一批准补偿在业务成功后因响应或 EXECUTED 回写丢失而重投 | 已复现重复 commandNo/重复调用并以 V337、载荷指纹、热/归档查询修复；真实 PG 生产服务定向 4/4。B28 已通过真实 Console HTTP 回执丢失重试及审计回读；B39 当前源码真实 PG/Kafka/Console HTTP E2E 验证 UNKNOWN 核实未执行后一次性恢复、同审批回执丢失重投幂等，并由 Import Worker 完成新 Workflow/Job/Task，唯一客户业务记录写入，原 UNKNOWN 源任务/实例保持 FAILED。测试配置使用 USE_LATEST_CONFIG 适配无冻结快照的 JDBC 源夹具；security bypass 不作为 JWT/CSRF 证据。R25 仍因其它 Worker/插件跨 attempt 副作用矩阵和 ADR-049 操作范围未收口，不增加 R01–R36 分母 |
| **R25 / ADR-049 模板冻结** | 普通文件作业、文件束、原配置重放与整图预览的模板版本一致性 | B132–B150已把完整模板/通道引用从预览贯穿加密审批快照、Root节点和子Job T1，缺失失败关闭；实际Worker消费及lineage在R17/R25证据内，B166本地销项。旧B122“整图未完成”不是当前待办。 |
| **ALIGN-RUN** | Workflow occurrence、根/节点运行、日期和覆盖冻结 | 本地R01/R03–R09/R23已有实际PG/Quartz/Worker证据，B170补跨构建持久pending恢复，B171补历史mixed有界积压收敛；目标容量和部署分别按EX保留，不重开已完成主链。 |
| **ALIGN-DAY** | 输入及业务义务、接纳/结算事务围栏 | R10/R11本地场景完成，B168补真实JWT/CSRF人工空日结算、多角色/跨租户拒绝零变更及实际取证审计回读；目标运行期按EX-04保留。 |
| **ALIGN-READ** | 新模型实际消费版本、Pipeline/参数及恢复 | R17/R25/R33本地合同已有冻结配置、实际消费lineage、整图/节点/区间审批到Worker及冷热引用证据，B165–B166收口；目标提供商和故障域保留EX。 |
| **ALIGN-TEMP** | 导入阶段文件持锁、成功回收与失败取证 | 2026-10-16 定向 71/71 与真实 Import E2E 1/1 通过：运行中超期文件不被删、成功统一删除、失败解锁保留；独立 JVM 强杀后允许清理，并覆盖数据已删除但锁仍存活/崩溃的窗口。源版本和部署范围见验证矩阵，不替代全部恢复/容量验收 |
| **ALIGN-COUNT** | 节点计数连续性的范围、单位和冻结图 | 实现及组件验证通过：33/33 单测、PostgreSQL 7/7；v4 新库完整 SIM 28/28 和严格数据 21/21。v5 新增资产缓存修复后完整 reactor 3151 项（19 条件跳过）、冷数据分发和严格数据 21/21 通过；计数代码未再改变。不等同于实际消费版本或端到端完整性验收 |
| **ALIGN-WARN** | 运行 WARN 按事实和场景闭环 | B41完整SIM原始审计已为67/67 EXPECTED，历史66/50/16失败保留；B171新JAR启动4/4通过。B172冻结SIM28/28与strict21/21后收集28日志段、101WARN：98原策略分类，3同一PROCESS取消竞态经持久状态和精确原文附录核对；附录9正反例通过，整轮审计exit0。通用策略不变，默认首次exit1保留，不覆写历史失败。 |
| **ALIGN-ASSET-CACHE** | REPORT 物化资产身份的事务可见性（R17/R32/R33） | 本地缺陷已修复并验证：真实 PG 并发/回滚先红，48/48 定向、完整 reactor 3151 项（19 条件跳过）通过。v5 运行包与 5592 项输入对应；新 Job 首次资产数 0，三日期实际分发成功、资产 1/分区 3/结果版本 3、HTTP 500=0、无瞬时 REPORT 失败。保留提交后缓存复用，不新增或替代 R 验收行 |
| **ALIGN-ASSET-READ** | 资产分区的稳定结果版本身份（R07/R17/R33） | 本地 Mapper 缺失版本 ID 已经真实 PG 先红后修复；去掉旧构造入口，服务按持久 ID 核对。资产/readiness 54/54，随后与依赖恢复联合 118/118 通过；真实恢复实例的两个观察版本 ID 与来源记录一致。处理器实际按指定版本消费、归档及跨服务证据仍开放 |
| **ALIGN-DEP-SNAPSHOT** | 作业依赖等待的快照校验和恢复隔离（R07/R08/R14） | 异常输入首红 55 项中 42 failures、6 errors；修复后 55/55，联合真实 PG 共 118/118、0 跳过。旧字符串、空/损坏条目、缺失对齐、未知字段和非法日期不再过滤/回退；保留 WAITING 与原 JSON，记录 `DEPENDENCY_SNAPSHOT_INVALID`，同租户其它合法等待仍可创建唯一实例。合法日期及原解析错误保持冻结；完整跨进程/多实例恢复仍开放 |
| **ALIGN-RETRY** | 自动预算、终态与死信处置归属 | 根因及回归通过：186/186 组件、3166 项受影响单测（19 条件跳过）、原失败数据 210 秒稳定；v5 完整 Orchestrator reactor 补齐终态拒绝、活跃父级分片重试与取消/CLAIM 对账后通过。新库完整 v4 SIM 28/28；v5 收尾 12 条历史死信、无重复源、自动预算最大 0、待重放/重试/REPORT/Outbox 为 0。下游恢复和真实 500 故障已验证，整体恢复矩阵继续开放 |
| **ALIGN-UNKNOWN-RECONCILIATION** | R25 `EXTERNAL_OUTCOME_UNKNOWN` 人工核对后的平台恢复 | 按用户已裁定的边界，仅在认证操作员记录“外部动作未执行”结论、原因和证据并经独立审批后允许一次性恢复；已执行或仍不确定时继续阻塞，平台不伪造成功。V336 持久化核实版本/来源身份并防重复尝试。B39 当前源码真实 PG/Kafka/Console HTTP/Import Worker E2E 验证 UNKNOWN 来源、证据审计、一次新 Workflow Launch、同审批在回执丢失后复用原 commandNo、新 Workflow/Job/Task 成功及唯一客户业务记录写入，原 UNKNOWN JobTask/JobInstance 保持失败。JDBC 源夹具显式使用 `USE_LATEST_CONFIG`；测试 profile 使用 `batch.security.bypass-mode=true`，不作为 JWT/CSRF 证据。未知结果盲目重放仍被围栏拒绝；R25 其它 Worker/插件副作用矩阵及 ADR-049 扩展范围仍开放 |
| **ALIGN-SFTP-KEYS** | 仿真配置的 SFTP 字段来源（R34） | 此缺陷本地修复并验证：移除 bootstrap 旧字段转换，准备事务验证并锁定完整的三个自有通道；只接受规范非空字符串，不转换旧别名，缺失/类型错误/部分更新整批回滚。真实 PG 先红 11 项中 10 失败，修复后 11/11、相关数据库回归 49/49 与脚本 10/10 通过；现场入口成功且随后三个探针 HEALTHY。完整最终版本 SIM 及 R34 其它脚本/CLI/回调盘点仍开放 |
| **ALIGN-GATES** | 当前整合工作区的严格静态门禁 | 按用户最新分工由另一会话继续，本会话停止规约扫描、整改及门禁，不据此认定通过。B184–B191结果保留对应源码快照；本会话功能问题统一见B192功能复核，最新统一运行包及CI/EX独立。 |
| **ALIGN-WF-WRITE** | Workflow 写入并发与公开契约（R28/R35） | `/full` 强制版本 CAS、设计锁和快照；真实 PG 定向证明全字段写入、租户隔离、过时版本零写入与并发 schedule CAS。已确认基础 `PUT /{id}` 无前端调用方，退役对应 Controller/Service/Mapper/OpenAPI 与前端 wrapper；真实 HTTP 负例先复现 200，改后验证 405 且三表 DAG 不变。受影响 Console 测试 27/27、OpenAPI 412 routes、前端 API drift 和 `workflow.test.ts` 3/3 通过 | 尚需对完整 Workflow 设计/审计/并发历史验收，以及真实浏览器保存回读重新验收；R28/R35 整体不关闭。真实部署仍未包含本次改动 |
| **ALIGN-FE-TYPES** | 前端类型检查空跑与源码类型/契约错误（R19/R34/R35） | 旧根配置 `files: []` 的空跑问题已修复，真实配置正反例能阻断错误。本工作树在 2026-10-18 执行 `npm run typecheck`：0 TS 诊断；`npm run test:typecheck` 的合法 TS/Vue/Vite 与三类错误探针 5/5；`npm run gen:api:check` 对配对后端 OpenAPI 显示 in sync；相关 Workflow/Trigger API 与设计器单测 9 文件 / 60 项通过；`npm run build`、其中的 i18n 检查及独立 `npm run check:i18n` 通过。先前 132 条/66 文件是更早快照，当前不再是类型门禁失败 | 全量前端 Vitest、lint/format、真实浏览器和跨端业务验收尚未在本轮运行；R19/R34/R35 仍按各自矩阵条件开放 |
| **ALIGN-GOV** | 三类治理/整改的方案映射与独立排序 | 总方案新增系统问题、代码规约、治理规范三维统筹；详细事项仍分别由 I6/SEAM/ALIGN、ALIGN-GATES/规约专题、治理规范与 CI 专题跟踪。当前仅完成文档映射，不代表代码规约清单已清零或治理规范建设已关闭 | 复核每个当前治理/整改事项均可追到来源专题、唯一 TODO 状态、优先级和关闭证据；系统发布风险按影响优先，治理规范调整默认排在代码规约整改之后。完成文档闭环后再按各自台账实施与验收 |
| **ALIGN-DB-REF** | 数据库逐表引用完整性；数据库 / Orchestrator / Console / 文件与运维，按 REF-01–08 分工 | **局部整改与验证，未闭环**；保留176逻辑表/107分区/51逻辑FK的初始V291目录证据。独立Workflow节点JOB关联已修复，冷根/节点整行核对、冲突保留热数据及复制失败回滚已有5项真实PG证明；受影响归档/Process回归35/35。详见[专题§2.4](../../plans/database-reference-integrity-remediation-2026-10-18.md)。位点V292复合FK、冷热保全/冲突回滚、父子锁并发及写入0行拒绝已本地实现与验证（见专题§2.5）；RT-2常规写入/启用/导入及根运行准入已局部落实，18项API/PG及真实根入口4项通过，受影响8类最终报告累计116项（原命令1个旧夹具失败已定向修复），见专题§2.6；V293已为图节点/边/容量等待补同租户父定义FK并通过双事务及Console回归4类31项（含前述18项），见专题§2.7；RT-4等待准入/容量恢复和Job准备T1已局部落实原请求身份、状态、必需0行回滚及无缓存行锁重检，新增3项真实根入口故障拒绝后同请求恢复通过，6类178项受影响定向回归通过（详见专题§2.8与验证矩阵，包含前述部分用例，不累加完成数）；Job等待恢复已补提前身份核对、事务内租户读取与原子取消，保护已准备实例、过期扫描及同租户失败隔离；真实PG类55项及普通角色取消1项分批通过（23项为本切片新增），见专题§2.9。延期拒绝已按§2.10绑定具体节点尝试并重扫CANCELLED，复用DAG失败/终态Outbox事务；含普通RLS角色、回滚重扫、暂停、新尝试与失败边验证，8类146个不同用例最终观察通过（原145项命令1个新错误契约失败已定向修复）。V294已为两类等待补原请求NO ACTION复合FK；V295再为expected/scheduled occurrence补同租户原请求NO ACTION复合FK，等待/occurrence/批量日定向回归共156项通过，后台线程退出超时仍留日志，见专题§2.11。 V301为依赖图增加租户级事务锁与数据库防环触发器，Console类及INSERT/UPDATE/legacy/双事务真实PG用例19/19通过，见专题§2.16。 V302为calendar_dependency增加同租户上下游自然键复合FK与数据库并发防环，真实PG完整类21/21通过；当前无生产应用写入口，数据库保护已验证但无应用Guard可声称完成，未来写入口须按专题§2.17与数据库身份/锁/错误契约对齐。 V303为calendar_holiday补(tenant_id,calendar_id)复合NO ACTION FK，Console按请求租户解析相同父ID；真实PG日历协调类22/22、Console日历变更类5/5通过，见专题§2.18及验证矩阵。 V304为日历成员与GROUP假期代表关系补同租户组FK，真实PG完整类23/23通过，见专题§2.19及验证矩阵。V305为热 `workflow_node_run.job_instance_id` 增加子写父行锁与分区JobInstance父删/改键守护；应用归档仅延后本批不会删除的独立/其它Workflow节点引用，旧wrapper仍同批归档，冷节点保留Job ID后再归档父实例；Workflow归档双事务类7/7、Admin清理2/2、冷归档13/13，共22/22通过，见专题§2.20。自动受管图、其它运行/等待身份、其它RT-4账本/完整热冷清理及Job恢复矩阵仍开放；RT-5的依赖环并发保护已按专题§2.16局部完成，但全量导入/初始化旁路、错误契约和更大并发矩阵，以及RT-6的全局锁/父子关系、完整冷回查与部署仍开放；本地V300复合FK要求淘汰不可达跨租户归档夹具，非生产故障，首次Maven/Docker权限失败亦非当前阻塞 | 完成RT-2剩余生命周期/元数据边界；RT-4按§2.11继续其它账本并发写入与保留清理保护、完整Job恢复/热冷边界及全部wipe/seed动态验收，再按§2.2矩阵推进RT-5/6及运行树/Outbox并发保护、复合约束、冷表/清理契约；每项以实现、真实PG双事务/API/主链证据关闭。同步[数据库总方案§3.2](../../plans/database-integrity-index-partition-remediation-2026-10-18.md)的DBSAFE-3要求：应用/Mapper与实际FK逐关系对齐身份、NULL/状态、删除归档及例外，覆盖全入口、双事务和错误契约；按关系继续实施，不另增完成项。V306为Outbox delivery/retry落实同一三列复合FK、应用行锁身份、归档迟到写冷表和子先父清理；真实PG定向合并回归31/31及分区约束目录断言1/1通过（共32个不同用例），REF-02其余运行树/分区淘汰/全链路验收仍开放。 V307为scheduled_occurrence_catch_up_audit与occurrence绑定相同五列请求/业务日身份；错request与错bizDate直写拒绝、合法catch-up路径保留，真实PG定向回归28/28通过，见专题§2.21与验证矩阵；REF-04/DBSAFE-3其余范围仍开放。 V308将batch_day_replay_entry的(tenant_id,session_id)绑定到同租户session，Service预检与复合FK身份一致；真实PG跨租户直写拒绝，dry-run/OUTPUTS_ONLY受影响回归38/38通过，见专题§2.22及验证矩阵；V309为可空preview token session引用补同租户复合FK与Mapper Guard，expired token先清理再释放session，真实PG及应用定向回归42/42通过，见专题§2.23及验证矩阵。应用层与数据库必须按同一候选键和租户/业务身份守护，并对齐NULL、父侧生命周期、并发写删和错误契约；REF-04/DBSAFE-3剩余范围仍开放。V314为多态resource_tag补Console与数据库同身份守护；目标/异租户、四类自然键改名、disabled/软删元数据、父删除/改名与附加竞争及Workflow版本新增与最后版本删除的两种提交顺序均有真实PG覆盖，初始生命周期/并发命令6/6通过；加入三版本并发删除后同组定向回归7/7通过，详见专题§2.33–2.34及§2.36。已静态盘点唯一应用写入口与两个tenant wipe清理入口；两条tenant wipe脚本在隔离PG含等待/控制/Pipeline引用fixture动态执行通过（见专题§2.35），其它运维入口、更广多版本并发组合和锁容量仍开放，不关闭REF-07/08或DBSAFE-3。应用与数据库逐关系契约对照要求见专题§2.3。结构盘点不关闭R20/R33/R36；不机械全库补tenant或热表FK。2026-10-19 V324为热job_partition.source_file_id增加同租户NO ACTION FK、应用精确并发错误映射和租户wipe/seed/SIM子先父清理；真实归档首红发现冷分区复制漏source_file_id/template_code/target_ref，现已补齐；ArchiveColdStorageIntegrationTest 15/15、JobPartitionEntity 26列与冷复制列对照通过，详见专题§2.48与验证矩阵V324。V325为 `data_quality_check.job_instance_id` 保留弱历史语义并统一应用/DB同租户父锁、直接SQL拒绝与父身份冻结，8项真实PG场景及执行器、结果版本和迁移manifest回归合计32/32通过；冷DQ归档与回查仍开放，详见专题§2.49及验证矩阵V325 |
| **ALIGN-DB-INDEX** | 全库索引与查询路径；数据库 / Orchestrator / Trigger / Worker / Console | **已评估、待实施**；176表/589逻辑索引，含子索引1,634对象，逐表结论与IDX-01–08见[专项方案](../../plans/database-index-review-remediation-2026-10-18.md)。未见无效或完整定义完全重复；日期列转换只读计划37→1分区，Webhook partial谓词漂移已确认；其余为待代表负载验证候选 | 先修查询与重试谓词，随REF补关联/冷热/FK及主链队列计划；保留约束/幂等/公平排序，比较读写成本后决定增删，最后收敛访问重叠。只读计划不等于性能或整改验收 |
| **ALIGN-DB-PARTITION** | 表分区与持续扩展；数据库 / PROCESS / 归档 / 业务库与运维 | **局部整改与验证，未闭环**；保留10父/107子、1,045子索引的初始目录证据。RLS/角色29项及Process分区类4项通过；新叶子创建/策略同事务回滚、普通角色读写隔离有动态证据。见[专项方案](../../plans/database-partition-lifecycle-remediation-2026-10-18.md)与验证矩阵；真实安装/strict/rollback整事务及失败回滚、writer角色拒绝/策略绕过检查已本地修复，相关37项通过；DR调用方失败传播3项mock组件通过。全部业务表非空数据、多物理库、在途清理及持续扩展仍开放 | P1先修叶子访问隔离、淘汰保护；再补维护入口、DO事务语义、多物理库、DEFAULT/时区、DDL锁与权限、统计/参数及告警。以普通角色、跨日恢复、失败重入和真实环境证据关闭；不改变R20/R33/R36状态 |
| **ALIGN-FRESH-DB** | 最终新库结构、种子、隔离环境、停旧启新 | 本地新模型空库与冻结构建证据见 B172 及各关系切片；早期“279 个迁移至 V284”仅是当时快照，不能代表最终源码或运行包。最新源码完成整理后须核对最终迁移资源、空库 migrate/validate、种子及启动结果，保留首次失败原件。I1/I5、D1 目标命名空间、停旧启新和部署观测按 EX-01/EX-04 保留；A6 不含旧库升级或旧历史导入。 |

> **PART-02 安全保护增量（2026-10-18）**：已实现持久 generation、租户/generation/batch key 复合 `NO ACTION` 外键、OPEN 状态触发器，以及按“已被新代取代”准入的跨库有界回收：平台实例锁保护当前 generation 重读，业务事务封存并分块删除；末块完成后 ledger 进入 `RECLAIMED`，保留拒绝迟到写的 tombstone，部分删除的 `SEALED` 可重入续删。tenant context 在业务事务启动前设置以路由到正确物理库，事务内再绑定 RLS GUC；generation ledger 和 staging 行都执行 FORCE RLS，候选 SQL 显式限定 tenant。去除 tenantless 最旧年龄 Gauge，改为定时 RLS-scoped 扫描并缓存。按年龄直接删除和整分区 DROP 入口已移除；`deletionEnabled` 仍默认关闭，当前 generation 和整分区仍保留。清理/RLS/回滚/分块重入、平台围栏顺序、启动审计及双库恢复故障注入最终定向组27/27通过；独立跨库类3/3，空库应用启动3/3。另有真实 PostgreSQL Worker fence 集成4/4证明新 invocation 重跑 COMPUTE 轮换 generation、同 invocation checkpoint 续跑复用当前代；Orchestrator JobRetryFlowIntegrationTest 3/3确认自动重试后 CLAIM 产生新 invocation ID，二者尚非同一 Worker E2E 旅程。双库故障注入证明业务库提交后平台事务回滚可幂等重试、业务事务失败整体回滚后可重试，以及首块已提交而后续块失败时 SEALED 可续清；尚未覆盖进程强杀、断连/提交确认丢失或多业务分片。此前身份/FK切片真实 PG47/47、空库迁移至 V312和业务建表脚本3/3仍有效。最终协议仍未经暂停/人工重试/归档恢复、多物理业务分片、长 SQL、容量与完整 SIM 验收，故 ALIGN-DB-PARTITION 继续开放，详见[分区生命周期整改方案](../../plans/database-partition-lifecycle-remediation-2026-10-18.md)及[验证矩阵](../../plans/workflow-daily-integration-validation-2026-10-14.md)。


## Workflow 统一运行与 Pipeline 按类型关联（2026-10-14）

> 以下为来源分支实施记录；当前任务以顶部 `.2` 整合门槛为准，旧兼容/转换事项不再排期。

目标与验收见[实施方案](../../plans/workflow-unified-execution-and-system-pipeline-plan-2026-10-14.md)。Pipeline 模型保留，按 Job 类型选择系统固定定义；作业定义和工作流定义是两个独立、联动的实体。当前实施中，系统 Pipeline/Worker、显式单作业 Workflow 关系、Trigger 调度迁移、双菜单部分联动和旧配置兼容转换已部分落地；组合 Workflow 统一运行和真实端到端验收未完成。

| ID | 事项 | 状态 | 完成条件 |
|---|---|---|---|
| **WF-0** | 目标契约、现状差距、实施切片与验收矩阵 | 文档已编写，静态检查通过 | 区分目标与现状，明确两个菜单、四类文件 Pipeline 和统一顶层运行 |
| **WF-1** | 系统 Pipeline 目录与 Job 执行参数迁移 | 部分实施 | 类型/阶段/版本匹配；PROCESS 插件与业务参数保留；存量 DB 数据对账、滚动恢复验证 |
| **WF-2** | 单作业受管 Workflow 与统一节点执行 | 部分实施 | 唯一起止边界；组合图节点实例、并行汇合、失败、去重与恢复验证 |
| **WF-3** | Workflow 触发、调度与批量日入口 | 部分实施 | 组合 Workflow 根 Launch；Workflow 身份的 Trigger/批量日/补跑；真实 misfire 和恢复验证 |
| **WF-4** | 双菜单联动、整体运行视图与配置包/API | 部分实施 | 双向联动和配置包旧值转换已落地；Workflow Run 节点可展开 Job Instance、分页分区/阶段和 Pipeline 观测入口；真实前后端链路与恢复旅程仍待验收 |
| **WF-5** | Job-Pipeline 手工关联与旧引用收敛 | 依赖前置切片与兼容验收 | 仅退出 Job 手工选择/绑定租户 Pipeline 的配置入口，不删除 Pipeline/Definition/Step/Instance 模型或历史查询；旧节点字段/包装任务、归档和运行兼容逐步收敛并通过迁移恢复验证 |
| **I6 / BATCH-SEMANTICS** | `main` 批量调度语义与主链横向影响迁移 | 进行中；仍阻断 D4/D5 | 基线固定为 `ee01e97515b04fd167ed17977535ec5cab8572f8`，逐项台账已增加 Workflow 日程/根身份、首次审批载荷及停用后既有 misfire 三项生产者—持久身份—消费者追踪，保留未完成边界；跨日依赖结果版本身份、未知策略处理及冻结载荷到 Java SDK handler 的传递也已追踪；代码/定向测试证据见实施方案 §0.1.1 与验证矩阵 I6 记录。外部 payloadRef 消费、归档生命周期和跨服务恢复仍未验收。其余域仍须盘点重放/补跑、跳批、三类依赖、告警/SLA/计数、身份幂等、终态消费者、查询/归档/血缘、分区策略/分片键/DB 路由、API/SDK/脚本、权限配置、容量和恢复；差异须先定规则并实施代码/契约/Console/通知/脚本/Runbook 改造。Job EFFECTIVE 不能推断 Workflow SUCCESS；同 Job/date 多节点结果键须明确并存或覆盖策略；R25–R36 是实现后的行为证据，不替代基线改造。D0 前容量目标必须填入，D4 前 I6 与适用验收关闭。 |

## 前后端约定与 CI 漂移治理（2026-10-12）

范围和静态证据见[前后端治理漂移复核](../../audit/cross-repo-governance-drift-review-2026-10-12.md)；下表是待修缺口，不代表 CI 或目标环境已验证。

| ID | 事项 | 状态 | 完成条件 |
|---|---|---|---|
| **GDRIFT-1** | 前端 staging 普通 E2E 的 URL、API origin 和测试账号来源对齐 | ✅ 本地实现与配置回归通过；待 PR/CI 和真实 staging run | staging 显式使用前端/API origin 与凭据，拒绝 loopback/本地 API 回退；配置负例测试通过；真实 staging 仍须运行留证 |
| **GDRIFT-2** | 后端机器可读治理契约的 PR 变更范围路由 | ✅ 本地实现与分类器正反例通过；待 PR/CI | 四份治理契约精确触发 CI 守卫，普通 Markdown 保持 docs-only；PR/Full 对治理基线文件执行相应检查 |
| **GDRIFT-3** | 前后端存量治理基线受控变更 | ✅ 本地实现与正反例通过；待 PR/CI | 两端基线与目标分支比较；扩张要求 CODEOWNERS 审核和限期审批记录，内容须匹配新增/调高值；过期/陈旧审批失败 |
| **GDRIFT-4** | 前端发布必验 E2E 的条件跳过审计 | ✅ 本地实现与报告器回归通过；待 PR/CI 和真实 staging run | 必需 seed 缺失或必验用例跳过/未运行阻断；没有发现必验场景也阻断；可选跳过进入 Actions Summary；目标环境通过仍待 staging 证据 |

## 产品用户旅程对抗审计（2026-10-10）

✅ **编码实施完成；端到端验收未签收**：用户旅程改造方案阶段 1–4 的计划内编码已在当前本地交付范围落地，包括重放预览绑定/分页/失效及提交断连后的原请求结果查询、取消/终止状态反馈、批量逐项结果和版本选择；作业创建向导、独立配置入口、任务式导航；SQL AST 只读预览、严格零容差笔数/金额门禁及连续 Import→Export→MinIO→Dispatch 链路。前端 mocked-API Chromium 18/18、相关 Vitest 17/17、类型检查、变更文件 ESLint、i18n、Prettier、生产构建通过；定向检查覆盖 390px 移动端、820px 页面溢出、指定 axe 规则及键盘导航。后端配置包校验/模板/上传预览、JWT-CSRF 权限、写操作授权与幂等测试合计 85/85；另有 Apply 和作业创建认证 Testcontainers IT。Dispatch 幂等键定向测试 32/32，连续链路及 Import/Dispatch 故障 E2E 4/4 通过。上述是本地代码及定向测试证据，不是 PR/CI 或完整旅程签收。仍属**验收而非待编码**：真实四角色浏览器跨租户与完整审计、全 Console 屏幕阅读器/无障碍验收、staging 资源策略、真实外部下游响应丢失恢复、NAS/HTTP 配置环境及大/多文件端到端。SMTP 等不承诺 exactly-once。阶段 3 并发冲突由现有 CAS/idempotency 保护；真实并发操作与端到端审计仍待验收，不为填矩阵引入通用调度/补偿复杂度。逐项范围见[对抗审计](../../audit/product-journey-adversarial-audit-2026-10-10.md)。

**新增真实认证证据（2026-10-12）**：作业创建 API 的 JWT/CSRF 四角色 Testcontainers 测试 1/1 通过，ADMIN/TENANT_ADMIN 成功并留下审计，AUDITOR/TENANT_USER 拒绝且无作业落库；这是单项 API 授权证据，不代表完整浏览器旅程。

## 租户作业配置简化与旁支（2026-10-11）

权威方案：[租户作业配置与资源边界收敛计划](../../plans/tenant-job-configuration-simplification-plan-2026-10-09.md)。**阶段 0–3 的计划内编码已完成**，并有定向单测、真实 PG/HTTP/Testcontainers 和前端浏览器验证记录；当前不再把这些编码工作列作待开发。阶段 4 以及阶段 0 中依赖目标租户规模/平台运行条件的退出项属于目标环境验收，尤其迁移 dry-run、分租户灰度、部署恢复和生产同构验证尚未完成。配置简化主要覆盖产品旅程阶段 2，不能代替整份产品旅程方案。详细证据继续维护在方案中，本表只跟踪尚未完成的验收与独立旁支。

### 主线与发布门槛

| ID | 事项 | 状态 | 下一步 / 完成条件 |
|---|---|---|---|
| **TCFG-MAIN** | 租户作业配置简化阶段 0–3 编码 | ✅ 编码完成，待 PR/CI 与阶段验收 | 不新增重复编码任务；交付前复核前后端契约、配置包/权限矩阵及受影响 E2E。阶段签收只依据方案中尚未关闭的验收门，不以本地编码完成代替。 |
| **TCFG-REL** | 阶段 4 迁移与灰度发布 | 🔒 目标环境门槛未完成 | 在目标环境完成只读盘点、迁移 dry-run/回滚、分租户 canary、作业创建/运行/恢复 smoke 和数据对账；本地 Testcontainers 不能替代。 |

### 可独立排期的旁支

| ID | 事项 | 优先级 / 状态 | 下一步 / 验收条件 |
|---|---|---|---|
| **TCFG-S1** | 配置包 SQL 预览关键字正则误报 | ✅ 本地实现并定向验证 | 已改为 JSqlParser 单语句只读 SELECT/WITH AST 校验；回归覆盖注释/字符串关键字、DML/DDL、多语句、写入型 CTE、SELECT INTO 和 FOR UPDATE。Maven reactor 定向测试 20 项通过；待 PR/CI。 |
| **TCFG-S2** | 动态 JSON 与自由文本敏感信息分类 | ✅ 本地实现并定向验证；待 PR/CI | 日志出口、下游 API 错误响应已定向收敛；本轮补齐只读导出/诊断载荷：取证 ZIP 的实例/审计 JSON 与失败原因、运维审计日志的 `evidenceRef`/`detailSummary`、集群诊断 evidence。导出/诊断边界内不再回显明文凭据或带 userinfo 的 endpoint。普通查询 API 的动态 JSON 仍按键名分级遮蔽，不代表全仓任意业务字段自动脱敏。证据见[核查记录](../../audit/sensitive-logging-and-runtime-config-drift-2026-10-12.md#2026-11-14-只读导出诊断载荷收口)。 |
| **TCFG-S3** | SecretVersion 到 Dispatch 运行时接入 | ✅ 本地已实现；待本轮复核与 CI | 实例创建固定版本；Worker 外发前核对撤销/有效期并从加密载荷取凭据，既有实例重试不切换版本。复核租户边界、迁移和事务语义，并运行定向 IT；不扩建 Secret 平台。 |
| **TCFG-S4** | Console API 日志进入 Loki | 先取证 | 核对采集配置、标签和真实查询结果；确认缺失后再修投递/标签，避免基于旧观察重复改观测栈。 |
| **TCFG-S5** | 配置包上传并发容量 | 等待容量目标 | 先明确最大包大小、并发数和容器内存预算，再测堆/RSS、延迟、拒绝率及临时文件回收；不据单次探测改全局 multipart 上限。 |
| **TCFG-S6** | 路由容量与多租户公平性画像 | 等待规模输入 | 明确租户数、作业/队列基数、并发和公平性目标后，测 claim 查询、锁竞争与租户隔离；无数据前不切换队列模型。 |
| **TCFG-S7** | DST/misfire/readiness/retry 多副本组合恢复 | 独立验证，非配置 UX 扩建 | 仅按调度主链与发布风险制定组合演练；现有定向 SLA/PG 测试不等于部署级恢复通过。 |

### 条件暂缓与范围护栏

- **平台资源快照/恢复**：当前明确不属于租户配置包；只有平台运维提出独立需求、授权边界和恢复目标后再立项。
- **Excel 任意插件/SQL/动态 JSON 的通用语义扫描**：不作为待开发功能。校验继续限于文件安全、Schema、字段格式、租户引用和能阻断错误配置的业务约束。
- **模板/Pipeline/通道运行时漂移**：尚无证据证明本轮覆盖实例发生错误结果；只有获得可复现的实例、变更时间和行为差异后，才按具体对象建缺陷。

## Java 设计表达与可审查性（2026-10-08）

阶段 0–5 已完成代码实施与本地定向验证（LocalImplemented），CI Full Gate、隔离 sim 和性能复测仍待发布验收，不能标为全量闭环。调用关系、兼容裁定、资源所有权及证据统一见 [改进方案](../../plans/java-design-expression-improvement-plan-2026-10-08.md)。动态 Map、事务/锁/Outbox 顺序与 SDK 旧入口保留；常驻批量任务环境未重置或重启。

## 固定契约与协议值治理（2026-10-07）

本地实现与定向验收已完成；后端 PR #1160、前端 PR #284 均于 2026-10-07 合并（PR 元数据确认）。合并不单独证明 Full Gate、sim 或生产验收完成；这些验证状态以各自运行记录为准。不能按“全仓 S1192 清零”扩展范围或将动态 Map、SQL 业务状态集合机械统一。范围见 [治理计划](../../plans/typed-contract-enum-constant-governance-plan-2026-10-07.md)，本地证据见 [验收记录](../../audit/typed-contract-governance-verification-2026-10-07.md)。

## 静态分析与 suppression 治理（2026-10-12）

实施阶段与验收见[治理计划](../../plans/static-analysis-governance-plan-2026-10-12.md)，工具职责、门禁事实和例外细则见[静态分析治理标准](../../standards/static-analysis-governance.md)。Sonar、CodeQL、SpotBugs、IDE inspection 的工具职责、触发条件、门禁属性及例外流程已集中；生产 Java/YAML suppression 守护已扩围并有正反例测试。当前安全敏感五规则已复核，S2077 类级抑制已改为 sink 方法级，S5443 临时文件问题已修并有单文件 Sonar 证据。其余存量 suppression 仍需按规则分批复核；Sonar Code Smell 和最新主干全量扫描也未因规范/脚本落地而自动清零。2026-10-12 后续本地增量 Sonar 扫描覆盖 14 个 Java 文件，变更行 OPEN issue/hotspot 均为 0；新代码周期 OPEN issue 由 86 降至 68，其中 S2259 从 18 降至 0。扫描没有运行 Quality Gate，后续修复分支 CI 也尚待 PR 检查；这些状态以[治理计划](../../plans/static-analysis-governance-plan-2026-10-12.md)和[Sonar 运行手册](../../runbook/sonar.md)为准，不得把本地增量结果表述成 PR/Full Gate 通过。

## 部署与持续交付

Compose CD、生产拓扑、硬件起步规格和 Kubernetes/GitOps 最终目标的权威待办统一维护在 [Compose CD → Kubernetes GitOps 路线](../../runbook/compose-cd-roadmap.md#8-待办)。本总表只保留领域入口，避免复制 P0/P1/P2 checkbox 后产生状态漂移。

> 核查日期：2026-10-16。本文只登记当前仍有效的事项；历史分析和计划中的旧待办不计入本表。
> 状态分类、证据要求和归档规则见 [`../standards/document-governance.md`](../../standards/document-governance.md)。

> 本文早期的统计数字和日期快照可能已过期；后续以事项表、证据路径和最后核查日期为准，不以历史总数为准。

> 本轮复核结论：AI、使用率统计、维护/降级三项均已有部分基础能力，不能再按“从零未实现”处理；剩余项已在各表中拆成明确缺口。五类 Worker 的核心 Runtime/SPI 与当前整合代码的本地 Sim 主链已验证；2026-10-16 新库 `sim-harness all` 完整执行 04–30，28/28 通过，证据为 `tmp/log-artifacts/runs/sim-harness/sim-harness-20261016-030737-ee01e9751/sim-summary.txt`。Stage 29 覆盖模板生成、上传和预览，不执行 Apply；本地安全 bypass、测试拓扑与数据不能替代 staging/生产授权、容量和恢复验收。

---

## 一、状态总览

本表不再维护“完成 X 项”的汇总数字。数字会随历史快照、重复计划和外部验证状态变化而失真；当前判断以每条事项的状态、证据和最后核查日期为准。

| 状态 | 当前口径 |
|---|---|
| ✅ **完成** | 有代码、测试、门禁或验证记录支撑；完成项不再重复列入待办 |
| ⏳ **当前待做** | 本地仍有明确交付物，且没有被更新文档或决策替代 |
| 🔒 **外部阻塞** | 本地材料已准备，等待 staging、运维、DBA、业务方或外部凭据 |
| 🟡 **暂缓** | 已明确不立即实施，并记录触发条件和复审周期 |
| ❌ **不做** | 明确超出系统边界或收益不足，仅保留决策理由 |

### 当前核查边界（2026-10-08）

以下事项仍可从现行文档确认存在，但不能仅凭历史计划宣称“代码未完成”：

| 主题 | 当前归类 | 权威来源 |
|---|---|---|
| staging 真实恢复、容量、发布与回滚留档 | 🔒 外部阻塞 | [`full-project-test-plan.md`](../../testing/full-project-test-plan.md) |
| 生产 PG/Kafka/Redis HA、PITR 和真实故障演练 | 🔒 外部阻塞 | [`ha-readiness.md`](../../runbook/ha-readiness.md) |
| 前端 dry-run、跨日 DAG、批次日 replay 页面 | ✅ 已完成 | 本表 §二 FE-1/2/3 |
| CI dry-run guard、dry-run 审计与指标维度 | ✅ 已完成 | `DryRunGuardConventionTest`、`TAG_DRY_RUN` 及 worker/plugin 守护已落地 |
| Quartz → Wheel 时间轮替换 | ❌ 不做（旧提案已撤销） | [ADR-033](../../architecture/adr/ADR-033-quartz-to-wheel-scheduler.md)；当前继续使用 Quartz |
| 冷热分层、资源亲和 | 🟡 暂缓 | 对应 ADR 的触发条件 |

其余来源文档中的“未完成 / TODO / 缺口”必须按 [`document-governance.md`](../../standards/document-governance.md) 复核后，才能加入当前待办。

### 🟡 暂缓清单(2026-05-21 集中索引)

| 项 | ADR / 文档 | 触发条件 |
|---|---|---|
| ADR-024 冷热分层 | [ADR-024](../../architecture/adr/ADR-024-archive-tiering.md) §"实施触发条件" | 数据量 / 备份 / 监管阈值达 |
| ADR-027 资源亲和 / 地理调度 | [ADR-027](../../architecture/adr/ADR-027-resource-affinity.md) | K8s 自研调度需求出现 |
| ADR-022 v0.2 `*_history` 影子表 + OSS 对象锁 | [ADR-022](../../architecture/adr/ADR-022-forensic-audit-bundle.md) status | 7 年保留合规要求触发 |
| LIC-2 SBOM 嵌入 artifact | todo-master §H | 合规审计 / 客户 SBOM 要求 |

**环境分布**（可执行性切片）：

| 类别 | 当前结论 | 说明 |
|---|---|---|
| ✅ **本地可独立完成** | 本轮已完成 | RLS 运行账号校验、Trigger 真入口 E2E、Kafka 恢复验证、SDK 配置对齐和 Python 统一入口均有代码或测试证据 |
| 🔒 **本地不能做（挂起）** | 见 §九 | 需 ops / staging / prod / DBA / BIZ 配合；不使用易失真的汇总数字 |

---

## 二、ADR 优先级三阶段进展（priority-scope 镜像）

权威源：[系统职责范围](../../architecture/system-scope-boundary.md) + 各 ADR 顶部"范围边界（Scope Discipline）"小节 + `docs/agent-baseline.md` 的架构约束。

### 第 1 阶段 P0（已落 backend）✅

| ADR | 主题 | 落地证据 |
|---|---|---|
| ADR-012 | 失败分类 | V111 |
| ADR-023 | 多日历联动 | V112-V114 |
| ADR-025 | Workflow 静态校验 | 15 条规则全员到齐（V1-V15） |

### 第 2 阶段 P1（已落 backend）✅

| ADR | 主题 | 落地证据 |
|---|---|---|
| ADR-021 | 数据对账 v1.0 | V118 + DataQualityCheckExecutor + EFFECTIVE gate |
| ADR-022 | Forensic v0.1 | V116 + 同步 bundle + SHA-256 |
| ADR-026 | dry-run 全链路 | V115 + V117 + DryRunGuard SPI + L1/L2/L3 service + SUCCESS_DRY_RUN / FAILED_DRY_RUN 终态 + L3 SQL 静态检查（EXPLAIN 因规划副作用停用） / MinIO bucketExists / HTTP HEAD |

### 第 3 阶段（暂缓）

| ADR | 主题 | 触发条件未达 |
|---|---|---|
| ADR-024 | 冷热分层 | archive 行数未到阈值 |
| ADR-027 | 资源亲和 | worker_group ≥ 8 / 异构硬件 / 多机房 / 合规隔离 等条件未出现 |

### 前端能力（已完成）✅

| ID | 主题 | 完成证据 |
|---|---|---|
| **FE-1** | ADR-026 Console UI 演练模式 | `batch-console/src/components/dialogs/DryRunPlanDialog.vue` + Job 定义详情接线 |
| **FE-2** | ADR-018 跨日 DAG Console UI | `WorkflowMermaidViewer.vue` + `crossDayMermaid.test.ts` |
| **FE-3** | ADR-020/026 批次日重放与整批量日演练 | `BatchDayReplay.vue` 支持 REPLAY/DRY_RUN、EXISTING_INSTANCES/SCHEDULE_PLAN，提交归一化单测覆盖无副作用策略 |

### 横切关注点（历史编号，已完成）✅

| ID | 主题 |
|---|---|
| ~~**CC-1**~~ | CI lint 守护：step plugin 必经 DryRunGuard | ✅ |
| ~~**CC-2**~~ | audit + metric label 加 dry_run 维度 | ✅ |

> **状态校准（2026-09-11）**：CC-1/CC-2 已完成。证据为 `batch-worker-core` 的
> `DryRunGuardConventionTest`、`batch-common` 的 `BatchMetricsNames.TAG_DRY_RUN` 及相关审计字段。
> 本表保留编号用于追溯，不再作为当前待办。

---

## 三、⏳ 待做

### G6. 资源、并发与事务治理（2026-10-01）

权威审计：[resource-lock-pool-cache-transaction-audit-2026-10-01.md](../../audit/resource-lock-pool-cache-transaction-audit-2026-10-01.md)。代码侧 P1 已收口；以下只保留需要运行环境证据的事项。

| ID | 主题 | 状态 | 验收证据 |
|---|---|---|---|
| **RES-1** | Redis 完成态失败后的 Console 幂等数据库兜底 | ✅ | `ConsoleIdempotencyInterceptorTest`；V38 `batch.idempotency_record` |
| **RES-2** | 读副本 JDBC 执行期连接故障隔离 | ✅ | `ReadReplicaRoutingDataSourceTest`；需 staging 主从断链演练 |
| **RES-3** | 文件治理对象存储 I/O 与数据库短事务分离 | ✅ | `FileGovernanceCommitService`；需 MinIO 延迟/断连压测 |
| **RES-4** | Outbox scheduler 优雅关闭 | ✅ | `OrchestratorAsyncConfiguration`；outbox 重启后续投验证 |
| **RES-5** | 多副本连接池总量预算 | 🔒 外部阻塞 | 按 Pod 副本数、池上限、PgBouncer/PG `max_connections` 出具 staging 容量记录 |
| **RES-6** | 缓存 Redis 故障回源与配置失效告警 | 🟡 本地容器故障注入已补，目标拓扑容量与告警待验 | 2026-12-17 新增并运行 `ConsoleQueryCacheRedisFaultIntegrationTest`（真实 `valkey/valkey:8.1.10-alpine` 容器停机故障注入，验证 5 次连续回源 0 异常且 `batch.console.cache.failure{operation=read|write}` 精准递增，1/1 通过）+ `ConsoleConfigCacheInvalidationServiceTest`（11/11 通过）；目标部署拓扑下的真实回源 QPS 与告警送达仍待目标环境验证 |

不得把 RES-5/RES-6 的“代码已具备降级”写成“容量和告警已验证”；它们需要真实部署拓扑和故障注入证据。

### G7. 程序内配置 Key 读取治理 · P1/P2 · ✅ CFGKEY-1/2/3 已闭环，存量已清零；§4「第二批再评估」「第三批（测试源码）」「第四批（全工程字面量）」「第五批（缺归属类补齐）」已收敛

权威规范：[程序内配置 Key 读取治理](../../runbook/config-key-access-governance.md)。本项只治理生产代码中通过字符串 key 读取配置的场景，不一刀切 `@Value`、`spring.*`、JVM 系统属性、测试/压测 `-Dxxx` 参数。

| ID | 主题 | 状态 | 验收证据 |
|---|---|---|---|
| **CFGKEY-1** | P1 存量收敛：`batch.*` 直接读取与高风险 / 多字段同前缀 `@Value` 提取到 `@ConfigurationProperties` | ✅ 已闭环 | §4 清单 P1 7 条 + P2 3 条全部收敛；登记项及扫描数量会随代码变化，不在此复制易过期计数；以 `scripts/ci/check-config-governance.py` 和 `scripts/ci/check-direct-config-key-access.py --report` 的当前输出为准。|
| **CFGKEY-2** | CI 报告模式：生成直接 key / `@Value` inventory，区分 `PROJECT_CONFIG`、`SECRET_CONFIG`、`SPRING_INFRA`、`JVM_SYSTEM`、`TEST_ONLY` | ✅ 已闭环 | `scripts/ci/check-direct-config-key-access.py`（`--report`/`--json`/`--write-baseline`/`--check-baseline`）已登记 `scripts/ci/README.md`，接入 Full Gate `static-checks` 报告模式并上传 `build/config-key-access.json` 产物（30 天），不阻断历史存量 |
| **CFGKEY-3** | CI 增量拦截：只阻断新增高风险 `batch.*` 直接读取和敏感 `@Value`，历史存量走 baseline | ✅ 已闭环 | `--check-baseline` 接入 PR Gate `PR_DIRECT_CONFIG_KEY_BASELINE`（java/ci 触发）和 Full Gate `FULL_DIRECT_CONFIG_KEY_BASELINE`（main push 回退），只对相对基线新增的高风险命中失败。基线已清零并删除；缺少基线时按 0 增量硬门禁执行，现有白名单 1 项保留。|

本项不要求把 `local.server.port`、`java.io.tmpdir`、`user.home`、`spring.application.name` 等合理例外强行改造；否则会制造噪声和第二事实来源。

存量清零：第一批收敛后基线仍剩 11 条 `batch.*` 高风险读取，后续已提取为 `@ConfigurationProperties`，基线归零（过程见[治理文档 §4.1](../../runbook/config-key-access-governance.md)）。当前门禁对相对基线新增的高风险读取执行阻断；登记数量以检查脚本输出为准，不在此维护易过期的静态计数。脚本会忽略注释，避免迁移说明中的 `@Value` 示例被误报。

第二批再评估（2026-10-06 收敛）：治理文档 §4 明确保留的 4 项已全部完成，均为**去重与集中**、不新增业务配置语义、不迁移 key。

| 项 | 收敛去向 |
|---|---|
| `spring.datasource.url` / `spring.data.redis.*` 只读 inspector | `RuntimeInfrastructureInspector`（batch-common），平台URL读取环境，Redis消费客户端同一DataRedisConnectionDetails；供两个守卫复用，不复制框架默认值 |
| `spring.application.name` 统一读取 | `ApplicationNameProvider`（batch-common，含供早期装配使用的静态变体）；默认值仍由各调用方传入 |
| worker `maxConcurrentTasks` 重复 `@Value` | `WorkerConcurrencyProperties`（`batch.worker.max-concurrent-tasks`，保留原 key 与默认值） |
| worker 本地路径默认值集中 | `PrivateTempFiles.tempRoot()` / `resolveUnderTempRoot()`（batch-common）；`java.io.tmpdir` 仍为 JVM 系统属性，不包装成业务配置 |

`RuntimeInfrastructureInspector` 的引入同时解除了 §6 阶段 2 中 `BatchSecurityProperties#spring.datasource.password` 白名单条目的复查条件（只读 inspector 已就位），该条目的白名单登记仍保留，仅作为“明确允许的例外”。`sdk/java/core` 的 `ShellAtomicHandler` 有意不接入临时目录策略：`batch-worker-sdk` 是对外发布的独立制品，刻意不依赖 `batch-common`。

第三批：测试源码口径与字面量收敛（2026-10-06）：

- **口径**：`src/test` **不拦截、不进基线**（测试本就要用 `MockEnvironment#withProperty(...)` /
  `@SpringBootTest(properties = ...)`），但扫描器 `--report` / `--json` 新增 TEST_SOURCE 快照，
  让「测试里新硬编码了哪个 key」可见；新增读取类型 `TEST_PROPERTY_FIXTURE`、`TEST_PROPERTY_ENTRY`。
- **收敛原则**：精确读取点（`System.getProperty(...)` / `@Value("${...}")` / `withProperty("key", ...)`）
  若 key 有归属类，一律引用其公开常量，不再重复字面量。
- **收敛清单**：`java.io.tmpdir` → `PrivateTempFiles.TEMP_ROOT_PROPERTY`（batch-common）/ `ShellAtomicHandler.TEMP_ROOT_PROPERTY`（sdk/java/core，不依赖 batch-common）；`local.server.port` → `ConsoleInternalBaseUrlResolver.LOCAL_SERVER_PORT_KEY` / `LOCAL_SERVER_PORT_PLACEHOLDER`（batch-console-api）；`spring.kafka.bootstrap-servers` → `TriggerKafkaProducerConfiguration.BOOTSTRAP_SERVERS_KEY`（batch-trigger）；`batch.test.storage.backend` → `AbstractIntegrationTest.s3BackendActive()`（batch-test-support，判定与既有 `storageBackend()` 同源，三处 `@EnabledIf` 的本地重复方法删除）。
- **保留不改**：`user.dir`、`maven.multiModuleProjectDirectory`、`boundedContext.report` —— 由 JVM / Maven / 测试自身注入，无应用侧归属类，扫描器归 `TEST_ONLY` / `JVM_SYSTEM`（原先被误判为 `PROJECT_CONFIG`，本轮修正分类口径）。
- **夹具字面量 `properties = {"key=value"}` 保留**：量大且多为一次性覆盖，收敛收益低于改动成本，key 改名风险由 TEST_SOURCE 聚合段暴露。
- **量级变化**：生产命中 27 → 21（`--check-baseline`：新增高风险 0 项、白名单 1 项）；测试源码精确读取点 16 → 5（`TEST_PROPERTY_FIXTURE` 2 → 0、`VALUE_INJECTION` 1 → 0、`SYSTEM_PROPERTY` 13 → 5），夹具字面量 209 → 208（仅 `TriggerKafkaProducerConfigurationTest` 一处改为常量）。
- **扫描器口径修正**：`VALUE_INJECTION` 的 key 只取标识符形态，使 `@Value("${" + X.KEY + "}")` 这类「已收敛到常量」的写法不再被误报为字面量 key（收敛到常量正是目标状态，报成违规等于惩罚正确做法）。

第四批：全工程字面量收敛（2026-10-06，口径见 [治理文档 §4.2](../../runbook/config-key-access-governance.md)）：

- **背景**：仓库里大量「同一字符串概念，一处用常量、一处写裸字面量」；典型是同一个方法里旁边已引用
  `PipelineRuntimeKeys.TRACE_ID`，紧邻的 `detailSummary.put("externalRequestId", ...)` 仍是字面量。
- **判据**：字符串**充当键或状态值**且**已有归属类**才收敛；缺归属类的登记待办，不新建常量。
- **收敛清单**：
  - 审计字段（`operationType`/`operationResult`/`operatorType`）→ `FileAuditOperationType` /
    `OperationResult` / `AuditLogConstants`，23 处；
  - dispatch 链路键 → 新建 `DispatchRuntimeKeys`（模块内键表，29 处）；跨模块的 `dryRunSkipped`
    登记在 `PipelineRuntimeKeys`；
  - `batch-worker/*` 的 pipeline attributes 键 → `PipelineRuntimeKeys`，243 处；
  - 枚举码值 → 对应枚举 `code()`：`FileStatus` / `FileReceiptStatus` / `OperationResult` /
    `FileAuditOperationType`，脚本 84 处 + 人工 18 处；
  - 审计操作者 → 新增 `AuditLogConstants.OPERATOR_TYPE_API`，console-api 3 处收敛；
    `FileGovernanceScheduler.ACTOR_SYSTEM` 改引 `AuditLogConstants.OPERATOR_TYPE_SYSTEM`。
- **契约补全**：`FileReceiptStatus` 增 `NONE`——DDL `ck_file_dispatch_receipt_status` 允许
  `('NONE','PENDING','SUCCESS','FAILED')` 且默认 `'NONE'`，枚举此前只有 3 个值，导致 3 处只能写裸 `"NONE"`。
- **明确不改**：MyBatis mapper 参数名（`params(...)` / `@Param("x")`）、`@JsonAlias`、出站响应体字段名
  （`plannedAction`，无归属类）、同名不同域的字面量（`retryPolicy` 的 `"NONE"`、`receipt_policy` 的
  `"NONE"`/`"SYNC"`、`result_version.status` 的 `"ARCHIVED"`）、无归属类的 `sourceType("GENERATED")`。
- **遗留登记**：`PlatformRuntimeValues`（batch-worker/core）持有一份与 `PipelineRuntimeKeys` /
  `StructuredLogField` 同值的私有常量表，服务 MyBatis 参数构造；是否合并单独评估。
- **顺带修复**：`batch-e2e-tests` 的 `ExportStorageFailureE2eIT` 残留本地 `s3BackendActive()`，与第三批
  在 `AbstractIntegrationTest` 新增的 `public static` 版本签名冲突（子类降权限），本轮删除。

第五批：缺归属类补齐（2026-10-06，口径与清单见 [治理文档 §4.2](../../runbook/config-key-access-governance.md)）：

- **背景**：第四批按判据把「缺归属类」的 34 处登记为待办、不新建常量。本轮按明确授权补齐归属类，全部收敛
  （74 处引用点，另删除 3 个同义别名常量）。
- **补齐的归属类**：
  - 新建 `NodeOutputKeys`（batch-common）——ADR-009 节点产出键 / ADR-041 count 信封里**没有 attributes 归属类**
    的键（`inputCount` / `outputCount` / `batchKey`）。放 batch-common 是因为生产方（各 worker adapter）与消费方
    （orchestrator `CountContinuityOutboxService` / `WorkflowGraphValidator`）都要看见同一份键名；与 attributes 键
    同名同义的产出键仍复用各自键表常量，**不**新建同义别名。收敛 14 处。
  - 新建 `ImportRuntimeKeys`（batch-worker/import）——import 模块内跨类共享的 attributes / file_record metadata
    键（`successCount` / `failedCount` / `manualReviewRequired` / `charsetSuspect` / `replacementCount` /
    `detectedCharset` / `lastBadRecord` / `lastProcessedRecordNo` / `lastErrorCode` / `lastErrorMessage`）；
    `LoadStep` 的两个私有同义常量删除改引本表。收敛 31 处。
  - 新建 `ExportRuntimeKeys`（batch-worker/export）——export 跨 stage 私有键（`exportPayload` / `exportBatch` /
    `exportCharset` / `exportWithBom` / `exportLineSeparator` / `exportDataRef`）。收敛 22 处。
  - 扩 `PipelineRuntimeKeys.PAYLOAD` / `STEP_CODE`（跨模块 pipeline attributes 键），并删除
    `DefaultStepExecutionAdapter` 的私有同义别名 `CONTEXT_PAYLOAD`、收敛 `DefaultTaskExecutionWrapper` 写入点。
    收敛 6 处。
  - 扩 `ProcessRuntimeKeys.PROCESS_STAGING_MODE`（`processStagingMode`）。收敛 1 处。
- **同批收口**：`DefaultProcessStageExecutor` 的 output_summary `batchKey`、`ProcessPublishedCountVerifier` 的
  evidence `batchKey` 与产出键同名同义，一并改引 `NodeOutputKeys.BATCH_KEY`。
- **明确不改**：`SqlTransformComputeSpec.RESERVED_PARAMS` / `PARAM_BATCH_KEY` 等 SQL 参数名；
  `output_summary` 的 `stepCode` / `stage` / `implCode` / `tenantId` / `workerId` 等展示字段；只在单个类内流通的
  私有键（`parseSkippedCount` / `snapshotMode` / `totalAmount` 等）保留为类内常量。
- **顺带满足守护**：改既有行触发的 5 处 `== null` / `!= null` 统一改用 `EmptyChecks`（零行为变更）。

### A. POSITIONAL-ARGS 治理（V6-P2-POSITIONAL-ARGS）· P2 · ✅ 已闭环

> 状态：v4 已闭环，并行会话产出 + 守护测试到位。历史方案见 [docs/coding-conventions.md](../../coding-conventions.md)。docs/agent-baseline.md "调用方约束" 子节由本方案沉淀。

历史详细计划项（POS-1 ~ POS-5）已全部完成，归 §五。

### B. Query Record 工厂 · P2 · ✅ 已闭环

QF-1/QF-2/QF-3 全部完成，包含守护测试 `QueryRecordConstructionConventionTest`。归 §五。

### C. ADR-009 Stage 4（业务方按需触发）· P2 deferred

| ID | 主题 | 来源 |
|---|---|---|
| **ADR9-S4** | 7 workflow 配 DSL 引用上游节点 output | hardening-backlog v6 / ADR-009-workflow-param-dsl.md |

> 状态：Stage 1 / 1.2 / 2 / 3 代码 ✅（`DefaultWorkflowNodeDispatchService.mergeNodeParams` 集成 `WorkflowParamResolver` + 4 worker `*StepExecutionAdapter` 填 `NODE_OUTPUTS`）。Stage 4 deferred — 现 seed 节点间 `mergeUpstreamPartitionOutputs` 自动透传 `fileId` 已够用，业务方设计跨节点参数串联时按 §10 文档配。

### D. ADR-010 灰度 + 物删 · 已完成（历史记录）

> ADR-010 的异步 Kafka 路径已固化为唯一路径，灰度开关和同步 HTTP 适配器已删除。以下旧清单不再是待办或操作指引；当前架构以 [`ADR-010`](../../architecture/adr/ADR-010-trigger-async-decoupling.md) 与 [`Trigger 运维手册`](../../runbook/trigger-operations.md) 为准。

| ID | 主题 | 来源 | 关联门禁 |
|---|---|---|---|
| **ADR10-S6/S7** | 灰度、唯一异步路径及旧同步入口清理 | ADR-010 实施后记 | 已完成；不再执行旧灰度 SOP |

> 注意：旧版本评估快照中的分阶段状态只用于还原历史，不应重新登记为当前待办。

### E. Quartz → HashedWheelTimer · 已撤销（历史记录）

> [ADR-033](../../architecture/adr/ADR-033-quartz-to-wheel-scheduler.md) 已于 2026-07-23 标记 `Superseded`，Wheel 运行路径已移除，当前统一使用 Quartz。下表旧切换任务与阈值均已失效，不是待办；若未来重新评估，须基于新的容量证据另立决策。
>
> 以下仅保留原计划条目作为历史记录，不应执行或纳入当前待办。

| ID | 主题 | 来源 |
|---|---|---|
| **QZ-pre-1** | 业务方明确 cron 精度 SLA | quartz-replacement-design:848 |
| **QZ-pre-2** | cron 兼容性扫描确认 L/W/# 表达式为 0 | quartz-replacement-design:849 |
| **QZ-pre-3** | trigger_runtime_state schema DBA 评审 | quartz-replacement-design:850 |
| **QZ-pre-4** | trigger_request fire 唯一约束不冲突验证 | quartz-replacement-design:851 |
| **QZ-prep-1** | Redis ShedLock 在 trigger 模块就位 | quartz-replacement-design:855 |
| **QZ-prep-2** | Quartz `auto-start=false` 切换路径验证 | quartz-replacement-design:856 |
| **QZ-prep-3** | 4 个 Quartz health metric 在 Grafana 显示 | quartz-replacement-design:857 |
| **QZ-decision-1** | 集成测试矩阵全部通过 | quartz-replacement-design:861 |
| **QZ-decision-2** | 性能测试达标 | quartz-replacement-design:862 |
| **QZ-decision-3** | failover IT 100 次循环无双 fire / 漏 fire | quartz-replacement-design:863 |
| **QZ-stage-1** | Staging 环境跑 2 周无回归 | quartz-replacement-design:867 |
| **QZ-stage-2** | 生产灰度方案制定与验证 | quartz-replacement-design:868 |
| **QZ-stage-3** | 监控告警 3 项就位（QPS/lag/duplicate）| quartz-replacement-design:869 |
| **QZ-rollback-1** | 回滚配置项验证过 | quartz-replacement-design:873 |
| **QZ-rollback-2** | Quartz 数据迁回 SQL 验证 | quartz-replacement-design:874 |
| **QZ-rollback-3** | trigger_runtime_state 表保留不删 | quartz-replacement-design:875 |

### F. Workflow 设计规范 8 校验项 · P1

> 性质：设计 review checklist，非实施工作。Workflow 写入数据库前 PR review 时勾选。

| ID | 主题 | 来源 |
|---|---|---|
| **WF-design-1** | GATEWAY 节点显式写 joinMode | workflow-dependency-guide:323 |
| **WF-design-2** | joinMode=N_OF 必须带 joinThreshold | workflow-dependency-guide:324 |
| **WF-design-3** | 非 START 节点至少一条入边 | workflow-dependency-guide:325 |
| **WF-design-4** | 非 END 节点至少一条出边 | workflow-dependency-guide:326 |
| **WF-design-5** | JOB 节点 related_job_code 有效性验证 | workflow-dependency-guide:327 |
| **WF-design-6** | CONDITION 边 condition_expr 必须配置 | workflow-dependency-guide:328 |
| **WF-design-7** | Workflow 不能有循环 | workflow-dependency-guide:329 |
| **WF-design-8** | workflow definition enabled=true | workflow-dependency-guide:330 |

### G. 删除策略决策清单 · P1 · ✅ 已落地为 PR 模板

5 项 checklist 嵌入 `.github/PULL_REQUEST_TEMPLATE.md` "涉及删除语义的接口" 段，reviewer PR-time 勾选即可。同模板顺带嵌 4 类常见 review checklist（console-api / 字典 / 方法参数 / i18n / 规范条款）。

### G2. REST / Command API Toggle 语义治理 · P2 · ✅ 已完成

| ID | 主题 | 来源 | 状态 |
|---|---|---|---|
| ~~**API-TOGGLE-1**~~ | 6 个 `POST .../toggle?enabled=` 接口命名与显式状态契约收敛 | [docs/api/console-api-protocol.md](../../api/console-api-protocol.md) | ✅ 2026-09-27 统一改为 `PATCH .../enabled`，前端及测试已切换，旧接口已删除 |

<a id="platform-evolution"></a>

### G3. 批量平台能力演进 · P0/P1/P2 · 🟡 部分完成，证据待收口

| ID | 主题 | 来源 | 状态 |
|---|---|---|---|
| **PLAT-OTEL-1** | OpenTelemetry 全链路运行验收：Console/API → Trigger → Orchestrator → Kafka → Worker → Report | [`platform-capability-evolution-plan-2026-09-26.md`](../../plans/platform-capability-evolution-plan-2026-09-26.md) | 🟡 Worker MDC 最小字段集已补齐；运行证据采集脚本和验收步骤已补；真实链路、Tempo/Loki 关联和告警触发仍需 staging 证据 |
| **PLAT-BP-1** | 背压与容量大盘收口：admission、claim/report、Outbox、Kafka lag、Hikari、PG 锁等待、Worker lease | 同上 | 🟡 容量仪表盘、Prometheus 告警和证据脚本已补；真实压测阈值和容量结论仍需 staging |
| **PLAT-WR-1** | 五类 Worker Runtime / SPI 行为一致性复核 | 同上 | ✅ 核心实现和本地 Sim 已完成；🔒 staging/生产级证据仍需补齐 |
| **PLAT-KEDA-1** | KEDA staging 验证：dynamic sharding + backlog / lag 扩缩 + drain | 同上 | P1；需要真实 K8s + KEDA operator |
| **PLAT-GITOPS-1** | GitOps staging 接入 | P1；外部阻塞，平台运维负责接入 | 确认 staging 与生产集群、运维仓及权限、Argo CD、Helm values 和镜像仓凭据。按环境配置 Flagger、Prometheus/ServiceMonitor、流量路由及可选通知。用配对发布清单验证 promotion PR、Argo CD 同步和 staging smoke。[接入手册](../../runbook/gitops-onboarding.md#1-前置依赖清单) |
| **PLAT-CDC-1** | CDC / Streaming 方案设计 | 同上 | P2；业务触发后再立项 |

### G4. Console AI 助手与成本治理 · P1/P2 · 🟡 本地开发已收口，治理证据待外部验收

权威方案：[`ai-assistant-contextual-experience-and-cost-governance-2026-09-29.md`](../../plans/ai-assistant-contextual-experience-and-cost-governance-2026-09-29.md)。本节只登记仍可能实施的后端工作；AI 方案中的暂缓和不做项单独列出，不能当作当前开发任务。

| ID | 主题 | 状态 |
|---|---|---|
| **AI-CTX-1** | 版本化页面上下文、会话语义、租户/角色授权、领域拒答和来源引用契约 | ✅ v1 白名单上下文、SSE 流式回复、服务端取消、多轮上下文、会话所有者隔离、删除和过期清理均已落地；完成响应返回去重后的结构化来源名称，配对前端已展示引用且不暴露片段或相似度 |
| **AI-COST-1** | 输入/输出 token 上限、并发舱壁、日/月预算、provider 错误分类、成本与拒答指标 | 🟡 后端已实现 provider 费率估算、原子月预算预留、UTC 台账和摘要 API；2026-12-16 本地真实 provider 实测已验 `openai-compatible`（`deepseek`）费率回落、`cost_status=PRICED`、`console_ai_monthly_usage` / `cost-summary` 精确入账及月预算耗尽拦截（`RATE_LIMITED`、零外发、零预留泄漏）；剩余供应商真实账单对账及 staging 并发/故障验证（见 [`console-ai-live-provider-eval-2026-12-16.md`](../../verifications/console-ai-live-provider-eval-2026-12-16.md)） |
| **AI-AUDIT-1** | AI 审计默认只保留元数据/哈希/成本信息，复核原文预览留存策略和查询权限 | 🟡 新请求原文预览默认关闭并暴露成本/token 字段；历史预览清理、生产留存和审计查询角色合规确认仍待做 |

Spring AI 2.1.0 + Spring Boot 4.2.0 已在本次依赖升级中实施并完成本地全栈验证；真实 provider、缓存计费与目标环境验收见[升级评估](../../audit/spring-ai-2-1-boot-4-2-upgrade-assessment-2026-11-23.md)。

以下是已冻结的范围决策，不重新排成开发待办：

| 决策 | 范围 | 状态 |
|---|---|---|
| **AI-DEC-1** | Spring AI M3 → GA | ✅ 根 POM 已升级到 Spring AI 2.1.0 与 Spring Boot 4.2.0，本地全栈验证完成；真实 provider 与目标环境待验收 |
| **AI-DEC-2** | 外部 AI provider 契约接入 CI | ❌ 不做；需要外部 secrets，保留人工/受控验证方案 |
| **AI-DEC-3** | AI 上线判定和受控试生产 | 🟡 暂缓，等待真实质量/成本证据 |
| **AI-DEC-4** | Phase 3 AI 直接写操作/HITL | 🟡 后置，继续复用现有审批闭环 |

### G5. Console 使用率统计 · P1/P2 · 🟡 本地日聚合已落地，生产对账与保留策略待外部验收

权威方案：[`console-usage-statistics-plan-2026-09-29.md`](../../plans/console-usage-statistics-plan-2026-09-29.md)；前端配套清单见配对仓库 `batch-console/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md`。第一版只做可解释的 PostgreSQL 日聚合，不引入 Kafka、ClickHouse 或通用行为分析平台。

| ID | 主题 | 状态 |
|---|---|---|
| **USAGE-1** | 固化指标目录、成功口径、数据来源优先级、权限和保留期 | ✅ 后端指标来源、成功口径、租户权限和派生数据边界已固化；长期保留期仍需运维策略确认 |
| **USAGE-2** | Flyway `console_usage_daily` 月分区、严格 RLS、索引和保留策略 | ✅ V216 已落地分区、严格 RLS 和索引；长期分区保留/归档仍需 staging 策略 |
| **USAGE-3** | 后端事件标准化、有界批量 upsert、`usage-summary` DTO/API/OpenAPI | ✅ 已落地操作审计投影、并发累加 upsert 和独立 summary 契约；当前为同步 best-effort 投影，有界异步批量明确不在本轮范围 |
| **USAGE-4** | 与前端埋点、操作审计和业务终态对账，补齐租户隔离/并发/失败语义测试 | 🟡 新增真 PG 集成测试覆盖并发累加、RLS 隔离和事务租户上下文；前端展示/业务结果对账及 staging 容量与保留策略仍待验证，接口不能替代业务结果对账 |

### G6. Console 维护与服务降级完善 · P0/P1 · 🟡 基础能力已落地，增强项未完成

权威方案：[`../plans/maintenance-degradation-hardening-plan-2026-09-29.md`](../../plans/maintenance-degradation-hardening-plan-2026-09-29.md)。本项只完善现有维护模式、下游降级、前后端状态契约和多副本收敛，不扩展为通用服务治理平台。

| ID | 主题 | 状态 |
|---|---|---|
| **MAINT-BE-1** | PostgreSQL 维护状态唯一事实源、版本 CAS、实例确认和重启恢复 | 🟡 V215 已落地；已实现启动读取、5 秒轮询、版本 CAS 和失联写保护，双实例/staging 证据待补 |
| **MAINT-BE-2** | 维护 503 body/header、权限绕过和审计契约收口 | ✅ 后端 503 body、`X-Maintenance`、`Retry-After`、版本 Header、管理员热切换和审计已收口；细粒度旁路权限与前端联测仍按后续边界治理 |
| **DEGRADE-BE-1** | `X-Degraded-Source` 标准化输出，读 fallback / 写 fail-fast 守护 | ✅ 后端 fallback 统一写来源 Header，写路径继续 fail-fast；配对前端已完成 Header 消费、桌面/移动提示及受控恢复联测，其他下游和真实移动设备仍按环境验收项管理 |
| **DEGRADE-BE-2** | 复用现有 Micrometer 增加维护状态、维护 503、fallback 比例和耗时告警 | ✅ 后端维护状态 gauge、维护请求结果、下游 fallback 计数、副本健康和容量/背压告警已补；真实阈值校准待 staging |
| **MAINT-JOINT-1** | 双 Console 实例维护切换、下游断路器和恢复联测 | 🔒 需多实例/staging 环境验证 |

明确不做：服务网格、通用动态路由、工单/通知中心、独立配置中心和写接口自动成功降级。

### G7. CI 外部 Actions 版本治理 · P2 · 🟡 基线升级已验证，镜像链路待补证据

专题记录：[`ci-external-action-upgrade-review-2026-09-30.md`](../../audit/ci-external-action-upgrade-review-2026-09-30.md)。责任范围：仓库 CI/发布流程维护者。2026-10-01 复核确认通用 Action、Hadolint、SBOM Action、Squawk 和 oasdiff 已升级，相关 PR 门禁及最新 `main` Full Gate/CodeQL 已通过；Docker Buildx/Bake 的真实镜像 workflow 尚无升级后运行记录，继续单列。

| ID | 主题 | 状态 |
|---|---|---|
| **CI-ACTION-1** | checkout、setup-python/java/node/go、upload-artifact 与 Hadolint Action 升级 | ✅ 已统一升级，相关 PR 门禁及最新 `main` Full Gate/CodeQL 已通过；self-hosted runner 和 GHES 兼容性仍按部署环境单独确认 |
| **CI-ACTION-2** | Docker Buildx setup action v3→v4、Docker Bake v6→v7 | 🟡 引用和静态门禁已完成；仓库尚无升级后的真实镜像 workflow 运行记录，需在下一次镜像构建时确认缓存、driver 和元数据 |
| **CI-ACTION-3** | 其余第三方 Action、扫描器和浮动版本引用复核 | 🟡 已完成盘点并保留兼容引用；自动版本更新 PR 已随 [#1516](https://github.com/pinpols/file-batch-system/pull/1516) 关闭，保留季度人工升级。扫描器及发布 Action 按上游安全公告和契约单独复核 |
| **CI-SEC-1** | Gitleaks 8.30.1 CI Linux artifact 正向/负向检测验证 | ✅ Docker linux/amd64 基础正负样例及 PR/Full Gate 安全扫描已通过；该证据不替代后续规则更新与新增密钥类型回归 |
| **CI-SEC-2** | 更新 Squawk CLI 与 oasdiff 固定版本 | ✅ 已升级到 Squawk `2.65.0` / oasdiff `1.32.1`，OpenAPI 变更门禁已实跑；无迁移变更时 Squawk 按规则跳过，下一次迁移继续验证兼容/破坏样例 |

### G8. 随机数 / 加密 / ID 治理 · P1/P2 · ✅ 已完成

专题审查：[`../review/random-crypto-id-review-2026-10-01.md`](../../review/random-crypto-id-review-2026-10-01.md)。责任范围：后端安全基础库与五语言 SDK。当前结论是服务端主加密算法选型基本正确，未采用 Snowflake；本地可修的 SDK 随机质量、业务编号碰撞余量、KMS 启动期校验和请求签名输入边界已完成。

| ID | 主题 | 状态 |
|---|---|---|
| **CRYPTO-ID-1** | TypeScript SDK claim/report `Idempotency-Key` 从 `Math.random()` 改为 `node:crypto.randomUUID()` | ✅ 已完成 |
| **CRYPTO-ID-2** | Rust SDK idempotency-key / signing nonce 从时间种子 xorshift 改为 `getrandom` CSPRNG | ✅ 已完成 |
| **CRYPTO-ID-3** | `IdGenerator.newBusinessNo` 随机后缀从 8 hex 扩到 16 hex，修正 `newBusinessNoBatch` 注释/测试 | ✅ 已完成 |
| **CRYPTO-ID-4** | KMS key 启动期校验 AES key 长度（16/24/32B）和 `defaultKeyRef` 存在性 | ✅ 已完成 |
| **CRYPTO-ID-5** | 请求签名 header 增加 timestamp / nonce / signature 长度与格式边界 | ✅ 已完成 |
| **CRYPTO-ID-6** | Go SDK 处理 `crypto/rand.Read` 错误，失败时 fail-fast | ✅ 已完成 |

### H. 合规收尾 · P3

| ID | 主题 | 来源 | 状态 |
|---|---|---|---|
| ~~**LIC-1**~~ | NOTICE 文件 copyright + 上游聚合完整化 | license-risk-assessment:171 | ✅ 2026-05-01 NOTICE 升级：从 16 行指针式扩到 ~110 行，聚合 Spring Boot/POI/Kafka/Flyway/MyBatis/MinIO/Logback/SLF4J 等 20+ 主要上游 attribution（满足 Apache-2.0 §4(d)）|
| **LIC-2** | SBOM 与第三方清单嵌入 artifact | license-risk-assessment:173 | 🟡 **暂缓** — 🔒 部分 ops(本地能改 maven,CI 注入 + artifact 校验需 ops);触发条件:合规审计 / 客户 SBOM 要求时启动 |
| ~~**LIC-3**~~ | 新依赖 license 检查与约束 | license-risk-assessment:174 | ✅ 2026-05-01 `scripts/ci/check-dependency-licenses.sh` 落地 |

### I. Worker 灰度升级 runbook 验证 · P2

> 本地 E2E 已覆盖 drain 发起与 claimed-tasks 查询、心跳指令驱动真实 Kafka listener 暂停、超时接管和 force-offline 回收；真实 Pod 驱逐、负载均衡与多副本滚动升级仍需 staging worker 集群 — 见 §九。

| ID | 主题 | 来源 |
|---|---|---|
| **WK-up-1** | ✅ 本地 E2E 已验证 drain 发起、claimed-tasks 查询和心跳驱动 Kafka listener 暂停；staging 验证真实 Pod | rolling-upgrade-workers:76 |
| **WK-up-2** | ✅ 本地 E2E 已验证超时后 Orchestrator 回收；staging 验证真实重调度 | rolling-upgrade-workers:77 |
| **WK-up-3** | ✅ 本地 E2E 已验证 force-offline 即时回收；staging 验证紧急操作流程 | rolling-upgrade-workers:78 |

### J. @Deprecated forRemoval 物删积压 · P3

> 代码线索：grep `forRemoval=true`
> 🔒 DEP-1 需灰度门禁，DEP-3/4/5 已物删；DEP-2 本地可做 — 见 §九

| ID | 主题 | 代码位置 | 备注 |
|---|---|---|---|
| ~~**DEP-1**~~ | `HttpOrchestratorTriggerAdapter` 物删 | batch-trigger:HttpOrchestratorTriggerAdapter.java:27 | ✅ 已随 ADR-010 唯一异步路径落地完成；保留历史记录 |
| ~~**DEP-2**~~ | `BatchSecurityProperties.testingOpen` 物删 | batch-common:BatchSecurityProperties.java:45,51 | ✅ 已完成；代码与配置键已物理删除，保留历史记录 |
| ~~**DEP-3**~~ | `ConsoleAlertRoutingExcelController` 4 处旧端点物删 | batch-console-api | ✅ 2026-05-01 物删 + OpenAPI 同步 |
| ~~**DEP-4**~~ | `ConsoleFileTemplateExcelController` 4 处旧端点物删 | batch-console-api | ✅ 同上 |
| ~~**DEP-5**~~ | `ConsoleResourceQueueExcelController` 4 处旧端点物删 | batch-console-api | ✅ 同上 |

### K. 代码内 follow-up · P3 · ✅ 已完成

| ID | 主题 | 代码位置 |
|---|---|---|
| ~~**EXT-1**~~ | V5-P2-4-ext: JOB / BATCH compensation happy-path | ✅ `DefaultCompensationServiceTest` 已覆盖 JOB/BATCH submit happy-path（约 269-328 行）；原 TODO 索引已过期 |

### L. 历史一次性失败修复 · P3 · ✅

`HIST-1` 4 个 E2E ConditionTimeout 失败已修（2026-05-01 的历史记录；当时结论见已归档的 `docs/testing/full-project-test-plan.md`，不代表当前 E2E 状态）。

### M. IPv6 Happy Eyeballs 渐进治理 · P1

权威方案：[`ipv6-happy-eyeballs-rollout-2026-09-24.md`](../../plans/ipv6-happy-eyeballs-rollout-2026-09-24.md)。本事项采用 transport 抽象和应用级适配器，不做全工程直接替换。

| ID | 主题 | 状态 |
|---|---|---|
| **HE-1 ~ HE-4** | 平台 transport、JDK 外部调用迁移、全地址 SSRF、既有 OkHttp DNS 对齐 | ✅ 已完成 |
| **HE-5** | IPv4/IPv6 黑洞与单栈/双栈故障注入 | ✅ 本地已完成，staging 证据归 HE-7 |
| **HE-6** | 五语言 SDK 控制面 HTTP 双栈治理 | ✅ 本地已完成；生产同构网络全矩阵归 HE-7 |
| **HE-7** | staging DNS/路由/NetworkPolicy/出口代理验证 | 🔒 外部阻塞 |

---

## 四、🟡 半成

### V6-P2-EXCEL-GODCLASS 6/7 完成

- 进度：6 个 god class 拆完平均 -67% LOC，1 个保留
- 保留项：`ConfigPackageExcelValidator` 874 LOC — 已是 single-purpose validator，内部 8 个 `validateXxxRows` 共享 cross-reference 数据，split 反而 fragment + overhead → 评估为"不拆"
- 来源：hardening-backlog v6
- 下一步：无（评估为完整状态，7 类标 6/7 是因第 7 类决定不动）

### V5-P1-1 ADR-009 Workflow DSL · 代码 100%，业务配置 0%

- 代码：Stage 1（V72）/ 1.2（worker outputs）/ 2（`WorkflowParamResolver` 160 LOC + 10 单测）/ 3（`mergeNodeParams` 集成）全栈
- 业务：Stage 4（7 workflow 配 DSL）deferred，等业务方触发
- 来源：hardening-backlog v6 / project-assessment v1

### ADR-010 Stage 6 灰度 / Stage 7 物删

- 状态：文档 + 代码 ✅，operational 0%
- 未做：见 §三-D
- 🔒 全部 7 项需 ops / staging / prod — 见 §九

### Worker 4 模块单测密度（V6-D-5）✅

- 已完成：4 个 `Default*StageExecutor` 均已有 5 个以上场景；Import / Export / Process / Dispatch 的 `*StepExecutionAdapterTest` 均补齐 5 个核心契约场景。
- 来源：hardening-backlog v6

### 历史 flaky 测试根治 ✅

- `JobLaunchToFinishLifecycleIntegrationTest`：失败上报补齐 claim 生成的 `partitionInvocationId`，恢复 CAS 真实契约后取消禁用。
- `RlsStrictModePreflightIntegrationTest`：回滚策略对齐生产 SQL 的空字符串 GUC 语义后取消禁用。
- 全仓仅保留 `ShellTaskExecutorTest` 的 Windows 平台条件禁用，不再存在无条件 `@Disabled`。
- 2026-09-11 连续 3 轮目标集成验证通过。

---

## 五、✅ 已完成（简表）

> 维护：每月 review，把 ✅ 项移到 §归档（避免本节越写越长）

### 2026-11-28 安全告警处置（已关闭）

2026-11-28 本轮已关闭。PR #1478 合入后，`main` 的 CodeQL 复扫自动将告警 #1471 标记为 `fixed`。其余 12 条已按编号标记为 `false positive` 并保留理由。复查确认仓库 Code Scanning 开放告警为 0。见[本轮证据](../../verifications/security-alert-remediation-2026-11-28.md)及[历史处置](../../verifications/security-alert-remediation-2026-10-31.md)。

### 2026-11-08 待办关闭复核（9 项）

来源：全仓 `TODO|XXX` 命中复核。以下条目在原审计/计划记录中仍显示未结案，按当前源码与文档证据确认已处理；证据为当前 `main` 的词法零命中或已登记结论，不代表新增验证。

- **`executeLegacy` 死代码主路径自调用**（[deep-scan-be-architecture-2026-06-03](../../archive/audit/deep-scan-be-architecture-2026-06-03.md) P0-3 / P1-8）：全仓 Java `executeLegacy` 0 命中。
- **4 处 `待办(needs-manual-review)` 单实现接口**（同上 P1-2 / P2-1）：`needs-manual-review` 0 命中。
- **`customerPayloads` 路径下线**（同上 P1 建议①）：Java `customerPayloads` 0 命中。
- **3 处 `*Record` 后缀违反持久化命名规则**（同上 P1）：`class *Record` 0 命中。
- **`@Deprecated EXPECTED_POLICY_NAME`**（同上 P2-3）：常量 0 命中。
- **4 项 OPEN/CANDIDATE 条目**（[backend-25-package-governance-2026-10-26](../../audit/backend-25-package-governance-2026-10-26.md#开放与候选条目状态复核2026-11-04)）：2026-11-04 复核已逐项关闭或取代（#1300 Trigger 恢复锚点、#1265 建档前被拒批次释放）。
- **`CONV-20261030-BATCH-REPORT-TODO-DRIFT`**（同上）：`ALIGN-WORKER-BATCH-REPORT` 已改为独立开关、默认关闭、逐项确认与未确认项回退的当前实现。
- **pg-primary-failover §方案C 的 PITR 待办**（[backup-and-pitr](../../runbook/backup-and-pitr.md)）：该 playbook 已改为「完整步骤见 `../backup-and-pitr.md` §2」。
- **Prometheus alert 名待补**（[go-live-realism-audit-2026-06-21](../../audit/go-live-realism-audit-2026-06-21.md)）：6 篇 playbook 已写实际告警名；仅 [batch-day-not-settling](../../runbook/playbooks/batch-day-not-settling.md) 仍缺 `BatchDayStuckSettling` / `BatchDaySettleSchedulerSilent`，该剩余面不关闭。

### deep-issue §5（全 6 项 ✅）

- §5.1 trigger Spring Security：`cd389a0b`（2026-04-22）— `TriggerSecurityConfiguration:42-46` 真起 SecurityFilterChain
- §5.2 X-Console-Token：✅ commit `ff20c36f` 主代码 + yaml + OpenAPI + 测试 9 文件 +20/-168 物理删除；grep 全仓 0 残留
- §5.5 / §5.6 / §5.10 idempotency 三层边界：ADR-011 定稿，3 层代码已实施
- §5.7 trigger → orchestrator 异步：ADR-010 全栈 7 stage（`9587b8bf` / `087f6b7a` / `1ca3a957` / `22b330ea` / `788b637d` / `68bc49e8`），22 测试全部通过
- §5.11 webhook durability：V81 + `WebhookDeliveryRelay` 278 行 + 7 单测全部通过
- §5.12 Console Job god-class：`DefaultConsoleJobApplicationService` 现 90 LOC + 6 兄弟类 1278 LOC

### ADR 路线图（5 完成 / 2 deferred / 2 暂缓）

- ✅ **ADR-009** Workflow DSL Stage 1 / 1.2 / 2 / 3 全栈
- ✅ **ADR-010** trigger 异步 Stage 1-5 代码 100%
- ✅ **ADR-011** idempotency boundary 定稿
- ✅ **ADR-012** 失败分类（V111）
- ✅ **ADR-021** 数据对账 v1.0（V118 + DataQualityCheckExecutor + EFFECTIVE gate）
- ✅ **ADR-022** Forensic v0.1（V116 + 同步 bundle + SHA-256）
- ✅ **ADR-023** 多日历联动（V112-V114）
- ✅ **ADR-025** Workflow 静态校验（15 条规则 V1-V15）
- ✅ **ADR-026** dry-run 全链路（V115 + V117 + DryRunGuard SPI + L1/L2/L3 service）
- 🟡 ADR-009 Stage 4 deferred / ADR-010 Stage 6+7 灰度+物删 deferred
- 🟡 ADR-024 / ADR-027 暂缓（触发条件未达）

### v2 评估 4 项硬化（全 ✅）

- V6-OPS-1 Kafka topics（含 `scripts/ci/validate-kafka-topics.sh` 守护，三向 diff）
- V6-OPS-2 Prometheus 3 告警：`0c623eb0`
- V6-Q-1 9 处 FQN 违规：`8dc6eac1`
- V6-NOISE-1 运行日志噪声治理：`aa249bf8` / `0d650fab`

### v6 P2 god-class 拆分（全 ✅）

- V6-P2-WEBHOOK-DURABILITY：`b74e0a0c`
- V6-P2-ORCHESTRATOR-GODCLASS：`7d6faad6`（`DefaultTaskOutcomeService` 926→795 / `DefaultWorkflowNodeDispatchService` 840→371）
- V6-P2-EXCEL-GODCLASS：6/7 拆完平均 -67% LOC（`002b8864` + `bd0f0532` + `b9eefb47`）
- V6-P2-CONSOLE-IDEMPOTENCY：3 层代码各自归位
- V6-P2-POSITIONAL-ARGS v4：闭环 + 守护测试到位

### Query Record 工厂（QF-1 / QF-2 / QF-3 ✅）

12+ Query record 静态工厂补齐 + `QueryRecordConstructionConventionTest` 守护到位 + ~25 处 `new XxxQuery(t, null, null, null, ...)` call site 替换完成。

### v5 历史 P0-P3（19 项 ✅）

详见 [`hardening-backlog.md`](../../plans/hardening-backlog.md) §四（已完成 v5 清账表）。

---

## 六、❌ 不做（归档）

| ID | 主题 | 理由 |
|---|---|---|
| V5-P2-1 | 6 渠道非 SFTP dispatch 单 adapter IT | 业务接入对应渠道时再做，无前置 |
| V5-P2-9 | Workflow PIPELINE/MIXED + GATEWAY/FILE_STEP 节点 | 依赖 V5-P1-1 完整落地后再做（现 ADR-009 Stage 4 也 deferred）|
| V5-NEW-1 | workflow steps 协议错位 | 不构成 bug — worker 代码不读 task_payload.steps，4-24 commit `3dbb6d22` 修了 resolveJobCode + node_params 后未复现 |
| V5-NEW-2 | exp_settlement_csv_v1 模板源头 | default-tenant 7 个 "system" 模板之一，业务无引用，不影响主链路 — 历史遗留 + 不影响，不再追溯 |

---

## 七、维护规则

1. **新发现待办**：加进对应主题段（A-L），用编号 `<主题缩写>-<序号>`
2. **状态变更**：
   - ⏳ → 🟡：开干时改
   - 🟡 → ✅：验收门禁通过（单测 / IT / 灰度后）
   - ✅：本节保留 1 个月，然后归档到 hardening-backlog
3. **每月 review**：用 grep + 真实代码状态校验每条，避免"顶部已完成 / 明细未更新 / 引用悬空"的不一致
4. **删除 / 不做**：进 §六，带理由
5. **源文档变更同步**：现行 hardening-backlog、专项方案及验收矩阵状态变更时，同步本文件；本文件是聚合视图，不取代源文档，也不从冻结的历史审计推导当前状态。

---

## 八、对账校验

| 校验项 | 命令 | 说明 |
|---|---|---|
| Query record 工厂数 | `for f in $(find docs/query/*.java); do grep -c 'public static.*\bof' $f; done` | 已闭环，详见 §五 Query Record 工厂段 |
| 代码 TODO 总数 | `rg '\b(TODO\|FIXME\|XXX\|HACK)\b' --glob '*.java'` | 当前应重新扫描；旧的 `DefaultCompensationServiceTest:167` V5-P2-4-ext 已由现有 happy-path 测试覆盖 |
| `@Deprecated forRemoval=true` | `rg 'forRemoval' --glob '*.java'` | 5 类（HttpOrchestratorTriggerAdapter / BatchSecurityProperties / 3 个 ExcelController），后 3 个已物删 |
| 多 null 占位 inline new（≥2 null）| `rg -nU --multiline 'new \w+\([^)]*null[^)]*null[^)]*\)' --glob '*.java'` | POSITIONAL-ARGS v4 闭环后回归 0；新增由守护测试拦截 |

---

## 九、🔒 本地不能做（需 ops / staging / DBA / 业务方 配合）

> 用途：本仓库内的自动化 agent / 开发者**无法独立完成**的项，挂在这里直至外部条件就绪。
> 图例：每条标注阻塞类型 — `[ops]` 部署/CD · `[staging]` 预发环境 · `[prod]` 生产环境 · `[DBA]` 数据库变更评审 · `[BIZ]` 业务方决策 · `[client]` 外部 API 客户端确认

| ID | 主题 | 阻塞类型 | 卡在哪 |
|---|---|---|---|
| **ADR10-S6/S7** | 异步路径灰度与同步入口清理 | — | 已完成；历史灰度步骤不再适用 |
| **WK-up-1** | drain 接口和 claimed-tasks 的真实集群验证 | `[staging]` | 本地定向 Playwright API 用例于 2026-10-12 复验通过（`3. drain 端点真实进入 DRAINING`，1/1）；剩余真实 Pod drain / 负载均衡验证 |
| **WK-up-2** | 超时后接管的真实集群验证 | `[staging]` | 本地 E2E 已完成；剩余 Pod 驱逐后的真实重调度验证 |
| **WK-up-3** | force-offline 紧急流程的真实集群验证 | `[staging]` | 本地 E2E 已完成；剩余多副本和运维操作留痕验证 |
| **LIC-2** | SBOM 嵌入 artifact + 第三方清单 | `[ops]` 部分 | 本地能改 maven 配置，但 CI 注入 + artifact 校验需 ops |

本节只维护逐项状态，不维护易随去重口径变化的汇总数字。FE-1/2/3、CC-1/2 已在 §二标记完成，不再列入待办。

2026-10-07 复扫结论：当前权威待办中没有可脱离外部环境独立完成的后端编码项。旧专题文档里 Python SDK 心跳退避/暂停类型、租户 Worker 模板与 Topic 脚本、JVM Helm 诊断挂载、Telemetry 收敛、ShedLock provider 失败观测等陈旧勾选项已按真实代码状态校正；剩余均为本节所列 staging/ops/生产验收边界。

## 批量账号开户（Bulk User Provisioning）

**状态：前后端已编码 / P1，本地真实 PG/Redis 核心事务已验，尚未通过 staging/生产验收。** 已有批量创建租户、租户配置批量初始化和单账号 CRUD。

后端设计及验收边界：[批量账号开户后端设计](../../design/bulk-user-provisioning.md)；配对前端实现位于 `batch-console` 的账户管理页面。最后核查：2026-10-07。后端责任域为 Console/RBAC。

- [x] 批量账号模板、Preview、逐行 Patch、原子 Apply、非敏感批次查询 API 与 OpenAPI；前端不循环调用单账号接口。
- [x] 批量创建复用现有 `ConsoleUserAccountService` 的租户作用域、角色授予和哈希创建守卫；平台角色固定 `system`，租户角色须绑定 ACTIVE 业务租户。
- [x] V220 增加 `lower(username)` 唯一索引；批次内大小写重复、存量冲突预检与事务回滚由数据库约束兜底。
- [x] 四角色授权边界；TENANT_ADMIN 只能创建本租户 TENANT_ADMIN / TENANT_USER。
- [x] 一次性随机初始密码只在 Apply 回包出现；`must_change_password=true`，当前登录改密仅提示不阻断。
- [x] 单账号创建路径与批量路径统一业务租户存在/状态校验；平台角色只能绑定 `system`，租户角色必须绑定 ACTIVE 业务租户。
- [x] 跨租批次查询支持按目标租户过滤；`user.batchCreate` 操作审计使用 `requestId` 作为 `user_batch_operation` 聚合键，批次记录用同一 `requestId` 关联。
- [x] 本地真实 PG/Redis 联测：成功原子提交、预览删除、约束失败整批回滚并恢复预览、并发 Apply 仅一个成功。
- [ ] staging/前台验收：V220 历史冲突预检、过期/多副本预览、前台丢包恢复、初始密码安全交付与多用户冲突。

### ALIGN-DB-REF 增量（RT-5 Config Sync，2026-10-18；多上游保真，2026-10-19）

当前实现：Config Sync 按“配置项 × 目标租户”记录结果，复制/导入保留多上游与逐边业务日规则；源读取绑定源tenant，各目标使用独立REQUIRES_NEW事务并绑定自身tenant，避免RLS丢边/拒绝与源只读、其它目标rollback-only污染。冷启动先建包内日历；租户级后置阶段失败回滚该目标全部写入，普通单项错误继续由保存点隔离。普通角色已证明成功目标保留、失败目标零Job/依赖/Workflow残留，双目标全成功日志6/6及混合结果日志3成功/3失败。配置受影响回归为5类48/48（PG16、单测32），随后只跑新增混合结果方法1/1通过；运行侧98项证据继续保留，原首红及两项旧夹具失败未被覆盖。后续真实双事务复现“应用预检后上游删除”的失败响应泄露SQL/路径，已按结构化约束身份修复，并保留strict整体回滚/non-strict保存点语义。包装后的未知数据库异常统一返回系统错误键；删除仍被引用的上游继续409。该切片受影响回归7类81/81（PG19、单测62）。随后源读取并发复现旧Job/新Workflow混包，改为独立只读REPEATABLE_READ快照；仅定向复测2/2，受影响3类18/18（PG11、单测7），目标独立写入及失败隔离继续通过。两轮存在重叠，不相加或覆盖首红。Config Sync另已修复初始审计随外层回滚而丢失：审计先独立提交，最终统计单独写入，瞬态只重试日志；未知结果保留RUNNING及关联摘要，不把已提交目标伪报全失败。该轮5类37/37（PG24、服务/MockMvc13），随后仅收口未知异常详情并补场景，服务类8/8通过（与前轮重叠）；配对前端待确认展示及组件/类型/i18n验证通过；崩溃及永久故障后的精确对账仍开放。证据见[引用专题§2.26–2.32](../../plans/database-reference-integrity-remediation-2026-10-18.md)及[并发引用失败验收](../../plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-19-配置引用删除竞态与数据库失败响应)。

消费边界：Job依赖结果快照仍为gate观察证据。独立的Workflow crossDay冻结INLINE_JSON契约已在当前V313新库以单条真实SDK进程E2E复验：旧版归档及强杀/lease重投后仍实际消费v1，业务只写一行，Workflow成功且终态Outbox已PUBLISHED。补齐该E2E启动前控制topic初始化后，Kafka缺topic警告为0；这不代表启动脚本WARN严格审计通过。记录见[A4验收](../../plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-19-a4-当前新库受控sdk消费进程接管与终态发布)。九类配置完整引用/角色/并发、源节点/边完整并发矩阵及跨请求版本核对、审计崩溃/永久故障恢复与导入幂等、任意外部消费者、外部提交后REPORT丢失、全类型故障恢复、最终SIM/strict审计/部署仍开放；不关闭REF/RT/I/R条目，格式检查继续暂缓。仅本地修改，无提交或PR。

数据库完整性切片（2026-10-19）：Workflow `calendar_code` 与两类 recurring expectation 的父子身份已由 V316 复合外键、Console 父侧预检、Orchestrator 竞态错误映射和显式子定义删除路径共同保护；新库 PostgreSQL 与双向并发定向回归通过。随后 V317 将 `job_task` 的 partition 引用绑定到同租户、同 JobInstance，保留无 partition 任务与父删除级联；真实 PostgreSQL 正负例、目录、调度和归档回归分开串行跑66个用例通过。详见[数据库引用完整性整改方案§2.39–2.40](../../plans/database-reference-integrity-remediation-2026-10-18.md)及[验证矩阵 V317 条目](../../plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-19-v317-jobtask-分区引用的租户与实例身份)。V317 仅完成 DB 局部约束，不证明 `job_partition` 到 JobInstance 或 `job_step_instance` 的身份完整性，也未加应用预检；REF-04/05、DBSAFE-3、其余配置/运行引用、锁容量和目标部署仍待验收。V318 随后补齐 `job_partition→job_instance` 的租户/实例/业务日复合 NO ACTION 外键、分区创建应用预检与冷归档字段镜像；真实 PostgreSQL 父子双事务屏障、生产创建 Mapper、Flyway、归档、Console 与 E2E 定向回归通过，详见引用完整性方案§2.41和验证矩阵。该切片仍不关闭 REF-04/DBSAFE-3；V318 单文件 Squawk 为0 issues，全分支迁移安全门禁仍开放。

V319 Step/Task 归属切片（2026-10-19）：原生复合FK覆盖租户、实例、精确可空分区身份，DB生成派生键并同步冷热表；应用构造身份与指定约束冲突映射对齐。真实PG两个隔离级别/两个改键与插入顺序、级联及应用事务回滚已通过；种子重放修复既有 Task4212/Step4312 错绑；Console 专属fixture已补精确租户清理，合并受影响两类及E2E5/5通过；本切片10类106个不同用例最终通过，原失败记录保留，精确命令和分批结果见[引用专题§2.42](../../plans/database-reference-integrity-remediation-2026-10-18.md)与验证矩阵。生成列重写4条Squawk告警按新库部署边界保留；REF-04/DBSAFE-3及R项不计作关闭。

V320 JobTask→JobInstance 父身份切片（2026-10-19）：针对 partitionless Task 的真实父关系恢复 `(tenant_id,job_instance_id,job_instance_biz_date)` `NO ACTION` 外键；应用单/批写入日期传播、稳定并发冲突映射和冷归档镜像已补。按全新数据库部署契约，最终迁移直接增加原生 NOT NULL 日期列，不保留旧数据回填路径。首红确认原实现可写孤儿；首轮回归暴露 nullable 元数据断言与三个过期 fixture，改为原生 NOT NULL 并修 fixture 后，只补跑失败/受阻的 Console/E2E 类。多条定向命令覆盖的最终受影响类级结果为123个不同用例通过。新库迁移与schema目录断言通过，两份 platform seed 重放两次后8条 Task 均匹配同租户/实例/业务日；两条真实 tenant wipe 也在V320新库动态验证删除与白名单保留，2/2通过。首轮测试断言和fixture问题均修正并保留日志。V319–V321合并回归一条 Maven 命令运行4类31项，0 failures/errors/skips；82个迁移文件 Squawk 0 issues、Testcontainers 清理为0。SIM/strict/WARN、普通RLS角色全链和环境验收仍开放。详见[引用专题§2.43](../../plans/database-reference-integrity-remediation-2026-10-18.md#243-ref-04-jobtask-到分区-jobinstance-的完整父身份2026-10-19局部实施并定向验证)、[§2.35](../../plans/database-reference-integrity-remediation-2026-10-18.md#235-ref-08-tenant-wipe-外键顺序动态验收2026-10-19)及[整合验证矩阵V320](../../plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-19-v320-jobtask-到-jobinstance-父身份与定向补跑)。不关闭REF-04/08、DBSAFE-3或任何R项。

V321 asset_freshness_policy→Job Definition（2026-10-19）：以 `(tenant_id,asset_code)` 外键绑定同租户 `(tenant_id,job_code)`，物理删除 Job 级联清理策略；Console create/update 先通过 `FOR KEY SHARE` 锁定同租户 Job 并以稳定 `INVALID_ARGUMENT` 拒绝缺失/错租户 code。策略可先于 `data_asset` 产物配置，disabled Job 的身份引用仍合法。真实 PostgreSQL + 服务定向回归15/15通过，新库应用至V321；V321 单文件 Squawk 0 issues。全分支迁移安全门禁现对82个文件报告0 issues并通过；详见[引用专题§2.44](../../plans/database-reference-integrity-remediation-2026-10-18.md#244-ref-05-asset-freshness-policy-到-job-definition-同租户引用2026-10-19局部实施并定向验证)与[整合验证矩阵V321](../../plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-19-v321-asset-freshness-policy-job-引用与受影响回归)。不关闭REF-05/DBSAFE-3或任何R项。

V322 JobExecutionLog→JobPartition 分区/租户/实例身份（2026-10-19）：复合FK保留日志审计行并仅在分区删除时清空分区ID；生产日志写入以父行锁定同租户实例，真实PG并发和两条tenant wipe回归通过。V323 WorkflowRun→JobInstance 历史弱引用（2026-10-19）：子侧同租户父行 `FOR KEY SHARE` 与父侧引用守护串行化关联、父删除和 ID/租户/业务日改写；关联提交后仍可归档删除父热行并保留历史 ID。TriggerRequest→JobInstance 与 parent WorkflowRun 历史弱引用（同日）：V323 子侧锁定同租户 JobInstance、父身份守护防止 JobInstance/WorkflowRun 被改写，并冻结 TriggerRequest 的父 WorkflowRun/node 快照；保留两类父记录归档删除与历史 ID。V286 已在业务日围栏后 `FOR UPDATE` 重验父 WorkflowRun，未重复添加附件锁。删除未使用的 `batch-trigger.updateRelatedJobInstanceId` mapper/XML。父链接并发/跨租户/身份用例3/3，TriggerRequest mapper 13/13、归档类12/12；含迁移、归档、Task身份、结算围栏、Trigger 与 tenant wipe 的 B1 合并回归通过，V323 Routine/Trigger manifest 已同步，84个迁移安全扫描0 issues。详情见[数据库引用整改§2.45–2.47](../../plans/database-reference-integrity-remediation-2026-10-18.md)、[验证矩阵V323 TriggerRequest](../../plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-19-b1-v323-triggerrequest-历史父引用身份)。以上只关闭可在本地证明的关系切片，不关闭ALIGN-DB-REF、RT-6、REF-04/08、DBSAFE-3、B1或任何R验收项；普通RLS全链、运行树/归档清理组合及SIM/strict/WARN/目标环境验收仍开放。

V324 JobPartition→file_record 热源文件引用（2026-10-19）：`job_partition(tenant_id,source_file_id)` 以 `NO ACTION` 复合 FK 绑定同租户 `file_record`；应用只映射精确并发 FK 冲突为 `NOT_FOUND`。完整热/冷行快照首红发现分区归档同时遗漏 `source_file_id`、`template_code`、`target_ref`，现已一并补齐 INSERT/SELECT；真实 `ArchiveColdStorageIntegrationTest` 全类15/15通过，证明三项历史执行身份保留。租户 wipe 与 seed 清理按分区先于文件，SIM 清理脚本先检查热引用并在事务内失败关闭，解除引用后先删 dispatch 回执再删文件。真实 PostgreSQL B1 合并回归64个目标用例通过；SIM 输出清理真实 psql 正反路径后租户清理类3/3通过。schema governance 通过，Flyway 319个文件无 checksum drift（保留 V31/V238/V242 版本间隙 warning），Squawk 85个变更迁移0 issues，DB script safety WARN 30/FAIL 0。该切片不关闭REF-04/DBSAFE-3、R20/R33/R36或任何R行；普通RLS、完整运行树清理、全量SIM/strict/WARN、容量与目标环境仍开放。详见[数据库引用整改§2.48](../../plans/database-reference-integrity-remediation-2026-10-18.md#248-ref-04-jobpartition-source-file-同租户热引用与清理边界2026-10-19局部实施并定向验证)和[整合验证矩阵V324](../../plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-19-b1-v324-jobpartition-source-file-同租户引用与-sim-清理保护)。

## 文档收敛后保留的延期与历史复核入口（2026-10-24）

| 事项 | 状态和边界 | 责任范围 / 来源 / 下一步 |
|---|---|---|
| 到达组确定性坏数据隔离终态 | 当前保持暂缓；仅当生产重复出现坏组并确认需要自动隔离时复审 | Orchestrator / 运维；见 [ADR-046 当前处理边界](../../architecture/adr/ADR-046-file-bundle-aggregation.md#到达组确定性坏数据的当前处理)；先取运行证据并确认状态机语义 |
| 脚本运行时兼容边界 | 按当前支持平台与共享配置核对，不继承旧容器名/地址散落的延期理由 | 脚本维护者；[兼容矩阵](../../runbook/script-runtime-compatibility-matrix.md)与现行脚本守卫；环境变化或复现后登记具体缺口 |
| 容量与故障演练 | 原阶段完成不等于当前目标环境放行；既有R/容量方案继续计数 | Worker/验收维护者；[容量治理](../../runbook/production-capacity-governance.md)与[容量方案](../../plans/pre-production-capacity-optimization-plan-2026-06-08.md)；按现行验收范围推进 |

## 文档治理：双仓归档搜索降噪与仓库瘦身

2026-12-17 在独立分支完成四项落地与只读盘点（不删除原文、不重写 Git 历史）：

| 编号 | 优先级 | 范围与完成条件 |
|---|---|---|
| DOC-SEARCH-1 | P0 | ✅ 已落地：双仓根目录新增 `.rgignore` 默认排除 `docs/archive/`。同组关键词 `P0\|P1` 实测：后端默认 `rg` 命中 164 篇（归档 0 篇）、`rg --no-ignore docs/archive` 命中 94 篇；前端默认 `rg` 命中 45 篇（归档 0 篇）、`rg --no-ignore docs/archive` 命中 18 篇。 |
| DOC-SEARCH-2 | P0 | ✅ 已落地：后端 `docs/.docsignore` 由 `archive/stats/` 统一为 `archive/`（与前端 `docs/.docsignore` 对齐）；重跑 `batch-console` `npm run docs:build`（34.58s）与 `DOCS_BUNDLE_SIZE` 预算门禁全绿，现行 ADR、运行手册与验收文档链接保持完整。 |
| DOC-SIZE-1 | P1 | ✅ 已盘点：后端 `docs/archive/` 总计 2.84 MB（>1 KB 重复内容组 0 组，可省 0 KB）；前端 `docs/archive/` 总计 2.91 MB（>1 KB 重复内容组 4 组，可省 126.9 KB）。不擅自删除或外置，留待后续按需裁剪。 |
| DOC-SIZE-2 | P2 | ✅ 已盘点：后端归档外 Top 5 大文件为 `plans/workflow-daily-integration-execution-log-2026-10-14.md`（1,815.1 KB，已分卷发布）、`audit/nested-callsite-inventory-2026-10-21.md`（1,190.2 KB，已分卷）、`review/backend-bug-file-coverage-2026-10-26.csv`（1,154.5 KB）、`compliance/sbom.json`（1,031.8 KB，可再生成）、`audit/database-index-catalog-2026-10-18.csv`（890.5 KB）；前端归档外 Top 5 为 `compliance/sbom.json`（518.5 KB，可再生成）及 4 张历史审计 PNG 截图（246–337 KB）。 |

遵循[原始证据保留规则](../../standards/document-governance.md)。[提炼映射](../../audit/archive-experience-skill-extraction-2026-10-25.csv)中 120 篇扣除恢复说明后有 16 篇当前正文与来源哈希不同，已在 `6e3e9668e` 核对这 16 篇来源。保留来源哈希，另核对迁移版本。此次登记不包含删除、外传或重写 Git 历史。

## 文档站体积复核（DOCS-SIZE-2026-10-24）

- 优先级：P2；责任：文档维护者 / 前端文档站。
- 状态：完整 docs:build 未通过；VitePress 编译和渲染完成，但 `nested-callsite-inventory-2026-10-21.md` 与 `workflow-daily-integration-execution-log-2026-10-14.md` 的页面 JS 超过既有 raw/gzip 预算。它们是持续追加的大型现有记录；本轮目录迁移不把该失败写成通过。
- 下一步：先核实当前追加入口和历史锚点，再评估按已有批次/阶段拆分或生成独立明细附件，保持全部历史证据及入口；不通过扩大预算、忽略页面或隐藏内容绕过门禁。
- 2026-10-30 补充：旧两份记录的发布副本已按现有机制分卷；本轮构建发现新增长的 25 包治理记录也超过页面预算，已加入同一无损分卷清单。当前双仓 `npm run docs:build` 通过；但搜索索引 gzip 仅低于上限 113 字节，同日另一轮超限 287 字节，构建波动风险仍待解决。浏览器导航验证本轮未完成，详见治理记录。
- 2026-12-17 复核：`batch-console` 执行 `npm run docs:build`（含 `test:docs-publication` 17/17、`docs:prepare`、VitePress 构建与 `docs:size` `DOCS_BUNDLE_SIZE` 预算门禁）全绿通过；Chromium 访问 `http://localhost:5173/docs/` 返回 HTTP 200（31 条导航链接与本地搜索按钮可见）。
- 证据：本轮目录治理审计记录中的实际构建命令与结果。

## 归档核对确认的当前配置缺口（2026-10-25）

| 编号 | 优先级与责任边界 | 当前证据 | 下一步与关闭条件 |
|---|---|---|---|
| DOC-BATCH-FLAG-1 | ✅ 2026-11-05 关闭 | 维护者确认退役：`BundleBatchClaimProperties` 删除从未参与准入的 `enabled`、`jobOverrides` 与 `isEnabledForJob`，保留 `maxBatchSize`/`effectiveBatchSize()`；仓库内 YAML、环境模板与 Helm 均无这两个服务端键，残留部署配置按 Spring Boot 默认被忽略；Worker 侧 `batch.worker.batch-claim.enabled` 不变 | ADR-046 服务端配置行同步；`BundleBatchClaimPropertiesTest` 与受影响 Orchestrator 测试通过 |

其余被删除的历史缺陷表不自动标记为已修或转为新待办；当前问题仍按现行方案、验收矩阵和本轮可复核证据判断。

## 后端 25 工作包全仓治理（2026-10-27）

- 状态：仍在推进，不能按 25/25 关闭。逐包证据、已修问题与验证边界见[后端 25 工作包治理记录](../../audit/backend-25-package-governance-2026-10-26.md)。
- 本轮新增确认缺陷 BUG-20261027-03：Trigger Outbox 发布失败日志与 `last_error` 回显模拟凭据，负例先红后绿，Trigger 单测 19/19、真实依赖集成 4/4 通过；Console 步骤摘要及嵌套规约也分别 2/2、6/6 通过。第二次全 reactor 的 Workflow 围栏竞态测试失败按 CONV-20261027-02 定向修复并 2/2 通过；按用户要求停止继续重复已成功模块，整轮退出 130，不记全仓通过。证据与未验边界见治理记录。
- 本轮局部收口：Workflow 容量等待和终态后新运行的 E2E 契约漂移已修；三类真实 E2E 共 4/4 通过，受影响 E2E 依赖链 PMD/Spotless 通过。
- 已完成的增量回归：PROCESS 重复认领计数按至少一次投递语义修正后单方法1/1；自助补偿完整类10/10；此前类文件缺失的两个E2E类5/5。`WorkerReportLostAfterBusinessCommitE2eIT` 已在真实Spark准备并修正文件URI误拒后完整17/17通过，包含API Push和Spark恢复，不再保留“缺Spark/完整类未验”的旧进度。终态通知DAG及独立Console强杀恢复两类已补齐3/3，证据见治理记录；这些成功范围在无相关变更时不重复执行。
- occurrence增量复验已完成：`WorkflowOccurrenceCatchUpApprovalE2eIT`首轮25/33成功，8项夹具/断言问题仅修测试后分别2项及6项转绿，合并33/33均有成功证据；成功项未重复运行，未进行完整类全绿重跑。逐方法来源与限制见治理记录CONV-20261027-03。
- BUG-20261027-14已局部关闭：Job批量初始化的defaultParams按已有规则恢复或拒绝四星掩码，4项单测与真实PG严格/部分成功2项通过，省略字段已有通过结果沿用。API及运维说明、配对生成类型同步，证据见治理记录；未扩展为所有配置凭据入口已审完。
- BUG-20261027-15已局部关闭：Workflow初始化按目标定义/节点恢复或拒绝掩码，真实PG严格/部分成功两项及四个正常图替换场景共6项通过，版本快照和旧版本回读一致，输入spec不变。Job helper方法体未改，旧成功证据复用，未重复其测试。
- BUG-20261027-16已局部关闭：JSON包NodeSpec、导出和节点写入补齐crossDayDependencies/crossDayDependencyTimeoutSeconds；真实PG新建/覆盖及默认/零边界共4项通过，目标当前图、历史快照与源回读正确，配对生成类型/API漂移/typecheck通过。未把Excel路径或真实跨日运行计为本次通过范围。
- DP-01结构建议已关闭：Job/Workflow专用规则分离，共同NESTED事务和统计留在原模板；37项移动/保留方法体比对一致，实际受影响21项单测+23项PG/Redis通过。未重复不受影响场景；这不计为新增运行时Bug。
- DP-02结构建议已关闭：Trigger门面、事件/定时恢复/查询与共享request/Outbox写入职责分离，原声明式/显式事务边界保持，46项静态身份核对和72项受影响验证通过；未重复不受影响的定义加载、纯FK和其它模块场景。
- 渠道健康固定Map入参已按CONV-20261027-MAP01收敛为五个具名record，SQL/时间类型/CAS语义保留；受影响1项单测+6项真实PG集成、模块PMD及触及文件规约通过。公共返回69项词法清单不含接口隐式public与Map入参，仍按调用方继续裁定；该整改不计为业务Bug。
- 文件分发13个固定Mapper入参入口已按CONV-20261027-MAP02整改，8个写入对象与5组具名查询绑定保留原SQL、CAS、授权和回执语义；真实PG/真实SFTP定向6/6及受影响规约通过。没有重复健康状态、Stage Mock及其它未触及成功项。
- BUG-20261027-17已修：无校验和路径去重复用不再清空当前最新文件标记，两个真实PG负例先红后绿，另补新版本/回滚/同路径双事务竞争及单测，分段7项通过。该问题在HEAD已存在；不同新路径并发同fileCode的版本分配已随后按BUG-20261027-18补真实PG复现和事务锁修复，公共Worker的23个Map入参随后已按CONV-20261027-MAP03整改，受影响27项通过。
- BUG-20261027-18已修：同逻辑文件不同新路径并发原会产生两个generation=2/latest=true，现锁定tenant/fileCode后独立查询MAX；首代、同路径、身份隔离和回滚等9项PG+2单测分段通过，原XML节点内容保留。只重验因新增锁受影响的登记路径，刚通过负例及其它模块未重复；容量/多协调节点仍未验。
- CONV-20261027-MAP03已完成Core23个固定Mapper入参的具名化，四类生成主键载体保留受限回填、步骤序号仍在原锁后分配；68个字段表达式/29个XML节点和调用/事务顺序核对通过，3单测+24真实PG共27项通过。未改模板/前端wire，不重复无关成功项；Map补充候选尚有12个Mapper命名文件66行，仍逐项裁定。
- CONV-20261027-MAP04已完成Orchestrator文件治理27个固定Mapper入口的具名化，补录主键与动态缓存输出保留；字段/顺序/SQL对照通过，真实PG/Flyway、Redis、对象存储等16项当前验证通过。首轮bizDate编译类型错误已修，遗留旧XML不计证据；无参数聚合及其它无关成功项不重复。Map补充词法候选现为11个Mapper命名文件39行，仍逐项裁定。
- BUG-20261027-19已修：密钥轮换的空白/全角引用原先查原值、存清洗值，真实HTTP/PG复现409唯一冲突；现同一存储引用贯穿锁、MAX、旧版本降级、插入和审计。两个失败参数先转绿，再只补草稿/灰度/租户及受影响单测，共9个不同用例成功；未重复已绿别名及无关模块。设计、证据与本地安全旁路/未验多节点容量边界见治理记录；配置发布键正则约束的相似候选未计Bug，13个配置/密钥Map入口类型已随后按CONV-20261027-MAP05整改。
- CONV-20261027-MAP05已完成Console配置发布与密钥13个固定Mapper入口具名化，3个写入record及10组显式参数保留原42字段、16查询调用、锁/事务/SQL与CAS。受影响26单测+4PG+6HTTP共36/36通过，未触及列表/依赖查询及其它模块不重复；新Mapper可空字段/租户/状态与撤销条件、HTTP提交和认证审批均有当前证据。当前Mapper命名文件9文件26行仍为候选，继续核对18个其它写入签名和8行投影/取值辅助；本项为规约整改，不计新增业务Bug。
- CONV-20261027-MAP06已完成窗口/资源队列4个固定写入入参：两个仅id可回填的创建类、两个更新record，48字段/Getter/Mapper/缓存顺序及SQL属性归一化核对。HTTP/PG/单测分段10个不同用例有成功证据，已绿项未重复；新夹具JSON解码和本次主键空值保护退化均已定位修正并保留首红，不计存量业务Bug。当前Mapper命名文件7文件22行，仍需处理14个其它写入签名并判定8行投影/取值辅助；详见治理记录。
- BUG-20261027-20已修：窗口更新的非法/空白时区、局部反向/相等区间、仅关闭跨日六场景原均200并落库，HTTP/PG先红后绿；合并后验证放在写入/缓存前，另补合法跨日/全天/null沿用与不触发缓存的验证，分段13项通过。消费者错误准入机制已沿源码确认，未冒充实时调度验收；OpenAPI、九字段nullable及配对生成类型/最终drift/typecheck同步。队列/创建/主键等无关成功项未重复，配置包/Excel/upsert其它写入路径仍需核查；详见治理记录。
- BUG-20261027-21已修：创建now动态时间字面量、JSON与Excel导入可写入非法窗口，6项真实HTTP/PG/Redis首红后统一接入共同规则；默认值/已有覆盖/严格部分/跳过、Excel跨日保留与显式false、发布应用及查询边界分段25个测试成功，已绿负例未重复。两个upsert服务原字段/顺序/事务和XML保留；当前四个已枚举Java写点均有守护，预览仅必要时回查，API及配对生成/drift/typecheck同步。Excel从已解析会话验收，完整上传/复制/Sync/审批与多实例调度仍未据此关闭；详情见治理记录。
- BUG-20261027-22已修：日历普通HTTP保存原会把Excel导入说明置NULL，真实应用/HTTP/PG首红后保留既有说明；请求与SQL契约不扩张，后续具名绑定复核仍绿，详见治理记录。
- CONV-20261027-MAP07完成日历/节假日6个固定Map写入签名（5具名、1退役）及2个无调用方读写入口清理；41字段/原SQL与周边顺序对照，12个不同测试分段成功。初轮11绿后仅修夹具并重跑失败1项；其余成功项及窗口/队列等无关证据复用。当时Mapper补充候选5文件16行，剩余6个通知及2个配置同步审计写入，与8行投影辅助待判定；详见治理记录。
- BUG-20261027-23已修：通知创建用原始编码查重、清洗编码写入以及无条件冲突更新，会让别名或并发创建覆盖活动配置；真实HTTP/PG三项先红后绿。统一身份，SQL仅恢复软删除行，零行返回409；保留原主键/创建身份、租户及更新语义。新增/受影响5项与前3项合计8个不同用例成功，已绿项不重复，API/配对生成及类型检查同步。当时剩余6通知+2配置同步Map签名待治理，详见治理记录。
- CONV-20261027-MAP08完成配置同步审计2个固定Mapper入参具名化，28字段与SQL/事务对照，17项受影响单测及真实PG/RLS验证通过。当时Mapper候选4文件14行：6个通知写入及8行投影/辅助待判定；另按§1.6复核本批与先前参数对象的必填构造校验及空值错误兼容，详见治理记录。
- CONV-20261027-MAP09退役无调用方的投递日志状态更新声明及SQL，其余5个XML节点保持一致，受影响租户写入守卫1/1通过；当时Mapper候选4文件13行，包含5个通知写入及8行投影/辅助。参数对象必填校验与全仓语义/CI仍待继续。
- CONV-20261027-MAP10完成通知渠道创建/更新固定入参具名化，15字段及原SQL/冲突保护对照，7项真实HTTP/PG和3项单测通过；已绿创建场景因Mapper绑定改变而复核。当时Mapper候选3文件11行，含3个通知写入及8行投影/辅助；必填构造校验与全仓语义/CI仍待继续。
- CONV-20261027-MAP11完成订阅规则创建/更新固定入参具名化，18字段、原SQL及事务对照；真实HTTP/PG与2单测共3项通过。当时Mapper候选2文件9行，含1个通知投递日志写入及8行投影/辅助；必填构造校验与全仓语义/CI仍待继续。
- CONV-20261027-MAP12完成通知投递日志固定写入入参具名化，三条调用27字段及原SQL/异常/脱敏顺序对照；真实PG与13单测共14项通过。当时Mapper命名文件补充检索余1个文件投影类8行，须按消费者判断；其它Map契约、必填构造校验与全仓语义/CI仍待继续。
- CONV-20261027-MAP13按调用方核实后退役文件配置2个无调用方Map投影及6个仅由其使用的辅助方法；4个存活视图/脱敏方法逐字一致，新增模板与空值单测1/1通过，未重复无关成功项。Mapper命名生产文件精确Map<String, Object>补充扫描为0，其他Map契约、必填构造校验与全仓语义/CI仍待继续。
- CONV-20261027-REQ01完成通知投递日志参数7个数据库必填字段的构造校验；8个负例先红后绿，另8项可空/真实PG/三条调用路径通过。其余未跟踪Param/Query中51个无明显校验标记只是词法候选，需逐字段核对空值与错误/事务语义，不能批量加非空或计为51个Bug；详见治理记录。
- 2026-11-04 状态复核（见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#开放与候选条目状态复核2026-11-04)）：`CANDIDATE-20261030-TRIGGER-RECOVERY-ANCHOR` 已随 #1300 修复并关闭，`OPEN-20261029-BATCHDAY-APPROVAL-PREVALIDATE` 已被批量日入口冻结与接续取代，读取窗口候选已澄清。`OPEN-20261030-BATCHDAY-REJECTED-BEFORE-PREPARE` 经核对已由 #1265 的 ABANDONED 围栏与页面释放流程实现（真实 PG 35/35、前端 28/28 本次重跑通过），关闭。**2026-11-14 已关闭**：① 51 个 Param/Query 词法候选与 69 项公共返回清单经维护者裁定为合理结构，不再逐项改造（结论与守护证据见[治理记录](../../audit/backend-25-package-governance-2026-10-26.md#开放与候选条目状态复核2026-11-04)）；② 全仓 CI 以 `main` Full CI gate（run 43571160285，`10cdbca4a`）成功为准，本地未另跑完整 reactor。DP-01/02 不再列为待修；按实际源码变化选择受影响检查。

### 2026-11-01 测试时间与业务日稳定性复核（进行中）

- 汇总交付状态：线上 #1287–#1290 当前为关闭且未合并；#1290 的 OTel 升级与现有依赖不兼容，汇总工作树已恢复原版本，其余纳入项仍须逐项复核与 CI 验证，不将关闭视作合并。
- 目标：核对测试中真实时钟、固定业务日、时区与跨日结算的关系；保留有意测试历史日期或边界的场景，不按字面量机械替换。
- 初筛：458 个 Java 测试文件命中固定日期或系统时钟表达式，其中 E2E 34 个文件命中 `2026-01-15` 或其 `LocalDate` 形式；另有后端 28 个名称匹配 test 的 Python、TypeScript 或 Shell 文件，以及配对前端 123 个名称匹配 test/spec 的文件命中固定日期/当前时间表达式；以上均是词法候选，不是缺陷数量；本轮变更后仍有 3 个 E2E 测试类命中该固定日期表达式，其中既可能是历史语义或内容样本，也可能影响运行链路，需要逐类核对；其他日期形式及测试目录仍需补查。
- 候选交叉标记：后端 458 个文件中，文本同时命中系统当前时间的 86 个、Spring 集成标记 144 个、调度/结算字样 82 个、显式固定时钟标记 10 个；标签可重叠且不代表实际执行路径。
- 前端 `src/utils/datetime.test.ts` 在 `TZ=UTC` 与 `TZ=America/New_York` 下分别执行 22/22 通过；前端重放页面 `src/views/ops/BatchDayReplay.test.ts` 在这两个时区分别执行 10/10 通过；`src/api/job.test.ts` 与 `src/api/file.test.ts` 在这两个时区分别共 25/25 通过；Playwright 的 `integration-adr-features.spec.ts` 中固定日期用于查询既有历史业务数据，不能简单改成当前日；`cross-navigation.spec.ts` 的日期只是导航路径参数；`maintenance-recovery.spec.ts` 在真实维护开始前预留 50 秒，其时间预算在慢环境下可能不足，尚无失败复现，不当作已确认缺陷。仅完成上述四个 Vitest 文件和 Playwright 源码抽查，非前端全部候选。
- CI 长尾待基于新 Full CI 复核：本地 `JobPushProcessRecoveryE2eIT` 约 187 秒、`LaunchProcessCrashRecoveryE2eIT` 约 177 秒，而 Full/Staging 的 12 号分片串行运行两者及其他类；9 号分片包含验证生产五分钟锁租约的用例。成功 Full 中实测所有成功作业最高同时运行 19 个、E2E 最高同时运行 16 个，E2E 8 从作业创建到启动约 463 秒（可能包含平台调度，不能断言全为 runner 排队）。将 Full 从 20 片收敛至 19 片、Staging 保持 19 片，E2E 矩阵上限设为已观察到的 16 并发，将 Full 原 20 号的 Process 恢复方法并入较短的 14 号：最新成功运行中 14 号作业 354 秒、原 20 号方法累计 220 秒；并将 Push 恢复移至原 13 号，启动崩溃、readiness 和重放保留在 12 号；将原 8 号 Workflow 类按方法分到 8 号与 15 号，基于两次成功 Full 的报告估计两组测试体分别约 211 秒；两个本地数据仅为单次耗时，新配置在托管 runner 的运行时间和排队情况尚未测量，暂不宣称分片已均衡。两份 workflow 的覆盖守卫和 `actionlint` 已通过；分片守卫原有 5 项和新增独立分片断言 1 项通过。
- 基于线上成功运行 [Full 41216204748](https://github.com/pinpols/file-batch-system/actions/runs/41216204748)、[main Full 41208567917](https://github.com/pinpols/file-batch-system/actions/runs/41208567917) 与 [PR 41250349678](https://github.com/pinpols/file-batch-system/actions/runs/41250349678) 的作业及 Surefire 报告：Full E2E 8 分别 648/656 秒，Workflow 类各 456/473 秒；PR 编排主/补充片 435/265 秒，JobNodeDispatch 类 61 秒；新 PR 首轮为 403/253 秒，主片中 CompensationFailureRecovery、BatchDayWaitingLaunchReference 分别 32.7/30.7 秒，已转移至补充片，变更后待重新验证；该 PR 按变更范围跳过不相关测试，不能代表全量。已将其移至补充片，拆分 Workflow 类并复用现有 15 号片，Full 分片数减少一个；XML 分组分别 18/18 次调用。参数化守卫正反例先红后绿，完整守卫测试 7/7、10/10，静态分片覆盖与 actionlint 通过。随后选取参数化及注入参数方法连同 SDK 用例进行真实容器测试，4/4 通过，运行报告守卫通过；实际完整分片耗时、排队和新 CI 状态待运行验证；参数化守卫不推断参数源总次数。
- 等待断言核查：Push 和通知恢复使用生产 2 分钟租约，旧报告恢复验证生产 5 分钟租约，长等待有业务目的；`atMost` 是上限而非固定等待。SDK Kafka 测试中固定睡 3 秒无法证明消费者就绪，已改为等待组实际分区分配，真实 Kafka 定向用例 1/1 通过；本机与线上属于不同环境，不据此计算性能收益。
- 测试日历使用 UTC，默认截止时间 06:00；本轮不测试截止语义的场景在类或方法内取一次 UTC 次日并复用，避免环境默认时区及短测试跨 UTC 零点时立即截止。
- 已复现：导入、导出、派发链路固定历史业务日在多次运行之间被真实结算，后续派发被关闭业务日拒绝。已改为使用尚未截止的统一业务日；真实 PostgreSQL、Kafka、对象存储与 Worker 定向复测 1/1 通过。
- 定向复核：16 号恢复测试主业务日使用 2099 年；导出恢复中的 2026 结算样本按租户及批次号查询，模板不按业务日过滤，因此该场景日期是样本而非启动截止条件；其 API Push/SMTP 历史失败场景在预热打包依赖后 2/2 通过。派发主链多个用例共用过去业务日且启用真实结算调度，原始 3 个代表用例通过但未覆盖长跑跨结算；现按已复现的同类机制统一该类夹具、请求与文件日期，完整类首次复测 14/15 通过，束派发夹具日期不一致造成 1 项失败；该处修正后定向 1/1 通过，15 项均有修后成功证据，但不是同一次完整类全绿。人工跳过场景同步日期后真实容器定向 2/2 通过；尚未认定其余候选缺陷。
- Atomic 主链测试类的多个用例也使用共享历史业务日并启动真实结算调度；已统一夹具与请求日期，真实容器完整类 12/12 通过。 导入主链同时包含不同相对业务日和远未来数据，已保留日期间隔并改为相对未截止业务日，真实容器完整类 11/11 通过。 Outbox 恢复类的三个场景也已统一夹具与请求日期，真实容器完整类 5/5 通过。 导出主链的业务日、结算样本与会计期间已同步调整，真实容器完整类 3/3 通过。PROCESS 成功与失败类的夹具、请求、数据及水位已同步调整，真实容器完整类 8/8 通过。导入和导出失败路径的夹具与请求已同步业务日，真实容器三类共 6/6 通过；文件内容中与结算无关的日期仍保留。导出内容、分片和存储故障测试同样涉及结算样本，已同步日期和会计期间，真实容器三类分别 1/1 通过。Workflow 终态通知的首次运行、重跑记录与通知内容已对齐业务日，真实容器完整类 2/2 通过。
- `JobMonitoringMapperIntegrationTest` 曾在插入与断言时分别调用本机当前日期，跨午夜可能不一致；已改为对照数据库实际业务日，真实 PostgreSQL 定向集成测试 1/1 通过。
- 过期时间抽查：`WorkflowRunReplayPreviewServiceTest` 的 2026 年过期预期配有固定的 `dateTimeSupport`，`MapperStatusDefaultsTest` 使用固定值核对映射，保留这些确定性样本；有效期的其余候选尚未全部核查。`BatchDayMetricsMapperIntegrationTest` 对相关场景只取一次日期并复用，不能仅凭 `LocalDate.now()` 判定缺陷。
- `FullChainTenantPropagationE2eIT`、`MultiTenantConcurrentE2eIT` 和 `FilesystemBackendPipelineE2eIT` 的固定业务日进入真实启动链；已统一启动日期，文件系统场景同步了结算数据与会计期间；全链路租户传播 1/1、多租户 3/3 通过，文件系统用例在普通批次因缺少系统参数被跳过，按 Full CI 参数单独运行后 1/1 通过。
- 待进一步处理：`AtomicMixedScenarioE2eIT` 和 `AtomicSeedStrictVerifyE2eIT` 的启动业务日已同步，混合执行器 1/1、严格校验 4/4 通过；`AtomicTaskLoadE2eIT` 启动业务日也已同步；涉及容量测试，按用户决定暂不执行性能容量测试；已随 E2E 模块测试编译通过并做源码核对，未执行该负载类。
- `ReplayAdmissionRecoveryE2eIT` 的源任务启动、重放范围和断言，以及 `DedupJobLaunchE2eIT` 的请求、并发和查询日期已统一，重放完整类 1/1、去重完整类 2/2 通过；派发失败场景同步请求与文件业务日，1/1 通过；真实进程恢复 `LaunchProcessCrashRecoveryE2eIT`、`WorkerProcessRestartRecoveryE2eIT` 以及 `StaleWorkerReportFenceE2eIT` 的启动业务日已同步，保留崩溃窗口之间的相对日间隔；启动进程崩溃恢复 2/2、Worker 重启 1/1、旧报告围栏 17/17 通过。`JobPushProcessRecoveryE2eIT`、`WorkflowTerminalNotificationProcessRecoveryE2eIT` 和 `WorkerDrainE2eIT` 的启动业务日已同步；Push 进程恢复 1/1、Worker 排空 4/4、通知进程恢复 1/1 通过。
- `DeadLetterApprovalReplayE2eIT` 的固定日期用于直接构造历史死信源图和文件样本，未作为初始真实作业启动日期；保持历史恢复语义。`ImportFailurePipelineE2eIT` 中保留的日期是导入文件内容样本。
- 其他日期形式：`TriggerAsyncLaunchFullChainE2eIT` 的真实启动场景原固定在 2026 年，已同步夹具与业务日，受影响方法 4/4 通过；涉及旧信封拒绝的固定日期保留。`WorkflowOccurrenceCatchUpApprovalE2eIT` 包含跨日、结算和夏令时专门边界，尚需逐项核对，不能统一改写。
- 2026-11-04 续查：固定 `2026-01-15` 仍出现在 6 个 E2E 文件。`RuntimeConfigImportDispatchE2eIT` 把它同时用于 Trigger 预置、真实启动和生成文件业务日，属于已复现的“历史业务日被真实结算”同类机制；已改为类内一次取 UTC 次日并通过带日期的夹具重载统一三处，真实容器 1/1 通过。`DeadLetterApprovalReplayE2eIT`、`ImportFailurePipelineE2eIT`、`WorkerReportLostAfterBusinessCommitE2eIT`（导出结算样本按租户/批次查询）和 `ProcessE2eFixture` 的无日期重载均为样本或已有显式日期调用，保留。共享夹具 `E2eScenarioFixture.LaunchPreparationSpec` 仍默认 `2026-01-15`：147 处调用经 5 参数/文件束重载隐式使用该默认值写入 `trigger_request.biz_date`，必须与各类随后 launch 的日期一致，不能单独改默认值（尝试改为必填即在本类暴露隐式调用，已撤回）；需逐类核对后再收敛。另按“固定未来时刻与真实时钟比较”筛查后端测试：8 个文件中的 2026-11-05 之后日期均为日历/节假日数据、格式校验样本、映射往返值或计划触发时间样本，未发现会随墙钟到期而翻转的断言。
- 待办：共享夹具隐式默认业务日的逐类核对（147 处调用）、多次 launch/重试场景的业务日一致性，以及时区、日界线与证书/令牌有效期的其余候选；保留根因、受影响入口、验证结果和未覆盖范围。不得将孤立用例通过写成全仓完成。
