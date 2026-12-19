# 系统总流程 — 一眼看懂 file-batch-system 怎么运转

> 面向第一次接触本项目的人，**端到端业务视角**说清楚：触发 → 调度 → worker 执行 → 落地。
> 与 [`runtime-module-communication.md`](./runtime-module-communication.md) 互补：那份偏"模块间协议"，本份偏"一条任务的生命周期"。

---

## 1. 一张图看完整链路

定时、人工、文件到达与外部事件均进入显式 Workflow 目标。Quartz 是定时机会计算器，不能从框架注册表推断业务日已履行；各触发来源的占比需用实际运行数据衡量。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR

  E(["日程 / Console<br/>到达事件"]):::entry
  subgraph TRG["Trigger"]
    direction TB
    T["接纳请求"]:::control
    TO[("请求 +<br/>Trigger Outbox")]:::store
    TR["Trigger Relay"]:::control
    T --> TO
    TO --> TR
  end
  K1{{"Kafka · launch"}}:::mq
  subgraph ORC["Orchestrator · 顶层运行与按需物化"]
    direction TB
    WR["WorkflowRun · 冻结图"]
    NR["WorkflowNodeRun"]
    C["START / END<br/>GATEWAY / WAIT"]
    J["JOB → 独立 JobInstance"]
    PT["Partition / Task"]
    TX[("运行状态 +<br/>Task Outbox")]:::store
    OR["Outbox Relay"]:::control
    WR --> NR
    NR --> C
    NR --> J
    J --> PT
    PT --> TX
    TX --> OR
  end
  K2{{"Kafka · task dispatch"}}:::mq
  W["五类 Worker"]:::worker
  B["业务数据 / 文件<br/>外部服务"]:::ext
  BD["BatchDay"]
  E --> TRG
  TRG --> K1
  K1 --> ORC
  ORC --> K2
  K2 --> W
  W -->|"HTTP CLAIM / REPORT"| ORC
  W --> B
  ORC -. "按义务与终态证据结算" .-> BD
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

### 一句话叙事

1. Trigger 固定目标 Workflow、原 fire/event 身份及日期，在事务中写请求与触发 Outbox；Relay 经 Kafka 交给 Orchestrator。
2. Orchestrator 准备 WorkflowRun、START 节点和冻结图。到达 JOB 节点时，子请求才创建该节点的 JobInstance，控制节点不预建空作业。
3. 作业执行按配额、窗口、依赖及分区计划创建任务，状态与 Outbox 同事务；消息按五类 Worker 路由。
4. Worker 收消息后 CLAIM，执行前核验 invocation/冻结配置，按任务类型执行并 REPORT。文件 Pipeline 的阶段与版本来自系统目录。
5. Orchestrator 聚合作业、节点与 Workflow 终态，独立生成结果、通知和审计证据；BatchDay 结合义务、覆盖、在途工作与结果结算。

业务数据库与平台状态库分开。Worker 可经明确的数据源和租户隔离访问业务库及文件元数据，不能直接推进 Workflow/Job/Task 核心状态；SDK 不获得平台库写权限。

### 业务完成的判断依据

以每日对账文件为例，值班人员按租户、业务日和原始请求定位同一笔运行，再根据业务问题选择证据。

| 业务问题 | 核对依据 | 异常时的下一步 |
|---|---|---|
| 请求是否已受理 | 原请求、触发 Outbox 和关联的根运行 | 响应丢失先按原身份查询。已受理但未启动时查积压和准入条件，避免换键重复提交。 |
| 本次产物能否使用 | 对需要版本管理的产物，核对本次实例关联的结果版本、质量判定和生效状态 | 部分失败可能保留上一版有效结果。先核对版本归属，再决定补跑失败部分或走审批。 |
| 文件是否交付 | 按渠道约定核对发送状态、外部请求号和本次投递的回执 | 异步待确认时先查对端。外部结果未知时避免直接重发整批。 |
| 当天能否结算 | 核对批次日应办项、覆盖范围、在途和失败记录 | 按业务日查缺项。渠道要求回执时，另行核对签收证据，不能仅凭批次日已结算认定对端收妥。 |

### 1.4 Trigger → Orchestrator 异步路径（ADR-010，固化无开关）

trigger → orchestrator 调度链走 outbox + Kafka 异步模式（2026-05-02 固化，原同步 HTTP 桥已删除）：

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
sequenceDiagram
  autonumber
  box rgba(99,102,241,0.08) 入口
    participant Caller as 日程 / Console
  end
  box rgba(2,132,199,0.08) 控制面
    participant T as Trigger
    participant Relay as Trigger Relay
    participant O as Orchestrator
  end
  box rgba(124,58,237,0.08) 持久化
    participant DB as 平台数据库
  end
  box rgba(217,119,6,0.08) 消息
    participant K as Kafka
  end
  Caller->>T: 来源身份 + Workflow 目标
  T->>DB: 同事务保存请求与 Outbox
  T-->>Caller: requestId / 接纳结果
  Relay->>DB: 认领待发布事件
  Relay->>K: LaunchEnvelope
  K-->>Relay: ACK
  Relay->>DB: 标记发布结果
  K->>O: 投递原请求
  O->>DB: 幂等准备 WorkflowRun
