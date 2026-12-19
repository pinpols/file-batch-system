# 硬化与遗留问题 Backlog

> 滚动版本：**v7**（2026-10-07 校准；2026-12-19 已将全部未闭环硬化项并入 [`todo-master.md`](todo-master.md) 统一视图）。
> 本页仅保留硬化专项背景与历史清账证据，日常排期与全局待办统一以 [`todo-master.md`](todo-master.md) 为唯一入口。
> 维护规则：见底部。

---

## 总览

v6 周期（57 项硬化条目）**已实质收敛**。2026-06-15 重新核实代码/迁移/CI 后，v6 残留的多数 🟡 项已落地：

| v6 残留项 | v6 标注 | 2026-06-15 实际 | 证据 |
|---|---|---|---|
| DBA-P0-1 `outbox_event` 月分区 | 🟡 待 ops | ✅ 已落地 | `db/migration/V172__outbox_event_monthly_partition.sql`（PR #470）|
| DBA-P0-2 `job_instance` 月分区 | 🟡 待 ops | ✅ 已落地 | `db/migration/V173__job_instance_monthly_partition.sql`（PR #470/#479）|
| OPS-1 生产环境变量同步 | ✅ 部分（治本待 CI）| ✅ 完成 | `.env.example` 为受版本控制的 Compose 权威模板；`check-config-defaults-sync.py`、`check-feature-switch-registry.py`、`check-helm-env-sync.py` 和 `check-production-overlay-safety.py` 共同校验应用/Compose/Helm。`.env.prod` 含真实环境值且被忽略，不再伪装成 CI 可比较输入 |
| V6-P2-POSITIONAL-ARGS inline argc>6 清理 | 方案定稿 | ✅ 完成 | `PositionalArgsConventionTest` 守护已落（CI 绿即无回潮）|

→ v6 实际仅剩 **3 项真未决**，均为低优先 / 证据驱动，无代码级 blocker。

---

## 待办（v7 活清单）

| 编号 | 主题 | 性质 | 触发 / 完成条件 |
|---|---|---|---|
| **V6-DBA-P1-1/P1-2** | 索引治理 | 按当前专项维护 | 旧 V142/V143 候选不直接作为新 DDL 依据；观察窗口、查询计划、约束及回退定义见[索引整改方案](database-index-review-remediation-2026-10-18.md)与[数据库治理](../design/database-schema-governance.md)。 |
| **V7-TEST-3** | `batch.shedlock.provider=jdbc` 装配与互斥 | 🟡 本地完成，切换演练待 staging | `ShedLockJdbcConfigurationIntegrationTest` 以真实 PostgreSQL 验证 JDBC provider、同名锁互斥和释放后重获；全停→切换→全起且无重复触发仍是 staging 运维演练。|
| **V7-TEST-4** | 其余 P1 开关验证 | 🟡 本地代码项完成，真实 provider 待验收 | AI provider/client 与业务服务、Atomic 白名单、资源超限策略、文件到达校验已有专项测试；对象加密增加自动配置装配测试并修复装饰器被 raw bean 误退避；S3 自动建桶覆盖关闭探测与通用 404 创建。真实 AI provider 仍按受控外部验证，不纳入无密钥 CI。|
| **V7-TEST-5** | 本地 MinIO Testcontainer 偶发 S3 405 | 🟡 待复现 | 2026-11-04 本地 `BatchDayMetricsMapperIntegrationTest` 一次失败：`ensureBucketExists` 启动时成功，约 15s 后 `ObjectStoreStartupCheck` 的 PUT/DELETE 返回 405，导致 Spring 上下文无法加载；立即重跑 60/60 通过，CI 未见同类失败。下次复现时保留容器（`docker logs`、`docker port`）并记录同时运行的 Testcontainers；确认根因（端口映射、bitnami 启动重启窗口或容器复用）后再改 `MinioObjectStoreContainer` 等待策略，不凭推测加重试。 |
| **PERF-20261118** | launch-wait 恢复并发与容量口径 | 🟡 观察 | 修复后 1w 同环境收敛 221 s（修复前 491 s），积压时单请求 p95 上升；同日多活跃运行已按 [ADR-050](../architecture/adr/ADR-050-multiple-active-runs-per-biz-date.md) 实现定义级上限（默认 1），Console API 与配对前端配置入口已随后端 `#1481` 与前端 `#412` 合入 `main`。见 [待办总表 §Worker 生命周期与压测门禁](todo-master.md#worker-生命周期与压测门禁2026-11-18)。 |

### 已完成的实施与本地验证

| 编号 | 主题 | 状态 | 证据和验证边界 |
|---|---|---|---|
| **V6-DBA-P1-4** | `ArchiveSchemaDriftCheck` 列**类型/nullability**比对 | ✅ 完成 | `ArchiveSchemaDriftCheck.checkColumnTypesOnStartup()` 已比对 `data_type`、字符长度、数值精度/scale 和限制性 `is_nullable`；`ArchiveSchemaDriftCheckIntegrationTest` 覆盖类型漂移。|
| **V6-D-5** | Worker 4 模块单测密度补齐 | ✅ 完成 | 4 个 `Default*StageExecutor` 与 Import / Export / Process / Dispatch 的 `*StepExecutionAdapterTest` 已覆盖核心契约；与 `todo-master.md` 状态对齐。|
| **V7-TEST-1** | `batch.datasource.business.routing.*` boot 级集成测试 | ✅ 本地完成 | `BatchWorkerProcessConfigRoutingIntegrationTest`、`BatchWorkerProcessTableRoutingIntegrationTest` 和既有默认关闭场景以真实 PostgreSQL 启动完整 Process Worker，覆盖 CONFIG / TABLE / disabled。|
| **V7-TEST-2** | console security rate-limit 真实 HTTP 限流 IT | ✅ 本地完成 | `ConsoleRateLimitHttpIntegrationTest` 通过真实 HTTP Filter 链和 Valkey 验证 expensive-op / file-op 429，并发现及修复 `ConsolePrincipal` 限流键错误。|

### ❌ 不做（已论证，仅存档）

| 编号 | 场景 | 原因 |
|---|---|---|
| V5-P2-1 | 6 类非 SFTP dispatch 渠道单 adapter IT | 业务接入对应渠道时再做 |
| V5-P2-9 | Workflow PIPELINE / MIXED + GATEWAY / FILE_STEP 节点端到端 | 依赖业务驱动；机制已就绪（ADR-009 全 4 stage 落地）|
| P2-3-ext / P2-4-ext | quota 打满压测 / compensation JOB+BATCH 类 | smoke + 4/6 happy-path 已覆盖；剩余留业务真需要时立项 |

---

## 维护规则

- **每发版**：把"已完成"项移到归档（`docs/archive/hardening-backlog-vN.md`），活清单只留未决，避免越来越长。
- **每月**：用 grep + DB 查 + 迁移/CI 核重核每条状态，避免"顶部已完成 / 明细未更新"不一致（v6→v7 这次校准就是修这个漂移）。
- **新发现**：先加进 V7-NEW-N，下次重排时归类到 P0/P1/P2/P3。
