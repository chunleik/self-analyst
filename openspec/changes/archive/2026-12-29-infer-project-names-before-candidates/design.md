## Context

背景与实测现象见 [proposal.md](proposal.md)。当前 `OntologyClarificationService.buildStartPrompt(...)` 在向模型提供 `Existing projects` 时只传了 `id`、`name` 与 `aliases`（未包含已有项目的 `description` 与 `sampleActivities`），且提示词仅要求“压缩为 1 到 4 个澄清问题”，未指导模型先从活动线索推测具体项目名并过滤语义无关的已有项目，导致模型在仅有少量测试占位项目（如 `test1`）时反复追问“是否是 `test1` 的一部分”。

## Goals / Non-Goals

**Goals:**
- 让模型在启动阶段就能看到已有项目的紧凑背景（描述 + 最多 2 条已关联活动标题样例），从而准确判断语义相关性，避免把无关已有项目硬塞进问题和候选。
- 将启动阶段的提示词与问题结构升级为「先推测项目名称 → 再提供 2～4 个贴合候选」的两步范式，并在问题卡片显式呈现推测出的项目名称（`inferredProject`）。
- 严格保持单次启动 Prompt 的紧凑体积与零自动写入边界。

**Non-Goals:**
- 不增加第二次启动 LLM 调用（仍保持单次 `/clarify/start` 模型往返，避免耗时翻倍）。
- 不自动删除、重命名或修改本地已有项目（如 `test1`）。
- 不改动底层 `OntologyStore` 或 Agent 只读工具。

## Decisions

### 1. 启动 Prompt 中附带已有项目的紧凑背景元信息
- **决策**：在 `formatPromptProjects(projects, idIndex, projectSamples, includeContext)` 中，启动阶段为每个候选项目附加：
  - `description`（仅非空时输出，截断至 100 字符）；
  - `sampleActivities`（仅非空时输出，最多取前 2 条关联活动标题，每条截断至 60 字符）。
  - 草案生成阶段（`buildProposalPrompt`）不需要重复发送项目样例，保持最小体量。
- **理由**：仅增加极少字符（每个真实项目几十到一百余字符），却能让模型一眼分辨 `test1` 与“元模型/ODES/SKOS/PROV”毫无关系，从根源消除盲目硬套。
- **替代方案**：在后端做硬编码词面相似度过滤已有项目。否决原因：英文缩写、中英混用和语义别名难以靠简单词面匹配判断，把极简事实交给模型判断更准确且不漏掉真正相关的已有项目。

### 2. 「先推测项目名称，再提供候选」单次结构化输出与前端呈现
- **决策**：
  - 在 `buildStartPrompt` 中明确两步生成指令：
    1. 先从每组聚类的待整理活动标题、摘要与应用线索中提炼最贴切、具体、简短的项目名称，写入 `inferredProject`（若是明显日常杂务/非项目组则留空）；
    2. 围绕该推测项目名提出自然语言确认问题，并给出 2～4 个清晰可点选的候选选项（例如：采用推测项目名新建、采用更细或更宽的备选项目名/拆分方式、语义确实相关的已有项目、或折叠为日常杂务/暂不归类）。明确禁止把与当前组语义无关或占位性的已有项目强行写入 `prompt` 或 `options`。
  - 后端扩展 `InternalQuestion` 与 `QuestionView`，新增可选字段 `String inferredProject`（经 `sanitizeDisplayText` 清洗并限制 ≤ 80 字符，缺省为空字符串，向后兼容既有测试桩 JSON）。
  - 在 `buildQaPairs`（传给 `buildProposalPrompt`）中一并带上 `inferredProject`（非空时），确保用户选中推荐项后，最终草案能准确沿用该推测项目名创建或归类。
  - 前端 `ontology.js`：当 `q.inferredProject` 非空时，在问题卡片顶部（分类旁或正下方）展示紧凑徽章 `.knowledge-inferred-badge`（文案 `ontology.clarify.inferredProject`：`推测项目：{name}` / `Suggested project: {name}`）。
- **理由**：单次 LLM 调用内先填 `inferredProject` 再生成 `prompt` 与 `options`，天然发挥自回归先推测再出候选的优势，同时不增加额外延迟；前端明确标出推测项目名，用户一眼就能看懂 AI 猜的项目名并直接从候选里点选或改名。
- **替代方案**：拆成“第一步先调一次模型只推测项目名 → 第二步再调一次模型生成候选问题”两次串行 HTTP 调用。否决原因：会让点击「开始整理」后的等待时间翻倍，在单次 JSON Schema 中按字段顺序先输出 `inferredProject` 再输出 `prompt`/`options` 即可达到同等先推测后出候选的效果。

## Risks / Trade-offs

- **[已有项目本身没有描述且关联活动为 0 时，模型仍缺乏其语义信息] → Mitigation**：Prompt 明确规定“若某已有项目既无描述/别名/关联活动线索，又与当前活动名称无明显语义关联，不要强行将其作为候选，优先基于活动内容推测新项目名”。
- **[`inferredProject` 字段可能被旧桩或偶发模型响应省略] → Mitigation**：服务端将其视为可选字段（缺省为 `""`），前端仅在非空时渲染推测项目徽章，完全兼容旧响应。
