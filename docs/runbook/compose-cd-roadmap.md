# 前后端持续部署路线：Compose CD → Kubernetes GitOps

> 状态：前后端 digest 构建、统一 release manifest、手动 staging CD、production 晋级与独立回滚工作流均已实现；staging / production 主机与 GitHub Environments 仍待外部环境接入
> 适用仓库：file-batch-system + batch-console
> 决策：当前优先 Docker Compose CD；Helm / Kubernetes / Argo CD 保留为后续高可用路线。

## 1. 决策

当前已有 GitHub Actions、GHCR、后端 deploy/docker/compose/app.deploy.yml、前端 docker-compose.deploy.yml、健康检查、前端真实 staging E2E/Lighthouse，以及后端 Helm/HA 资产。

现阶段目标环境仍以裸 Linux / 单机或少量节点为主。直接引入 Kubernetes + Argo CD 会同时增加集群、Ingress、Secret、GitOps 仓库、Argo Application 和有状态组件运维成本。因此采用两阶段路线。

## 2. Phase 1：Compose CD

目标链路：

    GitHub Actions
      -> 构建前后端镜像
      -> 推送 GHCR，记录 immutable digest
      -> staging 自动 SSH + Compose 部署
      -> 健康检查 + Git SHA/digest 校验 + E2E
      -> 失败恢复上一稳定 release set
      -> production Environment 人工审批
      -> SSH + Compose 晋级同一组 digest
      -> 失败回滚上一组 digest

核心原则：

1. Build once, promote many：staging 与 production 使用同一镜像 digest，production 不重新构建。
2. digest 是部署事实：sha-<commit> 可保留为可读标签，但禁止依赖 latest。
3. 前后端作为一个 release set 晋级，不分别选择“最新镜像”。
4. staging 自动，production 使用 GitHub Environment approval。
5. 部署机只 pull/up，不 clone 源码，不 Maven/npm build。
6. 发布前保存上一稳定 release set；健康、版本或关键 smoke 失败时恢复。
7. SSH、registry、测试账号等凭据只进入 GitHub Environment/Secrets 或服务器本地 secret。

当前 `.github/workflows/compose-cd.yml` 只允许从后端 `main` 手动触发，前端提交必须是前端 `main`
可达的完整 SHA。默认只构建并上传 release bundle；显式启用 `deploy_staging` 后才连接 staging。
生产晋级由 `.github/workflows/compose-cd-production.yml` 承接，严格校验来源 `staging_run_id` 必须为 `main` 上已通过部署、smoke、E2E 与 Lighthouse 的 `compose-cd.yml` 运行，消费同一不可变 bundle（不重新构建）并经 `production` Environment 人工审批后晋级。
独立回滚由 `.github/workflows/compose-cd-rollback.yml` 承接，要求输入确认短语 `ROLLBACK <env>` 并确认镜像回滚不撤销 Flyway 迁移。上述工作流在 GitHub Environments 与目标主机接入前不会触发实际部署。

## 3. 统一 release manifest

一次平台发布至少记录：

    releaseId: <id>
    frontend: ghcr.io/pinpols/batch-console@sha256:...
    console-api: ghcr.io/pinpols/console-api@sha256:...
    trigger: ghcr.io/pinpols/trigger@sha256:...
    orchestrator: ghcr.io/pinpols/orchestrator@sha256:...
    worker-import: ghcr.io/pinpols/worker-import@sha256:...
    worker-export: ghcr.io/pinpols/worker-export@sha256:...
    worker-process: ghcr.io/pinpols/worker-process@sha256:...
    worker-dispatch: ghcr.io/pinpols/worker-dispatch@sha256:...
    worker-atomic: ghcr.io/pinpols/worker-atomic@sha256:...

还应记录前后端 Git SHA、staging 验收结果、production 审批/部署结果和上一稳定 release set。

## 4. Compose 部署边界

