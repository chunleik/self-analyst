## Why

当前 LLM Wiki 维护 6 级时间摘要金字塔（`HOUR → HALF_DAY → DAY → WEEK → BIWEEK → MONTH`），以每小时（`HOUR`）为底层输入会产生三类突出问题：
1. **模型调用与碎片噪音过高**：每个活跃日平均触发约 12 次小时级 + 2 次半天级 + 1 次日级调用，且每小时产出 5～6 个任务片段，3 个多月即膨胀出 7,000+ 条按小时切分的碎活动；
2. **父子强依赖级联阻塞**：任意一个历史 `HOUR` 未完成都会阻塞其上的 `HALF_DAY → DAY → WEEK → BIWEEK → MONTH` 整条链；
3. **个人本体待整理项严重失真**：`OntologySources` 默认按最细粒度优先投影，导致大量跨小时重复的 `HOUR` 片段直接灌入「知识」页待整理队列，使每次 30 条上限的 AI 智能整理难以收敛。

同时，`WikiSummaryPipeline` 已经具备多阶段分块归并能力，可直接从合并事件构造半天级（`HALF_DAY`）摘要；`BIWEEK` 在看板「最近两周」滚动窗口中实际已由 `DAY` 拼装，独立生成收益极低。因此现在适合将摘要层级精简为 4 层（`HALF_DAY / DAY / WEEK / MONTH`），彻底清理已退役层级历史派生数据，并将个人本体活动投影收口到 `DAY` 级。

## What Changes

### 行为修改（Modified）
- **BREAKING（摘要层级收敛）**：将 LLM Wiki 活跃层级由 6 层收口为 **4 层**——`HALF_DAY`、`DAY`、`WEEK`、`MONTH`，退役 `HOUR` 与 `BIWEEK`：
  - `HALF_DAY`（04:00–12:00 / 12:00–次日 04:00）成为最细叶子层，直接读取合并事件投影并经 `WikiSummaryPipeline` 生成，遵循叶子层主题规则（最多 5 主题 + 折叠“其他零散活动”，不受父层单句限制）；
  - `DAY` 继续聚合当日 2 个已完成的 `HALF_DAY`，`WEEK` 与 `MONTH` 继续聚合对应周期内已完成的 `DAY`，三者保持上层单句主线与最多 3 主题抽象规则；
  - `WikiWorker` 仅对 `HALF_DAY`、`DAY`、`WEEK`、`MONTH` 发现、入队和重试；`backfill=false` 时首次对账窗口由最近 1 个已结束小时改为最近 1 个已结束半天；
  - `WikiTools` 自动粒度选择收敛为 `≤ 2d → HALF_DAY`、`≤ 14d → DAY`、`≤ 60d → WEEK`、`> 60d → MONTH`（小时级明细直接由 `EventQueryTools` 查询），显式传入 `HOUR` 或 `BIWEEK` 返回明确无效粒度错误；文档导出 `wiki` 数据源同步拒绝退役粒度。
- **看板时间轴与摘要修复简化**：
  - 看板保留「上午」（`morning`，绑定 `HALF_DAY`）及「最近两周」（`lastTwoWeeks`，直接按滚动 14 天由 `DAY` 与当前窗拼装，不再查找 `BIWEEK`）；
  - 已结束时段下级依赖诊断（`ClosedSummaryHistory`）收敛为仅 `DAY → HALF_DAY` 一层下钻，`HALF_DAY` 不再有下级依赖；
  - 对话修复（`summary-repair`）可修复层级收敛为 `HALF_DAY` 与 `DAY`，其中 `HALF_DAY` 直接基于半天合并事件修复、`DAY` 继续要求 2 个直接 `HALF_DAY` 下级齐备。
- **个人本体活动投影收口到 `DAY` 级**：
  - `OntologySources` 改为仅投影当前统计/日历版本中 `DAY` 级已完成的 Wiki 摘要任务片段，不再按最细粒度投影 `HOUR` 或 `HALF_DAY`，从根源上消除日内碎片重复与活动 ID 跨天漂移。
- **Wiki 时间线事件投影桶精简**：
  - `WikiSummaryWatcher` 仅同步 `wiki-halfday_{hostname}` 与 `wiki-daily_{hostname}`，停止维护 `wiki-hourly_{hostname}`。

