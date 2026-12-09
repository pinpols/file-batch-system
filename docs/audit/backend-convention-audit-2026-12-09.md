# 后端全仓代码规约复核 · 2026-12-09

本轮按 `project-engineering-review` 覆盖 `file-batch-system` 仓库。开始时工作树干净，本地分支提交为 `90bf9c0e6`。其 Git 树 `b6caecf8b97ac1e656c31270c5bc1decef3ddedd` 与远端 `main@0d2b621d8` 的合并提交相同。范围包含 Java 生产和测试源码、Mapper、Flyway、脚本、配置、CI 与仓内五语言 SDK。Console 对外契约纳入后端核对，配对前端是独立仓库。[编码规约](../coding-conventions.md) · [工程基线](../agent-baseline.md) · [25 个工作包](../../.agents/skills/project-engineering-review/references/backend-convention-coverage.md)

## 初审发现与关闭条件

| 编号 | 复核发现 | 关闭条件 |
|---|---|---|
| CONV-20261209-01 | **并发测试依赖固定等待。** `WorkflowActiveRunLimitConcurrencyIntegrationTest` 等降额线程发出“开始”信号后睡眠 150 ms，再提交占槽事务。这个信号早于实际 PostgreSQL 加锁查询。慢机器上，测试可能在查询尚未进入锁等待时提交，弱化了双事务交错断言。证据来自源码，尚未观察到该用例本轮失败。[用例](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/WorkflowActiveRunLimitConcurrencyIntegrationTest.java) | 用独立连接等待 PostgreSQL 已观察到目标会话被锁阻塞，再放行持锁事务，继续验证降额与槽位条件。 |
| CONV-20261209-02 | **宽 DAG 测试把单次墙钟顺序当成功条件。** 宽度 1 与 32 各执行一次，断言后者耗时不小于前者。冷启动或宿主调度波动足以改变顺序，派发正确时也可能失败。当前用例已经逐次校验首节点派发数量。[用例](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/LaunchInitialDispatchCostIntegrationTest.java) | 业务回归断言节点派发与运行身份。墙钟作为诊断输出，宽度间延迟对比走同构建的容量实验。 |
| CONV-20261209-03 | **三域集成测试直接把多行 SQL 放进 JDBC 调用或断言。** §14.8 要求先声明可读的具名 SQL。按常见 JDBC 变量名扫描命中 42 处，Orchestrator 27、Console 11、Worker 4。人工复核了下列代表性调用，其他命中仍需逐项裁定。[容量统计测试](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/EndToEndSummarySqlIntegrationTest.java) · [Dispatch 回执测试](../../batch-worker/dispatch/src/test/java/io/github/pinpols/batch/worker/dispatchs/mapper/FileDispatchReceiptPollClaimIntegrationTest.java) · [Console 投影测试](../../batch-console-api/src/test/java/io/github/pinpols/batch/console/integration/ConsoleFixedProjectionMappingIntegrationTest.java) | 把固定 SQL 提为同作用域具名局部变量，保留参数、顺序、失败路径与独立预期。相关真实 PostgreSQL 测试通过。 |
| CONV-20261209-04 | **审批应用层对同一状态域混用枚举和字符串。** `DefaultConsoleApprovalApplicationService` 同一条审批链用 `ApprovalCommandStatus` 判断 PENDING，远端返回判断仍写 `EXECUTED`、`APPROVED`，批量结果另写 `APPROVED`、`REJECTED`。这些状态都已由同一个领域枚举和 Console 字典维护。[应用服务](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/application/ops/DefaultConsoleApprovalApplicationService.java) · [权威枚举](../../batch-common/src/main/java/io/github/pinpols/batch/common/enums/ApprovalCommandStatus.java) | 应用层统一引用权威枚举，保留远端返回的大小写兼容和批量响应原有状态码。 |
| GOV-20261209-01 | **Mapper 状态写入守卫的宣称覆盖与枚举范围有差距。** 原守卫按模块白名单与 `*Mapper.xml` 后缀实际选中 190/195 份 XML。遗漏 `batch-common` 下 3 个 Mapper 与 1 个片段，以及 Console 的 `PipelineProgressFragments.xml`。复用原守卫正则，以首赋值写在 MyBatis 动态 `<set>` 内的合成用例会漏报。初审对 195 份 XML 补扫未发现直接固定 SET 状态赋值，源码里也没有现用的 Mapper `<set>` 标签。[守卫源码](../../batch-test-support/src/test/java/io/github/pinpols/batch/common/arch/MapperStatusWriteConventionTest.java) | 以实际资源清单核对覆盖，明确 SQL 片段及 include 归属，增加动态 SET 首赋值正例、WHERE 固定业务谓词反例，验证全仓 Java 治理分片。 |

