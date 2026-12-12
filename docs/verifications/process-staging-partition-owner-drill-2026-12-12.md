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

## 后续（未在本轮实施）

1. 新增 owner 侧业务库分区维护 SQL（建议 `scripts/db/business/add-future-process-staging-partitions.sql`），按 `[今天, 今天+N]` 幂等创建完整 DO 块并启用/强制 RLS；与 `scripts/db/partition-migration/03-add-future-partitions.sql` 一致，失败必须非零退出，DEFAULT 冲突需显式处置。按日调度，提前量需覆盖最长停机窗口。必须由执行过 `ALTER DEFAULT PRIVILEGES` 的同一 owner 角色运行（或显式补 `GRANT`），否则新分区不会自动获得 writer DML。
2. 受限角色部署下关闭或降级应用侧 `maintainPartitions()`，避免每 15 分钟对每天分区各记一次失败 `WARN`；owner 账号部署时可继续作为兜底。
3. 目标托管 PG 上用实际业务账号复核父表属主与 schema 权限，并确认 owner 维护调度的执行主体与凭据来源。
4. 在 1、2 完成前，PROCESS 不应切换到仅 DML 的受限业务角色：分区缺失不会报错，但会把数据持续堆进 DEFAULT。

## 未验证项

- 未连接目标托管 PG，未验证实际业务账号、扩展和调度平台（pg_cron / 外部 cron）。
- 未运行应用进程验证 `ProcessStagingOrphanCleaner` 的告警频率与指标，只验证了 SQL 层权限结果。
- 未验证过期分区删除与 DEFAULT 行迁移；`process_staging` 目前只预建，不 `DROP` 过期分区。
