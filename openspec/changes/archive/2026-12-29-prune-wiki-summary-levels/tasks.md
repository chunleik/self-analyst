## 1. Wiki 活跃层级收敛与核心生成/查询改造

- [x] 1.1 在 `self-analyst-wiki/src/main/java/com/selfanalyst/wiki/WikiLevel.java` 标记 `HOUR`、`BIWEEK` 为 `@Deprecated`，新增 `activeLevels()`、`isActive()`、`parseActive(String)` 辅助方法，并补充单元测试验证活跃集合为 `HALF_DAY / DAY / WEEK / MONTH` 且拒绝退役值（`mvn -pl self-analyst-wiki '-Dtest=Wiki*Test' test`）
- [x] 1.2 更新 `WikiWorker.java`：`PROCESS_ORDER` 改为 `HALF_DAY / DAY / WEEK / MONTH`、`needsRawEvents` 改为 `HALF_DAY`、`childLevel(HALF_DAY)` 返回 `null`、关闭 backfill 时首次对账回溯 16 小时覆盖最近已结束半天；验证 `HALF_DAY` 直读合并事件经 `WikiSummaryPipeline` 生成且不再入队/重试 `HOUR` 和 `BIWEEK`（`mvn -pl self-analyst-wiki '-Dtest=WikiWorker*Test' test`）
- [x] 1.3 核验并更新 `WikiSummaryFocus.java` 与 `WikiSummarizer.java`：确认 `HALF_DAY` 作为直读合并事件的叶子层沿用最多 5 主题 + 可选“其他零散活动”规则、不受上层单句截取，`DAY / WEEK / MONTH` 保持单句主线 + 最多 3 主题 + “其余活动”；运行相关单测确认通过（`mvn -pl self-analyst-wiki '-Dtest=WikiSummaryFocus*Test,WikiSummarizer*Test,WikiSummaryPipeline*Test' test`）
- [x] 1.4 更新 `WikiTools.java`：`autoSelectLevel` 收敛为 `≤2d → HALF_DAY`、`≤14d → DAY`、`≤60d → WEEK`、`>60d → MONTH`，`queryWiki` 与 `semanticSearchWiki` 拒绝显式 `HOUR`/`BIWEEK` 并更新工具描述；更新对应测试并运行通过（`mvn -pl self-analyst-wiki '-Dtest=WikiTools*Test' test`）
- [x] 1.5 更新 `WikiRepairService.java`：将 `repairable` 收敛为 `HALF_DAY` 与 `DAY`，`completeChildren` 对 `HALF_DAY` 返回空、`buildRepairFacts` 对 `HALF_DAY` 直接基于合并事件构造事实、`DAY` 仍校验直接 `HALF_DAY` 子级完整；更新并运行修复测试通过（`mvn -pl self-analyst-wiki '-Dtest=WikiRepair*Test' test`）

## 2. v5 → v6 原子迁移与跨存储彻底清理

