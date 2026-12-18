# 渐进式发布与组件级发布策略（Progressive Delivery Strategy）

- 文档类型：运维 Runbook / 发布架构策略
- 适用范围：`file-batch-system`（后端控制面、5 类 Worker、Flyway、Kafka、Valkey）与 `batch-console`（前端）
- 关联文档：
  - [发布与发版手册](releasing.md)
  - [Compose CD 演进路线图](compose-cd-roadmap.md)
  - [部署脚本说明](../../scripts/deploy/README.md)
  - [Nginx 成对蓝绿 / 租户灰度路由示例](../../deploy/docker/nginx/canary-routing.conf.example)

> **最高发布质量标准**：对强状态机批处理平台而言，发布质量的最高标准不是“零停机”，而是**零任务丢失、零非预期重复执行、零数据损坏，以及故障可暂停、可追踪、可恢复**。

---

## 1. 组件级发布策略矩阵

本系统不应统一套用单一发布策略，而应按各组件的状态模型、协议边界与副作用特征实行**组件级策略体系**：

| 组件 | 主发布策略 | 辅助策略 | 推荐度 | 关键前置与边界 |
|---|---|---|---|---|
| **5 类 Worker**（import/export/process/dispatch/atomic） | **Worker Pool 金丝雀** | Drain + 分波次受控替换 | ★★★★★ | 必须同时实现 Kafka Topic / Consumer Group 隔离，不能仅靠 `worker_pool_code` |
| **Orchestrator** | **受控替换 / 滚动发布** | 协议兼容 + 版本栅栏 | ★★★★★ | 协议变更走 Consumer-First 或 `COORDINATED` 模式；先 `/internal/orchestrator/drain` |
| **Trigger** | **受控替换 / 滚动发布** | 调度保护 + 防重复触发 | ★★★★★ | 依赖 Quartz 集群锁 + `trigger_occurrence` 幂等键；状态机变更先暂停触发入口 |
| **Console API** | **受控替换 / 滚动发布** | 租户级灰度 | ★★★★★ | 灰度身份必须来自认证后的可信上下文，禁止直信外部 `X-Tenant-Id` |
| **Console 前端** | **版本化发布** | 与 Console API 成对蓝绿 | ★★★★ | 与后端共享不可变 `release-manifest.json`，禁止前端与 Console API 跨代混跑 |
| **PostgreSQL（Flyway）** | **Expand-and-Contract** | 独立预迁移 + 锁超时保护 | ★★★★★ | 强制 `lock_timeout` / `statement_timeout`、在线 DDL 安全检查与 N/N-1 兼容 |
| **Kafka** | **协议兼容发布** | 消费者版本 / Topic 隔离 | ★★★★★ | 消费端容忍新增字段，严禁无隔离的同 Consumer Group 随机百分比灰度 |
| **Valkey（Redis）** | **兼容升级** | 缓存 Key 与会话版本控制 | ★★★★ | N/N-1 混版期间保证 Session / 缓存序列化前后兼容，避免反序列化失败 |
| **AI 功能** | **Feature Flag** | 租户级灰度 | ★★★★★ | 通过功能开关与租户白名单渐进放量，与基础设施发版解耦 |

### 1.1 组件级发布拓扑与隔离边界示意图

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  Client(["浏览器 / 外部调用方"]):::entry --> Edge["边缘 Nginx<br/>剥离伪造灰度 Header"]:::ext
  Edge -->|"auth_request 校验会话/JWT"| Auth["内部鉴权轨道解析<br/>X-Auth-Canary-Track"]:::control
  Auth -->|"Track=0 稳定轨"| PairStable["Frontend Stable +<br/>Console API Stable"]:::control
  Auth -->|"Track=1 试点租户"| PairCanary["Frontend Canary +<br/>Console API Canary"]:::worker

  PairStable --> Valkey[("Valkey<br/>N/N-1 会话与缓存兼容")]:::store
  PairCanary --> Valkey
  PairStable --> PG[("PostgreSQL<br/>Flyway 独立预迁移 +<br/>Expand-and-Contract")]:::store
  PairCanary --> PG

  subgraph CP["控制面 · 受控替换 + Drain"]
    direction TB
    Trig["Trigger<br/>Quartz 锁 + occurrence 幂等"]:::control
    Orch["Orchestrator<br/>/internal/orchestrator/drain"]:::control
    Trig --> Orch
  end

  Orch --> PG
  Orch -->|"base Topic"| KafkaStable{{"Kafka · 稳定消费组"}}:::mq
  Orch -->|"base.node.{canary}<br/>或租户独立 Topic"| KafkaCanary{{"Kafka · 金丝雀独立消费组"}}:::mq

  KafkaStable --> WorkerStable["五类 Worker 稳定池<br/>Drain → 替换"]:::worker
  KafkaCanary --> WorkerCanary["五类 Worker 金丝雀池<br/>试点租户"]:::worker
  WorkerStable --> PG
  WorkerCanary --> PG

  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

