# 前后端当前待办唯一总表

> **唯一入口口径（2026-12-19 收口）**：`file-batch-system`（后端）与 `batch-console`（前端）**全部仍未闭环的事项统一集中在本页**，不再散落在前端 `docs/backlog/`、各期审计报告或旧台账中。
> - **当前结论**：双仓 **P0 / P1 本地可编码阻塞项已清零**；近期 40-PR 独立复核（#1625）、发布治理 P1（#1626）、大文件分片上传（#1627 / #514）、业务可运营性 O1–O6（#1628 / #1629 / #515 / #516 / #517）、最近 15 次 PR 复核及 AI 诊断 H01–H11 仓内代码与自动化验证均已合入 `main`。
> - **历史归档**：2026-10 至 2026-12-17 的全部已关闭批次、过程日志与旧快照已无损归档至 [`docs/archive/plans/todo-master-history-2026-12-19.md`](../archive/plans/todo-master-history-2026-12-19.md)。
> - **状态口径**：`⏳ 待联验/演练`（代码已合入，缺目标环境或真机/人工验收） · `🔒 外部阻塞`（需 Staging / Ops / DBA / 业务方 / 外部凭据） · `🔧 P3 微调`（低优顺手收口） · `🟡 暂缓` / `❌ 不做`（留档防重复立项）。

---

<a id="后端执行顺序"></a>
<a id="2026-11-03全部开放事项统一索引"></a>

## 一、近期专项（代码已合入，待联合验收 / 校准 / 演练）

<a id="业务可运营性专项"></a>

### 1.1 业务可运营性专项（双仓）

来源：[2026-12-19 审查报告](../audit/business-operability-review-2026-12-19.md)。后端 `#1628`/`#1629` 与前端 `#515`/`#516`/`#517` 已合入 `main`，剩余真库/页面联验与排空演练：

| 编号 | 端 | 优先级 | 当前状态 | 已合入代码与剩余关闭条件 |
|---|---|---|---|---|
| **OPS-20261219-01** | 双仓 | P0 | ⏳ 待联验 | O1 已合入当日 `dry_run=false` 全状态实例 + 按 `workflow_node_run` 逐 `JOB` 节点判重的 `uninstantiatedPlannedJobs` 与 `openBatchDayCount`；O2 已修复等待/待回执失效路由并接通 `/api/console/queries/file-dispatches` 服务端分页筛选与 `dispatchStatus=ACKED` 枚举。**剩余**：双日历/前日遗留对账，以及值班员/只读双角色 7 张卡片全链路联验。 |
| **OPS-20261219-02** | 双仓 | P1 | ⏳ 待联验 | O3 已隔离 `slaBreaches` 与普通 `openAlerts`；O4 已补齐 A20 `DispatchReceiptPollIntegrationTest`，并直连 `batch.result_version` 聚合 `succeededPendingEffective`/`completedEffective`（排除 `PENDING`/`SUPERSEDED`/`ARCHIVED`）接入首页真实日结就绪度。**剩余**：普通告警/违约四样本对照及驱动真实 `BatchDaySettleScheduler` 的跨日签收联验。 |
| **OPS-20261219-03** | 双仓 | P1 | ⏳ 待校准与演练 | O5 已接入真实开放批窗、近 7 天均值与前端估算依据标注（`avgJobMinutes`/`onlineMaxConcurrentSlots`/默认兜底提示）；O6 已固化 `ConsoleRecoveryDecisionCatalog` 与前端 `RecoveryPlaybookCard`。**剩余**：目标拓扑 5 组场景排空误差校准，以及跨班恢复、权限边界与防重发演练记录。 |

<a id="诊断-harness-交付顺序"></a>

### 1.2 Console AI 诊断、成本与前端降级（双仓）

来源：[AI 诊断 Harness 方案](console-ai-diagnostic-harness-2026-12-12.md) · [2026-12-16 真实模型评测](../verifications/console-ai-live-provider-eval-2026-12-16.md) · [前端 AI/用量/降级台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md)。H01–H11 与安全矩阵 `AI-SEC-01`–`11`、`AI-RAG-01`、`AI-REL-01`–`02` 均已仓内落地并通过本机真实模型 60 例黄金集复测（14/14 校验通过，P95 5.16s）；生产维持 `ranking-enabled=false`，剩余上线前签审与外部验收：

