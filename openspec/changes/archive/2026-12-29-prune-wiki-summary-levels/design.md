## Context

动机与问题背景见 `proposal.md - Why`。当前代码库中各模块与 6 级 `WikiLevel`（`HOUR / HALF_DAY / DAY / WEEK / BIWEEK / MONTH`）的耦合分布如下：

- `self-analyst-wiki`：`WikiWorker` 以 `HOUR` 为唯一原始事件入口并逐层串行依赖（`HOUR → HALF_DAY → DAY → WEEK → BIWEEK`、`DAY → MONTH`）；`WikiSummaryPipeline` 已具备多阶段分块归并（`WikiTopicPlanner → LEAF → MERGE → FINAL`）能力；`WikiSummaryFocus` 通过输入事实来源（`source == "wiki"` 与否）自动区分叶子层（最多 5 主题、不截单句）与上层（最多 3 主题、单句主线）；`WikiStore` 当前 schema 为 v5，采用原子校验备份升级机制（`llm-wiki.db.before-summary-repair-v5.bak`），且 `wiki_repair_statements` / `wiki_repair_revisions` 带有 `BEFORE UPDATE` / `BEFORE DELETE` 不可变触发器；`WikiGenerationStore` 以 `SHA-256(level + start + end + timezone)` 作为 `period_key`；`WikiSemanticIndex` 为 Lucene 向量索引，每文档带有 `level` 字段。
- `self-analyst-app`：`SummaryWindowClassifier` 将看板「上午」绑定 `HALF_DAY`、「最近两周」绑定 `BIWEEK`（实际由 `SummaryTimelineAssembler` 按 `DAY` 跨度拼装）；`ClosedSummaryHistory` 按 `DAY → HALF_DAY → HOUR` 两层下钻依赖；`WikiSummaryWatcher` 维护 `wiki-hourly_*` / `wiki-halfday_*` / `wiki-daily_*` 三个事件桶；`OntologySources` 读取全量 `SUMMARIZED` 条目并按最细层级优先投影；`RuntimeStorageCompatibility` 严格校验 `llm-wiki.db` 的 `user_version`、表结构与白名单备份文件名。

## Goals / Non-Goals

### Goals
- 将活跃摘要层级收敛为 4 层：`HALF_DAY`（新叶子层，直连合并事件）、`DAY`（聚合 `HALF_DAY`）、`WEEK`（聚合 `DAY`）、`MONTH`（聚合 `DAY`），退役 `HOUR` 与 `BIWEEK`。
- 在不引入新分块引擎的前提下复用 `WikiSummaryPipeline` 生成 `HALF_DAY` 摘要，保持既有的证据校验、噪声排除、隐私脱敏、周期累计预算与断点续跑能力。
- 彻底清理所有派生存储中的历史 `HOUR` / `BIWEEK` 数据（`llm-wiki.db`、Lucene 语义索引、`wiki-generation.db`、`wiki-hourly_*` 事件桶及 `ontology.db` 投影），且全过程具备原子备份、可验证回滚和崩溃幂等恢复能力。
- 将个人本体（`OntologySources`）的 Wiki 活动来源收口到 `DAY` 级，消除日内碎片与活动 ID 跨天漂移。
- 同步收敛看板依赖诊断、摘要修复、Agent 工具与文档导出的层级边界，并确保 `RuntimeStorageCompatibility` 只读准入完整兼容 v6。

### Non-Goals
- 不修改权威合并事件存储（`events.db`）的采集与投影结构（仅清理 `WikiSummaryWatcher` 派生的 `wiki-hourly_*` 摘要投影桶）。
- 不在本变更中改造「知识」页的交互机制（如 `MAX_PENDING_ACTIVITIES = 30` 批量上限、“暂留”队头机制或偏好规则自动执行引擎）；这些留作后续独立变更。
- 不删除或改写 `wiki_repair_statements` 与 `wiki_repair_revisions` 不可变修复审计记录，也不自动重算已存在的有效 `HALF_DAY / DAY / WEEK / MONTH` 摘要。
- 不调整日历统计日边界（本地 04:00）和既有统计口径版本。

## Decisions

