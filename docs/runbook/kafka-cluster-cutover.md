# Kafka topic 预建与集群排空切换

> 适用：内网自建或托管 Kafka 的集群迁移、替换、扩容到新 bootstrap 集群（MQ-R3 / MQ-R4 / MQ-R5）。
> 不适用：跨 MQ 协议迁移、消费端端口化；这些不在当前平台能力内。
> 代码事实：topic 名权威为 `batch-common/.../kafka/BatchTopics.java`，脚本为 `scripts/data/init-kafka-topics.sh`。

## 1. 前置条件

- 已确认目标集群的 bootstrap、认证方式与 topic 授权；需要 SASL/TLS 时按 `docs/runbook/dependency-operations.md` 与 `batch-defaults.yml` 的 `spring.kafka.properties.*` 注入，不在仓库写默认凭据。
- 目标集群 `auto.create.topics.enable=false`；所有 topic 必须由脚本预建，避免 broker 自动建 topic 继承错误的分区数。
- 已从平台库导出需要直连的 worker 清单（见 §2.2），并确认 `KAFKA_DIRECT_WORKER_TOPICS` 覆盖全部自定义 worker ID。
- 已确认旧集群所有消费组 lag 可观测，且 trigger 发布与 outbox relay 可在切换窗口内暂停。

## 2. 新集群 topic 预建

### 2.1 执行脚本

```bash
KAFKA_BOOTSTRAP_SERVER=<new-bootstrap>:9093 \
KAFKA_BIN_DIR=/opt/kafka/bin \
KAFKA_TOPIC_REPLICATION_FACTOR=3 \
KAFKA_TOPIC_MIN_INSYNC_REPLICAS=2 \
KAFKA_DIRECT_WORKER_TOPICS="<逗号分隔的自定义 worker direct topic>" \
  bash scripts/data/init-kafka-topics.sh
```

- 脚本默认 RF=1 以兼容本地单 broker；生产必须显式传 `KAFKA_TOPIC_REPLICATION_FACTOR=3` 与 `KAFKA_TOPIC_MIN_INSYNC_REPLICAS=2`。
- RF 大于 broker 数时脚本退出码 2，不创建 topic；broker 数 ≥ 3 但 RF<3 或未设 min.insync 时输出 WARN。
- broker 数通过 `kafka-broker-api-versions.sh` 获取；可用 `KAFKA_BROKER_API_VERSIONS_BIN` 指定。缺失该 CLI 时只 WARN，需人工确认 RF 不超过 broker 数。

### 2.2 导出自定义 worker 直连 topic

worker 直连 topic 形如 `batch.task.dispatch.<type>.node.<worker_code>`（`BatchTopics.directDispatchTopic`），自定义 worker 未进入 `KAFKA_DIRECT_WORKER_TOPICS` 时，严格集群上不会预建，首次派发会失败。

```sql
SELECT tenant_id,
       worker_code,
       worker_group,
       status,
       CASE
         WHEN worker_code ILIKE '%import%'   THEN 'batch.task.dispatch.import.node.'
         WHEN worker_code ILIKE '%export%'   THEN 'batch.task.dispatch.export.node.'
         WHEN worker_code ILIKE '%process%'  THEN 'batch.task.dispatch.process.node.'
         WHEN worker_code ILIKE '%dispatch%' THEN 'batch.task.dispatch.dispatch.node.'
         WHEN worker_code ILIKE '%atomic%'   THEN 'batch.task.dispatch.atomic.node.'
       END || regexp_replace(worker_code, '[^a-zA-Z0-9._-]', '_', 'g') AS direct_topic
FROM batch.worker_registry
WHERE status <> 'DECOMMISSIONED'
ORDER BY tenant_id, worker_code;
```

核对要求：

- `worker_code` 的类型关键字需与 worker 实际消费的 base topic 一致；混合类型或旧命名无法从 code 推断时，以 worker 实际订阅 topic 为准。
- 内置五类 `*-node-1` 已由脚本固定创建，不需要重复写入；自定义池必须逐条加入 `KAFKA_DIRECT_WORKER_TOPICS`。
- 命名空间部署（`BATCH_KAFKA_NAMESPACE`）下，脚本会自动加前缀；SQL 输出的是无前缀逻辑名，README 中按实际命名空间补前缀。

### 2.3 比对结果

```bash
/opt/kafka/bin/kafka-topics.sh --bootstrap-server <new-bootstrap>:9093 --describe \
  | sort
/opt/kafka/bin/kafka-configs.sh --bootstrap-server <new-bootstrap>:9093 \
  --entity-type topics --entity-name <topic> --describe
```

逐个 topic 核对分区数、RF、`min.insync.replicas` 与 `retention.ms`；直连 topic 的分区数必须与 worker 并发预算一致。
`scripts/ci/validate-kafka-topics.sh` 只核对仓库 topic 字面量与 `BatchTopics.java` 的一致性，不连接目标集群，不能替代本机核对。

## 3. 排空切换

1. **暂停生产**：停止 trigger 发布与 outbox relay（或暂停相关调度），让旧集群不再产生新消息。
2. **等待排空**：对每个消费组确认 lag 归零；记录排空耗时。仍有积压时不得切换。
3. **切换配置**：将 `spring.kafka.bootstrap-servers` / `BATCH_KAFKA_BOOTSTRAP_SERVERS` 指向新集群；SASL/TLS 属性一并注入。滚动重启全部 orchestrator、trigger、console 与 worker。
4. **不镜像历史消息**：新集群 topic 为空，`auto-offset-reset=earliest` 不会重放旧消息；需要重放时必须单独评估业务幂等与重复执行影响。
5. **恢复生产**：恢复 outbox relay。数据库中未发送的 outbox 事件会自然投递到新集群；确认首条消息延迟与 DLQ 无新增。
6. **观察期**：旧集群保留只读，直到观察期结束并确认无回滚需求。

## 4. 回滚

1. 再次暂停 trigger 发布与 outbox relay，等待新集群消费组 lag 归零。
2. 将 bootstrap 与安全配置改回旧集群，滚动重启全部应用。
3. 恢复 outbox relay。旧集群数据在观察期内保留，可直接承接未发送事件。
4. 记录回滚原因、排空耗时、重复执行范围与 DLQ 变化。

## 5. 验收证据

- 脚本执行输出：topic 数量、RF、min.insync、直连 topic 清单。
- 排空记录：每个消费组切换前 lag、排空耗时。
- 切换记录：切换时间、首条新消息延迟、DLQ 新增数、回滚是否发生。
- SASL/TLS 集群需额外记录认证方式、证书/密钥来源（不记录具体密钥）与三类客户端（consumer / producer / admin）连通结果。

## 6. 边界

- 本手册只覆盖 topic 预建与集群切换，不改代码；消费端重平衡、租约围栏和重复执行回归见 `docs/plans/infra-client-port-consolidation-2026-12-12.md` 的 C6。
- 未实际执行目标集群演练前，只能标记为“手册就绪”，不能标记为“切换验收通过”。
