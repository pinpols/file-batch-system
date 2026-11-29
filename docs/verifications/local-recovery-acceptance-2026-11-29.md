# Worker 恢复、Workflow 与 Console 本地收尾（2026-11-29）

后端基线为 `5278a8155`，配对前端基线为 `ae80f9df3`。使用独立工作树、Java 21、Maven Wrapper 离线模式、Testcontainers PostgreSQL 17、Kafka 和 Valkey。验收只在本机隔离环境执行。

| 范围 | 本轮证据 | 还需实际环境确认 |
|---|---|---|
| Import | `LoadStepCheckpointCrashResumeIntegrationTest` 7/7。业务分块已提交而位点未推进时恢复，同一数据不会双写；非幂等插件启用续跑时在首次业务写入前被拒绝。另覆盖文件指纹/重建、分块确认不完整和终态恢复。 | 每个外部插件是否按其业务合同确认整个分块，目标表的幂等键和副作用，分区头重跑的业务代价。 |
| Dispatch | `HttpDispatchChannelIdempotencyTest` 6/6、`RemoteFilesystemAmbiguousOutcomeTest` 4/4。验证稳定的请求身份和投递成功后确认丢失时的未知结果保护。 | 实际接收方的幂等合同与回执、SMTP 及远程通道的独立核对证据。 |
| Atomic | 围栏 5/5、真实 PostgreSQL SQL 执行 7/7、本机 Shell 真实进程 4/4、Spark 参数/白名单/dry-run 15/15。 | 外部 SQL 提交证据、真实 Spark application 身份及 Shell 在目标机留下的副作用。 |
| Workflow | `WorkflowRunResumeRecoveryIntegrationTest` 6/6；`WorkflowSensorApplicationContextRestartIntegrationTest#shouldWakeAtDeadline_whenNextFileProbeWouldBeLater` 定向复跑 1/1。后者是前一主干 Full CI 的失败点；本次只证明该用例在当前隔离环境通过。 | 目标拓扑切换与回切、目标规模和停机/追平预算、目标故障域。保持 [联合矩阵](../plans/workflow-daily-integration-acceptance-matrix-2026-10-14.md) 24/36 正式验证、12/36 部分验证。 |
| G07 后端 | 原子节点预设服务测试 15/15、真实 PostgreSQL 写路径 6/6。验证合法参数落库、非法类型/字段与敏感参数拒绝。 | 外部执行器实际执行和生产发布验收。 |
| Console AI、使用率和维护 | `ConsoleAiAuditServiceIntegrationTest` 5/5、`ConsoleAiConversationPageIntegrationTest` 1/1，覆盖真实数据库中的加密会话、租户和属主隔离；`ConsoleUsageDailyIntegrationTest` 2/2，覆盖 PG 并发累加和 RLS；维护状态与过滤器共 14/14，覆盖生效状态、全屏/只读模式和受限旁路。 | 真实 provider 并发、限流与超时、目标环境业务用量对账及设备验收。 |

## 运行入口

- `WorkerReportLostAfterBusinessCommitE2eIT` 的 Import 和 API_PUSH 两个独立 Worker 进程用例均通过。Import 强杀后换进程按检查点续跑，任务成功、最终位点推进，目标库恰好保留两条预期业务行。API_PUSH 在测试接收方提交后、返回确认前强杀 Worker，任务标记外部结果未知，接收端回读请求数与业务副作用数均为 1，幂等键和请求身份保持一致。
- Worker、Workflow 与 G07 使用 `./mvnw -o -pl batch-e2e-tests -am -Dtest=... -Dsurefire.failIfNoSpecifiedTests=false test`，按上表类和方法筛选。
- Console 使用同一 Maven 参数模式，模块为 `batch-console-api`，类为上表的会话、使用率测试以及 `MaintenanceModeFilterTest` 和 `ConsoleMaintenanceApplicationServiceTest`。

两次 Maven 运行均以 `BUILD SUCCESS` 结束，前一轮 78 项、后一轮 22 项均无失败和跳过。

目标环境的外部合同、容量签收和发布门保持原关闭条件。验收样例中的接收方由测试控制，Spark 用例不连接外部集群。
