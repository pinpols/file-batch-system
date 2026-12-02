# 可观测性栈运行手册

> 适用范围：batch-platform 的指标、日志、链路、JVM 诊断和告警。业务审计仍以 PostgreSQL
> 审计表为准，不用 Loki 替代合规存证。

## 1. 标准拓扑

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  APP["应用"]:::control -->|"/actuator/prometheus"| PROM["Prometheus"]:::ext
  PROM --> GRAFANA["Grafana"]:::ext
  PROM --> ALERT["Alertmanager"]:::ext
  APP -->|"OTLP 日志与链路"| OTEL["OTel Collector"]:::ext
  OTEL -->|"日志"| LOKI["Loki"]:::ext
  OTEL -->|"链路"| TRACES["Tempo / Jaeger"]:::ext
  LOKI --> GRAFANA
  TRACES --> GRAFANA
  APP -. "应急排障" .-> STDOUT["stdout / 容器轮转日志"]:::store

  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef ext fill:#64748b14,stroke:#64748b,stroke-width:1.2px,stroke-dasharray:4 3
```

应用侧由 `spring-boot-starter-opentelemetry` 创建 SDK、Trace/Log provider 和 exporter；
`opentelemetry-logback-appender-1.0` 及 `OpenTelemetryLogbackBridge` 将 SLF4J 事件接入 Log
provider。只引入 Starter 不等于已经采集 Logback 日志。

生产使用外部高可用 Collector，Chart 内置 Collector 只用于开发、验收或小型部署。

## 2. 数据契约

### 2.1 日志

- 生产 `BATCH_LOG_FORMAT=ecs`，本地留空使用可读 pattern。
- stdout 与 OTLP 同时保留：stdout 是节点级应急证据，OTLP 是集中查询主通道。
- Docker 全部服务使用 `local` logging driver，默认单文件 50 MiB、保留 3 个。
- 不允许应用同时写挂载目录日志，避免 stdout、文件、OTLP 三份重复。
- Collector 使用内存保护、批处理、磁盘队列和有限重试；禁止 debug exporter。
- 敏感属性在业务代码和 Collector redaction 两层拦截。

可信 MDC 字段以 `StructuredLogField` 为准。HTTP 请求头中的租户先写
`requestedTenantId`；只有 JWT/API-Key 校验后的租户才能写 `tenantId`。`tenantId`、
`traceId`、`requestId`、`jobInstanceId`、`taskId`、`fileId` 等高基数字段进入 Loki
structured metadata，不建立索引标签。

### 2.2 链路

- 应用 head sampling 固定为 `1.0`。
- Collector tail sampling 全量保留 ERROR 和超过 5 秒的慢链路，普通成功链路保留 10%。
- Tempo 是 Grafana 主查询后端，Jaeger 保留兼容查询。
- 业务 `trace_id` 与当前 OTel traceId 对齐，但不允许外部请求值覆盖 OTel TraceContext。

### 2.3 指标

- Prometheus 拉取应用 Actuator、Collector、Loki、Tempo、Kafka、PostgreSQL、Valkey、节点和容器指标。
- 指标标签只允许稳定低基数字段；租户、实例号、任务号不得作为 Prometheus label。
- Import 通过 `import.file.rows.total{phase=parsed|validated|loaded|skipped}` 记录各阶段行数；Export 通过
  `export.file.rows.total` 记录成功导出行数，`export.file.rows.count_missing` 统计成功但缺少行数上下文的次数。
- Atomic 的任务时延与结果复用 Worker Core 的 `worker.task.execution.duration`，按 `workerType` 和 `outcome` 区分；
  Process、Dispatch、Trigger 继续使用各自领域指标，不重复建设通用执行指标。
- Import、Export、Process、Dispatch 的每个系统 Pipeline stage 共用
  `batch.worker.pipeline.stage.duration{workerType,stage,outcome}`。耗时使用有限直方图桶，执行次数读取 Timer 的 `_count`；失败另有
  `batch.worker.pipeline.stage.failures{workerType,stage,failureCategory}`，failureCategory 仅取标准执行失败码或 `DOMAIN`。
  stage 只取系统目录枚举，禁止加入 tenant/task/file/implCode 或原始业务错误码等动态标识。Process 保留其专属
  `process_stage_duration_seconds` 兼容现有面板。
- Worker stage P95 由 `BatchWorkerPipelineStageLatencyHigh` 按 `job/workerType/stage` 告警；失败计数用于趋势和定位，
  作业终态/分区失败仍以 Orchestrator 的业务事实与告警为准。
- `dispatch.receipt.total` 只统计实际推进到 ACKED 的分发记录，覆盖同步确认和异步轮询确认。等待回执或未要求回执的渠道按分发状态查看。单任务进度及 Atomic DEBUG 里程碑见[阶段进度](../design/pipeline-stage-progress-display.md#6-worker--step-支持矩阵)。
- Collector/Loki/Tempo 自身的拒收、队列、发送失败和存活状态必须纳入告警。

### 2.4 JVM 诊断

所有 Helm 工作负载挂载 `/var/log/app` 诊断卷，默认上限 4 GiB，保存 GC log、JFR 和
heap dump。它不是集中日志通道；Pod 重建后允许丢失，生产需要由节点诊断采集方案及时转储。

## 3. 本地启动

```bash
cp .env.example .env.local
# 设置独立的 Grafana 密码、数据库密码、内部密钥和对象存储凭据。
# Alertmanager 与 Console API 使用不同容器 UID；Compose 文件型 secret 挂载保留宿主文件权限。
# 用仅当前宿主用户可访问的目录保护宿主文件，再允许挂载容器进程读取文件。
umask 077
mkdir -p secrets/observability
chmod 0700 secrets/observability
openssl rand -hex 32 | tr -d '\n' > secrets/observability/console-bearer-token
chmod 0444 secrets/observability/console-bearer-token
docker compose -f docker-compose.yml -f deploy/docker/compose/app.yml \
  -f deploy/docker/compose/observability.yml --env-file .env.local \
  --profile apps --profile replica up -d
