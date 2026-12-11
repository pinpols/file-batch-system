# File Batch System

**English** | [中文](README.md)

> A highly reliable distributed batch scheduling and execution platform: it turns the file pipeline — receive → parse → validate → load → dispatch — into a multi-tenant, orchestrated, resumable, observable engineering service, instead of ad-hoc cron scripts scattered across business systems.

[![Full CI](https://github.com/pinpols/file-batch-system/actions/workflows/full-ci-gate.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/full-ci-gate.yml?query=branch%3Amain)
[![CodeQL](https://github.com/pinpols/file-batch-system/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/codeql.yml?query=branch%3Amain)
[![SonarQube](https://github.com/pinpols/file-batch-system/actions/workflows/sonar-gate.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/sonar-gate.yml?query=branch%3Amain)
[![Daily Sim + Strict](https://github.com/pinpols/file-batch-system/actions/workflows/daily-sim-strict-validation.yml/badge.svg?branch=main)](https://github.com/pinpols/file-batch-system/actions/workflows/daily-sim-strict-validation.yml?query=branch%3Amain)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![JDK](https://img.shields.io/badge/JDK-21-blue.svg)](https://adoptium.net/)

[Quick start](#quick-start) · [Architecture](#overall-architecture) · [Documentation](#documentation-index) · [Contributing](CONTRIBUTING.md)

## What is this?

File Batch System (BFS) is a **self-hosted distributed batch platform** for reliability-critical batch workloads in finance, settlement, data transfer, and similar domains:

- You hand files or events to the platform; it handles **scheduled triggering, dependency orchestration, sharding/routing, execution, and result reporting**;
- Built-in import / export / process / dispatch pipelines, plus an isolated atomic worker for shell / SQL / stored procedure / HTTP tasks;
- Core guarantees: **task state and message publication share one transaction (Outbox), CLAIM-before-execute prevents duplicate work, resumable checkpoints on failure, and full observability and auditability**;
- Multi-tenant shared cluster: data, SLA, quotas, and permissions are isolated by `tenant_id`.

> Jump to [Module structure](#module-structure) for the code layout, or [Quick start](#quick-start) to run it in minutes.

## What problems does it solve?

| Common approach | Pain point | What BFS does |
|---|---|---|
| Ad-hoc cron scripts in each business system | No unified monitoring, retry, or audit; firefighting | Unified task definitions + console + observability stack |
| Single-JVM batch frameworks (e.g. Spring Batch) | Single point of failure, no multi-tenancy, no distributed scheduling | Orchestrator as the single state host + worker cluster, scales horizontally |
| Persist task first, then publish a message | Message loss / duplication causes inconsistent state | Transactional outbox keeps business state and messages strongly consistent |
| Rerun the whole batch after failure | Rerunning million-row files is expensive and hurts SLAs | Row-level error tracking + stage-level checkpoint resume |
| Tenants share a cluster | Resource contention, cross-tenant access | `tenant_id` isolation end-to-end + fair-share quotas + burst borrowing |
| Sequential / branching dependencies | Orchestration hard-coded in code | DAG workflows: conditional branches + parallel execution |

## Key features

- **Outbox-guaranteed delivery**: task state and pending events are written in one transaction, then published asynchronously with retries
- **DAG workflow orchestration**: multi-node directed acyclic graphs with conditional branches and parallel execution
- **Checkpoint resume**: stages such as import LOAD / export GENERATE persist resume offsets, so crashes resume from the checkpoint instead of rerunning everything
- **Resource quota management**: fair-share scheduling, burst borrowing, sliding-window reset
- **Graceful worker draining**: ONLINE → DRAINING → DECOMMISSIONED lifecycle
- **Compensation & retry**: built-in retry policies (FIXED / EXPONENTIAL / NONE) and approval-based compensation
- **File error tracking**: per-row parsing/validation/load failures, with skip and audit support
- **Dry-run drills**: batch-day, config-package, and five-worker no-side-effect validation before capacity tests or production changes
- **Config governance**: properties are classified as `STATIC` / `DYNAMIC_DB` / `SECRET` / `RESTART_REQUIRED`, with Console visibility, Helm checksum rollout, and CI drift guards
- **Tenant-hosted SDK**: SDKs in five languages — Java / Python / Go / TypeScript / Rust — let tenants register workers in their own environments (ADR-035, [see below](#tenant-hosted-sdk-adr-035))

## Overall architecture

The lifecycle of a single task:

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR

  subgraph Control["Control plane"]
    direction TB
    Trigger["Trigger<br/>API · schedule · arrival"]:::control
    Orch["Orchestrator<br/>WorkflowRun → Job → Task"]:::control
    Trigger -->|"Launch outbox event · Kafka"| Orch
  end
  subgraph Delivery["Reliable dispatch"]
    direction TB
    DB[("PostgreSQL<br/>Runtime state + task outbox")]:::store
    Kafka{{"Kafka task topic"}}:::mq
    DB -->|"Asynchronous publisher"| Kafka
  end
  subgraph Execution["Execution plane"]
    direction TB
    Worker["Built-in Worker / tenant SDK<br/>CLAIM → EXECUTE → REPORT"]:::worker
    Target["Business DB / file store / receiver"]:::ext
    Worker --> Target
  end
  Control -->|"Orchestrator writes state + outbox atomically"| Delivery
  Delivery -->|"Kafka task delivery"| Execution
  Control <-.->|"HTTP to Orchestrator: CLAIM / renew / REPORT"| Execution
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

The five worker types:

| Worker | Purpose | Stage chain |
|---|---|---|
| import | File receive, parse, validate, load | RECEIVE → PREPROCESS → PARSE → VALIDATE → LOAD → FEEDBACK |
| export | Query, render, sharded export, object-store sink | PREPARE → GENERATE → STORE → REGISTER → COMPLETE |
| process | Staging, compute/aggregate, validate, commit, idempotent rerun | PREPARE → COMPUTE → VALIDATE → COMMIT → FEEDBACK |
| dispatch | SFTP / NAS / HTTP / S3 delivery | PREPARE → DISPATCH → ACK → RETRY → COMPENSATE → COMPLETE |
| atomic | Controlled shell / SQL / stored-proc / HTTP atomic tasks | No file pipeline; isolated per-type executors |

For dispatch, `RETRY` / `COMPENSATE` are failure-path steps: `RETRY` runs only when `retryRequested=true`, otherwise the chain goes straight to compensation; `COMPENSATE` records the compensation and audit entry after a terminal failure. `atomic` has no stage package — its four executors live in the `shell`, `sql`, `storedproc` and `http` packages under `batch-worker/atomic`, all bounded by the allowlist / timeout / RCE rules.

For the detailed state chain and key constraints see [Architecture constraints](#architecture-constraints); for end-to-end flow diagrams see [docs/architecture/system-flow-overview.md](docs/architecture/system-flow-overview.md).

## Tenant-hosted SDK (ADR-035)

Tenants can run their business handlers in **their own process / data center / K8s / VM**, talking to the platform only over **HTTP (`/internal/*`) + Kafka** — no platform database access, no platform code loaded, and **zero data leaves the tenant domain**. The platform is only the scheduling plane: `register → dispatch → claim → execute → report`.

| Language | Coordinates / package | Notes |
|---|---|---|
| Java | `io.github.pinpols.batch:batch-worker-sdk` | Zero-Spring core; optional `-spring-boot-starter` adapter (Boot 3.x / 4.x) |
| Python | `batch-worker-sdk` (import `batch_worker_sdk`) | 3.12+, async-only, pydantic v2 / httpx / aiokafka |
| Go / TypeScript / Rust | see [sdk/README.md](sdk/README.md) | Cross-language verified against the same contract fixtures as Java/Python |

Getting started and operations:

- [5-minute quickstart](docs/sdk/quickstart.md)
- [Onboarding journey from 0 to production](docs/sdk/onboarding-journey.md)
- [Per-tenant worker onboarding (API key / Kafka SASL / task-type registration)](docs/runbook/per-tenant-worker-onboarding.md)
- [Wire protocol (authoritative, HTTP + Kafka)](docs/sdk/wire-protocol.md)
- [SDK testkit](sdk/java/testkit/README.md): `FakeBatchPlatform` + `@BatchWorkerTest` for tenant handler tests

## Module structure

| Module | Port | Responsibility |
|---|---|---|
| `batch-common` | — | Shared enums, DTOs, Kafka message definitions, and runtime infrastructure |
| `batch-test-support` | — | Shared Testcontainers and ArchUnit support (test scope only) |
| `batch-trigger` | 18081 | Quartz JDBC clustered scheduling, manual triggers, misfire / readiness-defer handling |
| `batch-orchestrator` | 18082 | Single state host: DAG orchestration, sharding, routing, outbox |
| `batch-worker-core` | — | Worker registration, heartbeat, execution-adapter base |
| `batch-worker-import` | 18083 | Import pipeline: RECEIVE → PREPROCESS → PARSE → VALIDATE → LOAD → FEEDBACK |
| `batch-worker-export` | 18084 | Export pipeline: PREPARE → GENERATE → STORE → REGISTER → COMPLETE |
| `batch-worker-dispatch` | 18085 | Dispatch pipeline: PREPARE → DISPATCH → ACK → RETRY/COMPENSATE → COMPLETE |
| `batch-worker-process` | 18086 | Process pipeline: PREPARE → COMPUTE → VALIDATE → COMMIT → FEEDBACK (WAP mode + SQL transform plugins) |
| `batch-worker-atomic` | 18087 | Dedicated atomic-task worker (ADR-029): shell / SQL / stored-proc / HTTP executors, no file pipeline; dual-use (RCE-grade) capabilities isolated into least-privilege processes |
| `batch-console-api` | 18080 | Console REST API, audit, AI assistance |
| `sdk/java/core` | — | Tenant-hosted Worker SDK (core of ADR-035). Published as a jar with zero Spring dependencies; HTTP + Kafka protocol, handler runtime, 4-state governance. See [`sdk/java/core/README.md`](sdk/java/core/README.md) |
| `sdk/java/spring` | — | Optional Spring Boot adapter (Boot 3.x / 4.x); `@Component` auto-registers and `SmartLifecycle` manages start/stop. See [`sdk/java/spring/README.md`](sdk/java/spring/README.md) |
| `sdk/java/testkit` | — | SDK test suite: `FakeBatchPlatform` in-process fake + `@BatchWorkerTest` JUnit extension for tenant handler tests. Not for production. See [`sdk/java/testkit/README.md`](sdk/java/testkit/README.md) |
| `batch-e2e-tests` | — | End-to-end integration tests (embedded Orchestrator + Worker) |
| `security-scan` | — | Local/CI security-scan orchestration tooling (standalone, not in the root reactor) |
| `sdk/python` | — | Python SDK (ADR-035 cross-language peer implementation). Python 3.12+, async-only, pydantic v2 / httpx / aiokafka. Standalone toolchain (pip), not in the Maven reactor; cross-SDK contract drift is guarded by the parity lane. See [`sdk/python/README.md`](sdk/python/README.md) |
| `sdk/go` / `sdk/typescript` / `sdk/rust` | — | Cross-language SDKs as standalone toolchains (ADR-035 peers), sharing contract fixtures with Java/Python; language list, install and usage in [sdk/README.md](sdk/README.md) |

> The platform runtime is a fixed set of 10 logical modules, from `batch-common` to `batch-console-api` (including `batch-worker-atomic`). `batch-worker` is an aggregator module with 6 sub-modules: `core` / `import` / `export` / `process` / `dispatch` / `atomic` (the `batch-worker-*` rows above). The root Maven reactor currently has 10 module paths: 7 platform/test modules plus 3 Java SDK modules. The Go / Python / Rust / TypeScript SDKs, `load-tests`, and `security-scan` are standalone toolchains or separate reactors. See [`docs/architecture/project-structure.md`](docs/architecture/project-structure.md) before changing the layout.

## Tech stack

| Layer | Choice |
|---|---|
| Runtime | JDK 21 (LTS), Spring Boot 4.2.0 (Spring MVC) |
| Messaging | Apache Kafka (version managed by the Spring Boot BOM) |
| Database | PostgreSQL 17 (JSONB, TIMESTAMPTZ) with HikariCP |
| Cache / coordination | Valkey 8 (Redis protocol, Sentinel HA) via Spring Data Redis: query cache, session and token revocation, idempotency, token-bucket rate limiting; ShedLock distributed locks; in-process Caffeine |
| Object storage | S3-compatible storage (AWS SDK for Java v2; MinIO by default locally) |
| Scheduler | Quartz Scheduler + JDBC JobStore cluster |
| Security | Spring Security + OAuth2 / OIDC (Nimbus JOSE); JWT sessions, CSRF protection, menu-level RBAC |
| Resilience | Resilience4j (downstream circuit breaker and fallback) |
| Migrations | Flyway |
| ORM | MyBatis (`mapper` + XML; same set for config-time and runtime) |
| Observability | Micrometer + Prometheus metrics, OpenTelemetry (OTLP) to Tempo / Loki, Grafana dashboards |
| Multi-language SDK | Java / Python / TypeScript / Go / Rust (ADR-035, shared contract fixtures) |
| Console frontend | Vue 3 + TypeScript + Vite + Pinia + Element Plus (paired repo `../batch-console`) |
| Testing and load | JUnit 6, Testcontainers (PostgreSQL / Kafka / Redis), ArchUnit, Mockito / AssertJ, Gatling, Jazzer, PIT |
| Code formatting | Palantir Java Format 2.92.0: 120 columns, 4-space indent; enforced by Spotless (`spotless:check` / `spotless:apply`) |
| Build and deploy | Maven 3.9+ (Spotless / PMD / SpotBugs / JaCoCo / Enforcer), Docker Compose, Kubernetes + Helm |

## Quick start

### Requirements

- **JDK 21** (LTS; the main build uses `maven.compiler.release=21`, aligned to mainstream LTS in 2026-06 after dropping from 25; code uses only ≤21 features). CI and Docker base images use temurin 21, so local JDKs must match — 17 or lower will fail to compile because the platform uses record patterns, sequenced collections, and other 21 features.
- Docker (for local infrastructure)
- Maven 3.9+

### Environment variable files

The repo ships one environment template, [`.env.example`](.env.example). Copy it for local development:

```bash
cp .env.example .env.local
```

Do not commit environment files containing real credentials. Inject production secrets through a secrets manager or deployment platform rather than deploying directly from the template.

### Start local infrastructure

```bash
docker compose --env-file .env.local -f docker-compose.yml up -d
```

Local service ports:

| Service | Address |
|---|---|
| PostgreSQL | `localhost:15432` (user `batch_user`, password `batch_pass_123`) |
| Valkey (Redis-protocol compatible) | `localhost:16379` |
| Kafka | `localhost:19092` |
| Kafka UI | `http://localhost:18090` |
| MinIO API | `http://localhost:19000` (bucket: `batch-dev`) |
| MinIO Console | `http://localhost:19001` |

Prefer `mc` for object-storage troubleshooting; common commands are listed in [S3 object-storage backends](docs/runbook/object-storage-s3-backends.md#本地-minio-mc-常用命令).

### Build and lightweight gates

```bash
./mvnw -ntp -q compile
```

Local lightweight gate:

```bash
bash scripts/local/strict-verify.sh
```

CI-sync checks can be run independently:

```bash
bash scripts/python.sh scripts/ci/check-config-governance.py
bash scripts/python.sh scripts/ci/check-feature-switch-registry.py
bash scripts/python.sh scripts/ci/check-config-defaults-sync.py
bash scripts/python.sh scripts/ci/check-helm-env-sync.py
bash scripts/ci/check-sql-config-boundaries.sh
helm lint helm/batch-platform
```

### Run tests

```bash
# Unit tests
./mvnw -ntp -pl batch-common,batch-orchestrator test -Dgroups=\!e2e

# Integration tests (require Docker)
./mvnw -ntp -pl batch-orchestrator -am verify

# End-to-end tests
./mvnw -ntp -pl batch-e2e-tests -am verify -Dgroups=e2e
```

### Scheduled GitHub Actions validation

At 21:31 China Standard Time each day, the workflow checks for code/config changes on the default branch. If any are found, an ephemeral GitHub-hosted runner runs `sim-harness all` followed by the BE acceptance strict real-data verification. Changes limited to Markdown/RST documents, `LICENSE`, or `NOTICE` are skipped. This supplements, but does not replace, the PR Gate or post-merge Full CI; see the [CI runbook](docs/runbook/ci.md) for details and manual dispatch.

### Start the application container stack

```bash
./scripts/docker/up-apps.sh
```

Stop it with:

```bash
./scripts/docker/down-apps.sh
```

Switch environments:

```bash
COMPOSE_ENV_FILE=.env.test ./scripts/docker/up-apps.sh
```

```bash
COMPOSE_ENV_FILE=.env.prod ./scripts/docker/up-apps.sh
```

The control-plane capacity test uses a dedicated Trigger `benchmark` profile, so daily `local` settings are not mutated:

```bash
COMPOSE_BENCHMARK=1 ./scripts/docker/up-apps.sh trigger
```

`load-tests/scripts/run-p2-capacity-profile.sh` validates the profile, admission concurrency, and Hikari budget before running. Dry-run and capacity validation should proceed as “functional baseline → capacity ladder → failure recovery → mixed dry-run/formal load”; see [batch-day dry-run enhancement plan](docs/plans/batch-day-dry-run-enhancement-plan-2026-09-08.md), [testing index](docs/testing/README.md), and [go-live readiness](docs/runbook/go-live-readiness.md).

### Local development startup

The first time (or after code changes), build the local application modules:

```bash
bash scripts/local/build-apps.sh
```

Then start the local development environment:

```bash
bash scripts/local/start-all.sh
```

Stop the local Java processes:

```bash
bash scripts/local/stop-all.sh
```

Notes:
- `start-all.sh` starts only the base dependencies and local Java processes by default; it does not run a Maven build automatically
- For “build + start”, use `BUILD=1 bash scripts/local/start-all.sh`

### Console default login

- Login page: `/console-login.html`
- Default seed accounts:
  - `admin`
  - `auditor`
  - `config-admin`
- Login API: `POST /api/console/auth/login`
- The repo stores only password hashes, never plaintext
- After a successful login you receive a JWT; use `Authorization: Bearer <token>` for subsequent requests

### Config governance and feature switches

- Config classification and effective mode: [config governance](docs/runbook/config-governance.md) (`STATIC`, `DYNAMIC_DB`, `SECRET`, `RESTART_REQUIRED`)
- Machine-readable global switch registry: [feature-switch-registry.yml](docs/runbook/feature-switch-registry.yml); human-readable guide: [feature switches](docs/runbook/feature-switches.md)
- Helm deployments use ConfigMap / Secret checksums to roll pods when restart-required config changes
- Dynamic config publishing requires versioning, stale-version rejection, post-publish confirmation, and multi-instance consistency metrics; do not add `@RefreshScope` to ordinary properties casually

### Frontend console

The console frontend lives in the sibling repository `../batch-console`:

- API clients (axios wrappers, interceptors, SSE) live under `../batch-console/src/api`
- TypeScript types generated from this backend's OpenAPI live in `../batch-console/src/types/api.generated.ts`; regenerate them after changing any `/api/console/**` endpoint
- Local run instructions: [batch-console README](../batch-console/README.md)

### Observability stack

```bash
./scripts/docker/up-observability.sh
```

Stop it with:

```bash
./scripts/docker/down-observability.sh
```

Or use the shorter Make targets:

```bash
make observability-up
make observability-down
```

### System-test seed data

```bash
scripts/data/load-system-test-data.sh
```

Seed-data scripts live in `scripts/data/`; see [docs/testing/README.md](docs/testing/README.md) for the testing strategy.

## Architecture constraints

### Task main chain

```
DB (job_task: READY)
  → Outbox (outbox_event: NEW)
  → Kafka (batch.task.dispatch.{import|export|process|dispatch|atomic})
  → Worker CLAIM (job_task: RUNNING)
  → Worker EXECUTE
  → Worker REPORT (job_task: SUCCESS/FAILED)
  → Orchestrator aggregates (job_instance state advance)
```

**Key constraints:**
- The orchestrator is the single state host; workers must never write `job_instance` / `workflow_run` / `workflow_node_run` directly
- `outbox_event` must be written in the same transaction as the task state
- Workers must CLAIM before executing; bypassing is not allowed
- Kafka only drives the asynchronous flow; the database is the source of truth for business state

### Persistence-layer rules

- **MyBatis**: config, definition, runtime, and instance state, state transitions, and complex queries always go through `*Mapper` + `resources/mapper/*.xml` (see ADR-001)
- **Row-holder naming**: table row projections in `domain/entity` use the `*Entity` suffix (Java `record` or `@Data` class, per module convention); do **not** introduce a separate `*Record` suffix to distinguish "config-time" types
- **Forbidden**: `spring-boot-starter-data-jdbc`, `@EnableJdbcRepositories`, `CrudRepository`, and dual entry points (Repository + Mapper) over the same table / write path
- **`JdbcTemplate`**: only for locking and very thin supporting queries, not as the default business CRUD mechanism

### Database boundaries

| Database | Schema | Purpose |
|---|---|---|
| `batch_platform` | `batch`, `quartz` | Platform metadata, runtime state, orchestration state |
| `batch_business` | `biz` | Business import/export target tables |

## Testing strategy

Testing is organized in three layers; see [docs/testing/full-project-test-plan.md](docs/testing/full-project-test-plan.md):

| Layer | Framework | Scope |
|---|---|---|
| Unit | JUnit 6 + Mockito | Domain logic, state machines, routing strategies |
| Integration | Spring Boot Test + Testcontainers | Mappers, repositories, services against real DB/Kafka |
| End-to-end | Awaitility + embedded apps | Full Kafka main chain (IMPORT/EXPORT/DISPATCH) |

Integration and end-to-end tests start PostgreSQL 17 and Apache Kafka automatically via Testcontainers; no preinstalled local services are needed.

## Documentation index

> Note: the detailed docs are currently written in Chinese; this index mirrors the Chinese README.

| Document | Description |
|---|---|
| [Documentation governance](docs/standards/document-governance.md) | Documentation index, lifecycle status, backlog, archival, and drift checks |
| [Operations runbooks](docs/runbook/README.md) | Deployment, capacity, rollout, observability, incident response, and configuration governance |
| [Design docs index](docs/design/README.md) | Entry point for system design docs: data model, flows, interfaces, and topic designs |
| [Project structure](docs/architecture/project-structure.md) | Current Maven reactor, platform runtime modules, SDK and docs/scripts boundaries |
| [SDK home](sdk/README.md) | Tenant-hosted Worker SDK usage guide (language choice / install / run / test / troubleshooting), with the [docs/sdk index](docs/sdk/README.md) |
| [Architecture docs index](docs/architecture/README.md) | System flows, module communication, extensibility assessments, and ADR decisions (recommended reading order) |
| [AGENTS.md](AGENTS.md) | Engineering baseline constraints for AI-assisted development |
| [LICENSE](LICENSE) | Apache-2.0 license |
| [NOTICE](NOTICE) | Third-party notices and compliance entry point |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Contribution and commit conventions |
| [SECURITY.md](SECURITY.md) | Security vulnerability reporting |
| [CHANGELOG.md](CHANGELOG.md) | Version change history |
| [Testing docs index](docs/testing/README.md) | Test plans, coverage matrix, gate rules, and report entry point |
| [API docs index](docs/api/README.md) | Console API protocol, OpenAPI, and integration guide |
| [Plans index](docs/plans/README.md) | Engineering borrowings, Spring Boot engineering patterns, and capability benchmarks |
| [Config governance](docs/runbook/config-governance.md) | Config classification, dynamic config versions, publish confirmation, checksum rollouts, and consistency metrics |
| [Local development](docs/runbook/local-development.md) | Environment setup, debugging, and common issues |
| [CI system](docs/runbook/ci.md) | PR / full-ci / staging gate pipelines |
| [Security scanning](docs/runbook/security-scan.md) | Local vulnerability checks: secrets, dependencies, SAST, images, ZAP |
| [SonarQube scan & quality gate](docs/runbook/sonar.md) | Local one-click Sonar scan, report reading, and CI quality-gate setup |
| [Feature switches](docs/runbook/feature-switches.md) | Cross-module switch registry, config injection, canary and rollback |
| [Observability stack](docs/runbook/observability-stack.md) | Prometheus / Loki / Tempo / OTel deployment and troubleshooting |
| [Ops playbooks](docs/runbook/playbooks/README.md) | On-call runbooks: detect → diagnose → recover |
| [Docker deployment](docs/runbook/docker-deployment.md) | Containerized deployment guide |
| [Go-live readiness](docs/runbook/go-live-readiness.md) | Backend delivery completeness checklist for go-live |
| [Code size stats](docs/stats/README.md) | Measurement methodology and latest snapshot |
| [Console sidebar menu tree](docs/design/console-sidebar-menu-tree.md) | Frontend sidebar grouping, page-visible roles, and operation permission boundaries |
| [Observability Docker environment](deploy/docker/observability/README.md) | Standalone startup and management for Prometheus / Exporter / OTel Collector / Tempo / Loki / Grafana |
| [Runtime communication](docs/architecture/runtime-module-communication.md) | Inter-module message protocols and interface specs |
| [Worker checkpoint how-to](docs/runbook/platform-worker-checkpoint-howto.md) | Checkpoint resume semantics and operational notes |
| [Current architecture facts](docs/architecture/architecture-truth.md) | Architecture facts and authoritative documentation |
| [Default runtime parameters](docs/design/runtime-default-parameters.md) | Default scheduler, worker, outbox, and other parameters |
| [Flyway migrations](db/migration) | Database migration scripts |

## Contributing

This repository contains the scheduling control plane, five Worker types, database migrations, five language SDKs, deployment assets, and operational tooling. Before editing, identify the owning boundary and the contracts that must move with it:

| Change | Primary location | Required checks |
|---|---|---|
| Console APIs and administration | `batch-console-api`, `docs/api/` | OpenAPI, authorization, tenant isolation, error codes, and generated types and callers in the paired frontend |
| Scheduling, state machines, and compensation | `batch-trigger`, `batch-orchestrator` | Transactions, Outbox, CAS, idempotency, retries, business calendars, and recovery |
| Worker execution | `batch-worker/*` | Claim/report, leases, cancellation, checkpoints, resource isolation, and failure recovery |
| Database and persistence | `db/migration`, Mapper XML | Add Flyway migrations only; review locking, constraints, RLS, partitioning, archival, and rollback risk |
| Five language SDKs | `sdk/`, shared fixtures | Wire contracts, constants, lifecycle behavior, and Java/Python/Go/TypeScript/Rust parity |
| Deployment and operations | `deploy/`, `helm/`, Compose, `scripts/` | Configuration sources, secrets, environment variables, production overlays, runbooks, and failure exit codes |
| Documentation and releases | `README*`, `docs/`, `CHANGELOG.md` | Update authoritative docs, indexes, and records for user, deployment, contract, or security changes |

Recommended workflow:

1. Create a short-lived `feature/*` or `fix/*` branch from the latest `main`, and keep each PR focused on one clear intent.
2. Read [AGENTS.md](AGENTS.md), the [engineering baseline](docs/agent-baseline.md), and the affected module README before editing; do not bypass boundaries by copying logic across modules.
3. Add unit, integration, or end-to-end verification in proportion to risk. Use `-am` for multi-module Maven commands, and report real-service, simulation, and performance evidence separately from static gates.
4. Run `bash scripts/local/pre-commit-checks.sh` before committing. Use `make ci-pr` for PR-level checks and `make ci` for broader regression coverage.
5. In the PR, document behavior, contract, authorization, tenant, database, configuration, deployment, and rollback impact, and distinguish completed, skipped, and unrun verification.

See [CONTRIBUTING.md](CONTRIBUTING.md) for the complete development, validation, and Pull Request rules. Report security issues privately through [SECURITY.md](SECURITY.md); do not disclose credentials, real tenant data, or exploitable vulnerabilities in public issues or PRs.
