# 基础设施客户端端口收敛评估（S3 / MQ / Redis / PG）

> 评估日期：2026-12-12
> 代码基线：`main` @ `29f9e064a`（2026-12-11）
> 状态：评估完成；C1（Kafka 客户端统一、MQ-R9）已合入 #1565，C0/PG-R5 已包含在本地基线（#1566/#1567 及后续加固）。C2–C5 在 `feature/infra-switch-c2-c5` 完成代码与文档实施，本地定向验证见 §17；C4 cluster 分支因目标环境未确定 cluster 而未实施，C6 目标环境验证与运维演练待执行。2026-12-17（分支 `feat/todo-9-batch-20261217`）已完成端口收敛批次 **B0–B3**：B0 新增 `ObjectStoreSdkBoundaryGuardTest`（含反例）并复验 `JdbcTemplateBoundaryGuardTest`；B1 新增 `BatchObjectStore#bucketExists`、`S3ObjectStore` 统一翻译 `NoSuchBucket` 为 `ObjectNotFoundException`，收口 `DefaultConsoleFileDownloadApplicationService` 与 `S3DryRunObjectStorageProbe` 两处 AWS SDK 越界直连；B2 为 `RateLimitStore` 与 `RealtimeEventBus` 补齐默认关闭的进程内实现（`InMemoryRateLimitStore` / `InMemoryRealtimeEventBus`，分别由 `batch.console.rate-limit.store=memory`、`batch.console.realtime.bus=memory` 显式启用，默认保持 `redis`）；B3 在 `batch-common` 收敛共享 `SpringKafkaMqMessagePublisher`，orchestrator/trigger/worker-core 三份重复适配器改为薄装配子类。定向单测与守卫全部通过（`batch-common` 23/23、`batch-orchestrator` 3/3、`batch-console-api` 10/10）。
> 范围：对象存储（S3 兼容 / MinIO）、消息队列（Kafka）、缓存与协调（Redis）、关系库（PostgreSQL）四类基础设施——①客户端调用口径盘点与端口化守卫；②换同协议产品的风险台账与整改方案
> 排除项：支持第二种数据库引擎、跨 MQ 协议迁移、为每张 Redis 结构单独造接口；具体产品选型由目标环境决定，本文只给判定与整改

## 1. 结论摘要

| 类别 | 可替换性 | 现有端口 | 主代码直连文件 | 结论 |
|---|---|---|---|---|
| 对象存储 | 高（S3 协议 + 文件系统） | `BatchObjectStore` | 8 | 端口已成熟，只剩 2 处业务直连 + 1 处运维探针需要收口 |
| Redis（当前部署为 Valkey） | 中（能力级双实现） | 8 个业务 Store 接口 + 锁/配额/分片 | 28 | 已有端口都在 console；实时推送、限流实现、配置广播订阅端仍直连 |
| Kafka | 低（生产端单实现，消费端无端口） | `MqMessagePublisher`、`DomainEventPublisher`、`OutboxPublisher` | 17 | 生产端可合并重复适配；消费端端口化成本高，需第二 MQ 需求才立项 |
| PostgreSQL | 无（引擎不可替换） | `BusinessPlacementResolver` 等放置层 | 12（JdbcTemplate）+ 193 mapper XML | 只做“不扩散”约束，不做方言层或多数据库 |

一句话：**对象存储和 Redis 值得继续收敛，Kafka 只收敛生产端，PG 只加护栏**。

同协议切换（详见 §8–§12）：**内网自建换产品不需要改代码**，只需 topic 预建、排空切换、Redis `noeviction` 与目标环境验证；**上托管云按目标能力改代码**——Kafka 通用 SASL/TLS 已接入共享配置，专有认证需单独评估、浏览器直链下载需 S3 对外 endpoint、IAM 凭据需默认凭据链、Redis cluster 需改 Bucket4j、托管 PG 建议修副本监控。PG 不改代码，但 RLS 会第一次真正生效，是最需要提前演练的一项。

## 2. 现状盘点

### 2.1 对象存储（S3 / MinIO）

已有能力：

- 端口 `batch-common/.../common/storage/BatchObjectStore.java`，覆盖 put / get / copy / list / presign / delete，异常体系为 `ObjectStoreException`、`ObjectNotFoundException`、`ObjectStoreAccessException`。
- 实现：`S3ObjectStore`（MinIO、AWS S3、OSS、COS、GCS 等 S3 协议系）、`FilesystemObjectStore`（NAS、单机）。
- 装配：`BatchObjectStoreAutoConfiguration` 按 `batch.storage.backend=s3|filesystem` 选择实现，并按 `NamespacedObjectStore` → `EncryptingObjectStore` → `MeteredObjectStore` 组装装饰器链。
- 守卫：`ObjectStorageBackendGuard`、`ObjectStoreStartupCheck`、`S3HealthIndicator`、`BatchStartupFailureAnalyzer`。

AWS SDK 直连的主代码文件（8）：

| 模块 | 文件 | 性质 |
|---|---|---|
| batch-common | `storage/S3ObjectStore.java` | 合法适配器 |
| batch-common | `config/S3AutoConfiguration.java`、`config/S3StorageProperties.java` | 合法装配 |
| batch-common | `config/BatchObjectStoreAutoConfiguration.java` | 合法装配 |
| batch-common | `health/S3HealthIndicator.java` | 健康检查，可保留 SDK 但需端口化对外形态 |
| batch-common | `utils/S3BucketSupport.java` | 通用工具，需确认不被业务直接调用 |
| batch-orchestrator | `infrastructure/storage/S3DryRunObjectStorageProbe.java` | 越界：运维探针直接建 client |
| batch-console-api | `domain/file/infrastructure/DefaultConsoleFileDownloadApplicationService.java` | 越界：下载链路直接使用 S3 客户端 |

### 2.2 缓存与协调（Valkey，Redis 协议兼容）

当前部署引擎为 **Valkey 8.1.10**（`docker-compose.yml` / `docker-compose.redis-sentinel-ha.yml`，Redis 协议兼容）。下文端口、客户端与 Spring Data Redis 配置仍按 Redis 协议描述；本文出现的“Redis”指协议、客户端与数据结构，不特指引擎实现。

已有端口（全部为 Redis 单实现）：

| 端口 | 位置 | 实现 |
|---|---|---|
| `ConsoleSessionStore` | `console/domain/rbac/support` | `RedisConsoleSessionStore` |
| `ConsoleTokenRevocationStore` | `console/domain/rbac/support` | `RedisConsoleTokenRevocationStore` |
| `ConsoleIdempotencyStore` | `console/support/web` | `RedisConsoleIdempotencyStore` |
| `DesignLockStore` | `console/domain/workflow/application` | `RedisDesignLockStore` |
| `RateLimitStore` | `console/support/ratelimit` | `RedisRateLimitStore` |
| `SseTicketStore` | `console/application/observability` | `RedisSseTicketStore` |
| `SystemParameterCacheStore` | `console/application/observability` | `RedisSystemParameterCacheStore` |
| `ConfigInvalidationStore` | `console/application/config` | `RedisConfigInvalidationStore` |

已有“双实现”的编排器能力：

- 分布式锁：`ShedLockProviderFactory` 支持 `redis`（默认）与 `jdbc`。
- 配额运行时状态：`QuotaRuntimeStateService` 有 `RedisQuotaRuntimeStateService` 与 `DatabaseQuotaRuntimeStateService`。
- 分片分配：`ShardAssignmentProvider` 有 `RedisShardAssignmentProvider` 与 `StaticShardAssignmentProvider`。

仍直连 Redis 的部分（28 个主代码文件，分布 common 4 / orchestrator 7 / console 17）：

- 实时推送：`ConsoleRealtimeRedisPublisher`、`ConsoleRealtimeRedisPubSubConsumer`、`ConsoleRealtimeReplayStore`，无端口。
- 限流实现：`TokenBucketRateLimiter`、`Bucket4jRateLimitConfig` 直接绑 lettuce，`RateLimitStore` 只有 Redis 实现。
- 配置失效订阅：orchestrator `OrchestratorConfigInvalidationSubscriber` 直接实现 `MessageListener` 并自建 `RedisMessageListenerContainer`。
- 查询缓存与键工具：`ConsoleQueryCacheService`、`RedisKeyUtils`，无端口。
- 登录失败、OIDC 请求、Excel 配置暂存、批量开户：`RedisLoginFailureStore`、`RedisOidcAuthorizationRequestRepository`、`RedisTenantConfigExcelStore`、`ConsoleUserBatchProvisioningStore`。
- 编排器支撑：`OrchestratorRedisSupport`、`ShardingConfiguration`。

### 2.3 Kafka

已有端口：

- `MqMessagePublisher`（`batch-common/.../common/mq`）+ `MqMessage` / `MqPublishResult`；实现为三份各自的 `KafkaMqMessagePublisher`（orchestrator、trigger、worker-core）。
- `DomainEventPublisher`（common/event）：orchestrator `OutboxDomainEventPublisher`（`outbox_event`）、trigger `TriggerOutboxDomainEventPublisher`（`trigger_outbox_event`）。
- orchestrator `OutboxPublisher` 接口 + `KafkaOutboxPublisher`；trigger `TriggerOutboxRelay`。
- Topic 与命名空间：`BatchMqTopicsProperties`、`KafkaNamespaceProperties`、`BatchKafkaNamespaceAutoConfiguration`、`BatchTopicResolver`。

直连 Kafka 的主代码文件（17）：生产端适配与配置 6 个（3 份 `KafkaMqMessagePublisher` + `TriggerKafkaProducerConfiguration` + `OrchestratorKafkaConsumerConfiguration` + `BatchOrchestratorApplication`），消费端 11 个（orchestrator 2 个 consumer、console 2 个通知 consumer、worker-core `AbstractTaskConsumer` 承载 10 处 `@KafkaListener`、SDK `KafkaTaskConsumer`）。

`implements MqMessagePublisher` 共 3 个，全部是 Kafka 实现，没有第二种 MQ 适配器。

### 2.4 PostgreSQL

耦合事实（决定“换不掉”）：