```

观测 UI/API 和 Collector 的宿主机端口默认只绑定 `127.0.0.1`，Grafana 匿名访问关闭，登录密码必须独立于数据库密码。不要将 `OBSERVABILITY_BIND_IP` 改为 `0.0.0.0`，除非前置了认证代理和网络 ACL。Jaeger、Tempo 的 OTLP gRPC 仅在 Compose 网络内部开放，不发布宿主机随机端口。

要让应用上报到 Collector：

```bash
MANAGEMENT_OPENTELEMETRY_ENABLED=true \
OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318 \
docker compose -f docker-compose.yml -f deploy/docker/compose/app.yml \
  -f deploy/docker/compose/observability.yml --env-file .env.local \
  --profile apps --profile replica up -d
```

要启用 Alertmanager 到 Console 的告警投递，还必须在 `.env.local` 设置同一个
`BATCH_CONSOLE_ALERTMANAGER_BEARER_TOKEN`（至少 32 位，只含字母、数字、`_`、`-`）。该值由 Compose
同时注入 Console API 和 Alertmanager；Alertmanager 启动入口会校验并渲染模板。没有令牌时，告警服务
会拒绝启动而不是持续向 Console 发送未授权请求。生产环境必须从 Secret 管理系统提供该值。
裸 JVM 模式设 `BATCH_DEPLOY_MODE=local`。Prometheus 通过 `PROMETHEUS_HOST_TARGET` 和应用宿主机端口抓取；Linux Docker Engine 通常需将其设置为宿主机在 Docker bridge 上可达的地址，并确保应用监听该地址。Docker Desktop 可使用 `host.docker.internal`。Compose 容器模式使用应用服务 DNS 和内部 `18080–18087` 端口。

主机资源指标和容器指标默认不启动。Linux 主机按需分别设置 `PROMETHEUS_ENABLE_HOST_METRICS=true`、`PROMETHEUS_ENABLE_CONTAINER_METRICS=true`，并使用 `--profile host-metrics`、`--profile container-metrics` 启动对应 exporter。node-exporter 读取宿主机根目录；cAdvisor 需要 Docker socket 和特权模式，属于高权限本地诊断组件，不应在不信任的共享主机上启用。Docker Desktop 上的主机指标代表其 Linux VM，不代表 macOS 主机本身。

入口：Grafana `http://localhost:13000`、Prometheus `http://localhost:19090`、Jaeger
`http://localhost:16686`、Tempo API `http://localhost:13200`、Loki API
`http://localhost:13100`。

