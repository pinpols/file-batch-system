# Docker Compose 部署基线

仓库提供以下 Compose 资产：

- `docker-compose.yml`：本地基础依赖
- `deploy/docker/compose/app.yml`：应用容器部署
- `deploy/docker/compose/observability.yml`：可选观测栈叠加层

该 Compose 全栈定义面向本地开发和隔离测试，不是生产拓扑模板。需要部署到非本机 Docker 网络时，必须显式覆盖外部数据库、Kafka、Valkey、对象存储和服务间地址；生产 Kubernetes 部署使用 Helm 基础 chart、`helm/values-prod.yaml` 安全策略和站点私有 values，不要把仓库中的本地服务名当作生产地址。

## 本地 Compose 配置视图

下图对应仓库中的基础 Compose 与 `app.yml` 组合，是本地开发和隔离测试的**配置示意**，不表示当前机器已启动全部服务。`apps` profile 控制应用容器，`replica` profile 提供可选副本；默认 `scripts/docker/up-apps.sh` 会选择两者。前端、观测栈及其他 HA 叠加层分别配置，不由下图推断已启动。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":45,"rankSpacing":55}}}%%
flowchart LR
  H(["本机访问方<br/>单独启动的前端"]):::entry
  subgraph NET["本地 Compose 网络"]
    A["应用容器 · apps profile<br/>Console API / Trigger / Orchestrator<br/>五类 Worker"]:::control
    subgraph DEPS["基础依赖"]
      direction TB
      PG[("PostgreSQL primary<br/>平台库 / 业务库")]:::store
      RE[("PostgreSQL replica")]:::store
      K{{"Kafka"}}:::mq
      V[("Valkey")]:::store
      S[("MinIO")]:::store
    end
  end
  H -->|"默认回环地址"| A
  A -->|"按配置访问"| PG
  A --> K
  A --> V
  A --> S
  PG -. "replica profile" .-> RE
  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
  classDef lib fill:#64748b14,stroke:#64748b,stroke-width:1.2px
```

图中应用容器为汇总展示，连线表示按各服务职责和配置访问，不表示每个服务都访问全部依赖；具体通信见[模块结构与运行链路](../architecture/project-structure.md)。图中平台库与业务库是不同数据库；本地默认地址可指向同一 PostgreSQL 服务，不代表生产也必须共用实例。部署 overlay 的镜像来源、外部依赖与网络见本文后续章节；Helm 及未来发布路线与此视图分开。

建议按环境选择对应的 env 文件：

- `.env.local`：本地开发
- `.env.test`：测试环境
- 生产环境：由发布/密钥系统维护的站点专属 env 文件，不提交真实域名、账号或拓扑到仓库

## 环境标识与 Compose 项目名

- 普通本地 Docker 栈固定使用 Compose 项目名 `batch-platform`，网络名为
  `batch-platform_batch-network`。
- `be-acceptance` 是验收脚本和日志的运行标识，不是普通本地 Docker 栈的项目名。
- Docker 观测标签由 `DEPLOYMENT_ENVIRONMENT` 注入，本地默认值为 `local`；生产 Helm
  部署必须叠加 `helm/values-prod.yaml` 与站点私有 values，并显式设置生产环境标识。
- `COMPOSE_PROJECT_NAME` 仍可由压测或隔离环境显式覆盖，但不同工作树不能共用固定的
  `batch-*` 容器名；切换工作树前应先停止上一套栈。

## 应用容器停机宽限

`deploy/docker/compose/app.yml` 的 8 个应用服务（Console API、Trigger、Orchestrator 和五类 Worker）共用 `stop_grace_period`，默认 `300s`。在所选 env 文件中设置 `BATCH_APP_STOP_GRACE_PERIOD` 可覆盖，例如 `600s` 或 `10m`；该配置由 Compose 消费，修改后需重新创建应用容器才生效；仅重启已有容器不会更新其停止宽限。

该值是发送停止信号后允许进程退出的最长等待时间，进程提前退出不会等待满额。它不改变 Worker 默认 120 秒的排空上限，也不改变 Spring 每个关闭阶段的超时。提高应用内部超时、切换 profile 或引入更长的关闭阶段时，应按总关闭耗时增加此值；命令行显式指定更短的 `stop --timeout` 会覆盖服务宽限。部署 overlay 继承此配置，Helm 停机配置仍按各组件维护。

本地裸 JVM 的 `scripts/local/stop-all.sh` 保留开发便利例外：默认每阶段等待 30 秒后强制结束残留进程，可用 `STOP_WAIT_SEC` 覆盖。该例外不代表长任务的完整优雅停机保障。

## 构建应用镜像

```bash
./scripts/docker/build-apps.sh
```

默认会启用 `DOCKER_BUILDKIT=1` 和 `COMPOSE_DOCKER_CLI_BUILD=1`。
如需切换本地/测试输入，可在执行前指定 `COMPOSE_ENV_FILE=.env.test`。不要将本地全栈 Compose 当作生产部署入口；仓库不提供可直接用于生产的 `.env.prod`。

## 启动完整容器栈

```bash
./scripts/docker/up-apps.sh
```

这会启动：

- PostgreSQL
- Kafka
- Kafka UI
- MinIO
- Redis
- `batch-trigger`
- `batch-orchestrator`
- `batch-worker-import`
- `batch-worker-export`
- `batch-worker-process`
- `batch-worker-dispatch`
- `batch-worker-atomic`
- `batch-console-api`

默认宿主机端口：

| 服务 | 地址 |
|---|---|
| console-api | `http://localhost:18080` |
| Kafka broker | `localhost:19092` |
| Kafka UI | `http://localhost:18090` |
| MinIO API | `http://localhost:19000` |
| MinIO Console | `http://localhost:19001` |

