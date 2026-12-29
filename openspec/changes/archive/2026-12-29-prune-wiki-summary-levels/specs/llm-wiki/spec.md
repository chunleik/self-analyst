## ADDED Requirements

### Requirement: SPEC-WIKI-PRUNE-001 退役层级原子迁移与跨存储彻底清理
系统升级打开既有 schema v5 的 `llm-wiki.db` 时，MUST 先原子生成并通过完整性与数据一致性校验的预迁移备份 `llm-wiki.db.before-level-prune-v6.bak`；备份失败或校验不通过时 MUST 中止迁移并保持原数据库完好。

备份校验通过后，系统 SHALL 在单事务内将 `llm-wiki.db` 升级至 schema v6：记录待清理 `HOUR` 与 `BIWEEK` 周期的生成标识，彻底删除 `wiki_entries` 与 `wiki_semantic_documents` 中 `level` 为 `HOUR` 或 `BIWEEK` 的记录，清理指向已删除条目的未提交修复草稿与修复后续项，并完整保留不可变修复审计记录（用户陈述与修订审计表）；事务提交后 SHALL 执行存储整理以回收磁盘空间。

系统 SHALL 对关联派生存储执行崩溃安全且幂等的退役层级清理：清理 `wiki-generation.db` 中对应已删 `HOUR`/`BIWEEK` 周期的检查点、运行与周期记录而不影响活跃层级账本；从语义向量索引中删除 `level` 为 `HOUR` 或 `BIWEEK` 的文档；清理本机事件投影中的旧 `wiki-hourly_{hostname}` 时间线桶与事件。若跨存储清理中途进程中断，下次启动 SHALL 自动补完剩余清理而不重复损坏数据。

#### Scenario: 从 v5 升级并生成校验备份与彻底清理
- **WHEN** 既有 v5 `llm-wiki.db` 包含历史 `HOUR`、`BIWEEK`、`HALF_DAY`、`DAY`、`WEEK`、`MONTH` 条目及语义文档元数据并由新版本打开
- **THEN** 系统先原子生成校验通过的 `llm-wiki.db.before-level-prune-v6.bak`，随后在升级至 v6 时删除全部 `HOUR` 与 `BIWEEK` 条目、对应语义文档元数据及孤立修复草稿，保留全部 `HALF_DAY`/`DAY`/`WEEK`/`MONTH` 条目和不可变修复审计记录，并回收数据库空闲空间

#### Scenario: 备份校验失败时保护原库
- **WHEN** 预迁移备份目录已存在损坏或与当前 v5 主库不一致的 `llm-wiki.db.before-level-prune-v6.bak`
- **THEN** 迁移拒绝继续，原 v5 `llm-wiki.db` 不被改写

#### Scenario: 跨存储清理中途崩溃后重启恢复
- **WHEN** `llm-wiki.db` 已提交升级至 v6，但在清理 `wiki-generation.db`、语义向量索引或 `wiki-hourly_{hostname}` 桶前进程异常退出，随后重新启动
- **THEN** 重启后自动幂等补完剩余的退役层级检查点、向量索引文档与旧时间线桶清理，活跃层级的生成账本与摘要保持不变

## MODIFIED Requirements

### Requirement: SPEC-WIKI-GOAL-001..008 多级摘要与检索目标
系统 SHALL 支持 HALF_DAY、DAY、WEEK 和 MONTH 四个活跃摘要层级，并默认永久保存已生成摘要；不再生成或检索已退役的 HOUR 和 BIWEEK 层级。
HALF_DAY SHALL 从原始窗口、AFK 和内容标题事实生成；DAY 及以上 SHALL 从已完成的下级摘要生成。
Agent SHALL 能按时间范围查询摘要；可选语义检索 SHALL 能按模糊主题检索摘要与任务片段。后台发现和补算 MUST NOT 阻塞应用启动。LLM 不可用时 MUST 保留可重试状态，不写规则兜底伪摘要。Wiki 数据 MUST NOT 长期保存完整 OCR/UIA 正文。

#### Scenario: 低层级生成
- **WHEN** 已结束半天具有可用标题事实
- **THEN** 系统从该半天范围的合并事件原始事实生成半天摘要