---

## 2. 7 项核心架构边界（必须遵守）

### 2.1 Worker Pool 不等于 Kafka 消费隔离（P0）
- 仓库 `AbstractTaskConsumer` 支持 `base.node.{ourWorkerCode}` 直达粘性 Topic 及 `TENANT` 后缀 Topic，但在默认 `SINGLE` 模式下，所有同类型 Worker 订阅同一 `base` Topic 并共用同一 `consumerGroupId()`。
- **规则**：执行 Worker 金丝雀时，**仅配置不同的 `worker_pool_code` 无法隔离 Kafka 消费**。必须同时满足以下之一并完成验证：
  1. 为试点租户/作业启用直达 Topic（`base.node.{canaryWorkerCode}`）或租户独立 Topic，且金丝雀 Worker 使用独立 `consumerGroupId`；
  2. 在 `subscribeProperties` / 租户白名单边界明确隔离旧版与新版 Worker 的可消费租户集合，且确认旧版不会误消费试点消息。

### 2.2 Worker Drain 不能只看 `current_load == 0`（P0）
- 进程内优雅停机由 `GracefulKafkaShutdown` 编排：
  1. 标记注册状态为 `DRAINING`（通知 Orchestrator 停止新派发）；
  2. 调用 `KafkaListenerEndpointRegistry#stop()` 停止拉取新消息并提交已完成 offset；
  3. 调用 `ActiveTaskLeaseRegistry#awaitDrain()` 等待所有在途租约归零；
  4. `TaskExecutionPool` `@PreDestroy` 等待线程池中已认领任务执行完成、结果上报及文件写入落盘。
- **规则**：判断 Worker 已安全 Drain 必须同时确认：**无新消息拉取、在途租约归零、线程池无排队/运行任务、结果已上报、文件写入已关闭**；Docker 容器 `stop_grace_period` 必须大于等于 `gracefulShutdownTimeoutSeconds`。Drain 超时时**暂停发布**，不得默认强制杀死在途任务。

### 2.3 Compose 不天然支持零停机 RollingUpdate（P0）
- `docker compose up -d --no-deps <service>` 会原地重建单副本容器，存在短暂切换窗口，**不等同于 Kubernetes `RollingUpdate`**。
- **规则**：当前 Compose 阶段统称为**分波次受控替换（Staged Controlled Replacement）**，由 `scripts/deploy/compose-release.sh` 显式控制互斥锁、预迁移、Drain、分波次替换、健康检查与状态机落盘。需要零停机切换的无状态层（Console API / 前端）通过 Nginx 双 upstream 成对蓝绿承载。

### 2.4 不机械固定升级顺序（P0）
- `DB → Orchestrator/Trigger → Workers → Console` 仅作为向后兼容变更（`STANDARD` 模式）的默认顺序（`BATCH_RELEASE_ROLLOUT_ORDER=control-first`）。
- **规则**：若本次变更涉及 Kafka 消息格式、任务认领协议或状态机新状态，必须按兼容方向切换：
  - **Consumer-First**：先升级兼容新旧协议的 Worker（`BATCH_RELEASE_ROLLOUT_ORDER=worker-first`），再升级 Orchestrator/Trigger；
  - **强状态机语义变更**：进入 `COORDINATED` 模式，先暂停相关触发/调度入口，排空在途任务后协调升级，再恢复入口。

