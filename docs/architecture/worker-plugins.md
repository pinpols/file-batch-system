# Worker 平台 + 插件（导入 / 导出 / 分发）

## 约定

- **平台**：固定 Pipeline 阶段、模板、`file_record`、审计、流式文件形态（NDJSON 等）。
- **插件**：在稳定接口下对接**不同上下游表或渠道**，通过 **Spring Bean** 注册，用 **id** 或 **channel_type** 路由。

## 导入 LOAD — `ImportLoadPlugin`

- **契约**：`batch-common` → `io.github.pinpols.batch.common.plugin.ImportLoadPlugin`
- **默认实现**：`jdbc_mapped` → `GenericJdbcMappedImportLoadPlugin`（通用 JDBC UPSERT）
- **通用 JDBC（少写类）**：`jdbc_mapped` → `GenericJdbcMappedImportLoadPlugin`
  - 模板 **`query_param_schema.jdbcMappedImport`**（或 **`jdbc_mapped_import`**）里声明：`schema`、`table`、`tenantColumn`、`columnMappings`（`from`/`to`）、可选 `conflictColumns`（UPSERT）、`systemBindings`（`${traceId}` 等占位符）。
  - **列映射默认化简**：`columnMappings` 可缺省（不写 / 空 `[]`），此时按模板顶层 `field_mappings` 推断——`to` 取 `targetColumn`，缺省则对 `name` 做大小写/下划线归一（`customerNo`→`customer_no`）；显式项按 `from` 覆盖、只写"名字对不上"的差异列；`field_mappings[*].persist:false` 的列只校验不入库。有效映射强制 **1:1**（fan-out / 碰撞 fail-fast）。
  - **幂等键 / 审计绑定省心写法**：`conflictColumns` 漏写 tenant 列时自动前置 `tenantColumn`；`standardAuditBindings:true` 一键展开标准审计 `systemBindings`（显式 `systemBindings` 覆盖）。
  - `loadStrategy` 默认 `BATCH_UPSERT`，保持原 JDBC batch INSERT / UPSERT 语义。高吞吐整分区刷新可显式设为 `PARTITION_REPLACE_COPY`：
    - LOAD 开始前先按 `replacePartitionColumns` 执行 `DELETE FROM schema.table WHERE ...` 清理一个逻辑分区；如果目标表是 PG 分区表，谓词需覆盖分区键以触发 partition pruning。
    - 后续 chunk 使用 PostgreSQL `COPY FROM STDIN WITH (FORMAT csv, NULL '\N')` 追加。
    - `replacePartitionColumns` 只允许引用 `tenantColumn` 或 `systemBindings` 列，确保读取数据行前就能确定清理范围。典型配置为 `["tenant_id","biz_date"]`，其中 `biz_date` 通过 `systemBindings.biz_date="${bizDate}"` 绑定。
    - 当前实现不和 `batch.worker.checkpoint.enabled=true` 混用；line-based resume 会破坏“先清分区再全量追加”的语义，开启 checkpoint 时会前置拒跑。
  - **schema 白名单**：`batch.worker.import.jdbc-mapped.allowed-schemas`（默认仅 `biz`）。  
  - 标识符仅允许 `[a-z][a-z0-9_]*`，禁止拼接任意 SQL。
- **路由**（优先级从高到低）：
  1. `batch.file_template_config` 行内字段 **`load_target_ref`**
  2. 默认 `jdbc_mapped`（`WorkerPluginIds.IMPORT_LOAD_JDBC_MAPPED`）

新增业务：**优先**用 `jdbc_mapped` 加配置行；仅当规则复杂时再实现独立 `ImportLoadPlugin`。

## 导出 GENERATE — `ExportDataPlugin`