### 1. 层级模型与 `WikiLevel` 兼容策略
- **决策**：活跃层级收口为 `HALF_DAY`、`DAY`、`WEEK`、`MONTH`（`WikiLevel.activeLevels()`）。`WikiLevel` 枚举中保留已标记 `@Deprecated` 的 `HOUR` 与 `BIWEEK` 常量，通过 `isActive()` 与 `parseActive(String)` 区分活跃与退役层级。
- **理由**：历史上可能残留含 `"level": "HOUR"` 或 `"BIWEEK"` 的不可变修复审计 JSON、旧桌面快照 `desktop-summary-snapshot.json` 或预迁移备份文件；保留枚举常量可确保只读解析不因未知枚举值崩溃，同时在所有运行时入口（`WikiWorker`、`WikiTools`、`WikiRepairService`、`DocumentDataSources`、`OntologySources`、`WikiSummaryWatcher`、`WikiEmbeddingWorker`）统一拒绝或忽略退役层级。
- **备选方案**：直接从枚举中删除 `HOUR` 与 `BIWEEK`。否决原因：反序列化旧快照或审计记录时会直接触发枚举缺失异常，且 `RuntimeStorageCompatibility` 兼容校验旧库时复杂度更高。

### 2. `HALF_DAY` 作为新叶子层的生成与抽象边界
- **决策**：
  - `WikiWorker.PROCESS_ORDER` 改为 `[HALF_DAY, DAY, WEEK, MONTH]`；`needsRawEvents(level)` 仅对 `HALF_DAY` 为 `true`；`childLevel` 映射为 `HALF_DAY → null`、`DAY → HALF_DAY`、`WEEK → DAY`、`MONTH → DAY`。
  - `backfill=false` 时，首次启动对账窗口由 `1 小时` 调整为 `16 小时`（覆盖 04:00–12:00 的 8 小时早半天及 12:00–次日 04:00 的 16 小时后半天），保证任意时刻启动都能立即发现最近一个已结束的 `HALF_DAY`。
  - `HALF_DAY` 通过 `WikiFactBuilder.buildCompleteFacts(period, privacy)` 直接读取半天合并事件，走 `WikiSummaryPipeline` 有界分块归并。
  - `WikiSummaryFocus` 现有基于 `source == "wiki"` 的叶子/上层判定自动生效：`HALF_DAY` 遵循叶子层规则（按有效秒数排序、最多 5 主题 + 可选“其他零散活动”、不受上层单句截断）；`DAY / WEEK / MONTH` 继续作为上层遵循单句主线 + 最多 3 主题 + 可选“其余活动”。
  - `SummaryService` 对看板当前窗调用 `WikiTitleSampler.sample` 时改传 `WikiLevel.HALF_DAY`（`WikiTitleSampler` 本身仅依赖周期起止时间与时区）。
- **备选方案**：保留 `HALF_DAY` 单句 3 主题压缩约束。否决原因：作为最细持久化摘要，半天需要保留足够的任务主题细节供 `DAY` 汇总与用户复盘，沿用既有叶子层 5 主题上限更合理且代码零特判。

