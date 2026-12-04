# API / Redis / 治理脚本收口与门禁（2026-12-04）

## 目标

在审计基线 `main` `2e201aeac` 上收口三类存量漂移，并增加可执行门禁：

1. Console API 的 10 个 snake_case schema（8 个 Java Response 类，120 个属性）统一为 camelCase，并同步 OpenAPI、配对前端生成类型与调用方。
2. 生产 Java 代码中 8 处 `"batch:..."` Redis key/channel 字面量收回 `BatchRedisKeys`，不改变实际 key 值。
3. 删除已清空的 5 份治理基线并转为硬门禁；增加脚本/基线登记门禁，避免继续按单点叠加。

## 范围与边界

- 仅处理审计确认的 10 个 Console schema 与 8 处 Redis 字面量；不扩大为全仓命名重构。
- API 变更属于对外 wire 变更：确认仅配对前端 `batch-console` 消费后同步修改；若发现外部调用方固定依赖，改为冻结白名单并在报告中说明。
- Redis key 的实际字符串保持不变，只改变定义位置，避免运行态数据失效。
- 不删除仍有存量的基线；不合并功能不同的门禁脚本。治理脚本瘦身以“删除已清空基线 + 登记门禁”为第一批，合并仅在确认重复扫描时执行。
- 不执行提交、推送、合并或部署；本轮只改工作区并运行本地验证。

## 实施顺序

1. **API camelCase**：修改 8 个 Response 类 → 转换 10 个 OpenAPI schema → 重生成前端类型 → 修改前端调用方与后端测试断言。
2. **API 门禁**：新增 `check-api-field-naming.py`（OpenAPI + `@JsonProperty` 双检查），覆盖正反例并登记到 PR Gate。
3. **Redis key 收敛**：在 `BatchRedisKeys` 增加常量/工厂方法 → 替换 8 处字面量 → 新增 `check-redis-key-literals.py` 门禁。
4. **治理基线**：确认 5 份空基线对应检查已清零 → 删除基线文件并让检查在缺失基线时硬失败 → 新增 `check-governance-registry.py`，要求新增脚本/基线登记 owner、group、mode。
5. **验证**：后端定向测试、OpenAPI 检查、前端 typecheck/lint/相关测试、新增门禁正反例；更新 `docs/verifications/` 或本计划状态、`todo-master` 与索引。

## 验收标准

- `console-api.openapi.yaml` 的 647 个 schema 中 snake_case 属性数为 0；`orchestrator-internal.openapi.yaml` 保持 0；两个模块生产代码中 `@JsonProperty` snake_case 为 0。
- 前端 `api.generated.ts` 重新生成且 drift 检查通过；所有引用这些字段的页面/store 通过 typecheck、lint、相关测试。
- 生产 Java 中 `"batch:..."` 字面量只出现在 `BatchRedisKeys`（测试/明确配置默认除外）；相关模块编译与定向测试通过。
- 5 份空基线删除后，对应检查在无基线时仍能拦截新增违规；新门禁在正例通过、反例失败，并已在 PR Gate 与门禁文档登记。
- 计划、验证记录、`todo-master` 和文档索引同步更新；未执行的目标环境/CI 项单独标注。

## 实施状态（2026-12-04）

### API

- 8 个 Response 类（Console 7 个 + Orchestrator `LineageEvidenceResponse`）移除 snake_case `@JsonProperty`；10 个 Console schema、120 个属性改为 camelCase；OpenAPI 与前端 `api.generated.ts` 同步。
- 前端 `src/api/notifications.ts` 删除 snake_case 归一化；`governance.ts` 的批量窗口、血缘视图、文件详情和相关测试改用 camelCase。
- 验证：前端 `npm run typecheck`、`npm run gen:api:check`、4 个相关单测文件 18/18 通过；后端 17 个定向测试通过；`check-api-field-naming.py` 正反例 3/3 通过。
- `check-openapi-breaking.sh` 对 `batch-windows` 的 6 条必填字段重命名按 base/new blob 精确审批，其他 breaking 继续阻断。