### 2.5 数据库迁移安全不止禁止 `DROP COLUMN`（P1）
- 在线存量库升级时，以下操作同样会导致生产锁表或应用报错：`ADD COLUMN ... NOT NULL`（无安全默认/大表重写）、直接加 `UNIQUE` / `FOREIGN KEY` / `CHECK`（未带 `NOT VALID` 获取 `ACCESS EXCLUSIVE` 长锁）、`ALTER COLUMN TYPE`、`RENAME TABLE/COLUMN`、直接删表（`ban-drop-table`）、`DROP NOT NULL`。
- **规则**：
  - `.squawk.toml` 启用完整在线 DDL 风险规则集（配合 `scripts/ci/check-migration-safety.sh` 仅扫描增量新迁移，不误伤历史文件）；
  - `compose-release.sh migrate` 默认注入 `lock_timeout=5s` 与 `statement_timeout=60s`（可通过 `BATCH_RELEASE_MIGRATE_LOCK_TIMEOUT` / `BATCH_RELEASE_MIGRATE_STATEMENT_TIMEOUT` 调整），防止长锁拖垮在线业务；
  - 迁移操作共享环境级发布互斥锁，禁止并发迁移。

### 2.6 租户灰度严禁直信客户端 `X-Tenant-Id`，且须校验 Valkey 兼容（P1）
- 灰度分流身份必须由**认证后的可信上下文**决定（如内部鉴权网关 / Nginx `auth_request` 子请求注入的内部头，或服务端签名的 HttpOnly Cookie），**边缘代理必须先剥离客户端伪造的灰度 Header**，防止用户自行篡改 Header 绕过灰度规则或租户边界。
- 稳定版与灰度版共享 Valkey 时，任何 Session Payload、认证凭证结构或共享缓存对象的序列化变更必须保持 N/N-1 双向兼容（或按版本命名空间隔离 Key）。

### 2.7 批处理验收必须基于业务证据，而非单纯“观察 15 分钟”（P1）
- 批处理任务受业务日与调度窗口驱动，“15 分钟零报错”可能只是期间根本没有跑过目标任务。
- **规则**：灰度/发布后验证（`VERIFYING` / `POSTCHECK`）必须以**业务证据**作为通过门槛：
  - 目标类型的任务真实执行完成数达到阈值（例如试点租户至少完成 1 轮完整 `import → process → export → dispatch/reconcile` 链路）；
  - 覆盖当前业务日（`bizDate`）触发与对账收敛；
  - 无新增超时租约回收、无异常 DLQ 增长、无协议/SDK 版本拒绝突增。

---

## 3. 四种标准发布模式

根据变更风险选择模式（对应 `BATCH_RELEASE_MODE`，无需每次发版都走完整金丝雀）：

| 模式 | 适用场景 | 状态流转 |
|---|---|---|
| **`STANDARD`**（默认） | 普通 Bug 修复、日志、指标、向后兼容的性能优化 | `CREATED → PRECHECK → MIGRATING(可选) → PROMOTING → POSTCHECK → COMPLETED` |
| **`CANARY`** | Worker 核心处理逻辑、算法/规则引擎、高风险业务链变更 | `CREATED → PRECHECK → MIGRATING(可选) → CANARY → VERIFYING → PROMOTING → POSTCHECK → COMPLETED` |
| **`COORDINATED`** | 状态机语义、调度策略、Kafka 协议、多组件强协同变更 | `CREATED → PRECHECK → QUIESCING → DRAINING → MIGRATING(可选) → PROMOTING → POSTCHECK → RESUMING → COMPLETED` |
| **`MAINTENANCE`** | 无法向后兼容的重大变更、跨大版本基础设施迁移 | `CREATED → PRECHECK → MAINTENANCE_ENTERING → DRAINING → MIGRATING → PROMOTING → POSTCHECK → MAINTENANCE_EXITING → COMPLETED` |

> 对强状态机系统而言，语义发生不兼容变化时选择 `COORDINATED` 有计划地暂停相关入口，比强行追求零停机更安全。

