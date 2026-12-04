# 上线 staging 执行手册

> 按[联合上线验收清单](go-live-readiness.md#联合放行签收)记录同一候选的结果。容量目标按本轮业务窗口签收，灾备目标按[备份与 PITR](backup-and-pitr.md)核对。
> 通用前置:`unset BATCH_ENV_COMMON_ROOT`(防 profile 污染);staging 的 app(orchestrator+workers+console+trigger)+ infra(PG/Kafka/MinIO/Valkey)已起。

---

## Phase 1-A · 全链路功能

以下仿真命令仅在独占的隔离环境对合成数据执行。启用真实认证的 staging 使用指定测试租户和账号，保留权限与租户隔离配置。

```bash
# 在专用仿真环境连跑完整场景。
bash scripts/local/sim-harness.sh all
# 收尾静默(负向 cron→MANUAL + 清死信)
bash scripts/sim/98-quiesce-schedules.sh
```
仿真通过需完整阶段执行成功，包含 checkpoint-crash。真实 staging 使用同一个 releaseId，通过浏览器操作、API Trace、数据库终态和外部产物完成 G03/G04 联合对账。

- [ ] 启用平台共享池时，切换到允许回退的业务租户，在桌面和移动端 Worker 列表核对在线共享节点标记。即使该租户有专属节点，也应能查看共享池。用租户管理员核对共享池只读，用关闭回退的租户核对列表隔离。

签收人及证据：__________

## Phase 1-B · 容量 / SLO

对获准承压的 staging，按[负载测试手册](../../load-tests/README.md)配置目标 URL、独立租户和 Workflow ID，分开执行入口受理、控制面混压和真实 Worker 完成场景。`LaunchPipelineCompletionSimulation` 要保留终态轮询，并回读关键副作用。测试按 G06 本轮批准的负载与 SLO 执行。

峰值时从监控记录根 Workflow 和子 Job 完成速率、Outbox 积压、Kafka consumer lag、PG 锁等待及写入速率。
通过需同时满足本轮入口 SLO、Workflow/Job 唯一终态完成目标及约定的积压排空窗口。验收报告记录实际注入、受理、终态、积压峰值和排空时间。
签收人及证据：__________

## Phase 1-C · DR 演练

先确认演练使用独占 Worker、已获准中断的依赖和独立恢复目标。记录受影响租户、在途任务、备份标识、恢复回读与收尾方案。

- [ ] 整组 Worker 演练使用 `scripts/sim/dr-drill-fleet-crash.sh`。按现场填入平台 PostgreSQL 容器和实际 Worker 容器名，并按 lease 超时和重跑窗口填写 `SETTLE_TIMEOUT_S`。先准备在途载荷，恢复后回读唯一终态、Outbox 和实际外部副作用。
- [ ] PITR 按[备份与恢复手册](backup-and-pitr.md)实施。使用 `scripts/sim/dr-drill-pitr.sh` 取证时，准备目标点前后的样本，并确认恢复前后脚本通过 `PG_CONTAINER` 查询的是本次演练实例。单独核对目标点之后的数据、业务库、应用恢复时间及实际 RPO。
- [ ] 验证 Kafka 短时不可用与 DLQ 重放。目标拓扑配置 PostgreSQL 主备时，另行演练应用侧切换与回读。

签收人及证据：__________

## Phase 1-D · 安全签收

- [ ] 核对生效的后端应用配置中 `batch.security.bypass-mode` 为 `false`，按 G04 执行四角色和两租户的授权矩阵。
- [ ] 对隔离测试租户验证未认证和无权限操作按契约拒绝，并回查业务数据、产物和审计。用实际业务数据库角色验证 RLS 有效。
- [ ] 复核候选镜像和依赖扫出的高危项，以及已启用外部接入的凭据、访问范围和联验证据。
签收人及证据：__________

## Phase 1-E · 可观测

- [ ] OTel trace 端到端贯通(trigger→orchestrator→worker→report,一个 traceId 串全)
- [ ] SLO 大盘:吞吐 / p99 / outbox 积压 / DLQ / PG 锁 / Kafka lag
- [ ] 告警规则 + health/liveness 探针 + 优雅停机预算实测(drain 期 lease 保活、不丢在飞)
签字:__________

## Phase 2 · 割接演练

按[数据库迁移清单](db-migration-checklist.md)在可恢复的隔离副本执行本轮迁移入口。迁移会实际写入副本。记录前后 schema、关键约束与数据对账、迁移时间及锁影响，并按 G05/G07 验证上一版本兼容性或恢复方案。
签收人及证据：__________

## Go / No-Go 总闸

汇总环境、候选版本、执行结果与签收人，按[联合 Go / No-Go 判据](go-live-readiness.md#上线放行判据)决定是否允许首批灰度或扩大范围。