后端复用 `deploy/docker/compose/app.yml`、`app.deploy.yml` 和外部依赖 overlay；前端复用
`batch-console/docker-compose.yml` 与 `docker-compose.deploy.yml`。部署 bundle 只带 Compose 定义、
manifest 与部署脚本，不包含源码或构建工具链；部署机不构建镜像。

当前 Compose 主要以 IMAGE_TAG 选择镜像。实施 CD 时需要支持由 release manifest 注入不可变 digest。统一 Git SHA 可以继续作为展示标签，但运行容器必须能反查 RepoDigest 并与 manifest 一致。

数据库迁移是特殊边界：Flyway 不可逆迁移时，镜像回滚不等于数据库回滚。涉及 schema 的 release 必须说明 backward compatibility、备份和恢复方案。

## 5. staging 验收

staging 自动部署后至少执行：

- Compose 服务 healthy/ready；
- Console API、Trigger、Orchestrator 关键健康检查；
- 前端 /healthz；
- 前端 /version.json Git SHA 校验；
- 容器 RepoDigests 与 release manifest 校验；
- 后端 smoke / staging live smoke；
- 前端现有真实 Playwright、视觉回归和 Lighthouse；
- 任一关键 gate 失败：该 release set 不可晋级，并恢复上一稳定 release set。

## 6. production 与回滚

production 晋级由 `.github/workflows/compose-cd-production.yml` 实现，绑定 GitHub `production` Environment 并要求人工审批与 `confirm_db_compatibility=true`：

1. **来源强校验**：校验 `staging_run_id` 为 `main` 上已成功完成的 `compose-cd.yml`，且 `Deploy / 05 deploy staging`、`Deploy / 06 staging smoke`、`Deploy / 07 staging E2E`、`Deploy / 08 staging Lighthouse` 全部 `success`；
2. **不可变消费**：直接下载该 staging 运行上传的 `platform-release-<release_id>` artifact，并用 `release_manifest.py validate` 校验 schema 与 `releaseId`，严禁在生产晋级时重构建或拉取 `latest`；
3. **部署与校验**：经 `production` Environment 审批后，通过 pinned `known_hosts` SSH 上传 bundle 并调用 `compose-release.sh deploy <manifest> production`（自动保存 `previous.json`、拉取 digest、启动并校验容器 `RepoDigests`），随后执行 `PRODUCTION_URL` 的 `/healthz`、`/version.json` SHA 与安全响应头校验；
4. **失败回滚与独立回滚**：生产 smoke 失败时自动执行 `compose-release.sh rollback production` 恢复 `previous.json`；人工应急回滚走 `.github/workflows/compose-cd-rollback.yml`（需输入 `ROLLBACK <env>` 并确认 Flyway 不可逆边界）。镜像回滚不撤销已应用的 Flyway 迁移或外部副作用，涉及 schema 变更的发布必须保持 N/N-1 向后兼容并提前备份。

## 7. Phase 2：Kubernetes + Helm + GitOps

进入条件：

- 需要多节点/跨故障域；
- Compose 恢复时间无法满足 SLA；
- 需要标准滚动升级、自动重调度、HPA/KEDA；
- PostgreSQL/Kafka/Redis/MinIO 正式进入 HA；
- 已具备稳定 Kubernetes/SRE 运维能力。

目标链路：

    GitHub Actions
      -> push immutable images
      -> 更新独立 deployment/ops repo 的 digest
      -> Argo CD sync staging
      -> staging 验收
      -> production promotion PR / approval
      -> Argo CD sync production

Phase 2 继续复用 Phase 1 的 build-once、digest 晋级、release set、staging 验收和 production 审批语义。现有 helm/batch-platform 与 deploy/ha 继续维护和静态验证，但 Phase 1 不把 Argo CD 当生产 CD 前置条件。

## 8. 待办

### P0：Compose CD 最小闭环

