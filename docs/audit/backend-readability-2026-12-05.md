# 后端 Java 可读性深查 · 2026-12-05

基线：`fix/workbook-calendar-preflight`，HEAD `4becbc05c` 加审查时工作区。工作区有在途编辑，以类和方法为定位依据。参照[编码约定](../coding-conventions.md)与[可读性路线图](../plans/java-readability-refactoring-roadmap-2026-08-12.md)。以下为当前实现的静态证据，优先级按误读后果排序。

| 优先级与位置 | 当前证据与误读后果 | 建议与验收 |
|---|---|---|
| 高：Worker `AbstractPipelineStepExecutionAdapter`，类注释 44–53、`doExecute` 183–203 | 注释承诺异常都会标记失败并转响应。文件读取、创建实例、发布执行属性均在 `try` 之前；发布属性时甚至已经拿到了实例。入口 `execute` 只有 `finally`。仅凭类契约无法判断调用方何时会收到异常、何时已有实例可供收尾。 | 写清三个阶段：创建前、已创建但未进入阶段执行、进入阶段执行。以读取抛错、阶段抛错分别核对异常传播、响应及失败标记；不要为配合旧注释直接扩大 catch。 |
| 高：Console `ConsoleTenantReadinessService`，类注释 34–38、`checkChannels` 135–155 | 注释称启用渠道配置为空或非 NONE 鉴权缺端点会阻断。实际只在需要鉴权且配置为空时产生检查项；Mapper `FileChannelConfigMapper.xml:194–203` 查出了 `target_endpoint`，这里没有读取。`ConsoleTenantReadinessServiceTest` 还明确要求 NONE + `{}` 可以就绪。读者会高估 `ready` 对端点完整性的保证。 | 对齐注释、测试名和规则。验收应能从测试区分 NONE + 空配置、PASSWORD + 空配置、PASSWORD + 非空配置但无端点。最后一种是否应阻断属于业务决定。 |
| 中：Orchestrator `TaskOutcomeInstanceProgressor.advance` 75–89、`refreshActiveNodes` 147–154 | 同一个 `activeNodes` 被传入 `TaskOutcomeDagProgressor`，在 69、133 行移除/加入节点，随后调用方清空集合并按最新 node_run 回填。入口从同一个 `node` 再读它来判断 Workflow 是否继续，表面看不出这已经不是派发前的游标。 | 让完成节点的步骤显式给出刷新后的活跃节点，用该结果判断收尾。验收分开核对兄弟节点仍活跃和 END 后无活跃节点；保留现有 report 事务和读写顺序。 |
| 中：Java SDK `KafkaTaskConsumer.processPolledRecords` 226–236、`handleRecordAndMaybeCommit` 343–388 | 调用方用 `!handleRecordAndMaybeCommit(rec)` 决定跳过本批同分区后续记录。WITHHOLD、RETRY_LATER、提交异常都返回 false，但前者按分区时间重试，后两者走 `seekAndPause`；方法名没有说明返回值控制的是批内遍历。 | 用能表达“本批此分区能否继续”的返回名或结果类型，保留分支各自的暂停/恢复策略。验收覆盖三种延后原因及同一批其他分区仍能提交。 |

## 覆盖与检查

`python3 scripts/ci/report-java-readability-inventory.py` 统计生产 Java 3,138 个：Common 368、Console 1,268、Orchestrator 801、Trigger 135、Worker 461、SDK 96、security-scan 9。人工追踪上表四条路径；其余模块仅机器盘点，非 Java SDK、前端不在本轮。32 个至少 700 行的文件仅作为候选，不据此判定需要拆类。

- `python3 scripts/ci/check-java-readability.py`：通过，检查显式类型及配置代理约定，不覆盖上表的语义。
- `python3 scripts/ci/report-java-readability-inventory.py --check docs/stats/java-readability-inventory.md`：失败，审查时工作区生成结果与快照不同，差异包括大类行数及公开方法行号；待在途源码稳定后重新生成核对。
- 未执行 Maven 测试、集成测试或真实服务验证；表中的验收条件是后续行为保持要求，本轮未改变实现。

## 整改与定向回归

在 `fix/consolidate-backend-validation` 工作区完成四项整改。Worker 明示异常收尾边界，并增加读取抛错和阶段抛错用例；Console 保留既有就绪规则，补充有鉴权配置但无端点的用例。普通回报和硬超时两条路径都使用节点推进后返回的活跃节点快照；SDK 用具名结果区分继续处理与暂缓本批同分区后续记录。

- Maven 定向 `test`：Console 就绪检查 13 项、Worker 生命周期 11 项、Orchestrator 回报及 DAG 收尾 16 项、SDK 位移决策及背压 15 项；共 55 项通过，无失败或跳过。
- `./mvnw -q test-compile`、Java 可读性静态检查与刷新后的机器清单一致性检查均通过。未执行完整测试套件或真实服务联验。