#### Scenario: 高层级生成
- **WHEN** 日、周或统计月的预期下级摘要全部完成
- **THEN** 系统只使用这些下级摘要生成汇总摘要，不重新读取屏幕正文

#### Scenario: LLM 不可用
- **WHEN** due entry 需要摘要但模型未配置或调用失败
- **THEN** entry 保持 FAILED/PENDING 可重试，不写低质量占位摘要

### Requirement: SPEC-WIKI-FLOW-001..004、SPEC-WIKI-GEN-001..009 层级输入依赖
HALF_DAY SHALL 直接聚合其时间范围内的合并事件原始事实，不依赖更细的摘要层级。DAY SHALL 只聚合该日已完成的 HALF_DAY。WEEK SHALL 只聚合该周 SUMMARIZED DAY；MONTH SHALL 聚合同一统计月 SUMMARIZED DAY。预期子时间块未全部达到 SUMMARIZED 或 SKIPPED 时，父级 SHALL 保持 PENDING。

#### Scenario: 半天等待小时
- **WHEN** 一个已结束半天达到处理条件且不存在任何小时摘要
- **THEN** 系统直接从该半天范围的合并事件投影构建事实并生成摘要，不再等待或查询已退役的小时层

#### Scenario: 日等待半天
- **WHEN** 同一天的两个半天尚未全部 SUMMARIZED 或 SKIPPED
- **THEN** DAY 保持 PENDING，不从原始事实拼接

#### Scenario: 父级等待依赖
- **WHEN** 周或统计月周期内任一预期子日不存在、PENDING 或 FAILED
- **THEN** 父级保持 PENDING，不生成不完整趋势摘要

### Requirement: SPEC-WIKI-TIME-001..012 时间边界
所有周期 SHALL 使用生成时系统默认时区，并保存 timezone、ISO-8601 instant period_start 和 period_end；start 为闭区间、end 为开区间。HALF_DAY SHALL 为统计日的 04:00 至 12:00 和 12:00 至次日 04:00；DAY SHALL 为本地 04:00 到次日 04:00。WEEK SHALL 使用周一 04:00 开始的 ISO 周；MONTH SHALL 使用月首 04:00 至下月首日 04:00 的日历月。半天、日、周、月的归属 SHALL 依据统计日开始日期确定，并按本地日历构造边界。当前未结束的周期 MUST NOT 生成。没有任何可用数据的已结束周期 MAY 标记 SKIPPED 并记录原因。

#### Scenario: 当前开放周期
- **WHEN** 时间块的 period_end 晚于当前时刻或请求范围结束
- **THEN** worker 不处理或提前入队该周期

#### Scenario: 自然月
- **WHEN** 构造 MONTH 周期
- **THEN** 起止边界为同一时区月首 04:00 到下月首日 04:00，不使用 30 天滚动窗口

#### Scenario: 后半天跨午夜
- **WHEN** 本地时间进入次日 00:00 但尚未到 04:00
- **THEN** 前一统计日的后半天及 DAY 仍未结束，不能提前生成

### Requirement: SPEC-WIKI-SRC-020 默认事实来源桶标识
HALF_DAY 和 DAY 的事实构建 SHALL 默认查询本机投影桶
`watcher-window_{hostname}`、`watcher-afk_{hostname}` 和 `watcher-content_{hostname}`。
当对应导入或外部兼容桶使用 `aw-watcher-window_*`、`aw-watcher-afk_*` 或 `aw-watcher-content_*` 时，
系统 SHALL 仍能把它们识别为同一来源种类。Wiki MUST NOT 把 `wiki-*` 时间线投影桶当作事实来源。

#### Scenario: 本产品默认窗口桶
- **WHEN** Wiki 为已结束半天构造事实且本机存在 `watcher-window_{hostname}` 投影
- **THEN** 窗口应用耗时、切换次数和标题样本来自该桶

#### Scenario: 导入窗口桶仍可识别
- **WHEN** 仅存在 `aw-watcher-window_{hostname}` 投影而无 `watcher-window_*` 桶
- **THEN** 系统仍从该导入桶读取窗口事实，不因前缀不是 `watcher-` 而跳过