- **契约**：`io.github.pinpols.batch.common.plugin.ExportDataPlugin`
- **通用 JDBC**：`jdbc_mapped_export` → `GenericJdbcMappedExportDataPlugin`  
  - 模板 **`query_param_schema.jdbcMappedExport`**（或 **`jdbc_mapped_export`**）：`batchTable`、`batchTenantColumn`、`batchNoColumn`、`batchSelectColumns`（须含 **`id`**）、`detailTable`、`detailFkColumn`、`detailOrderByColumn`、`detailSelectColumns`。  
  - 明细分页通过 **`detailOrderByColumn` keyset/cursor** 推进，不再依赖 `LIMIT/OFFSET`。  
  - **分页必须唯一且非空**：单列排序只接受能证明唯一的列（如主键）。排序值可能重复时配置 **`detailTiebreakerColumn`**（非空唯一列，例如主键），分页与续跑位点改用 `(detailOrderByColumn, detailTiebreakerColumn)` 复合游标。Console 在模板保存、启用和配置包预览/导入阶段静态校验必填主列、标识符及主次列大小写无关互异性；唯一性、NULL 与页边界同值继续由插件按真实结果校验，未通过时返回 `EXPORT_GENERATE_CONFIG_INVALID` 并阻断文件登记，不会产出静默缺行的文件。首屏还会检查排序键 NULL：NULL 行会被 keyset/哈希分片谓词过滤，故明确失败。
  - DELIMITED 时默认表头为 `detailSelectColumns` 顺序；也可由模板 `csv_columns` / `csvColumns` 或插件 `describeDelimitedColumns()` 提供布局。模板还能配置 `delimiter`、`quote_policy`、`escape_policy`、`quote_char`、`header_rows`；JSON 仍为 snapshot+batch+details。  
  - **schema 白名单**：`batch.worker.export.jdbc-mapped.allowed-schemas`（默认 `biz`）。
- **SQL 模板（更灵活，需治理）**：`sql_template_export` → `SqlTemplateExportDataPlugin`
  - SQL 来源：模板 `default_query_sql`（命名参数：`:tenantId`、`:batchNo` 等）
  - 游标分页：`query_param_schema.sqlTemplateExport.cursorColumn`（默认 `id`）；结果集排序值可能重复时配置 **`cursorTiebreakerColumn`**，两列都必须出现在 SELECT 列表中。Console 在模板保存、启用和配置包预览/导入阶段静态校验 `default_query_sql` 必填、游标标识符、主次列互异性及可静态判定的缺失投影；其余复杂投影、JOIN 展开重复、页边界同值与排序键 NULL 继续由插件按真实结果校验并阻断。
  - 可变表用 `updated_at` 排序时必须配唯一后缀（例如主键），否则同值跨页会失败；分区表只要排序键与后缀出现在结果集中即可跨分区翻页，分页谓词由数据库裁剪到相关分区。
  - SQL 治理（JSqlParser AST）：仅允许 `SELECT/WITH`；禁止 `SELECT *`（`forbidSelectStar=true`）；schema 白名单（`allowedSchemas`）；必须包含 `:tenantId` / `:batchNo` 等命名参数
  - EXPLAIN 前置检查（`explainCheckEnabled=true`）：首页前执行 `EXPLAIN (FORMAT JSON)`，超过 `maxEstimatedRows` / `maxPlanCost` 则拒绝执行
  - 每页大小受 `batch.worker.export.sql-template.max-page-size` 限制
- **路由**：模板 **`export_data_ref`** 字段（必须显式配置，无默认值）
- **导出行数上限**：`batch.worker.export.max-export-rows` 默认 500000，非正值同样使用默认值。批次投影中存在数值型 `total_count` 时先按批次总数预检；无论是否投影该字段，四种内置格式的单个 GENERATE 任务都会按实际累计写入记录数执行上限（续跑包含已处理记录），超过时返回 `EXPORT_EXCEEDS_MAX_ROWS`，不进入文件登记。扩展格式须自行遵守行数限制。多分片时逐任务上限不代表对所有分片执行全局计数；若需要批次级预检，数据插件须提供准确的 `total_count`。

新增业务：**优先**用 `jdbc_mapped_export`；复杂 join/存储过程再写专用 `ExportDataPlugin`。

**导入中间形态**：默认业务示例仍可落到 **`CustomerImportPayload`**；当模板走 **`jdbc_mapped`** 时，PARSE / VALIDATE / LOAD 的流式主路径已保留 **`Map<String,Object>`** 逻辑行，减少示例实体字段对通用导入的约束。

## 分发 DISPATCH — `DispatchChannelAdapter`

