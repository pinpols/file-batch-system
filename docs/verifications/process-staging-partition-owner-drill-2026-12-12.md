# process_staging 分区创建受限角色演练（PG-R5）

日期：2026-12-12。基线：`main` `29f9e064a`（工作区另有未提交的 Kafka 配置改动，不参与本次演练）。环境：本机 Docker `postgres:17.11` 一次性容器（`batch-pg-r5-drill`），数据库 `batch_business`，未连接共享或目标环境。

## 目的与范围

[基础设施客户端端口收敛评估](../plans/infra-client-port-consolidation-2026-12-12.md)的 PG-R5 记录：`ProcessStagingOrphanCleaner` 会以 Worker 业务库账号执行 `CREATE TABLE ... PARTITION OF batch.process_staging`，但该语句要求执行账号是父表属主。本次按业务库最小权限脚本建库建角色，实测受限角色能否创建新分区，并在“由 owner 预建分区 / 授予属主”之间选定一条路线。

不在范围：目标托管 PG、真实业务账号、应用进程内的定时任务、`process_staging` 过期分区删除（当前未实现）。

## 方法

一次性容器内按仓库脚本建立演练环境，未手工放宽权限作为基线：

```bash
docker run -d --name batch-pg-r5-drill \
  -e POSTGRES_USER=batch_user -e POSTGRES_PASSWORD=drill_pass_only \
  -e POSTGRES_DB=batch_business postgres:17.11
docker cp scripts/db/business/create_biz_tables.sql batch-pg-r5-drill:/tmp/
docker cp scripts/db/business/rls-phase-a.sql batch-pg-r5-drill:/tmp/
docker exec -e PGPASSWORD=drill_pass_only batch-pg-r5-drill \
  psql -X -v ON_ERROR_STOP=1 -U batch_user -d batch_business -f /tmp/create_biz_tables.sql
docker exec -e PGPASSWORD=drill_pass_only batch-pg-r5-drill \
  psql -X -v ON_ERROR_STOP=1 -U batch_user -d batch_business \
  -v writer_password=writer_drill_pass -v admin_password=admin_drill_pass -f /tmp/rls-phase-a.sql
```

`rls-phase-a.sql` 创建 `batch_business_writer`（`NOSUPERUSER NOBYPASSRLS`），授予 `batch` schema `USAGE`、现有表 DML 和序列 `USAGE/SELECT`；不授予 schema `CREATE`，也不转移属主。随后以该角色执行与 `ProcessStagingMapper.xml:151-171` 完全相同的 DO 块：建日分区、`ENABLE/FORCE ROW LEVEL SECURITY`、重建 `tenant_isolation_strict` 策略。

## 结果

### 基线权限（`psql` 查询 `pg_class` / `has_*_privilege`）

| 对象 | 属主 | RLS / FORCE | Writer 权限 |
|---|---|---|---|
| `batch.process_staging`（`relkind=p`） | `batch_user` | 启用 / 启用 | 父表 DML 有，schema `CREATE` 无，非属主成员 |
| `batch.process_staging_default`（`relkind=r`） | `batch_user` | 启用 / 启用 | DML 有 |
| `batch_business_writer` | — | — | `NOBYPASSRLS`，非超级用户 |

### 受限角色创建分区

| 场景 | 结果 |
|---|---|
| 直接执行生产 DDL | `ERROR: permission denied for schema batch`（42501） |
| 仅补 `GRANT CREATE ON SCHEMA batch` 后重试 | `ERROR: 42501: must be owner of table process_staging` |

即分区创建同时受 schema `CREATE` 和**父表属主**两个条件约束；只补 schema 授权不足以解决 PG-R5。

### 创建失败后的数据走向

受限角色写入一个没有日分区的日期（`2026-12-13`），插入成功，行落入 `batch.process_staging_default`：

```text
       landed_partition        | count
-------------------------------+-------
 batch.process_staging_default |     1
```

应用侧 `maintainPartitions()` 捕获异常后只 `WARN`，因此受限角色下不会表现为写入失败，而是**日分区长期缺失、DEFAULT 分区持续增长**，分区清理与 `DROP` 回收也随之失效。

### “授予属主”路线实测

| 步骤 | 结果 |
|---|---|
| `ALTER TABLE batch.process_staging OWNER TO batch_business_writer` 后重做 DDL | 成功；新分区属主为 writer |
| 以 writer 执行 `ALTER TABLE batch.process_staging DISABLE ROW LEVEL SECURITY` | 成功，父表 `relrowsecurity = false` |
| 为 DEFAULT 中已有行的日期补分区 | `updated partition constraint for default partition "process_staging_default" would be violated by some row` |
| 属主转回 `batch_user` | writer 在父表上的显式 ACL 丢失（`has_table_privilege` 变为 false），需重跑 `rls-phase-a.sql` 才恢复 |

### “由 owner 预建分区”路线实测

以 owner 创建 `2026-12-15` 分区（同样执行完整 DO 块，含 RLS 与 strict policy）并保持受限角色“无 schema `CREATE`、非属主，仅有父表 DML”：

| 检查项 | 结果 |
|---|---|
| 新分区 RLS / FORCE RLS | 均为 true，`tenant_isolation_strict` 策略 1 条 |
| Writer 写入 `staged_at=2026-12-15` | 成功，落 `batch.process_staging_p20261215` |
| Writer 写入 `2026-12-17`（无预建分区） | 成功，落 `batch.process_staging_default` |

owner 创建的分区经 `rls-phase-a.sql` 的 `ALTER DEFAULT PRIVILEGES` 自动获得 writer DML，无需额外授权；writer 始终不获得 DDL。