### Requirement: SPEC-WIKI-WKR-001..023 Wiki worker 发现、处理与重试
wiki.enabled 且 store、Agent、AW 和内容持久化可用时，系统 SHALL 使用单线程后台 worker，且仅对 HALF_DAY、DAY、WEEK 和 MONTH 四个活跃层级执行发现、入队、处理与重试。启用 backfill
时启动阶段 SHALL 发现最近 7 天缺失周期；关闭 backfill 时首次轮次仍 SHALL 对账最近已结束半天，之后
持续发现新结束周期。发现 SHALL 幂等，不覆盖 SUMMARIZED。每轮默认最多处理一个 due entry，优先
低层级 PENDING，再处理到期 FAILED；父级只有依赖齐备时处理。失败 SHALL 增加 retry_count、保存受限
last_error，并按递增退避设置 next_retry_at。对账失败 MUST NOT 推进游标。关闭时 SHALL 等待正在提交
的事务完成后停止。

应用正常关闭（`shutdown`）中断正在进行的摘要生成调用时，worker MUST NOT 将该条目改写为 `FAILED`、
增加 `retry_count` 或设置退避延迟，而 SHALL 保持该条目原有状态与重试信息（例如 `PENDING` 保持
`PENDING`，既有 `FAILED` 保留原有错误与重试时间），同时保留已结算的调用预算与已完成检查点，以便
重启后立即恢复。非关闭原因引起的运行期中断仍 SHALL 按失败重试路径记录。

#### Scenario: 关闭历史 backfill
- **WHEN** wiki.backfill.enabled=false 且 worker 首次运行
- **THEN** 系统仍发现最近一个已结束半天，之后持续发现新结束周期，不补齐 7 天历史，也不入队 HOUR 或 BIWEEK

#### Scenario: 单条失败不阻塞队列
- **WHEN** 一个 entry 生成失败或父级依赖不完整
- **THEN** worker 记录失败/等待状态，并继续扫描其它可处理低层级或到期条目

#### Scenario: 对账失败
- **WHEN** 时间块发现过程中读取或写入失败
- **THEN** 发现游标不推进，下一轮重试同一窗口

#### Scenario: 正常关闭中断生成
- **WHEN** worker 正在处理一个 `PENDING` 条目且应用触发正常关闭中断进行中的模型请求
- **THEN** 该条目保持 `PENDING` 且 `retry_count` 为 0、`last_error` 与 `next_retry_at` 不被写入，同时已结算的调用预算保留

#### Scenario: 正常关闭中断已有失败条目的重试
- **WHEN** worker 正在重试一个既有 `FAILED` 条目且应用触发正常关闭中断进行中的模型请求
- **THEN** 该条目保持 `FAILED`、`retry_count` 不增加，且原有 `last_error` 与 `next_retry_at` 保持不变

### Requirement: SPEC-WIKI-TOL-001..012 时间范围查询工具
WikiTools SHALL 按 ISO start/end 和可选活跃 level（HALF_DAY、DAY、WEEK、MONTH）查询摘要；显式传入已退役的 HOUR、BIWEEK 或其他非法值时 SHALL 返回明确的结构化无效粒度错误。level 为空时 SHALL 按跨度选择粒度：不超过 2 天优先 HALF_DAY，2 到 14 天优先 DAY，14 到 60 天优先 WEEK，超过 60 天优先 MONTH。首选粒度缺失时 SHALL 报告缺失并 MAY 返回可用活跃降级粒度。结果 SHALL 包含 pending、failed、skipped 或缺失区间信息，MUST NOT 返回完整 OCR/UIA 原文。

#### Scenario: 自动粒度选择
- **WHEN** Agent 查询 30 天时间范围且未指定 level
- **THEN** 工具优先返回 WEEK 摘要，并说明任何未完成区间

#### Scenario: 短跨度自动选择半天
- **WHEN** Agent 查询 4 小时时间范围且未指定 level
- **THEN** 工具优先返回覆盖该范围的 HALF_DAY 摘要而不尝试查询已退役的 HOUR