| 证据 | 数量 |
|---|---|
| Flyway 迁移 | 399 个，其中 110 个含 PG 专有语法 |
| MyBatis mapper XML | 193 个，其中 135 个含 PG 专有语法 |
| `ON CONFLICT` / `jsonb` 引用 | 498 / 1856 |
| `pg_*` / `::regclass` / `information_schema` | 1510 / 334 / 77 |
| 主代码 `JdbcTemplate` 文件 | 12 个（另有 310 个测试文件） |

已有抽象只覆盖“放到哪个同构 PG 实例”：

- `BusinessPlacementResolver`（`HashAndSiloPlacementResolver` / `DbTablePlacementResolver`）+ `BusinessPlacementResolverFactory`。
- `TenantPlacementRepository` / `MyBatisTenantPlacementRepository`。
- `BusinessRoutingDataSource`（`AbstractRoutingDataSource`）+ `BusinessRoutingDataSourceFactory`。
- `RlsTenantContextHolder` 承载租户上下文。
- `IdempotencyGuard` / `DatabaseIdempotencyGuard` 依赖 `batch.idempotency_record` 唯一约束。

唯一例外：SDK 侧 `SqlSplitDialect` 在租户自带 `DataSource`（ADR-036）时按产品名支持 MySQL 语句切分，平台自身不换引擎。

## 3. 目标与非目标

目标：

1. 新增客户端调用必须落在已登记端口或明确白名单内，越界由静态守卫拦截。
2. 已有端口的第二实现或降级路径可用：对象存储 `s3` / `filesystem`，锁 `redis` / `jdbc`，配额 `redis` / `database`，分片 `redis` / `static`。
3. 业务模块不再直接构造 S3 客户端或 Redis 连接；Kafka 生产端只有一处适配实现。
4. 不改变现有运行语义、配置键和部署形态。

非目标：

- 不支持第二种数据库引擎，不做 SQL 方言抽象层。
- 不做跨 MQ 迁移，不承诺消费端可换消息中间件。
- 不为每张 Redis 数据结构单独造接口；只在有第二实现或降级需求处端口化。
- 不改 `batch.storage.backend`、`batch.shedlock.provider` 等既有配置契约。

## 4. 分项方案

### 4.1 对象存储（P0）

- **B1-1 守卫先行**：新增 ArchTest，允许 AWS SDK 仅出现在 `batch-common` 的 `storage`、`config/S3*`、`health` 与 `utils/S3BucketSupport`；其余模块出现 `software.amazon.awssdk` 即失败。白名单按文件+理由登记，禁止按包通配。
- **B1-2 收口 console 下载**：`DefaultConsoleFileDownloadApplicationService` 改用 `BatchObjectStore` 的读取/预签名能力，保留原有直链语义；仅在需要流式透传且端口缺能力时，先补端口方法而不是放行 SDK。
- **B1-3 收口 orchestrator 探针**：`S3DryRunObjectStorageProbe` 改为调用端口（可复用 `BatchObjectStore` 的 list/head），或明确登记为运维专用豁免并在守卫中列明理由。
- **B1-4 健康端口**：`S3HealthIndicator` 保留内部 SDK 使用，但健康状态经统一 `health` 抽象暴露，避免其他模块为健康检查再建 client。

验收：`s3` 与 `filesystem` 双后端 smoke（本机 MinIO 容器 + 本地目录）；守卫正反例（新增越界文件必须失败、白名单文件放行）。

### 4.2 Redis（P1）

- **B2-1 能力分类**：把 28 个直连文件分为五类——认证/会话（已有端口）、限流、实时推送、缓存、配置广播；只为后四类建端口，认证类维持现状。
- **B2-2 实时推送端口**：定义 `RealtimePublisher` / `RealtimeSubscriber`，Redis 实现沿用现有 `RedisMessageListenerContainer`，补一个进程内实现，用于单机与测试。
- **B2-3 限流第二实现**：`RateLimitStore` 补内存实现（单实例或测试），`TokenBucketRateLimiter` 的 Bucket4j 绑定改由端口注入；分布式语义仍只在 Redis 实现中保证。
- **B2-4 配置广播订阅端端口化**：orchestrator 的订阅端从 `MessageListener` 改为 `ConfigInvalidationBus` 端口，Redis 实现下沉到 infrastructure。
- **B2-5 键空间登记**：`BatchRedisKeys` 与 `RedisKeyUtils` 合并为唯一键构造入口，新增键必须登记前缀与 TTL 语义。

约束：不引入 `KeyValueStore` 这类“万能 Redis 接口”；pipeline、脚本、pub/sub 语义不跨端口抽象。

验收：内存实现在测试 profile 生效且默认不启用；Redis 不可用时降级行为与既有演练记录一致（见 `docs/verifications/redis-fault-drill-2026-11-29.md`）。

### 4.3 Kafka（P2）

- **B3-1 生产端合并**：三份 `KafkaMqMessagePublisher` 收敛为一份共享适配。若 `batch-common` 不愿引入 `spring-kafka` 依赖，则新建独立小模块承载 Kafka 适配，业务模块只依赖 `MqMessagePublisher`。
- **B3-2 消费端统一信封**：定义 `MqEnvelope`（topic / key / payload / headers / attempt），由 `AbstractTaskConsumer` 统一反序列化与异常映射，`@KafkaListener` 只保留在配置类，不下沉到业务类。
- **B3-3 明确不做**：消费端彻底端口化（可替换 MQ）需要重写 ack、重试、死信与容器工厂，成本等同新建传输层；只在出现第二 MQ 需求时单独立项。
- **B3-4 SDK 例外**：`sdk/java/core` 的 `KafkaTaskConsumer` 属于对外 dispatcher 契约，不并入平台端口判定。

验收：outbox 排空、分区与命名空间隔离用例保持通过；生产端合并后 `MqMessagePublisher` 只保留一处 Kafka 实现。

### 4.4 PostgreSQL（P3，只加护栏）

- **B4-1 JdbcTemplate 白名单**：把 console 已有的 `JdbcTemplateBoundaryGuardTest` 扩展到 orchestrator、worker、common，登记 12 个主代码文件的用途；新增直连必须附理由。
- **B4-2 迁移与 Mapper 约束**：`db/migration` 只接受 PG 方言；mapper XML 的新增 PG 专有语法不设禁令，但需在评审中说明索引与执行计划影响。
- **B4-3 明确不做**：方言层、多数据库支持、Repository 全量替换。`BusinessPlacementResolver` 继续只承担放置点选择。
- **B4-4 保留例外**：SDK `SqlSplitDialect` 对租户自带 MySQL 连接的切分能力不变。

验收：守卫正反例；`./mvnw -pl batch-console-api test` 等相关模块的边界测试通过；不新增迁移脚本。

## 5. 批次与工作量估算

| 批次 | 内容 | 预估 | 行为变化 |
|---|---|---|---|
| B0 | 盘点固化：对象存储 ArchTest、JdbcTemplate 白名单扩展 | 0.5–1 天 | 无 |
| B1 | 对象存储 2 处业务直连收口 + 健康端口 | 1–2 天 | 下载链路等价替换 |
| B2 | Redis 实时推送、限流、配置广播端口化 + 内存实现 | 3–5 天 | 默认路径不变，新增可选实现 |
| B3 | Kafka 生产端合并 + 消费端信封统一 | 3–5 天 | 序列化与异常映射需回归 |
| B4 | 仅在有第二 MQ / 多数据库需求时立项 | — | 不承诺 |

顺序理由：B0 先建立“越界会失败”的证据，B1 收益最高且风险最低；B2 涉及运行态降级，需要演练；B3 触及消息语义，放在有回归窗口时做。

## 6. 风险与边界

- **为抽象而抽象**：Redis 结构多、语义差异大，端口过细会增加维护面。判定标准是“有第二实现或有降级需求”。
- **依赖面扩大**：把 Kafka 适配放进 `batch-common` 会让公共模块依赖 `spring-kafka`；优先用独立模块避免污染。
- **消息语义回归**：消费端统一信封可能影响 ack、重试、租约围栏，需以现有 `AbstractTaskConsumer` 用例为基线。
- **性能**：端口与装饰器只增加一次间接调用，可忽略；但 Redis pipeline、Lua 脚本、事务不能跨端口拆散。
- **PG 部分**：任何“方言层”都会把 193 个 mapper 的成本放大数倍，明确不做。

## 7. 未验证项（端口收敛部分）

- 本评估只读代码，未编译、未运行测试、未改任何代码。
- 内存版限流/实时推送、第二 MQ 适配均未实现，无法给出性能与语义结论。
- 目标环境多副本 Redis、Kafka 故障切换未在本轮验证，沿用既有演练记录。
- 对象存储非 S3 协议（如原生 OSS SDK）仍需新适配器，本次未评估。

---

以下 §8–§14 为**同协议产品切换**评估与整改方案（2026-12-12 追加，已按代码逐条复核）。与 §1–§7 的端口收敛相互独立，可并行推进。

## 8. 同协议切换：结论与判定口径

### 8.1 判定口径

“同协议”指线协议兼容：对象存储走 S3 HTTP API、消息队列走 Kafka 协议、缓存走 RESP、关系库走 PostgreSQL wire protocol。协议兼容不等于能力等价，按三档区分：

- **直接可换**：只切换端点与凭据。
- **配置可换**：需调整寻址、认证、checksum、扩展白名单等配置，代码不变。
- **需改代码**：依赖的能力当前代码没有配置通道，或依赖协议外的产品语义。

### 8.2 结论：是否改代码取决于目标环境，而不是协议

| 场景 | 是否改代码 | 必做事项 |
|---|---|---|
| A. 内网自建换产品（MinIO→RustFS/Ceph，Kafka→自建 Redpanda，Valkey→KeyDB/Dragonfly），PLAINTEXT、单点/Sentinel | **否** | topic 预建与副本参数、切换排空方案、Redis `noeviction`、目标环境 smoke |
| B. 托管云（S3/OSS/COS、MSK/Confluent Cloud、云 Redis、托管 PG） | **是**（按目标能力） | 场景 A 全部，加上 §10 中与目标能力对应的批次 |

场景 B 中各项改造的触发条件：

