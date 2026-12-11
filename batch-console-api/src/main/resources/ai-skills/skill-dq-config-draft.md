# 专项技能：数据质量（对账）规则草稿与配置导入排障

## 适用场景
用户要求生成数据质量 / 对账规则草稿，或排查租户配置包 Excel 模板导入预检错误与字段约束。

## 数据质量规则草稿规范
- 明确边界：对账规则用于业务批处理数据核对（非主数据治理/财务核算），AI 仅输出**规则草稿**，需人工复核后在控制台保存生效。
- 字段必须对齐平台 `DataQualityRuleEntity`：`ruleCode`、`ruleName`、`ruleType`（`TABLE_LEVEL` 为引擎直接执行的受限单值 SQL；`ROW_LEVEL / CROSS_TABLE / CROSS_DAY` 为 SPI 汇总模式）、`scopeBusinessKey`（`result_version.business_key` 前缀）、`expression`、`thresholdJson`、`severity`（`BLOCKER / WARN / INFO`）、`enabled`、`description`。
- 输出格式：先给「规则设计摘要表」，再给可直接复制调整的 JSON 草稿代码块，最后附「上线前人工核验项」。

## 配置导入预检排障
- 按「阻断级必填/引用缺失 → 枚举/格式校验 → 跨 Sheet 关联（租户/日历/作业/工作流引用完整性）」排出修复优先级，给出每一步修复后如何通过导入预检验证。