Compose 应用服务（Console API、Trigger、Orchestrator 与五类 Worker）默认只绑定 `127.0.0.1`，用于防止内部 API 暴露到外部网卡。需要远程访问时，设置 `APP_BIND_IP=0.0.0.0`，并在主机防火墙限制来源地址；内部接口仍要求服务间凭据。PostgreSQL、Kafka、MinIO、Valkey 等基础设施端口由各自端口变量控制，按本地联调需要单独开放。

## MinIO 卷与运行身份

前后端应用的 `batch:batch`（10001:10001）和 MinIO 的 1001:1001 是版本化的镜像与卷权限契约，不提供单独的运行时 UID/GID 覆盖变量。调整身份时必须一起重建镜像、修改 Compose/Helm、停机处理已有卷所有权并重新验收；仅覆盖 `user` 会导致权限不一致。

MinIO 及 `minio-init` 以 UID/GID 1001 运行。`minio-volume-init` 是非 root 的一次性任务：具名 `minio-data` 卷挂载到镜像内由 1001 持有的目录，预备后 MinIO 再将同一卷以 `nocopy` 挂到实际数据目录 `/bitnami/minio/data`。卷权限不匹配时预备任务会失败，不会自动改动旧数据。

旧版 Compose 把 `minio-data` 挂在 `/data`，但镜像实际把对象写入 `/bitnami/minio/data` 的匿名卷。升级前用 `docker inspect batch-minio` 核对挂载并备份实际数据；改挂正确路径**不会自动迁移匿名卷中的 bucket 和对象**。若选择清空重建，应先停止并移除旧容器，再仅删除确认属于该容器的旧数据卷，随后以原 `minio-data` 名称创建新卷；不要使用会清理其他服务卷的 `docker compose down -v`。

### 非 root 验收

```bash
docker top batch-minio -eo pid,user,uid,gid,comm
docker top batch-valkey -eo pid,user,uid,gid,comm
docker inspect batch-minio --format '{{range .Mounts}}{{println .Destination .Name}}{{end}}'
docker compose --env-file .env.local run --rm --no-deps minio-volume-init
docker compose --env-file .env.local ps -a minio-init
```

MinIO 主进程及 `minio-init` 应为 1001:1001，Valkey 的 PID 1 与服务进程均应为镜像内的 `valkey` 用户；MinIO 数据挂载应是 `/bitnami/minio/data` 对应的具名 `minio-data` 卷。卷预备命令应返回 0；`minio-init` 应以退出码 0 完成。运维脚本以 `run --rm` 执行卷预备任务，结束后不会保留在 `ps -a` 中。Tempo/Collector 的身份与卷检查见[观测栈运行手册](./observability-stack.md)。如预备任务提示旧卷不可写，先停止受影响服务并备份，再离线修正卷权限；不要放宽为 777，也不要让业务容器以 root 运行。已删除的旧 MinIO 卷无法从新空卷恢复。