| 编号 | 端 | 优先级 | 当前状态 | 剩余关闭条件 |
|---|---|---|---|---|
| **AI-REL-03** | 后端 | P0 | 🔒 外部阻塞 | 在目标压测环境按 [runbook §6.1](../runbook/console-ai-diagnosis-harness.md) 执行 AI 关闭对照组 vs 故障注入实验组的调度/报表/文件/回执 SLO 对照与回退演练。 |
| **AI-H04** | 双仓 | P1 | ⏳ 待人工盲评 | 以真实脱敏值班工单完成人工盲评，决定是否放行 `ranking-enabled=true` 受控试点。 |
| **AI-RAG-02** | 后端 | P1 | 🔒 外部阻塞 | 纯文本与带工具调用轮次本地均已校准落入 `0.7..1.3`；剩余上线后与外部模型供应商真实账单最终对账。 |
| **AI-SEC-12** | 后端 | P1 | 🔒 外部阻塞 | 安全/法务/运维按 [runbook §6.2](../runbook/console-ai-diagnosis-harness.md) 签署供应商零留存、区域合规、出口白名单与密钥轮换清单。 |
| **FE-AI-2 / 3 / 4** | 前端 | P1 | 🔒 环境验收 | iOS Safari / Android Chrome 真机物理软键盘复核；真实外部 Provider 并发与线上主动 429 限流/超时抽验。 |
| **FE-USAGE-4 / FE-DEGRADE-2** | 双仓 | P1 | 🔒 环境验收 | 生产业务租户切换与 `console_usage_daily` 真实用量/版本维度对账；真机移动端及其他下游服务恢复验收。 |

---

## 二、发布前目标环境（Staging / Ops / DBA / 产品）联合验收