### 2026-12-09 整改与门禁复验

| 编号 | 已实施结果 |
|---|---|
| CONV-20261209-01 | 通过第三个连接查询 `pg_blocking_pids`，确认降额会话被持有准入锁的会话实际阻塞后再提交准入事务。保留双事务顺序和 SQLSTATE 40001 验证。 |
| CONV-20261209-02 | 宽 DAG 验证启动与预期首节点派发，墙钟耗时仅用于诊断。 |
| CONV-20261209-03 | 初审的 42 处加上新门禁识别的 4 处，共提取 15 个集成测试类的 46 处具名 SQL。AST 对照 849 个 JDBC 调用，解码后的 SQL 文本、绑定参数及顺序一致。 |
| CONV-20261209-04 | 审批判断和批量响应统一引用 `ApprovalCommandStatus`，保持远端状态大小写兼容和已有响应码。 |
| GOV-20261209-01 | Mapper 守卫改用 Git 生产资源清单覆盖 195 份 XML，展开 SQL 引用并归一化动态标签后区分 SET 赋值和 WHERE 谓词。回归用例验证动态 SET 和共享 UPSERT 中的固定赋值被拦截，参数化赋值及固定业务谓词通过。 |

原测试代码门禁只检查 `@DisplayName` 与方法命名。本地提交前、PR Gate 与 Full Gate 的同一入口新增 JDBC 多行 SQL 首参规则。合成样例先复现漏拦。新规则对原始源码识别 46 处，修复后全仓为零。扫描覆盖显式 JDBC 变量及可解析的仓内基类字段。锁等待、耗时断言和审批状态域依据各自的语义测试和评审判断。

- `python3 -m unittest scripts/ci/tests/test_check_test_conventions.py` 运行 33 例，32 例通过。一例既有基线条目测试因零缺口基线文件不存在而跳过。通过 PR Gate 同款执行入口运行 `check-test-conventions.py --check-baseline docs/governance/test-conventions-baseline.txt`，退出 0。
- `MAVEN_ARGS=-o BATCH_GOVERNANCE_INCREMENTAL=1 bash scripts/ci/run-java-governance-tests.sh` 通过。45 个治理类、11 个模块，101 例通过，执行完整性验证通过。
- `./mvnw -o -ntp -pl batch-test-support,batch-orchestrator,batch-worker/dispatch,batch-worker/process,batch-console-api -am -Dtest=<本批变更相关用例> -Dsurefire.failIfNoSpecifiedTests=false -fae test` 通过 129 例。用相同的 Maven 测试入口在 `batch-console-api` 定向复跑 `ConsoleJobDependencyTenantContextIntegrationTest`、`WebhookDeliveryLogTenantReferenceIntegrationTest` 和 `WorkflowJobReferenceAdmissionIntegrationTest#shouldPersistUnicodeBoundariesAndSkipExistingGraph`，追加两次运行分别通过 7 例和 1 例。去重后共 132 例通过，零失败、错误或跳过，覆盖真实 PostgreSQL 的双事务锁竞争、Mapper 写入与查询和租户边界。
- `actionlint .github/workflows/pr-gate.yml .github/workflows/full-ci-gate.yml`、`shellcheck -S warning scripts/local/pre-commit-checks.sh` 与 `python3 scripts/ci/check-script-governance.py` 通过。验证在本地执行，远端 PR Gate、Full CI 和预发布环境尚待验证。

### CI 清单的维护来源

| 配置 | 来源或保留依据 |
|---|---|
| Java 治理测试模块 | `check-java-governance-test-coverage.py --print-modules` 从 Git 的治理测试源码推导 Maven 模块。本地 pre-push、PR、Full 和 Staging 复用同一入口及报告校验。 |
| JDBC 测试基类和字段名 | 从 Git 枚举仓内 Java 源码，按 Java 继承关系发现公开给子类的 JDBC 字段。模块、基类或字段改名时，门禁跟随源码。 |
| Mapper 模块与文件名 | 生产资源清单随 Git 文件更新。独立样例验证嵌套新模块、任意 XML 文件名和受忽略备份。 |
| 常规测试和 E2E 分片 | Workflow 的业务分组、长耗时和故障恢复单独分片仍显式配置。模块与 E2E 覆盖守卫根据实际测试清单拦截漏项、失效项和重复分配。 |
| 必需检查名称、扫描策略和构建版本 | 显式固定，分别对应分支保护、执行边界和构建可复现性。 |

