# 生产高可用就绪 Checklist(P0 / P1)

> 状态口径：本文区分“应用代码/部署材料已具备”和“目标环境已实际部署并演练”。本地脚本或 Helm 文件存在，不等于生产 HA 已验收；“运维件未落地”也不表示应用代码缺失。当前未闭环事项统一登记在 [`../analysis/todo-master.md`](../plans/todo-master.md)。

> 上生产前逐项过。**核心结论**:应用层(调度主备 / 幂等 / 任务恢复 / Kafka 重复消费 / 降级)在本仓**已建好**;真实短板全在**基础件 HA**,且这些**与 Citus 正交**(单机 PG 生产同样需要)。Citus 是扩展不是 HA,不在本清单 P0/P1。
>
> 每项分:**① 运维件(部署/可选托管)** + **② 应用侧(代码/配置,本仓状态)** + **验证** + **回滚**。

## 0. 部署模型(先明确)

- **应用 8 服务**:K8s 容器多副本(Helm `helm/batch-platform`,叠加生产策略和站点私有 values)。部署材料已具备；目标集群验收见下文。
- **基础件**:应用只连服务地址，具体 endpoint 由站点私有 values 提供，**chart 不自建**。两条路可混用:
  - **K8s operator 自托管容器**:PG=CloudNativePG/Patroni、Kafka=Strimzi、Redis=redis-operator/Sentinel、MinIO=MinIO-Operator。
  - **云托管(非容器)**:Aurora/RDS、MSK、ElastiCache、S3——改 url/bootstrap 即可,应用零改动。**团队小优先托管,省 P0 一大半运维。**

---

## P0(没有这些不谈生产 HA;与 Citus 无关、都得做)

### P0-1 Kafka 多 broker + RF≥3
- **现状**:dev compose 默认单 broker、RF=1(单机 dev 默认,不变)。**配置已就位**——多 broker / RF=3 / min.insync=2 的可部署配置全部落地,不再"靠 ops 凭空建":
  - **prod(K8s)**:`deploy/ha/20-kafka-strimzi.yaml`(Strimzi `KafkaNodePool` replicas=3 + `Kafka` CR `default.replication.factor=3` / `min.insync.replicas=2` / offsets/txn 内部 topic RF=3 / `auto.create.topics.enable=false`)。
  - **本地演练**:`docker-compose.kafka-ha.yml`(可选 override,3 broker + RF=3 + min.insync=2,**默认不启用**,单 broker dev 不受影响)。
  - **topic 创建**:`scripts/data/init-kafka-topics.sh` / `init-tenant-topics.sh` 的 RF 与 min.insync.replicas 均**可配**(`KAFKA_TOPIC_REPLICATION_FACTOR` 默认 1 / `KAFKA_TOPIC_MIN_INSYNC_REPLICAS` 默认空;prod 设 3 / 2,建 topic 时随 `--config min.insync.replicas=2` 一并落地)。
  - **helm**:`helm/values-prod.yaml` `kafka.broker.{replicas=3,replicationFactor=3,minInsyncReplicas=2}` 声明期望拓扑(chart 不自建 broker,值须与 Strimzi CR 一致)。
- **① 运维件(ops 启用步骤)**:① 装 Strimzi operator(`scripts/ha/install-operators.sh`);② 改 `deploy/ha/20-kafka-strimzi.yaml` 占位符(`STORAGE_CLASS` 等)后 `scripts/ha/apply-stage123.sh`;③ 建业务 topic 时带 `KAFKA_TOPIC_REPLICATION_FACTOR=3 KAFKA_TOPIC_MIN_INSYNC_REPLICAS=2`;④ 存量 RF=1 topic 用 `kafka-reassign-partitions` 提到 RF=3。MSK 路径:3-AZ broker,topic/内部 topic RF=3 + min.insync=2 同理。topic 脚本会拒绝 RF 大于 broker 数，并对 3 broker 仍用低 RF 或缺 min.insync 输出 WARN；完整预建、直连 worker 清单与排空切换见 [Kafka 预建与切换](kafka-cluster-cutover.md)。
- **② 应用侧**:✅ **已做**——producer `acks=all` + `enable.idempotence=true` + `retries=5` + `delivery.timeout.ms`(`batch-defaults.yml`);consumer `ack-mode=manual_immediate`(at-least-once)+ CLAIM 唯一性防重复执行。
- **RPO 目标**:**RF=3 + min.insync.replicas=2 + producer acks=all 下,已确认(acked)的在途事件 RPO=0(0 丢)**——写入要求至少 2 个同步副本落盘才返回成功,单 broker 盘损不丢已 ack 事件;配 `unclean.leader.election=false`(Strimzi CR 推荐)杜绝落后副本当 leader 造成已确认数据回退。对照:当前单 broker RF=1,broker 盘损=在途事件只能靠 outbox republish 回退,无硬 RPO。
- **验证**:滚动重启 1 broker,生产/消费不中断、无丢消息;`kafka-topics --describe` 看 RF=3 / ISR=3 / Configs 含 `min.insync.replicas=2`。本地用 `docker-compose.kafka-ha.yml`(见其头注释 §验证)先验;真集群按 `deploy/ha/README.md` §验证表(阶段 2)。
- **回滚**:topic RF 不可在线降;先扩 broker 再 `kafka-reassign-partitions` 提 RF。