下一阶段联合签收沿用 `G01`–`G09` 与 [32 个场景组清单](full-scenario-acceptance-plan-2026-12-04.md)，总闸门见 [前后端联合上线验收清单](../runbook/go-live-readiness.md) 与 [前端上线准入清单](https://github.com/pinpols/batch-console/blob/main/docs/runbook/go-live-readiness-checklist.md)。

| 顺序 | 责任方 | 主题 | 当前状态 | 剩余关闭条件与权威原文 |
|---|---|---|---|---|
| **1** | 运维 · 双仓 | **Staging 接入与联合发布基线** | 🔒 外部阻塞 | 确认目标主机、配置与 GitHub Environment，固定配对前后端 SHA、不可变镜像 digest 与 release manifest，验收首个稳定回滚基线与故障阻断。见 [后端 Compose CD](../runbook/compose-cd-roadmap.md#8-待办) · [前端 Compose CD](https://github.com/pinpols/batch-console/blob/main/docs/runbook/compose-cd-roadmap.md#目标环境待验收)。<a id="platform-evolution"></a>GitOps 接入状态归 `PLAT-GITOPS-1`（[GitOps 接入指南](../runbook/gitops-onboarding.md)）。 |
| **2** | 平台与应用 · 双仓 | **目标环境核心业务与 Workflow 验收** | 🔒 外部阻塞 | Workflow R01–R36 已验 24/36，剩余 12 项（EX-01/03/04 目标拓扑、容量、部署后观察）；三租户覆盖包 staging 执行；Workflow 活跃上限 W3 滚动发布；共享 Worker 回退三态验证；配置失效混版与跨账号旧标签/OIDC 验收。见 [staging 手册](../runbook/go-live-staging-execution.md) · [Workflow 矩阵](workflow-daily-integration-acceptance-matrix-2026-10-14.md) · [三租户覆盖包](tenant-coverage-packages-2026-11-03.md#harness-固化) · [活跃上限 W3](workflow-active-run-limit-console-plan-2026-11-28.md#3-交付与验收)。 |
| **3** | Worker 与运维 · 后端 | **Worker 恢复、可观测性与集群运维** | 🔒 外部阻塞 | 第 3 批恢复合同（真实 S3/云存储、多实例扫描、失租与断点恢复、外部接收端幂等与原请求身份）；集群 `WK-up-1/2/3`（真实 Pod drain / 驱逐接管 / force-offline）；<a id="事件与可用性监控目标环境验收2026-10-26"></a>`OBS-ENV-01–06`（Prometheus / OTLP / Alertmanager 真实收件与解除）；`RES-2/3/5/6`（多副本连接池预算与 Redis 故障回源告警）；取证包双 Pod 共享卷下载与混版发布器退出顺序。见 [Worker 恢复矩阵](worker-design-remediation-plan-2026-11-22.md#第-3-批恢复合同) · [架构整改状态](backend-architecture-remediation-2026-11-22.md#实施状态2026-11-22) · [容量治理](../runbook/production-capacity-governance.md)。 |
| **4** | DBA 与运维 · 后端 | **数据库迁移、受限角色割接与灾备演练** | 🔒 外部阻塞 | 目标库 V394 孤儿预检与 V396 大表锁等待演练；受限业务角色（Worker / Console / Trigger / Orchestrator）与 Flyway owner 分账号切换；PG 分区 owner 定时预建调度；ShedLock JDBC 切换演练（`V7-TEST-3`）；多节点 PG/Kafka/Redis HA 与真实 PITR 恢复（留存数据对账、RPO/RTO）。见 [数据库总方案](database-integrity-index-partition-remediation-2026-10-18.md) · [引用专项](database-reference-integrity-remediation-2026-10-18.md) · [高可用就绪](../runbook/ha-readiness.md)。 |
| **5** | 产品与前端 · 双仓 | **前端界面、交互、移动端与批量开户验收** | ⏳ 待用户/环境验收 | <a id="前端-todo"></a><a id="批量账号开户bulk-user-provisioning"></a>① 桌面端时刻表重设计、列表空态、表单抽屉与 2026-12-10 UI/UX 打磨（含首页图表化决策）待用户实页确认；② 移动端 `MUI-01`–`08` 真机复验；③ 桌面导航与筛选（前端 `#438`）及产品 IA 整改（`#394`/`#411`）目标环境发布验收；④ 批量账号开户（`bulk-user-provisioning`）真实后端 PG/Redis 并发、过期预览、初始密码交付与审计检索验收。原文细则见 [界面验收台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md) · [批量开户验收](https://github.com/pinpols/batch-console/blob/main/docs/backlog/bulk-user-provisioning.md) · [IA 整改方案](https://github.com/pinpols/batch-console/blob/main/docs/engineering/product-ia-remediation-plan-2026-11-06.md#进度)。 |

---

<a id="worker-生命周期与压测门禁2026-11-18"></a>
<a id="结构瓶颈需业务或容量决策"></a>

## 三、隔离环境容量 A/B 与外部系统按需接入

| 编号 / 主题 | 端 | 当前状态 | 下一步与触发条件 |
|---|---|---|---|
| **BF-20261120-01 / BF-20261122-01..03** · Workflow Launch 容量 A/B | 后端 | ⏳ 待同拓扑复测 | 2026-12-18 宿主 JAR P0/P1/P2 批次 1 已落地 `bizDate` 分区裁剪与重复键扫描降频（1,500 请求速率 12.66→17.21/s、根 launch 498.2→331.8 ms，见[实测报告](../verifications/launch-capacity-p0-p1-p2-2026-12-18.md)）。**下一步**：在 Docker `benchmark.yml` 固定 12 分区 / 6 consumer / 基数 100 同拓扑及目标多宿主环境复测，核对绑定写次数、p95 与 10 万级排空斜率；同时承接 `PERF-20261118` 容量观察。 |
| **OIDC 企业单点登录** | 双仓 | 🔒 随启用范围 | 本地账号绑定已完成；真实企业 IdP 回跳、账号映射与生产启用见 [OIDC 方案](console-oidc-sso-integration-plan-2026-10-09.md) 与 [前端能力矩阵 G08](https://github.com/pinpols/batch-console/blob/main/docs/engineering/backend-capability-alignment-plan-2026-10-25.md#关闭矩阵)。 |
| **托管云基础设施切换（C6）** | 后端 | 🔒 随启用范围 | 端口收敛 B0–B3 与 C1–C5（S3/Kafka SASL-TLS/Redis 驱逐自检/PG 分区 owner 脚本）已落地；上托管云前按 [端口收敛方案 §12](infra-client-port-consolidation-2026-12-12.md#12-切换前检查清单) 完成目标环境验证（C4 Redis Cluster Bucket4j 仅在启用 Cluster 时实施）。 |
| **IPv6 Staging 与 SDK SLSA 证明** | 后端 | 🔒 随发布接入 | IPv6 见 [IPv6 渐进路线](ipv6-happy-eyeballs-rollout-2026-09-24.md)；npm 已启用 provenance，统一 GitHub SLSA 证明随正式 SDK 发布接入（[SDK 发布手册](../runbook/sdk-release.md#sdk-制品来源证明)）。 |

---

## 四、低优先级微调（P3，按需顺手收口）

| 编号 / 来源 | 端 | 说明 |
|---|---|---|
| **前端表单 P3**（[2026-12-18 表单审查](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-18-frontend-form-ui-audit.md)） | 前端 | `AlertRoutingPanel`「匹配条件」3 字段在双列下第 3 项半行（待扩展条件字段时一并排布）；少量整页自定义提示类（`.mt-hint`/`.initial-setup__hint`）按需收口为全局 `.field-hint`。 |
| **前端字体合规 P3**（[2026-12-18 字体审查](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-18-frontend-font-compliance-audit.md)） | 前端 | P1/P2 已完成（显式商业字体名与 16 处手写声明已清零）；仅当未来直接导出对外商用中文成品时再评估按 `unicode-range` 引入 OFL 开源中文字体。 |
| **V7-TEST-5**（[hardening-backlog](hardening-backlog.md#待办v7-活清单)） | 后端 | 本地 MinIO Testcontainer 偶发 S3 405（CI 未复现）；下次复现保留容器日志与端口映射定位根因，不凭推测加重试。 |
| **V6-DBA-P1-1/2 · 索引治理** | 后端 | 按真实生产观察窗口与查询计划驱动，不直接按旧候选建索引；规则见 [索引整改方案](database-index-review-remediation-2026-10-18.md)。 |

---

## 五、条件暂缓与明确不做（防重复立项速查）

| 分类 | 事项 | 触发条件 / 决策理由 |
|---|---|---|
| 🟡 暂缓 | `ADR-024` 冷热分层、`ADR-027` 资源亲和、`ADR-022 v0.2` 7年影子表 + 对象锁、`LIC-2` SBOM 嵌入 artifact | 数据量/备份/异构集群/7年监管或客户 SBOM 要求明确触发后再立项 |
| 🟡 暂缓 | `BF-20261119-02` 控制面按租户分片（No-Go） | 单 PG CPU 持续 > 80% 或压缩 launch 事务后单租户仍不足 12 run/s 时重评（[分片评估](control-plane-sharding-assessment-2026-11-19.md)） |
| 🟡 暂缓 | `BE-AI-REV-4/6/7` & `FE-AI-REV-4/6`（AI 大文件拆分、历史诊断持久化、双语语料）、Phase 3 AI 直接写操作/HITL | 改动对应功能时顺手拆分；结构化诊断快照仅运行时返回；AI 维持只读排障副驾驶 |
| 🟡 暂缓 | 到达组确定性坏数据自动隔离终态（[ADR-046](../architecture/adr/ADR-046-file-bundle-aggregation.md)）、积压自适应并发（`BF-20261118-04`） | 生产重复出现对应运行证据后再评审 |
| ❌ 不做 | `ADR-033` Quartz → Wheel 时间轮替换 | 旧提案已撤销，继续使用 Quartz |
| ❌ 不做 | AI 数据库配置中台（`BE-AI-REV-3`/`FE-AI-REV-7`）、技能审计 UI（`BE-AI-REV-9`/`FE-AI-REV-8`）、移动端完整 AI 历史分享（`FE-AI-REV-5`）、外部 AI Provider 接入无密钥 CI | 2026-12-12 决策锁定：内部控制台内置只读助手不做 SaaS 配置中台，CI 不伪造外部 Provider 验证 |

---

## 六、维护与收口规则

1. **单一真源**：新增前后端任何未闭环待办，统一登记到本页一～四节；专题方案、验收矩阵与前端 `docs/backlog/` 只维护详细用例、操作步骤和证据原文，不再另建独立排期总表。
2. **闭环即清账**：事项完成且合入 `main` 后直接从本页移出，必要时将阶段记录归档至 `docs/archive/plans/`，保持本页一屏可读。
3. **验证分层**：严格区分「仓内代码与单测」「本机真实容器/浏览器」「目标环境（Staging / 生产 / 真机 / 外部 Provider）」，不以本地通过替代目标环境签收。