### 已复核的合法保留

- Dispatch 领取、改期和释放的 `WHERE SENT/PENDING` 定义同一个待确认队列。候选查询的固定谓词与 V398 部分索引对应。ACK 的目标状态仍由 Java 传入。保留强制通用计划专项测试和 Job/Workflow 各自的生命周期分类契约。[Mapper](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml) · [部分索引](../../db/migration/V398__dispatch_receipt_poll_due_index.sql)
- `PlatformFileRecordView.toPluginValues` 把有类型的数据库投影转换为既有插件协议形状。预期的 snake_case 键在该边界有真实消费者，统一 DTO 时应保留协议。[投影](../../batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/mapper/PlatformFileRecordView.java)
- 审批批量决策的逐项捕获保持后续审批推进。TaskOutcome 初始化遇到依赖装配失败后带原因抛出。两者属于有可解释边界的宽捕获例子。词法扫描命中 71 处，仍按各自职责裁定。[审批服务](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/application/ops/DefaultConsoleApprovalApplicationService.java) · [回报服务](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/task/DefaultTaskOutcomeService.java)
- `InstanceManagementApplicationService` 的 pause、resume 和 terminate 保留不同业务入口。委托同一个生命周期实现，调用方仍可见明确操作。AST 的单行委托候选不作为新增缺陷数量。[运行管理服务](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/task/InstanceManagementApplicationService.java)

## 工作包覆盖

“全量”在本表指对应机器规则实际可枚举的范围。业务判断、调用链、运行和发布行为按列出的样本复核。未覆盖范围保留为验收缺口。