```

**收益与边界**：请求与 Outbox 同事务提交后，Trigger 或 relay 重启可继续处理持久化的待投递记录；Orchestrator 短暂不可达时，Trigger 不必同步等待其完成调度。投递与消费仍受数据库和消息保留、重试预算及消费者处理结果约束；重试耗尽可能进入 GIVE_UP，不可恢复消息可被拒绝并确认，必须通过告警和恢复流程处理，不能据此承诺任意故障下都不丢消息或业务副作用恰好一次。

**消息载荷**：`LaunchEnvelope` JSON `{ launchRequest, dedupKey, sourceFireTime, envelopeVersion }`，headers 携带 `X-Trace-Id` / `X-Tenant-Id` / `X-Envelope-Version`。

---

## 1.5 运营视角 — console-api 的五个支线

主图聚焦一条任务的生命周期。以下按操作拆开展示 Console API 的配置、查询、运行发起、补偿、实时监控和 AI 入口。

> 这些图只展示 Console 相关路径。定时任务仍由 Trigger 自动发起；人工、API 和事件入口按各自契约接纳请求。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  U["Console 前端"]:::entry --> C["Console API<br/>认证 / 租户 / 授权"]:::entry
  C --> CFG["配置"]:::control --> DB[("平台库")]:::store
  C --> Q["查询"]:::control --> DB
  C --> AI["AI 会话与只读工具"]:::control
  AI --> DB
  AI --> M["受控模型服务"]:::ext
  AI --> A[("独立附件存储")]:::store
  C --> RT["SSE 事件桥"]:::control
  RT <--> R[("Redis 消息与回放")]:::store
  RT -.->|"推送事件"| U
  C --> L["发起"]:::control --> T["Trigger"]:::control
  C --> OPS["审批 / 补偿 / 重放"]:::control --> O["Orchestrator"]:::control
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

各入口均经过 Console 的认证、租户与授权边界；SSE 回放受实际配置和缓冲窗口约束。

### 关键约束

- **写路径只走 primary**：CRUD 接口的 `@Transactional`（默认 readWrite）路由到 primary；查询接口类级 `@Transactional(readOnly = true)` 路由到 replica。`ReadReplicaRoutingDataSource` 在 replica 异常时 fail-open 退回 primary（per-instance quarantine，详见 `ReadReplicaProperties`）。
- **配置改动必须走 console**：直改 DB 不会触发 afterCommit 事件 → orchestrator Redis 缓存失效要等 5min TTL；运维场景请用 `POST /api/console/ops/cache/evict-*` 6 个端点手动 evict（详见 `ConsoleConfigCacheController`）。
- **SSE 客户端绑定到具体实例**：实例死亡 → SSE 断开 → 浏览器 reconnect 落到新实例 → 从 Redis 重放缓冲续推（见 `ConsoleRealtimeEventHub` + `ConsoleRealtimeReplayStore`）。
- **AI 走代理出网**：所有 prompt 经 `ConsoleAiPromptGuard` 过滤分类（PLATFORM / REJECTED_*），结果写 `console_ai_audit_log` 留痕。
- **补偿命令写入数据库 + outbox 派发**：`POST .../compensate` 经 console → orchestrator `/internal/compensations` → INSERT `compensation_command` + 同事务 `outbox_event(eventType=COMPENSATE)`，由 OutboxPollScheduler 异步发到 Kafka，对应 worker 反向执行（DELETE biz / 删 MinIO 对象 / 通知外部对端撤销）。

---

## 1.6 观测栈 — Metrics / Traces / Logs 三件套

主图省略了观测链路。下图区分指标抓取与日志、链路导出：Prometheus 抓取应用指标；配置启用 OTLP 后，应用向 Collector 导出日志与链路。当前默认关闭 OTLP 导出，实际启用范围和数据送达以目标环境配置及验证为准。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB

  A["控制服务 + 五类 Worker"]:::control
  OT["OpenTelemetry Collector"]
  T[("Tempo · Trace")]:::store
  L[("Loki · Log")]:::store
  J[("Jaeger")]:::ext
  P["Prometheus"]
  AM["Alertmanager"]
  N["通知渠道"]:::ext
  G(["Grafana"]):::entry
  A -->|"启用 OTLP 时：Trace / Log"| OT
  OT --> T
  OT --> L
  OT -. "可选兼容后端" .-> J
  P -->|"抓取指标"| A
  P --> AM
  AM --> N
  G -->|"查询"| T
  G -->|"查询"| L
  G -->|"查询"| P
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

### 一站排障路径（典型）

1. Grafana **Dashboards** 看 metric outlier（`outbox_publish_latency_seconds.p99` 飙高）
2. 在 metric 图点 **exemplar 钻石** → 跳到 Tempo 那条 trace
3. Tempo **trace view** 找最长 span（`OutboxPublisher.publish`）
4. Tempo span 右上 **"Logs for this span"** → Loki 自动按 traceId+service 过滤展开 ±5min
5. 同时看 Tempo 自带 **service graph + span metrics**（`metrics_generator`），定位下游依赖问题

详见 [`docs/runbook/observability-stack.md`](../runbook/observability-stack.md)。

---

## 1.7 Workflow DAG 编排 — Worker 之上的另一层

单作业与组合图共用同一层DAG；图的层级不是可配置的子Workflow树。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB

  D["WorkflowDefinition"]:::lib
  subgraph WF["Workflow 层"]
    direction LR
    R["WorkflowRun · 顶层运行"]
    N["WorkflowNodeRun"]
    C["控制节点 · 就地推进"]
    R --> N
    N --> C
  end
  subgraph JOB["Job 执行层"]
    direction LR
    J["独立 JobInstance"]
    P["JobPartition"]
    T["JobTask"]
    J --> P
    P --> T
  end
  PI["系统 Pipeline · 阶段观测"]:::ext
  W["Worker"]:::worker
  D -->|"冻结"| WF
  WF <-->|"JOB 到达 / 终态与输出"| JOB
  JOB -. "文件类型" .-> PI
  JOB -->|"CLAIM / EXECUTE / REPORT"| W
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

### 关键决策点

- 新图执行节点使用JOB；START/END/GATEWAY就地推进，WAIT持久化轮询。TASK虽在枚举中保留，新根没有旧Job父实例时明确拒绝；FILE_STEP及旧WORKFLOW作业已退役。
- 条件边和join只描述同一运行内控制关系；跨运行Job结果或整个Workflow成功是另外的持久化依赖，不能从DAG边隐式推导。
- 同一Job可被多个节点引用，节点各自有独立执行身份。当前不支持嵌套Workflow；START→END和WAIT跳过路径同样需要终态收敛。

## 1.8 死信旁路（DLQ）— Kafka 隔离 + DB 落盘 + console 重放

主图省略了 DLQ，因为是**异常旁路**，不在 happy-path 主链上。但生产环境必跑，独立画。

DLQ 有两条独立路径：Kafka 隔离不可恢复的消息，数据库记录业务任务的死信。两者不互相写入，也不能把 Kafka 消息死信视为数据库重放记录。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  W["Worker"]:::worker -->|"毒消息"| P["DLQ 发布器"]:::worker --> K{{"Kafka DLQ"}}:::mq
  W -->|"失败报告"| O["Orchestrator"]:::control
  O -->|"可重试"| R[("retry_schedule")]:::store
  R -->|"到期重试"| O
  O -->|"无法重试"| D[("dead_letter_task")]:::store
  C["Console 重放 / 审批"]:::entry --> O
  D -. "失败证据" .-> O
  O -->|"分区重排"| B[("派发 Outbox")]:::store
  B --> REL["Outbox Relay"]:::control --> DIS{{"Kafka 派发"}}:::mq --> W
  O -->|"核实未知结果"| T["Trigger<br/>创建新根请求"]:::control
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

图中分别表示普通分区重排和经核实的未知外部结果路径；不是每条死信都满足任一路径的准入条件。执行结果需继续查看新尝试或新根运行。

### `dead_letter_task.replay_status` 状态机

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
stateDiagram-v2
  direction TB
  [*] --> NEW: 创建死信
  NEW --> REPLAYING: 允许重放
  NEW --> GIVE_UP: 自动预算耗尽
  REPLAYING --> SUCCESS: 已受理
  REPLAYING --> FAILED: 重排失败
  REPLAYING --> GIVE_UP: 源失效
  FAILED --> REPLAYING: 符合条件再试
  FAILED --> GIVE_UP: 自动预算耗尽
  SUCCESS --> [*]
  GIVE_UP --> [*]
  class SUCCESS ok
  class FAILED,GIVE_UP fail
  class NEW,REPLAYING wait
  classDef ok fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef fail fill:#dc26261a,stroke:#dc2626,stroke-width:1.5px
  classDef wait fill:#d977061a,stroke:#d97706,stroke-width:1.5px
```

`FAILED` 可在满足条件时直接再次进入 `REPLAYING`；自动重放预算耗尽时 `NEW` 或 `FAILED` 也可能转为 `GIVE_UP`。`SUCCESS` 表示重放请求已受理，不能单独证明后续业务执行成功。

### 关键约束