| 触发条件 | 改造 | 批次 |
|---|---|---|
| Kafka 需要 SASL / TLS | 消费者、生产者和共享 `KafkaAdmin` 均已接入，待目标环境联验 | C1 |
| 浏览器需通过预签名直链下载 | presigner 使用独立对外 endpoint | C3 |
| 使用 IAM Role / IRSA / STS | S3 凭据改为可选默认凭据链 | C3 |
| Redis 只提供 cluster 模式 | Bucket4j 限流支持 cluster，实测 SCAN / pipeline | C4 |
| 托管 PG 只读副本不出现在 `pg_stat_replication` | 副本延迟监控区分“无副本”与“不可观测” | C5 |

### 8.3 候选产品判定

| 类别 | 候选 | 判定 | 需实测 |
|---|---|---|---|
| 对象存储 | AWS S3 | 配置可换（`region`、`path-style=false`） | bucket 策略、KMS、presign 域名 |
| 对象存储 | 阿里 OSS / 腾讯 COS | 配置可换（OSS 必须 `path-style=false`） | presign 签名与域名、checksum 默认行为 |
| 对象存储 | GCS S3 interop | 配置可换（HMAC 凭据） | 分页 marker、presign 差异 |
| 对象存储 | Ceph RGW / SeaweedFS / RustFS | 直接可换 | path-style、批删（端口已有逐个删兜底） |
| Kafka | Redpanda（自建） | 直接可换 | Admin `listOffsets`、重平衡节奏、`delivery.timeout` |
| Kafka | MSK / Confluent Cloud | 通用 SASL/TLS 已支持（C1） | 配额、ACL（集群级 `DESCRIBE`）、MSK IAM 需额外依赖 |
| Kafka | AutoMQ / WarpStream | 配置可换 | 对象存储型实现的延迟与 Admin 行为 |
| Redis | Valkey | 已在用（`docker-compose.redis-sentinel-ha.yml`） | — |
| Redis | KeyDB / Dragonfly / Garnet | 配置可换 | Lua、pub/sub、`SCAN` |
| Redis | 云 Redis 单点/主从/Sentinel | 配置可换 | `maxmemory-policy`、故障切换窗口 |
| Redis | 云 Redis cluster 模式 | 需改代码（C4） | 同上 + cluster 命令行为 |
| PG | RDS / Aurora / Cloud SQL / AlloyDB / PolarDB-PG / GaussDB 等同构 PG | 配置可换（C5 建议改一处监控） | 受限角色 + RLS、扩展白名单、PITR |
| PG | CockroachDB / Yugabyte 等 PG 协议 NewSQL | **不可换** | 缺 RLS、advisory lock、分区 DDL 等价语义 |

### 8.4 必要性判断

| 类别 | 现状证据 | 必要性 | 判断 |
|---|---|---|---|
| PostgreSQL | `backup-and-pitr.md`：仓库脚本存在，但生产备份未部署、未演练 | 高 | 优先评估托管 PG，把 PITR/HA 交给平台 |
| 对象存储 | 默认 MinIO 镜像取自 `bitnamilegacy`，HA 需自运维 EC:2 | 中 | 生产在云上时建议托管对象存储；自建则保持 MinIO 并补目标环境演练 |
| Kafka | `deploy/ha/20-kafka-strimzi.yaml` 已有 HA 拓扑 | 低–中 | 仅在运维成本或跨云要求明确时换 |
| Redis | 已使用 Valkey Sentinel HA | 无 | 除非出现 cluster 或更高吞吐需求 |

## 9. 风险台账（代码复核后）

严重度：P0 阻断切换；P1 可切换但会静默出错或需额外运维动作；P2 需在验收中覆盖；P3 低。“场景”列标注在 §8.2 哪个场景下生效。

### 9.1 对象存储

| ID | 风险 | 严重度 | 场景 | 处置 | 证据 |
|---|---|---|---|---|---|
| S3-R1 | presigner 用内部 `endpoint` 生成 URL，无对外地址配置。影响**未加密模板的直链下载**；加密模板已强制走 console 代理 | P0 | B（浏览器直链） | C3 | `S3AutoConfiguration.java:87-99`、`S3GovernanceStorage.java:118-123`、`DefaultFileGovernanceService.java:171-175,190` |
| S3-R2 | 只有 `StaticCredentialsProvider`，不支持 IAM Role / IRSA / STS；生产强制非默认静态密钥 | P0 | B（免密钥） | C3 | `S3AutoConfiguration.java:48,89,102-118` |
| S3-R3 | `auto-create-bucket` 默认 `true`，托管凭据无建桶权限时启动自检失败 | P1 | B | 配置 + C3 护栏 | `S3StorageProperties.java:43` |
| S3-R5 | 启动自检的 presign 只断言非空；`copy`、`getFrom`（range 读）未覆盖。`presignPut` 无生产调用方，不需要探针 | P2 | A/B | C3 | `ObjectStoreStartupCheck.java:80` |
| S3-R6 | 无孤儿分片巡检，abort 失败只告警 | P2 | B | 运维（桶生命周期规则） | `S3ObjectStore.java:336-356` |
| S3-R7 | 预签名 TTL 无上限，超过 SigV4 7 天会运行时报错 | P3 | A/B | C3 | `DefaultFileGovernanceService.java:188`、`FileGovernanceProperties.java:162` |
| S3-R4 | `deleteMany` 用 `quiet(true)` 且不检查逐键 `errors()`。**生产调用方只有启动自检**，治理清理是逐个删，当前无实际影响 | P3 | — | C3（顺手修） | `S3ObjectStore.java:132-162`、`ObjectStoreStartupCheck.java:95` |
| S3-N1 | 非风险：请求/响应 checksum 默认 `WHEN_REQUIRED`，已规避非 AWS 后端不识别 aws-chunked trailer 的问题 | — | — | — | `S3StorageProperties.java:52-55`、`S3AutoConfiguration.java:53-56` |
| S3-C1 | `region` 为空时回退 `us-east-1`；`path-style-enabled` 默认 `true`；`endpoint` 必填 | 配置项 | B | 配置 | `S3AutoConfiguration.java:58,98`、`S3StorageProperties.java:24-25,49` |

### 9.2 Kafka

| ID | 风险 | 严重度 | 场景 | 处置 | 证据 |
|---|---|---|---|---|---|
| MQ-R1 | 消费端与 Admin 没有安全协议通道。**生产端已可配置**（`spring.kafka.producer.properties.*` 原样透传）；已由上收共享配置修复 | P0 | B（SASL/TLS） | 已修复（共享 `KafkaConnectionProperties` + `BatchKafkaClientSupport`） | 生产：`BatchKafkaProducerSupport.java`；消费：`KafkaConsumerConfiguration.java`、`OrchestratorKafkaConsumerConfiguration.java`、`ConsoleKafkaConfiguration.java`；Admin：`BatchKafkaAdminAutoConfiguration.java` |
| MQ-R2 | `KafkaAdmin` 只带 bootstrap。安全集群下 trigger 积压查询、console 消费积压页面、平台健康探针同时失效，trigger lag 恒为 UNKNOWN 并触发限流降级 | P0 | B | 已修复（共享 Admin 读取 `spring.kafka.properties.*` 与 `spring.kafka.admin.properties.*`） | `BatchKafkaAdminAutoConfiguration.java`、`BatchKafkaClientSupport#adminConfig` |
| MQ-R4 | 消费组 offset 不随集群迁移，`auto-offset-reset=earliest`。**只有在镜像历史消息时才会全量重放**；新集群 topic 为空时无重放 | P1 | A/B | C2（排空切换） | `batch-defaults.yml:96-97` |
| MQ-R3 | topic 依赖脚本预建，直达 topic 只覆盖 5 个 `*-node-1`；生产 `auto.create.topics.enable=false` | P1 | A/B | C2 | `init-kafka-topics.sh:49-56`、`KafkaOutboxPublisher.java:131-139`、`deploy/ha/20-kafka-strimzi.yaml:66` |
| MQ-R5 | 脚本 RF 默认 1、`min.insync` 默认空，漏传参数会建出单副本 topic | P1 | A/B | C2 | `init-kafka-topics.sh:62-64` |
| MQ-R6 | 三类消费者错误处理不同，重平衡节奏差异会放大重复执行 | P2 | A/B | C6 回归 | `OrchestratorKafkaConsumerConfiguration.java:139-180`、`AbstractTaskConsumer.java:149-180` |
| MQ-R7/R8 | `max.poll.interval=300s`、`session.timeout=45s`；幂等生产者 `max.in.flight=5`、`delivery.timeout=30s` 需核对目标服务上限 | P2 | A/B | C6 实测 | `batch-defaults.yml` |
| MQ-R9 | **已确认缺陷**：Boot 4.2 下只依赖 `spring-kafka`，无 Kafka 自动配置；orchestrator 未声明 `KafkaAdmin`，`KafkaOffsetSensorPolicy`（`@ConditionalOnBean(KafkaAdmin)`）从未装配。工作流首次 `KAFKA_OFFSET` 探测直接 `SENSOR_FAIL` 且不重试 | P0（功能缺陷，与切换无关） | — | 已修复（共享 Admin + `KafkaOffsetSensorConfiguration` 显式 `@Bean`） | `KafkaOffsetSensorPolicy.java`、`KafkaOffsetSensorConfiguration.java`、`SensorStateMachine.java:127-138` |

### 9.3 Redis