| 包 | 本轮证据 | 尚未逐项核验 |
|---|---|---|
| 1 数据库与 Flyway | 398 个迁移文件纳入静态校验，V396–V398 对照冷热表和索引使用；9 张 biz 基表通过 strict RLS 检查 | 各库角色运行权限、生产迁移与锁时延 |
| 2 实体、Lombok、Builder | Java AST 和注入守卫；抽查 PendingReceiptPollRow、PlatformFileRecordView 与 XML 构造映射 | 各实体 Jackson 旧数据和无参构造逐一回读 |
| 3a Mapper、参数、SQL | 195 XML 解析和 1,405 个语句块盘点；Dispatch 状态谓词、回报 CAS、V398 与生命周期契约复核 | 除重点入口外的查询计划及兼容数据；GOV-20261209-01 |
| 3b Service 职责 | 顺查 TriggerOutboxRelay、根 launch 和首派发、TaskOutcome、Dispatch 回执与审批；区分有语义委托 | 161 个委托候选未逐条裁定 |
| 4 Controller/REST | OpenAPI 对齐 441 条 Console 路由，核对审批输出和动作枚举 | 各接口真实身份、错误与数据回读 |
| 5 事务资源 | 抽查根运行准备与首派发、回报 invocation、Dispatch 领取及确认事务 | 跨实例暂停、故障恢复、池总量与停机边界 |
| 6 注入与日志 | Java 注入、显式类型、配置代理、日志摘要门禁；Stateless mapper 与调度器依赖边界抽查 | 目标 Profile 装配及线上日志 |
| 7 测试 SQL、E2E | 共享配置、Java 测试覆盖及真实 JDBC fixture 抽查；见 CONV-20261209-03 | 各场景从入口到外部副作用的端到端取证 |
| 8 多行文本、构造 | 文本块守卫、全源目录 AST 参数扫描与回执 Param 对照 | 具体 nullable 组合及兼容构造逐类核查 |
| 9 Shell 及配置 | 224 个 Shell 文件的可移植性、语法和 ShellCheck；默认配置、环境文件与脚本治理 | 在各目标 Linux/macOS 拓扑执行全部命令 |
| 10 公共测试能力 | DisplayName、禁用说明、共享 profile、集成测试覆盖检查 | 每个 fixture 的并发隔离及失败清理 |
| 11 中文注释 | 应用/配置类 Javadoc、数据库注释治理；抽查索引与领取注释 | 所有 README、注释与线上语义漂移 |
| 12 受影响文档 | 文档索引、日期、代码链接；V396–V398 现况及验收台账交叉核查 | 所有历史计划中重复描述的语义 |
| 13 固定对象与 Map | 定型契约门禁；核对 PlatformFileRecordView、插件映射和 Console 运行投影 | 27 个 to 方法候选及其他 Map 路径逐条确认 |
| 14 运行时导入 | 查看 TenantConfigPackageExcelApplyService 的应用及缓存失效入口，配置治理通过 | 审批发布到多实例生效和在途快照验证 |
| 15 警告与抑制 | 抑制登记扫描记录 248 项，日志规范和 flaky 隔离检查通过 | 警告生产频率、慢依赖和恢复链 |
| 16 复合判断 | 回报 invocation、根请求身份、Dispatch CAS 与 SQL 运行身份抽查 | 各模块合法短路条件逐条复核 |
| 17 嵌套与构造 | 审读领取参数、回报校验与委托样本；文本块和参数门禁 | 深调用抑制及复杂构造逐条排序 |
| 18 stdout、异常、UUID | 日志治理通过，71 处宽捕获候选；对比轮询领取令牌与投递业务身份 | 每个宽捕获的实际错误路径与线上输出 |
| 19 可单独命名子判断 | 审读审批 payload 检查、回报 invocation 条件与状态保护 | 各类重试和迁移 guard 的语义抽取 |
| 20 显式引用对象 | 调度器、回报 CAS 与 Mapper Param 核对，保留值对象和操作身份 | 深层参数表达式中的求值顺序及副作用 |
| 21 测试健壮性 | AST 发现 80 个直接 Thread.sleep 调用。查阅宽 DAG 和 Workflow 降额两条时序，见 CONV-20261209-01、02 | 其他 sleep 的有界轮询、延迟注入及误报裁定 |
| 22 i18n 与环境 | 测试事实源、env 管理、SDK 环境一致性检查；抽查审批状态与稳定错误键 | 独立语言、目标时区和环境矩阵运行 |
| 23 配置、枚举和 Key | Key 门禁、149 个配置属性、56 个功能开关检查；审批状态发现见 CONV-20261209-04 | 生产热刷新及全部动态扩展字段 |
| 24 数据结构与设计 | 审读 Dispatch 候选 ID 批次、Outbox 事件键工厂、Run 管理入口及插件协议转换 | 全量集合可变性、索引、时序与策略归属 |

## 六项补充

| 项 | 核对与未验证边界 |
|---|---|
| 补 1 FQN 与符号 | JDK 21 AST 解析 4,874 个文件。Java 治理分片按 reactor 分别编译运行，AST 本身只用于语法和结构。 |
| 补 2 命名、时间、编码 | Java 测试名称、迁移 BOM/CRLF、Shell 兼容、SDK 运行支持矩阵通过。生产业务日、时区和 DST 需要专项样本。 |
| 补 3 状态与模块所有权 | Java 依赖守卫、模块写入边界、Trigger Outbox、Orchestrator 状态与 Worker 回执重点路径。实际配置的全链写入归属未演练。 |
| 补 4 API 与 SDK | Console 路由、API 字段、SDK env 与运行时矩阵。Java、Python、Go、Rust、TypeScript 的静态结果见实际验证。未运行五语言完整协议回归。 |
| 补 5 指标、日志和通知 | 可观测性契约检查，沿 Dispatch 成功计数和 Outbox 终态路径抽查。告警实际触发与送达未验证。 |
| 补 6 治理有效性 | 核对 Java 治理测试发现清单与 CI 入口，独立复核 Mapper 枚举与动态 SET 合成反例。见 GOV-20261209-01。 |

## 执行与统计口径