- **路由**：`DispatchChannelGateway`（熔断 + 健康短路 + Micrometer）按 **`channel_type`**：`API` / `API_PUSH` → HTTP；`LOCAL` → 本地目录；**`NAS`** → 共享目录写入；**`OSS`** → MinIO / S3 兼容对象存储；**`SFTP`** → JSch；**`EMAIL`** → SMTP。
- **渠道配置**：表字段 + **`config_json`** 合并（**`ChannelConfigMerge`**），密钥与 `sftp_*` / `smtp_*` / `receipt_poll_url` 等放在 **`config_json`**；`channel_type` / `channel_code` 等治理保留键不允许被 JSON 覆盖。
- **HTTP 自动重试**：`API` / `API_PUSH` 只有在 `config_json.receiver_idempotency_supported=true` 明确声明且接收端按请求 `Idempotency-Key` 去重时，才把发送后的 HTTP/传输失败作为可自动重试的已知失败；缺省或 `false` 时按 `EXTERNAL_OUTCOME_UNKNOWN` 处理并停止自动重试。仅发送幂等键不代表接收端兑现了该契约。
- **NAS / OSS 配置**：`nas_remote_directory` / `nas_remote_file_name` 用于共享目录落盘；`oss_bucket` / `oss_object_prefix` 用于对象存储落盘，兼容 `batch.storage.s3` 默认连接信息。
- **异步回执**：投递成功但回执待确认时，分发记录保留 `SENT` + `PENDING`；回执码本身不表示接收方已确认。任务可以完成，回执状态仍需单独查看。启用 **`DispatchReceiptPollScheduler`** 并配置 `receipt_poll_url` 后，调度器按「下次可查时间」在短事务内领取时效窗口内的待确认记录（领取标识 + 到期时间，`for update skip locked` 支持多副本），提交后通过 GET `receipt_poll_url?externalRequestId=` 查询；未确认、暂时失败或缺少轮询配置的记录会释放领取并按有上限的指数退避改期，让出批次给其他渠道，单轮受时间预算约束。接收方确认后才按「领取标识 + 外部请求号 + 投递代次」CAS 将记录更新为 `ACKED`、回执更新为 `SUCCESS`、文件更新为 `DISPATCHED`；重发、补偿或失败会清空旧领取与退避状态，旧领取或旧代次的迟到回执返回 0 行，不能把重发后的新投递改回 `ACKED`。ACK 与文件状态在同一事务内提交，文件更新失败会回滚 ACK 并在下一轮重新领取；单轮预算不超过排他期限，也不会短于一次调用而空转。未配置地址、停用轮询或超过查询时效的记录不会由该轮询器自动收口。
- **健康治理**：`DispatchChannelHealthService` 维护 `batch.file_channel_health`，对 NAS/OSS 做主动探测和失败退避，网关在 dispatch 前会做健康短路。
- **扩展**：替换 NAS/OSS = 新 `DispatchChannelAdapter` 独占类型。

## 配置表

- 模板与路由字段：`batch.file_template_config`（如 `load_target_ref`、`export_data_ref`）
- 渠道：`batch.file_channel_config`
- 文件实例：`batch.file_record`

---

## 与设计说明书 §9.3 / §9.4 的对应关系

设计文档中的阶段命名与本仓库 **import / export Worker** 的 Step 一一对应（实现类在 `batch-worker/import` / `batch-worker/export` 的 `stage` 包下）。

### 导入（§9.3 文件导入链路）

| 设计阶段 | 实现 | 插件或路由 |
|----------|------|------------|
| RECEIVE | `ReceiveStep` | 平台步骤，非 `ImportLoadPlugin` |
| PREPROCESS | `PreprocessStep` | 同上 |
| PARSE | `ParseStep` | **JSON / DELIMITED / EXCEL(XLSX) / XML / FIXED_WIDTH** → 常落 NDJSON 临时文件 |
| VALIDATE | `ValidateStep` | 同上 |
| **LOAD** | `LoadStep` | **`ImportLoadPlugin`**，由 **`load_target_ref`** 路由 |
| FEEDBACK | `FeedbackStep` | 同上 |

### 导出（§9.4 文件导出链路）

| 设计阶段 | 实现 | 插件或路由 |
|----------|------|------------|
| PREPARE | `PrepareStep` | 准备上下文与模板 |
| **GENERATE** | `GenerateStep` | **`ExportDataPlugin`**，由 **`export_data_ref`** 路由 |
| STORE | `StoreStep` | MinIO：**`.part` 上传 → 摘要校验 → 晋升正式对象** |
| REGISTER | `RegisterStep` | 登记导出结果 |
| COMPLETE | `CompleteStep` | 收尾 |

---

## 相对设计说明书的补充与差异（摘要）

以下内容是对**文件链路设计**的**对齐说明**，避免把「插件层能力」和「整条流水线是否已做到设计全文」混为一谈。

### 与设计一致、或方向一致的部分

- **扩展点位置**：设计中的 LOAD「入库器」、GENERATE「文件生成器」在代码里对应 **`ImportLoadPlugin` / `ExportDataPlugin`**，通过模板字段 **路由到具体 Bean**，符合「稳定接口 + 可替换实现」。
- **导出分隔符与转义**：§9.4 要求 CSV 类输出避免裸拼接、需处理引号与换行等；当前 **`GenerateStep`** 已把 **`DELIMITED / EXCEL / FIXED_WIDTH / JSON`** 拆开，`DELIMITED` 使用模板级 **`delimiter` / `quotePolicy` / `escapePolicy` / `headerRows`** 生成文件，与说明书方向一致。
- **幂等与分批**：设计中的「分批写入」在 **`jdbc_mapped`** 路径上体现为 **按 chunk 调用 `JdbcTemplate.batchUpdate`**；`conflictColumns` 时 **PostgreSQL `ON CONFLICT`** 与 §9.9「upsert / 批次维度幂等」兼容（具体键仍由表 DDL 与业务主键决定）。