- **两轨独立**：Kafka 隔离轨（`DeadLetterPublisher → batch.task.dead-letter`）与 DB 落盘轨（`dead_letter_task` 表）**互不依赖**。前者纯 Kafka 隔离避免阻塞，后者支持业务侧重放治理。
- **重放并发控制**：`markReplaying` 按租户、记录 ID 和当前状态比较并更新，避免并发重放。普通分区重排写入任务派发 Outbox；受控的未知外部结果处置创建带来源关联的新根运行请求。
- **GIVE_UP 不再自动重放**：源缺失、运行已关闭或自动重放预算耗尽等情况可进入该状态；不得直接修改数据库状态绕过受控恢复。
- **重放粒度**：当前死信重放支持 `JOB_PARTITION`，不支持的来源类型会被拒绝；外部结果未知时须先核实并按审批路径处理。具体边界见[补偿与清理手册](../runbook/compensation-cleanup.md#dlq-补偿提交边界)。

实现与契约参考：[Worker 死信发布](../../batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/infrastructure/DeadLetterPublisher.java)、[重试与死信治理](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultRetryGovernanceService.java)、[补偿命令](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultCompensationService.java)和[Console API 协议](../api/console-api-protocol.md)。相关回归入口见[死信审批重放 E2E](../../batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/DeadLetterApprovalReplayE2eIT.java) 与[重试执行边界集成测试](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/RetryExecutionClosureIntegrationTest.java)；这些测试入口不代表本次重跑结果。

---

## 1.9 弹性伸缩拓扑 — 应用副本与协调机制

Trigger 的 Quartz 集群锁协调日程触发，辅助调度使用 ShedLock；Orchestrator 依靠持久化状态控制与 Outbox 分片协作；Worker 依靠 Kafka consumer group 与分区租约扩展。副本上下限、HPA 或 KEDA 以各环境部署配置为准。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  subgraph CONTROL["控制服务"]
    T["Trigger 副本"]:::control --- Q["Quartz 数据库锁"]:::store
    O["Orchestrator 副本"]:::control --- SH["Outbox 分片 / 持久化 CAS"]:::store
    C["Console API 副本"]:::control
  end
  subgraph EXEC["执行服务"]
    W["IMPORT / EXPORT / PROCESS / DISPATCH / ATOMIC"]:::worker
    CG["Kafka consumer group + Partition lease"]:::mq
    W --- CG
  end
  P["Prometheus 指标"]:::ext --> H["HPA · 资源 / 自定义指标"]:::control
  K["Kafka lag"]:::mq --> KE["KEDA · 事件指标"]:::control
  H -. "按部署配置选择" .-> W
  KE -. "按部署配置选择" .-> W
  H -. "按服务配置" .-> CONTROL

  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

### 关键约束（按"为什么这样扩"分类）

| 模块 | 扩缩特点 | 为什么 |
|---|---|---|
| **console-api** | 可部署多个副本；SSE 连接绑定实例，断线后可在回放窗口内恢复 | Helm 提供可选 CPU HPA；Redis 回放有限，游标过期时需重新获取状态 |
| **trigger** | 横向扩靠 Quartz cluster lock 内部协调；辅助调度走 ShedLock JDBC | 同 cron 触发的多实例靠 `QRTZ_LOCKS` 排他抢占，应用层不感知 |
| **orchestrator** | Helm 使用 StatefulSet；Outbox 支持静态或动态分片 | 自动扩缩要求 dynamic 分片，并按环境配置 HPA 或 KEDA；调度锁和 CAS 共同维护各自边界 |
| **worker-***  | 横向扩靠 Kafka consumer group rebalance + lease | 单个 consumer group 在单个 topic 上的并行消费受分区数约束；KEDA 按部署配置启用 |

### 扩缩时共同核对的容量与依赖

1. **PG `max_connections`**：结合所有模块连接池、管理连接和预留容量定容；PgBouncer 的配置和事务模式需单独验证。
2. **Kafka partition 数**：约束同一 consumer group 对同一 topic 的并行消费；不同 topic、group 和进程内执行并发需分别核算。
3. **Redis 与锁后端**：按环境核对限流、配额、SSE 回放及 ShedLock 的实际配置；Redis 不可用时的影响取决于各能力的降级策略，不能将全部协调等同于单一 Redis 锁。

### 详细文档

- 扩缩机制 + HPA 配置示例 → [`../runbook/autoscaling-strategy.md`](../runbook/autoscaling-strategy.md)
- HA 兼容性矩阵 + 缩容 4 个隐藏雷 + 部署前 checklist → [`../runbook/ha-elastic-scaling.md`](../runbook/ha-elastic-scaling.md)
- 容量规划、负载证据和准入边界 → [production-capacity-governance.md](../runbook/production-capacity-governance.md)

---

## 2. 四类文件 Worker 的 Stage 流程

IMPORT、EXPORT、PROCESS、DISPATCH 四类文件 Worker 按固定阶段契约执行；ATOMIC 使用独立任务执行器，不进入文件 Pipeline 阶段循环。阶段与版本由 `SystemPipelineCatalog` 和对应 Worker 实现固定；Job 保存类型化执行参数。DISPATCH 的 ACK、重试和补偿按结果分支推进，不代表每次执行都经过全部阶段。

### 2.1 IMPORT — 6 stage

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  A["RECEIVE"]:::worker --> B["PREPROCESS"]:::worker --> C["PARSE"]:::worker --> D["VALIDATE"]:::worker --> E["LOAD"]:::worker --> F["FEEDBACK"]:::worker

  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
```

| Stage | 关键动作 | 输入 | 输出 |
|---|---|---|---|
| RECEIVE | 创建 `file_record`（`file_status=RECEIVED`），把 `rawPayload` 入库 | `task_payload.payload`(JSON 字符串) | `attributes.fileId` |
| PREPROCESS | 解码/解压/normalize 原始字节；从 `template_code` 加载 `template_config` 入 `attributes` | rawBytes | `normalizedPayload` + templateConfig |
| PARSE | 按 `file_format_type` 选 parser，把字节流变成 NDJSON 文件 | normalizedPayload | `parsedRecordsPath`（temp 文件）|
| VALIDATE | 按 `field_mappings.required=true` 派生必填校验 + 显式 `validation_rule_set` | NDJSON | `validatedRecordsPath` + 跳过/失败计数 |
| LOAD | 用 `jdbc_mapped_import` 配置批量 upsert 到 `biz.{table}` | NDJSON | `loadedCount`，`biz.*` 真实写入 |
| FEEDBACK | 把 parsed/validated/loaded count 写回 `file_record.metadata_json` | counts | `file_status=LOADED` |

### 2.2 EXPORT — 5 stage

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  A["PREPARE"]:::worker --> B["GENERATE"]:::worker --> C["STORE"]:::worker --> D["REGISTER"]:::worker --> E["COMPLETE"]:::worker

  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
```

| Stage | 关键动作 | 输入 | 输出 |
|---|---|---|---|
| PREPARE | 加载 `template_config`；`resolveFileName` 拼出 outbound 路径 | templateCode | `attributes.{fileName, objectName, exportSnapshot}` |
| GENERATE | 用 `query_param_schema.sqlTemplateExport`（或 jdbcMappedExport）跑 SQL，分页 keyset cursor | template_config + tenantId/batchNo | rows in temp file |
| STORE | gzip 序列化 + MinIO PUT | rows | `storage_path` |
| REGISTER | 计算 checksum，INSERT `file_record`（撞 `(tenant_id, checksum, storage_path)` 唯一键 → 报错）| storage_path + checksum | `file_record.id` |
| COMPLETE | 标 `file_status=GENERATED`，写 metadata（recordCount） | file_id | 终态 |

### 2.3 DISPATCH — 6 stage（含异常路径）

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  P["PREPARE"]:::worker --> D["DISPATCH"]:::worker -->|"已发送"| A["ACK"]:::worker -->|"确认完成"| C["COMPLETE"]:::worker
  D -->|"明确可重试"| R["RETRY"]:::worker
  A -->|"请求重试"| R
  R -->|"重试成功"| A
  R -->|"失败 / 不满足重试条件"| CP["COMPENSATE · 终止本轮"]:::worker
  D -. "外部结果未知" .-> U["先核对外部结果 · 禁止盲目重投"]:::ext
  R -. "外部结果未知" .-> U

  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

| Stage | 关键动作 | 触发条件 |
|---|---|---|
| PREPARE | 校验 `file_record` 存在 + 加载 `channel_config` | 每轮第 1 步 |
| DISPATCH | 调对应 channel adapter 投递（LOCAL=cp / SFTP=scp / OSS=PUT / API=POST 等） | PREPARE 后 |
| ACK | 按渠道策略处理确认。异步待确认时保留 `SENT` 和 `PENDING`，允许阶段成功 | DISPATCH 成功后 |
| COMPLETE | 记录本轮完成审计。异步回执仍待确认时，任务可完成，文件不会在此步标记为 `DISPATCHED` | ACK 阶段成功后 |
| **RETRY** | 明确允许时重新投递；成功转 ACK，失败按结果结束或转 COMPENSATE | DISPATCH 或 ACK 请求重试；未知外部结果先核对 |
| **COMPENSATE** | 标记投递补偿结果、文件失败并记录审计；不承诺撤销外部副作用 | 重试失败或不满足重试条件时的分支；本轮终点 |

上图展示即时确认路径。异步渠道的后续确认独立于任务完成。启用[回执轮询](worker-plugins.md)且查询条件满足时，确认后才将对应投递更新为 `ACKED` 并将文件更新为 `DISPATCHED`。未配置轮询地址、关闭轮询或超出查询时效时，需要另行核对。

> 以下示例展示 task 层重试产生的三次尝试（`retry_max_count=2`），不表示 COMPENSATE 在同一 Pipeline 内自动跳回 PREPARE：
> ```
> R1: PREPARE✓ → DISPATCH✗ → RETRY✗ → COMPENSATE✓
> R2: PREPARE✓ → DISPATCH✗ → RETRY✗ → COMPENSATE✓
> R3: PREPARE✓ → DISPATCH✗ → RETRY✗ → COMPENSATE✓ → DL
> ```

### 2.4 PROCESS — 5 stage（WAP+bookends）

PROCESS 解决"系统内部加工"（聚合 / 清洗 / 状态推进），**Write-Audit-Publish** 模式：先把计算结果写到 staging 隔离区，校验通过后再原子发布到 target，避免异常数据落到生产表。`COMPUTE` 由插件分派（`sqlTransformCompute` 配置驱动 / `ProcessComputePlugin` 业务自定义）。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  A["PREPARE"]:::worker --> B["COMPUTE"]:::worker --> C["VALIDATE"]:::worker --> D["COMMIT"]:::worker --> E["FEEDBACK"]:::worker
  B -. "JSONB 模式" .-> S[("业务 staging")]:::store
  D --> T[("业务 target")]:::store
  C -->|"失败"| F["失败报告 / 保留核查证据"]:::fail

  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef fail fill:#dc26261a,stroke:#dc2626,stroke-width:1.5px
```

| Stage | 关键动作 | 输入 | 输出 |
|---|---|---|---|
| PREPARE | 校验 sqlTransformCompute spec / target 表存在性 / schema allowlist；使用传入或生成的 `batchKey` | `step_params.sqlTransformCompute` + `payload.bizDate` | `attributes.batchKey` |
| COMPUTE | 默认 JSONB 模式按租户、批次、目标表和当前 generation 清理残留，再用 `processBusinessDataSource` 跑 `sourceSql`，逐行写入 `batch.process_staging`；`stagingMode=DIRECT` 只登记快路径元信息。或走自定义 `ProcessComputePlugin.compute()` | sourceSql + 命名参数（`:tenantId / :bizDate / :highWaterMarkIn`） | staging 行数 / DIRECT 模式标记 |
| VALIDATE | JSONB 模式按 `validations[].checkSql` 跑用户校验（典型：`SELECT bool_and(...) AS pass, ... AS message`）；`DIRECT` 模式不支持 staging validations | staging 行 + checkSql | pass/fail（fail → 跳过 COMMIT） |
| COMMIT | JSONB 模式按租户、批次、目标表和当前 generation 发布 staging，并在同一业务事务清理该范围；`DIRECT` 模式从 sourceSql 直接发布；按 `writeMode` 走 INSERT / UPSERT / INSERT_IGNORE | staging 或 sourceSql | target 表写入 + `attributes.publishedCount` |
| FEEDBACK | JSONB 模式再次清理当前 generation 的对应暂存行；`DIRECT` 模式跳过 staging 清理；从插件 / 配置写 `highWaterMarkOut` 到 attributes（orchestrator 在 success 路径下回写 `job_instance`） | publishedCount + watermark column | `high_water_mark_out` |

> **失败语义差异（与 IMPORT/EXPORT/DISPATCH 对比）**：
> - VALIDATE 失败：当前 generation 的 staging 保留供排查，target 不变。
> - JSONB 模式 COMMIT 失败：发布与清理处于同一业务事务；回滚后 staging 保留，具体外部副作用仍以插件实现为准。
> - DISPATCH 有独立的 RETRY / COMPENSATE 阶段；PROCESS 由 task 层 `retry_policy` 重跑。重试使用新的 staging generation，旧代是否回收受 §7.9.7 的开关与围栏约束。

> 详细 SQL 模板与运行回路见 [`../design/batch-classification-and-gaps.md`](../design/batch-classification-and-gaps.md) §4.5；ExecutionMode.INCREMENTAL 水位回路见 §7.8。

### 2.5 ATOMIC — 独立任务执行

ATOMIC 使用独立 Worker 和 `BatchTaskExecutor` SPI，不经过文件 Pipeline。下图是典型执行路径；实际执行器是否注册，以及目标、凭据和安全策略，以配置和部署为准。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":42},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  O["Orchestrator · Task Outbox"]:::control --> K["Kafka · 任务派发"]:::mq
  K --> C["Worker · CLAIM 认领"]:::worker
  C --> P["检查租约与取消条件<br/>重放请求按需校验能力"]:::control
  P --> S["按 taskType 选择执行器"]:::worker
  S --> M["不能安全重放时<br/>确认执行开始标记"]:::wait
  M --> E["执行器调用"]:::worker
  E --> T["租约有效时报告结果<br/>REPORT · Orchestrator"]:::control

  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef wait fill:#d977061a,stroke:#d97706,stroke-width:1.5px
```

图中为各步骤条件满足的主线，并非每个任务都能执行到最后：

- 未成功认领或无法确认当前租约时不进入业务执行。执行前收到取消请求，或重放请求缺少能力守卫、与冻结能力合同不符时，也不调用执行器。
- `DefaultStepExecutionAdapter` 按类型查找已注册执行器，找不到时返回 `NO_EXECUTOR`。对不能安全重放的执行器，在调用前确认执行开始标记；标记无法确认时返回 `EXTERNAL_OUTCOME_UNKNOWN`，本次不调用执行器。成功、失败和取消结果在租约仍有效时按报告流程处理。
- 运行中租约丢失后，旧执行者停止回报；执行已发生但外部结果不确定时，需要核对下游事实，不能盲目重投。详见[回报丢失与租约恢复](../runbook/troubleshooting-decision-tree.md#执行后回报丢失与租约恢复)。

执行器包含 SQL、存储过程、HTTP、Shell 等；Spark Submit 为按配置启用的可选执行器。启用范围、目标白名单和生产隔离要求见 [Atomic Worker 生产隔离基线](../runbook/atomic-worker-production-isolation.md)。

---

## 3. 配置如何驱动执行

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  WD["Workflow 定义"]:::control --> WR["WorkflowRun · 冻结图"]:::control
  JD["Job 定义"]:::control --> CFG["有效执行配置"]:::control
  TC["模板 / 通道 / Secret 版本"]:::store --> CFG
  WR -->|"JOB 节点快照"| CFG
  CAT["SystemPipelineCatalog · 固定阶段"]:::control -->|"四类文件 Job"| W["对应文件 Worker"]:::worker
  CFG --> W
  CFG --> A["ATOMIC Worker · 独立执行"]:::worker

  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
```

### 3.1 关键映射

| 配置 | 生效边界 |
|---|---|
| Workflow 日程、时区、日历和图 | 顶层接纳与冻结；重复 fire 由持久身份区分，不能用当前时间重新计算旧运行日期 |
| Job 类型与执行参数 | JOB 节点的有效配置与执行策略；不再配置第二份顶层日程 |
| 模板、通道与密钥版本 | 在支持的实例/Replay路径捕获和校验；恢复复用冻结版本，撤销与安全准入仍可拒绝执行 |
| SystemPipelineCatalog | IMPORT/EXPORT/PROCESS/DISPATCH固定阶段；束类型映射到对应文件类型，GENERAL/ATOMIC不创建文件Pipeline |
| Worker 注册与能力 | 路由和副作用准入；未知Replay能力不能推断为可安全重放 |

### 3.2 三个表的最小 seed 例子

配置使用Console正式API或当前配置包，完整示例见[配置包设计](../design/tenant-config-package-excel-9plus2-design.md)及根test-data。新格式不需要租户pipeline_definition/pipeline_step_definition。

最小单作业链需要Workflow定义/图、被JOB节点引用的Job定义，以及该类型实际需要的模板/通道。不要直接更新数据库来绕过版本、租户、审批或配置修订守卫；配置变更仅作用于后续接纳/物化的有效版本。

## 4. 跟着任务走一遍（三类全程）

下列示例聚焦JOB节点内部；完整入口均先接纳对应Workflow，再按节点创建JobInstance。示例耗时、ID和记录数是历史场景数据，不代表当前容量或验收结果。

本节的三个样例分别是 EXPORT、IMPORT 和 DISPATCH；PROCESS 的五阶段见第 2.4 节、staging 与水位回路见第 7.9.2 节；ATOMIC 的独立任务执行见第 2.5 节。

下面三个例子都来自 2026-04-25 真实跑通的 instance，`pipeline_step_run` 的耗时是真实数据。
当前顶层 Trigger 契约以受管单作业 Workflow 的 `workflowDefinitionId` 为目标；示例中的 JobCode 只标识执行内容，不作为根触发字段。

### 4.1 EXPORT 全程 — `TC_EXPORT_RISK_ALERT`

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
sequenceDiagram
  autonumber
  box rgba(99,102,241,0.08) 入口
    participant C as 调用方
  end
  box rgba(2,132,199,0.08) 控制面
    participant T as Trigger
    participant O as Orchestrator
  end
  box rgba(217,119,6,0.08) 消息
    participant K as Kafka
  end
  box rgba(5,150,105,0.08) 执行面
    participant W as Export Worker
    participant B as 业务资源 / 文件存储
  end
  C->>T: Workflow 目标与来源身份
  T->>T: 保存请求 + Trigger Outbox
  T->>K: Relay 发布 launch
  K->>O: 消费请求
  O->>O: WorkflowRun → JOB → JobInstance / Partition
  O->>O: 状态与 Task Outbox 同事务
  O->>K: Relay 发布任务
  K->>W: 投递任务
  W->>O: HTTP CLAIM
  O-->>W: invocation / 租约 / 有效配置
  W->>B: 读取业务数据，生成并存储文件
  B-->>W: 业务结果
  W->>W: 登记文件元数据
  W->>O: HTTP REPORT
  O->>O: 聚合 Job / Node / Workflow 状态
```

`pipeline_step_run` 记录：

```
EXPORT_PREPARE   SUCCESS  7ms
EXPORT_GENERATE  SUCCESS  27ms
EXPORT_STORE     SUCCESS  63ms
EXPORT_REGISTER  SUCCESS  14ms
EXPORT_COMPLETE  SUCCESS  11ms
```

### 4.2 IMPORT 全程 — `TC_IMPORT_RISK_SCORE`

注意 IMPORT 的输入不是 `biz` 表，而是 launch 时带在 `params.content` 里的 JSON 字符串（或 SFTP/上传到达的文件，由 ReceiveStep 转成 rawPayload）。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
sequenceDiagram
  autonumber
  box rgba(99,102,241,0.08) 入口
    participant C as 调用方
  end
  box rgba(2,132,199,0.08) 控制面
    participant T as Trigger
    participant O as Orchestrator
  end
  box rgba(217,119,6,0.08) 消息
    participant K as Kafka
  end
  box rgba(5,150,105,0.08) 执行面
    participant W as Import Worker
    participant B as 业务资源 / 文件存储
  end
  C->>T: Workflow 目标与来源身份
  T->>T: 保存请求 + Trigger Outbox
  T->>K: Relay 发布 launch
  K->>O: 消费请求
  O->>O: WorkflowRun → JOB → JobInstance / Partition
  O->>O: 状态与 Task Outbox 同事务
  O->>K: Relay 发布任务
  K->>W: 投递任务
  W->>O: HTTP CLAIM
  O-->>W: invocation / 租约 / 有效配置
  W->>B: 读取输入文件，解析校验并写入业务库
  B-->>W: 业务结果
  W->>W: 登记导入结果
  W->>O: HTTP REPORT
  O->>O: 聚合 Job / Node / Workflow 状态
```

`pipeline_step_run` 记录：

```
IMPORT_RECEIVE     SUCCESS  60ms
IMPORT_PREPROCESS  SUCCESS  17ms
IMPORT_PARSE       SUCCESS  49ms
IMPORT_VALIDATE    SUCCESS  12ms
IMPORT_LOAD        SUCCESS  245ms   ← 5 行 upsert + 索引
IMPORT_FEEDBACK    SUCCESS  22ms
```

落地证据：`SELECT count(*) FROM biz.risk_score WHERE tenant_id='tc'` 真实新增 5 行（重复跑会 upsert，不会重复入库）。

### 4.3 DISPATCH 全程（happy path）— `TC_DISPATCH_REVIEW`

DISPATCH 的输入是已存在的 `file_record`（通常是上游 EXPORT 的产出），把它派发到一个外部通道。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
sequenceDiagram
  autonumber
  box rgba(99,102,241,0.08) 入口
    participant C as 调用方
  end
  box rgba(2,132,199,0.08) 控制面
    participant T as Trigger
    participant O as Orchestrator
  end
  box rgba(217,119,6,0.08) 消息
    participant K as Kafka
  end
  box rgba(5,150,105,0.08) 执行面
    participant W as Dispatch Worker
    participant B as 业务资源 / 文件存储
  end
  C->>T: Workflow 目标与来源身份
  T->>T: 保存请求 + Trigger Outbox
  T->>K: Relay 发布 launch
  K->>O: 消费请求
  O->>O: WorkflowRun → JOB → JobInstance / Partition
  O->>O: 状态与 Task Outbox 同事务
  O->>K: Relay 发布任务
  K->>W: 投递任务
  W->>O: HTTP CLAIM
  O-->>W: invocation / 租约 / 有效配置
  W->>B: 读取文件与通道配置，投递并核对回执
  B-->>W: 业务结果
  W->>W: 登记投递结果
  W->>O: HTTP REPORT
  O->>O: 聚合 Job / Node / Workflow 状态
```

`pipeline_step_run` 记录：

```
DISPATCH_PREPARE   SUCCESS  30ms
DISPATCH_DISPATCH  SUCCESS  54ms
DISPATCH_ACK       SUCCESS  10ms
DISPATCH_COMPLETE  SUCCESS  8ms
```

> 异常路径（DISPATCH_RETRY + DISPATCH_COMPENSATE 怎么跑通）参考 [`../runbook/worker-stage-coverage.md` §3.4](../verifications/worker-stage-coverage-2026-04-25.md)，那里有用坏 channel 触发 3 轮 retry 的真实 `pipeline_step_run` 12 行记录。

### 4.4 三个例子的对比

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  subgraph DISPATCH["DISPATCH · 投递文件"]
    direction TB
    DS[("对象存储")]:::store --> DW["Dispatch Worker"]:::worker
    DW --> DC["外部通道"]:::ext
    DW --> DF[("投递元数据")]:::store
  end
  subgraph IMPORT["IMPORT · 消费文件"]
    direction TB
    IS[("输入文件")]:::store --> IW["Import Worker"]:::worker
    IW --> IB[("业务数据")]:::store
    IW --> IF[("文件元数据")]:::store
  end
  subgraph EXPORT["EXPORT · 生成文件"]
    direction TB
    EB[("业务数据")]:::store --> EW["Export Worker"]:::worker
    EW --> ES[("对象存储")]:::store
    EW --> EF[("文件元数据")]:::store
  end
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

| 类型 | 数据流向 | 输入 | 输出 |
|---|---|---|---|
| EXPORT | biz 表 → 文件 | 无（按 SQL 拉数据） | `file_record (GENERATED)` + MinIO 对象 |
| IMPORT | 文件 → biz 表 | `params.content` 或上传文件 | `file_record (LOADED)` + biz 表新增/更新 |
| DISPATCH | file_record → 外部通道 | `params.fileId` + `channelCode` | `file_record (DISPATCHED)` + `file_dispatch_record (ACKED)` + 外部 target 落盘 |

---

## 5. 状态机视角

每个 partition 的状态迁移如下（2026-11-14 按源码核对）：

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
stateDiagram-v2
  direction TB
  [*] --> CREATED: DAG 节点建分区
  [*] --> READY: 普通计划可派发
  [*] --> WAITING: 容量或窗口不足
  CREATED --> READY: 节点派发
  WAITING --> READY: 等待队列释放
  READY --> RUNNING: Worker CLAIM
  RUNNING --> WAITING: 租约过期回收
  RUNNING --> SUCCESS: 执行成功
  RUNNING --> RETRYING: 可重试失败
  RUNNING --> FAILED: 不可重试或取消回报
  RETRYING --> READY: 到期重排
  CREATED --> CANCELLED: 人工取消
  WAITING --> CANCELLED: 人工取消
  READY --> CANCELLED: 人工取消
  RUNNING --> TERMINATED: 实例终止收口
  FAILED --> READY: 人工重试或文件重派
  class SUCCESS ok
  class FAILED,TERMINATED fail
  class WAITING,RETRYING wait
  class CANCELLED muted
  classDef ok fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef fail fill:#dc26261a,stroke:#dc2626,stroke-width:1.5px
  classDef wait fill:#d977061a,stroke:#d97706,stroke-width:1.5px
  classDef muted fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

- **初始状态**：普通计划可派发时直接以 `READY` 落库，容量或窗口不足时为 `WAITING`；DAG 节点物化的分区以 `CREATED` 创建，节点派发时推进为 `READY`（`DefaultPartitionDispatchService`、`DefaultWorkflowNodeDispatchService`）。
- **租约回收**：`READY` 或 `RUNNING` 的租约过期后由 `reclaimExpiredPartitions` 退回 `WAITING`，再经等待队列释放重新派发。
- **取消**：人工取消只作用于 `CREATED`、`WAITING`、`READY` 分区；Worker 按取消条件回报时任务为 `CANCELLED`，分区记为 `FAILED`。
- **实例终态收口**：实例进入终态后，`JobInstanceTerminalChildStateReconciler` 把残留的非终态分区统一收口为与实例终态对应的分区状态，图中只画出终止路径。
- **重开**：`FAILED` 等终态分区经人工重试或文件重派由 `resetForDispatch` 重置为 `READY`，并回退实例计数。

job_instance 由分区结果汇总，完整迁移见[状态机汇总 §3.1](../design/status-state-machines.md#31-jobinstance-状态机)。`PARTIAL_FAILED` 表示作业实例的多个分区结果混合，不能等同于整 Workflow 成功。

---

## 6. 为什么这样设计 — 几个关键不变量

1. **DB → Outbox → Kafka → CLAIM → EXECUTE → REPORT**：所有任务派发必走这条主链，不允许 worker 直连 DB 改 `job_instance`。Orchestrator 是唯一状态主机。
2. **outbox_event 必须与状态写入同一事务**：原子保存状态与待投递事件；Kafka 发布可延迟或重复，由 relay 重试与消费幂等收敛，不承诺跨系统同时可见。
3. **Worker 必须 CLAIM 才能执行**：partition 通过 `lease_expire_at` 实现 worker 抢占；worker 进程崩溃后租约到期，partition 自动可被其他 worker 接管。
4. **模板与渠道有独立配置来源**：新运行按快照引用有效配置；修改当前定义不应悄悄改写排队/重试中的旧运行。密钥撤销等实时安全策略按各自执行边界生效。
5. **系统 Pipeline 固定阶段与顺序**：当前由 `SystemPipelineCatalog` 按 Job 类型选择阶段，不接受租户定义阶段子集或改序；阶段业务参数进入 Job 冻结快照，不能覆盖控制流。历史阶段实现缺失问题见 [worker-stage-coverage-2026-04-25.md](../verifications/worker-stage-coverage-2026-04-25.md)。

---

## 7. Outbox 机制详解（DB → Kafka 的桥）

§6 第 1、2 条不变量都涉及 `outbox_event`。这一节讲清楚它怎么落地。

### 7.1 解决什么问题

orchestrator 派发任务时要做两件事：
1. 把 `job_instance` / `partition` 写进 PostgreSQL
2. 把"task dispatch"事件发到 Kafka 让 worker 消费

PostgreSQL + Kafka 没原生分布式事务。**先发 Kafka 后写 DB**：DB 失败 → worker 收到指向残留任务的事件；**先写 DB 后发 Kafka**：Kafka 失败 → 任务永远不会被 worker 看到。

**Outbox Pattern 的解法**：把"我要发的消息"也写到一张表 `outbox_event`，**和业务数据写在同一个 PG 事务里**；Kafka 投递解耦到独立 poller。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
sequenceDiagram
  participant A as 业务服务
  participant DB as 平台数据库
  participant R as Outbox Relay
  participant K as Kafka
  A->>DB: BEGIN
  A->>DB: 更新状态 + 插入 NEW 事件
  A->>DB: COMMIT
  R->>DB: 读取到期事件并 CAS 认领
  DB-->>R: PUBLISHING 事件
  R->>K: 发送稳定 eventKey
  alt 收到 Kafka ACK
    K-->>R: ACK
    R->>DB: 标记 PUBLISHED
  else 发送失败
    R->>DB: 标记 FAILED + 退避时间
  end
```

同一事务成功提交时，状态与对应 Outbox 记录共同持久化；Kafka 短时不可用时 relay 可在配置的重试与保留边界内恢复投递。重试耗尽、消息过期、消费者拒绝及下游副作用仍需告警、人工处置或明确的恢复合同，不能概括为所有故障都仅造成延迟。

### 7.2 publish_status 状态机

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
stateDiagram-v2
  [*] --> NEW
  NEW --> PUBLISHING: CAS 认领
  FAILED --> PUBLISHING: 到期重试
  PUBLISHING --> PUBLISHED: Kafka ACK
  PUBLISHING --> FAILED: 失败 / 陈旧回收
  FAILED --> GIVE_UP: 尝试耗尽
  PUBLISHED --> [*]
  GIVE_UP --> [*]
```

`PUBLISHING` 是中间态，表示"某 poll 节点已 claim 但还未 ack"。**stale PUBLISHING 重置**是关键容错：JVM 在 publish 中途崩溃时，事件会卡在 PUBLISHING 永远没人捡；poller 每轮开头扫一遍超过 `publishingTimeoutSeconds`（默认 60s）的 PUBLISHING 全部拨回 FAILED 让下轮接管。

### 7.3 自适应轮询间隔

不是固定 `@Scheduled(fixedDelay = 5s)`，而是**动态调速**：

```
本轮处理了事件（积压）→ 下轮立即 (minPollIntervalMillis,  默认 200ms)
本轮空跑（无事件）   → 间隔 ×= backoffMultiplier
                      退避到上限 pollIntervalMillis     (默认 5s)
```

业务繁忙时接近实时（200ms 一轮），系统空闲时降到 5s，**减少 DB 空查询压力**。实现上用 `ScheduledExecutorService` 自调度（不用 Spring `@Scheduled`），每轮自己决定下次间隔。

### 7.4 分布式互斥与分片（ShedLock + Sharding）

orchestrator 集群多实例时，不能让两个实例同时 poll 同一批 outbox_event（会重复发 Kafka）。用 ShedLock 加 Redis 分布式锁：

| 模式 | 锁 key | 行为 |
|---|---|---|
| 单实例 / `shardTotal=1` | `outbox_poll` | 集群中只有一个实例真正在 poll，其他抢不到锁直接跳过 |
| 多分片 / `shardTotal>1` | `outbox_poll_shard_0` / `_shard_1` / ... | 允许 N 个实例**并行**处理不同分片，吞吐放大 N 倍 |

锁参数：`lockAtMostFor=1min`（保险上限，避免 JVM 崩了一直握锁）；`lockAtLeastFor=3s`（最少持锁时间，避免高频抢锁雪崩）。

### 7.5 熔断与优雅下线

- **熔断（OutboxPublishCircuitBreaker）**：连续失败超阈值时整轮跳过 advance，避免 Kafka 雪崩时把 outbox 打成大面积 FAILED。三态：关闭 / 打开 / 半开。
- **优雅下线**：`gracefulShutdown.isDraining()=true` 时跳过本轮 + 跳过抢锁（防 Lettuce 已 STOPPED 还去 Redis 抢锁抛 `IllegalStateException`，详见 docs/agent-baseline.md 2026-04-24）。

### 7.6 关键参数（`OutboxProperties`）

| 参数 | 默认 | 作用 |
|---|---|---|
| `min-poll-interval-millis` | 200 | 有事件时下轮间隔下限 |
| `poll-interval-millis` | 5000 | 无事件时退避间隔上限 |
| `backoff-multiplier` | 2.0 | 空闲时间隔放大系数 |
| `publishing-timeout-seconds` | 60 | PUBLISHING 超过此值判 stale 重置回 FAILED |
| `shard-total` / `shard-index` | 1 / 0 | 多实例分片配置 |
| `batch-size` | 100 | 每轮 SELECT 多少行 |

### 7.7 在 §1 总览图里它的位置

```
LS ==> PDB                         ← 业务事务写 outbox_event (NEW)
                                     (同事务保证一致性)
OUT -. poll outbox_event .-> PDB   ← poller 自己读 (虚线 = 主动 poll)
OUT ==> K (publish task)           ← 把 publishable 的发到 Kafka
```

Outbox 是**业务事务和 Kafka 投递之间的桥**——双方完全解耦，业务永远不会因为 Kafka 暂挂阻塞，Kafka 恢复后 poller 自动追回。

---

## 7.8 ExecutionMode.INCREMENTAL — 增量水位回路

> 设计依据：[`../design/batch-classification-and-gaps.md`](../design/batch-classification-and-gaps.md) §4.1。
> 落地：commit `7584359f`（P0-1 模型层 + V73 migration）+ `0d64f69c`（P0-1.5 运行时双向打通）。

### 7.8.1 用途

`ExecutionMode = INCREMENTAL` 时，框架托管"上次成功跑到哪 → 这次从哪继续"的水位状态机。worker 业务侧只需读 IN 拼增量 SQL、完成时写 OUT，**框架负责持久化 + 跨实例传递**。

`FULL`/`CDC` 模式不走这套回路（FULL 每次全量；CDC 是占位枚举值，worker 暂不实现）。

### 7.8.2 一张图看完整回路

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  PREV[("上次成功 Job<br/>highWaterMarkOut")]:::store -->|"INCREMENTAL"| IN["本次 highWaterMarkIn"]:::control
  IN --> O["Orchestrator<br/>有效任务配置"]:::control
  O -->|"Task Outbox → Relay → Kafka"| W["Worker 执行上下文<br/>业务插件读取 IN / 生成 OUT"]:::worker
  W -->|"成功 REPORT + 非空 OUT"| O2["Orchestrator<br/>受控持久化"]:::control
  O2 --> NEXT[("Job highWaterMarkOut")]:::store
  NEXT -. "下次增量运行" .-> IN
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

### 7.8.3 关键不变量

| 不变量 | 含义 |
|---|---|
| 仅成功路径推水位 | `applyTaskOutcome` 在 success 分支才调 `updateHighWaterMarkOut`;失败/重试/取消保留旧 OUT |
| OUT 为 null 不推 | worker 没写 OUT(业务暂不接 INCREMENTAL)就别覆盖旧值;允许"灰度切到 INCREMENTAL 再不推水位"过渡 |
| 启动水位跳过空 OUT | `selectLatestEffectiveHighWaterMarkOut` 取同一租户+作业定义最近一次**完整成功且 OUT 非空**的实例,而不是最近一行。空输入批次成功不产生 OUT,若按完成时间只取一行会把上一轮有效水位遮成 NULL,下一轮按空水位从头扫 |
| 归档不丢水位 | 成功实例默认 30 天后移入 `archive.job_instance_archive` 并从热表删除;查询在热冷两支各取**数值最大的有效 OUT** 再合并。较晚完成的较低 OUT 不能把后续 IN 拉回。V388 部分索引服务有效成功行的范围裁剪 |
| 重放与补跑不推进 | `replay_session_id` 非空的历史重放和 `rerun_flag=true` 补跑按各自冻结范围执行,其 OUT 与正式数据流的连续边界不可比,不参与启动水位取值 |
| OUT 持久化无版本检查 | 水位是单调推进的最终一致字段,并发并不会破坏正确性,SQL 不带 `version = #{expectedVersion}` |
| IN/OUT 跨子作业不传递 | DAG 的 JOB 节点子作业有自己的 jobDefinition,各自有自己的水位序列;终态直接关联所属 NodeRun；不再经父虚拟任务传递水位 |
| 字段位 v1 schema 可选 | `TaskDispatchMessage.highWaterMarkIn` 是 v1 schema 末尾追加字段;旧 worker Jackson 忽略未知字段 → 滚动升级安全 |

### 7.8.4 关键代码位

| 位置 | 干啥 |
|---|---|
| `batch-common/.../enums/ExecutionMode.java` | 枚举 FULL / INCREMENTAL / CDC |
| `batch-common/.../kafka/TaskDispatchMessage.java` | 末尾 `highWaterMarkIn` 字段 |
| `batch-orchestrator/.../service/DefaultLaunchService.java` `resolveHighWaterMarkIn` | 启动时算 IN |
| `batch-orchestrator/.../mapper/JobInstanceMapper.xml` `selectLastSuccessByJobDefinition` | 按 `finished_at desc nulls last, id desc` 取上次成功 |
| `batch-orchestrator/.../mapper/JobInstanceMapper.xml` `updateHighWaterMarkOut` | 单字段 update,无版本检查 |
| `batch-orchestrator/.../engine/TaskDispatchOutboxService.java` | 嵌进 outbox 消息 |
| `batch-worker/core/.../infrastructure/PipelineRuntimeKeys.java` | `HIGH_WATER_MARK_IN` / `HIGH_WATER_MARK_OUT` 键名 |
| `batch-worker/core/.../infrastructure/DefaultTaskExecutionWrapper.java` | 注入 IN 到 attributes,从 attributes 取 OUT 填 report |
| `batch-orchestrator/.../service/DefaultTaskOutcomeService.java` `applyTaskOutcome` | success 路径回写 OUT |

### 7.8.5 兼容性矩阵

| 升级路径 | 行为 |
|---|---|
| 旧 worker + 新 orchestrator | Kafka 消息有 `highWaterMarkIn`;旧 worker Jackson 忽略未知字段 → 当 FULL 跑 |
| 新 worker + 旧 orchestrator | 消息没 `highWaterMarkIn` → null → worker 当 FULL;新 worker 上报 `highWaterMarkOut` 给旧 orchestrator → DTO 没该字段被忽略 |
| 旧 `job_definition`(execution_mode='FULL' 默认) | `resolveHighWaterMarkIn` 直接 `return null` → 现行行为不变 |
| 失败/重试 | 不更新 high_water_mark_out → 重新跑时 IN 仍是上次成功的 OUT,不会跳过未处理数据 |

### 7.8.6 业务侧使用模板

业务 pipeline(IMPORT 的 PARSE/LOAD,EXPORT 的 GENERATE 等)按需读写 attributes:

```java
// 阶段开始读 IN
String hwmIn = (String) ctx.getAttributes().get(PipelineRuntimeKeys.HIGH_WATER_MARK_IN);

// 拼 SQL
String where = hwmIn == null ? "" : " WHERE update_time > :highWaterMarkIn";
// 使用命名参数绑定 highWaterMarkIn，禁止把业务水位直接拼入 SQL。

// 跑完业务逻辑后,把本批次最大 update_time 写回
ctx.getAttributes().put(PipelineRuntimeKeys.HIGH_WATER_MARK_OUT, maxUpdateTime.toString());
```

框架不做"自动推进"——worker 显式不写 OUT 就保持上次值不变,由业务保证幂等(下次跑 IN 不变,SQL 仍 `WHERE update_time > IN` 拿到本批次没处理完的剩余数据)。

---

## 7.9 PROCESS WAP+bookends — 五段加工流水线

### 7.9.1 用途

PROCESS 是 IMPORT/EXPORT/DISPATCH 之外的第四类文件 Worker,定位"系统内部数据加工"(聚合 / 清洗 / 状态推进)。落地依据:[`docs/design/batch-classification-and-gaps.md`](../design/batch-classification-and-gaps.md) §4.5。

不是简单"跑一段 SQL"。默认 JSONB 模式是 **WAP+bookends**(Write-Audit-Publish + 前后置):**先写 staging,后审核,再原子 publish**。与 dbt build / Iceberg branch / Netflix Atlas 的成熟数据平台一致,避免异常数据落到生产 target 表。`stagingMode=DIRECT` 是给无 staging audit 需求的大吞吐 copy 场景的显式快路径,以 `INSERT ... SELECT ... ON CONFLICT` 直接发布。

### 7.9.2 一张图看完整回路

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  CFG["Job 冻结参数 / 有效 spec"]:::control --> A["PREPARE"]:::worker
  A --> B["COMPUTE"]:::worker --> C["VALIDATE"]:::worker --> D["COMMIT"]:::worker --> E["FEEDBACK"]:::worker
  SRC[("业务源表")]:::store -->|"JSONB 读取"| B
  B -->|"JSONB 写入"| ST[("业务 staging")]:::store
  ST --> C
  ST --> D
  SRC -->|"DIRECT 读取并发布"| D
  D --> TGT[("业务目标表")]:::store
  C -->|"未通过"| F["失败与核查证据"]:::fail
  E -->|"REPORT / 输出水位"| O["Orchestrator"]:::control
  O --> STATE[("平台运行状态")]:::store
  E -->|"JSONB 清理当前 generation"| ST
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
  classDef ok fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef fail fill:#dc26261a,stroke:#dc2626,stroke-width:1.5px
  classDef wait fill:#d977061a,stroke:#d97706,stroke-width:1.5px
  classDef muted fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

### 7.9.3 关键不变量

- **target 表干净**:VALIDATE 失败时 COMMIT 不跑,target 完全不变;失败本批数据留在 staging 供运维复盘
- **暂存隔离**:5 个 stage 共享传入或生成的 `batchKey`；暂存访问还按租户、目标表和当前 generation 限定，重试的新 generation 不混用旧代数据。
- **原子 publish**:JSONB 模式 COMMIT 是单 SQL `INSERT ... SELECT FROM staging ... ON CONFLICT DO UPDATE`;DIRECT 模式是单 SQL `INSERT ... SELECT FROM sourceSql ... ON CONFLICT ...`,不存在"写一半"——PG 单语句要么全成要么全失败
- **暂存保留和回收**:JSONB 成功发布时在同一业务事务清理当前代，FEEDBACK 再次清理；失败代保留供排查。旧代仅在启用删除开关、超过保留期并经平台围栏确认不再是当前代后有界回收；删除默认关闭，因此不能保证暂存不会堆积。DIRECT 模式不写 staging。
- **plugin opt-in**:`ProcessComputePlugin` 5 个 lifecycle 方法都有默认 no-op,自定义插件只重写 `compute()` 也合法,框架仍跑全 5 stage

### 7.9.4 关键代码位

| 位置 | 职责 |
|---|---|
| `batch-worker/process/.../stage/DefaultProcessStageExecutor.java` | 5 段循环；从系统模板与冻结参数解析 COMPUTE 插件并缓存到 context |
| `batch-worker/process/.../stage/ProcessComputePlugin.java` | 5 lifecycle 接口 (prepare/compute/validate/commit/feedback,默认 no-op) |
| `batch-worker/process/.../sql/SqlTransformComputePlugin.java` | 内置插件:解析 spec / JSONB staging 或 DIRECT 发布 / 跑 validations / `jsonb_populate_record` 或 `INSERT...SELECT` 发布 / 清 staging |
| `batch-worker/process/.../sql/SqlTransformComputeSpec.java` | step_params 解析 + identifier 校验 + `stagingMode` + `validations` 列表 |
| `batch-worker/process/.../sql/SqlTransformComputeSqlValidator.java` | jsqlparser AST 校验 + SELECT-only + schema allowlist + `validateUserCheckSelect`(给 VALIDATE 用,跳过 schema allowlist) |
| `db/migration/V75__add_process_staging_table.sql` | 共享 `batch.process_staging` 表(JSONB payload + batch_key/staged_at 索引) |

### 7.9.5 业务侧使用模板

```yaml
# Job 的 PROCESS 类型化执行参数示例（YAML表示）
sqlTransformCompute:
  sourceSql: |
    SELECT tenant_id, account_id, biz_date,
           sum(amount) AS total_amount,
           max(event_id) AS high_water_mark
    FROM biz.process_order_event
    WHERE tenant_id = :tenantId
      AND biz_date = cast(:bizDate as date)
      AND event_id > cast(:highWaterMarkIn as bigint)
    GROUP BY tenant_id, account_id, biz_date
  targetSchema: biz
  targetTable: process_account_summary
  writeMode: UPSERT          # INSERT / UPSERT / INSERT_IGNORE
  columns:                   # source → target 映射
    - {source: tenant_id, target: tenant_id}
    - {source: account_id, target: account_id}
    - {source: biz_date, target: biz_date}
    - {source: total_amount, target: total_amount}
    - {source: high_water_mark, target: high_water_mark}
  conflictColumns: [tenant_id, account_id, biz_date]
  watermarkColumn: high_water_mark   # max(列) 作为本批 highWaterMarkOut
  validations:               # 可选,失败阻 commit
    - name: total_non_negative
      checkSql: |
        SELECT bool_and((payload->>'total_amount')::numeric >= 0) AS pass,
               'negative total amount detected' AS message
        FROM batch.process_staging
        WHERE batch_key = :batchKey
```

业务调用方通过当前 Job 配置提交 COMPUTE 阶段参数与插件选择，并由根运行冻结。阶段由系统模板产生，Worker 合并允许的业务参数；不能 INSERT 租户 Pipeline 定义替换执行链，也不能用参数跳转、减少或重排阶段。具体参数键按 `SystemPipelineStepConfiguration` 与 PROCESS 插件解析契约填写。

### 7.9.6 与 ExecutionMode.INCREMENTAL(§7.8)的协作

PROCESS 与 ExecutionMode 正交:既可以做 FULL 全量(每次重新聚合),也可以做 INCREMENTAL 增量(读取上次 OUT 当本次 IN)。`watermarkColumn` 指定目标列名，用于计算本批 `highWaterMarkOut`，经 FEEDBACK 透传后由 orchestrator 回写 `job_instance.high_water_mark_out`；下次启动时作为 `highWaterMarkIn` 命名参数，业务 SQL 可用 `WHERE event_id > :highWaterMarkIn` 取增量。JSONB 模式在 COMPUTE 阶段从暂存计算；DIRECT 模式在 COMMIT 阶段计算。DIRECT 的 INSERT / INSERT_IGNORE 使用 `columns` 中对应的源列，在同一语句中物化本批源数据，同时用于发布和计算最高水位，因此冲突跳过的输入也计入水位，但 `publishedCount` 仍只统计实际写入行。空输入不产生新水位；下一次启动仍沿用已确认的**最大有效** OUT（启动查询跳过空 OUT/非数值行，热冷表各取最大值，并覆盖已归档成功实例），所以空批不会让水位回落、乱序完成的低 OUT 也不会回退后续 IN，更不会因此重扫历史。水位列未出现在 `columns` 中时保留按目标表 `RETURNING` 计算的兼容行为，跳过的冲突行不参与该水位；增量配置应将水位列明确包含在映射中。

### 7.9.7 资源上限与孤儿清理(P1-6 / P1-7)

| 防护 | 配置 | 默认 | 触发后果 |
|---|---|---|---|
| **maxStagedRows**(P1-6) | `step_params.sqlTransformCompute.maxStagedRows` | `1_000_000` | COMPUTE 写完 staging 后 row count > limit 立即失败(`PROCESS_STAGED_OVERFLOW`)+ 同步删本批 staging,target 完全不写,task FAILED |
| **orphan staging cleanup**(P1-7/PART-02) | `batch.worker.process.staging-cleanup.{enabled,deletion-enabled,interval,retention-hours,batch-size,pre-create-days,partition-maintenance-enabled}` | enabled=true / deletion-enabled=false / 15 分钟 / 24 小时 / 5000 行 / 未来 2 天 / 分区维护=true | ShedLock 调度预建分区；受限业务角色部署将 `partition-maintenance-enabled` 设为 false，由 owner 侧脚本按日预建并启用 strict RLS。安全回收只处理超期且已被新 generation 取代的旧代，在平台实例锁下确认后，于业务事务封存并分块删除。默认仍关闭；当前代和整分区保留。启动审计使用租户/generation RLS 上下文；暂停/重试/归档、多库、崩溃与容量验证完成前不得启用。 |

> 调优建议:
>
> - 业务 SQL 写错或笛卡尔积可能瞬时撑大几千万行,默认 100 万的 `maxStagedRows` 足以拦截大多数事故,生产可按业务体量上调到 500 万 / 1000 万。
> - `retentionHours` 默认 24 小时是旧 generation 的最短保留；不能单独授权删除当前 generation 或按日期 DROP 分区。
> - 多 worker 实例只有一个会真正跑 cleanup(ShedLock 互斥);单 worker 部署可以把 enabled 关掉,等手工触发。

### 7.9.8 边界与重跑语义(P2-1 / P2-2 / P2-7)

**writeMode 的重跑语义(P2-1)**:

| `writeMode` | 重跑/retry 行为 | 推荐场景 |
|---|---|---|
| `INSERT` | 撞 PK/UK 直接 SQLException;只适合无唯一键的临时聚合表 | 不推荐生产用 |
| `UPSERT`(默认推荐) | `ON CONFLICT (...) DO UPDATE SET col = EXCLUDED.col` 幂等覆盖,retry 安全 | 大多数业务聚合 / 状态推进 |
| `INSERT_IGNORE` | `ON CONFLICT (...) DO NOTHING`,retry 时已有行保持原值 | 历史数据不可改写的事实表追加 |

**JSONB 列类型矩阵(P2-2)**:`jsonb_populate_record(NULL::biz.target, payload)` 的反序列化已验证类型:

- ✅ 已验证:`text / varchar / bigint / int / numeric / boolean / date / timestamptz`
- ⚠️ 待验证:`bytea`(JSONB 不能直接 hex/base64,需要业务层显式转码)、`enum`(PG 自定义 enum 类型)、`uuid`(应该 OK 但未单测)
- ❌ 不支持:数组类型(`int[]` / `text[]`)、复合类型(custom composite)、PostGIS 几何类型 — 需走应用层转换或自定义 plugin

业务上线前对非常用类型做最小冒烟即可。

**自定义 ProcessComputePlugin SPI 边界(P2-7)**:

`ProcessComputePlugin` 5 个 lifecycle 方法都有默认 no-op,自定义插件按需 opt-in:

```java
@Component
public class MyProcessPlugin implements ProcessComputePlugin {
  @Override public String implCode() { return "myDailyAggregate"; }

  // 简单插件:只重写 compute(),其它 stage 走默认 no-op
  @Override public ProcessStageResult compute(ProcessJobContext ctx) {
    // 自己用 JdbcTemplate / MyBatis 直接读源表写 target 表(不走 staging)
    int rows = doYourBusinessLogic(ctx);
    ctx.getAttributes().put("processedCount", rows);
    return ProcessStageResult.success(ProcessStage.COMPUTE);
  }
}
```

**关键约束:**

1. **不写 staging 的自定义插件,等于绕过 WAP+bookends 保障** —— VALIDATE/COMMIT/FEEDBACK 没事可做,失败时无法 forensics 也无法 atomic publish。除非业务能用其他机制(target 表自身幂等键 + 应用层事务)代偿,否则建议至少把数据先 INSERT staging 让框架走完整 5 段。
2. **写 staging 必须遵守 staging 表 schema 与 batch_key 隔离** —— `tenant_id / target_schema / target_table / batch_key` 4 列必填(P0-2 多租户隔离前提)。
3. **highWaterMarkOut 上报方式** —— 业务在 compute()/feedback() 里 `ctx.getAttributes().put(PipelineRuntimeKeys.HIGH_WATER_MARK_OUT, "...")`,DefaultTaskExecutionWrapper 会回报 orchestrator 持久化到 `job_instance.high_water_mark_out`。
4. **失败保留语义** —— compute() 返回 failure 即跳过后续 stage;插件应在 compute() 内部决定要不要清自己写的 staging,框架只在框架视角的 P1-6/P1-7 补充清理。

完整代码示例见 `batch-worker/process/src/test/java/.../ProcessPipelineE2eIT.java` 的 `e2eProcessCompute` 测试桩。

---

## 8. 进一步阅读

| 查询场景 | 文档 |
|---|---|
| 一条任务的具体表读写 | [`runtime-module-communication.md`](./runtime-module-communication.md) |
| 模块边界与版本基线 | [`architecture-truth.md`](./architecture-truth.md) |
| 核心实体关系 | [`core-model.md`](./core-model.md) |
| Worker 插件如何注册 | [`worker-plugins.md`](./worker-plugins.md) |
| Kafka topic 命名 | [`kafka-topic-plan.md`](./kafka-topic-plan.md) |
| 真实端到端验证（含 RETRY/COMPENSATE） | [`worker-stage-coverage-2026-04-25.md`](../verifications/worker-stage-coverage-2026-04-25.md) |
| 编码与字典约定 | [`/docs/agent-baseline.md`](../agent-baseline.md) |