### 3. `llm-wiki.db` v5 → v6 原子迁移与跨存储崩溃安全清理
- **决策**：采用与 v4 → v5 相同标准的受控迁移 + 跨库幂等清理：
  1. **预迁移验证备份**：对既有 v5 数据库，在修改前先 `VACUUM INTO` 临时文件 `llm-wiki.db.before-level-prune-v6.bak.<uuid>.tmp`，逐项校验 `PRAGMA integrity_check == ok`、`PRAGMA user_version == 5`，原子重命名为 `llm-wiki.db.before-level-prune-v6.bak`；若备份已存在，先核验其完整性与表内容和当前主库完全一致后再迁移，避免覆盖有效回滚点。
  2. **事务内清理 `llm-wiki.db`**：
     - 创建轻量过渡表 `wiki_retired_period_keys (period_key TEXT PRIMARY KEY)`，将待删除的 `HOUR` / `BIWEEK` 行按 `WikiGenerationStore.periodKey(level, periodStart, periodEnd, timezone)` 计算出的哈希写入该表，用于下游 `wiki-generation.db` 的崩溃安全清理；
     - 删除 `wiki_entries WHERE level IN ('HOUR', 'BIWEEK')`；
     - 删除 `wiki_semantic_documents WHERE level IN ('HOUR', 'BIWEEK')`；
     - 删除 `wiki_repair_drafts` 和 `wiki_repair_followups` 中 `target_id NOT IN (SELECT id FROM wiki_entries)` 的孤立项；
     - **不触碰** `wiki_repair_statements` 和 `wiki_repair_revisions`（遵守其 `APPEND_ONLY` 不可变审计约束）；
     - 提交 `PRAGMA user_version = 6`。
  3. **磁盘回收**：v6 事务提交后在事务外执行 `VACUUM`，释放被删小时记录占用的页空间（典型可释放大部分体积）。
  4. **下游派生存储的幂等清理**（每次启动均可安全重入，防跨库中途崩溃残留）：
     - **`wiki-generation.db`**：`AppSession` 初始化 `WikiGenerationStore` 后，从 `WikiStore` 读取 `wiki_retired_period_keys`，在 `WikiGenerationStore` 单事务内按 `period_key` 清理 `generation_checkpoints`、`generation_calls`、`generation_runs`、`generation_periods` 中的退役周期记录（活跃层级账本零触碰），并在实际删除行后执行 `VACUUM`，完成后清空 `wiki_retired_period_keys`；
     - **Lucene `wiki-semantic-index`**：新增 `deleteByLevels(List<String> levels)`，在 `WikiSemanticIndex` 打开后/`WikiEmbeddingWorker` 启动时幂等删除 `level = HOUR` 与 `level = BIWEEK` 的向量文档；
     - **`events.db`（`WikiSummaryWatcher`）**：仅同步 `wiki-halfday_{hostname}` 与 `wiki-daily_{hostname}`，首轮同步前幂等删除旧桶 `wiki-hourly_{hostname}` 及其事件；
     - **`ontology.db`**：无需破坏性迁移；下次 `OntologyService.refresh()` 自动按新 `DAY` 投影原子覆盖 `projection` 记录。
  5. **兼容守卫更新**：`RuntimeStorageCompatibility` 放行 `llm-wiki.db` v6（含 `wiki_retired_period_keys` 表校验）、备份文件 `llm-wiki.db.before-level-prune-v6.bak` 及其中断临时文件匹配模式。
- **备选方案**：仅标记忽略历史 `HOUR`/`BIWEEK` 而不删除。已按用户要求选定“彻底清理”，同时保留验证备份与审计表，兼顾磁盘回收与可回滚安全。

### 4. 个人本体（`OntologySources`）投影收口至 `DAY` 级
- **决策**：
  - `WikiStore.ontologySnapshot(int limit)` 仅查询 `level='DAY'` 且 `status='SUMMARIZED'` 的当前统计/日历版本条目；`OntologySources` 只投影 `DAY` 级任务片段，不再按最细粒度消费 `HALF_DAY`（也不消费 `WEEK`/`MONTH`）。
  - 理由：
    1. 彻底避免未闭合当日 `HALF_DAY` 先投影、次日 `DAY` 生成后再替代导致的活动 ID 抖动与用户决策孤立；
    2. 避免同一天上下午同一项目拆成多条重复待整理项；
    3. `ENTRY_LIMIT = 5000` 全额用于 `DAY` 级，覆盖上限从不足 1 年扩展到超过 13 年。
  - `user_state`（手工项目、别名、偏好规则与历史决策）完整保留；引用已清理 `HOUR` 活动的旧决策在构图阶段自动忽略，遵循 `SPEC-ONTO-005`。

### 5. 看板时间轴、摘要修复与查询工具适配
- **看板时间轴**：
  - `SummaryWindowClassifier`：「上午」（`morning`）继续绑定 `WikiLevel.HALF_DAY`；「最近两周」（`lastTwoWeeks`）不再绑定 `WikiLevel.BIWEEK`，改为无直接父级 Wiki（`wikiLevel = null`）的 14 天跨度槽位，由 `SummaryTimelineAssembler` 直接拼装 `DAY` 子摘要与当前窗。
  - `ClosedSummaryHistory`：下级链收敛为 `DAY → HALF_DAY` 单层；`HALF_DAY` 自身无下级依赖，缺少摘要时直接展示自身状态、安全错误、预算进度与可修复入口。
- **摘要修复（`WikiRepairService`）**：
  - `repairable` 收敛为 `HALF_DAY` 和 `DAY`。
  - `HALF_DAY` 视为叶子层：`completeChildren` 返回空列表，`buildRepairFacts` 直接调用 `builder.buildFacts(period, policy)` 读取半天合并事件。
  - `DAY` 继续要求当日 2 个直接 `HALF_DAY` 子周期达到终态（`SUMMARIZED` 或 `SKIPPED`）。