| ID | 风险 | 严重度 | 场景 | 处置 | 证据 |
|---|---|---|---|---|---|
| RD-R2 | 托管 Redis 若为 LRU 驱逐策略，会驱逐 ShedLock 锁键（69 处 `@SchedulerLock`）、限流计数和幂等键，导致双跑与静默失效 | P1 | A/B | C4 + 运维基线 | `ShedLockProviderFactory.java:73-75` |
| RD-R1 | 连接由 Boot 自动配置生成，TLS / ACL / Sentinel / cluster 均可只改配置；**唯一硬阻断**：Bucket4j 要求单机 `RedisClient`，cluster 下启动失败 | P1 | B（cluster） | C4 | `Bucket4jRateLimitConfig.java:68-75` |
| RD-R3 | 幂等与 nonce 校验 fail-closed，主从切换窗口内写接口 503 | P1 | A/B | C6 演练 | `ConsoleIdempotencyInterceptor.java:253,290` |
| RD-R4 | cluster 下 `RedisTemplate.scan`、多 key `delete(keys)`、两处 `executePipelined` 依赖 Spring Data Redis cluster 实现，可能报错而非只漏扫 | P2 | B（cluster） | C4 | `RedisKeyUtils.java:64-87`、`OrchestratorRedisSupport.java:207`、`ConsoleRealtimeReplayStore.java:53` |
| RD-R5 | 两个独立 pub/sub 容器，切换期间配置失效广播会丢失，只能等 TTL 恢复 | P2 | A/B | 接受（最终一致） | `ConsoleRealtimeRedisPubSubConsumer.java:67`、`OrchestratorConfigInvalidationSubscriber.java:126` |
| RD-R7 | 命令超时 10s、连接池 32，跨 AZ 抖动会占满调用线程 | P3 | B | 配置 | `batch-defaults.yml:117-125` |

非风险（已核对）：`setIfAbsent(key, value, ttl)` 下发原子 `SET NX PX`；Lua 只用单 key 标准命令；主代码未调用 `KEYS`、`CONFIG`、`FLUSH*`、`CLIENT` 等云 Redis 常禁用命令；真实全量扫描只有 `RedisKeyUtils` 1 处 `SCAN`。

### 9.4 PostgreSQL

| ID | 风险 | 严重度 | 场景 | 处置 | 证据 |
|---|---|---|---|---|---|
| PG-R1 | **RLS 在托管 PG 上首次真正生效**。本地/测试 `batch_user` 是超级用户，会绕过全部 RLS；平台库 41 张表 `ENABLE` + `FORCE`（`batch` 36、`archive` 5）。托管主账号不是超级用户，未写 `app.tenant_id` 的跨租户路径会返回 0 行或被拒 | P1 | B | C5（受限角色演练） | `docs/runbook/multi-tenant-rls-strict-rollout.md` §6.2；`scripts/db/platform-control-plane-roles.sql:1-7`；`scripts/db/platform-worker-roles.sql` |
| PG-R3 | `ReplicaLagMonitor` 查 `pg_stat_replication`；托管副本不可见或无权限时 `replicas == 0` → 永久隔离副本，console 读流量静默回主库 | P1 | B | C5 | `ReplicaLagMonitor.java:58-60,184-187` |
| PG-R4 | 备份依赖 `pg_basebackup` + 复制账号，托管 PG 不开放 | P1 | B | C5（改用平台 PITR） | `scripts/db/backup/pg-backup.sh:89-93` |
| PG-R2 | Flyway 账号需能建 `pg_trgm`、创建 `SECURITY DEFINER` 函数与 `TO current_user` 策略 | P2 | B | C5 | `V206`、`V232/V272/V314/V347/V372/V390` |
| PG-R5 | worker 运行时执行 `CREATE TABLE ... PARTITION OF batch.process_staging`，要求执行账号是父表属主；受限角色脚本未见对应授权。2026-12-12 一次性容器实测：受限角色先报 `permission denied for schema batch`，仅补 schema `CREATE` 后仍报 `42501 must be owner of table process_staging` | P2 | A/B（受限角色） | 已确认并决策：由 owner 预建分区，不授予属主；见[演练记录](../verifications/process-staging-partition-owner-drill-2026-12-12.md) | `ProcessStagingMapper.xml:151-161` |
| PG-R6 | TLS 只需在 JDBC URL 加 `sslmode`；`connectionInitSql` 为会话级 `SET`，若引入事务模式连接代理会丢失 | P2 | B | 配置 | `batch-defaults.yml:41,386-390` |

非风险（已核对）：advisory lock 全为事务级（`pg_advisory_xact_lock` 28、`_shared` 1、`pg_try_advisory_xact_lock` 2）；Java 无 `LISTEN`；导入用 `CopyManager` 客户端 `COPY FROM STDIN`；`pg_read_file`、`pg_terminate_backend` 等只出现在 SQL 校验器禁用清单。

## 10. 整改方案

### 10.1 原则

1. **新增可选配置，保持现有默认值**：所有新增键缺省时行为与当前完全一致，本地与 CI 零影响（见 §11）。
2. **不翻转既有默认值**：`auto-create-bucket` 保持 `true`，topic 脚本 RF 保持 `1`，`credentials-mode` 默认 `static`。
3. **新增字段优先于新增配置类**；新配置走 `batch-defaults.yml`，敏感值（SASL 密码、AK/SK）只经环境变量或 Secret 注入。
4. **按触发条件实施**：场景 A 只做 C2、C6 与 RD-R2 基线；场景 B 按 §8.2 触发条件追加批次。

### 10.2 批次总览

| 批次 | 内容 | 覆盖风险 | 触发条件 | 预估 | 依赖 |
|---|---|---|---|---|---|
| C0 | 存量确认：MQ-R9 启动验证、PG-R5 分区授权核对（均已完成） | MQ-R9、PG-R5 | 无条件 | 0.5 天 | — |
| C1 | Kafka 客户端统一安全配置（已合入 #1565，真实 SASL/TLS broker 待联验） | MQ-R1、MQ-R2、MQ-R9 | Kafka 需认证/TLS，或 MQ-R9 确认 | 1.5–2 天 | C0 |
| C2 | Kafka topic 预建加固与排空切换手册（已实施，排空切换待目标环境演练） | MQ-R3、MQ-R4、MQ-R5 | 任何 Kafka 切换 | 1 天 | — |
| C3 | S3 对外 endpoint、凭据模式、探针与 TTL（已实施） | S3-R1/R2/R3/R4/R5/R7 | 托管对象存储 | 2 天 | — |
| C4 | Redis 驱逐策略自检；cluster 兼容（自检已实施；cluster 分支未触发） | RD-R2、RD-R1、RD-R4 | 自检无条件；cluster 部分仅目标为 cluster | 0.5 天 + 1.5 天 | — |
| C5 | PG 副本监控修正、受限角色演练、PITR（代码已实施；运维项未执行） | PG-R1/R2/R3/R4/R6 | 托管 PG | 1 天代码 + 运维 | C0 |
| C6 | 目标环境 smoke 与故障演练 | MQ-R6/R7/R8、RD-R3、全部“需实测” | 切换前 | 2–3 天 | 对应批次 |

建议顺序：C0 → C2 / C3 / C4 自检并行 → C1 → C5 → C6。C1 改动面最大，放在 C0 确认 MQ-R9 之后统一设计。

### 10.3 C0 存量确认

- **MQ-R9**（已确认并修复）：静态核对依赖树与 bean 声明即可确认——orchestrator 只有 `spring-kafka`、无 `spring-boot-kafka`，全仓 `KafkaAdmin` 仅 trigger / console 声明；`KafkaOffsetSensorPolicy` 的 `@ConditionalOnBean(KafkaAdmin.class)` 挂在组件扫描的 `@Component` 上，实际不成立。修复见 §10.4 与 §15，不再需要启动确认。
- **PG-R5**（已确认并决策）：在一次性 `postgres:17.11` 容器按 `create_biz_tables.sql` + `rls-phase-a.sql` 建库建角色后，`batch_business_writer` 不具备父表属主，也没有 schema `CREATE`；直接执行生产 DDL 报 `permission denied for schema batch`，仅补 schema `CREATE` 后仍报 `42501 must be owner of table process_staging`。写入未预建分区的日期会静默落入 `process_staging_default`。实测授予属主后该角色可 `DISABLE ROW LEVEL SECURITY`，且属主转回会丢失显式 ACL，故决定**由 owner 预建分区**，运行角色只保留 DML；owner 创建的分区经 `ALTER DEFAULT PRIVILEGES` 自动对 writer 生效。证据见[演练记录](../verifications/process-staging-partition-owner-drill-2026-12-12.md)。后续已落地 owner 侧维护 SQL、应用侧关闭开关与只读复核脚本，见 §16；目标环境的实际调度与账号复核仍未执行。

### 10.4 C1 Kafka 客户端统一安全配置

设计（已实现，实施记录见 §15）：

1. `KafkaConnectionProperties`（`spring.kafka` 前缀）新增 `Map<String, String> properties`，绑定 Spring Boot 标准键 `spring.kafka.properties.*`，缺省为空；同时新增 `admin.properties` 绑定 `spring.kafka.admin.properties.*`，用于覆盖 Admin 专属参数（如 `request.timeout.ms`）。
2. `batch-common` 新增 `BatchKafkaClientSupport`，提供 `adminConfig(...)` 与 `stringConsumerConfig(...)`，统一返回 bootstrap + 公共属性 + String 反序列化器；Spring Kafka 采用可选依赖，使用原生配置键和类名字符串。
3. `batch-common` 新增 `BatchKafkaAdminAutoConfiguration`：当 classpath 存在 `KafkaAdmin` 且 `spring.kafka.bootstrap-servers` 已配置时，提供唯一共享 `KafkaAdmin`；使用方自定义同类型 bean 时通过 `@ConditionalOnMissingBean` 退让。
4. 接入点：
   - 消费者：`KafkaConsumerConfiguration`、`OrchestratorKafkaConsumerConfiguration`、`ConsoleKafkaConfiguration` 以 `BatchKafkaClientSupport` 为基础，再写各自专属键。
   - Admin：删除 trigger / console 各自 bootstrap-only 的 `KafkaAdmin`；trigger / console / orchestrator 统一使用共享 `BatchKafkaAdminAutoConfiguration`。
   - 生产端：`BatchKafkaProducerSupport` 先合并公共属性，再由 `spring.kafka.producer.properties.*` 覆盖，保持现有覆盖优先级；所有生产端调用点改用 `KafkaConnectionProperties` 重载。
5. orchestrator：`KafkaOffsetSensorPolicy` 去掉 `@Component` / `@ConditionalOnBean`；新增 `KafkaOffsetSensorConfiguration`，在 `@ConditionalOnProperty` 成立时以 `@Bean` 显式注入 `KafkaAdmin`，让缺少 Admin 连接配置在启动期暴露。
6. worker：`KafkaConsumerConfiguration` 的 consumer / producer 工厂接入 `KafkaConnectionProperties`；`WorkerKafkaProperties` 继续绑定模块专属 `spring.kafka.{consumer,listener}.*`，不重复定义公共连接字段。
7. MSK IAM 需额外引入 `aws-msk-iam-auth`，只在目标确定为 MSK IAM 时单独评估，不纳入本批。