### 3.1 四种发布模式与升级方向示意图

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  Start(["CREATED → PRECHECK"]):::entry
  M1["STANDARD<br/>默认受控替换"]:::control
  M2["CANARY<br/>试点金丝雀"]:::worker
  M3["COORDINATED<br/>协议/状态机协同"]:::mq
  M4["MAINTENANCE<br/>不可兼容窗口"]:::ext

  Start --> M1
  Start --> M2
  Start --> M3
  Start --> M4

  M1 -. "可选 MIGRATING" .-> P1["PROMOTING<br/>control-first / worker-first"]:::control --> V1["POSTCHECK → COMPLETED"]:::worker
  M2 -. "可选 MIGRATING" .-> C2["CANARY → VERIFYING<br/>业务证据达标"]:::mq --> P2["PROMOTING"]:::control --> V2["POSTCHECK → COMPLETED"]:::worker
  M3 --> Q3["QUIESCING → DRAINING<br/>→ 可选 MIGRATING"]:::mq --> P3["PROMOTING<br/>按兼容方向"]:::control --> V3["POSTCHECK → RESUMING<br/>→ COMPLETED"]:::worker
  M4 --> E4["MAINTENANCE_ENTERING<br/>→ DRAINING → MIGRATING"]:::store --> P4["PROMOTING"]:::control --> V4["POSTCHECK → MAINTENANCE_EXITING<br/>→ COMPLETED"]:::worker

  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

---

## 4. 统一发布状态机（Release State Machine）

当前阶段直接通过 Compose 部署工具链（`scripts/deploy/compose-release.sh` + `scripts/deploy/release_state.py`）落地状态机与持久化，**不单独引入新的发布微服务或工作流引擎**。

### 4.1 主流程与异常处理

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
stateDiagram-v2

  [*] --> CREATED
  CREATED --> PRECHECK
  PRECHECK --> QUIESCING: COORDINATED
  PRECHECK --> MAINTENANCE_ENTERING: MAINTENANCE
  PRECHECK --> MIGRATING: pre-migrate=1
  PRECHECK --> CANARY: CANARY
  PRECHECK --> PROMOTING: STANDARD
  QUIESCING --> DRAINING
  MAINTENANCE_ENTERING --> DRAINING
  DRAINING --> MIGRATING: pre-migrate=1
  DRAINING --> PROMOTING
  MIGRATING --> CANARY: CANARY
  MIGRATING --> PROMOTING
  CANARY --> VERIFYING
  VERIFYING --> PROMOTING
  PROMOTING --> POSTCHECK
  POSTCHECK --> RESUMING: COORDINATED
  POSTCHECK --> MAINTENANCE_EXITING: MAINTENANCE
  POSTCHECK --> COMPLETED: STANDARD / CANARY
  RESUMING --> COMPLETED
  MAINTENANCE_EXITING --> COMPLETED

  PRECHECK --> FAILED
  MIGRATING --> FAILED
  CANARY --> FAILED
  VERIFYING --> FAILED
  PROMOTING --> FAILED
  POSTCHECK --> FAILED

  FAILED --> PAUSED: 保留现场
  PAUSED --> RETRYING: 重试失败阶段
  PAUSED --> ROLLING_BACK: 满足兼容回滚条件
  PAUSED --> FIXING_FORWARD: 不可回滚/前向修复
  PAUSED --> RECOVERY_REQUIRED: 需人工恢复
  PAUSED --> CANCELLED: 安全取消
  ROLLING_BACK --> ROLLED_BACK
  ROLLING_BACK --> RECOVERY_REQUIRED: 回滚失败

  class COMPLETED,ROLLED_BACK ok
  class FAILED,RECOVERY_REQUIRED fail
  class QUIESCING,MAINTENANCE_ENTERING,DRAINING,VERIFYING,PAUSED,RETRYING,ROLLING_BACK,FIXING_FORWARD wait
  class CANCELLED muted
  classDef ok fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef fail fill:#dc26261a,stroke:#dc2626,stroke-width:1.5px
  classDef wait fill:#d977061a,stroke:#d97706,stroke-width:1.5px
  classDef muted fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

