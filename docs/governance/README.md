# 机器可读治理契约

| 文件 | 用途 |
|---|---|
| [java-contract-governance.json](./java-contract-governance.json) | JCON 枚举消费范围和精确到方法签名的动态契约例外 |
| [application-governance-contract.yaml](./application-governance-contract.yaml) | 应用治理检查的机器可读契约；由 CI 校验，不在 Markdown 中复制字段 |
| [document-naming-and-archive-policy.md](./document-naming-and-archive-policy.md) | 旧规范路径兼容入口；实际规则统一在 standards/ |
| [soft-gates.json](./soft-gates.json) | 软门禁责任人、当前基线、升级期限与目标 |

人类可读说明见 [`../architecture/application-governance.md`](../architecture/application-governance.md)。
这些机器可读文件的 PR 路由缺口见[前后端治理漂移复核](../audit/cross-repo-governance-drift-review-2026-10-12.md)。

已清零的 JCON、直接配置 Key、测试 `@DisplayName` 基线与审批清单已删除；对应检查在缺少基线时按 0 增量硬门禁执行。新增基线或调高预算仍由 PR 与 Full Gate 的 `check-governance-baseline-expansion.py` 判定并登记 owner、理由、复审日期和移除条件；空基线由该检查拦截，清除后必须删除文件，降低/删除基线不需要审批。