- [x] 后端 `docker-image-build` 在 `publish=true` 时推送 SHA 镜像，并输出每个模块 immutable digest 的 backend image set。
- [x] 前端 `build-image` 可作为 reusable workflow 调用并返回 frontend immutable digest。
- [x] 定义统一 release manifest schema、示例、校验器，以及部署机 manifest retention / JSONL 审计方式。
- [ ] 建立 staging / production GitHub Environments；production 开人工审批。
- [ ] 配置 staging/prod SSH host、user、key、known_hosts，禁止关闭 host key 校验。
- [x] Linux deploy 脚本纳入前端服务：precheck → pull → up → health → 前后端 image digest verify。
- [x] staging 手动 CD：制品构建后可选择 SSH + Compose 部署；主机与环境仍需配置。
- [x] staging 部署后检查 frontend health/version，运行前端 Playwright、视觉、跨浏览器 smoke 与 Lighthouse。
- [ ] 环境配置完成并至少成功演练一次后，再决定是否将 staging 部署改为 main 合并后自动触发。
- [x] 保存上一 stable manifest，实现失败自动回滚。
- [x] production 晋级工作流（`.github/workflows/compose-cd-production.yml`）只允许晋级 staging 已通过的同一 release set，并含生产 smoke 与失败自动回滚。
- [x] 独立受控回滚工作流（`.github/workflows/compose-cd-rollback.yml`），含二次确认短语、Flyway 不可逆声明与回滚后健康/版本校验。
- [ ] 在真实 `production` Environment 与主机接入后完成首次晋级与回滚演练。
- [x] Actions Summary 记录 release id、前后端 SHA 与前端 digest；部署结果由 workflow/job 状态和远端 JSONL 审计记录。

### P1：可靠性与安全

- [ ] SSH 最小权限部署用户。
- [ ] GHCR 生产凭据只需 pull。
- [x] 部署机同一环境进程锁；GitHub staging workflow 使用固定 concurrency group。
- [x] 部署超时、失败日志与容器状态快照。
- [ ] Flyway 向前兼容/不可逆迁移回滚规则。
- [x] 最近 N 个已验证 release set retention。
- [ ] 演练前端失败、单后端模块失败、健康失败、SSH 中断、pull 失败。
- [ ] break-glass 手工发布/回滚 runbook。

#### 首次接入 staging 前的外部配置

在后端仓库创建 GitHub Environment `staging`，配置：

| 类型 | 名称 | 用途 |
|---|---|---|
| Secret | `DEPLOY_SSH_HOST` / `DEPLOY_SSH_PORT` / `DEPLOY_SSH_USER` | staging SSH endpoint 与专用低权限用户 |
| Secret | `DEPLOY_SSH_PRIVATE_KEY` | 仅允许写入 release 目录并调用 Docker Compose 的部署密钥 |
| Secret | `DEPLOY_SSH_KNOWN_HOSTS` | 预先核验并固定的主机公钥；workflow 严格启用 host key 校验 |
| Secret | `STAGING_E2E_USERNAME` / `STAGING_E2E_PASSWORD` | staging Playwright 专用测试账号 |
| Variable | `DEPLOY_ROOT` | staging 主机专用、由部署用户持有的绝对目录 |
| Variable | `DEPLOY_ENV_FILE` | 主机上权限受限的外部依赖/运行密钥 env 文件绝对路径 |
| Variable | `STAGING_URL` | staging 对外 HTTPS 地址 |

主机还必须预先创建 `APP_EXTERNAL_NETWORK` 对应 Docker 网络、配置可拉取 GHCR 镜像的只读凭据，
安装支持 `!reset` 的 Docker Compose v2.24+，并由部署用户可读运行 env 文件、可写 `DEPLOY_ROOT`、
可访问 Docker daemon。`DEPLOY_ENV_FILE` 中需有 `IMAGE_TAG`、`APP_EXTERNAL_NETWORK`、
`BACKEND_UPSTREAM_HOST=console-api:18080` 和后端外部依赖/服务密钥。不得将这些值提交到仓库或
通过 Actions 日志打印。前端 GHCR package 必须授权后端仓库的 workflow token 写入权限。