### P0-2 PG / Citus coordinator 自动 failover
- **现状**:流复制 standby 在(primary/replica),但 **failover 是手动 promote**(`playbooks/pg-primary-failover.md`),无 Patroni/etcd。
- **① 运维件**:Patroni + etcd(或 CloudNativePG);VIP/Service 名指向当前 leader,**app 连 VIP/Service/DNS endpoint，不连固定 IP**。具体地址放在站点私有 values；仓库 `values-prod.yaml` 不再假定数据库 Service 名。上 Citus 时 coordinator 同样要 HA(Citus 13 支持 coordinator 主备),worker 各自也要副本。
- **② 应用侧**:✅ **已做**——url 走 svc 名非硬编码 IP;Hikari **keepalive=30s**(本次补:`HikariPgSessionSupport`,failover 后主动探活剔除指向旧主的死连接)+ `connection-timeout=5s`;状态机强一致(读写分离仅 console-api)。托管 PG 的只读副本不出现在 `pg_stat_replication` 时，设 `batch.console.replica.quarantine-on-no-streaming-replicas=false`，避免把“不可观测”误判为副本断流，见 [读写分离](read-replica.md#52-lag-aware-quarantine2026-05-新增)。
- **验证**:Patroni 触发 switchover,观察应用日志——切换窗口内允许少量重试 WARN,**不应** Connection reset 雪崩;keepalive 探活在 ~30s 内剔除旧连接。
- **回滚**:Patroni `failover`/`switchover` 切回;app 无需动(连 VIP)。

### P0-3 备份 / PITR(数据安全底线)
- **现状**:应用侧告警、备份脚本骨架和恢复 runbook 已具备；生产 WAL 归档、独立故障域和真实 PITR 演练尚未落地，不能标记为生产已验收。
- **① 运维件**:`pg_basebackup` 日 base + WAL 连续归档(`archive_command` 指独立故障域)+ `pg_dump` 两库逻辑导出;Citus 下每 worker 独立备份 + coordinator 元数据。
- **② 应用侧**:✅ 备份新鲜度告警 `PostgresBackupStale`(`prometheus-batch-rules.yml`,gauge 缺失/>26h critical)已就位,等运维 push 指标。备份脚本骨架 `scripts/db/backup/pg-backup.sh`(base + 两库逻辑 dump + 可选 WAL 清理 + 新鲜度指标 push)已落地,等运维按 §1.3 cron 编排。
- **SLO 目标**:**RTO ≤ 30min / RPO ≤ 5min**(统一目标与条件见 `backup-and-pitr.md` §1.4)。这是规划目标，不代表当前生产环境已达标；实际达标须以目标环境严格 PITR 演练结果为证。WAL `archive_timeout=300` 只是配置上限，不单独证明 RPO 已满足。
- **验证**:**至少跑一次恢复演练**(逻辑全量 + PITR 到某时刻),记录并对 RTO 做 SLO 断言——`bash scripts/db/backup/dr-drill.sh`(默认 WARN,`--strict-rto` 超阈值硬 fail;`backup-and-pitr.md` §2)。**没演练过的备份=没有备份。**
- **回滚**:N/A(本身是回退)。

### P0-4 应用多副本(已就绪,确认)
- **① 运维件**:Helm 设 orchestrator/console 3 副本、worker N 副本、K8s PodDisruptionBudget。
- **② 应用侧**:✅ **已做**——调度器 ShedLock 跨实例互斥(N 实例只 Leader 跑同一 job,等效主备);worker 无状态、CLAIM 抢占;PDB/反亲和在 Helm values。
- **验证**:删 1 个 orchestrator pod,调度不停(ShedLock 转移);删 worker pod,在跑任务被 lease 超时重派(P0-5)。

### P0-5 任务恢复机制(已就绪,确认)
- **② 应用侧**:✅ **已做**——lease + heartbeat(`worker_heartbeat`/lease_expire_at)、`PartitionLeaseReclaimScheduler`、`StaleCreatedLaunchRecoveryScheduler`、`JobInstanceTimeoutEnforcer`、死信 + 自动重试(0 give-up 实测);状态机 PENDING/RUNNING/SUCCESS/FAIL/TIMEOUT 齐。
- **验证**:kill 执行中 worker,任务 lease 过期后自动 reclaim 重派,终态正确、不重复执行(CLAIM 幂等)。

---

## P1(推荐)

### P1-1 Valkey Sentinel / Cluster
- **现状**:Valkey（Redis 协议兼容，`valkey/valkey:8.1.10`）。本地默认单节点，HA 叠层使用 Valkey Sentinel（1 主 2 从 3 Sentinel）；ShedLock 选主 + quota + cache 依赖它。
- **① 运维件**:Valkey Sentinel(3 哨兵 + 1 主 N 从)或 Valkey Cluster;或托管 Redis 兼容服务(ElastiCache/Memorystore/Azure Cache)。
- **② 应用侧**:✅ cache fail-open(Redis 挂→直通 DB,`worker-cache.enabled` fail-open);⚠️ ShedLock 依赖 Redis,Redis 全挂期间调度互斥退化——可配 ShedLock 走 PG 回退(`docs/runbook/redis-shedlock-down.md`)。**`maxmemory-policy` 必须为 `noeviction`**：应用启动会查询该值，非 `noeviction` WARN；`volatile-*` 会在内存压力下优先驱逐锁、限流和幂等键，见 [依赖运维](dependency-operations.md#3-valkey)。
- **验证**:Sentinel 主从切换,缓存/选主短暂抖动后恢复,业务不崩。

### 本地 Compose 故障切换演练

本地演练用于验证协议、复制与恢复步骤，不代表跨节点/跨可用区 HA，也不替代生产 Kubernetes Operator 演练。脚本使用唯一 Compose project 和独立具名卷；无论成功或失败，退出时只清理该 project。

- **Valkey Sentinel**：`bash scripts/local/redis-sentinel-ha-drill.sh`。默认读取 `.env.local`，可用 `COMPOSE_ENV_FILE` 指定环境文件。叠加 `docker-compose.redis-sentinel-ha.yml` 后启动 1 主、2 从、3 Sentinel；确认 `WAIT 2`、停止主节点、验证自动切换前数据可读和切换后可写，再重启旧主并确认其作为副本追平。应用服务默认仍使用单点配置；需要联调应用 Sentinel 客户端时，另叠加 `deploy/docker/compose/app-redis-sentinel.yml`。
- **PostgreSQL streaming replica**：`bash scripts/local/pg-replica-failover-drill.sh`。复用现有 `replica` profile，隔离启动主从；验证复制标记、提升 standby、晋升后写入，再用空卷将旧主从新主重新克隆为 standby。它验证手动故障切换流程，不声称现有本地 Compose 有自动 leader endpoint 或 Patroni 自动切换。
- **MinIO distributed erasure coding**：`bash scripts/local/minio-distributed-ha-drill.sh`。使用 `docker-compose.minio-ha.yml` 启动 4 节点、每节点 1 个独立数据卷的 EC:2 集群；停止一个节点后从存活节点验证已有对象可读、新对象可写，再恢复节点并复验。客户端在故障时显式切到存活节点，因此此项验证对象集群 quorum 与恢复，不验证负载均衡器或应用 SDK 的 endpoint 故障转移。演练复用本地 `MINIO_IMAGE_*` / `MINIO_MC_IMAGE_*` 镜像；`deploy/ha/40-minio-tenant.yaml` 仍是需先完成镜像授权/维护审查的 Kubernetes 设计示例。
- **边界**：三项演练都需要本机 Docker 资源；PG 演练是临时数据库，MinIO 演练是临时对象集群，退出后删除隔离卷。不要把脚本指向共享或生产 Docker project；生产 HA 仍按本 Runbook 的 Operator/托管服务流程演练。

### P1-2 连接池 / 扇出治理(上 Citus 重点;单机可选)
- **现状**:无 PgBouncer。Citus 下 app 池 × 分片数放大已撞 "too many clients"(W8)。
- **① 运维件**:PgBouncer(transaction mode)前置;Citus 调 `citus.max_shared_pool_size`(三元组:worker max_connections ≥ max_shared_pool_size ≥ app 池峰值和)。
- **② 应用侧**:✅ 各模块 Hikari `maximum-pool-size` 已按需求估算注释配置(orchestrator 50 等)。
- **验证**:压测下 worker 无 "too many clients";PgBouncer `SHOW POOLS` 无大量 waiting。

---

## P2(后续,不在本轮)
跨机房 / 跨地域 / 异地容灾。

---

## 一句话排序
**先 P0-1 Kafka HA + P0-2 PG Patroni + P0-3 备份演练 → P1-1 Redis Sentinel → (确需扩展再)Citus + P1-2 PgBouncer。** 应用层已就位,基础件按上表逐项落地(自托管 operator 或云托管二选一);Helm 的 svc 地址是"假设运维会建",chart 不自建,别误以为装了 Helm 就有 HA。

## 应用层 HA/CAP 验收矩阵（2026-07-28）

以下 8 项属于应用代码防线，和上面的 PG/Kafka/Redis 基础设施落地分开验收：

| 项 | 代码实现 | 验证口径 |
|---|---|---|
| 动态分片 fencing | Redis 协调异常时保留快照仅供诊断，`canPoll=false`；同一轮锁名和执行计划复用同一个分片快照 | `RedisShardAssignmentProviderTest`、`OutboxPollSchedulerTest` |
| invocation/lease fencing | `current_invocation_id` 与 worker/lease/report CAS 条件绑定，旧 invocation 更新影响行数为 0 | `JobPartitionMapper` SQL 守护、lease/report IT |
| Kafka UNKNOWN 对账 | `PUBLISHING` 是未确认态；发送异常不直接重复提交，超时由 `resetStalePublishing` 回收为 `FAILED`，以稳定 event key 重投 | `OutboxPublishCircuitBreakerKafkaFailureIntegrationTest`、outbox 状态 CAS IT |
| Redis quota 降级 | 默认 `FAIL_CLOSED`；仅显式 `BATCH_QUOTA_REDIS_FAILURE_MODE=FAIL_OPEN` 才允许放行 | `RedisQuotaRuntimeStateServiceTest`、Redis quota IT |
| PG failover 重试 | 仅对锁冲突/瞬时数据访问异常重试；查询超时不在 forwarder 内盲重试，交给 PUBLISHING 回收，避免重复发布 | `DefaultScheduleForwarder` `@Retryable` 与 outbox recovery IT |
| readiness 分级 | 控制面 outbox 数据库查询失败返回 `DOWN`，让服务摘流；业务 readiness 保留明确原因码 | `OutboxLagHealthIndicator`、readiness service tests |
| ShedLock provider 边界 | provider 只能选择 `redis` 或 `jdbc`；切换要求全停、切配置、全起，不允许两套锁同时运行 | `BatchShedLockAutoConfiguration`、`ShedLockConfigurationIntegrationTest` |
| 恢复对账 | outbox、partition lease、created launch、workflow stuck、补偿命令、文件治理均有定时回收/对账入口 | 对应 reconciler 单测、容器启动后的 actuator/log 验收 |

本矩阵不把“应用防线已实现”误写成“基础设施 HA 已落地”：生产签字仍需完成 Kafka 多副本、PG 自动故障转移、WAL/PITR 真实演练和 Redis Sentinel/托管 Redis 验证。

## 关联
- `playbooks/pg-primary-failover.md` / `backup-and-pitr.md` / `redis-shedlock-down.md`
- `helm/values-prod.yaml`(生产安全策略与 Kafka broker 期望拓扑；基础件 endpoint 由站点私有 values 注入)、`deploy/docker/observability/prometheus-batch-rules.yml`(HA 告警)
- **Kafka broker HA**:`deploy/ha/20-kafka-strimzi.yaml`(prod CR) + `deploy/ha/README.md`(apply/验证) + `docker-compose.kafka-ha.yml`(本地 3 broker 演练 override) + `scripts/data/init-kafka-topics.sh`(RF / min.insync 可配)