#### Scenario: 显式传入退役粒度
- **WHEN** Agent 调用 queryWiki 或 semanticSearchWiki 并显式指定 `level=HOUR` 或 `level=BIWEEK`
- **THEN** 工具返回明确错误并提示有效粒度为 `HALF_DAY, DAY, WEEK, MONTH`

#### Scenario: 首选粒度缺失
- **WHEN** 首选层级没有摘要但其它活跃层级有数据
- **THEN** 工具返回缺失提示和可用降级结果，不声称完整覆盖

### Requirement: SPEC-WIKI-PROJ-010 Wiki 时间线投影桶
系统 MAY 把已完成摘要投影到本机时间线桶，权威仍是 `llm-wiki.db`。投影桶 ID SHALL 为
`wiki-halfday_{hostname}` 和 `wiki-daily_{hostname}`，client SHALL 为 `wiki`。
这些桶 MUST NOT 使用 `watcher-` 或 `aw-watcher-` 前缀。系统不再写入 `wiki-hourly_{hostname}`，并在同步启动时清理历史遗留的 `wiki-hourly_{hostname}` 桶及其事件。

#### Scenario: 小时摘要进入时间线桶
- **WHEN** 近七日存在 SUMMARIZED 的 HALF_DAY 和 DAY 条目且时间线投影启用，且本机仍遗留旧 `wiki-hourly_{hostname}` 桶
- **THEN** 系统仅写入 `wiki-halfday_{hostname}` 和 `wiki-daily_{hostname}`（事件含标题与摘要字段），不再写入并主动清理历史 `wiki-hourly_{hostname}` 桶及其事件

#### Scenario: Wiki 桶不是采集器
- **WHEN** 创建或更新 Wiki 时间线投影桶
- **THEN** bucket client 为 `wiki`，ID 不以 `watcher-` 开头

### Requirement: SPEC-WIKI-SRC-030 结构化活动标题事实
半天摘要与看板当前窗事实构建 SHALL 使用包含应用、标题、事实类型、来源事件引用及时间区间的结构化标题样本。窗口样本时长 SHALL 来自共享统计的有效区间；上下文样本 SHALL 与同应用、同系统窗口标题的有效窗口区间关联，无法关联时仅报告观察区间且 MUST NOT 将其时长计入活动总量。相同应用、标题及类型 SHALL 去重展示，同时保留总出现次数及有界的分离区间代表，不得把中间空隙描述为连续活动。未知标题 SHALL 不作为任务证据。

#### Scenario: 相同标题往返
- **WHEN** 活动顺序为 A、B、A
- **THEN** A 的标题只出现一次，出现次数和分离区间被保留，B 不被合并进 A 的时长

#### Scenario: AFK 与上下文重叠
- **WHEN** 上下文观察区间部分被 AFK 覆盖
- **THEN** 可关联上下文的活动区间只保留扣除 AFK 后的交集，且不与窗口指标重复累加

### Requirement: SPEC-WIKI-WKR-024 无活动周期本地完成
当周期存在事件，排除噪声后没有候选标题事实，且没有子摘要时，worker SHALL 不调用模型，也 MUST NOT 预留或消耗该周期的调用与 token 准入额度。采样预算未选中、但候选事实仍然存在时 MUST NOT 视为无活动。该条目 SHALL 以本地生成的无任务结果完成：summary 与 primaryTask 使用固定的无活动描述，任务片段为空，并保留完整本地指标与 sourceCoverage，使父层级聚合的活跃、AFK 和应用耗时总量不变。本地完成的条目 MUST NOT 生成语义检索文档，也 MUST NOT 阻塞其他条目的语义文档发现。完全没有事件的周期继续按既有规则标记为 SKIPPED。

#### Scenario: 只有 AFK 的小时
- **WHEN** 一个已结束半天（替代原小时成为最细叶子周期）的活跃秒数为零、AFK 覆盖整段周期且没有有效标题事实
- **THEN** 系统不发起模型请求，条目以本地无任务结果完成，AFK 秒数保留在该条目指标中