### 4.2 异常暂停与恢复决策流

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TD
  Any(["任意阶段异常 / Drain 超时 / 健康检查失败"]):::entry --> Failed["FAILED<br/>记录失败阶段、原因与诊断快照"]:::fail
  Failed --> Paused["PAUSED<br/>暂停后续推进，保留现场与审计"]:::wait
  Paused --> Eval{"评估版本、数据库迁移<br/>与在途任务状态"}:::control
  Eval -->|"瞬时故障 / 阶段幂等"| Retry["RETRYING<br/>从失败阶段恢复"]:::wait
  Eval -->|"DB 与协议向后兼容"| Rollback["ROLLING_BACK<br/>恢复 previous.json"]:::wait
  Eval -->|"DB / 协议不可逆"| FixFwd["FIXING_FORWARD<br/>新版本前向修复"]:::control
  Eval -->|"自动恢复不可行"| Manual["RECOVERY_REQUIRED<br/>人工介入恢复"]:::fail
  Eval -->|"未产生半完成副作用"| Cancel["CANCELLED<br/>安全取消"]:::muted
  Rollback -->|"健康与 digest 校验通过"| RolledBack["ROLLED_BACK<br/>已回滚"]:::ok
  Rollback -->|"回滚校验失败"| Manual

  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef ok fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef fail fill:#dc26261a,stroke:#dc2626,stroke-width:1.5px
  classDef wait fill:#d977061a,stroke:#d97706,stroke-width:1.5px
  classDef muted fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

### 4.3 状态定义

| 状态 | 中文含义 | 主要职责 |
|---|---|---|
| `CREATED` | 已创建 | 记录发布 ID、环境、模式、升级顺序与操作人 |
| `PRECHECK` | 发布前检查 | 校验 Manifest、Compose 配置、环境文件、业务日/依赖与版本兼容 |
| `QUIESCING` | 入口静默（协调模式） | 暂停相关触发器/新任务入口，防止新状态进入旧链 |
| `MAINTENANCE_ENTERING` | 进入维护窗口 | 切换维护模式，停止业务入口 |
| `DRAINING` | 在途排空 | 排空 Orchestrator / Worker 在途任务，等待租约与执行池归零 |
| `MIGRATING` | 数据库迁移 | 独立执行 Flyway 兼容迁移（带锁超时保护） |
| `CANARY` | 灰度发布 | 启动试点租户或隔离 Worker Pool 新版本 |
| `VERIFYING` | 灰度验证 | 核对业务完成量、完整链路、死信、租约与数据一致性 |
| `PROMOTING` | 全量晋级 | 按配置顺序（`control-first` 或 `worker-first`）执行分波次替换 |
| `POSTCHECK` | 发布后检查 | 全组件镜像摘要、健康端点与业务健康核验 |
| `RESUMING` | 恢复业务（协调模式） | 恢复触发器与业务入口 |
| `MAINTENANCE_EXITING` | 退出维护窗口 | 恢复正常对外服务 |
| `COMPLETED` | 发布完成 | 固化 `stable.json`，记录审计并释放发布锁 |
| `PAUSED` | 发布暂停 | 暂停后续推进并保留现场，等待人工评估 |
| `FAILED` | 发布失败 | 记录失败阶段、原因与诊断快照 |
| `RETRYING` | 发布重试 | 从失败阶段幂等恢复执行 |
| `ROLLING_BACK` | 正在回滚 | 在满足兼容条件时恢复至 `previous.json` |
| `ROLLED_BACK` | 已回滚 | 回滚完成且健康验证通过 |
| `FIXING_FORWARD` | 前向修复 | 数据库/协议已不可逆时，通过新版本前向修复 |
| `RECOVERY_REQUIRED` | 待人工恢复 | 自动恢复或回滚失败，必须人工介入 |
| `CANCELLED` | 发布取消 | 安全终止发布，不遗留未知半完成状态 |

### 4.4 Worker 子状态机

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
stateDiagram-v2

  [*] --> RUNNING
  RUNNING --> DRAINING: 标记 DRAINING + 停拉 Kafka
  DRAINING --> DRAINED: 在途租约=0 且执行池空闲
  DRAINING --> PAUSED: Drain 超时（禁止强杀在途任务）
  DRAINED --> STOPPING
  STOPPING --> STOPPED
  STOPPED --> REPLACING
  REPLACING --> STARTING
  STARTING --> HEALTH_CHECKING
  HEALTH_CHECKING --> READY
  HEALTH_CHECKING --> PAUSED: 健康检查失败
  READY --> RUNNING: 恢复认领

  class RUNNING,DRAINED,READY ok
  class DRAINING,PAUSED,HEALTH_CHECKING wait
  class STOPPED muted
  classDef ok fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef fail fill:#dc26261a,stroke:#dc2626,stroke-width:1.5px
  classDef wait fill:#d977061a,stroke:#d97706,stroke-width:1.5px
  classDef muted fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

