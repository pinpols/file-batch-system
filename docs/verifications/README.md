# 验证证据索引

本目录保存按日期冻结的测试、压测和质量验证证据。报告不代表持续保证；上线结论必须结合最新代码、
[`../testing/release-gate.md`](../testing/release-gate.md) 与目标环境重新验证。

## 最新基线

| 文档 | 范围 |
|---|---|
| [operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md](operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md) | 业务可运营性专项（`OPS-20261219-01/02/03`：O1/O3/O4/O5 真实 PG 17 联验、A20 与日结调度联验、O2/O5 双角色 Chromium E2E）与 `AI-REL-03` 本地隔离故障注入对照/回退演练，并捕获修复 `BatchDayMapper.xml` 生产 SQL 缺陷；不替代目标集群长稳压测与合规签审 |
| [launch-capacity-p0-p1-p2-2026-12-18.md](launch-capacity-p0-p1-p2-2026-12-18.md) | 宿主 JAR 诊断口径下的 P0（1,500 + 10,000 请求 12 阶段闭合与 `pg_stat_statements` 画像）、P1（Trigger 200 rps 四组单变量对照）及 P2 批次 1（`job_instance` 37 分区裁剪与后台重复键扫描降频 1,500 请求 A/B：12.66→17.21/s，launch 498→332 ms）；不替代 Docker `benchmark.yml` 或生产多宿主基线 |
| [full-scenario-local-acceptance-2026-12-17.md](full-scenario-local-acceptance-2026-12-17.md) | 本机非 bypass（`bypass-mode=false`）全场景验收（A01–A32 本机可执行项）与 1,500 请求 @25 rps 受控容量/排空验证：修复后端配置包重复导入版本撞库、前端 tooltip 遮挡与契约漂移后，后端 6 大核心恢复/隔离场景 164/164 PASS、三租户覆盖包 36/36 + 触发矩阵 8/8（44/44）全部 SUCCESS、前端受影响专项全绿；不替代 staging G01–G09 签收 |
| [console-ai-live-provider-eval-2026-12-16.md](console-ai-live-provider-eval-2026-12-16.md) | 本机真实外部模型（`deepseek-v4.1-flash-economy`）60 例诊断排序评测、Token 预算偏差校准与本地 `batch-console-api` 流式/RAG/工具/审计/成本全链路冒烟；不替代目标环境压测与合规签审 |
| [local-business-role-acceptance-2026-12-06.md](local-business-role-acceptance-2026-12-06.md) | 开发环境联调，不是生产上线验收。本地四类测试用户的业务读、跨租户和写拒绝；bypass 下的匿名管理员不签成生产认证 |
| [load-test-10w-benchmark-2026-12-04.md](load-test-10w-benchmark-2026-12-04.md) | 本地 benchmark 10 万请求：200 rps 仅 6,585/100,000 受理且 Trigger 重启 4 次；25 rps 100,000 全部 HTTP 成功，但 launch 仅 5.03/s，注入结束约 7.7 万未完成，Kafka 不稳定使该轮不可比 |
| [object-store-fault-drill-2026-11-29.md](object-store-fault-drill-2026-11-29.md) | 对象存储不可用故障模式表、MinIO + Toxiproxy 停机/超时上传下载探针与 Export 产物登记恢复重跑演练 |
| [local-recovery-acceptance-2026-11-29.md](local-recovery-acceptance-2026-11-29.md) | Import、Dispatch、Atomic 恢复，Workflow 复验，G07 与 Console AI、用量及维护过滤器的本地证据 |
| [redis-fault-drill-2026-11-29.md](redis-fault-drill-2026-11-29.md) | `ARCH-20261113-12` Redis 故障模式表、Outbox 停摆 / Quota 混沌 / ShedLock JDBC 切换实容器演练与 `ARCH-20261113-04` 调度锁全量守护 |
| [config-approval-tenant-reference-2026-11-29.md](config-approval-tenant-reference-2026-11-29.md) | D2 C01 同租户引用、真实 HTTP 删除竞态、空库 Flyway 与租户清理回归 |
| [full-ci-failure-recovery-2026-11-25.md](full-ci-failure-recovery-2026-11-25.md) | #1458、#1461、#1462 的失败根因、修复与定向证据 |
| [backend-oss-reuse-acceptance-2026-11-22.md](backend-oss-reuse-acceptance-2026-11-22.md) | 1A Cron 缓存换 Caffeine 容量淘汰与回归；Alertmanager 契约 smoke、真实 AM 全链与租户分流、silence/inhibit；1B/2A 关闭、2B 暂缓；目标环境送达未验证 |
| [process-staging-partition-owner-drill-2026-12-12.md](process-staging-partition-owner-drill-2026-12-12.md) | PG-R5 分区创建受限角色演练：实测分区 DDL 需父表属主，未预建日期静默落 DEFAULT；决策由 owner 预建分区，并验证 owner 维护脚本、受限角色复核脚本与 DEFAULT 冲突回滚；目标环境调度与账号复核未执行 |
| [platform-control-plane-restricted-role-drill-2026-11-05.md](platform-control-plane-restricted-role-drill-2026-11-05.md) | 控制面平台库受限角色本地演练：Console/Trigger/Orchestrator 模块测试按生成授权执行，修正生成器缺口与冷热表漂移检查授权；发现的 Console 作业依赖 RLS 问题已修复，Orchestrator 测试数据清理仅限非生产 owner 运行；未切换目标环境 |
| [workflow-schedule-defaults-2026-11-05.md](workflow-schedule-defaults-2026-11-05.md) | SIM 22/24 调度缺省值根因、Console/Trigger 修复边界、回归与未验证项；现有业务数据不自动修改 |
| [platform-worker-restricted-role-drill-2026-11-04.md](platform-worker-restricted-role-drill-2026-11-04.md) | Worker 平台库受限角色本地演练：五类 Worker E2E 流水线按生成授权执行，四类 0 拒绝；Atomic SQL/存储过程任务默认回落平台库待裁定；未切换目标环境 |
| [security-alert-remediation-2026-12-19.md](security-alert-remediation-2026-12-19.md) | 本轮 4 条 CodeQL `java/log-injection` 告警的 `LogSanitizer` 修复、失败路径行为测试与待复扫关闭说明 |
| [security-alert-remediation-2026-11-28.md](security-alert-remediation-2026-11-28.md) | 本轮 13 条 CodeQL 告警的逐项判定、调度快照读写隔离与定向验证 |
| [security-alert-remediation-2026-10-31.md](security-alert-remediation-2026-10-31.md) | GitHub Security and quality 告警处置：日志注入修复、Rust 依赖升级、aiohttp 已修复复核、13 条误报判定证据；CodeQL 复扫与告警关闭未验证 |
| [load-test-local-2026-11-15.md](load-test-local-2026-11-15.md) | 本地 launch 与 Console 读压测跑通：受控探测 42 rps/p95 811 ms、Gatling 1 用户/秒通过；定位同日批次日结算栅栏串行与宿主机负载污染，Gatling 高注入数字不作容量结论 |
| [load-test-local-capacity-2026-10-31.md](load-test-local-capacity-2026-10-31.md) | launch 受理链路本地压测：20/50/100 rps 六轮，含冷启动复测与 429 准入拒绝归因；固定业务日走去重路径，不代表新建实例容量 |
| [前后端Bug审查与验证汇总](../review/frontend-backend-bug-review-2026-10-27.md#backend-validation-record) | 配置身份140项/真实PG61项，Worker Core402项、上游783通过/5跳过、配额真实PG12/Redis6项；前轮迁移4项独立保留；配对前端证据与首红范围保留 |
| [wdi-local-security-validation-2026-10-25.md](wdi-local-security-validation-2026-10-25.md) | 本地秘密/SAST/依赖、B199/B200各8镜像与认证DAST；保留NVD失败及告警边界 |
| [wdi-local-closure-2026-10-25.md](wdi-local-closure-2026-10-25.md) | 双仓测试/模型/脚本、批量接线、真实SIM/浏览器和开关证据；原始WARN与新增维护候选分列 |
| [wdi-functional-closure-2026-10-25.md](wdi-functional-closure-2026-10-25.md) | readiness、Kafka 耗尽恢复、WR-04、独立 SDK 故障边界及配置导入定向验证；与正式发布验收分开 |
| [local-log-retention-2026-10-24.md](./local-log-retention-2026-10-24.md) | 本地日志默认留存、内容校验归档、保护边界、CLI与预览证据；真实日志未清理，全仓高风险操作基线仍有既有差异 |
| [worker-five-load-validation-2026-10-04.md](./worker-five-load-validation-2026-10-04.md) | 五类 Worker 1w / 10w 压测验收记录模板与当前证据入口 |
| [worker-local-runtime-performance-2026-09-14.md](worker-stress-and-recovery-validation-2026-09-14.md) | 本地 JVM Worker 严格阶梯、混合压力与故障恢复复测 |
| [worker-local-runtime-performance-2026-09-20.md](worker-local-acceptance-and-mixed-load-2026-09-20.md) | 2026-09-20 的本地构建、BE acceptance、SIM 全场景与30秒 mixed 复测；不覆盖9月14日的阶梯/故障画像 |
| [heavy-workload-guarantees-2026-09-14.md](./heavy-workload-guarantees-2026-09-14.md) | 重任务容量、资源池、长任务、下游健康和墙钟吞吐保障 |
| [control-plane-100k-throughput-optimization-2026-09-12.md](./control-plane-100k-throughput-optimization-2026-09-12.md) | 控制面 10 万任务吞吐 |
| [batch-day-dry-run-verification-2026-09-11.md](./batch-day-dry-run-verification-2026-09-11.md) | 整批量日 dry-run |
| [control-plane-admission-optimization-2026-09-05.md](./control-plane-admission-optimization-2026-09-05.md) | 控制面准入与排空 |
| [trigger-drain-optimization-2026-09-02.md](./trigger-drain-optimization-2026-09-02.md) | Trigger drain |
| [import-export-dispatch-scenario-performance-2026-09-01.md](./import-export-dispatch-scenario-performance-2026-09-01.md) | Import、Export、Dispatch 场景性能 |
| [process-atomic-scenario-performance-2026-09-01.md](./process-atomic-scenario-performance-2026-09-01.md) | Process、Atomic 场景性能 |
| [long-batch-schedule-processing-2026-08-31.md](./long-batch-schedule-processing-2026-08-31.md) | 长作业调度处理 |
| [front-ops-joint-system-verification-2026-08-29.md](./front-ops-joint-system-verification-2026-08-29.md) | 前台运维联合验证 |
| [import-mainline-scenario-closure-2026-08-28.md](./import-mainline-scenario-closure-2026-08-28.md) | Import 主链收口 |
| [control-plane-hot-path-optimization-2026-08-25.md](./control-plane-hot-path-optimization-2026-08-25.md) | 控制面热路径 |
| [quality-closure-2026-08-21.md](./quality-closure-2026-08-21.md) | 质量收尾复验 |

## 历史容量与场景证据

- [load-test-report-2026-04-25.md](load-test-report-2026-04-25.md)：早期单实例调度拐点压测，数字只适用于当时构建和负载。
- [worker-stage-coverage-2026-04-25.md](worker-stage-coverage-2026-04-25.md)：IMPORT / EXPORT / DISPATCH 三类 Worker 的历史运行证据；当前场景入口见 [后端 Sim 可靠性场景组](../testing/backend-sim-reliability.md)。


其余 2026-05 至 2026-06 报告用于历史对比：
[sim E2E](./sim-e2e-2026-05-29.md)、
[流式大文件](./streaming-large-file-import-export-2026-06-06.md)、
[控制面 Worker](./control-plane-worker-throughput-2026-06-07.md)、
[Process Worker](./process-worker-throughput-2026-06-07.md)、
[Import 千万行](./import-partition-replace-copy-10m-system-2026-06-07.md)、
[Worker 矩阵](./worker-matrix-verification-2026-06-08.md)、
[Worker 业务矩阵](./worker-business-scenario-matrix-2026-06-08.md)、
[Worker P2 容量](./worker-p2-capacity-profile-2026-06-08.md)、
[预生产 P0 压测](./preprod-worker-p0-pressure-2026-06-08.md)、
[多租户单机峰值](./multitenant-peak-single-node-ceiling-2026-06-13.md)。

历史静态扫描见审计目录；下列独立验收和扫描均按原基线追溯： [2026-08-05](../archive/audit/sonar-full-scan-2026-08-05.md)、
[原始 CSV](../archive/audit/sonar-full-scan-2026-08-05.csv)、[2026-08-06](../archive/verifications/batch-4-ci-coverage-validation-2026-08-06.md)。

## 构建、CI 与对象存储验证

| 文档 | 职责 |
|---|---|
| [build-time-optimization-2026-09-12.md](build-time-optimization-2026-09-12.md) | Java 应用构建耗时分析与优化验收 |
| [ci-gate-runtime-optimization-2026-10-07.md](ci-gate-runtime-optimization-2026-10-07.md) | CI 门禁耗时分析与优化记录（2026-10-07） |
| [rustfs-poc-2026-09-25.md](rustfs-poc-2026-09-25.md) | RustFS S3 Compatibility POC |
| [s3-compatible-backend-comparison-2026-09-25.md](s3-compatible-backend-comparison-2026-09-25.md) | RustFS and SeaweedFS Aligned S3 Validation |
| [seaweedfs-poc-2026-09-25.md](seaweedfs-poc-2026-09-25.md) | SeaweedFS S3 Compatibility POC |

- [script-runtime-compatibility-validation-2026-09-01.md](script-runtime-compatibility-validation-2026-09-01.md)：原兼容矩阵中的 Python PostgreSQL fallback 与失败退出码历史实测。

## 专题入口

| 文档 | 职责 |
|---|---|
| [resilience4j-sb4-compat-2026-09-25.md](resilience4j-sb4-compat-2026-09-25.md) | Resilience4j 与 Spring Boot 4 兼容性 |

## 文件用途补充

| 文档 | 用途 |
|---|---|
| [control-plane-worker-throughput-2026-06-07.md](control-plane-worker-throughput-2026-06-07.md) | Control Plane Worker Throughput Baseline - 2026-06-07 |
| [import-partition-replace-copy-10m-system-2026-06-07.md](import-partition-replace-copy-10m-system-2026-06-07.md) | Import PARTITION_REPLACE_COPY 1000w 系统链路验证（2026-06-07） |
| [multitenant-peak-single-node-ceiling-2026-06-13.md](multitenant-peak-single-node-ceiling-2026-06-13.md) | 多租户并发峰值流量 — 单机控制面吞吐上限实测(2026-06-13) |
| [preprod-worker-p0-pressure-2026-06-08.md](preprod-worker-p0-pressure-2026-06-08.md) | 上线前 Worker P0 压测复验报告 - 2026-06-08 |
| [process-worker-throughput-2026-06-07.md](process-worker-throughput-2026-06-07.md) | Process Worker Throughput Report - 2026-06-07 |
| [sim-e2e-2026-05-29.md](sim-e2e-2026-05-29.md) | sim 端到端真实跑通验证(2026-05-29) |
| [sonar-report-2026-08-06.md](../archive/verifications/batch-4-ci-coverage-validation-2026-08-06.md) | Batch 4 验收报告 |
| [streaming-large-file-import-export-2026-06-06.md](streaming-large-file-import-export-2026-06-06.md) | 百万级宽表长字段 流式导入/导出 实证(2026-06-06) |
| [worker-business-scenario-matrix-2026-06-08.md](worker-business-scenario-matrix-2026-06-08.md) | Worker 业务场景矩阵验证报告（2026-06-08） |
| [worker-matrix-verification-2026-06-08.md](worker-matrix-verification-2026-06-08.md) | Worker 压测矩阵复核报告 - 2026-06-08 |
| [worker-p2-capacity-profile-2026-06-08.md](worker-p2-capacity-profile-2026-06-08.md) | Worker P2 本地容量画像报告 - 2026-06-08 |

## Worker 两轮记录的范围

- [2026-09-14 阶梯与恢复验证](worker-stress-and-recovery-validation-2026-09-14.md)：含1/2/4/8阶梯、混合流量、Process进程终止和数据库会话中断恢复。
- [2026-09-20 本地验收与混合压测](worker-local-acceptance-and-mixed-load-2026-09-20.md)：重新构建、完整本地验收、SIM全场景与30秒混合流量。

两轮基线和验证范围不同，后者不等同于覆盖前者全部场景；日期报告保留原结论，不推导为本轮改造已验收。

- [后端 Bug 运行复现与整改验证（2026-10-26）](backend-bug-remediation-2026-10-26.md): 9 项修复、真实 PostgreSQL/SQLite/Kafka 与定向回归证据。