#### Scenario: 只有噪声的小时
- **WHEN** 一个已结束半天（替代原小时成为最细叶子周期）有活跃时长，但全部标题事实都是噪声
- **THEN** 系统不发起模型请求，条目以本地无任务结果完成，活跃秒数和应用耗时仍计入该条目指标

#### Scenario: 父层级聚合
- **WHEN** 日或周周期的子周期中包含本地完成的无活动条目
- **THEN** 父级将这些条目视为已完成依赖，聚合指标包含其本地指标，且不把固定无活动描述作为主题证据或子周期任务

#### Scenario: 不进入语义检索
- **WHEN** 本地完成的无活动条目早于其他尚未建立语义文档的已完成条目
- **THEN** 该条目不产生语义文档，后续已完成条目仍被发现并入队

### Requirement: SPEC-WIKI-GEN-026 最终主题排序与限量
新生成摘要的最终任务片段 SHALL 按本地权重降序排列：直接读取原始事件的层级（HALF_DAY）权重为主题成员事实的有效秒数之和（仅观察事实计为零），从子条目汇总的层级（DAY、WEEK、MONTH）权重为主题成员事实的有效秒数或数量（按对应上层输入规则）；权重相同时按确定性次序排列。叶子层（HALF_DAY）最终片段 MUST 至多包含 5 个主题片段加 1 个“其他零散活动”片段。不含 user_confirmed 的结果中，超出 5 个的主题 SHALL 在本地合并为“其他零散活动”片段：其证据引用取自被合并主题的代表引用且全部真实有效，置信度不高于被合并主题中的最低值，存在推断主题时类型为 inferred。该合并 MUST NOT 额外调用模型，被合并主题的成员事实 SHALL 仍可通过生成元数据追溯。primaryTask SHALL 取权重最高主题片段的标题；模型返回的 primaryTask 仍须满足结构和长度要求，但其叙述内容 MUST NOT 使响应失败。不含 user_confirmed 的整体 summary 超过 300 字符时，系统 SHALL 以按权重排列的主要主题标题在本地组合替代，不因此判定响应失败。

含 user_confirmed 的结果 SHALL 只组合已通过确认范围校验的完整任务描述；每组 MUST 至多 500 字符、16 个展示引用，组内所有确认成员的来源和完整描述 MUST 均被覆盖，不得仅引用其中一条却将其他成员标为已消费。最终仍 SHALL 遵守本层级既有主题上限，并按本地权重选取完整组；存在有效确认来源时 SHALL 至少保留一组用户确认主题。若全部主题无法在上限内表达，系统 MAY 不在最终文案中展开较低权重的完整组，但 SHALL 在本地生成元数据保留未入选卡片 ID、成员 ID 及可追溯陈述来源，原修订记录 MUST 保持不变。已选择的 user_confirmed 来源 MUST NOT 改标为 observed 或 inferred。此类整体 summary SHALL 由本地组合已通过校验的完整任务描述，至多 1200 字符；超出时 SHALL 选择完整描述，不截断或改写确认断言，也不使用模型新增成果。该分支不扩大主题数量上限，不额外调用模型。

#### Scenario: 长尾主题被合并
- **WHEN** 不含 user_confirmed 的半天最终主题卡片有 12 张
- **THEN** 输出 5 个按权重排序的主题片段和 1 个“其他零散活动”片段，后者的引用均来自被合并主题且可在本地追溯

#### Scenario: 主要任务反映有效时长
- **WHEN** 沟通类主题的成员事实有效秒数占半天活跃时长的多数，而浏览类主题拥有更多不同标题
- **THEN** 沟通类主题排在首位，primaryTask 等于该主题标题

#### Scenario: 被忽略的模型主要任务
- **WHEN** 模型返回的 primaryTask 含统计播报，但主题卡片与整体 summary 有效
- **THEN** 条目仍成为 SUMMARIZED，primaryTask 为权重最高的主题标题，不追加模型调用

#### Scenario: 主题数量不超过上限
- **WHEN** 不含 user_confirmed 的半天最终主题卡片不超过 5 张
- **THEN** 输出按权重排序的全部主题，不生成“其他零散活动”片段