### 告警通知实体回执

Console 按 `batch.console.alertmanager.max-alerts`（默认 50）分批发送回调中的全部实体，而不是仅发送前 50 条明细。每批最终渠道明确成功后，在 `batch.alert_notification_receipt` 保存各平台告警的发生/恢复成功回执；仅有 Alertmanager 接收成功或 HTTP 回调到达不算最终送达。查回执时同时限定租户、平台 `dedup_fingerprint` 和 `receiver_code`，不要使用 Alertmanager 自身的 `fingerprint` 替代平台身份。

渠道失败、无渠道或成功回执写入失败均返回 HTTP 503，交由 Alertmanager 沿原请求重试。外部发送可能重复；Alertmanager 告警的稳定 `cursor` 会编码为 `Idempotency-Key`，同一批同阶段重试保持相同键，发生与恢复通知的键不同；实际投递日志与实体回执分别核对。混合租户的回调分组会被拒绝，模板的 `group_by` 必须保留 `tenant`。V357 已为新关闭意图记录关闭时刻和原因，后台按租户补发缺少最终恢复回执的 CLOSED；OPEN、ACKED、SUPPRESSED 继续维持发生状态。按尝试水位公平轮询，未成功不会被水位跳过；历史 CLOSED 不回填新意图。旧恢复回执、多个已发生渠道中仍未恢复的渠道、以及恢复后晚到的发生成功回执，都会保留补发资格。恢复发送保持原标签、首次时间与持久关闭时间，避免重试改变身份。自动解除已按 Job/Workflow 来源事实接入轮询，关闭原因区分业务恢复、机会结束与策略撤销；自然恢复要求首次发生通知已有最终收件回执。Console 接入到本地 HTTP 收件端的发生失败重试、恢复通知和 PostgreSQL 回执已有定向集成证据；隔离环境已补充真实 Orchestrator 告警服务 → Alertmanager → Console HTTP → 本地 Webhook 的发生失败重试与恢复回执联合用例；应用在同一测试进程，租户权限使用测试替身。未建 Job 机会的目标环境验证、独立部署、真实供应商及 Docker/Helm 验收仍按 [专项计划](../plans/job-workflow-sla-completion-plan-2026-10-25.md)推进，不能把定向用例通过当作整体闭环。

## 4. 生产配置

生产 values 必须启用以下观测能力；采集地址由站点私有 values 提供：

```yaml
otel:
  enabled: true
  endpoint: <site-owned-collector-endpoint>
  samplingProbability: "1.0"
  logFormat: ecs
serviceMonitor:
  enabled: true
prometheusRule:
  enabled: true
```

`<site-owned-collector-endpoint>` 是说明性占位符，必须由站点私有 values 替换为目标环境可达的 Collector endpoint。仓库不指定固定 namespace、cluster domain 或 Service 名。`deploy/docker/compose/observability.yml` 依赖本地根 Compose 的基础设施服务名与网络，仅用于开发/验收，不与外部依赖 Compose overlay 叠加作为生产观测栈。生产不得把 `otelCollector.enabled`
与外部 Collector 同时作为两套独立采集主链路；迁移期需要双写时应明确容量、去重和回退窗口。

## 5. 验收

### Worker 可观测链路验收

按目标环境逐层留证；配置渲染成功不等于运行采集成功。

1. **发现与抓取**：检查 Prometheus `/api/v1/targets?state=active`，确认实际运行的 Worker target 为 `health=up`，
   `job` 为 `batch-worker-import|export|process|dispatch|atomic`。副本数为零时，不要求该 Worker 有 `up` 序列；
   必须用 Orchestrator worker registry 的在线/租约信号判定容量和残留活跃 claim。
