# File Batch System

[English](README.en.md) | **中文**

> 高可靠的分布式批处理调度与执行平台：把「文件接收 → 解析 → 校验 → 装载 → 分发」这条链路做成多租户、可编排、可续跑、可观测的工程化服务，而不是散落在各业务系统里的定时脚本。

[![Full CI](https://github.com/pinpols/file-batch-system/actions/workflows/full-ci-gate.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/full-ci-gate.yml?query=branch%3Amain)
[![CodeQL](https://github.com/pinpols/file-batch-system/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/codeql.yml?query=branch%3Amain)
[![SonarQube](https://github.com/pinpols/file-batch-system/actions/workflows/sonar-gate.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/sonar-gate.yml?query=branch%3Amain)
[![Daily Sim + Strict](https://github.com/pinpols/file-batch-system/actions/workflows/daily-sim-strict-validation.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/daily-sim-strict-validation.yml?query=branch%3Amain)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![JDK](https://img.shields.io/badge/JDK-21-blue.svg)](https://adoptium.net/)

[快速开始](#快速开始) · [整体架构](#整体架构) · [文档索引](#文档索引) · [贡献指南](CONTRIBUTING.md)

## 这是什么？

File Batch System（BFS）是一套**自托管的分布式批处理平台**，面向金融、结算、数据传输等对可靠性要求高的批处理场景：

- 上游把文件或事件交给平台，平台负责**按计划触发、编排依赖、分片路由、执行并回报结果**；
- 内置 import / export / process / dispatch 四类文件/数据流水线，以及独立 atomic Worker 承载 shell / SQL / 存储过程 / HTTP 原子任务；
- 核心保证：**任务状态与消息发送同事务（Outbox）、执行前先 CLAIM 防重复、失败可断点续跑、全程可观测可审计**；
- 多租户共享集群：按 `tenant_id` 隔离数据、SLA、配额与权限。

> 想先看代码结构？跳到[模块结构](#模块结构)；想尽快跑起来？跳到[快速开始](#快速开始)。

## 它解决什么问题？

| 常见做法 | 痛点 | BFS 的做法 |
|---|---|---|
| 各业务系统自己写定时脚本 | 无统一监控、重试、审计，出问题靠人盯 | 统一任务定义 + 控制台 + 观测栈 |
| 单机批处理框架（如 Spring Batch） | 单点部署、无多租户、无分布式调度 | Orchestrator 唯一状态主机 + Worker 集群，多节点扩展 |
| 任务先落库、再发消息 | 消息丢失 / 重复导致任务状态不一致 | Outbox 事务性发件箱，业务状态与消息强一致 |
| 失败后整批重跑 | 百万行文件重跑成本高、SLA 受损 | 逐行错误追踪 + 阶段级 checkpoint 断点续跑 |
| 租户共用集群互相影响 | 资源争抢、数据越权 | `tenant_id` 全链路隔离 + Fair-share 配额 + 突发借用 |
| 流程有先后、分支依赖 | 编排逻辑固化在业务代码里 | DAG 工作流：条件分支 + 并行执行 |

## 核心特性

- **Outbox 保证投递**：任务状态与待发事件同事务写入，再由发布器异步投递，支持失败重试
- **DAG 工作流编排**：支持多节点有向无环图调度，含条件分支与并行执行
- **断点续跑（Checkpoint）**：导入 LOAD / 导出 GENERATE 等阶段持久化续跑位点，崩溃后从断点继续而非全量重跑
- **资源配额管理**：Fair-share 调度、突发借用（Burst）、滑动窗口重置
- **Worker 优雅排空**：ONLINE → DRAINING → DECOMMISSIONED 生命周期管理
- **补偿与重试**：内置重试策略（FIXED / EXPONENTIAL / NONE）和审批补偿链路
- **文件错误追踪**：逐行记录解析/校验/加载失败，支持跳过与审计
- **dry-run 演练**：批量日 / 配置包 / 五类 Worker 支持无副作用预检，用于上线前容量、幂等和配置正确性验证
- **配置治理**：配置项按 `STATIC` / `DYNAMIC_DB` / `SECRET` / `RESTART_REQUIRED` 标记，Console、Helm checksum、CI 守护共同防止配置漂移
- **租户自托管 SDK**：Java / Python / Go / TypeScript / Rust 五种语言 SDK，租户可在自有环境注册 Worker（ADR-035，[详见下方](#租户自托管-sdkadr-035)）

## 整体架构

一条任务的生命周期：

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR

  subgraph Control["控制面"]
    direction TB
    Trigger["Trigger<br/>API · 计划 · 到达事件"]:::control
    Orch["Orchestrator<br/>WorkflowRun → Job → Task"]:::control
    Trigger -->|"启动出箱事件 · Kafka"| Orch
  end
  subgraph Delivery["可靠派发"]
    direction TB
    DB[("PostgreSQL<br/>运行状态 + 任务 Outbox")]:::store
    Kafka{{"Kafka 任务主题"}}:::mq
    DB -->|"发布器异步投递"| Kafka
  end
  subgraph Execution["执行面"]
    direction TB
    Worker["内建 Worker / 租户 SDK<br/>CLAIM → EXECUTE → REPORT"]:::worker
    Target["业务库 / 文件存储 / 接收端"]:::ext
    Worker --> Target
  end
  Control -->|"Orchestrator 同事务写状态与 Outbox"| Delivery
  Delivery -->|"Kafka 派发任务"| Execution
  Control <-.->|"HTTP 回到 Orchestrator：CLAIM / 续租 / REPORT"| Execution
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

五类 Worker：

| Worker | 定位 | 阶段链 |
|---|---|---|
| import | 文件接收、解析、校验、装载 | RECEIVE → PREPROCESS → PARSE → VALIDATE → LOAD → FEEDBACK |
| export | 查询、渲染、分片导出、对象存储落地 | PREPARE → GENERATE → STORE → REGISTER → COMPLETE |
| process | staging、计算/聚合、校验、commit、幂等重跑 | PREPARE → COMPUTE → VALIDATE → COMMIT → FEEDBACK |
| dispatch | SFTP / NAS / HTTP / S3 等下游交付 | PREPARE → DISPATCH → ACK → RETRY → COMPENSATE → COMPLETE |
| atomic | 受控 shell / SQL / stored-proc / HTTP 原子任务 | 无文件 pipeline，独立隔离执行器 |

dispatch 的 `RETRY` / `COMPENSATE` 是失败分支步骤：`RETRY` 仅在 `retryRequested=true` 时执行，否则直接进入补偿；`COMPENSATE` 在彻底失败后标记补偿并写审计。atomic 没有 stage 目录，四类执行器分别位于 `batch-worker/atomic` 的 `shell`、`sql`、`storedproc`、`http` 包，统一遵守 allowlist / timeout / RCE 边界。

更详细的状态主链与关键约束见[架构约束](#架构约束)；端到端流程图见 [docs/architecture/system-flow-overview.md](docs/architecture/system-flow-overview.md)。

## 租户自托管 SDK（ADR-035）

租户可以在**自己的进程 / 机房 / K8s / VM** 里运行业务 handler，只通过 **HTTP（`/internal/*`）+ Kafka** 与平台通信——不连平台数据库、不加载平台代码、**数据 0 出域**。平台只承担调度面：`register → 派单 → claim → execute → report`。

| 语言 | 坐标 / 包名 | 说明 |
|---|---|---|
| Java | `io.github.pinpols.batch:batch-worker-sdk` | 零 Spring 依赖的 core；可选 `-spring-boot-starter` 适配层（Boot 4.x） |
| Python | `batch-worker-sdk`（import `batch_worker_sdk`） | 3.12+，async-only，pydantic v2 / httpx / aiokafka |
| Go / TypeScript / Rust | 见 [sdk/README.md](sdk/README.md) | 与 Java/Python 共用同一套契约 fixture 跨语言验证 |

接入与运维：

- [5 分钟快速开始](docs/sdk/quickstart.md)
- [从 0 到生产的接入旅程](docs/sdk/onboarding-journey.md)
- [租户 worker 上线运维（API key / Kafka SASL / task type 注册）](docs/runbook/per-tenant-worker-onboarding.md)
- [通信协议权威定义（HTTP + Kafka）](docs/sdk/wire-protocol.md)
- [SDK 测试套件](sdk/java/testkit/README.md)：`FakeBatchPlatform` + `@BatchWorkerTest`，租户写 handler 测试用

## 模块结构

工程配置见 [config/README.md](config/README.md)，部署资源与执行入口见 [deploy/README.md](deploy/README.md)，Helm Chart 与环境覆盖值见 [helm/README.md](helm/README.md)。`build/` 存放本地构建与运行产物。

| 模块 | 端口 | 职责 |
|------|------|------|
| `batch-common` | — | 公共枚举、DTO、Kafka 消息定义、运行时基础设施 |
| `batch-test-support` | — | 跨模块 Testcontainers / ArchUnit 测试支撑（仅 test scope） |
| `batch-trigger` | 18081 | Quartz JDBC 集群调度、手动触发、Misfire / readiness defer 处理 |
| `batch-orchestrator` | 18082 | 唯一状态主机，负责 DAG 编排、分片、路由、Outbox |
| `batch-worker-core` | — | Worker 注册、心跳、执行适配器基座 |
| `batch-worker-import` | 18083 | 导入链路：RECEIVE → PREPROCESS → PARSE → VALIDATE → LOAD → FEEDBACK |
| `batch-worker-export` | 18084 | 导出链路：PREPARE → GENERATE → STORE → REGISTER → COMPLETE |
| `batch-worker-dispatch` | 18085 | 分发链路：PREPARE → DISPATCH → ACK → RETRY/COMPENSATE → COMPLETE |
| `batch-worker-process` | 18086 | 加工链路：PREPARE → COMPUTE → VALIDATE → COMMIT → FEEDBACK（含 WAP 模式 + SQL transform 插件） |
| `batch-worker-atomic` | 18087 | 专用原子任务 worker(ADR-029):shell / sql / stored-proc / http 执行器,不带文件 pipeline;dual-use(RCE 级)能力隔离到最小权限进程 |
| `batch-console-api` | 18080 | 控制台 REST API、审计、AI 辅助 |
| `sdk/java/core` | — | 租户自托管 Worker SDK(ADR-035 核心)。**对外发布 jar**,零 Spring 依赖,HTTP+Kafka 协议 + handler 运行时 + 4-state 治理。详见 [`sdk/java/core/README.md`](sdk/java/core/README.md) |
| `sdk/java/spring` | — | SDK 可选 Spring Boot 适配层(Boot 3.x / 4.x);`@Component` 即自动注册 + `SmartLifecycle` 接管 start/stop。详见 [`sdk/java/spring/README.md`](sdk/java/spring/README.md) |
| `sdk/java/testkit` | — | SDK 测试套件:`FakeBatchPlatform` in-process 平台 fake + `@BatchWorkerTest` JUnit 扩展,租户写 handler 测试用。生产不引入。详见 [`sdk/java/testkit/README.md`](sdk/java/testkit/README.md) |
| `batch-e2e-tests` | — | 端到端集成测试(内嵌 Orchestrator + Worker) |
| `security-scan` | — | 本地/CI 安全扫描编排工具(独立模块,不进 root reactor) |
| `sdk/python` | — | Python SDK(ADR-035 跨语言对等实现)。Python 3.12+ async-only,pydantic v2 / httpx / aiokafka。**独立工具链**(pip),不进 Maven reactor;跨 SDK contract drift 由 Lane P guard。详见 [`sdk/python/README.md`](sdk/python/README.md) |
| `sdk/go` / `sdk/typescript` / `sdk/rust` | — | 独立工具链的跨语言 SDK（ADR-035 对等实现），与 Java/Python 共享契约 fixture；语言清单、安装与使用见 [sdk/README.md](sdk/README.md) |

> 平台运行时固定 10 个逻辑模块：从 `batch-common` 到 `batch-console-api`（含 `batch-worker-atomic`）。其中 `batch-worker` 是聚合（aggregator）模块，下挂 6 个子模块：`core` / `import` / `export` / `process` / `dispatch` / `atomic`（对应上表 `batch-worker-*`）。根 Maven reactor 当前有 10 个 module path：7 个平台 / 测试模块 + 3 个 Java SDK 模块；Go / Python / Rust / TypeScript SDK、`load-tests`、`security-scan` 是独立工具链或独立 reactor。调整范围参考 [`docs/architecture/project-structure.md`](docs/architecture/project-structure.md)。

## 技术栈

| 层次 | 选型 |
|------|------|
| 运行时 | JDK 21(LTS), Spring Boot 4.2.0(Spring MVC) |
| 消息队列 | Apache Kafka(版本由 Spring Boot BOM 管理) |
| 数据库 | PostgreSQL 17（JSONB、TIMESTAMPTZ），HikariCP 连接池 |
| 缓存 / 协调 | Valkey 8（Redis 协议，Sentinel 高可用）+ Spring Data Redis：查询缓存、会话与令牌撤销、幂等、限流令牌桶；ShedLock 分布式锁；进程内 Caffeine |
| 对象存储 | S3 兼容对象存储（AWS SDK for Java v2；本地默认 MinIO） |
| 调度器 | Quartz Scheduler + JDBC JobStore 集群 |
| 安全 | Spring Security + OAuth2 / OIDC（Nimbus JOSE）；JWT 会话、CSRF 防护、菜单级 RBAC |
| 容错 | Resilience4j（下游熔断与回退） |
| 数据迁移 | Flyway |
| ORM | MyBatis（`mapper` + XML；配置态与运行态同一套） |
| 可观测性 | Micrometer + Prometheus 指标，OpenTelemetry（OTLP）→ Tempo / Loki，Grafana 看板 |
| 多语言 SDK | Java / Python / TypeScript / Go / Rust（ADR-035，共享契约 fixture） |
| 前端控制台 | Vue 3 + TypeScript + Vite + Pinia + Element Plus（配对仓库 `../batch-console`） |
| 测试与压测 | JUnit 6、Testcontainers（PostgreSQL / Kafka / Redis）、ArchUnit、Mockito / AssertJ、Gatling、Jazzer、PIT |
| 代码格式化 | Palantir Java Format 2.92.0：120 列、4 空格；由 Spotless 强制（`spotless:check` / `spotless:apply`） |
| 构建与部署 | Maven 3.9+（Spotless / PMD / SpotBugs / JaCoCo / Enforcer）、Docker Compose、Kubernetes + Helm |

## 快速开始

### 环境要求

- **JDK 21**(LTS;主工程 `maven.compiler.release=21`,2026-06 由 25 降到主流 LTS,代码仅用 ≤21 特性)。CI / Docker base image 已统一 temurin 21,本地务必对齐(用 17 等更低版本会编译失败,因平台用了 record pattern / sequenced collection 等 21 特性)
- Docker（用于本地基础设施）
- Maven 3.9+

### 环境变量文件

仓库提供统一模板 [`.env.example`](.env.example)。本地首次启动先复制模板：

```bash
cp .env.example .env.local
```

不要提交包含真实凭据的环境文件。生产密钥应由密钥管理系统或部署平台注入，不应直接使用模板部署。

### 启动本地基础设施

```bash
docker compose --env-file .env.local -f docker-compose.yml up -d
```

本地服务端口：

| 服务 | 地址 |
|------|------|
| PostgreSQL | `localhost:15432`（用户 `batch_user`，密码 `batch_pass_123`） |
| Valkey（Redis 协议兼容） | `localhost:16379` |
| Kafka | `localhost:19092` |
| Kafka UI | `http://localhost:18090` |
| S3 兼容对象存储 API | `http://localhost:19000`（本地 MinIO，Bucket: `batch-dev`） |
| MinIO Console | `http://localhost:19001` |

本地 MinIO 对象排查优先用 `mc`。常用命令见 [对象存储后端（S3 协议）配置与多云接入](docs/runbook/object-storage-s3-backends.md#本地-minio-mc-常用命令)。

### 编译与基础门禁

```bash
./mvnw -ntp -q compile
```

本地轻量门禁：

```bash
bash scripts/local/strict-verify.sh
```

根目录 `make` / `make help` 只展示本地常用目标，不会自动创建 Python 虚拟环境；完整目标清单见 [Makefile](Makefile)。

CI 同步类检查可单独运行：

```bash
bash scripts/python.sh scripts/ci/check-config-governance.py
bash scripts/python.sh scripts/ci/check-feature-switch-registry.py
bash scripts/python.sh scripts/ci/check-config-defaults-sync.py
bash scripts/python.sh scripts/ci/check-helm-env-sync.py
bash scripts/ci/check-sql-config-boundaries.sh
helm lint helm/batch-platform
```

### 运行测试

```bash
# 单元测试
./mvnw -ntp -pl batch-common,batch-orchestrator test -Dgroups=\!e2e

# 集成测试（需要 Docker）
./mvnw -ntp -pl batch-orchestrator -am verify

# 端到端测试
./mvnw -ntp -pl batch-e2e-tests -am verify -Dgroups=e2e
```

### GitHub Actions 定时验证

默认分支每天北京时间 21:31 检查当天代码/配置变更；有变更时，在临时 GitHub-hosted runner 上依次运行 `sim-harness all` 和 BE-ACC 严格真实数据验证。仅 Markdown/RST 文档及 `LICENSE`、`NOTICE` 变更会跳过。该验证不替代 PR Gate 或合并后的 Full CI；流程和手动触发方式见 [CI 体系说明](docs/runbook/ci.md)。

### 启动应用容器栈

```bash
./scripts/docker/up-apps.sh
```

停止应用容器栈：

```bash
./scripts/docker/down-apps.sh
```

测试环境可切换为：

```bash
COMPOSE_ENV_FILE=.env.test ./scripts/docker/up-apps.sh
```

生产环境模板可切换为：

```bash
COMPOSE_ENV_FILE=.env.prod ./scripts/docker/up-apps.sh
```

控制面容量压测使用独立的 Trigger `benchmark` profile，不会污染日常 `local` 配置：

```bash
COMPOSE_BENCHMARK=1 ./scripts/docker/up-apps.sh trigger
```

`load-tests/scripts/run-p2-capacity-profile.sh` 会校验 profile、入口并发和 Hikari 池预算；未启用该 profile 时直接拒绝执行。
完整环境边界见 [环境配置边界](docs/runbook/environment-profile-boundaries.md)。

dry-run 与容量验证建议按“功能基线 → 阶梯容量 → 故障恢复 → 正式任务混压”推进，验收口径见 [批量日 dry-run 增强计划](docs/plans/batch-day-dry-run-enhancement-plan-2026-09-08.md)、[测试文档索引](docs/testing/README.md) 与 [上线就绪检查](docs/runbook/go-live-readiness.md)。

### 本地联调启动

首次启动或代码有变更时，先构建本地应用模块：

```bash
bash scripts/local/build-apps.sh
```

再启动本地联调环境：

```bash
bash scripts/local/start-all.sh
```

停止本地 Java 进程：

```bash
bash scripts/local/stop-all.sh
```

说明：
- `start-all.sh` 默认只启动基础依赖和本地 Java 进程，不自动 Maven 打包
- 如需“构建 + 启动”，可使用 `BUILD=1 bash scripts/local/start-all.sh`

### 控制台默认登录

- 登录页：`/console-login.html`
- 默认 seed 账号：
  - `admin`
  - `auditor`
  - `config-admin`
- 登录接口：`POST /api/console/auth/login`
- 仓库只保存密码哈希，不保存明文密码
- 登录成功后返回 JWT，后续请求使用 `Authorization: Bearer <token>`

### 配置治理与特性开关

- 配置分类与生效方式见 [配置治理](docs/runbook/config-governance.md)：`STATIC`、`DYNAMIC_DB`、`SECRET`、`RESTART_REQUIRED`
- 全局开关登记源见 [feature-switch-registry.yml](docs/runbook/feature-switch-registry.yml)，人读版见 [特性开关](docs/runbook/feature-switches.md)
- Helm 部署通过 ConfigMap / Secret checksum 触发需要重启的配置滚动更新
- 动态配置发布需要版本号、旧版本拒绝、发布后确认和多实例一致性指标，不建议给普通属性随意加 `@RefreshScope`

### 前端控制台

控制台前端仓库与后端平级，位于 `../batch-console`：

- API 客户端（axios 封装、拦截器、SSE）在 `../batch-console/src/api`
- 由本后端 OpenAPI 生成的 TS 类型在 `../batch-console/src/types/api.generated.ts`，修改 `/api/console/**` 接口后需同步重新生成
- 本地运行说明见 [batch-console README](https://github.com/pinpols/batch-console/blob/main/README.md)

### 启动观测栈

```bash
./scripts/docker/up-observability.sh
```

停止观测栈：

```bash
./scripts/docker/down-observability.sh
```

也可以用更短的入口：

```bash
make observability-up
make observability-down
```

### 系统测试种子数据

```bash
scripts/data/load-system-test-data.sh
```

系统测试数据脚本位于 `scripts/data/`，测试策略详见 [docs/testing/README.md](docs/testing/README.md)。

## 架构约束

### 任务主链

```
DB (job_task: READY)
  → Outbox (outbox_event: NEW)
  → Kafka (batch.task.dispatch.{import|export|process|dispatch|atomic})
  → Worker CLAIM (job_task: RUNNING)
  → Worker EXECUTE
  → Worker REPORT (job_task: SUCCESS/FAILED)
  → Orchestrator 汇总 (job_instance 状态推进)
```

**关键约束：**
- Orchestrator 是唯一状态主机，Worker 不得直接写入 `job_instance` / `workflow_run` / `workflow_node_run`
- `outbox_event` 必须与任务状态写入在同一事务
- Worker 执行前必须先 CLAIM，不得绕过
- Kafka 仅负责异步驱动，数据库是业务状态事实来源

### 持久层规则

- **MyBatis**：配置态、定义态、运行态、实例态、状态推进、复杂查询**一律**走 `*Mapper` + `resources/mapper/*.xml`（见 ADR-001）。
- **行载体命名**：落 `domain/entity` 的表行投影统一 **`*Entity` 后缀**（可为 Java `record` 或 `@Data` class，依模块惯例）；**禁止**为区分技术栈再使用 `*Record` 后缀表示「配置态」。
- **禁止** `spring-boot-starter-data-jdbc`、`@EnableJdbcRepositories`、`CrudRepository` 及与 MyBatis **同一表 / 同一写路径**的双入口（不得 Repository + Mapper 混写）。
- **`JdbcTemplate`**：仅用于锁表、极薄支撑查询等，不作为默认业务 CRUD 手段。

### 数据库边界

| 数据库 | Schema | 用途 |
|--------|--------|------|
| `batch_platform` | `batch`, `quartz` | 平台元数据、运行态、编排态 |
| `batch_business` | `biz` | 业务导入/导出目标表 |

## 测试策略

测试分三层推进，详见 [docs/testing/full-project-test-plan.md](docs/testing/full-project-test-plan.md)：

| 层次 | 框架 | 范围 |
|------|------|------|
| 单元测试 | JUnit 6 + Mockito | 领域逻辑、状态机、路由策略 |
| 集成测试 | Spring Boot Test + Testcontainers | Mapper、Repository、Service 与真实 DB/Kafka |
| 端到端测试 | Awaitility + 内嵌 App | 完整 Kafka 主链（IMPORT/EXPORT/DISPATCH） |

集成测试和端到端测试使用 Testcontainers 自动启动 PostgreSQL 17 和 Apache Kafka，无需预先安装本地服务。

## 文档索引

| 文档 | 说明 |
|------|------|
| [文档总入口](docs/README.md) | `docs/` 目录分层、角色阅读路径、归档与状态规则 |
| [文档治理](docs/standards/document-governance.md) | 文档索引、状态、待办、归档和漂移检查规则 |
| [约定与 CI 周期复核](docs/standards/convention-drift-guard-index.md) | 前后端规范漂移、守卫漏扫/误拦与人工/AI 复核入口；本轮证据见[审计快照](docs/audit/cross-repo-governance-drift-review-2026-10-12.md) |
| [运维手册总入口](docs/runbook/README.md) | 部署、容量、灰度、观测、应急和配置治理 SOP |
| [设计文档索引](docs/design/README.md) | 系统设计文档入口，含数据模型、流程、接口与专题设计 |
| [项目结构](docs/architecture/project-structure.md) | 当前 Maven reactor、平台运行时模块、SDK、文档/脚本目录与运行系统边界 |
| [SDK 总入口](sdk/README.md) | 租户自托管 Worker SDK 使用说明书（选语言 / 安装 / 跑 / 测 / 排障），配套 [docs/sdk/README.md](docs/sdk/README.md) 文档索引 |
| [架构文档索引](docs/architecture/README.md) | 系统流程、模块通信、扩展性评估与 ADR 决策索引（含推荐阅读顺序） |
| [AGENTS.md](AGENTS.md) | 工程基线约束，供 AI 辅助开发时参考 |
| [LICENSE](LICENSE) | Apache-2.0 许可声明 |
| [NOTICE](NOTICE) | 第三方声明和合规入口 |
| [CONTRIBUTING.md](CONTRIBUTING.md) | 贡献和提交约定 |
| [SECURITY.md](SECURITY.md) | 安全漏洞报告入口 |
| [开源工程治理规范](docs/standards/open-source-governance.md) | 仓库保护、依赖/供应链、安全响应和高风险变更流程 |
| [CHANGELOG.md](CHANGELOG.md) | 版本变更记录 |
| [测试文档索引](docs/testing/README.md) | 测试计划、覆盖矩阵、门禁规则和测试报告总入口 |
| [API 文档索引](docs/api/README.md) | 控制台接口协议、OpenAPI 和对接说明 |
| [阶段计划索引](docs/plans/README.md) | 工程化借鉴、Spring Boot 工程化样板计划与优秀系统能力对照表 |
| [配置治理](docs/runbook/config-governance.md) | 配置项分类、动态配置版本、发布确认、checksum 滚动重启与一致性指标 |
| [本地开发](docs/runbook/local-development.md) | 环境搭建、调试、常见问题 |
| [CI 体系](docs/runbook/ci.md) | PR / full-ci / staging 门禁流水线说明 |
| [安全扫描](docs/runbook/security-scan.md) | 本地漏洞自测组合：secret、依赖、SAST、镜像、ZAP |
| [SonarQube 扫描与门禁](docs/runbook/sonar.md) | Sonar 本地一键扫描、报告解读与 CI 质量门禁配置 |
| [特性开关](docs/runbook/feature-switches.md) | 跨模块开关登记、配置注入、灰度和回滚 |
| [观测栈](docs/runbook/observability-stack.md) | Prometheus / Loki / Tempo / OTel 部署与排障 |
| [运维演练剧本](docs/runbook/playbooks/README.md) | on-call 场景剧本：发现 → 定位 → 恢复 |
| [Docker 部署](docs/runbook/docker-deployment.md) | 容器化部署指南 |
| [上线就绪检查](docs/runbook/go-live-readiness.md) | 后端交付上线完整性就绪检查表 |
| [代码量统计](docs/stats/README.md) | 统计口径说明与最新快照 |
| [控制台侧边栏菜单树](docs/design/console-sidebar-menu-tree.md) | 前端 sidebar 分组、页面可见角色与操作权限边界 |
| [观测栈 Docker 环境](deploy/docker/observability/README.md) | Prometheus / Exporter / OTel Collector / Tempo / Loki / Grafana 的独立启动与管理 |
| [运行时通信](docs/architecture/runtime-module-communication.md) | 模块间消息协议与接口规范 |
| [平台 Worker 续跑位点](docs/runbook/platform-worker-checkpoint-howto.md) | checkpoint 断点续跑的位点语义与运维说明 |
| [当前架构事实](docs/architecture/architecture-truth.md) | 架构事实与权威文档入口 |
| [默认运行参数](docs/design/runtime-default-parameters.md) | 调度器、Worker、Outbox 等默认参数说明 |
| [Flyway 迁移脚本](db/migration) | 数据库迁移脚本目录 |

## 贡献指南

仓库同时包含调度控制面、五类 Worker、数据库迁移、五语言 SDK、部署和运维资产。开始修改前，先按变更类型确认系统边界和需要同步的契约：

| 改动类型 | 主要位置 | 必须同步核对 |
|---|---|---|
| Console API 与管理能力 | `batch-console-api`、`docs/api/` | OpenAPI、权限、租户隔离、错误码，以及配对前端生成类型和调用方 |
| 调度、状态机与补偿 | `batch-trigger`、`batch-orchestrator` | 事务、Outbox、CAS、幂等、重试、业务日和故障恢复 |
| Worker 执行链路 | `batch-worker/*` | claim/report、lease、取消、checkpoint、资源隔离与失败恢复 |
| 数据库与持久层 | `db/migration`、Mapper XML | 只新增 Flyway 迁移；核对锁、约束、RLS、分区、归档和回滚风险 |
| 五语言 SDK | `sdk/`、共享 fixture | wire contract、常量、生命周期和 Java/Python/Go/TypeScript/Rust 一致性 |
| 部署与运维 | `deploy/`、`helm/`、Compose、`scripts/` | 配置事实源、Secret、环境变量、生产 overlay、runbook 和失败退出码 |
| 文档与发布 | `README*`、`docs/`、`CHANGELOG.md` | 更新权威文档、目录索引及用户、部署、契约或安全变更记录 |

推荐流程：

1. 从最新 `main` 创建短生命周期的 `feature/*` 或 `fix/*` 分支，保持一个 PR 只有一个清晰意图。
2. 修改前阅读 [AGENTS.md](AGENTS.md)、[工程基线](docs/agent-baseline.md)和受影响模块 README；不要跨模块复制逻辑规避边界。
3. 按风险补充单元、集成或端到端验证；多模块 Maven 命令使用 `-am`，真实服务、sim 和性能验证必须与静态门禁分开说明。
4. 提交前运行 `bash scripts/local/pre-commit-checks.sh`；PR 级检查可运行 `make ci-pr`，更大范围回归运行 `make ci`。
5. PR 描述列出行为、契约、权限、租户、数据库、配置、部署和回滚影响，并明确已运行、跳过和未运行的验证。

完整开发、验证和 Pull Request 规则见 [CONTRIBUTING.md](CONTRIBUTING.md)。安全问题请按 [SECURITY.md](SECURITY.md) 私下报告，不要在公开 Issue 或 PR 中披露凭据、真实租户数据或可利用漏洞。