#### Scenario: 过长整体摘要
- **WHEN** 模型返回的半天整体 summary 超过 300 字符但其余字段有效且不含 user_confirmed
- **THEN** 条目仍成为 SUMMARIZED，summary 为本地组合的主要主题描述，且不追加模型调用

#### Scenario: 父层级权重
- **WHEN** 周级摘要的主题来自多个子日的任务事实
- **THEN** 主题按子周期有效秒数和成员事实权重确定性排序

#### Scenario: 多条确认描述超过单片段边界
- **WHEN** 输入包含四个各 150 字符的有效用户确认任务，或超过 16 个不同确认来源
- **THEN** 本地采用多个有界完整组，不生成超过 500 字符或 16 个引用的片段，最终主题数量仍遵守当前层级上限

#### Scenario: 确认主题需要取舍
- **WHEN** 完整确认任务不能同时满足最终主题数量或整体 1200 字符上限
- **THEN** 保留按权重选择的完整确认组与其来源，未入选组的卡片 ID、成员 ID 与原陈述链可在本地追溯，不截断确认描述或产生新成果断言

#### Scenario: 模型只引用合并确认来源的一部分
- **WHEN** 模型将甲、乙两个不同确认任务列为同一主题成员，却只引用或描述甲任务
- **THEN** 该候选被拒绝，不把乙任务计为已覆盖，也不因甲任务的有效确认而放行

### Requirement: SPEC-WIKI-GEN-028 上层摘要抽象
不含 user_confirmed 的 DAY、WEEK 和 MONTH 新生成上层摘要 SHALL 用一句主线描述该周期；模型返回多句时，本地 MUST 只保留第一句，第一句为空时 SHALL 由保留的主题标题在本地组合一句。上层最终主题 MUST 不超过 3 个。不含 user_confirmed 的结果中，超出的主题 SHALL 在本地合并为“其余活动”，其描述不得逐条列出被合并的标题。每个子片段进入上层时 SHALL 带有该子周期的有效秒数，上层排序 MUST 使用这些秒数。作为叶子层直读事件的 HALF_DAY 摘要不受单句和 3 主题上层约束，适用 SPEC-WIKI-GEN-026 的叶子层规则。已有摘要 MUST NOT 因本次调整自动重算。

含 user_confirmed 的上层摘要 SHALL 保留被选中任务的用户自述类型和陈述来源链，并以已通过校验的完整任务描述在本地组合整体 summary，至多 1200 字符；该分支不适用单句截取，MUST NOT 因截取而截断确认断言，也 MUST NOT 使用模型新增推断。最终主题仍 SHALL 至多 3 个；确认描述组合或选择 SHALL 遵守 SPEC-WIKI-GEN-026 的长度、引用和未入选成员追溯要求。其余仅有自动标题证据的任务 SHALL 继续按既有 observed/inferred 规则校验，纯用户自述置信度 MUST 至多 medium。

#### Scenario: 半天不复述每个小时
- **WHEN** 一天的两个半天摘要合计包含 6 个不同主题且不含 user_confirmed（半天自身作为叶子层直读事件、不再聚合小时）
- **THEN** 日摘要最多 3 个主题加一条“其余活动”，主线不是这些半天标题的清单，半天自身沿用叶子层规则

#### Scenario: 用时决定上层顺序
- **WHEN** 一个子半天的有效秒数高于另一个子半天
- **THEN** 该半天的首个主题在日摘要排序中权重更高

#### Scenario: 上层摘要只保留一句
- **WHEN** 模型为不含 user_confirmed 的日摘要返回“上午处理订单模块。下午参加评审。”
- **THEN** 保存的日摘要为“上午处理订单模块。”，而叶子层半天摘要的多句文案保持不变

#### Scenario: 确认内容跨小时、半天和全天延续
- **WHEN** 全天或周摘要选取了含用户确认成果的已完成半天或日摘要
- **THEN** 整体文案仅在本地组合通过校验的完整任务描述，来源保持 user_confirmed 和原始陈述链，不改标为自动观测，不要求截成一句，也不接受新成果