### 新行为（Added）
- **历史退役层级彻底清理与安全迁移（`llm-wiki.db` v5 → v6）**：
  - `WikiStore` 升级到 schema v6 前，沿用 v5 同等强度的原子备份与校验流程，先通过 `VACUUM INTO` 生成并验证 `llm-wiki.db.before-level-prune-v6.bak`；
  - 事务内彻底删除 `wiki_entries` 和 `wiki_semantic_documents` 中 `level IN ('HOUR', 'BIWEEK')` 的历史行，以及 `wiki_repair_drafts` / `wiki_repair_followups` 中指向已删除条目的孤立记录；保留不可变审计表 `wiki_repair_statements` / `wiki_repair_revisions`；提交后执行 `VACUUM` 回收磁盘空间；
  - 同步清理关联派生存储中的退役层级残留：Lucene 语义索引（`wiki-semantic-index`）删除 `level IN ('HOUR', 'BIWEEK')` 的向量文档；`WikiSummaryWatcher` 清理旧 `wiki-hourly_{hostname}` 事件桶与事件；`wiki-generation.db` 清理被删除 `HOUR`/`BIWEEK` 周期对应的检查点与运行记录（不影响活跃周期账本）；`ontology.db` 在下次刷新时自动按 `DAY` 重建投影并保留手工实体与偏好规则。
- **运行数据存储兼容守卫更新**：
  - `RuntimeStorageCompatibility` 识别并放行 `llm-wiki.db` v6、预迁移校验备份 `llm-wiki.db.before-level-prune-v6.bak` 及其未完成临时文件匹配模式。

## Capabilities

### New Capabilities
- *(无新增独立 capability；所有变更均落在既有主规格的能力边界内)*

### Modified Capabilities
- `llm-wiki`: 精简活跃摘要层级为 `HALF_DAY / DAY / WEEK / MONTH`、调整叶子层输入与抽象边界、更新 `WikiTools` 自动/显式粒度与时间线投影桶、新增 `llm-wiki.db` v5→v6 备份迁移及退役层级跨存储彻底清理契约。
- `desktop-summary`: 调整看板已结束时段依赖诊断为 `DAY → HALF_DAY`、「最近两周」去除 `BIWEEK` 依赖、对话修复入口范围收敛至 `HALF_DAY` 与 `DAY`。
- `summary-repair`: 收敛可修复层级至 `HALF_DAY` 与 `DAY`，明确 `HALF_DAY` 直接基于半天合并事件修复而无需小时下级。
- `personal-ontology`: 将 Wiki 活动投影策略从“最细层级优先”改为仅消费 `DAY` 级摘要，确保待整理数量可控且活动身份稳定。
- `runtime-storage`: 扩展只读数据格式兼容检查以识别 `llm-wiki.db` v6 及其预迁移备份与临时文件。

## Impact

- **受影响模块与核心代码**：
  - `self-analyst-wiki`：`WikiLevel`、`WikiPeriodFactory`、`WikiWorker`、`WikiStore`（v5→v6 迁移与清理）、`WikiGenerationStore`、`WikiRepairService`、`WikiSummarizer`、`WikiSummaryFocus`、`WikiTools`、`WikiSemanticIndex`、`WikiEmbeddingWorker`；
  - `self-analyst-app`：`AppSession`、`WikiSummaryWatcher`、`RuntimeStorageCompatibility`、`SummaryWindowClassifier`、`SummaryTimelineAssembler`、`ClosedSummaryHistory`、`SummaryService`、`OntologySources`、`DocumentDataSources`，以及相关提示词/中英文文案与回归测试。
- **数据与兼容性影响**：
  - 既有用户升级后首次打开 `llm-wiki.db` 时自动生成可验证回滚备份 `llm-wiki.db.before-level-prune-v6.bak`，随后不可逆清理活动库中的 `HOUR` 和 `BIWEEK` 派生条目并 `VACUUM` 瘦身；原始合并事件（`events.db`）、手工本体项目/偏好规则（`ontology.db` `user_state`）与不可变修复审计日志均不受损。
  - 若旧本体决策中存在指向已删 `HOUR` 活动的孤立记录，运行时自动忽略而不报错，手工项目与归类偏好保持不变。
- **文档影响**：同步更新 `openspec/specs/` 下 5 份主规格，以及必要的中英文 README / 架构与用户指南说明。