## 决策

选择 **“由 owner 预建分区”**，不在运行时给 Worker 业务账号父表属主。

理由：

1. 授予属主会破坏 RLS 的强制边界：实测新属主可直接 `DISABLE ROW LEVEL SECURITY`，也能 `DROP`/重建父表；`batch_business_writer` 被全部 Worker 共用，属主权限会扩散到 Import/Export/Dispatch/Atomic。
2. 属主变更不是可逆的“授权”：转回 owner 后 writer 的显式 ACL 丢失，回滚会静默中断写入；而最小权限脚本本身不授予 schema `CREATE` 和属主。
3. owner 侧维护与平台既有分区路线一致：`outbox_event`、`job_instance`、`console_usage_daily` 均由 owner/运维脚本或迁移预建，运行时不持有 DDL。

## 后续实施（2026-12-12 同轮补充）

1. **已实施**：新增 `scripts/db/business/add-future-process-staging-partitions.sql`，按 `[今天, 今天+days_ahead]` 幂等创建完整 DO 块并启用/强制 strict RLS；与 `scripts/db/partition-migration/03-add-future-partitions.sql` 一致，失败非零退出并回滚本轮 DDL，DEFAULT 冲突不自动迁移。必须由执行过 `ALTER DEFAULT PRIVILEGES` 的同一 owner 运行，脚本逐分区校验 writer DML。
2. **已实施**：新增 `batch.worker.process.staging-cleanup.partition-maintenance-enabled`（默认 `true`）；设为 `false` 时应用侧 `maintainPartitions()` 直接跳过，不再对每个目标日记录失败 `WARN`。启动审计输出该开关，Compose/Helm 已透传。
3. **未执行**：目标托管 PG 上以实际业务账号复核。新增只读脚本 `scripts/db/business/check-process-staging-partition-privileges.sql`，需在目标环境由切换后的业务账号执行，并确认 owner 维护调度的执行主体与凭据来源。
4. **已固化为切换门禁**：`docs/runbook/pg-table-partitioning.md` 要求先完成 1、2 和目标复核，再切换 PROCESS 到仅 DML 的受限业务角色。

## 实施验证（2026-12-12）

仍使用一次性 `postgres:17.11` 容器，按 `create_biz_tables.sql` + `rls-phase-a.sql` 建立基线后执行新脚本。

| 场景 | 结果 |
|---|---|
| owner 运行维护脚本 `days_ahead=7` | 退出 0，创建 `2026-12-12`～`2026-12-19` 8 个日分区，全部 `RLS=true`、`FORCE RLS=true` |
| 重复执行同一脚本 | 退出 0，未重复创建 |
| writer 运行复核脚本 | 退出 0，`role=batch_business_writer, owner=batch_user` |
| owner 运行复核脚本 | 非零退出（3），命中超级用户、属主、schema `CREATE` 等 4 项 |
| writer 运行维护脚本 | 非零退出（3），报必须由 owner 执行 |
| 复核 `days_ahead=9`（缺少第 9、10 天） | 非零退出（3），列出缺失日分区 |
| DEFAULT 已有 `2026-12-25` 行后运行 `days_ahead=20` | 非零退出（3），报 `DEFAULT 分区冲突`；同轮 `2026-12-20` 分区因整批回滚不存在，已提交的 `2026-12-19` 保留 |
| owner 建分区后 writer 写入 `2026-12-18` | 落 `batch.process_staging_p20261218`；无租户上下文读取为 0 行 |

应用侧单测覆盖：关闭 `partition-maintenance-enabled` 时 `maintainPartitions()` 不触达 Mapper；默认值为 `true`；启动审计输出 `partitionMaintenanceEnabled`。

```bash
psql -X -v ON_ERROR_STOP=1 -U batch_user -d batch_business \
  -v days_ahead=7 -v writer_role=batch_business_writer \
  -f scripts/db/business/add-future-process-staging-partitions.sql
psql -X -v ON_ERROR_STOP=1 -U batch_business_writer -d batch_business \
  -v days_ahead=7 -f scripts/db/business/check-process-staging-partition-privileges.sql
```

## 2026-12-12 PR 复核发现（切换阻断）

在独立的 PostgreSQL 17.11 容器按上述流程建库后，预置名为 `process_staging_p20261212`、实际覆盖 UTC 2026-12-22 至 2026-12-23 的分区。UTC 2026-12-12 当天以 `days_ahead=0` 分别运行 owner 维护和 writer 复核，两个脚本都退出 0，当天仍只有 DEFAULT 可接收写入。维护脚本按名称跳过创建，复核只确认父子关系。切换前需核对实际 UTC 上下界及挂接关系，错位时两个脚本均应非零退出，且维护脚本不得改写错位对象的策略。

另一个独立容器中，owner 连续两次执行默认窗口维护后共 8 个日分区和 1 个 DEFAULT，writer 复核通过。仅将父表同名 strict 策略的读取和写入条件改成恒真，writer 复核仍退出 0。当前只检查策略名称，切换前需确认租户及 generation 条件实际生效，并排除其他宽松策略放行。

## 未验证项

- 未连接目标托管 PG，未验证实际业务账号、扩展和调度平台（pg_cron / 外部 cron）。
- 未在应用进程内观察关闭开关后的日志频率与指标，只验证了逻辑跳过；未验证过期分区删除与 DEFAULT 行迁移（当前仍只预建，不 `DROP`）。
- 未验证目标环境 cron 的锁竞争、失败告警送达和最长停机窗口取值。