staging 必须先有一个已验证的 `stable.json` 基线 release；首个基线尚不存在时，失败无法自动回滚到旧版本，
不能把首次安装当作回滚演练。首轮应先人工部署并验证基线，再通过 CD 演练失败回滚和再次部署。
production Environment、人工审批、仅晋级
staging 已验收 manifest 的 workflow 仍是独立待办。

### P2：GitOps / HA

- [x] Helm lint、生产 values、安全和配置漂移门禁已由 `run-full-regression.sh`、PR Gate 和 Full Gate 持续守护。
- [ ] 完成 deploy/ha 对应 PG/Kafka/Redis/MinIO 的真实故障演练。
- [ ] 明确 K8s 节点、故障域、StorageClass、Ingress、Secret 管理。
- [ ] 建立独立 deployment/ops repo 后再引入 Argo CD。
- [ ] staging 先 GitOps 化，稳定后迁 production。
- [ ] 过渡期保留 Compose CD 作为受控回退路径。

## 9. 当前不做

- 不为了 CD 单独引入 Kubernetes。
- 不在 production 重新构建。
- 不用 latest 晋级。
- 不让 staging/prod 各自取“最新”前后端镜像。
- 不通过 SSH 在服务器源码构建。
- 不把已有 Argo/Helm 骨架描述成已落地 GitOps。

## 10. Phase 1 完成标准

1. 前后端镜像均有不可变 digest。
2. staging 可无人值守部署指定 release set。
3. staging 能验证健康、版本/digest 和真实 E2E。
4. production 必须人工批准，只晋级 staging 已通过的同一 release set。
5. 任一部署失败可恢复上一稳定 release set，并产生审计结果。
6. 部署机无需源码构建工具链。
7. GitHub run 可追溯 commit、image digest、环境和结果。


## 11. 当前推荐生产架构：两节点 Compose

当前阶段的生产基线不是把所有组件永久塞进一台主机，而是优先采用“应用节点 + 基础设施节点”两节点 Compose。开发、Demo 和低成本验证仍允许单机。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  USER(["用户 / 运维"]):::entry --> EDGE["HTTPS / Nginx"]:::entry
  subgraph APP["当前基线：App Node / Compose"]
    direction TB
    FE["batch-console"]:::entry
    API["console-api"]:::control
    TR["Trigger"]:::control
    OR["Orchestrator"]:::control
    FILE["文件 Worker 池<br/>import / export / process / dispatch"]:::worker
    ATOMIC["Atomic Worker<br/>独立权限边界"]:::worker
  end
  subgraph INFRA["Infra Node / 私网访问"]
    direction TB
    subgraph KAFKA["同一 Kafka 集群"]
      direction TB
      LAUNCH{{"触发请求通道"}}:::mq
      TASK{{"任务派单通道"}}:::mq
    end
    PG[("PostgreSQL")]:::store
    CACHE[("Valkey")]:::store
    OBJ[("MinIO / S3")]:::store
  end
  EDGE --> FE
  EDGE --> API
  API --> TR
  API --> OR
  FILE -->|"HTTP claim / report"| OR
  ATOMIC -->|"HTTP claim / report"| OR
  TR -->|"生产"| LAUNCH
  OR -->|"消费"| LAUNCH
  OR -->|"生产"| TASK
  FILE -->|"消费"| TASK
  ATOMIC -->|"消费"| TASK
  API --> PG
  TR --> PG
  OR --> PG
  OR --> CACHE
  FILE --> OBJ
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

建议起步规格：