### 实现侧**补充**（说明书未规定必须用 Java 类扩展）

- **Generic JDBC 插件**（`jdbc_mapped` / `jdbc_mapped_export`）：在同一插件接口下，用**模板里的表名、列映射、schema 白名单**减少「每表一个类」；属于对设计「多上下游主要靠配置」的**工程补充**，**不违背**插件模型。
- **PARSE 落地文件**：解析阶段可将中间结果落到**本地 NDJSON 等**（流式形态由平台约定），与 §9.3 中「解析 → 再 LOAD」拆分一致；细节以各 Step 实现为准。

### 与说明书仍有差距（非本页插件能单独补齐）

- **LOAD 策略**：说明书允许 **中间表导入、异步合并**（§9.3 扩展点表、§9.9 入库级幂等）。当前 **`jdbc_mapped`** 为 **直连业务表**的批量 **INSERT / UPSERT**，**不**等同于「仅 staging + 下游 `INSERT…SELECT` / 异步合并 job」；若要走该模式，需要 **staging 表 + 合并作业** 或 **专用 `ImportLoadPlugin`**。
- **格式与能力**：GENERATE 已支持 **JSON/DELIMITED/EXCEL/FIXED_WIDTH**；导出 **snapshotMode** 等参数见 [file-pipeline-design.md](../design/file-pipeline-design.md)。导入 PARSE 已含 Excel/XML/定长，当前两侧能力已基本对齐，剩余差距主要在更细的产品化和样式能力。
- **边查边写 / 禁止全量加载**：设计说明书 §9.12 类约束与当前 **Parse / 部分校验 / 部分导出路径** 仍有差距，以 gap 文档为准；**分页导出明细**在 `ExportDataPlugin.loadDetailPage` + `GenerateStep` 循环中已改为 **cursor/keyset** 推进，减少大偏移页扫描，但这仍不等价于全链路已完全达标。

以上摘要的权威对照仍以仓库 [file-pipeline-design.md](../design/file-pipeline-design.md) 与代码原文为准；本文件仅服务 **Worker 插件与路由**说明。

## 批量认领与逐任务执行边界

平台 Worker 已接入批量 CLAIM 与独立开关控制的同步 REPORT 微批；批内仍串行执行，现有并发来自 listener。检查点、租约、业务副作用、幂等和上报结果继续逐任务隔离，HTTP 聚合不增加束生命周期。CLAIM 和续租响应都按任务身份关联，未知批响应回原单条确认；REPORT 已确认项不因邻项失败重报。当前两个开关默认关闭，生产容量未据此验收。

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48}}}%%
flowchart TB
  subgraph C0["触发与编排"]
    direction LR
    T["逐 Workflow · 独立幂等身份"]:::control --> O["根运行 · 业务日 / 配置冻结"]:::control --> K["任务 Outbox → Kafka"]:::mq
  end
  subgraph W0["Worker"]
    direction LR
    C["单条 / 批量 CLAIM · 身份核对"]:::worker --> L["登记已领租约"]:::store --> E["批内串行 · 跨 listener 并发"]:::worker
    L -.-> N["排队 / 执行中续租 · 原 CAS"]:::worker
    N -.-> E
  end
  subgraph R0["结果交付"]
    direction LR
    R["逐项同步报告 · 可选微批"]:::control --> S["逐项事务 · 终态 / 幂等保护"]:::store --> A["确认 / Outbox 交接 · 原确认规则"]:::store
  end
  C0 --> W0 --> R0

  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
```

HTTP与Outbox同时失败时仍保留原丢报告日志、指标和租约恢复路径，不能称为已交付。启用条件、逐项事务及详细恢复流程统一见 [ADR-046 当前批量传输实现](adr/ADR-046-file-bundle-aggregation.md#当前批量传输实现2026-10-25-源码核对)。更新运行包已完成受影响SIM10/10及REPORT开/关定向场景：均4/4分区SUCCESS，claim1次/4项，report分别0次/4次；详见[本地收尾记录](../verifications/wdi-local-closure-2026-10-25.md)。批内串行场景不证明report合批增益，原始告警与其它会话新增范围另记。
