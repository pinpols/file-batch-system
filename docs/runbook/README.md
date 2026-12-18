# 运维 Runbook 索引

- [Compose CD → Kubernetes GitOps 路线](./compose-cd-roadmap.md)：前后端统一 release set、immutable digest、staging 自动部署、production 审批、失败回滚与 GitOps 验收边界。
- [渐进式发布与灰度策略](./progressive-delivery-strategy.md)：分层混合发布矩阵（Worker 租户/池金丝雀、前端与 Console API 蓝绿/租户灰度、Orchestrator/Trigger 滚动短混版、Flyway Expand-Contract）、固定升级顺序与回滚边界。
- [GitOps 接入手册](gitops-onboarding.md)：外部 ops 仓、Argo CD 与集群接入步骤及验收边界。
- [上线审计检查清单](../standards/go-live-audit-checklist.md)：审核方法与判据；实际结果以带日期审计报告记录。
- [GitOps ops 仓模板](../../deploy/gitops/ops-repo-template/README.md)：外部 ops 仓结构、Argo CD staging Application 与 digest values promotion。

部署、监控、灰度、应急、巡检五类 SOP。每份都按线上事件可直接执行的标准维护。

> **应急入口**:发生线上故障时,先看 [incident-response.md](./incident-response.md) → [troubleshooting-decision-tree.md](./troubleshooting-decision-tree.md)。

## 文件清单（编号按"用得最频繁→最少见"排序）

### 一、应急 / 故障响应

| # | 文件 | 作用 |
|---|---|---|
| 01 | [daily-inspection.md](./daily-inspection.md) | 日常巡检 SOP（每日 / 每周 / 每月 check） |
| 02 | [incident-response.md](./incident-response.md) | 故障响应 runbook（P0/P1 标准动作） |
| 03 | [troubleshooting-decision-tree.md](./troubleshooting-decision-tree.md) | 故障决策树（按症状分支定位） |
| 04 | [compensation-cleanup.md](./compensation-cleanup.md) | 补偿失败的只读诊断、恢复边界与升级流程 |
| 04a | [worker-deployment-models.md](../design/worker-deployment-models.md) | Worker 部署模型、路由隔离与容量拓扑设计 |

### 二、部署 / 上线（首次部署或上量）

| # | 文件 | 作用 |
|---|---|---|
| 05 | [docker-deployment.md](./docker-deployment.md) | Docker 部署基线（compose / 单机） |
| 06 | [base-services-deployment.md](./base-services-deployment.md) | Postgres / Kafka / MinIO / Redis 基础依赖部署 |
| 06a | [dependency-operations.md](./dependency-operations.md) | PostgreSQL / Kafka / Valkey / MinIO 日常巡检、故障边界和恢复入口 |
| 07 | [local-development.md](./local-development.md) | 本地开发环境与联调说明 |
| 08 | [orchestrator-statefulset-migration.md](./orchestrator-statefulset-migration.md) | orchestrator 从 Deployment 迁到 StatefulSet |
| 09 | [rolling-upgrade-workers.md](./rolling-upgrade-workers.md) | Worker 滚动升级（Kafka rebalance 安全流程） |

### 三、容量 / 弹性（上量评估）

| # | 文件 | 作用 |
|---|---|---|
| 10 | [autoscaling-strategy.md](./autoscaling-strategy.md) | k8s HPA / VPA 弹性伸缩策略 |
| 11 | [ha-elastic-scaling.md](./ha-elastic-scaling.md) | 水平 HA + 弹性缩容兼容性手册（必看部署前 checklist）|
| 12 | [pg-table-partitioning.md](./pg-table-partitioning.md) | PG 表分区运维（job_instance / outbox 等大表） |
| 13 | [read-replica.md](./read-replica.md) | Console-API 读写分离（PG streaming replication） |
| 14 | [object-storage-lifecycle-policy.md](object-storage-lifecycle-policy.md) | MinIO 桶生命周期策略（自动清理） |
| 15 | [backup-and-pitr.md](./backup-and-pitr.md) | **PG 备份 / PITR / 容量护栏**（上线前必做:base+WAL+逻辑导出、恢复演练、磁盘告警） |
| 15a | [dedup-ledger-retention.md](./dedup-ledger-retention.md) | 幂等 dedup ledger 留存治理（outbox/instance 双台账无自动清理,季度归档 SOP + 清理 SQL） |
| 15b | [production-capacity-governance.md](./production-capacity-governance.md) | 生产容量与存储增长治理（PG 热表 / Kafka retention / 对象存储 lifecycle / 文件通道 / 状态后端 / Quartz / 观测 / 压测边界） |
| 16 | [ha-readiness.md](./ha-readiness.md) | **生产 HA 就绪 Checklist（P0/P1）**——基础件 HA(Kafka/PG Patroni/备份/Redis Sentinel/PgBouncer)逐项 + 应用侧已做对照 |
| 16a | [heavy-workload-operations.md](./heavy-workload-operations.md) | 重任务定容、专用资源池、灰度、排障与回滚 |
| 16b | [high-risk-operations.md](./high-risk-operations.md) | 文件、数据库、Kafka、对象存储、Redis/Valkey 与 Docker 的删除/重置命令边界 |