| 节点 / 环境 | CPU | 内存 | 磁盘 | 定位 |
|---|---:|---:|---:|---|
| Dev / Demo 单机 | 4C | 16 GB | 100 GB SSD | 全栈 Compose，功能验证 |
| Staging | 8C | 32 GB | 200 GB+ SSD | 完整发布验收、E2E、容量基线 |
| Production App Node | 8C 起 | 32 GB 起 | 100–200 GB SSD | Nginx、前端、控制面、Worker |
| Production Infra Node | 16C 起 | 64 GB 起 | 500 GB–1 TB NVMe | PostgreSQL、Kafka、Valkey、MinIO |

这些是**起步规格，不是容量承诺**。最终规格必须用仓库现有 load-tests、capacity profile、Worker throughput、Kafka lag、PostgreSQL TPS/IO、MinIO 吞吐和 JVM RSS 数据校准。基础设施节点优先保证 NVMe IOPS、容量和备份，不以堆 CPU 替代磁盘设计。

扩容顺序优先是：增加/拆分 Worker → 增加 App Node → 将 PostgreSQL / Kafka / MinIO 从共享 Infra Node 拆出 → 满足 HA 进入条件后迁 Kubernetes。

## 12. 最终目标生产架构：Kubernetes + GitOps + 基础设施 HA

最终目标不是“把 Compose 原样搬进 Kubernetes”，而是让无状态控制面和 Worker 由 Kubernetes 调度，有状态基础设施按各自 HA 模型运行，并由 GitOps 管理环境期望状态。

**目标运行拓扑：Kubernetes 与 HA 数据平面**

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB

  USER(["用户 / 运维"]):::entry
  ING["LB / Ingress / TLS"]
  subgraph K8S["目标：Kubernetes / 多故障域"]
    FE["batch-console × N"]:::entry
    subgraph CTRL["控制面"]
      direction LR
      API["console-api × N"]:::control
      TR["Trigger × N"]:::control
      OR["Orchestrator × N"]:::control
    end
    subgraph EXEC["执行面"]
      direction LR
      FILE["文件 Worker 池 × N"]:::worker
      ATOMIC["Atomic Worker × N<br/>独立权限 / NetworkPolicy"]:::worker
    end
  end
  subgraph KF["Kafka HA"]
    direction LR
    LAUNCH{{"触发通道"}}:::mq
    TASK{{"派单通道"}}:::mq
  end
  subgraph DATA["目标：HA 数据平面"]
    direction LR
    PG[("PgBouncer / PostgreSQL HA<br/>备份 / PITR")]:::store
    CACHE[("Valkey / Redis HA")]:::store
    OBJ[("分布式 S3")]:::store
  end
  USER --> ING
  ING --> FE
  ING --> API
  API --> TR
  API --> OR
  TR --> LAUNCH
  LAUNCH --> OR
  OR --> TASK
  TASK --> EXEC
  EXEC -->|"claim / report"| OR
  CTRL --> PG
  API --> CACHE
  OR --> CACHE
  FILE --> OBJ
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

交付与观测链路单独成图：镜像与期望状态经 GitOps 同步到上面的 Kubernetes 工作负载，观测覆盖工作负载与数据平面。

**目标交付链路：GitOps 与可观测体系**

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR

  CI["GitHub Actions"]
  REG[("GHCR<br/>不可变镜像 digest")]:::store
  OPS["Ops Repo<br/>staging / production 期望状态"]
  ARGO["Argo CD"]
  K8S["Kubernetes 工作负载"]:::control
  DATA[("HA 数据平面")]:::store
  OBS["指标 / 日志 / 链路"]:::ext
  CI --> REG
  CI --> OPS
  OPS --> ARGO
  ARGO -. "同步声明" .-> K8S
  REG -. "按 digest 拉取" .-> K8S
  OBS -. "观测" .-> K8S
  OBS -. "观测" .-> DATA
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

目标职责边界：

