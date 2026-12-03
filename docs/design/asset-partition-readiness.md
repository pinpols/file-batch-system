# Asset Partition Readiness

> 日期:2026-06-30  
> 范围:P0-3 第二刀,把现有 `result_version` 生效链物化成最小 asset partition 读模型。

## 目标

BFS 的下游 readiness 不能只看 `job_instance` 最新 attempt 是否成功。真正能被下游消费的结果必须已经进入 `result_version.status=EFFECTIVE`。

这一阶段做的是最小闭环:

- `job:{jobCode}:{bizDate}` 视为一个 job asset partition。
- `result_version` 的当前 `EFFECTIVE` 行视为该 partition ready。
- `ResultVersionWriter` 自动生效、`ResultVersionPromoteService` 人工 promote 生效时刷新 `data_asset / asset_partition`。
- `PENDING / DRY_RUN / SUPERSEDED / ARCHIVED / 缺失` 都不 ready。
- `ReadinessService` 通过 `AssetPartitionService` 判断 readiness,不再直接扫 `job_instance` 状态。
- `/internal/readiness/job` 保持 `ready/reason` 兼容字段,并追加 asset partition / result_version / job_instance 明细,方便 trigger 日志和运维 drill-down。

> **2026-10-01 分层守卫**:Console 的 readiness、结果版本和批量日回放接口统一通过 `ConsoleOrchestratorPort` 进入应用边界。Controller 只负责 HTTP 绑定与响应适配；租户解析、内部 URL 构造、下游调用和降级语义由 `application.ops.infrastructure.DefaultConsoleOrchestratorProxyService` 承担。本次为内部职责收敛，接口字段和 readiness 裁决语义保持不变。

## 当前模型

当前新增 `data_asset / asset_partition` 两张最小物化表,但不改变权威来源:

- `result_version` 仍是版本链和 EFFECTIVE 唯一性的权威。
- `asset_partition` 是 readiness / Console 查询读模型。
- 查询优先读 `asset_partition`,但物化行必须重新关联 `result_version.status='EFFECTIVE'` 且不存在同 `businessKey` 更高 `version_no` 的版本;本地旧数据或迁移前数据未物化时,回退到 `result_version` 当前 EFFECTIVE 投影。

> **2026-07-01 守卫**:`asset_partition` 不是权威表,不能只因为表里还指着旧 EFFECTIVE 就判 ready。重跑产生更高版本 `PENDING/FAILED` 时,旧版本虽仍可能暂时 EFFECTIVE,但下游 readiness 必须等待最新成功版本生效后再放行。V189 之后,物化读按最新 EFFECTIVE 校验,写入按版本号单调更新,避免乱序提交或旧物化行把下游带回过期结果。

> **2026-10-13 Mapper 状态写入治理**:`ResultVersionMapper` 的状态写入值由 Java 语义方法集中提供,Mapper SQL 改为接收状态参数；本次仅消除 XML 中重复维护的状态字面量,结果版本流转、EFFECTIVE 判定与 readiness 语义均保持不变。

> **2026-11-12 ResultVersionWriter 状态值收敛**:`ResultVersionWriter` 删除私有的 `STATUS_EFFECTIVE / STATUS_PENDING / STATUS_DRY_RUN` 字面量,改为引用已有的 `ResultVersionMapper.VersionStatus` 枚举；写入数据库的取值、EFFECTIVE 判定和 readiness 物化时机均不变,属于纯字面量来源收敛。

## 调度与清理迁移边界

- V180 将上游 readiness 未满足时的定时触发改为可重检的 defer，并固定原始 fire 时刻对应的 `bizDate`；就绪、超时或放弃后清空 defer 时间。
- V189 为重放条目和 `asset_partition` 版本指针补充索引约束，支持同一源实例的多版本输出及单调版本校验。
- V200 仅为 `ARCHIVED` 的 `result_version` 建立清理索引；`EFFECTIVE` 与 `PENDING` 不属于热表清理候选。

以上迁移分别约束调度重检、readiness 物化版本和结果保留清理，不改变 `result_version` 作为权威版本来源的边界。

| 字段 | 来源 |
|---|---|
| `tenantId` | `asset_partition.tenant_id` |
| `assetCode` | `data_asset.asset_code`;JOB 类型下等于 `jobCode` |
| `bizDate` | `asset_partition.biz_date` |
| `partitionKey` | `asset_partition.partition_key`;JOB 类型第一阶段固定为 `bizDate.toString()` |
| `businessKey` | `asset_partition.business_key` |
| `freshnessStatus` | `asset_partition.freshness_status`;当前只物化 `EFFECTIVE` |
| `versionNo / payloadJson` | 通过 `asset_partition.result_version_id` 关联 `result_version` |
| `jobInstanceId / payloadStorage / payloadRef` | `asset_partition` 快照字段 |