测试：

- 各工厂单测：公共属性为空时配置 Map 与现状逐键一致；设置 `security.protocol=SASL_SSL` 时出现在消费者、Admin、生产者三类配置中；专属键优先级不变。
- orchestrator 装配：`ApplicationContextRunner` 断言开关开启时 `SensorPolicyRegistry.resolve(KAFKA_OFFSET)` 非空，关闭时为空。
- 门禁：`check-config-governance.py`、`check-dependency-boundaries.py`、`check-module-test-coverage.sh`。

验收目标包括 PLAINTEXT 本地全量用例，实际范围见 §15。共享 Admin / 消费者 / 生产者配置单测通过；console 积压页面与健康探针仍使用同一 `KafkaAdmin`。SASL 目标环境实测仍未执行，列入 §13。

### 10.5 C2 Kafka topic 预建与排空切换

脚本（`scripts/data/init-kafka-topics.sh`）：

- 保持 RF 默认 `1`；新增校验：`RF > broker 数` 时失败退出；broker 数 ≥ 3 且 RF < 3 或 `min.insync` 为空时输出 WARN。
- 直达 topic：在运行手册中明确“每个自定义 worker ID 都必须进入 `KAFKA_DIRECT_WORKER_TOPICS`”，并给出从平台库导出现有 worker ID 清单的查询。

切换手册（写入对应 runbook，不改代码）：

1. 新集群执行 topic 脚本（显式 RF=3、`min.insync.replicas=2`、直达 topic 清单），比对 topic 与分区数。
2. 暂停 trigger 发布与 outbox relay，等待旧集群所有消费组 lag 归零。
3. 切换 bootstrap 配置并滚动重启；**不镜像历史消息**，新集群 topic 为空，`earliest` 不会重放。
4. 恢复 outbox relay：DB 中未发送的 outbox 事件会自然投递到新集群。
5. 回滚：反向执行步骤 2–4，旧集群数据保留到观察期结束。

验收：演练记录包含排空耗时、切换后首条消息延迟、DLQ 无新增。

### 10.6 C3 对象存储

1. **对外 endpoint**：`S3StorageProperties` 新增 `publicEndpoint`（`BATCH_C3_PUBLIC_ENDPOINT`，缺省回退 `endpoint`）。只有 `S3AutoConfiguration#s3Presigner` 使用它，`S3Client` 继续用内部 `endpoint`；不改 `S3ObjectStore` 构造签名。
2. **凭据模式**：新增 `credentialsMode=static|default-chain`（默认 `static`）。`default-chain` 使用 SDK `DefaultCredentialsProvider`（环境变量、Web Identity/IRSA、容器、实例角色）；IRSA 需加 `software.amazon.awssdk:sts` 运行时依赖。`validateCredentialsInProduction` 只对 `static` 生效。OSS/COS 的实例角色不在 AWS 凭据链内，继续用静态密钥。
3. **建桶护栏**：默认值不变；生产类 profile 下 `auto-create-bucket=true` 时启动 WARN 提示，不阻断（自建 MinIO 生产仍可能需要自动建桶）。
4. **探针**：`ObjectStoreStartupCheck` 增加 `copy` 与 `getFrom` 校验；新增可选开关 `verify-presign-reachable`（默认 `false`），开启后由服务端对预签名 URL 发一次 GET。注意：这只证明服务端网络可达，浏览器可达性仍需 C6 人工验证。
5. **TTL 上限**：`presign-expiry-seconds` 增加 `@Max(604800)` 校验，启动期失败优于运行期报错。
6. **批删**：`deleteBatchOrFallback` 检查 `DeleteObjectsResponse.errors()`，非空时按首个失败 key 抛出映射异常。

测试：`S3AutoConfiguration` 单测覆盖 publicEndpoint 回退与覆盖、两种凭据模式；MinIO Testcontainers 验证 presign 主机为 publicEndpoint 且可下载；批删逐键错误用 mock 响应覆盖。

验收：本地 `publicEndpoint` 不设时生成的 URL 与现在一致；设为 `http://localhost:19000` 后，容器内服务生成的链接在宿主浏览器可下载。

### 10.7 C4 Redis

无条件部分：

- **驱逐策略自检**：启动时尝试 `CONFIG GET maxmemory-policy`，非 `noeviction` 时 WARN（`volatile-*` 同样不安全：锁键、限流与幂等键都带 TTL，会被优先驱逐）；命令被禁用时输出 INFO“无法确认，请按运维基线核对”，**不阻断启动**。
- **运维基线**：在部署文档中写明 `maxmemory-policy=noeviction` 为必须项；内存容量按“锁 + 限流 + 幂等 + 缓存”合计规划。

仅目标为 cluster 时：

- **Bucket4j**：`Bucket4jRateLimitConfig` 识别 `RedisClusterClient`，改用 cluster 连接构造 `LettuceBasedProxyManager`（以 bucket4j 8.20 lettuce 模块实际 API 为准，实施前先写 spike 确认）。
- **SCAN 与批删**：`RedisKeyUtils` 在 cluster 下逐个主节点扫描并按 slot 分组删除。
- **pipeline**：为 `OrchestratorRedisSupport#entriesBatchOrNull` 与 `ConsoleRealtimeReplayStore` 补 cluster 集成用例；不兼容时改为逐 key 调用（数据量小，性能影响可接受）。

验收：单节点本地用例全部通过；cluster 用例覆盖限流、SCAN 清理、replay 写入。

### 10.8 C5 PostgreSQL