### Key

- 8 处 `"batch:..."` Redis key/channel 收回 `BatchRedisKeys`，实际 wire 值不变。
- `X-Idempotency-Key` 仅 CORS 兼容项已移除；`Idempotency-Key`/`X-Request-Id` 改用 `CommonConstants`；Webhook 外部 `X-Batch-Tenant-Id` 保留 wire 名并改用常量。
- `AuditAspect` 的 `"tenant"`/`"traceId"`/`"requestId"` 改为 `BatchMdc` + `StructuredLogField`（`tenant` 旧键与规范 `tenantId` 不一致，已对齐）。
- snake_case Map 键保留在 4 个数据库行/配置包投影类及 4 个外部协议/证据类，作为登记边界；`check-key-literals.py` 阻止继续扩散。

### 基线与门禁

- 删除 5 份已清零基线：`java-contract-governance-baseline.json`、`direct-config-key-access-baseline.txt`、`test-conventions-baseline.txt`、`baseline-expansion-approvals.json`、`scripts/ci/baselines/sql-inline-baseline.tsv`。
- 对应检查在缺少基线时按 0 增量硬门禁执行；`check-governance-baseline-expansion.py` 新增空基线卫生检查，空基线必须删除。
- 新增 `check-api-field-naming.py`、`check-key-literals.py` 及各自正反例，已登记 PR/Full/Staging Gate、`scripts/ci/README.md`、`docs/runbook/ci.md` 与脚本治理索引。

### 本轮验证

```bash
python3 scripts/ci/check-api-field-naming.py
python3 scripts/ci/check-key-literals.py
python3 scripts/ci/check-java-contract-governance.py --mode baseline
python3 scripts/ci/check-test-conventions.py --check-baseline docs/governance/test-conventions-baseline.txt
python3 scripts/ci/check-sql-config-boundaries.py
python3 scripts/ci/check-governance-baseline-expansion.py
bash scripts/ci/check-openapi-breaking.sh
python3 scripts/ci/check-console-openapi-paths.py
python3 scripts/ci/check-script-governance.py
python3 -m unittest scripts/ci/tests/test_check_api_field_naming.py scripts/ci/tests/test_check_key_literals.py
```

结果全部退出 0；后端 `compile` 与 17 个定向测试、前端 typecheck/gen:api:check/18 个单测通过。

### 剩余边界

- 外部 Webhook 的 `X-Batch-Tenant-Id` 是外部接收方契约，本轮只收敛定义，不改变 wire 名。
- 4 个数据库行/配置包投影类和 4 个外部协议/证据类的 snake_case Map 键作为登记边界保留；若未来要改 wire，需要单独迁移与兼容方案。
- 未执行提交、推送、合并、完整 CI、staging 或目标环境验收；前端全量 E2E 与真实浏览器验收仍需在后续流程执行。

## 基线盘点（13 份）

| 文件 | 处置 | 依据 |
|---|---|---|
| `docs/governance/direct-config-key-access-baseline.txt` | 删除 | 仅生成说明注释，0 条存量；检查已按缺失即硬门禁 |
| `docs/governance/test-conventions-baseline.txt` | 删除 | 仅生成说明注释，0 条存量；检查已按缺失即硬门禁 |
| `docs/governance/java-contract-governance-baseline.json` | 删除 | `counts={}`；JCON 按缺失即 0 增量 |
| `docs/governance/baseline-expansion-approvals.json` | 删除 | `approvals=[]`；审批检查缺文件时按无审批 |
| `scripts/ci/baselines/sql-inline-baseline.tsv` | 删除 | 仅表头，预算 0；SQL 边界检查缺文件时按空基线 |
| `scripts/ci/baselines/java-suppression-baseline.tsv` | 保留 | 202 条已审查抑制，非近零；删除会丢失存量审计 |
| `scripts/ci/baselines/destructive-ops-baseline.json` | 保留 | 约 180 个路径/类别预算，非近零；删除会放大破坏性命令审查面 |
| `docs/governance/java-contract-governance.json` | 保留 | 31 个枚举消费范围 + 8 条精确例外，是契约而非计数基线 |
| `docs/governance/soft-gates.json` | 保留 | 4 个软门禁责任人/期限，仍有治理意义 |
| `docs/governance/application-governance-contract.yaml` | 保留 | 应用治理机器契约，非存量计数 |
| `docs/governance/document-naming-and-archive-policy.md` | 保留 | 文档规范兼容入口 |
| `docs/governance/README.md` | 保留 | 机器契约索引 |
| `scripts/ci/baselines/README.md` | 保留 | 基线目录索引 |