- Git 跟踪目录含 3,177 个 `src/main/java` 文件和 1,697 个 `src/test/java` 文件，共 4,874 个由 JDK 21 AST 解析成功，解析诊断为零。含示例、测试支撑和 Java SDK。AST 未发现 7 个及以上参数的普通方法或 5 个及以上参数的 Mapper 方法，构造器按规范排除。检出的 161 个单行带参数委托、27 个特定 Map 转换、80 个直接 Thread.sleep 调用属于候选。
- 使用现有 `check-java-control-flow.py` 的词法方法扫描全部 3,177 个生产源目录文件。提前终止后的冗余 else 为 0，业务路径宽捕获候选为 71。仅属该规则的覆盖范围。
- Git 跟踪文件中有 195 个主资源 Mapper XML、398 个 Flyway SQL、222 个后缀为 .sh 的脚本、362 个 Python 文件和 SDK 目录下 452 项资产。Shell 门禁另纳入 hook，共扫描 224 个。
- 完整复核对象为 25 个工作包与 6 项补充。机器扫描、人工定向抽查、编译和治理测试分别留证。剩余的生产运行、逐文件语义检查和完整协议验证仍开放。

### 实际检查清单

`BATCH_GOVERNANCE_INCREMENTAL=1 bash scripts/ci/run-java-governance-tests.sh` 成功，45 个治理测试类覆盖 11 个模块，99 例通过，0 失败、0 错误、0 跳过，执行完整性验证通过。Maven 依赖元数据访问出现 401 警告，实际构建和测试正常完成。

以下 44 项静态检查及格式、配置或类型验证最终通过。Java Javadoc 检查第一次误用 Python 解释 Shell 文件，已按仓库入口改用 Bash 并成功复核。SQL 配置边界检查在本基线没有差异文件命中，它不能单独充当对所有 Mapper 的扫描证据。

- Java、测试与边界。`python3 scripts/ci/check-java-readability.py`、`python3 scripts/ci/check-java-lombok-injection.py`、`python3 scripts/ci/check-java-logging-governance.py`、`python3 scripts/ci/check-java-contract-governance.py`、`python3 scripts/ci/check-java-text-block-style.py`、`python3 scripts/ci/check-java-suppression-registry.py`、`python3 scripts/ci/check-key-literals.py`、`python3 scripts/ci/check-dependency-boundaries.py`、`python3 scripts/ci/check-direct-client-boundaries.py`、`python3 scripts/ci/check-test-conventions.py --check-baseline docs/governance/test-conventions-baseline.txt`、`python3 scripts/ci/check-test-config-sources.py`、`bash scripts/ci/check-no-silent-disabled-tests.sh`。
- 数据库、Shell 与配置。`bash scripts/ci/check-db-comment-coverage.sh`、`bash scripts/ci/validate-flyway-schema.sh`、`python3 scripts/ci/check-biz-table-tenant-rls.py`、`python3 scripts/ci/check-mybatis-generated-key-columns.py`、`bash scripts/ci/check-sql-config-boundaries.sh`、`python3 scripts/ci/check-script-governance.py`、`python3 scripts/ci/check-shell-portability.py`、`python3 scripts/ci/check-config-governance.py`、`python3 scripts/ci/check-env-variable-governance.py`、`python3 scripts/ci/check-helm-env-sync.py`、`python3 scripts/ci/check-config-defaults-sync.py --check`。
- API、SDK、文档与专项补查。`python3 scripts/ci/check-console-openapi-paths.py`、`python3 scripts/ci/check-api-field-naming.py`、`python3 scripts/ci/check-observability-contract.py`、`python3 scripts/ci/check-sdk-config-env-parity.py`、`python3 scripts/ci/check-sdk-runtime-alignment.py`、`python3 scripts/ci/check-java-governance-test-coverage.py`、`python3 scripts/ci/check-docs-structure.py`、`python3 scripts/ci/check-code-doc-references.py`、`bash scripts/ci/check-shell-scripts.sh`、`gofmt -l sdk/go`、`cargo fmt --all --check --manifest-path sdk/rust/Cargo.toml`、`bash scripts/ci/check-required-java-docs.sh`、`python3 scripts/ci/check-env-file-shell-safety.py`、`python3 scripts/ci/check-feature-switch-registry.py`、`python3 scripts/ci/check-integration-test-coverage.py`、`python3 scripts/ci/check-doc-timestamp-policy.py`、`python3 scripts/ci/check-schema-governance-assets.py`、`python3 scripts/ci/check-flaky-test-governance.py`、`python3.12 + ast.parse（142 个 SDK Python 文件）`、`npm run format:check --prefix sdk/typescript`、`sdk/typescript/node_modules/.bin/tsc -p sdk/typescript/tsconfig.json --noEmit`。
