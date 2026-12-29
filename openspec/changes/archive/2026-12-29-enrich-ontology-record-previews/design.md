## Context

动机与问题背景见 `proposal.md - Why`。当前个人知识「AI 智能整理」的数据与渲染链路如下：

- **来源投影（`OntologySources` + `OntologyService`）**：`DAY` 级 Wiki `TaskSegment` 投影为 `WorkspaceActivity` 时，已完整携带隐私过滤与脱敏后的 `title`（≤300 字符）、`description`（即 `task.summary()`，Wiki 生成上限 500 字符）、`start`/`end` 摘要周期、`apps` 列表及 `evidence`（最多 12 条 `Evidence(ref, text, available)`，其 `text` 形如 `App — 窗口标题`）。
- **澄清会话与草案接口（`OntologyClarificationService`）**：`ActivitySnippet` 当前仅含 `(id, title, start, end, apps)`，`toSnippet` 丢弃了 `description` 与 `evidence`；同时 `buildFreeTextPrompt` 的 `affectedActivities` 也只发送了 `title` 与 `apps`。
- **桌面前端（`desktop-ui/ontology.js` / `ontology.css`）**：高置信度自动推断预览与整理方案预览卡调用 `renderActivityDetailList`（其中 `description` 截断为 140 字符且未渲染 `evidence`），而澄清问题卡的「查看涉及的 N 条记录」、待整理概览预览及暂留记录预览仍退化为仅渲染 `<li>title</li>`。

## Goals / Non-Goals

**Goals:**
- 在不改变数据库 schema、不放宽隐私边界、不增加模型调用次数的前提下，让「知识」页全部活动记录预览都能直观呈现足以支撑归类判断的具体内容（标题、摘要日期、关联应用、充分摘要正文与可用标题事实线索）。
- 让用户在澄清问题卡下提交追问时，模型也能依据同一份本地事实上下文（含日期、摘要与线索）准确解答记录细节。
- 保持响应载荷、提示词长度与界面高度有界，维持纯文本 XSS 安全渲染、主题变量约束与中英文完整翻译。

**Non-Goals:**
- 不新增 UIA 正文、截图、OCR 或普通文件正文采集，也不跳过 `WikiPrivacyPolicy` 过滤。
- 不修改 `ontology.db` 存储格式、预聚类键策略（`clusterPendingActivities`）或批次提交/撤销协议。
- 不在「知识」页重新引入旧版双栏目录或活动详情弹窗。

## Decisions

### 1. 扩展 `ActivitySnippet` 为有界摘要 + 可用线索文本列表
- **决策**：将 `OntologyClarificationService.ActivitySnippet` 扩展为 `(id, title, description, start, end, apps, evidence)`，保留既有 5 参重载保证 Java 调用方兼容。
  - `description` 取 `clip(a.description(), 500)`（对齐 `WikiSummarizer` 对 `taskSegments[].summary` 的 500 字符上限）；
  - `evidence` 为 `List<String>`，由 `toSnippet` 从 `a.evidence()` 中仅提取 `available && !text.isBlank()` 的条目，经 `clip(text, 160)` 去重后截断至 `MAX_SNIPPET_EVIDENCE = 5` 条；不可用或已过滤条目绝不填充占位文本或伪造内容。
- **备选方案**：在 `ActivitySnippet` 直接嵌套完整 `List<Ontology.Evidence>`（含 `ref` 与 `available=false` 条目）。否决原因：预览界面不需要展示内部 `wiki:...` 引用路径或不可用空条目，直接传紧凑脱敏文本列表更小、更清晰；同时前端工具函数统一兼容字符串数组（`ActivitySnippet`）与 `{ text, available }` 对象数组（`WorkspaceActivity`），无需改动 `self-analyst-ontology` 核心类型。

### 2. 单题追问提示词补充本地活动细节
- **决策**：在 `OntologyClarificationService.buildFreeTextPrompt()` 构造 `affectedActivities`（已有上限 `MAX_PREVIEW_SAMPLES = 12`）时，为每条样例补充 `date`（`start` 的 UTC 日期）、非空 `summary`（`clip(a.description(), 300)`）以及最多 4 条可用线索 `evidence`（每条最多 120 字符）。
- **备选方案**：仅修改前端预览而不改追问提示词。否决原因：当记录较多或用户进一步追问“这几条记录里具体哪些和某项目有关”时，模型若看不到 `description` 与 `evidence` 仍会被迫回答“缺少详细信息”或仅凭标题泛泛作答。

### 3. 全页面复用增强后的 `renderActivityDetailList` 与问题预览展开态策略
- **决策**：
  - 增强 `renderActivityDetailList(items, totalCount, matchedById, options)`：
    - 保留标题、日期、应用（最多展示 4 个，避免多应用记录信息丢失）与高置信度命中词标签；
    - 摘要正文展示上限从 140 字符提升至 500 字符（仅当与标题规范化文本不同时显示）；
    - 新增可用线索区：过滤掉与标题或摘要完全重复的条目后，每条记录展示最多 4 条紧凑线索（纯文本渲染），若 `item.evidence` 中存在更多可用去重线索则附带「另有 N 条线索」提示；
    - 通过可选 `options.moreKey` 区分未展开条数文案：整理草案与高置信度确认保留「还有 N 条记录未展开（确认时将一并处理）」（`ontology.preview.moreCount`），澄清问题、待整理概览与暂留预览使用中性文案「还有 N 条记录未展开」（`ontology.preview.morePlain`）。
  - 将澄清问题卡、待整理概览预览、暂留记录预览全部切换为复用 `renderActivityDetailList`。
  - 澄清问题卡 `<details class="knowledge-q-preview">` 的展开状态按 `q.id` 缓存在 `knowledge.organizer.previewExpanded` 中，避免用户提交追问或 `busy` 状态切换触发重绘时面板被重置折叠；对**当前未作答问题**且涉及记录数 `<= 3` 时默认展开，使类似 1～3 条记录的场景无需额外点击即可直接看到具体内容，而超过 3 条或已作答历史问题默认保持折叠以防挤压候选选项视野。
- **备选方案**：
  - 全部问题预览一律默认折叠 → 用户在 1～2 条记录的问题下仍需每题手动点开一次；
  - 全部问题预览一律默认展开 → 当某个簇展开后有 12 条样例时，选项按钮会被顶出首屏。因此按「当前未作答且 `<= 3` 条默认展开、其余默认折叠并记忆用户手动切换」做折中。

## Risks / Trade-offs

- **[Risk] 单条记录同时包含较长摘要与多条窗口标题线索时，问题卡片垂直高度增加** → **Mitigation**：明细列表沿用 `max-height` 纵向滚动容器，单条线索采用紧凑字号与换行约束（`overflow-wrap: anywhere`），且超过 3 条记录的澄清问题默认折叠按需展开。
- **[Risk] 原始窗口标题可能包含特殊 HTML 字符或超长 URL/路径** → **Mitigation**：服务端按 160 字符有界裁剪并复用 `WikiPrivacyPolicy` 脱敏结果；前端所有字段一律通过 `knowledgeNode`（`textContent`）写入 DOM，严禁 `innerHTML`，并通过 Node XSS 测试兜底。
- **[Risk] 新增 CSS 类名或 i18n 键遗漏导致样式或双语校验失败** → **Mitigation**：所有新增 `knowledge-*` 类名均使用 `styles.css` 主题变量并在 `ontology.css` 定义规则，新增文案同步写入 `locales/zh.json` 与 `locales/en.json`，由 `ontology-style.test.mjs` 与 `ontology.test.mjs` 自动校验。