## 等待探测与恢复

`ReadinessWaitService.sweep` 在等待记录所属租户下先登记探测，再检查依赖集合。全部依赖就绪时，只有 Trigger 返回 `LAUNCHED` 才尝试把等待标记为 `RELEASED`。返回 `NOT_READY` 或 `FAILED` 时保留 `PENDING`，返回 `ALREADY_TERMINATED` 时终结等待并解除批日结算阻塞。依赖未齐时按原截止时间等待，到期后尝试标记 `TIMED_OUT`。只有条件更新实际命中一行时，才计入释放或超时指标。

## 写入时机

`ResultVersionWriter.writeOnTerminal` 在以下条件满足时物化:

- `job_instance` 已进入成功类终态。
- 非 dry-run。
- DQ gate 未 BLOCKED。
- promotion policy 允许 AUTO_LATEST,最终写入 `result_version.status=EFFECTIVE`。

`ResultVersionPromoteService.promote` 在人工把 `PENDING` 推进到 `EFFECTIVE` 后,也会按原 `job_instance` 刷新同一条 asset partition。

`asset_partition` upsert 只允许指向 `EFFECTIVE` 版本,且只在新版本号不小于当前物化版本号时更新。这个单调守卫是防终态回退的一部分;任何修改 `asset_partition` 唯一键或 `ON CONFLICT` 语义的 PR,必须同步复核 readiness 最新版本判定。

以下情况不写入 `asset_partition`:

- `PENDING`:需要人工确认或 DQ BLOCKED。
- `DRY_RUN`:只供核对,不能被下游消费。
- `FAILED / CANCELLED / TERMINATED`:不是可消费产物。

数据库层写入所有权（ARCH-20261103-01）：按 `scripts/db/platform-control-plane-roles.sql` 授权时，`result_version`、`asset_partition`、`readiness_wait` 及 `result_version_archive` 只有 Orchestrator 运行时角色可写；Console 与 Trigger 角色对这几张表没有任何权限，Console 的 readiness 与结果版本操作仍经 `ConsoleOrchestratorPort` 由 Orchestrator 执行。授权清单由 Mapper SQL 生成，新增读写路径时需重新生成并复核这一边界。

## 边界

Trigger 日历与结果版本操作的日志字段经 `LogSanitizer.value` 输出,防止用户可控换行伪造运维记录。日志净化不修改原租户、业务键、状态或 readiness 判断输入;EFFECTIVE 物化与调度 defer 规则保持一致。

- 不做企业数据目录、字段级血缘、记录级血缘。
- 不判断业务金额/笔数是否正确；这仍由 DQ gate、对账规则和业务 worker 负责。
- 不缓存 asset partition。后续如果读取 QPS 确认需要,再按明确失效策略加缓存。
- 当前只支持 `asset_type=JOB`;文件资产、表资产后续如要扩展,只能服务 readiness / freshness,不得扩成数据目录、MDM 或治理平台。
- P2 容量画像使用独立短生命周期租户。异常轮次清理只有在该租户不存在 `job_instance` 和
  `trigger_request` 时，才允许删除测试产生的 `asset_partition/result_version`；生产租户和仍有运行引用的
  测试租户不得按租户整批清理，避免破坏 readiness 的有效版本指针。

## Freshness Policy 告警

`asset_partition.freshness_status` 仍只表示可消费状态,当前只物化 `EFFECTIVE`。新鲜度 SLA 不把 `asset_partition` 改成 `MISSING/STALE`,而是独立写 `batch.asset_freshness_policy` 并通过 `alert_event` 告警,避免把"是否可消费"和"是否超时"混成一个字段。

策略字段:

| 字段 | 说明 |
|---|---|
| `tenant_id / asset_code / asset_type` | 当前只支持 JOB asset |
| `expected_by_local_time` | 该 asset partition 在策略时区内应完成的本地时间 |
| `timezone` | 计算 `expectedAt` 的业务时区 |
| `stale_after_seconds` | expectedAt 后的宽限期;宽限期内缺失为 MISSING,超出后为 STALE |
| `lookback_days` | 每轮回看最近多少个 bizDate,用于补捉前几天仍未完成的账期 |
| `severity` | MISSING 使用策略 severity;STALE 至少提升到 ERROR |

Console 最小管理入口已落在 `/api/console/asset-freshness-policies`:

- `GET` 列表、`GET /{id}` 查询。
- `POST` 按 `(tenantId, assetCode, assetType)` upsert。
- `PUT /{id}` 按 id 更新。
- `PATCH /{id}/enabled` 启停。