## 启动观测栈

```bash
./scripts/docker/observability/up.sh
```

观测栈会额外启动：

- Prometheus
- PostgreSQL exporter
- Redis exporter
- Kafka exporter
- OTel Collector
- Jaeger
- Loki
- Grafana

对应脚本在 [scripts/docker/observability/](../../scripts/docker/observability)。

如果你只需要业务运行，不需要监控面板和 trace/log 链路，这一层可以不启。
业务栈和观测栈仍然是分开的 compose 文件，但会通过 `${COMPOSE_PROJECT_NAME:-batch-platform}_batch-network` 共享网络互通。

应用容器的文件日志会写到 `./logs/current/docker/*.log`（兼容路径 `./logs/docker` 指向 `./logs/current/docker`），可直接在本地查看或 `tail -f`。

## 停止

```bash
./scripts/docker/down-apps.sh
```

## 说明

- 应用镜像使用统一的 `deploy/docker/Dockerfile.app`
- 运维工具箱镜像使用 `deploy/docker/Dockerfile.ops-toolbox`，CI 会随 `docker-image-build` 一起构建校验；该镜像只用于临时巡检容器 / Job，不作为业务服务基础镜像
- 构建时通过 `MODULE` 参数选择模块
- 运行时通过 `depends_on` 等待数据库、Kafka topic 初始化和 MinIO bucket 初始化完成
- 镜像内置 `curl`，用于容器健康检查
- `console-api`、`trigger`、`orchestrator` 与五类 Worker 均配置 HTTP 健康检查；Worker 的 Compose 探针访问各自业务端口（18083–18087）的 `/actuator/health`
- `console-api` 的普通 REST 接口可以直接做负载均衡；SSE 实时接口通过 Redis Pub/Sub 广播并结合 replay buffer 回放，允许多实例部署
- `console-api` realtime 层会消费 Redis Pub/Sub 并转发到本机 SSE 连接，不再依赖 sticky session

## 非本机 Docker 网络

`deploy/docker/compose/app.yml` 保留 `valkey:6379` 等本地 Compose 服务名作为开发默认值。外部 Compose 网络使用 `COMPOSE_REDIS_HOST` / `COMPOSE_REDIS_PORT`，并同时供 Spring Data Redis 与业务 Redis 配置使用。宿主机裸 JVM 继续使用 `BATCH_REDIS_HOST` / `BATCH_REDIS_PORT`（本地映射端口可能是 `16379`），两者是不同网络视角，不能交叉复用。其他依赖分别使用对应的 `SPRING_DATASOURCE_URL`、`BATCH_DATASOURCE_BUSINESS_URL`、`SPRING_KAFKA_BOOTSTRAP_SERVERS`、`BATCH_S3_ENDPOINT` 等变量。

接入托管数据库、Kafka、Valkey 或对象存储时，不要叠加根 `docker-compose.yml`，否则本地基础设施和 `depends_on` 仍会参与启动。使用 `app.yml`、`app.deploy.yml` 与 `app.external.deploy.yml`，先创建容器网络并确认外部依赖可从该网络访问，再从密钥系统加载私有 env 文件：

```bash
docker network create batch-production
docker compose \
  --env-file /secure/path/batch-compose.env \
  -f deploy/docker/compose/app.yml \
  -f deploy/docker/compose/app.deploy.yml \
  -f deploy/docker/compose/app.external.deploy.yml \
  --profile apps pull
docker compose \
  --env-file /secure/path/batch-compose.env \
  -f deploy/docker/compose/app.yml \
  -f deploy/docker/compose/app.deploy.yml \
  -f deploy/docker/compose/app.external.deploy.yml \
  --profile apps up -d --no-build
```