1. **副本监控（代码）**：`ReplicaLagMonitor` 启动时检测当前账号能否观测复制状态（超级用户或具备 `pg_read_all_stats`）。不可观测时 gauge 置 `-1`、只 WARN 一次、**不隔离副本**。新增 `quarantine-on-no-streaming-replicas`（默认 `true`，保持现状），托管 PG 可设为 `false`。可选增强：改为在副本侧查询 `now() - pg_last_xact_replay_timestamp()`，与托管服务的复制方式无关。
2. **受限角色演练（运维）**：在目标托管 PG 上按 `platform-control-plane-roles.sql`、`platform-worker-roles.sql` 建运行时角色，Flyway 使用 owner 账号，重跑[控制面受限角色演练](../verifications/platform-control-plane-restricted-role-drill-2026-11-05.md)，重点覆盖跨租户平台任务。
3. **迁移权限（运维）**：确认扩展白名单含 `pg_trgm`；owner 账号能建 `SECURITY DEFINER` 函数与策略。
4. **备份（运维）**：用平台 PITR 替代 `pg-backup.sh`，在 staging 完成一次恢复演练，并更新 `backup-and-pitr.md`。
5. **TLS（配置）**：JDBC URL 加 `sslmode=verify-full`，证书经 Secret 挂载。
6. **process_staging 分区预建（运维，PG-R5）**：受限业务角色只保留 schema `USAGE` 与父表 DML；由业务库 owner 侧按日运行 [`add-future-process-staging-partitions.sql`](../../scripts/db/business/add-future-process-staging-partitions.sql) 预建日分区并启用/强制 RLS，提前量覆盖最长停机窗口；应用侧设 `partition-maintenance-enabled=false`。切换前以实际业务账号运行 [`check-process-staging-partition-privileges.sql`](../../scripts/db/business/check-process-staging-partition-privileges.sql)，操作步骤见[分区运维手册](../runbook/pg-table-partitioning.md#processstaging-日分区业务库)。授予属主已被否决（可关闭 RLS、属主回转让 writer 丢失显式 ACL），见[演练记录](../verifications/process-staging-partition-owner-drill-2026-12-12.md)。

验收：副本监控单测覆盖“有副本 / 无副本 / 无权限”三种分支；演练记录写入 `docs/verifications/`。

### 10.9 C6 目标环境验证

| 组件 | 验证项 |
|---|---|
| 对象存储 | put、get、range 读、copy、list、presign GET（浏览器下载）、批删；最小权限下无建桶权限时启动表现 |
| Kafka | outbox 排空切换演练；积压查询精度；租约围栏与重平衡用例；幂等生产者参数 |
| Redis | 主从切换演练（记录 503 窗口）；锁键在内存压力下不被驱逐；Lua 与 pub/sub |
| PG | 受限角色全链路；PITR 恢复；副本监控指标；分区创建 |

## 11. 本地环境影响与验证门禁

本地基线：S3 为 `http://localhost:19000`、bucket `batch-dev`、path-style 与 auto-create 开启（`batch-defaults.yml:350-361`；容器内 `http://minio:9000`，`deploy/docker/compose/app.yml:37`）；Kafka 为 PLAINTEXT 单 broker（`docker-compose.yml:233-238`），`kafka-init` 显式传 RF=1（`docker-compose.yml:273`）；Valkey 单节点 `--maxmemory-policy noeviction`（`docker-compose.yml:408-409`）。

| 改动 | 本地影响 | 说明 |
|---|---|---|
| C1 Kafka 通用配置 | 无 | 缺省为空即 PLAINTEXT；不得引入必填安全字段 |
| C2 脚本校验 | 无 | RF 默认仍为 1；单 broker 下 RF=1 通过校验 |
| C3 publicEndpoint / 凭据模式 / 探针 | 无 | 缺省回退；`default-chain` 不是默认值。顺带可修复容器内生成 `minio:9000` 链接、宿主浏览器不可达的问题 |
| C3 建桶护栏 | 无 | 仅生产类 profile WARN |
| C4 驱逐策略自检 | 无 | 本地已是 `noeviction` |
| C4 cluster 分支 | 无 | 单节点不进入 cluster 分支 |
| C5 副本监控 | 无 | 默认值保持现有隔离行为 |

红线：**不翻转 `auto-create-bucket` 默认值；不修改 topic 脚本 RF 默认值。** 两者一旦翻转，IDE 直连或单 broker 直接跑脚本会失败。

实施时需同步的门禁与测试：

1. 新增 `@ConfigurationProperties` 类或字段影响注册表时，运行 `check-config-governance.py --write`。
2. 新环境变量只写 `batch-defaults.yml` 时无需同步 Compose/Helm；同时写入 `app.yml` 时，`check-config-defaults-sync.py` 要求默认值一致。
3. `BatchKafkaProducerSupportTest` 使用 `containsEntry` 断言，新增可选键不会破坏。
4. S3 测试直接构造 `new S3ObjectStore(client, presigner, props)`（`S3ObjectStoreExceptionMappingTest.java:56`、`PreprocessStepObjectLoadIntegrationTest.java:115`），publicEndpoint 只放在自动装配层。
5. 新增测试 profile 默认值必须落在 `batch-test-support/src/main/resources/batch-test-defaults.yml`，否则 `check-test-config-sources.py` 会报重复定义。

## 12. 切换前检查清单

通用：

- [ ] 明确目标场景（§8.2 A/B）与每个组件的目标产品、部署形态。
- [ ] 按 §8.2 触发条件确认需要的批次已合入并通过验收。

对象存储：

- [ ] `region`、`path-style-enabled`、`auto-create-bucket=false` 已按目标设置，桶已预建并验证最小权限。
- [ ] `public-endpoint` 已设置，浏览器可下载预签名链接（S3-R1）。
- [ ] 凭据方案已确定（静态密钥或 `default-chain`）（S3-R2）。
- [ ] 已配置桶生命周期规则清理未完成分片（S3-R6）。

Kafka：

- [ ] 安全协议配置已在目标环境消费者、Admin、生产者三类客户端生效（C1）。
- [ ] 现有 KAFKA_OFFSET 定义及在途快照已核对，主题授权列表在所有 Orchestrator 副本生效。
- [ ] 新集群 topic 已用 RF=3、`min.insync.replicas=2` 与完整直达 topic 清单创建（C2）。
- [ ] 排空切换与回滚手册已演练（MQ-R4）。
- [ ] 租约围栏与重平衡用例在目标集群回归（MQ-R6）。

Redis：

- [ ] 目标形态已确认（单点 / Sentinel / cluster）（RD-R1）。
- [ ] `maxmemory-policy=noeviction` 已锁定（RD-R2）。
- [ ] 主从切换已演练，503 窗口已记录（RD-R3）。

PostgreSQL：

- [ ] 运行时角色与 owner 账号已拆分，受限角色演练通过（PG-R1）。
- [ ] `pg_trgm` 与函数/策略创建权限已确认（PG-R2）。
- [ ] 副本监控在目标环境指标正确，未误隔离副本（PG-R3）。
- [ ] 平台 PITR 恢复演练完成（PG-R4）。
- [ ] 业务库 `batch.process_staging` 日分区由 owner 侧预建并调度，运行角色无 schema `CREATE`、非父表属主（PG-R5）。
- [ ] PROCESS 已设 `partition-maintenance-enabled=false`，并以实际业务账号通过 `check-process-staging-partition-privileges.sql`。
- [ ] `sslmode` 已启用（PG-R6）。

## 13. 未验证项

- 所有候选产品均未实际启动，结论基于代码静态核对与产品公开能力；标记“需实测”的项必须在目标环境复现。
- MQ-R9 已由依赖树与 bean 声明确认并修复；SASL/TLS 目标环境实测仍未执行，共享 Admin/消费者/生产者只完成配置层单测。
- bucket4j cluster API、Spring Data Redis cluster 下 SCAN/pipeline 行为未做 spike。
- PG-R5 的 owner 侧维护 SQL、应用侧关闭开关与只读复核脚本已完成本地一次性容器验证；目标托管 PG、实际业务账号、cron/告警接入与切换演练仍未执行。
- 未量化成本，未测算切换停机与回滚窗口。

## 14. 修订记录

| 日期 | 修订 |
|---|---|
| 2026-12-12 | 初版：端口收敛评估（§1–§7） |
| 2026-12-12 | 追加同协议替换核查与逐能力风险排查 |
| 2026-12-12 | 按代码逐条复核并重组 §8–§14：Kafka 生产端已有配置通道，需改代码收窄为 5 处；S3-R4 降为 P3；`presignPut` 无生产调用方；Redis 可只改配置，cluster 唯一硬阻断为 Bucket4j；MQ-R4 仅在镜像历史消息时重放；补 PG 逐能力排查（PG-R1..R6）与存量疑似缺陷 MQ-R9；新增整改方案（C0–C6）与切换前检查清单。此前“全仓无 Redis `KEYS`”“`setIfAbsent` 为原子 `SET NX PX`”“checksum 有 `WHEN_REQUIRED` 兜底”三项澄清保留在台账非风险项中 |
| 2026-12-12 | C1 工作区复核与整改：确认并修复 MQ-R9（共享 `KafkaAdmin` + `KafkaOffsetSensorConfiguration`），统一 orchestrator / trigger / console / worker 的 Admin、Producer、Consumer 连接配置；修复 Worker `enable.auto.commit` 冲突导致的监听容器启动回归，补齐 Compose SASL/TLS 参数透传。真实 SASL/TLS broker 联验仍待执行，见 §15 |
| 2026-12-12 | C0 PG-R5 演练与决策：受限业务角色无 schema `CREATE`、非父表属主，分区 DDL 报 42501；未预建日期静默落 DEFAULT。授予属主可关闭 RLS、属主回转让 writer 丢失显式 ACL，故选择由 owner 预建分区，见[演练记录](../verifications/process-staging-partition-owner-drill-2026-12-12.md) |
| 2026-12-12 | PG-R5 后续实施：新增 owner 侧幂等分区维护脚本、受限角色只读复核脚本、`partition-maintenance-enabled` 开关（默认 true）、Compose/Helm 透传与运维切换清单；一次性容器验证幂等、DEFAULT 冲突非零退出和 writer 复核，见 §16 |
| 2026-12-12 | C2–C5 实施：Kafka topic 脚本副本拓扑校验与排空切换手册；S3 对外 endpoint、default-chain 凭据、建桶生产告警、启动探针扩展、TTL 上限与批删错误检查；Redis 驱逐策略启动自检；PG 副本可观测性检测与无副本隔离开关。本地脚本与 Java 定向测试通过，目标环境验证与 C4 cluster 分支未执行，见 §17 |

## 15. C1 工作区代码复核与整改（2026-12-12）

基线为 `main` 提交 `29f9e064a` 加本地 Kafka 配置和装配变更。复核覆盖公共属性、生产者、消费者、管理客户端及 KAFKA_OFFSET 装配；本轮已按结论完成整改，未提交、未推送。

- **P1 · Worker 监听容器启动回归（已修复）。** 公共属性带 `enable.auto.commit=true` 时，Worker 消费者工厂保留该值，单条和批量监听仍使用 `MANUAL_IMMEDIATE`。通过当前构建产物在内存启动监听容器，复现 Spring Kafka 拒绝启动。现已在 `KafkaConsumerConfiguration#kafkaConsumerFactory` 合并公共属性后强制写入 `enable.auto.commit=false`，并新增冲突配置回归用例；该值与框架默认一致，不改变现有 PLAINTEXT 行为。
- **P2 · Compose 配置未接通（已修复）。** 用 `docker compose --profile apps --profile replica … config --format json` 渲染确认，宿主设置的 `SPRING_KAFKA_PROPERTIES_SECURITY_PROTOCOL` 未进入八个应用容器的环境。现已在 `deploy/docker/compose/app.yml` 的 `x-app-runtime-env` 增加 bare 透传键，覆盖 `security.protocol`、`sasl.*` 与 `ssl.truststore/keystore`；宿主未设置时 Compose 渲染为 `null`，不向容器注入空值。凭据仍经 `.env` / 既有密钥入口提供，不在仓库写入默认值。
- **发布验收。** KAFKA_OFFSET 开关打开时的策略注册单测通过。仓库默认配置已打开该开关，发布前核对已存在的定义及 Kafka Admin 查询权限。真实 SASL/TLS broker 的发布、消费和运维查询仍待联验。

整改验证：

- `./mvnw -pl batch-common,batch-trigger,batch-worker/core,batch-orchestrator -am -Dtest=BatchKafkaClientSupportTest,BatchKafkaProducerSupportTest,TriggerKafkaProducerConfigurationTest,KafkaConsumerConfigurationTest,KafkaOffsetSensorConfigurationTest -Dsurefire.failIfNoSpecifiedTests=false test`：15 项通过，覆盖共享客户端、生产者属性合并、Admin 安全属性、KAFKA_OFFSET 注册与 Worker 自动提交冲突。
- `docker compose -f docker-compose.yml -f deploy/docker/compose/app.yml --profile apps --profile replica config --format json`：设置安全协议时 8/8 应用容器收到该参数；未设置时属性值为 `null`，不注入空值。
- 未执行真实 SASL/TLS broker 联验，也不改变 `spring.kafka.bootstrap-servers` 默认值。

### 15.1 C1 二次复核（2026-12-12）

基线仍为 `29f9e064a` 加当前工作区。用本地编译产物和模拟环境变量验证，Worker 收到 `SASL_SSL` 且仍强制关闭自动提交。以下为整改前的证据，整改状态见 §15.2。前两项来自原有探测逻辑，本次显式装配后在默认配置下生效。

| 优先级 | 证据与影响 | 建议验收 |
|---|---|---|
| P1 | `KafkaOffsetSensorPolicy.probe` 只按 Admin 超时等待。用模拟 Admin 延迟 150 ms 返回，剩余 1000 ms 时耗时 166 ms 并命中，剩余 30 ms 时耗时 154 ms 仍命中。`SensorPollScheduler` 整批复用扫描时间，`SensorStateMachine` 探测后未重查截止时间，可能按成功推进下游。 | 每个节点重新取时，按剩余时间限制探测，落终态前核对截止时间。覆盖批内排队过期、迟到命中以及 FAIL 和 SKIP_DOWNSTREAM 两种处置。 |
| P1 条件风险 | 租户管理员可配置 WAIT，`WorkflowWaitSensorSpecValidator` 未校验 topic 归属，策略用共享 Admin 查询并输出位点。若账号可访问多个租户的专用 topic，工作流可能受其他租户数据进度驱动。源码确认，未验证目标集群授权。 | 明确租户专用及共享 topic 的授权，在执行前校验并覆盖历史定义。未授权时不发起查询。 |
| P2 | `KafkaConnectionProperties` 在治理目录和 Console 运行时目录中仍为 PUBLIC。用合成值确认外层 `toString()` 包含公共 JAAS 和 Admin 私钥密码。未观察到真实凭据输出。 | 将含凭据的配置登记为 SECRET，重生成两份目录，验证内外层字符串均不含敏感值。 |
| P2 | 本地和外部 Compose 用 `config --format json` 渲染，协议、JAAS、密钥库位置和库密码均为 8/8，独立的 `SPRING_KAFKA_PROPERTIES_SSL_KEY_PASSWORD` 为 0/8。私钥密码与库密码不同的客户端证书场景仍缺配置。 | 补齐私钥密码传递并说明证书挂载方式，在独立密码场景验证双向 TLS。 |

规约检查中，`python3 scripts/ci/check-empty-checks.py` 退出 1，命中 `BatchKafkaProducerSupport.java:66` 和 `BatchKafkaClientSupport.java:52`，按编码规范 §1.8 使用 `EmptyValues.isNotEmpty`。环境变量、配置治理、Helm 环境同步、配置默认值、开关登记、生产覆盖安全六项脚本通过。配置治理脚本只核对扫描结果与目录一致，未识别上述敏感级别偏差。未跑全量 CI、真实 broker 或生产验证。

### 15.2 C1 二次整改与复验（2026-12-12）

范围为 §15.1 的四项问题与两处空判断。基线为 `main@29f9e064a` 加当前工作区。

- WAIT 的扫描时间只用于领取。状态机在取到单个节点后、探测完成后独立采样时间，到期优先执行 FAIL 或 SKIP_DOWNSTREAM。Kafka 请求与本地等待共享预算。再次模拟延迟 150 ms 的响应，剩余 1000 ms 时 165 ms 命中，剩余 30 ms 时 30 ms 返回 NOT_YET。状态机测试覆盖排队到期和两种迟到结算。
- 图校验与运行时共同使用 `batch.sensor.kafka-topic-grants`，按完整物理主题和租户区分大小写，默认拒绝。发布前按[部署手册](../runbook/docker-deployment.md)清点历史定义、在途快照和授权，配置后滚动重启全部 Orchestrator。未配置将导致相关图校验失败，旧快照不会发出越权查询。
- 连接和生产者属性在生成的治理目录、Console 目录中均为 SECRET，公共、管理端、生产者配置的字符串输出排除原生属性。两处集合空判断改用 `EmptyValues.isNotEmpty`。
- 本地 Compose 与外部依赖 Overlay 分别执行 `docker compose … config --format json`，配置和未配置两种场景均符合预期，8/8 应用可接收独立私钥密码，授权配置仅传给 Orchestrator。用临时 JKS 与不同的库密码和私钥密码验证 Kafka Admin、Consumer、Producer 的 TLS 引擎初始化，缺私钥密码时按预期出现 `UnrecoverableKeyException`。
- 回归先行已复现两种迟到命中、未授权探测和配置字符串包含占位凭据。首次扩展测试中 Orchestrator 的 Mockito 不支持静态模拟，改用可注入的客户端工厂后定向复跑通过。文档变更同步检查首次指出 ADR 缺工程变更记录，补入 `docs/changelog.md` 后复跑通过。
- `python3 scripts/ci/check-empty-checks.py`、配置及环境治理、模块依赖、代码可读性、控制流、日志、注入、测试规约、Spotless 与 `git diff --check` 通过。未运行全量 CI，未连接目标环境的 SASL/TLS broker，未验证真实凭据、证书挂载与滚动切换。

最终定向回归执行下列命令，125 项通过（含 13 项隔离集成测试），无失败、错误或跳过。覆盖真实 PostgreSQL 事务与 Kafka 位点、结算围栏、图校验、超时处理、客户端配置及 Console 运行时目录。

```bash
./mvnw -o -B -ntp -pl batch-common,batch-orchestrator,batch-console-api,batch-trigger,batch-worker/core -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BatchKafkaClientSupportTest,BatchKafkaProducerSupportTest,ConfigurationGovernanceCatalogTest,SensorStateMachineTest,SensorPollSchedulerTest,KafkaOffsetSensorPolicyTest,KafkaOffsetSensorConfigurationTest,WorkflowGraphValidatorTest,WorkflowWaitSensorSpecValidatorTest,SensorPolicyRegistryTest,TriggerKafkaProducerConfigurationTest,KafkaConsumerConfigurationTest,DefaultConsoleKafkaLagQueryServiceTest,DefaultConsolePlatformHealthProbeTest,KafkaTriggerLaunchLagQueryAdapterTest,SensorProbeTransactionExecutorIntegrationTest,TriggerRecoveryKafkaOffsetIntegrationTest test
```

另执行 `./mvnw -o -B -ntp -pl batch-console-api -am -Dtest=PositionalArgsConventionTest -Dsurefire.failIfNoSpecifiedTests=false test`，调用参数与嵌套表达式规约 6 项通过，无跳过。

## 16. PG-R5 后续实施（2026-12-12）

按 §10.3 决策落地 owner 侧维护、应用侧降级与目标环境复核入口；不改变缺省行为，不提交或改动目标环境。

### 16.1 变更

| 变更 | 位置 | 作用 |
|---|---|---|
| owner 侧日分区维护 | `scripts/db/business/add-future-process-staging-partitions.sql` | 按 `[今天, 今天+days_ahead]` 幂等创建分区、启用/强制 strict RLS、重建 policy；要求同一 owner 执行，逐分区校验 writer DML；失败非零退出，DEFAULT 冲突给出受控处置提示 |
| 受限角色只读复核 | `scripts/db/business/check-process-staging-partition-privileges.sql` | 以实际业务账号检查非超级用户/非 BYPASSRLS、非属主及非属主成员、无 schema `CREATE`、DML、RLS/FORCE/policy 与覆盖窗口内日分区 |
| 应用侧关闭开关 | `ProcessStagingCleanupProperties.partition-maintenance-enabled` | 默认 `true` 保持现状；`false` 时跳过 `maintainPartitions()`，不再每轮尝试无权限 DDL |
| 部署透传 | `application.yml`、Compose `worker-process`、Helm `workerProcess.stagingCleanup.partitionMaintenanceEnabled`、`.env.example` | 受限角色部署可显式关闭；Helm 用 `dig` 保留显式 `false` |
| 启动审计 | `ProcessStagingStartupAuditContributor` | `details` 增加 `partitionMaintenanceEnabled`，运维可见当前模式 |
| 运维手册 | `docs/runbook/pg-table-partitioning.md`、`multi-tenant-rls.md` | 两种维护方式、cron 示例、DEFAULT 处置、切换前四步与巡检 SQL |

### 16.2 本地验证

一次性 `postgres:17.11` 容器，按 `create_biz_tables.sql` + `rls-phase-a.sql` 建库建角色后执行：

| 场景 | 结果 |
|---|---|
| owner 运行维护脚本 `days_ahead=7` | 创建 8 个日分区（含今天），全部 `RLS=true`、`FORCE RLS=true` |
| 重复执行 | 退出 0，未重复创建 |
| writer 运行复核脚本 | 退出 0；`role=batch_business_writer, owner=batch_user` |
| owner 运行复核脚本 | 非零退出；命中超级用户、属主、schema `CREATE` 等 4 项 |
| writer 运行维护脚本 | 非零退出；`必须由 ... owner 执行` |
| `days_ahead` 超过已建窗口 | 非零退出；列出缺失日分区 |
| DEFAULT 已含未来日行后 attach | 非零退出；报 `DEFAULT 分区冲突` 并提示受控处置；同轮之前新建的分区整体回滚，既有分区保留 |
| owner 建分区后 writer 写入 | 落对应日分区；无租户上下文读取为 0 行 |

应用侧新增单测：关闭开关时 `maintainPartitions()` 不触达 Mapper；默认值为 `true`；启动审计输出新增字段。

### 16.3 未完成

- 目标托管 PG 上以实际业务账号运行复核脚本、安装 cron/告警并完成一次切换演练。
- 未在应用进程内验证关闭开关后的日志频率，仅验证逻辑跳过；未验证过期分区删除与 DEFAULT 行迁移（当前仍只预建，不 `DROP`）。

### 16.4 C0 交付复核与整改（2026-12-12）

复核范围：`27787a09b`（PG-R5 实施）。MQ-R9 与 PG-R5 的判断、决策和缺省行为（开关默认 `true`、Helm `dig` 保留显式 `false`）成立，C0 可关闭。复核发现的三项已在同分支整改：

| 级别 | 发现 | 整改 |
|---|---|---|
| P2 | owner 脚本在一个 `DO` 事务内对**已存在**分区也执行 `ENABLE/FORCE RLS` 与 `DROP/CREATE POLICY`，逐一申请 `ACCESS EXCLUSIVE` 并持有到事务结束，每日执行会锁住当天的热分区；未设 `lock_timeout`，遇长事务时排队的排他锁会阻塞后续读写 | 已存在分区先只读判定是否合规（挂在父表下、ENABLE + FORCE RLS、PUBLIC PERMISSIVE ALL 的 strict policy 同时约束租户与 generation、无 transition policy），合规则不执行任何 ALTER/POLICY；同名非分区表直接报错不自动 ATTACH；新增 `lock_timeout`（默认 `5s`）及 `55P03` 专门提示；结束输出 `created/repaired/unchanged` |
| P3 | 应用侧 `createDailyPartition` 每轮重建已存在分区的策略 | 同样“合规即 `RETURN`”，并在 DO 内 `set_config('lock_timeout','5s', true)` |
| P3 | 本地 Compose 的 worker-process 以 `batch_business_writer` 连接，分区维护默认 `true`。本地库实查：属主 `batch_user`、writer 为 `NOSUPERUSER NOBYPASSRLS`、只有 DEFAULT 分区，即每轮 WARN 且数据全落 DEFAULT（改动前已存在） | `business-db-bootstrap.sh` 在 RLS 之后以 owner 运行维护脚本预建 30 天日分区（`BIZ_PROCESS_STAGING_DAYS_AHEAD` 可调）。应用侧遇到已合规分区直接跳过，因此**不改 Compose 默认值**（改为 `false` 会与 `application.yml` 不一致，被 `check-config-defaults-sync.py` 拦截）。本地栈连续运行超过 30 天时重新执行启动脚本即可续建 |

验证：

- 先写回归、后改实现：`ProcessStagingMapperIntegrationTest` 新增“合规分区不重建策略且并发写锁不阻塞”“transition 分区修复为 strict、修复遇锁按 `55P03` 快速失败”“恒真 strict 策略必须修复”“日分区名与日期错位时拒绝维护”四个用例，17/17 通过；`ProcessStagingPartitionMaintenanceTest` 6/6 通过。
- 新增 `ProcessStagingPartitionScriptIntegrationTest`（真实 PostgreSQL 17 容器）覆盖 owner 维护与 writer 只读复核两个脚本：错位分区均非零退出、恒真策略被复核拒绝并由维护脚本重建、额外 PERMISSIVE 策略被双方拒绝、合规分区重复维护 `created=0/repaired=0/unchanged=1` 且策略 OID 与 relfilenode 不变，4/4 通过。
- 一次性 `postgres:17.11`（`create_biz_tables.sql` + `rls-phase-a.sql`）验证 owner 脚本：首次 `created=4`；重跑 `unchanged=4` 且策略 OID 不变；人为改成 transition 后 `repaired=1` 并恢复为 strict；另一会话对当天分区持 `ROW EXCLUSIVE` 时重跑 0s 完成；对父表持锁且需新建分区时，`lock_timeout=2s` 下 2s 非零退出并提示锁等待超时。
- 同库以 `batch_business_writer` 执行 Mapper 的 DO 块：已合规分区退出 0（不再 WARN），未预建日期仍按预期报权限不足；受限角色复核脚本退出 0。
- `python3 -m unittest scripts.ci.tests.test_sdk_orchestrator_e2e_scripts` 8 项通过，新增断言：分区预建在 RLS 之后执行。

未做：未在本地全栈重新执行启动脚本（本地现有库仍只有 DEFAULT 分区，下次 `up-apps.sh` / `start-all.sh` 时生效）；目标托管 PG 未验证。

## 17. C2–C5 实施与本地验证（2026-12-12）

基线：本地最新 `67f2b64c8`（含 #1565、#1566/#1567 与 PG-R5 策略加固），分支 `feature/infra-switch-c2-c5`。C1 已在 #1565 合入，本轮不重复修改；真实 SASL/TLS broker 联验仍未执行。以下批次只改配置缺省、脚本与运维文档，不改变本地 PLAINTEXT / 单机 Redis / 无副本 PG 的现有行为。

### 17.1 变更

| 批次 | 变更 | 位置 |
|---|---|---|
| C2 | RF>1 或显式 `min.insync.replicas` 时探测 broker 数；RF/min.insync 非正整数、min.insync>RF、RF>broker 数退出 2，broker 数不可确认时只 WARN；broker≥3 且 RF<3 或缺 min.insync 输出 WARN；新增 broker CLI 覆盖入口与脚本单测 | `scripts/data/init-kafka-topics.sh`、`scripts/ci/tests/test_init_kafka_topics.py` |
| C2 | 新增 topic 预建、自定义 worker 直连 topic 清单 SQL、排空切换与回滚手册 | `docs/runbook/kafka-cluster-cutover.md`、`docs/runbook/README.md` |
| C3 | 新增 `public-endpoint`（缺省回退 `endpoint`，仅预签名使用）；`credentials-mode=static\|default-chain`；生产 profile 下 `auto-create-bucket=true` WARN；启动自检增加 copy、getFrom 与可选 `verify-presign-reachable`；`presign-expiry-seconds` 增加 `@Max(604800)`；批量删除检查逐键 `errors()` | `S3StorageProperties`、`S3AutoConfiguration`、`ObjectStoreStartupCheck`、`S3ObjectStore`、`FileGovernanceProperties`、`batch-defaults.yml` |
| C3 | `default-chain` 需要 IRSA / Web Identity 运行时，新增 `software.amazon.awssdk:sts` 运行时依赖；Compose `x-app-runtime-env` 与 Helm `objectStorage` 透传 public-endpoint / credentials-mode / verify-presign | `batch-common/pom.xml`、`deploy/docker/compose/app.yml`、`helm/batch-platform/values.yaml`、`configmap.yaml` |
| C4 | 启动查询 `CONFIG GET maxmemory-policy`，非 `noeviction` WARN，命令不可用 INFO，不阻断；`BATCH_REDIS_EVICTION_CHECK_ENABLED` 可关闭，并透传 Compose/Helm | `BatchRedisProperties`、`BatchRedisEvictionAutoConfiguration`、`RedisEvictionPolicyStartupCheck`、`batch-defaults.yml`、Compose/Helm；运维基线补入 `dependency-operations.md` |
| C5 | `ReplicaLagMonitor` 先检测复制状态可观测性；不可观测时 gauge 置 -1、只 WARN 一次且不隔离，权限补齐后下一次采样自动恢复；新增 `quarantine-on-no-streaming-replicas`（默认 true），Compose console 与 Helm readReplica 透传 | `ReplicaLagMonitor`、`ReplicaLagMonitorProperties`、`batch-console-api/application.yml`、Compose/Helm；`read-replica.md` 同步 |

C4 cluster 分支（Bucket4j cluster、SCAN/批删、pipeline）未实施：目标环境未确定 cluster，按 §10.7 的“仅目标为 cluster 时”条件不触发。C5 的受限角色演练、PITR 与目标托管 PG 复核属运维动作，本轮未执行。

### 17.2 本地验证

- 脚本单测：`python3 -m unittest scripts.ci.tests.test_init_kafka_topics`，7 项通过，覆盖 RF 超 broker 数失败、单 broker RF=1 兼容、3 broker 低 RF 告警、非数字 RF、RF=0、min.insync>RF 拒绝与 broker 数不可确认时只 WARN。
- C1 基线回归：`./mvnw -o -B -ntp -pl batch-common,batch-trigger,batch-worker/core,batch-orchestrator -am -Dtest=BatchKafkaClientSupportTest,BatchKafkaProducerSupportTest,TriggerKafkaProducerConfigurationTest,KafkaConsumerConfigurationTest,KafkaOffsetSensorConfigurationTest -Dsurefire.failIfNoSpecifiedTests=false test`，19 项通过（共享客户端 3、生产者 3、trigger 生产者 2、worker 消费者 7、orchestrator 位点装配 4），无失败或跳过；真实 SASL/TLS broker 仍未联验。
- Java 定向测试：`./mvnw -o -B -ntp -pl batch-common,batch-orchestrator,batch-console-api -am -Dtest=S3AutoConfigurationTest,ObjectStoreStartupCheckTest,S3ObjectStoreExceptionMappingTest,RedisEvictionPolicyStartupCheckTest,BatchRedisEvictionAutoConfigurationTest,ReplicaLagMonitorTest,ReplicaLagMonitorPropertiesTest,FileGovernancePropertiesValidationTest -Dsurefire.failIfNoSpecifiedTests=false test`，57 项通过（S3 配置 7、启动探针 11、S3 异常映射 12、Redis 自检 4、Redis 自检装配 2、副本监控 12、副本监控配置 6、预签名 TTL 校验 3），无失败、错误或跳过。覆盖 S3 public endpoint 回退/覆盖、`default-chain` 宽松绑定、copy/getFrom/presign 探针、批删逐键错误、Redis 自检装配、C5 有副本/无副本/无权限三分支与 TTL 上限。
- 部署入口渲染：Compose 渲染确认 S3 public-endpoint / credentials-mode / verify-presign 与 Redis 自检进入 8/8 应用容器，C5 开关进入 console-api；`helm template` 渲染出对应 ConfigMap 键。
- 可读性增量门禁：`BATCH_GOVERNANCE_BASE_SHA=67f2b64c8 ./mvnw -o -B -ntp -pl batch-console-api -Dtest=PositionalArgsConventionTest -Dsurefire.failIfNoSpecifiedTests=false test`，6 项通过；首次运行命中 `S3AutoConfiguration#credentialsProvider` 的三层嵌套返回表达式，已提取 `AwsBasicCredentials` 局部变量后复跑通过。
- 静态门禁：`check-config-governance.py --write`（150 项配置）、`check-dependency-boundaries.py`、`check-script-governance.py`、`check-config-defaults-sync.py`、`check-helm-env-sync.py`、`check-feature-switch-registry.py`、`check-env-variable-governance.py`、`check-empty-checks.py`、`check-java-control-flow.py`、`check-java-logging-governance.py`、`check-java-lombok-injection.py`、`check-java-structured-string-concat.py`、`check-java-governance-test-coverage.py`、`check-docs-structure.py`、`check-changelog-sync.py --base 67f2b64c8` 均通过；`git diff --check` 无输出。
- 未执行：真实 SASL/TLS broker、真实托管 S3 / IAM 凭据链、Redis cluster、托管 PG 受限角色与 PITR 演练、全量 CI / Full Gate / Sonar。

### 17.3 未验证项

- `default-chain` 只验证了配置选择与装配路径，未在真实 IRSA/STS 环境解析凭据。
- `public-endpoint` 未用真实浏览器下载预签名 URL；`verify-presign-reachable` 只验证失败分支。
- 未在真实 3 broker 集群执行 topic 脚本；排空切换手册未演练。
- Redis 自检未在禁用 `CONFIG` 的真实托管实例上验证，只覆盖异常不阻断分支。
- 对象存储启动探针要求 `copy` 与 `getFrom`；未在极端 S3 兼容后端或 NAS 上验证，若目标后端不支持需评估是否关闭/放宽该探针。
- Redis 自检在 Redis 不可达时受 `spring.data.redis.timeout` 限制（默认 10s），未在真实托管 Redis 上验证。
- PG 副本监控未在托管 PG 上验证；`pg_read_all_stats` 权限与只读副本可见性仍需目标环境确认。