2. **业务指标**：查询
   `sum by (job, workerType, stage, outcome) (increase(batch_worker_pipeline_stage_duration_seconds_count[15m]))`；
   对发生过执行的类型/阶段，应看到有限枚举标签和合理计数。用
   `histogram_quantile(0.95, sum by (le, job, workerType, stage) (rate(batch_worker_pipeline_stage_duration_seconds_bucket[5m])))`
   检查阶段延迟；用 `sum by (job, workerType, stage, failureCategory)
   (increase(batch_worker_pipeline_stage_failures_total[15m]))` 对比标准失败类与 `DOMAIN` 失败。
   不得通过增加 tenant/task/file 或原始错误码标签来定位单次执行；单次问题沿 trace/task MDC 和
   `pipeline_step_run` 业务记录追查。
3. **OTLP 接收**：检查 Collector target、队列/拒收/发送失败指标，并在 Loki/Tempo 按应用服务名查询本次验收任务的
   日志/trace。仅看到应用端 exporter 配置或 Collector `up` 不算接收成功。
4. **规则触发与恢复**：先运行仓库 Prometheus rule fixtures 验证表达式、持续时间和恢复；再在隔离预发环境用
   已批准的受控信号验证实际 Alertmanager firing/resolved。生产环境不注入故障或伪造告警。
5. **最终通知**：对同一告警 fingerprint 核对发生与恢复阶段的最终渠道回执和投递日志；Alertmanager 接收 HTTP 200
   不是最终送达。目标环境、规则路由、渠道和回执均记录在验收证据中。

扩缩容验收至少覆盖“有副本且 target up”“Worker 缩至零且无陈旧在线登记”“重新扩容后 target 与 registry 恢复”三态；
不把预期的零副本误报为 target 缺失，也不把遗留在线租约误当健康。

Docker Prometheus 会抓取自身 `localhost:9090` 和同网络内 `alertmanager:9093`，分别按 `job=prometheus`、`job=alertmanager` 监控目标可达性；规则还检查 Prometheus 配置重载、规则评估失败及 Alertmanager 通知失败。Alertmanager 目标从服务发现中消失也会触发告警。Helm 部署使用集群外 Prometheus/Alertmanager 时，外部 Prometheus 必须抓取自身 metrics 与 Alertmanager metrics，并分别赋予同名稳定 `job` 标签；否则对应 `PrometheusRule` 会把缺失序列判为目标不可用。不能仅凭本 chart 中存在 PrometheusRule 就认为两个目标已纳入监控。Prometheus 或 Alertmanager 整体不可用时，同一套规则无法可靠送达，必须由集群外的独立监控通道告警。

依赖告警分开判断采集目标和服务本身：`BatchDependencyExporterDown` 检查 exporter/MinIO 指标端点；`BatchPostgresUnavailable`、`BatchRedisUnavailable` 和 `BatchKafkaUnavailable` 检查数据库探测、Redis 连接及 Kafka 可用 Broker 数；`BatchMinioNodesOffline` 监控离线节点或磁盘。Kafka 规则只识别零 Broker，不表达目标集群的期望数量。Helm chart 不部署这些依赖 exporter，平台团队须维护实际启用目标清单及缺失目标告警；目标不存在时没有 `up` 序列，不能靠 exporter-down 规则发现。

### 5.1 静态与配置验证

```bash
python3 scripts/ci/check-observability-contract.py
bash scripts/python.sh scripts/ci/check-production-overlay-safety.py
bash scripts/ci/check-helm-prometheusrule-sync.sh
helm lint helm/batch-platform -f helm/values-prod.yaml -f /secure/path/site-values.yaml
```

Collector 配置应使用对应版本官方镜像执行 `validate`；Prometheus 规则应使用
`promtool check rules`。PR gate 已执行仓库级可观测性契约检查。

### 5.2 运行时验收