私有 env 文件设置 `APP_EXTERNAL_NETWORK=batch-production`、`IMAGE_TAG`、`BATCH_PLATFORM_DB_URL`、`BATCH_DATASOURCE_BUSINESS_URL`、`BATCH_KAFKA_BOOTSTRAP_SERVERS`、`COMPOSE_REDIS_HOST/PORT`、`BATCH_S3_ENDPOINT` 及各依赖凭据、服务间密钥和应用端口即可。Overlay 将平台 DB 和 Kafka 的 canonical endpoint 映射到 Spring 与 worker 两类配置键，避免维护两份同义地址。关键 endpoint 使用 Compose 必填插值，遗漏配置会在启动前失败。此模式只负责接入外部依赖，不提供跨主机调度、自动故障转移或 HA；生产多副本和网络策略优先使用 Kubernetes/Helm。

**外部 Kafka 和位点探测。** 八个应用的公共连接参数通过 `SPRING_KAFKA_PROPERTIES_*` 注入。私有环境文件可按需设置 `SECURITY_PROTOCOL`、`SASL_MECHANISM` 和 `SASL_JAAS_CONFIG` 等后缀。使用双向 TLS 时，`SPRING_KAFKA_PROPERTIES_SSL_KEYSTORE_PASSWORD` 用于打开密钥库，`SPRING_KAFKA_PROPERTIES_SSL_KEY_PASSWORD` 用于解密私钥。两者不同必须分别提供。不要把真实凭据写进仓库或打印完整的 Compose 渲染结果。

**托管依赖切换前置。** Kafka 预建、排空切换与回滚见 [Kafka 预建与切换](kafka-cluster-cutover.md)；S3 对外预签名地址与 `default-chain` 凭据见 [S3 后端接入](object-storage-s3-backends.md)；托管 PG 副本不出现在 `pg_stat_replication` 时设 `batch.console.replica.quarantine-on-no-streaming-replicas=false`；Redis 必须保持 `maxmemory-policy=noeviction`，启动自检不一致时只 WARN，需按 [依赖运维](dependency-operations.md#3-valkey) 核对。

使用 JKS 文件时，在站点 Compose 覆盖文件中为使用证书的每个服务只读挂载目录，例如 `/secure/kafka:/run/kafka:ro`。将 `SPRING_KAFKA_PROPERTIES_SSL_KEYSTORE_LOCATION` 和 `SPRING_KAFKA_PROPERTIES_SSL_TRUSTSTORE_LOCATION` 指向容器内可读文件。环境变量只传递路径。Helm 使用站点 Secret 和对应挂载，Atomic Worker 需单独注入受限 Secret。密钥轮换后重建容器或滚动重启 Pod，检查生产、消费、积压查询和位点探测。

启用过 `KAFKA_OFFSET` 的环境须在升级前核对存量工作流和在途快照。按照实际租户及物理 Topic，在私有 Compose 环境文件设置 Orchestrator 专属参数，例如

```dotenv
ORCHESTRATOR_SPRING_APPLICATION_JSON='{"batch":{"sensor":{"kafka-topic-grants":[{"topic":"upstream.settle.v1","tenant-ids":["ta","tb"]}]}}}'
```

裸 JVM 和 Helm 可在 Orchestrator 的 Spring 配置中提供同一列表。已有 `SPRING_APPLICATION_JSON` 时合并内容。租户和主题均按完整名称区分大小写，未配置或未授权时拒绝查询。修改后重启全部 Orchestrator 实例，分别验证一个授权租户和一个未授权租户。撤销时恢复先前的授权列表并重启，保留 broker 最小权限。

生产 Kubernetes 使用 `helm/values-prod.yaml` 时必须叠加站点私有 values。该文件只声明生产安全策略和运行参数，不含镜像仓库、集群 DNS、Ingress 域名、namespace selector、监控标签、数据库/Kafka/Redis/对象存储地址。字段模板见 [`helm/values-site.example.yaml`](../../helm/values-site.example.yaml)，复制到私有配置仓库后填写。Helm 会在 `production.requireExplicitTopology=true` 时拒绝缺少关键拓扑；内部服务地址从 release 名、namespace、`clusterDomain` 和服务端口推导。模板验证使用 `helm/batch-platform/examples/values-production-topology-test.yaml`，它是虚构 fixture，不可部署到真实环境。

实时部署/回滚验证必须提供 `BATCH_DEPLOY_SMOKE_VALUES_FILE` 或 `BATCH_DEPLOY_VERIFICATION_VALUES_FILE`，指向站点拥有的 values overlay；静态门禁使用测试 fixture，不会连接或修改集群。
