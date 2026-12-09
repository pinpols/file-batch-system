# 本地钩子与 CI 按需触发代码复核

复核基线为 `codex/backend-convention-gates-20261209@81bffa71d` 上 2026-12-09 的未提交实现，涉及两个 Git 钩子入口、PR workflow 和新增回归测试。范围是这次实现差异。目标与验收条件见 [按需触发阶段方案](../plans/ci-on-demand-gates-plan-2026-12-09.md)。本轮复核结论为待整改。

## 发现

| 级别 | 发现及证据 | 关闭条件 |
|---|---|---|
| P1 | **推送静态门禁仍可能检查错提交。** `pre-push-sdk-checks.sh` 使用待推 SHA 计算文件列表和 Maven 工作树，前面的控制流、EmptyChecks、基础设施边界、Readiness 等扫描器仍从当前 HEAD 或工作树读入。临时仓库对同一个待推提交执行真实控制流门禁，在当前工作树退出 0，切到实际待推 SHA 则因新增的冗余 else 退出 1。[调用点](../../scripts/local/pre-push-sdk-checks.sh#L179) · [控制流读入](../../scripts/ci/check-java-control-flow.py#L229) | 对真实待推提交统一执行静态检查、路径存在性判断和构建，验收推送未检出的分支、当前工作树有未提交改动、多 ref 两端结果独立。 |
| P1 | **提交时 Mapper 守卫没有校验同一份暂存内容。** `pre-commit` 仅按当前目录的 `*Mapper.xml` 触发，Mapper Java 守卫实际扫描整个 `src/main/resources/mapper/` 下的 XML 并读工作树。临时索引复现暂存的 SQL 写死状态，工作树中的同一 Mapper 已改成合法参数，钩子依然进入 Maven 命令。另确认只暂存既有共享片段的改动没有启动该守卫，Mapper-only 推送也没有 Java 治理触发。[提交路由](../../scripts/local/pre-commit-checks.sh#L90) · [Maven 入口](../../scripts/local/pre-commit-checks.sh#L281) · [资源读取](../../batch-test-support/src/test/java/io/github/pinpols/batch/common/arch/MapperStatusWriteConventionTest.java#L50) · [推送路由](../../scripts/local/pre-push-sdk-checks.sh#L145) | 提交守卫读取索引内容，或者在无法校验正确快照时阻断。完整生产 Mapper XML 资源路径，包括共享片段、删除和改名，应触发对应检查。合法 WHERE 谓词继续放行。 |
| P1 | **原钩子回归在 PR 和 Full CI 的自测清单中仍会失败。** 旧夹具使用 `abc` 和全零远端 SHA，没有提交或 `origin/main`。新钩子合理地要求首次推送的共同祖先，夹具退出 2，原测试仍要求退出 0。38 例中复现 1 例失败。新增 `test_git_hooks.py` 尚未列入 PR/Full 的测试清单。[旧测试](../../scripts/ci/tests/test_pre_push_environment.py#L43) · [PR 自测清单](../../.github/workflows/pr-gate.yml#L298) · [Full 自测清单](../../.github/workflows/full-ci-gate.yml#L193) | 用真实提交和基线更新旧测试，保留 Git 环境隔离和主干保护断言。新测试进入 PR/Full，用真实后级检查或明确的契约断言覆盖非当前分支，上述门禁均通过。 |
| P2 | **Spotless 仍会修改同模块的非本次提交文件。** 减少了 reactor 模块，但没有限制目标文件。用仓库同版插件和 POM 配置在一次性 Maven 模块复现，只暂存一个 Java 文件，另一个未暂存文件也被改写。[Spotless 入口](../../scripts/local/pre-commit-checks.sh#L201) | 格式化只处理暂存文件或在隔离快照中处理，验收同模块非暂存文件字节保持原样。 |
| P2 | **治理构建入口自身变更在 PR 被归类为无需执行。** 直接执行 workflow 的范围判断，`run-java-governance-tests.sh`、`check-java-governance-test-coverage.py` 和共享 `setup-build-env/action.yml` 单独变更均输出 `required=false`。前两者是治理执行与报告完整性的直接输入，旧的 CI 范围触发会执行该工作。现在聚合仍会把这种跳过视为合法。[判定条件](../../.github/workflows/pr-gate.yml#L93) · [聚合](../../.github/workflows/pr-gate.yml#L1417) | 把治理执行器、报告检查器和相关共享构建输入纳入统一的触发规则。分别验证普通脚本跳过、这些直接输入运行、预期运行却 skipped 时聚合失败。 |
| P2 | **脚本自测选测漏掉已有的直接消费者。** 变更对应测试文件或同名 Python 脚本可选中自测，Shell 源文件不在匹配分支，`check-config-governance.py` 也不会根据真实引用选到 `test_config_governance.py`。此前本地全量脚本自测覆盖这两类。例如 `run-maven-with-resolution-retry.sh` 的已存在自测不会随该脚本变更被选中。[本地选择器](../../scripts/local/pre-commit-checks.sh#L353) · [Shell 用例](../../scripts/ci/tests/test_run_maven_with_resolution_retry.py#L10) · [配置用例](../../scripts/ci/tests/test_config_governance.py#L14) | 对当前维护的配对关系覆盖 Shell、非同名 Python 测试及间接共享 helper。输入无法可靠匹配时保守回退，并用实际选中测试的结果验证。 |

## 已验证

- 新增 `test_git_hooks.py` 和既有变更域分类共 37 例通过，旧钩子环境测试 1 例失败。实际命令为 `python3 -m unittest scripts/ci/tests/test_git_hooks.py scripts/ci/tests/test_pre_push_environment.py scripts/ci/tests/test_detect_change_scope.py`。
- 钩子原 Mapper Maven 命令在本机缓存环境执行 5 例并通过。该结果验证了测试命令可以运行，不是暂存索引端到端覆盖。重复传入 Maven `-pl` 经 `validate` 实测会选中两个模块。
- 三个 Shell 入口的 `bash -n` 和 `shellcheck -S warning`、`actionlint .github/workflows/pr-gate.yml`、`git diff --check` 通过。没有运行远端 PR/Full/Staging 作业。

## 整改回应（2026-12-09）

| 发现 | 处理 | 验证 |
|---|---|---|
| P1 推送检查错提交 | 静态检查在待推 SHA 的隔离 worktree 中执行；配置注解检测改为 `git show HEAD_COMMIT:path`；快照在检查后移除，Maven 构建继续用独立工作树 | 临时仓库：同一改动在“待推干净提交 + 当前工作树含违规”时通过，在“待推提交含违规”时被控制流门禁拦截；`--skip-build` 静态检查 0/1 结果符合预期 |
| P1 Mapper 暂存快照 | 提交守卫用 `git write-tree` + `commit-tree` 建索引快照 worktree 后运行 Mapper 测试；触发范围扩到全部 `src/main/resources/mapper/**.xml`（含 `CommonFragments.xml`、删除/改名）；Mapper-only 推送纳入 Java 治理 | 暂存写死状态、工作树合法时守卫失败；`CommonFragments.xml` 变更 dry-run 输出 `mapper=1`；合法 Mapper 变更通过 |
| P1 旧钩子测试回归 | `test_pre_push_environment.py` 改为真实提交、真实 `origin/main` 基线与待推 SHA；`test_git_hooks.py` 加入 PR/Full 自测清单 | 两文件 8 例通过；`grep test_git_hooks` 已出现在两个 workflow |
| P2 Spotless 改写未暂存文件 | 格式化前后备份并恢复所有未暂存/未跟踪 Java 文件；仅重新暂存目标文件 | 同模块暂存 A、未暂存 B，运行后 B 的 SHA-256 不变，`unstaged` 仅剩测试替身脚本 |
| P2 治理入口未触发 | 新增 `governance` scope（治理执行器、清单检查器、`setup-build-env` 共享 Action），PR scope 输出与 `governance-required` 判定纳入；聚合漏跑校验保留 | 分类器 32 例通过，三个路径均输出 `governance=true`；`actionlint` 通过 |
| P2 脚本选测漏检 | 选测覆盖 `.sh`、`.githooks/*`、`check-` 前缀剥离、测试引用 grep 与共享 helper 消费者；无配对时回退脚本/CI 门禁清单（31 个）而非全量业务测试 | `check-config-governance.py` 与 `run-maven-with-resolution-retry.sh` 各选中 1 个自测；实际变更集提交钩子 50s 通过，选中 3 个自测 |

本轮验证命令与结果：钩子/分类器 40 例通过；`bash -n`、`shellcheck -S warning`、`actionlint`（PR/Full）、`git diff --check` 通过；真实变更集 pre-commit 通过；E2E 回执用例修复后本地通过；未运行远端 PR/Full/Staging。