该入口只支持 `assetType=JOB`,只管理扫描策略,不做 FILE/TABLE 资产目录、不做字段级 lineage、不裁定业务数据是否正确。

扫描器每轮读取启用策略:

- 当前时间早于 `expectedBy` 时不动作。
- 命中 `EFFECTIVE asset_partition` 时不告警。
- 超过 `expectedBy` 且仍无 EFFECTIVE 时写 `ASSET_FRESHNESS_MISSING`。
- 超过 `expectedBy + staleAfterSeconds` 且仍无 EFFECTIVE 时写 `ASSET_FRESHNESS_STALE`。

告警 `resourceKey` 固定为 `tenantId:assetCode:bizDate`,`detailJson` 带 `policyId/expectedAt/staleAt/breachType`。本阶段不自动 close 旧告警,因为平台既有告警模型没有自动恢复关闭契约;运维仍通过 Console 的 ACK/CLOSE 操作闭环。

Prometheus / Alertmanager 模板已同步:

- `deploy/docker/observability/prometheus-batch-rules.yml` 与 `helm/batch-platform/files/prometheus-batch-rules.yml` 含 `BatchAssetFreshnessMissing` / `BatchAssetFreshnessStale`。
- `deploy/docker/observability/alertmanager-batch-template.yml` 按 `alert_group="freshness"` 路由到 `batch-freshness`。
- 这些规则只消费 `batch_alert_events_total{alert_type="ASSET_FRESHNESS_*"}`,不引入新的告警治理模型。

## 验收口径

- 上游没有 EFFECTIVE 版本:readiness 返回 not ready。
- DQ BLOCKED 导致 result_version PENDING:readiness 返回 not ready。
- dry-run 产生 DRY_RUN 版本:readiness 返回 not ready。
- 同 businessKey 旧 EFFECTIVE 被新 EFFECTIVE supersede 后,下游只消费当前 EFFECTIVE。
- 同 businessKey 已存在更高版本但尚未 EFFECTIVE 时,旧 `asset_partition` 不能把下游判为 ready。
- 物化表缺历史数据时,readiness 仍可回退读取当前 EFFECTIVE result_version。
- ready 响应必须带 `assetCode/bizDate/partitionKey/businessKey/freshnessStatus/versionNo/jobInstanceId`。
- 配了 freshness policy 后,缺失产物必须产生 `ASSET_FRESHNESS_MISSING` 或 `ASSET_FRESHNESS_STALE` 告警,但 readiness 仍只按 EFFECTIVE 裁决。

- 2026-11-11 Java 可读性阶段 9 重构只调整了 `AssetPartitionService`(私有方法 `loadDataAssetId` 改名为 `ensureDataAssetId`)与 `DefaultTriggerService`(`verifyCatchUpSubmission` 守卫提取为具名布尔)的内部写法,readiness 判定、接口与数据契约不变,详见 [Java 可读性阶段 9 计划](../plans/java-readability-phase-9-plan-2026-11-11.md)。
- 2026-11-12 Java 可读性阶段 9 R26 把 `DefaultTriggerService` 外部事件字段的长度字面量 128 / 128 / 256 改为引用 `TriggerExternalEventService.EXTERNAL_EVENT_CODE_MAX_LENGTH`、`EXTERNAL_EVENT_SOURCE_MAX_LENGTH`、`EXTERNAL_EVENT_ID_MAX_LENGTH`;取值、校验语义与 readiness 判定均不变。
- 2026-12-03 [Java 可读性 Task 23](../plans/java-readability-phase-9-plan-2026-11-11.md#2026-12-03-实施记录) 把单条探测与恢复从 sweep 循环下沉，把版本生效决策与实体装配从结果写入主流程分开，并在 Trigger 工作流目标守卫后移除重复条件。写入顺序、恢复状态与接口错误码沿用原有规则。`ReadinessWaitServiceTest`、`ReadinessWaitFairnessIntegrationTest` 和 `DefaultTriggerServiceTest` 覆盖了本轮回归。
- 2026-11-14 R26 后续轮把 `ReadinessWaitReconciler` 每轮 sweep 的批大小字面量 100 改为私有常量 `SWEEP_BATCH_SIZE`;取值与 readiness 判定不变,详见 [Java 可读性复评](../audit/java-readability-reassessment-2026-11-11.md)。

## 变更记录

- 2026-11-28：空值工具机械收敛——`EmptyChecks` 更名 `EmptyValues`、`Texts.hasText` 合并、`Guard` 更名 `Preconditions`；readiness 调度、状态与对外契约未变。

- 2026-11-28：全仓 import 分组格式化（Spotless `importOrder`）仅调整 import 顺序，readiness 调度、状态与对外契约未变。
