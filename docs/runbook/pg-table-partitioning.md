# PostgreSQL 分区表运维

> 2026-10-18专项审查：[表分区与扩展整改方案](../plans/database-partition-lifecycle-remediation-2026-10-18.md)覆盖10父/107子及全部维护入口。平台三张时间分区表尚缺可确认的持续生产维护；PROCESS另有在途淘汰、多库、权限/参数缺口。现存子索引挂接完整不代表生命周期通过验收。本文现有只读与变更边界继续有效，生产操作以整改完成后的正式流程为准。

> 本手册按 2026-10-08 仓库状态复核。`outbox_event` 和 `job_instance` 已由 Flyway V172/V173 建立月分区；本文不是分区迁移或数据修复操作手册。生产变更必须通过正式 Flyway 和数据库变更流程执行。

## 事实源与边界

- `db/migration/V172__outbox_event_monthly_partition.sql`：`batch.outbox_event` 按 `created_at` 月分区。
- `db/migration/V173__job_instance_monthly_partition.sql`：`batch.job_instance` 按 `biz_date` 月分区。
- `scripts/db/partition-migration/` 下的 SQL 是迁移演练脚本，见该目录 README；不得把 `01`、`02` 或 `03` 脚本直接用于生产迁移或定时维护。
- 当前仓库未发现负责生产未来分区自动创建的应用调度器或部署 cron。部署团队必须明确分区维护责任、告警和经过审核的执行流程；不得假定分区会自动创建。
- 分区裁剪、分区主键/唯一约束和外键边界会影响查询与幂等语义。不要手工删除约束、旧表或分区，也不要安装 `pg_partman` 等额外扩展来绕过项目迁移流程。

## 只读检查

### 列出分区和边界

```sql
SELECT parent.relname AS parent_table,
       child.relname AS partition_table,
       pg_get_expr(child.relpartbound, child.oid) AS partition_bound
  FROM pg_inherits inheritance
  JOIN pg_class parent ON parent.oid = inheritance.inhparent
  JOIN pg_class child ON child.oid = inheritance.inhrelid
  JOIN pg_namespace ns ON ns.oid = parent.relnamespace
 WHERE ns.nspname = 'batch'
   AND parent.relname IN ('outbox_event', 'job_instance')
 ORDER BY parent.relname, child.relname;
```

### 检查 DEFAULT 分区中的记录

DEFAULT 分区出现记录本身不一定是故障。先确认目标分区是否已创建、记录的业务日期/时间范围及写入来源；以下查询只读：

```sql
SELECT count(*) AS default_outbox_rows
  FROM batch.outbox_event_p_default;

SELECT count(*) AS default_job_instance_rows
  FROM batch.job_instance_p_default;
```

记录数量异常增长、目标分区缺失或 Flyway 迁移状态异常时，保存查询结果、数据库版本、分区边界和相关迁移日志，提交 DBA/值班负责人评估。不要直接 DETACH DEFAULT、复制/删除行或 ATTACH 分区；这些操作可能阻断写入、触发约束扫描、遗漏并发写入，或破坏幂等键和引用关系。

## 新环境与生产变更

1. 新环境只运行仓库 Flyway 迁移，并核对 `flyway_schema_history` 中 V172/V173 成功记录。
2. 已有生产环境的分区结构调整、补历史分区或整理 DEFAULT 分区数据，先按数据库变更流程准备备份、锁/耗时评估、并发写入方案、数据核对和恢复计划。
3. 生产 DDL/DML 变更需由 DBA 审核；不得以本地 rehearsal SQL、手工 `DROP ... CASCADE`、临时关闭安全检查或直接改运行态数据替代正式迁移。
4. 变更后验证分区边界、行数/数据指纹、关键唯一约束与索引、外键/引用完整性、关键 Mapper 查询计划、写入路由及 archive 保留策略，并记录真实环境和执行结果。

## 分区维护责任

V172/V173 建立的初始分区窗口并不证明未来分区会自动创建。当前仓库没有可确认的生产维护调度入口，因此上线配置需显式登记：

- 维护负责人及变更审批人；
- 提前创建分区的周期和时间窗口；
- 分区缺失/DEFAULT 分区增长的告警和处置升级路径；
- 与业务日历、补数范围、保留/归档策略相容的分区窗口。

具体生产自动化方案应作为独立变更评估，优先复用 Flyway/受控 DBA 变更机制，并补充权限最小化、幂等执行、审计、告警和故障恢复测试。本手册不提供未经验证的定时 SQL。

## process_staging 日分区（业务库）

`batch.process_staging` 按 `staged_at` 的 UTC 天分区，并保留 `batch.process_staging_default` 兜底。该表在业务库，与平台库 Flyway 分区完全独立。

### 两种维护方式

| 部署方式 | 应用侧 | owner 侧 | 适用 |
|---|---|---|---|
| 业务账号即父表 owner | `partition-maintenance-enabled=true`（默认），每 15 分钟预建 `[今天, 今天+pre-create-days]` | 可选兜底 | 本地/单库联调；角色未拆分 |
| 仅 DML 受限业务角色 | `partition-maintenance-enabled=false` | 必须按日运行 owner 脚本 | 生产最小权限 |

分区 DDL 要求执行账号是父表属主；仅授予 schema `CREATE` 仍会报 `42501 must be owner of table process_staging`。受限角色下应用侧若继续尝试 DDL，只会每轮记录失败 `WARN`，写入则静默落 DEFAULT，必须关闭并改由 owner 侧维护。证据见[PG-R5 演练记录](../verifications/process-staging-partition-owner-drill-2026-12-12.md)。

