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

## 再次复核（2026-12-09）

复核对象为 `40eca8b7e`。GitHub 确认 PR #1547 已 squash 合并到 `87ab6b383`。合并版 Full CI 首轮成功，31 个 job 成功，2 个条件跳过。该结果不包含本地 Git 钩子的所有工作树和格式化场景。[后端 PR](https://github.com/pinpols/file-batch-system/pull/1547) · [主干 Full CI](https://github.com/pinpols/file-batch-system/actions/runs/48222440390)

| 级别 | 发现 | 证据与关闭条件 |
|---|---|---|
| P1 | **linked worktree 无法创建钩子快照。** | 两个入口都在固定的 `$ROOT/.git/...` 下面创建快照。linked worktree 的 `.git` 是文件，同一纯文档提交在普通工作树 pre-push 退出 0，在 linked worktree 退出 1。Mapper 提交使用同样的路径形状。固定目录也会让重叠运行尝试移除对方的快照。改用每次调用独占的临时路径，仅移除本次创建的已登记工作树。增加 linked worktree、并发及失败清理回归。[推送入口](../../scripts/local/pre-push-sdk-checks.sh#L174) · [提交入口](../../scripts/local/pre-commit-checks.sh#L306) |
| P1 | **格式化可能丢失非暂存 Java 修改。** | 恢复函数在格式化后重新枚举差异。若格式化恰好把文件变回索引版本，该文件从差异清单消失，备份没有回写就被删除。用原备份与恢复代码在临时仓库复验，未暂存差异消失。按暂存文件限制格式化范围，或在隔离快照中格式化后只回写本次允许更新的路径。[备份与恢复](../../scripts/local/pre-commit-checks.sh#L210) |
| P2 | **配置注解的触发仍受当前工作树影响。** | 在切入待推快照前先用当前目录的 `-f` 决定是否执行 `git show`。待推分支新增 `@ConfigurationProperties` Java 文件、当前分支没该文件且无登记表/POM 变更时，配置治理可能漏跑。按待推树判断存在性，并比较基线侧处理删除及注解移除。[配置路由](../../scripts/local/pre-push-sdk-checks.sh#L134) |

原六项中，普通工作树的推送静态检查已在实际待推 SHA 拦截真实控制流违规，Mapper 已按索引建快照并纳入共享 XML 路由。快照和格式化仍受上表问题影响。旧 Git 钩子测试及两个 workflow 的新增测试接线已修复。治理执行器、报告检查器和共享构建 Action 路由的分类回归通过。脚本选测已补充 Shell、非同名 Python 匹配和回退。

## 本地收尾复验（2026-12-09）

| 级别 | 结果与证据 |
|---|---|
| P1 linked worktree 快照 | 已复验。实际钩子读取 linked worktree 的独立索引，成功或拒绝后不留 Mapper 快照。两个并行推送检查各用自己的快照。复验同时定位 Java diff 的 EXIT trap 会覆盖快照清理，现将 diff 文件置于当次快照内，两个快照均清理。真实 `MapperStatusWriteConventionTest` 通过 5 个用例。 |
| P1 Spotless 未暂存数据丢失 | 已复验。只向 Spotless 传本次暂存 Java 的路径正则并重新暂存选中的文件。使用仓库 Spotless 2.44.5 和 Palantir Java Format 2.92.0 运行最小模块，含空格和逗号的选中文件被格式化，旁支未暂存文件逐字节一致。 |
| P2 配置注解触发 | 已复验。当前 linked worktree 没有该源码，两个待推差异分别加入和删除带 `@ConfigurationProperties` 的文件，均触发配置治理。 |

相关回归由 [Git 钩子测试](../../scripts/ci/tests/test_git_hooks.py) 覆盖。镜像和 Maven 重试试点的实测及远端验收条件记录在 [按需触发方案](../plans/ci-on-demand-gates-plan-2026-12-09.md#实施与复验2026-12-09)。

`python3 -m unittest scripts/ci/tests/test_git_hooks.py scripts/ci/tests/test_pre_push_environment.py scripts/ci/tests/test_detect_change_scope.py scripts/ci/tests/test_run_maven_with_resolution_retry.py` 通过 50 例。三个钩子 Shell 入口的 `bash -n` 和 `shellcheck -S warning`、PR 与 Full workflow 的 `actionlint` 和分支差异空白检查通过。本次通过独立临时仓库运行反例，并读取了 GitHub 现有作业结果。

## 工程流程 Harness 复核（2026-12-09）

基线为本地 `origin/main` 的 `87ab6b383`。当前 `40eca8b7e` 与此提交的文件树一致。本轮覆盖当前工作区差异，包括六个未跟踪的新入口及其工作流接线。

| 级别 | 问题 | 证据与关闭条件 |
|---|---|---|
| P1 | PR 收尾将已复用或继续提交的同名分支列为可清理 | 注入旧 PR head、同名远端新 tip、未合入的本地分支和失败的 fetch，脚本仍退出 0，建议同时清理本地和远端。按 PR 来源仓库及准确 ref 分别核对当前 tip 和原 PR head。查询失败时应保留证据缺失状态。[清理候选](../../scripts/ci/report-pr-closure.py#L102) |
| P1 | 业务验收零用例通过 | 模拟 Maven 退出 0 且没有 Surefire 报告，结果为 `passed`、`tests=0`。只统计本次指定模块与类生成的报告，并验证每个要求的测试类实际运行。Maven 反应堆需在干净依赖环境验证。[通过条件](../../scripts/local/run-business-acceptance.py#L130) |
| P2 | 项目结构检查吞掉缺失的 Maven 子模块 | 临时 POM 声明 `<module>absent</module>`，`check_report()` 返回空错误列表。发现阶段须保留缺失入口，检查输出声明者和目标 POM。[模块发现](../../scripts/ci/report-project-structure.py#L101) |
| P2 | 双仓生成类型检查未在接入的后端 CI 获得前端输入 | PR 和 Full 的接入步骤只检出后端。前端缺失时该行是 `not_checked` 且不影响总体退出码。显式输入对应前端 checkout，或将跨仓结果交由已有前端检查出证据。前端脚本也优先使用继承的 `BE_OPENAPI_URL`，需保证本地比较绑定当前后端输入。[配对检查](../../scripts/ci/check-generated-contract-drift.py#L52) |
| P2 | 预检报告会列出实际不存在的门禁并漏掉真实检查 | 例如 Mapper 变更报告 `PRE_PUSH_DATABASE`，实际推送脚本没有此门禁。报告自建钩子条件和脚本测试映射，无法保证与执行一致。建议复用执行器的计划输出，用同一输入对比门禁 ID 和原因。[推送计划](../../scripts/ci/plan-change-precheck.py#L176) |
| P2 | 运行态报告缺少前端和进程制品来源 | 报告遍历带 JAR 字样的进程，直接用命令行中的文件名关联当前磁盘制品，无法证明进程使用该 SHA 或当前文件内容。应输出前端运行证据，并明确区分当前 checkout、磁盘包和进程的实际构建来源。[运行态关联](../../scripts/local/report-runtime-state.py#L103) |

维护性复核发现，同一个项目结构检查在 PR 两个 job 执行，同一组 Harness 自测在 Full CI 执行两次。建议各保留一个权威执行点，避免重复耗时与状态歧义。

本轮 63 项定向 Python 用例中 60 项通过，3 项 GNU timeout 用例因本机无该工具跳过。另有 11 项 Git 钩子与环境隔离测试通过。两个 workflow 的 actionlint、文档结构与差异空白检查通过。当前工作区的 LOC 检查发现快照包含 374 个 Python 文件，Git 跟踪视图包含 363 个，差额与 11 个未跟踪的新增 Python 文件一致，需以最终索引再验。前端缺失路径显示 `not_checked`。未运行 GitHub runner、真实业务验收或部署。

## 工程流程 Harness 复核整改（第二轮）

| 发现 | 处理 | 验证 |
|---|---|---|
| P1 PR 收尾误列同名新提交分支 | `report-pr-closure.py` 分别查询 `gh` 仓库、`origin`、精确 `refs/heads/<branch>` 本地 tip、`git ls-remote` 远端 tip；只有两侧 tip 都等于 PR head 且无 worktree 占用才输出候选。查询失败、仓库不一致、tip 偏离均记问题，`--check` 非零 | 纯判定 5 例：远/本地新提交、worktree 占用、查询失败均不产生候选；#1547 实跑识别当前分支被占用 |
| P1 业务验收零用例通过 | 新增 `validate_acceptance`：Maven 非零、`tests==0`、缺任一指定测试类、失败/错误都判失败；Surefire 同时记录实际执行类名 | 4 例判定测试；三个场景复跑 21/12/25 例通过 |
| P2 缺失 Maven 子模块未报错 | reactor 发现保留 `kind=missing` 条目并记录声明 POM；`--check` 输出 `module declared in <pom> is missing: <path>` | 临时 POM 声明 `absent` 的 1 例测试；当前仓库 19 模块 0 错误 |
| P2 CI 无双仓前端输入 | PR 在 `api` 变化时 checkout 固定 `pinpols/batch-console@main` 到工作区子目录、安装 Node 与依赖并 `--require-frontend`；Full 始终执行同一检查，缺失前端即失败 | `--require-frontend` 缺失输入实跑退出 1；两 workflow actionlint 通过 |
| P2 预检计划与实际推送门禁漂移 | 预检改为消费两个钩子的决策模式输出（真实 ID、`planned`/`skipped`、原因），删除脚本内自建门禁列表；Mapper/迁移等只在执行器存在时才出现 | `test_change_precheck_plan.py` 新增文档、共享 Mapper、共享 Action、新模块、改名和删除用例，并断言计划 ID 属于执行器登记集合；两钩子决策模式实跑输出与计划一致 |
| P2 运行态缺实际制品/前端证据 | 用 `lsof` 读取进程实际打开的 JAR，记录 manifest 版本/构建 SHA、`artifact_matches_open_jar`、`source_sha_verified`；新增配对前端 SHA、package version、dist mtime 和 node 进程 | 本机实跑识别 console 使用 `target/` 而非 `build/runtime-jars`；manifest 缺失 SHA 时明确 `source_sha_verified=false` |

本轮定向测试覆盖结构、计划、漂移、PR 收尾、验收判定和运行态；未提交，远端 CI 与真实目标环境仍待验证。

## 工程流程 Harness 整改复验（2026-12-09）

复核 `40eca8b7e` 上的已暂存改动，与本地 `origin/main` 的 `87ab6b383` 对照。同名分支 tip 已前进、业务验收报告为空、Maven 缺失子模块的原反例均由最新测试拦截。前端输入缺失的强制检查与 Mapper 预检条目也已补上对应回归。当前索引的 LOC 快照通过。

| 级别 | 残留或新增问题 | 证据与关闭条件 |
|---|---|---|
| P1 | PR 清理仍把工作树查询失败当作无占用 | 模拟 `git worktree list` 与 fetch 都退出 128、两个 tip 与 PR head 一致，命令仍退出 0 并输出双侧候选。需让查询失败阻断候选，同时保留新鲜主干证据。仓库校验还应读取 PR 来源仓库，现有 `gh repo view` 只确认当前仓库。[工作树查询](../../scripts/ci/report-pr-closure.py#L31) · [主干刷新](../../scripts/ci/report-pr-closure.py#L112) |
| P1 | 业务验收接受全跳过与非目标模块的当前报告 | 临时非目标模块放置两个指定类的 Surefire XML，两个用例均为 skipped，校验仍返回空问题列表。每个指定类应在指定模块中具备本次实际执行的至少一个非跳过用例。用运行独占报告目录隔离并发证据。[收集](../../scripts/local/run-business-acceptance.py#L78) · [判定](../../scripts/local/run-business-acceptance.py#L130) |
| P1 | 后端 PR 强行与前端 main 比较，阻塞配对契约变更 | 后端需要更新生成类型时，新门禁始终拿前端 main 的旧类型比较，配对前端 PR 即便已准备就绪也不会被采用。现有前端 PR 支持同名后端分支。后端 PR 应读取确定的配对前端 SHA，再比较当前后端候选；Full 的主干比较与合入时序需单独约定。[前端 checkout](../../.github/workflows/pr-gate.yml#L173) |
| P2 | 进程版本读取首个打开的 JAR | 报告用精确路径选择磁盘制品，却独立读取 `open_jars[0]` 的 manifest。启动器、代理、依赖与应用同时打开时，版本证据可能来自其他 JAR。应关联应用包身份与实际文件，并在无法辨认时标为未验证。[制品版本](../../scripts/local/report-runtime-state.py#L210) |

29 项 Harness 定向测试通过，两个 workflow 的 actionlint、已暂存差异空白、项目结构及 LOC 快照检查通过。两仓当前均为公开仓库。上述前两项使用本地模拟复现，配对门禁和进程制品问题基于源码路径确认。GitHub Actions 新接线和真实目标环境仍待验证。

## 整改复验问题修复（2026-12-09）

| 项目 | 修复与验证 |
|---|---|
| PR 清理候选 | 核对 PR 来源仓库及 GitHub 目标仓库，主干刷新与工作树查询失败时阻断。用 CLI 替身验证 fetch 失败、worktree 失败及 fork 三个反例。查询实际 PR #1547，合并提交已在主干且 Full CI 成功，当前分支仍被工作树占用，候选为空。 |
| 业务验收 | 按模块和 Surefire 本轮唯一后缀收集报告，要求指定类具有非跳过用例。回归覆盖全跳过、其他模块及其他运行的报告。真实 Maven 复验幂等 12 例、失租恢复 21 例、跨租户拒绝 25 例均通过。跨租户首轮加载已有 OpenTelemetry 编译产物失败，在临时干净副本重建后通过。 |
| 配对契约 | 后端 PR 解析同名配对前端分支并检出提交 SHA。只在同名分支不存在时回退到前端主干，记录实际 SHA。用工作流实际步骤验证配对分支、回退及查询失败三条路径。本地要求前端输入时，配对 OpenAPI 与生成类型比较通过。 |
| 运行包身份 | 按启动参数选择应用 JAR，并在读取 manifest 时核对进程打开文件的 inode。回归覆盖首个打开文件为代理 JAR、相对路径和 inode 已变化。本机只读报告识别 9 个应用进程，现有 manifest 未提供可验证的提交 SHA。 |

33 项定向自测和两个 workflow 的 actionlint 通过。本轮 GitHub runner 的新接线仍待验证。
