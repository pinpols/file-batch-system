# 配置审批同租户引用验证（2026-11-29）

本轮验证数据库 D2 首批 C01。主线基线为 `7b34fcf39`，改动为 [V391](../../db/migration/V391__bind_config_approval_to_tenant_release.sql) 和租户清理顺序。本地使用 Temurin 21 及隔离 Testcontainers PostgreSQL 17.11。配置审批由 Console 提交，发布和审批身份始终按租户解析。配置包导入、同步和恢复没有直接写审批表的入口。

## 结构与生命周期

- 审批的 `(tenant_id, release_id)` 引用发布的 `(tenant_id, id)`。复合唯一索引提供父键，现有 `config_approval.release_id` 索引供父侧引用核对。待审、已批准、已拒绝及已过期的审批均保留对应发布版本。发布状态变更继续使用原有 CAS。
- 两条租户清理脚本先删除目标租户的审批，再删除发布。隔离测试种子将两表放在同一批清理。实际删除入口及保护条件见[脚本手册](../../scripts/db/README.md#租户清理与触发观察记录的确认和恢复)。
- 按项目空库部署口径，V391 在同一事务建立索引、添加 `NOT VALID` 外键并验证。普通建索引和添加外键都可能阻塞存量库上的并发写入，验证前的锁持有至迁移提交；存量孤儿会导致验证失败，迁移没有清理或重绑历史记录的动作。目标规模的存量升级和锁耗时未测。[PostgreSQL 建索引](https://www.postgresql.org/docs/17/sql-createindex.html) · [添加外键与验证](https://www.postgresql.org/docs/17/sql-altertable.html)

## 回归结果

V390 首轮真实 PostgreSQL 回归按预期失败，审批 Mapper 写入异租户发布引用后未抛出异常。加入 V391 后，以下定向验证全部通过，共 24 项，无跳过。

| 检查 | 结果 |
|---|---|
| 空库 Flyway 与结构清单 | 1/1。V1–V391 初始化通过，生成清单只增加一个索引和一个约束，当前平台种子可重放。 |
| 审批 Mapper | 4/4。同租户审批及状态变更成功，异租户与缺失父键拒绝，已审核历史阻止父键改写和父记录删除。 |
| 发布审批 HTTP | 4/4。正式认证与审批、版本变化和越权场景保持原行为。真实并发用例观测到提交已进入审批 INSERT 并等待父记录，删除提交后返回 `409 CONFLICT`，审批和提交审计均未写入。 |
| 租户清理脚本 | 4/4。两条脚本在隔离库完成目标租户清理，并保留其他租户的审批及发布。 |
| 发布与密钥 Mapper | 4/4。 |
| 配置审批应用服务单测 | 7/7。 |

```bash
./mvnw -o -Daether.syncContext.named.factory=rwlock-local -Daether.syncContext.named.nameMapper=static \
  -pl batch-orchestrator,batch-console-api -am \
  '-Dtest=LocalFlywayPlatformMigrationsIntegrationTest#shouldCreatePlatformSchemaObjects_whenMigrationPathRuns,ConfigApprovalMapperIntegrationTest,WorkflowConfigApprovalHttpIntegrationTest,TenantWipeScriptsIntegrityIntegrationTest,ConfigReleaseSecretMapperIntegrationTest,DefaultConsoleConfigApprovalApplicationServiceTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

迁移安全 lint、Flyway 静态校验、运维 SQL 安全和脚本治理检查通过。Java 格式与测试命名检查通过。本轮验证范围为 [D2 首批](../plans/database-integrity-index-partition-remediation-2026-10-18.md#2026-11-28-执行切分)，其余配置引用继续在 REF-05/REF-07 专项登记。