1. 发起一条可控业务请求，记录响应 `traceId`。
2. 在 Tempo 按 `service.name` 和 `traceId` 找到完整链路。
3. 在 Loki 用同一 `traceId` 找到应用日志，确认 `tenantId` 来自认证身份。
4. 从 Loki 日志跳转 Tempo，确认链接到同一 trace。
5. 停止 Loki/Tempo 2 分钟后恢复，确认 Collector 队列下降且无持续发送失败。
6. 制造一条错误和一条超过 5 秒的测试链路，确认 tail sampling 均保留。
7. 检查 Collector、Loki、Tempo 告警在后端停止或拒收时触发。

常用查询：

```text
{service_name="batch-orchestrator"} |= "ERROR"
{service_name="batch-console-api"} | tenantId="default-tenant"
{service_name=~"batch-.+"} | traceId="<trace-id>"
{service_name="batch-console-api"} | frontendEventType="error"
```

## 6. 故障处理

### 应用有 stdout、Loki 无日志

1. 确认 `MANAGEMENT_OPENTELEMETRY_ENABLED=true`，Compose 会同步设置 Spring Boot 4 的
   `MANAGEMENT_LOGGING_EXPORT_OTLP_ENABLED=true`。前者启用 OpenTelemetry SDK/traces，后者明确开启 OTLP
   log exporter；metrics 固定由
   Prometheus 拉取 `/actuator/prometheus`，应用不创建 OTLP `OtlpMeterRegistry`。
2. 确认依赖中同时存在 Starter 和 OTel Logback appender。
3. 检查 Collector `otelcol_exporter_send_failed_log_records`、队列容量和 Loki 拒收指标。
4. 检查 Loki schema v13 与 `allow_structured_metadata=true`。

### 观测栈容量回收

1. 完成压测后优先执行
   ```bash
   bash scripts/local/cleanup-disk.sh --apply --confirm-root file-batch-system --include-observability-volumes
   bash scripts/local/cleanup-disk.sh --apply --confirm-root file-batch-system --include-app-logs
   ```
2. 清理前先确认业务日志与告警指标已归档（如需要保留审计排障时长）。
3. 清理后重新检查 `docker system df` 与 Prometheus/Loki 就绪状况。
4. `--include-app-logs` 只清理 `logs/archive/app-<component>`，不会触碰 `logs/current/app` 活跃日志。

### Tempo 无链路

1. 检查应用 head sampling 是否为 `1.0`。
2. 检查 Collector receiver refused、exporter send failed 和 queue capacity 指标。
3. 检查 Tempo `/ready` 及 discarded spans 指标。

### Collector 重启后积压丢失

- Docker 检查 `otel-collector-data` named volume。
- Compose 会先运行非 root 的一次性 `otel-collector-init`，为新卷带入 10001 所有权并检查可写性；
  若手工启动叠加文件，也必须合并根 `docker-compose.yml`，不要单独解析观测 overlay。
- Helm 内置 Collector 使用 `emptyDir`，仅保证容器重启，不保证 Pod 重建；需要持久保证时切外部
  Collector 并使用持久卷或受管遥测网关。

### 容器身份与卷权限

- 前端 Nginx master/worker 与后端 8 个应用均以固定 `batch:batch`（UID/GID 10001）运行。应用 JAR 和入口脚本由 root 持有、运行用户只读，只有日志和缓存目录由运行用户持有。
- PostgreSQL 主库/副本/业务分片直接以 `postgres` 用户运行，Valkey 直接以 `valkey` 用户运行；新命名卷已按服务用户验证可启动。副本入口脚本不再执行 `chown`，数据卷所有者不正确时会失败并提示修复，而不是以 root 自动接管。
- MinIO 及其 bucket 初始化任务以 UID/GID 1001 运行；具名 `minio-data` 卷挂在实际数据目录 `/bitnami/minio/data`，`minio-volume-init` 以同一身份预备并检查新卷。
- Prometheus 以镜像默认的 `nobody` 用户运行，动态 targets 写入 `/prometheus/targets` 数据卷；Tempo 和 Collector 以 UID 10001 运行。`tempo-init`、`otel-collector-init` 使用同一个卷预备镜像，以 UID/GID 10001 执行可写检查，不再以 root `chown`。服务挂载使用 `nocopy`，避免镜像目录覆盖已预备的卷所有权。
- cAdvisor 仍是宿主机特权例外：它读取 Docker socket 和 `/var/lib/docker`，实测非 root 模式虽返回 `/metrics`，却无法读取容器层目录，容器指标不完整。需要严格零特权时不要启动 cAdvisor，并同步调整相应抓取与仪表盘；不能仅凭端点 200 判定权限迁移成功。

