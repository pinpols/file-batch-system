# Redis 故障模式表与 ShedLock JDBC 切换本地演练记录（2026-11-29）

本轮针对 `ARCH-20261113-12`（全面审查 Redis 故障演练）与 `hardening-backlog.md`（ShedLock JDBC 切换演练）执行本地真实容器演练，并汇总各依赖路径的故障模式边界。本地环境为 Temurin 21 + Testcontainers（PostgreSQL 17.11、Redis、Kafka），**不等同于 staging/生产多实例长稳演练**。

## 1. Redis 故障模式表（按路径与代码事实）

| 路径 / 组件 | Redis 不可达时行为 | 降级策略与恢复边界 | 代码与实测证据 |
|---|---|---|---|
| **Outbox 集群熔断器**（`OutboxPublishCircuitBreaker`） | 无法读写共享熔断状态时，平滑退化为进程内本地熔断，不阻断 `OutboxPollScheduler` 投递；Redis 恢复后自动回到集群态 | fail-open 到本地态；停摆期间不丢事件 | `OutboxCircuitBreakerRedisDownIntegrationTest`（实容器停摆通过） |
| **租户/队列配额状态**（`RedisQuotaRuntimeStateService`） | 支持按配置切换 `FAIL_CLOSED`（拒绝新占槽）与 `FAIL_OPEN`（放行并记 WARN） | 由 `failureMode` 显式控制；超时与连接异常均按策略收敛 | `QuotaRedisFailureModeChaosIT`（实容器混沌通过） |
| **Console HTTP 幂等拦截器**（`ConsoleIdempotencyInterceptor`） | `GET` / `setIfAbsent` 异常直接 fail-closed 返回 `503 SERVICE_UNAVAILABLE`；2xx 写 `DONE` 失败时保留 `PENDING` 并由 PostgreSQL `ConsoleDurableIdempotencyStore` 兜底去重 | fail-closed 保安全（宁可拒绝不双写）；Redis 恢复后原键可安全重试 | `ConsoleIdempotencyInterceptorTest`（13/13 通过） |
| **Console 限流熔断器**（`RedisRateLimitCircuitBreaker`） | 连续失败达阈值后 Resilience4j 熔断器打开，限流 fail-open 放行并按冷却窗口半开单探针恢复 | fail-open 保可用；与幂等 fail-closed 互补 | `RedisRateLimitCircuitBreakerTest` |
| **ShedLock 分布式锁**（默认 `BATCH_SHEDLOCK_PROVIDER=redis`） | Redis 不可达期间，Orchestrator 49 个 `@SchedulerLock` 定时任务与 Trigger 6 个定时任务无法取锁跳过；`OutboxPollScheduler` 编程式锁同理 | 切换至 `BATCH_SHEDLOCK_PROVIDER=jdbc` 可脱离 Redis 依赖（需全停→切配置→全起，避免双 provider 混跑）；PostgreSQL `batch.shedlock` 承载互斥 | `ShedLockConfigurationIntegrationTest` + `ShedLockJdbcConfigurationIntegrationTest`（实容器通过） |
| **动态分片心跳**（`RedisShardAssignmentProvider`） | `heartbeat()` 捕获异常并标 `coordinationHealthy=false`、记 WARN；`OutboxPollScheduler` 保留最后分片或退化为静态分片配置 | 可观测降级；需配合运维告警介入 | `RedisShardAssignmentProviderTest` |

## 2. 本轮实容器演练结果（2026-11-29）

基线：`main` `abda5c539`（分支 `feature/full-system-p2-p3-hardening`）。

| 演练项 | 测试类 | 结果 | 验证内容 |
|---|---|---|---|
| Outbox 熔断器 Redis 停摆与 ShedLock Redis/JDBC 切换 | `OutboxCircuitBreakerRedisDownIntegrationTest`、`ShedLockConfigurationIntegrationTest`、`ShedLockJdbcConfigurationIntegrationTest` | **7/7 通过** | 真实 Redis 停摆下 Outbox 投递不中断；`BATCH_SHEDLOCK_PROVIDER=jdbc` 完整 Orchestrator 上下文装配与 PostgreSQL 互斥锁语义通过 |
| Quota Redis 混沌故障（超时 / 断连） | `QuotaRedisFailureModeChaosIT` | **1/1 通过** | 真实 Redis 故障下 `FAIL_CLOSED` 与 `FAIL_OPEN` 两种故障模式行为准确 |
| Orchestrator 定时任务分布式锁全量守护 | `OrchestratorSchedulerLockContractTest` | **1/1 通过** | 49 个集群 `@Scheduled` 任务全部具备 `@SchedulerLock`，仅 2 个按设计为每副本本地循环 |

```bash
./mvnw -o -pl batch-orchestrator -am \
  -Dtest=OutboxCircuitBreakerRedisDownIntegrationTest,ShedLockJdbcConfigurationIntegrationTest,ShedLockConfigurationIntegrationTest,QuotaRedisFailureModeChaosIT,OrchestratorSchedulerLockContractTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

## 3. 仍需目标环境验证的边界

- 多副本同时切 `BATCH_SHEDLOCK_PROVIDER=redis -> jdbc` 的停机窗口与灰度回滚 SOP 仍待 staging/运维环境实测；
- Kafka Broker 与 PostgreSQL 主库不可用的真实环境故障切换仍由 [HA Readiness](../runbook/ha-readiness.md) 与 staging 演练承接。