删除后 `check-governance-baseline-expansion.py` 增加空基线卫生检查：任何已登记基线为空/仅注释即失败，必须删除而不是保留空文件。

## 静态检查合并与准入

- 当前 `scripts/ci/check-*.py` 共 66 个。按脚本内容相似度与扫描域分析，只有 `check-shell-bash32-compat.py` 与 `check-shell-linux-portability.py` 相似度达到 0.49，且共享同一 Shell 文件枚举、注释判定和 Git 钩子覆盖。
- 已合并为 `check-shell-portability.py`：Bash 3.2 规则、Linux/BSD 规则、工具回退和 Git 钩子覆盖全部保留；PR/Full Gate 与 pre-commit 各合并为一次调用，单次扫描 224 个 Shell 文件；原两个脚本及其重复测试删除，新增 7 项合并回归。
- 其余检查的规则域不同（OpenAPI 路径、字段命名、JCON、SQL、配置、文档、SDK 等），未发现可安全合并的高相似对；盲目合并会削弱门禁的独立诊断和失败定位。
- 新增准入策略：`check-script-governance.py` 对相对目标分支新增的 `check-*.py` 强制要求 `# 扫描域：...` 及 `# 独立规则：...` 或 `# 合并组：...`；一次性问题优先扩展现有检查。脚本治理自测 20/20 通过。

## 审计修复（2026-12-04）

- **Bash 3.2 门禁补漏**：`check-shell-portability.py` 新增 `[[ -v var ]]` 规则；`scripts/docker/up-apps.sh` 改用 `[[ -n "${BATCH_S3_ENDPOINT+x}" ]]`，保持“已设置（含空值）”语义；回归测试新增 `variable-test` 正反例。
- **守卫矩阵**：`docs/standards/convention-drift-guard-index.md` 的 API 契约、配置与环境、文档/脚本行分别登记 `check-api-field-naming.py`、`check-key-literals.py`、`check-shell-portability.py`，满足 `ci-governance` 的登记要求。
- **分组文档**：Shell 可移植性实际分组为 PR=`policy`、Full=`full-static`、pre-commit=`quality`；`scripts/ci/README.md` 已按实际 job 分组修正。
- **CI 文档**：`docs/runbook/ci.md` 将两个 Shell 守卫描述更新为合并后的 `check-shell-portability.py`（Bash 3.2 + Linux 一次扫描）。
- **基线扩张门禁**：`check-governance-baseline-expansion.py` 的用途/输出更新为“基线扩张审批 + 空基线卫生”；README 与 CI 文档同步，避免描述与 `BASELINE_FILES=()` 后的实际行为漂移。
- **本地 pre-push 统一输出**：`pre-push-sdk-checks.sh` 引入 `gate-result.sh`，环境变量治理、运行时配置、测试配置来源、Changelog、Shell 检查改用 `gate_run`，保留原有失败汇总。
- **Skill 审计**：28 个项目 Skill 的 frontmatter、中文元数据、references、Markdown 链接、AGENTS/指南登记和旧基线/旧脚本引用均通过；无 Skill 本体修改。

## 增量 / 全量扫描边界

| 门禁 | PR | Full / Staging | pre-commit |
|---|---|---|---|
| `check-api-field-naming.py` | 全量（java/api/ci 触发） | Full/Staging 全量 | 不运行 |
| `check-key-literals.py` | 全量（java/config/ci 触发） | Full/Staging 全量 | 不运行 |
| `check-shell-portability.py` | 全量（scripts/database/ci 触发） | Full 全量；Staging 不运行 | 增量：暂存 `.sh` 与 `.githooks/*` |