### 四、灰度 / 切换（特性开关）

| # | 文件 | 作用 |
|---|---|---|
| 15 | [feature-switches.md](./feature-switches.md) | 跨模块能力开关索引、默认值、风险和回滚 |
| 16 | [config-governance.md](./config-governance.md) | 配置分类、生效方式、滚动重启、版本 CAS 与实例确认边界 |
| 16a | [config-ops-tiering.md](./config-ops-tiering.md) | 配置运维入口 L0-L3 分层：哪些必须一等化，哪些保持容量参数 / 应急阀 / 内部实现 |
| 16b | [environment-variable-governance.md](./environment-variable-governance.md) | 开发、场景测试、压测、生产的环境变量入口、对齐检查和变量治理体系 |
| 16c | [config-key-access-governance.md](./config-key-access-governance.md) | 程序内直接字符串 key 读取配置的治理边界、保留例外与 CI 增量拦截策略 |
| 17 | [mq-topic-routing-rollout.md](./mq-topic-routing-rollout.md) | MQ topic 分流（PATTERN / FIXED / TENANT_SCOPED / DIRECT_ONLY）切换 |
| 17a | [stateful-backend-cutover.md](./stateful-backend-cutover.md) | Quota / Report Outbox / Object Storage 有状态后端切换守卫与 SOP |
| 17b | [kafka-cluster-cutover.md](./kafka-cluster-cutover.md) | Kafka topic 预建加固、直连 worker 清单与集群排空切换/回滚 |

### 五、观测 / 安全 / 验证 / CI

| # | 文件 | 作用 |
|---|---|---|
| 18 | [observability-stack.md](./observability-stack.md) | 一站式观测部署 + 排障 SOP（Prometheus / Loki / Tempo / OTel）|
| 18a | [slo-sli-catalog.md](./slo-sli-catalog.md) | 批量调度 SLO / SLI 与可用性、事件、批量作业三类告警覆盖矩阵 |
| 19 | [quartz-capacity-baseline.md](./quartz-capacity-baseline.md) | Quartz 容量基线压测（识别容量拐点）|
| 20 | [backend-sim-reliability.md](../testing/backend-sim-reliability.md) | 后端 Sim 可靠性场景组、运行入口与验证分层 |
| 21 | [security-scan.md](./security-scan.md) | 本地扫描与 GitHub 告警分类、修复、误报和合并后收尾 |
| 22 | [ci.md](./ci.md) | CI 流水线说明（pr-gate / full-ci-gate + 触发时机 + 超时）|
| 23 | [console-login-encryption.md](./console-login-encryption.md) | Console 登录请求体 RSA+AES 加密 + 密钥轮换 SOP |
| 24 | [jvm-tuning-and-profiling.md](./jvm-tuning-and-profiling.md) | JVM 参数(按模块分档)+ profiling 工具链 + 生产 5 类症状 SOP |
| 25 | [credential-matrix.md](./credential-matrix.md) | **凭据矩阵**:各类凭据(片级账密/渠道/密码/内部密钥/JWT/KMS/对象存储/DB)存哪、怎么注入、prod 强校验、上线必配否、谁负责 |
| 26 | [sonar.md](./sonar.md) | SonarQube 扫描与门禁 SOP（本地一键扫描、报告解读、CI 门禁配置、质量基线） |
| 27 | [script-execution-permissions.md](./script-execution-permissions.md) | macOS/Linux 本地脚本执行权限检查与一键恢复 |
| 28 | [gitlab-self-managed-migration.md](./gitlab-self-managed-migration.md) | GitLab Self-Managed Free + 自建 Docker Runner 迁移、隔离、验收和回滚方案 |
| 29 | [quarterly-dependency-governance.md](./quarterly-dependency-governance.md) | 依赖持续告警、季度集中盘点、单 PR 实施与紧急漏洞例外流程 |
| 30 | [console-ai-diagnosis-harness.md](./console-ai-diagnosis-harness.md) | Console AI 诊断 Harness 开关治理、紧急回退、可观测指标与值班排障 SOP |

## 专题入口

| 领域 | 文档 |
|---|---|
| 上线与环境 | [前后端联合上线验收与签收](./go-live-readiness.md)、[staging 执行](./go-live-staging-execution.md)、[环境边界](./environment-profile-boundaries.md)、[环境变量治理](./environment-variable-governance.md)、[发布](./releasing.md)、[数据库迁移](./db-migration-checklist.md) |
| Trigger 与批量日 | [Trigger 运维](./trigger-operations.md)、[依赖感知 fire](./dependency-aware-fire.md)、[批量日门禁](./batch-day-gate-howto.md)、[事件到达](./event-driven-arrival.md) |

