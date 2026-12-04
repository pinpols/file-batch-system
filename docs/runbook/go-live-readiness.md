# 前后端联合上线验收清单

本表用于首发和后续联合发布的放行签收。每次发布先固定同一套前后端制品，在生产同构 staging 完成 G01–G08，再用 G09 决定是否扩大生产流量。具体操作见[发布流程](releasing.md)和[staging 执行手册](go-live-staging-execution.md)，前端细项见[前端上线准入](https://github.com/pinpols/batch-console/blob/main/docs/runbook/go-live-readiness-checklist.md)。

## 联合放行签收

从本表复制本轮签收记录，填写 releaseId、两仓完整 SHA、全部镜像 digest、manifest 文件及校验和、目标环境、配置版本、初始租户与能力开关、上线窗口和上一稳定 manifest。每行记录 `PASS`、`FAIL`、`未验证` 或 `不适用`，并附同一候选、环境、时间、预期与实际、证据链接和签收人。启用的能力必须通过；明确排除的场景才可签为不适用，记录排除依据和配置证据。原始日志、截图与数据样本先脱敏，结论按日期留存在 [verifications](../verifications/README.md)。

| 门 | 签收责任 | 放行所需的实测证据 |
|---|---|---|
| G01 候选与 CI | 发布负责人、前后端 | 两仓候选 SHA 的 Full CI、适用的安全扫描和 API/OpenAPI 契约检查。解决候选代码和镜像的阻断级发现，冻结 release manifest、全部服务 digest 及上一稳定版本。候选源码、镜像或影响验收的配置变更后，重做受影响项。 |
| G02 部署与基础设施 | 运维 | staging 部署、代理/TLS、PG/Kafka/Redis/对象存储就绪。核对前端 `/healthz`、`/version.json`、后端健康与运行中逐服务 digest，覆盖实际入口和网络路径。明确生产部署、审批、验人与回滚入口，核对 [Compose CD 当前能力](compose-cd-roadmap.md)。 |
| G03 真实业务闭环 | 业务、前后端 | 真实浏览器登录后执行配置校验或导入、触发 Workflow、观察 Worker 运行并核对报告、文件或外部回执。每条主链包含一次正常完成和一次失败恢复。按请求 ID、业务日、Workflow/Job ID 和 Trace ID 对账最终状态、产物和业务副作用。覆盖实际启用的五类 Worker、补跑审批和重复投递；[Workflow 未关闭场景](../plans/workflow-daily-integration-acceptance-matrix-2026-10-14.md)及[Worker 恢复合同](../plans/worker-design-remediation-plan-2026-11-22.md#第-3-批恢复合同)按行签收。 |
| G04 权限与前端体验 | 前端、QA、安全 | 在至少两个验收租户覆盖四个正式角色。用真实浏览器和 API 核对菜单、查询、导出、审批和写入边界，确认越权读取无数据泄露，越权写入被拒且无副作用。测会话过期、维护写冻结、旧页面跨版本刷新。移动端对 iOS Safari 和 Android Chrome 验收关键值班任务，覆盖弹层焦点、完整 Trace ID 复制、断连状态与刷新、筛选选中态，按[前端矩阵](https://github.com/pinpols/batch-console/blob/main/docs/testing/release-acceptance-matrix.md)留证。 |
| G05 迁移与混版 | DBA、后端 | 以目标规模数据和实际迁移方式记录 Flyway 校验、迁移窗口、锁等待、关键约束与热冷数据对账。按本轮迁移与开关范围核对存量数据预查、写入切换、版本部署顺序及配置生效。若旧版本无法在新 schema 安全运行，演练停写、排空和恢复路径。[数据库迁移清单](db-migration-checklist.md) · [当前发布待办](../plans/todo-master.md) |
| G06 容量与业务窗口 | 业务、运维、后端 | 用本批租户、峰值流量与数据体量签收入口 p95/错误率、唯一终态完成速率、积压峰值及排空时间。峰值后须在约定窗口清空积压，Kafka 和依赖保持健康。先批准并记录阈值、测试拓扑、并发上限和可接受的首批负载，再运行容量验收。 |
| G07 恢复与回滚 | DBA、运维、后端 | 在隔离环境实测整组 Worker 中断、失租重领和滚动停机，核对单一终态、提交与外部副作用。完成 PostgreSQL PITR、业务对账和上一稳定 manifest 的恢复演练，记录 RTO/RPO、在途任务、Outbox 与外部回执如何恢复。 |
| G08 监控与值班 | 运维、值班负责人 | 证明 Trace 可跨 Console/Trigger、Orchestrator、Worker 查到实际结果。核对真实 Prometheus/OTLP、Worker/Import 积压、Kafka lag、Outbox/DLQ、错误率及备份新鲜度。受控触发和解除一次关键告警，确认值班人员实际收到、能定位并使用处置入口。 |
| G09 生产灰度 | 发布负责人、运维、业务 | G01–G08 签收后，使用同一套已验收 digest 部署，按批准租户、Workflow 或作业类型开流量。对账首批请求、终态、产物和积压，按 §6 的观察与停线条件决定继续、暂停或回滚。 |

**决策记录**

- releaseId / 两仓 SHA / manifest / 环境：________
- 本轮窗口 / 初始范围 / 流量上限 / 上一稳定版本：________
- 业务 / 前端 / 后端 / DBA / 运维签收：________
- 决策人 / 时间 / 放行范围 / 证据链接：________

| 门或场景 | 结论 | 实测值或业务结果 | 证据链接 | 签收人及时间 |
|---|---|---|---|---|
| G__ / ________ | ________ | ________ | ________ | ________ |

## 1. Phase 0 — 代码冻结门(CI)
- [ ] 按[发布门禁](../testing/release-gate.md)确认候选的实际运行范围、必验结果和制品扫描。
- [ ] 按实际启用的[租户路由拓扑](biz-tenant-routing.md)验收路由及隔离，保留对应候选与目标环境证据。

## 2. Phase 1 — staging 同构验收(**生产同构,非 testcontainers**)
每项需「跑通 + 记录 + 签字」。

### A 全链路功能
- [ ] 在隔离仿真环境运行整套 sim 与 sim-4day，保留断点续跑、清理和严格数据校验证据。
- [ ] 在已部署候选上用真实前端与后端验收 G03、G04。后端 `staging-gate` 的 runner 隔离 E2E 作为补充证据。

### B 容量 / SLO 验收
- [ ] 按 G06 核准目标吞吐、持续时间和首批上限。现有脚本的 `slo.write.p95ms`、`slo.read.p99ms`、`slo.maxErrorPct` 与 `users.peak` 用于执行签收参数。
- [ ] 同时记录 HTTP 受理、根 Workflow 和子 Job 的唯一终态速率、完成 p95、峰值积压及排空时间。对照 launch 消费、claim/report 锁等待、PG 连接和写入、Kafka lag 与 Outbox。
- [ ] 按目标环境实测的稳定容量和业务窗口余量签收首批上限。历史容量记录见[验证证据](../verifications/README.md)。

### C 灾备与韧性演练
- [ ] 在隔离环境验收整组 Worker 中断和任务恢复，回读唯一终态、Outbox 及外部副作用。
- [ ] 按[备份与 PITR](backup-and-pitr.md)实测恢复时间与可恢复点，完成业务对账。
- [ ] 验收 Kafka 短时不可用和 DLQ 重放。配置 PostgreSQL 主备的环境追加切换演练。

### D 安全签收
- [ ] 越权矩阵覆盖 batch 租户列、biz RLS 与分片路由。在 staging 通过实际账号和 API 验证跨租读取及写入被拒，关键表对账确认无副作用。
- [ ] staging 和生产的生效配置中，`batch.security.bypass-mode=false`。以实际账号验证认证、权限与审批边界。
- [ ] atomic worker RCE 隔离(ADR-029,shell/sql/http/storedproc 特权隔离)、SSRF/sensitive-data 拦截、Kafka topic/consumer-group ACL 防跨租漂移、密钥注入(非明文写入数据库)

### E 可观测验收
- [ ] OTel trace 端到端贯通:trigger → orchestrator → worker → report
- [ ] 关键 SLO 大盘 + 告警规则(吞吐/延迟/outbox 积压/DLQ/PG 锁/Kafka lag/worker lease 熔断/消费背压)
- [ ] worker 背压验收:确认 `batch_worker_semaphore_available`、pause/resume 事件和 `WorkerBackpressureSaturated` 告警均可采集,按 [`worker-backpressure-saturated.md`](playbooks/worker-backpressure-saturated.md) 完成一次受控演练
- [ ] checkpoint 证据:确认 `batch.worker.checkpoint.operations.total` 的 `load/resumable`、`advance/failure`、`complete/failure` 可查询,并按 [`platform-worker-checkpoint-howto.md`](platform-worker-checkpoint-howto.md) 记录首周命中率与跳过行数
- [ ] health / liveness 探针 + 优雅停机预算实测(drain 期间 lease 保活、不丢在飞)

## 3. Phase 2 — 割接演练
- [ ] Flyway 在生产规模的隔离数据副本上预演，记录耗时与锁影响，复核变更涉及的唯一性、幂等和同租户约束。
- [ ] 验证上一稳定镜像能否兼容已迁移 schema。对于无法兼容或无法逆转的变更，单独演练前向修复或数据库恢复，核对外部副作用和重放条件。
- [ ] 对照目标环境配置核验租户落库与实际读写路由。启用 [Console API 读副本](read-replica.md)时，验收写后读取、复制延迟和副本不可用时回退主库。

## 4. PITR 恢复验收

按[备份与 PITR 手册](backup-and-pitr.md)设置恢复点和验收预算，并在隔离环境验证平台库、业务库及适用的业务分片。

1. 保存恢复点之前已提交的样本、指纹与最后一段可恢复 WAL，验证目标点前后样本符合预期。
2. 记录从开始恢复到应用可服务的 RTO，以及故障时刻到实际可恢复点的 RPO。
3. 恢复后核对租户路由、关键约束、在途作业、Outbox 和外部回执，明确可重放范围。

`scripts/sim/dr-drill-pitr.sh` 提供单个 PostgreSQL 容器内平台库的目标点前指纹、数据库可查询耗时和重复实例检查。业务库、应用恢复、目标点之后的数据及实际 RPO 另行实测。

## 上线放行判据

- **允许首批灰度**：G01–G08 所有适用项通过，目标环境证据、应急负责人、切换窗口及回滚版本齐备。
- **停止放行**：出现跨租户访问、未授权写入、丢失或重复业务副作用、迁移或恢复不可验证、关键告警无法送达，或者任一适用必验项失败或未验证。非关键风险须记录影响、负责人、到期日、补救时限及批准人。
- **允许扩大范围**：G09 通过，观察覆盖本批典型峰值和一次相关调度/业务窗口。每一批复用相同标识对账并签收，业务日场景按实际生效窗口验收。

## 6. 灰度 / 回滚

1. 上线前填写各批租户、开关、流量上限、观察窗口、错误率/延迟/队列阈值及值班人。保留变更前的同时间尺度基线，确认预留回滚时间。
2. 若出现隔离或数据一致性问题立即停止进流。若超过签收的错误率、延迟或积压阈值，或积压无法按约排空，暂停扩大范围并按预案处置。保持认证和租户隔离生效，暂停入口或消费前记录在途状态并核对 lease 与重放风险。
3. 恢复上一稳定 manifest 之前核对 schema 和配置兼容性。外部已交付结果、Flyway 和业务数据单独对账与处置，避免盲目重投。恢复后以真实登录、单链路业务、终态和告警送达重新验证，再决定恢复进流。