- 全量用于跨文件/契约一致性；不以 diff 缩小规则范围。
- Shell 的显式文件模式原先只接受 `.sh`，会漏掉 pre-commit 传入的 `.githooks/pre-commit|pre-push`；已修正并在合并测试中覆盖。
- 既有 `--base`/`--staged` 门禁继续按 `docs/runbook/ci.md` 的“适合增量的检查”边界执行；新增增量入口必须同步脚本帮助、本表、`scripts/ci/README.md` 和工作流。

## 基线收紧与软门禁（2026-12-04 实施）

### 已收紧

- `java-suppression-baseline.tsv`：256 → **248** 条，删除 8 条已消失的抑制项；当前扫描与基线一致。
- `destructive-ops-baseline.json`：278 类 / 771 次 → **269 类 / 748 次**，删除 9 个已消失类别。
- 两份基线的守护检查均通过；未新增任何预算。

### 软门禁

- `ORCHESTRATOR_INTERNAL_OPENAPI_DRIFT`：实测 spec→controller 路径差异为 0，已移除 `continue-on-error`、改为路径漂移 `sys.exit(1)`，并从 `soft-gates.json` 移除；仍不是 required check，字段级 schema diff 仍是后续增强。
- 保留 3 项：`SDK_SUPPLY_CHAIN_REPORT`（2026-12-15）、`SPOTBUGS_NPE_REPORT`（2026-12-31）、`STRICT_VERIFY_LIVE`（2026-12-31）。分别需要发布生成稳定性、SpotBugs NPE 清零和外部在线环境证据，当前未到期，不用无证据的升级替代验证。

### JCON 例外复核

8 条例外均为动态 Map 契约：治理参数、测试数据清理（表名→数量）、元数据字典、插件生效参数；保留。若改为固定 DTO 会改变 wire 或引入虚假字段，需单独契约变更。

### 剩余债务

`java-suppression` 仍有 248 条有效抑制，其中 `unchecked` 83、`PMD.ExcessiveParameterList` 29、`java:S2583` 28、`java:S2259` 26、`java:S112` 19、`java:S2077` 14。它们不是失效基线，不能通过改基线清零；下一阶段需按规则分批改代码并重跑对应静态检查，框架/工具类抑制（Spring autowiring、`ConfigurationProperties`、`SpringBootApplicationYaml`）逐条判断后再决定是否移除。

## 交付状态（2026-12-04）

- 后端 PR：[#1537](https://github.com/pinpols/file-batch-system/pull/1537)
- 配对前端 PR：[#437](https://github.com/pinpols/batch-console/pull/437)
- 合并顺序：先后端 #1537，再前端 #437；后端字段为 breaking，前端未保留 snake_case 兼容读取。
- 前端 #437 全部 required checks 通过（`mergeStateStatus=CLEAN`）。
- 后端 #1537 首轮 CI 失败均为测试仍断言旧 snake_case；修复提交 `f2aebb2f9` 已推送。
- 第二轮 CI 仅剩 `unit-it-b1` 差异覆盖率缺口（`BatchRedisKeys.java` 新增访问器 0/7）；补测提交 `e8faefc91` 已推送，等待 required checks。
- 本地定向验证：`BatchRedisKeysTest` 2/2；`LineageEvidenceResponseContractTest`、`AuditAspectTenantFallbackTest`、`JobMapResponseJacksonTest`、`NotificationMapResponseJacksonTest`、`ConsoleBatchWindowControllerBehaviorTest`、`ConsoleNotificationControllerTest`、`ConsoleAlertRoutingControllerBehaviorTest`、`WorkflowMapResponseJacksonTest` 通过；基线展开测试 6/6 通过。
- CI/合并状态以 PR 页面实时 required checks 为准；本轮创建 PR 后不自动合并。