- **Ingress / Frontend**：唯一公网入口；内部控制面和基础设施端口不直接暴露公网。
- **Console / Trigger / Orchestrator**：无状态或可协调的控制面，多副本滚动升级。
- **Worker Pools**：按 IMPORT / EXPORT / PROCESS / DISPATCH / ATOMIC 独立资源池扩缩容；Atomic 保持独立权限和网络隔离。
- **PostgreSQL**：HA + PgBouncer + 备份/PITR；是否进一步采用分布式 PostgreSQL 必须由容量 benchmark 触发，而不是目标架构默认要求。
- **Kafka**：KRaft 3 broker 起步，生产 topic 按 RF=3 / min.insync.replicas=2。
- **Valkey/Redis**：按缓存、锁、quota 的可用性语义设计 HA；不能把所有场景当作可无条件 fail-open。
- **对象存储**：分布式 S3 兼容存储，批处理文件与 AI 附件保持权限/生命周期隔离。
- **Observability**：指标、trace、日志和告警覆盖应用与数据平面。
- **GitOps**：Argo CD 只部署已经构建并通过治理的 immutable digest；不在集群内构建应用。

## 13. 目标生产发布拓扑（规划）

下图表示目标发布流程，不代表当前 staging 主机已接入或 production 晋级已实现；具体阶段状态以本文开头和实际工作流为准。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB

  MAIN(["main"]):::entry
  BUILD["CI / 构建"]
  MAN[("Release Manifest<br/>FE + 全部 BE 镜像 digest")]:::store
  subgraph STAGING["Staging"]
    direction TB
    STG["部署 staging<br/>验证：健康 / 版本 / digest<br/>BE Smoke / FE E2E / Lighthouse"]
    VERIFY{"验证通过？"}
    STG --> VERIFY
  end
  subgraph PRODUCTION["Production"]
    direction TB
    APPROVE["Production Approval"]
    PROD["生产部署<br/>同一 release set"]
    CHECK{"部署后验证"}
    APPROVE --> PROD
    PROD --> CHECK
  end
  STOP["停止晋级<br/>恢复或修复 staging"]:::fail
  STABLE["记录稳定版本"]:::ok
  ROLLBACK["回滚上一个稳定 release set"]:::fail
  COMPOSE["SSH + Compose"]:::ext
  GITOPS["Ops Repo + Argo CD"]:::ext
  MAIN --> BUILD
  BUILD --> MAN
  MAN --> STAGING
  VERIFY -->|"失败"| STOP
  VERIFY -->|"通过"| PRODUCTION
  CHECK -->|"通过"| STABLE
  CHECK -->|"失败"| ROLLBACK
  MAN -. "阶段 1 执行器" .-> COMPOSE
  MAN -. "阶段 2 执行器" .-> GITOPS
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

这里的长期稳定契约是 Release Manifest，而不是 Compose 或 Argo CD 本身。Phase 1 和 Phase 2 只替换部署执行器，因此当前 Compose CD 的投入可以直接迁移到最终 GitOps 架构。

## 14. 从当前到最终目标的演进

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  DEV["开发 / Demo<br/>单机 Compose"]:::entry --> BASE["当前基线<br/>App Node + Infra Node<br/>Actions / GHCR / SSH Compose"]:::control
  BASE -->|"容量增长"| SPLIT["Compose 横向拆分<br/>按压力拆 Worker 与数据服务"]:::control
  SPLIT -->|"HA / SLA / 运维条件满足"| TARGET["目标生产形态<br/>Kubernetes / Helm / Argo CD<br/>应用与数据平面 HA"]:::control

  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
```

进入最终架构必须由 SLA、故障域、多节点、自动恢复、滚动升级、弹性或容量需求触发；不能只因为 Helm 文件已经存在就提前迁移。

## 15. 平台级落地待办同步原则

本路线中的 P0/P1/P2 是 CD / 部署领域的权威待办。平台总待办应引用本文件，而不是复制第二份逐项清单。实施 PR 完成某项时同时更新这里的 checkbox 和对应验收证据；硬件规格在完成真实容量测试后按实测结果调整。