异步 launch 的当前边界见[迁移说明](trigger-async-launch-rollout.md)和[Trigger 运维](trigger-operations.md)，旧开关与同步回退步骤已退役。
| 多租户与数据 | [RLS](./multi-tenant-rls.md)、[RLS 严格灰度](./multi-tenant-rls-strict-rollout.md)、[biz 路由](./biz-tenant-routing.md)、[PG session](./pg-session-tuning.md)、[分区运维](./pg-table-partitioning.md) |
| Worker 与恢复 | [重任务容量与资源池](./heavy-workload-operations.md)、[Atomic 隔离](./atomic-worker-production-isolation.md)、[Worker 扩缩容边界](./k8s-worker-scaling-boundary.md)、[checkpoint](./platform-worker-checkpoint-howto.md)、[Dispatch 模板](./dispatch-adapter-template.md) |
| 文件与对象存储 | [Filesystem](./object-storage-filesystem.md)、[S3 后端](./object-storage-s3-backends.md)、[文件完整性与恢复](../design/file-integrity-recovery.md)、[控制总数对账](./control-total-reconciliation-howto.md) |
| 安全与权限 | [密码安全](../design/multi-tenant-and-security.md)、[角色治理](./role-redesign-config-admin-audit.md)、[租户 Worker 接入](./per-tenant-worker-onboarding.md) |
| 观测与韧性 | [SLO / SLI 目录](./slo-sli-catalog.md)、[Console AI 诊断 Harness](./console-ai-diagnosis-harness.md)、[分布式追踪](./distributed-tracing.md)、[锁检查](./distributed-locking-checklist.md)、[维护模式](./maintenance-mode.md)、[降级](./downstream-degradation.md)、[告警升级](./alert-escalation.md)、[Job 与 Workflow 终态通知](workflow-terminal-notifications.md)、[OpenLineage](./openlineage-lineage.md)、[本地日志](./local-log-layout.md) |
| 测试与 CI | [BE 验收](./be-acceptance.md)、[E2E 分层](./e2e-tier-strategy.md)、[后端 Sim 可靠性场景组](../testing/backend-sim-reliability.md)、[种子校验](./seed-validation.md)、[CI 门禁耗时分析](../verifications/ci-gate-runtime-optimization-2026-10-07.md)、[取证回放](./forensic-replay-howto.md) |
| SDK 发布 | [双轨灰度](./sdk-dual-rollout.md)、[SDK 发布](./sdk-release.md)、[Python 发布](./sdk-python-release.md) |
| 故障剧本 | [Playbooks 索引](./playbooks/README.md) |
| CI 专项 | [CI Runbook 索引](./ci/README.md)；[前后端 CI 定时治理](./ci-schedule-governance.md) |

异步 launch 的当前边界见[迁移说明](trigger-async-launch-rollout.md)和[Trigger 运维](trigger-operations.md)，旧开关与同步回退步骤已退役。

## 补充与历史专题

| 领域 | 文档 |
|---|---|
| 环境接入 | [首租户配置](./first-tenant-config-quickstart.md)、[移动端隧道](./mobile-frontend-tunnel.md)、[跨主机 SSH 隧道](./ssh-tunnel-cross-host.md)、[IPv6 兼容](./ipv6-runtime-compatibility.md) |
| 运行控制 | [维护模式](./maintenance-mode.md)、[实例暂停恢复](./instance-pause-resume.md) |
| 治理与原始证据 | [索引治理](../design/database-schema-governance.md)、[分区运维](pg-table-partitioning.md)、[SQL 审计](../archive/audit/sql-audit-2026-05-20.md)、[E2E/IT 优化](../archive/verifications/e2e-it-optimization-2026-05-22.md)、[TIA POC](../archive/verifications/tia-poc-2026-05-22.md)、[Compose CD 路线](compose-cd-roadmap.md)、[上线真实性审计报告](../audit/go-live-realism-audit-2026-06-21.md) |

## 角色路径

| 角色 / 场景 | 顺序 |
|---|---|
| 本地起服务 | 07 → 06 → 05 |
| 上 staging | 05 → 06 → 11 → 18 |
| 上 prod | 25（凭据矩阵:逐行核对必配 + prod fail-fast 项）→ 11（部署前 checklist） → 10 → 18 → 02 |
| 故障处理（长期停滞 / 数据异常） | 02 → 03 → 04 |
| 容量评估 / 上量 | [生产容量治理](production-capacity-governance.md) → 11 → 12 → 13 → 15b |

## 与其他子目录的分工

| 目录 | 视角 |
|---|---|
| `runbook/`（本目录） | 运维向 / 可执行 SOP |
| [`../architecture/`](../architecture/README.md) | 工程向 / 设计原理 |
| [`../testing/release-gate.md`](../testing/release-gate.md) | release 前的 CI 门禁清单（与上线 SOP 互补）|
| [`../analysis/`](../plans/README.md) | 问题分析 / 硬化 backlog |
- [CI 变更范围契约](change-scope-contract.md)：按变更域复用 CI 探测结果，避免各 workflow 重复维护路径规则。
- [工程流程 Harness](engineering-flow-harness.md)：项目结构、变更预检、生成物/双仓契约、本地运行态、PR 收尾和批量调度验收的统一只读入口。

## 脚本运行环境

| 文档 | 职责 |
|---|---|
| [script-runtime-compatibility-matrix.md](script-runtime-compatibility-matrix.md) | 测试与运维脚本运行环境兼容矩阵 |