- [x] 2.1 在 `WikiStore.java` 实现 schema v5 → v6 迁移：先原子创建并校验 `llm-wiki.db.before-level-prune-v6.bak`（完整性、`user_version == 5`、逐表一致），事务内记录退役条目 `periodKey` 到 `wiki_retired_period_keys`、删除 `wiki_entries` 和 `wiki_semantic_documents` 中 `HOUR`/`BIWEEK` 行及孤立 `wiki_repair_drafts`/`wiki_repair_followups`、完整保留不可变审计表 `wiki_repair_statements`/`wiki_repair_revisions`、升级 `user_version = 6`，提交后执行 `VACUUM`；补充 v5→v6 迁移、备份损坏拒绝与审计表保留测试（`mvn -pl self-analyst-wiki '-Dtest=WikiStore*Test' test`）
- [x] 2.2 在 `WikiGenerationStore.java` 新增按退役 `periodKey` 集合事务清理 `generation_checkpoints`、`generation_calls`、`generation_runs`、`generation_periods` 并在删行后 `VACUUM` 的方法，同时保证活跃层级周期账本零受影响；在 `AppSession.java` 接入崩溃可恢复的 `wiki_retired_period_keys` 排空清理逻辑并补充单测验证（`mvn -pl self-analyst-wiki '-Dtest=WikiGenerationStore*Test' test`）
- [x] 2.3 在 `WikiSemanticIndex.java` 新增 `deleteByLevels(List<String> levels)` 并在 `AppSession.java` / `WikiEmbeddingWorker.java` 启动时幂等清理 `HOUR` 与 `BIWEEK` 向量文档；补充向量索引清理与重启幂等测试（`mvn -pl self-analyst-wiki '-Dtest=WikiSemantic*Test,WikiEmbedding*Test' test`）
- [x] 2.4 更新 `WikiSummaryWatcher.java`：仅同步 `wiki-halfday_{hostname}` 与 `wiki-daily_{hostname}`，首轮同步前幂等清理历史 `wiki-hourly_{hostname}` 桶及其事件，并补充测试验证（`mvn -pl self-analyst-app -am '-Dtest=WikiSummaryWatcher*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test`）
- [x] 2.5 更新 `RuntimeStorageCompatibility.java`：放行 `llm-wiki.db` schema v6（含 `wiki_retired_period_keys` 表结构）、预迁移备份 `llm-wiki.db.before-level-prune-v6.bak` 及其中断 `.tmp` 临时文件；补充兼容性测试覆盖 v5/v6/备份与非法结构拒绝（`mvn -pl self-analyst-app -am '-Dtest=RuntimeStorage*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test`）

## 3. 桌面看板时间轴、摘要修复入口与文档导出适配

- [x] 3.1 更新 `SummaryWindowClassifier.java`、`SummaryTimelineAssembler.java` 与 `SummaryService.java`：「上午」保持 `HALF_DAY`、「最近两周」去除 `BIWEEK` 绑定直接按 `DAY` 跨度拼装、当前窗标题采样调用改用 `WikiLevel.HALF_DAY`；更新对应单测通过（`mvn -pl self-analyst-app -am '-Dtest=Summary*Test,DesktopSummary*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test`）
- [x] 3.2 更新 `ClosedSummaryHistory.java` 及桌面 UI 中英文文案/测试（如存在小时修复提示文案）：下级依赖诊断收敛为 `DAY → HALF_DAY` 单层，`HALF_DAY` 直接展示自身状态与可修复目标；运行桌面摘要与修复相关 Java/Node 测试通过（`mvn -pl self-analyst-app -am '-Dtest=ClosedSummary*Test,SummaryRepair*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test`）
- [x] 3.3 更新 `DocumentDataSources.java`：导出 `wiki` 数据源时使用 `WikiLevel.parseActive` 校验 `level`，对 `HOUR`/`BIWEEK` 返回明确错误，并补充测试验证（`mvn -pl self-analyst-app -am '-Dtest=Document*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test`）

## 4. 个人本体投影收口到 `DAY` 级

- [x] 4.1 更新 `WikiStore.ontologySnapshot(int limit)` 与 `OntologySources.java`：仅查询并投影当前统计/日历版本中的 `DAY` 级 `SUMMARIZED` Wiki 条目任务片段，不再投影 `HALF_DAY`、`WEEK`、`MONTH` 或已退役层级；保留既有隐私过滤、证据命名空间、有界截断和手工实体/偏好规则语义
- [x] 4.2 更新 `OntologySourcesTest.java` 及相关本体集成测试，验证 `HALF_DAY`/`DAY`/`WEEK` 共存时仅投影 `DAY`、已删历史 `HOUR` 决策被安全忽略且手工项目与偏好规则完整保留（`mvn -pl self-analyst-app,self-analyst-ontology -am '-Dtest=Ontology*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test`）

## 5. 全量验证、规格同步与文档更新

- [x] 5.1 运行跨模块全量测试 `mvn test`（含所有 JUnit 5 与桌面 UI Node 测试），确认全部通过且无回归
- [x] 5.2 运行 `openspec validate prune-wiki-summary-levels --strict` 确认 OpenSpec 严格校验通过，并按流程同步 5 份增量规格至 `openspec/specs/` 对应主规格
- [x] 5.3 检查并同步更新 `README.md`（保持纯英文）、`README.zh-CN.md`（简体中文）及 `docs/` 下涉及 Wiki 层级或本体投影粒度的说明文档，核对完整 `git diff` 无中英文混写
