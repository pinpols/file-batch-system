# File Batch System

[English](README.en.md) | **中文**

高可靠、多租户的分布式批处理调度与编排平台。将控制面与执行面彻底解耦：平台专注状态机、DAG 编排、可靠派发与全链路观测，业务执行由租户自托管 Worker（多语言 SDK）水平承载，同时提供开箱即用的标准文件流水线 Worker。

[![PR Gate](https://github.com/pinpols/file-batch-system/actions/workflows/pr-gate.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/pr-gate.yml?query=branch%3Amain)
[![Full CI](https://github.com/pinpols/file-batch-system/actions/workflows/full-ci-gate.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/full-ci-gate.yml?query=branch%3Amain)
[![Daily Strict](https://github.com/pinpols/file-batch-system/actions/workflows/daily-sim-strict-validation.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/daily-sim-strict-validation.yml?query=branch%3Amain)

[快速开始](#快速开始) · [架构与执行模型](#架构与执行模型) · [租户 SDK](#租户自托管-sdk) · [文档导航](#文档导航) · [前端控制台](https://github.com/pinpols/batch-console)

---

## 核心特性

- **纯调度控制面，平台不跑租户代码**：Orchestrator 作为唯一状态主机，负责任务状态推进、Outbox 事务派发、CLAIM 防重与租约治理，不承载租户算力，也不直连租户业务库。
- **大规模多租户自托管执行**：通过 Java、Python、Go、TypeScript、Rust 五语言 SDK，租户在自有进程或集群中运行业务逻辑，算力隔离、故障边界可控、业务数据零出域。
- **DAG 编排与断点续跑**：支持条件分支、并行执行、文件到达传感、补跑审批与阶段级 Checkpoint，失败恢复无需整批重跑。
- **开箱即用的标准文件能力**：针对纯配置驱动的标准文件场景，内置导入、导出、加工、分发与受控原子 Worker（含逐行错误追踪与 OpenPGP 加解密），无需各团队重复造轮子。
- **企业级治理与可观测**：基于 `tenant_id` 与 PostgreSQL RLS 强隔离，提供 Fair-share 配额、优雅排空、审批补偿、全链路指标/追踪与 AI 确定性诊断。

## 架构与执行模型

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR

  subgraph Control["控制面（平台）"]
    direction TB
    Trigger["Trigger<br/>API · 计划 · 文件到达"]:::control
    Orch["Orchestrator<br/>Workflow → Job → Task"]:::control
    Trigger -->|"启动事件 · Kafka"| Orch
  end
  subgraph Delivery["可靠派发"]
    direction TB
    DB[("PostgreSQL<br/>状态 + Outbox")]:::store
    Kafka{{"Kafka"}}:::mq
    DB -->|"异步投递"| Kafka
  end
  subgraph Execution["执行面（解耦）"]
    direction TB
    SDK["租户自托管 Worker（主力）<br/>五语言 SDK · 数据零出域"]:::worker
    BuiltIn["平台内建 Worker（可选）<br/>标准文件流水线 / 原子任务"]:::ext
  end
  Control -->|"同事务写状态与 Outbox"| Delivery
  Delivery -->|"派发任务"| Execution
  Control <-.->|"HTTP：CLAIM / 续租 / REPORT"| Execution
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

### 执行面分工

- **租户自托管 Worker（主力扩展形态）**：适用于大规模多租户、复杂业务逻辑、访问自有数据库或数据合规不出域的场景。租户进程通过 SDK 接入平台 HTTP 与 Kafka 协议，平台仅承担调度与观测。
- **重度文件大客户（独立集群部署）**：需要物理隔离且重度使用标准文件流水线的企业客户，通过 Helm Chart 整套独立部署（控制面 + 内建 Worker），直接复用全套内建能力。
- **平台内建 Worker（共享开箱即用选项）**：适用于轻量试用、纯配置驱动的标准文件收发/解析/导出或企业内部统一运维场景。

详见 [Worker 部署模型与选型边界](docs/design/worker-deployment-models.md)。

### 核心服务

| 服务 | 端口 | 定位与职责 |
| --- | --- | --- |
| `batch-console-api` | `18080` | 控制面 · REST API、认证授权、审计与 AI 诊断 |
| `batch-trigger` | `18081` | 控制面 · Quartz 集群调度、手动触发与文件到达触发 |
| `batch-orchestrator` | `18082` | 控制面 · DAG 编排、分片路由、Outbox 与状态聚合 |
| `batch-worker-{import,export,process,dispatch,atomic}` | `18083–18087` | 内建执行面（可选）· 标准文件流水线与受控原子任务 |

完整模块结构、技术栈与 ADR 见 [项目结构](docs/architecture/project-structure.md) 与 [架构文档索引](docs/architecture/README.md)。

## 租户自托管 SDK

租户进程仅通过 `/internal/*` HTTP 接口与 Kafka 任务主题与平台交互，不依赖平台数据库或服务端代码：

- **Java**：`io.github.pinpols.batch:batch-worker-sdk`（零 Spring 核心包、可选 Spring Boot 适配层与 `FakeBatchPlatform` 测试套件）
- **Python**：`batch-worker-sdk`（Python 3.12+ 异步运行时）
- **Go / TypeScript / Rust**：共享同一套跨语言契约测试基线

快速接入请参阅 [SDK 总入口](sdk/README.md) 与 [5 分钟快速开始](docs/sdk/quickstart.md)。

## 快速开始

环境要求：**JDK 21（LTS）**、**Maven 3.9+**（或 `./mvnw`）、**Docker**。

```bash
# 1. 准备本地环境变量并启动基础设施（PostgreSQL / Valkey / Kafka / MinIO）
cp .env.example .env.local
docker compose --env-file .env.local -f docker-compose.yml up -d

# 2. 构建并启动平台服务
BUILD=1 bash scripts/local/start-all.sh

# 3. 启动可观测栈（可选）
make observability-up
```

服务就绪后，可通过配对前端 [batch-console](https://github.com/pinpols/batch-console) 访问控制台（默认 seed 账号：`admin` / `auditor` / `config-admin`）。

### 常用验证

```bash
./mvnw -ntp -q compile                                              # 编译
./mvnw -ntp -pl batch-common,batch-orchestrator test -Dgroups=\!e2e # 单元测试
./mvnw -ntp -pl batch-orchestrator -am verify                       # 集成测试（Testcontainers）
bash scripts/local/strict-verify.sh                                 # 本地轻量门禁
```

更多本地联调、Docker / Helm 部署、测试数据与压测说明见 [本地开发](docs/runbook/local-development.md) 与 [Docker 部署](docs/runbook/docker-deployment.md)。

## 文档导航

| 文档 | 说明 |
| --- | --- |
| [文档总入口](docs/README.md) | 目录分层、阅读路径与文档状态说明 |
| [架构与设计](docs/architecture/README.md) · [设计文档](docs/design/README.md) | 端到端流程、通信协议、数据模型与 ADR |
| [API 文档](docs/api/README.md) | Console REST API 协议与 OpenAPI 契约 |
| [运维手册](docs/runbook/README.md) | 部署、配置治理、观测栈、CI 与应急剧本 |
| [测试体系](docs/testing/README.md) | 单元、集成、端到端与上线就绪验收 |
| [文档治理](docs/standards/document-governance.md) | 文档索引、归档与漂移检查规范 |
| [SDK 文档](docs/sdk/README.md) | 多语言租户 Worker 接入与运维指南 |

## 参与贡献与许可

参与开发前请参阅 [CONTRIBUTING.md](CONTRIBUTING.md) 与 [AGENTS.md](AGENTS.md)；版本演进见 [CHANGELOG.md](CHANGELOG.md)。安全漏洞请通过 [SECURITY.md](SECURITY.md) 私下报告。

本项目基于 [Apache-2.0](LICENSE) 协议开源，第三方声明见 [NOTICE](NOTICE)。
