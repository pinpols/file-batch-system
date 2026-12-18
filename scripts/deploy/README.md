# 发布与部署脚本

本目录只保存消费已构建制品的发布工具，不在部署机执行 Maven 或 npm 构建。

- `release_manifest.py`：校验统一 release manifest、从 Docker Bake metadata 提取后端
  digest，合并前端 digest，并生成 Compose 或 Helm GitOps 不可变镜像覆盖层。
- `release_state.py`：管理 Compose 发布的持久化状态机（`release-state.json`），校验合法状态流转、4 种发布模式（`STANDARD`/`CANARY`/`COORDINATED`/`MAINTENANCE`）、操作审计轨迹与人工干预状态。
- `compose-release.sh`：按完整前后端 manifest 与发布状态机执行环境级互斥锁、预检、可选优雅排空（`BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL`，默认超时暂停不强杀）、可选独立 Flyway 预迁移（`migrate` / `BATCH_RELEASE_PRE_MIGRATE=1`，默认注入 `lock_timeout=5s` / `statement_timeout=60s`）、分波次受控替换（支持 `control-first` 与 `worker-first`）、健康与 digest 校验、条件回滚，以及 `status`/`pause`/`cancel`/`mark-recovery` 管理入口。
- `.github/workflows/compose-cd.yml`：手动固定前后端 main SHA，复用镜像构建工作流；可选部署
  staging，并在部署 smoke、Playwright 或 Lighthouse 失败时恢复上一稳定 release set。
- `.github/workflows/compose-cd-production.yml`：消费已通过 staging 全套验收的 release bundle，经 `production` Environment 审批后晋级同一组 digest，执行生产 smoke 并在失败时自动回滚。
- `.github/workflows/compose-cd-rollback.yml`：对 staging 或 production 执行受控回滚至上一稳定 manifest（强制二次确认短语与 Flyway 不可逆迁移确认）。
- `render-helm-values` 子命令：生成 Helm `image.references` 逐镜像 digest values；不会写入环境配置或 Secret。

GitOps ops 仓模板见 `deploy/gitops/ops-repo-template/`；真实 promotion PR、Argo CD 同步和
staging/production 主机仍需外部环境接入。Compose CD 的配置项和激活步骤见
`docs/runbook/compose-cd-roadmap.md`。

## 脚本与配套 SQL 索引

本表登记本目录的执行入口、公共模块及配套 SQL；测试代码通过测试命令执行。新增、移动或删除资产时同步跳转和用途，SQL 正文保持独立维护。

| 文件 | 用途 / 调用归属 |
|---|---|
| [compose-release.sh](compose-release.sh) | 按不可变 release manifest 与发布状态机执行后端 Compose 分波次受控替换、独立预迁移与条件回滚。 |
| [release_manifest.py](release_manifest.py) | 校验发布清单、生成 Compose 覆盖层并提取后端镜像 digest。 |
| [release_state.py](release_state.py) | 管理 Compose 发布的持久化状态机（流转校验、发布模式、审计轨迹与人工干预）。 |