### owner 侧按日维护

脚本必须由执行过 `rls-phase-a.sql` 中 `ALTER DEFAULT PRIVILEGES` 的同一 owner 角色运行；换角色执行会导致新分区不自动获得 writer DML。

```bash
psql -X -v ON_ERROR_STOP=1 -d batch_business \
  -v days_ahead=7 -v writer_role=batch_business_writer \
  -f scripts/db/business/add-future-process-staging-partitions.sql
```

- `days_ahead` 默认 7，必须覆盖最长停机窗口；脚本创建 `[今天, 今天+days_ahead]` 的日分区，并逐分区启用/强制 strict RLS。
- 幂等：已存在且 RLS/FORCE/strict policy 均合规的分区只做只读校验，不执行 ALTER/POLICY，避免对正在写入的热分区申请 `ACCESS EXCLUSIVE` 锁；只修正新建或不合规的分区，结束时输出 `created / repaired / unchanged` 计数。
- 锁等待：脚本设 `lock_timeout`（默认 `5s`，`-v lock_timeout=…` 可调）。建新分区需要父表与 DEFAULT 分区的排他锁，遇长事务时快速非零退出并提示“锁等待超时”，由调度重试，不会排队阻塞后续读写。应用侧 `createDailyPartition` 采用同样的“合规即跳过 + 5s lock_timeout”。
- 失败非零退出：任一目标日 DDL 或 writer DML 校验失败，本轮已建分区整体回滚；cron/告警必须检查退出码。
- `process_staging_default` 已包含目标日数据时，attach 报 `default partition ... would be violated by some row`。脚本不自动 `DETACH`/迁移数据，按本文 DEFAULT 处置边界另走受控变更。

cron 示例（执行主体和凭据由部署方注入；不得把密码写入仓库或 `/etc/crontab`）：

```cron
15 0 * * * /usr/bin/flock -n /var/lock/process-staging-partition.lock \
  /usr/bin/psql "$BATCH_BUSINESS_DB_URL" -X -v ON_ERROR_STOP=1 \
  -v days_ahead=7 -v writer_role=batch_business_writer \
  -f /opt/batch/scripts/db/business/add-future-process-staging-partitions.sql
```

### 切换为受限业务角色前

1. 安装并至少成功执行一次 owner 侧日分区维护，确认覆盖窗口大于最长停机时间。
2. 将 PROCESS 的 `BATCH_WORKER_PROCESS_STAGING_CLEANUP_PARTITION_MAINTENANCE_ENABLED` 设为 `false`（Helm 对应 `workerProcess.stagingCleanup.partitionMaintenanceEnabled=false`）。
3. 以切换后的实际业务账号执行只读复核，任何一项不满足都不得切流量：

```bash
psql -X -v ON_ERROR_STOP=1 -U "$BATCH_BUSINESS_DB_USERNAME" -d batch_business \
  -v days_ahead=7 \
  -f scripts/db/business/check-process-staging-partition-privileges.sql
```

复核项包括：非超级用户/非 BYPASSRLS、非父表属主且不是属主成员、无 schema `CREATE`、父表/DEFAULT/日分区 DML、父表与日分区 RLS + FORCE + strict policy、覆盖窗口内日分区齐全。

### 巡检

以 owner 只读检查 DEFAULT 是否持续增长；DEFAULT 有行不必然故障，先核对目标日分区是否存在及行的时间范围：

```sql
SELECT tableoid::regclass AS landed_partition, count(*), min(staged_at), max(staged_at)
  FROM batch.process_staging
 WHERE staged_at >= date_trunc('day', now() AT TIME ZONE 'UTC')
 GROUP BY 1
 ORDER BY 1;
```

覆盖窗口内出现 `process_staging_default` 行，或日分区缺失，按本文 DEFAULT 处置边界保存证据并升级；不要直接 `DETACH` 或手工搬行。

## 相关文件

- [数据库迁移安全技能](../../.agents/skills/database-migration-safety/SKILL.md)
- [分区迁移演练脚本说明](../../scripts/db/partition-migration/README.md)
- [process_staging owner 侧分区维护](../../scripts/db/business/add-future-process-staging-partitions.sql)
- [process_staging 受限角色只读复核](../../scripts/db/business/check-process-staging-partition-privileges.sql)
- [PG-R5 分区创建受限角色演练](../verifications/process-staging-partition-owner-drill-2026-12-12.md)
- [`V172` outbox 分区迁移](../../db/migration/V172__outbox_event_monthly_partition.sql)
- [`V173` job instance 分区迁移](../../db/migration/V173__job_instance_monthly_partition.sql)
- [数据库备份与恢复手册](./backup-and-pitr.md)

## 手工切换旧表时的独立评审边界

当前新库迁移与历史旧表在线切换不是同一个交付承诺。确有存量库切换需求时，由 DBA 单独制定并演练维护窗口、容量/WAL预算、停写范围、约束与 `ON CONFLICT` 语义、租户隔离、业务行对账、写入路由切换及恢复步骤。

旧表保留或删除取决于业务不变量、消费者切换和恢复证据，不能仅按等待时长决定；备份存在也不等于恢复已演练。旧归档里的 cutover SQL、手工改表和固定实例命令不再作为操作入口，具体执行仍受本文事实源与正式数据库变更流程约束。
