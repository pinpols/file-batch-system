# File Batch System

**English** | [中文](README.md)

A reliable, multi-tenant distributed batch scheduling and orchestration platform. By decoupling the control plane from execution, BFS focuses on state machines, DAG orchestration, transactional dispatch, and observability—scaling business execution through tenant self-hosted SDK workers while offering built-in workers for standard file pipelines.

[![PR Gate](https://github.com/pinpols/file-batch-system/actions/workflows/pr-gate.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/pr-gate.yml?query=branch%3Amain)
[![Full CI](https://github.com/pinpols/file-batch-system/actions/workflows/full-ci-gate.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/full-ci-gate.yml?query=branch%3Amain)
[![Daily Strict](https://github.com/pinpols/file-batch-system/actions/workflows/daily-sim-strict-validation.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/daily-sim-strict-validation.yml?query=branch%3Amain)

[Quick start](#quick-start) · [Architecture](#architecture--execution-model) · [Tenant SDK](#tenant-hosted-sdk) · [Documentation](#documentation) · [Frontend Console](https://github.com/pinpols/batch-console)

---

## Highlights

- **Pure scheduling control plane**: Orchestrator acts as the single state host—handling transitions, transactional Outbox dispatch, CLAIM deduplication, and leases—without running tenant code or connecting to tenant databases.
- **Horizontal multi-tenant execution**: Java, Python, Go, TypeScript, and Rust SDKs let tenants run business handlers inside their own environments with isolated compute, bounded blast radius, and zero data egress.
- **DAG orchestration & checkpoint resume**: conditional branches, parallel execution, file arrival sensors, catch-up approvals, and stage-level checkpoints avoid full-batch reruns after failures.
- **Batteries-included standard file pipelines**: optional built-in import, export, process, dispatch, and controlled atomic workers (with row-level error tracking and OpenPGP encryption) for declarative, config-driven workloads.
- **Enterprise governance & observability**: `tenant_id` and PostgreSQL RLS isolation, fair-share quotas, graceful draining, approval-based compensation, full metrics/tracing, and deterministic AI diagnosis.

## Architecture & execution model

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR

  subgraph Control["Control plane (Platform)"]
    direction TB
    Trigger["Trigger<br/>API · schedule · arrival"]:::control
    Orch["Orchestrator<br/>Workflow → Job → Task"]:::control
    Trigger -->|"Launch event · Kafka"| Orch
  end
  subgraph Delivery["Reliable dispatch"]
    direction TB
    DB[("PostgreSQL<br/>State + Outbox")]:::store
    Kafka{{"Kafka"}}:::mq
    DB -->|"Async publish"| Kafka
  end
  subgraph Execution["Execution plane (Decoupled)"]
    direction TB
    SDK["Tenant Self-Hosted Workers (Primary)<br/>5-Language SDK · Zero Data Egress"]:::worker
    BuiltIn["Built-in Platform Workers (Optional)<br/>Standard File Pipelines / Atomic Tasks"]:::ext
  end
  Control -->|"Atomic state + Outbox write"| Delivery
  Delivery -->|"Task dispatch"| Execution
  Control <-.->|"HTTP: CLAIM / renew / REPORT"| Execution
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

### Execution tracks

- **Tenant self-hosted workers (primary scale-out model)**: designed for large-scale multi-tenancy, custom business logic, private databases, and strict data residency. Tenant processes connect over HTTP and Kafka via the SDK while BFS manages scheduling and observability.
- **Heavy file-pipeline enterprises (dedicated deployment)**: enterprise customers requiring physical isolation and heavy built-in file pipelines deploy a dedicated full stack (control plane + built-in workers) via Helm Chart.
- **Built-in platform workers (shared batteries-included option)**: designed for lightweight onboarding, declarative config-driven file pipelines, or single-org deployments.

See [Worker deployment models](docs/design/worker-deployment-models.md) for the full selection matrix.

### Core services

| Service | Port | Role & responsibility |
| --- | --- | --- |
| `batch-console-api` | `18080` | Control plane · REST API, auth/RBAC, audit, and AI diagnosis |
| `batch-trigger` | `18081` | Control plane · Quartz clustered scheduling, manual & arrival triggers |
| `batch-orchestrator` | `18082` | Control plane · DAG orchestration, sharding/routing, Outbox, and state aggregation |
| `batch-worker-{import,export,process,dispatch,atomic}` | `18083–18087` | Built-in execution (optional) · standard file pipelines and controlled atomic tasks |

See [Project structure](docs/architecture/project-structure.md) and [Architecture index](docs/architecture/README.md) for module boundaries, tech stack, and ADRs.

## Tenant-hosted SDK

Tenant processes communicate with BFS exclusively over `/internal/*` HTTP endpoints and Kafka task topics—with no platform database access or server-side dependencies:

- **Java**: `io.github.pinpols.batch:batch-worker-sdk` (zero-Spring core, optional Spring Boot starter, and `FakeBatchPlatform` testkit)
- **Python**: `batch-worker-sdk` (Python 3.12+ async runtime)
- **Go / TypeScript / Rust**: cross-language parity verified against shared contract fixtures

Start with the [SDK hub](sdk/README.md) and [5-minute quickstart](docs/sdk/quickstart.md).

## Quick start

Requires **JDK 21 (LTS)**, **Maven 3.9+** (or `./mvnw`), and **Docker**.

```bash
# 1. Configure local env and start infrastructure (PostgreSQL / Valkey / Kafka / MinIO)
cp .env.example .env.local
docker compose --env-file .env.local -f docker-compose.yml up -d

# 2. Build and start platform services
BUILD=1 bash scripts/local/start-all.sh

# 3. Start observability stack (optional)
make observability-up
```

Once running, connect via the paired [batch-console](https://github.com/pinpols/batch-console) frontend (default seed accounts: `admin`, `auditor`, `config-admin`).

### Common checks

```bash
./mvnw -ntp -q compile                                              # Compile
./mvnw -ntp -pl batch-common,batch-orchestrator test -Dgroups=\!e2e # Unit tests
./mvnw -ntp -pl batch-orchestrator -am verify                       # Integration tests (Testcontainers)
bash scripts/local/strict-verify.sh                                 # Local lightweight gate
```

See [Local development](docs/runbook/local-development.md) and [Docker deployment](docs/runbook/docker-deployment.md) for containerized stacks, Helm charts, seed data, and benchmarking.

## Documentation

| Document | Description |
| --- | --- |
| [Documentation hub](docs/README.md) | Directory layout, reading paths, and lifecycle rules |
| [Architecture](docs/architecture/README.md) · [Design](docs/design/README.md) | System flows, messaging protocols, data models, and ADRs |
| [API docs](docs/api/README.md) | Console REST API contracts and OpenAPI specification |
| [Runbooks](docs/runbook/README.md) | Deployment, config governance, observability, CI, and playbooks |
| [Testing](docs/testing/README.md) | Unit, integration, E2E, and go-live acceptance |
| [Document governance](docs/standards/document-governance.md) | Indexing, archiving, and drift checks |
| [SDK docs](docs/sdk/README.md) | Multi-language tenant worker onboarding and operations |

## Contributing & license

See [CONTRIBUTING.md](CONTRIBUTING.md) and [AGENTS.md](AGENTS.md) before contributing, and [CHANGELOG.md](CHANGELOG.md) for release notes. Report security vulnerabilities privately via [SECURITY.md](SECURITY.md).

Licensed under [Apache-2.0](LICENSE); see [NOTICE](NOTICE) for third-party notices.