> Drain 超时或健康检查失败时，必须转入 `FAILED → PAUSED`，**严禁默认强制终止在途任务**。

### 4.5 状态机 10 项核心约束
1. **发布互斥**：同一环境通过原子锁目录（`.deploy-lock`）禁止 `deploy` / `migrate` / `rollback` / `cancel` 并发执行。
2. **状态持久化**：每次流转原子写入 `$state_dir/release-state.json`，包含当前状态、最后完成阶段、失败原因与完整 `history[]`。
3. **断点恢复**：进程异常中断后，可通过 `compose-release.sh status <env>` 查看现场，并决定重试、回滚、前向修复或人工恢复。
4. **阶段幂等**：拉镜像、Flyway 迁移、按摘要替换容器均保持幂等。
5. **状态流转校验**：由 `scripts/deploy/release_state.py` 强制校验合法边，禁止非法跳转。
6. **版本兼容校验**：混版期间依赖 `DefaultWorkerRegistryService` 协议/SDK 版本校验与 `.squawk.toml` 在线 DDL 门禁。
7. **任务安全保护**：未完成 Drain 不直接替换 Worker；严格匹配 `stop_grace_period`。
8. **条件回滚**：仅当数据库与协议满足向后兼容时允许自动/手动回滚；否则停留在 `PAUSED` 转 `FIXING_FORWARD` 或 `RECOVERY_REQUIRED`。
9. **人工干预**：支持 `status` / `pause` / `cancel` / `mark-recovery` 等显式运维操作。
10. **全程审计**：记录操作人（`BATCH_RELEASE_OPERATOR` / `$USER`）、UTC 时间戳、发布 ID、状态变更历史与 `deployments.jsonl`。

---

## 5. 分阶段落地优先级与“暂不做”清单

### 5.1 三阶段演进

| 阶段 | 重点能力 | 当前状态 |
|---|---|---|
| **第一阶段：发布安全基础（Compose）** | 发布互斥锁、发布状态机持久化、Flyway 独立迁移 + 锁超时、在线 DDL Squawk 守护、分波次受控替换（含 `control-first` / `worker-first`）、Orchestrator/Worker Drain、生产晋级与受控回滚工作流 | 已随 PR #1613 落地脚本/工作流/文档；待真实 staging/prod 宿主机接入演练 |
| **第二阶段：渐进式发布** | Worker Pool Kafka Topic/Group 真隔离、任务版本绑定、可信上下文租户灰度路由、业务证据驱动自动校验、AI/业务 Feature Flag、前后端版本协同 | 已提供 Nginx 安全模板与策略规范；随业务需要按模块推进 |
| **第三阶段：平台化发布** | Kubernetes + Helm、Argo CD / Argo Rollouts、Prometheus 指标驱动自动推进与条件回滚 | 远期演进；第一/二阶段沉淀的 Drain、幂等、兼容迁移与状态机能力可直接复用 |

### 5.2 现阶段明确不做的事项

| 事项 | 结论 | 原因 |
|---|---|---|
| 全平台双套基础设施蓝绿 | **暂不引入** | 数据库与 Kafka 状态同步成本极高，且易引入双写脑裂 |
| Kafka 同组随机百分比灰度 | **禁止** | 强状态机与分区任务混跑会导致不可控错配与排查困难 |
| 复杂 Service Mesh | **暂不引入** | Compose / 轻量部署阶段引入运维复杂度远高于收益 |
| 生产任务全量影子执行（Traffic Shadowing） | **禁止** | 批处理包含文件写入、外部回调与对账副作用，影子执行会造成重复副作用 |
| 数据库自动逆向回滚（`flyway undo`） | **禁止** | 生产逆向 DDL 极易丢数据，坚持 Expand-and-Contract + 前向修复 |
| 为发布能力提前迁移 Kubernetes | **暂不引入** | 先把 Compose 阶段发布安全基础做扎实 |
| 自研独立发布平台/工作流微服务 | **暂不引入** | 现阶段由不可变 Manifest + `compose-release.sh` + `release_state.py` 承载即可 |