验收时用 `docker top batch-tempo -eo pid,user,uid,gid,comm` 和 `docker top batch-otel-collector -eo pid,user,uid,gid,comm` 确认主进程均为 10001:10001。对卷预备任务，分别运行 `docker compose -f docker-compose.yml -f deploy/docker/compose/observability.yml --env-file .env.local run --rm --no-deps tempo-init` 和同命令的 `otel-collector-init`，确认返回 0；运维脚本也使用 `run --rm`，任务完成后不会保留在 `ps -a` 中。Tempo `/ready` 与 Collector `:13133/` 健康端点还须分别返回 200，不能只凭卷权限检查判断链路可用。

升级前先备份持久卷并检查实际 UID/GID。若 PostgreSQL、Valkey、MinIO、Tempo 或 Collector 使用旧的 bind mount 或所有者不一致，必须停止对应服务后由宿主机管理员一次性修正目录所有权，再启动新的非 root 容器；卷预备任务只检查权限，不迁移已有数据或修复旧卷。不要对数据目录使用 `chmod 777`，也不要在运行中递归改权限。

### 磁盘增长

- `docker inspect <container>` 确认 logging driver 为 `local` 且存在轮转上限。
- 检查 Loki/Tempo/Prometheus 7 天保留策略及命名卷。
- 检查 `grafana-data`、`prometheus-data`、`loki-data`、`tempo-data`、`otel-collector-data` 已按策略回收；若容量逼近上限，先做一次 `--include-observability-volumes` 再重压测。

### Grafana 仪表盘缺失

- 本地 Compose 应加载 baseline、coverage、mainline 和 SRE 四份内置仪表盘。
- 若文件存在但页面不可见，检查 `batch-grafana` 的 `/var/lib/grafana/dashboards` 挂载和 provisioning 日志；每份仪表盘必须配置稳定 `uid`，避免容器重建后生成重复对象。
- 检查 `/var/log/app` 中 heap dump、JFR 和 GC log；诊断卷满不应改成无限容量。
- 本地 Compose 的 Prometheus 已增加 `retention.size=15GB` 与 `retention.time=7d` 双重边界，默认避免 tsdb 无限膨胀。

## 7. 告警与容量

至少关注：Collector 不可用、receiver refused、exporter send failed、队列超过 80%、Loki/
Tempo 不可用或丢弃数据、Outbox backlog、Kafka lag、Hikari 饱和、PostgreSQL 锁等待、Worker
lease circuit、SSE 订阅和回放失败。

全量 head sampling 会增加应用到 Collector 的网络和 CPU 开销，这是保留错误/慢链路的必要条件。
容量不足时优先水平扩展外部 Collector 和后端，再调整普通成功链路的 tail sampling；不要在应用
端降低 head sampling，否则错误和慢链路可能在到达 Collector 前已经丢失。

## 8. 权威文件

- `batch-common/src/main/resources/batch-defaults.yml`
- `deploy/docker/compose/observability.yml`
- `deploy/docker/observability/otel-collector.yml`
- `deploy/docker/observability/loki-config.yml`
- `deploy/docker/observability/tempo.yml`
- `deploy/docker/observability/prometheus-batch-rules.yml`
- `helm/batch-platform/templates/otel-collector.yaml`
- `helm/values-prod.yaml`
- `docs/design/logging-architecture.md`

## 维护窗口与通知抑制

维护控制信号、部署范围标签、固定截止时间与预期 HTTP 503 排除统一见[维护 SOP](maintenance-mode.md#10-维护期通知抑制2026-10-26)。启用前必须在 Console 和 Prometheus 使用相同唯一范围并加载更新后的 Alertmanager 模板；`batch_console_maintenance_alert_suppression_available` 只表示最近控制信号发布结果，不证明最终通知送达或全部副本已收敛。监控自身与维护窗口超时告警始终保留。
