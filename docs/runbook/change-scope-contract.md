# CI 变更范围契约

## 目的

仓库中的按需 CI 统一使用 `.github/actions/detect-change-scope`，底层统一使用
`scripts/ci/detect-change-scope.py`。范围探测只回答
“本次变更涉及哪些资产”，各 workflow 再依据自身风险选择扫描；路径规则不应散落在
多个 YAML 文件中。

## 输出域

| 域 | 典型内容 | 典型消费者 |
|---|---|---|
| `java` | Java 主码、POM、Maven wrapper | 编译、PMD、Spotless、Java 单测 |
| `sql` / `database` | Flyway、业务 SQL、Mapper XML | SQL 边界、迁移、RLS、数据库注释 |
| `scripts` | Shell、Python、压测和本地脚本 | ShellCheck、可移植性、脚本治理 |
| `docs` | Markdown、RST、文档目录 | 文档结构、日期策略、链接检查 |
| `config` | env、应用配置、Compose、部署配置 | 配置同步、环境变量和部署守护 |
| `api` | OpenAPI、Controller、codegen | API 路由和破坏性变更检查 |
| `sdk` | 五语言 SDK、共享契约和 fixture | SDK contract/parity/live transport |
| `ci` | workflow、composite action、CI 脚本、PR Worker Maven settings | actionlint、zizmor、CI 自检 |
| `workflow-only` | 全部改动都落在 `.github/workflows/**` | 收窄 Java 编译、静态分析和 CodeQL；不覆盖语法、策略与安全扫描 |
| `tests` | 测试源码、E2E 模块 | 受影响测试和测试覆盖守护 |
| `docker` / `helm` | Dockerfile、镜像编排、Helm | 镜像、容器和生产 overlay 检查 |
| `maven` | POM、`.mvn`、Maven wrapper | 依赖图、版本和构建路由 |
| `unknown` | 未登记的文件类型或路径 | 按代码变更安全回退，并补分类规则 |
| `unit-required` | 四个单元分片输出的兼容汇总 | 兼容旧消费者，不用于精确路由 |
| `unit-a-required` | Orchestrator、Java SDK 及其共享依赖 | PR gate 的 A 分片 |
| `unit-b1-required` | Trigger、Process、Dispatch 及其共享依赖 | PR gate 的 B1 分片 |
| `unit-b2-workers-required` | Import、Export、Atomic 及其共享依赖、PR Worker Maven settings | PR gate 的 Worker B2 分片 |
| `unit-b2-console-required` | Console API 及其共享依赖 | PR gate 的 Console B2 分片 |

域可以重叠。`database` 是历史 workflow 的兼容输出，不要删除；新消费者优先使用
更具体的 `sql`、`maven`、`helm` 等域。

## 事件语义

- `pull_request`：直接比较 `base` 与 `head` 两个提交树，不依赖 merge-base；探测失败直接失败，不静默跳过。
- `merge_group`、`push`、`schedule`、`workflow_dispatch`：没有可靠 PR diff，输出全域
  `true`，保证发布、合并队列和手工验证不会漏扫。
- `unknown=true` 或非文档域命中：`docs-only=false`。
- 四个单元分片信号按模块边界保守路由；`unit-required=true` 表示至少一个分片必须执行。
- 分片对账脚本、关键类清单或环境豁免清单发生变更时，触发全部四个分片及其报告对账。
- 分支比较和暂存区检查均将重命名视为旧路径删除和新路径新增，两侧路径共同参与路由。
- 公共模块、测试支持、数据库迁移、任意 POM、Maven Wrapper、未登记的 `batch-*` 源码模块和
  `unknown=true` 必须运行全部单元分片。CI、脚本、文档和部署配置可以只走对应专项门禁。
- `batch-e2e-tests` 变更由静态 job 的全 reactor `test-compile` 保证编译，并由 main push / 每周
  Full CI 六片 E2E 执行，不重复启动 PR 单元分片。
- `unit-it-b2` 是 Ruleset 使用的稳定聚合 context；Worker B2 与 Console B2 任一执行失败时，
  聚合 context 必须失败。不要把聚合 job 的成功误解为未执行子分片。
- `docs-only=true` 只表示所有文件都是已识别的文档文件，不表示安全扫描可以跳过。
- `workflow-only=true` 只在全部改动都是 `.github/workflows/**` 下的文件时成立，用于跳过
  Java 编译/PMD/Spotless 与 CodeQL 分析：workflow 定义不参与 Java 编译、字节码或依赖解析。
  混合改动（含 `.github/actions/**`、`scripts/ci`、Java 源码、构建输入、安全配置或 `unknown`）
  一律回退到重检查；workflow 语法、策略、供应链和 secret scan 始终执行。

## 新增路径的流程

1. 先判断它属于已有域还是应新增域。
2. 修改探测器及 `scripts/ci/tests/test_detect_change_scope.py`。
3. 更新本文件的域表和消费 workflow。
4. 运行 `python3 -m unittest scripts/ci/tests/test_detect_change_scope.py` 与
   `actionlint .github/workflows/*.yml`。

探测器本身不决定 required check，但 `pr-gate-scope`、`sdk-contract-scope` 和
`sdk-contract-required` 必须与 GitHub ruleset 中的 required contexts 同步。`full-ci-gate` 仍保持
全量，不能因为新增范围域而降级为增量；每周无条件运行一次，用于发现 `paths-ignore`
和分类规则漂移。