- **Agent 查询与文档导出**：
  - `WikiTools.autoSelectLevel(start, end)`：`≤ 2 天 → HALF_DAY`、`≤ 14 天 → DAY`、`≤ 60 天 → WEEK`、`> 60 天 → MONTH`；小时级明细引导使用 `EventQueryTools`。
  - `WikiTools.queryWiki` / `semanticSearchWiki` 和 `DocumentDataSources` 显式校验 `level` 为活跃层级（`HALF_DAY / DAY / WEEK / MONTH`），传入 `HOUR` 或 `BIWEEK` 返回明确无效粒度错误。

## Risks / Trade-offs

- **[Risk] 单个 16 小时后半天（12:00–次日 04:00）标题事件量大，可能触及单次请求上限或周期调用预算** → **Mitigation**：`WikiSummaryPipeline` 已具备多阶段分块（默认 `maxCalls=6`、`maxRequestChars=32000`、`periodMaxCalls=12`、`periodMaxTokens=256000`）与局部主题规划，且采样前已做跨来源去重与噪声排除；同时保留既有断点续跑与 `HALF_DAY` 本地修复入口。
- **[Risk] v5 → v6 迁移删除了历史 `HOUR` 条目，用户在清理前针对旧 `HOUR` 活动做的少量本体确认/折叠记录（`user_state.decisions` / `dismissedActivities`）将不再匹配新的 `DAY` 活动 ID** → **Mitigation**：手工创建的项目、别名与已记住的归类偏好规则 100% 保留；孤立决策不会引发错误（`OntologyService.graph()` 自动跳过缺失端点）；切换为 `DAY` 后待整理总量下降一个数量级以上，且可借助已保存偏好规则快速重新归类。
- **[Risk] 跨库清理（`llm-wiki.db` → `wiki-generation.db` / Lucene / `events.db`）中途进程崩溃可能导致下游残留** → **Mitigation**：通过 `llm-wiki.db` 内的 `wiki_retired_period_keys` 过渡表持久化待清理哈希，配合 Lucene `deleteByLevels` 和 `WikiSummaryWatcher` 删旧桶的幂等设计，下次启动自动补完剩余清理。
- **[Risk] v5 → v6 `VACUUM INTO` 备份与清理后 `VACUUM` 需要额外临时磁盘空间（约等于当前 `llm-wiki.db` 体积）** → **Mitigation**：备份先写入 `.tmp` 并校验完整性后再原子重命名，磁盘不足时迁移中止且原 v5 库保持完好不被破坏。
- **[Risk] 看板上既有已缓存的 `desktop-summary-snapshot.json` 可能残留指向旧 `HOUR` 的 `repairTarget`** → **Mitigation**：保留 `@Deprecated` 枚举值防止反序列化报错；快照版本检查或下次刷新会自动剔除已删除目标，同时修复服务服务端严格校验目标仍在活跃层级且存在。

## Migration Plan

1. **升级前保护**：打开已存在的 v5 `llm-wiki.db` 时，先执行原子备份并校验 `llm-wiki.db.before-level-prune-v6.bak`。若备份失败或校验不通过，直接中止打开并保留原库不变。
2. **主库迁移**：事务内提取退役条目 `periodKey` 到 `wiki_retired_period_keys`，删除 `HOUR`/`BIWEEK` 摘要、语义文档和孤立修复草稿/后续项，保留不可变审计表，升级 `user_version = 6`，提交后执行 `VACUUM`。
3. **下游幂等清理**：启动顺序中依次执行：
   - `WikiGenerationStore` 消费 `wiki_retired_period_keys` 清理退役检查点与周期记录并清空过渡表；
   - `WikiSemanticIndex` 删除 `HOUR`/`BIWEEK` 文档；
   - `WikiSummaryWatcher` 清理 `wiki-hourly_{hostname}` 桶；
   - `OntologyService` 首次刷新按 `DAY` 级重建 `projection`。
4. **回滚策略**：若需回退到升级前的旧版本程序，正常关闭应用后用同目录校验过的 `llm-wiki.db.before-level-prune-v6.bak` 替换 `llm-wiki.db` 即可恢复原 v5 数据（保留的 `events.db` 与 `ontology.db` `user_state` 均未被破坏性改动）。
