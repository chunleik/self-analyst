## Why

当前「AI 智能整理」在启动生成澄清问题时，若本地只存在少量无关或占位性的已有项目（例如 `test1`），模型因缺乏已有项目背景且未被引导先从活动内容提炼项目名，倾向于在每个问题里强行追问“这批活动是否是 `test1` 的一部分”并把无关的 `test1` 硬塞进候选选项，导致提问脱离实际工作语境。用户期望的整理体验是：**先基于活动线索推测出合理的项目名称，再围绕推测出的项目名提供清晰贴合的候选选项**。

## What Changes

本次为**行为细化与体验优化**（不改变底层存储格式、Agent 只读本体工具及确认提交原子性）：

- **先推测项目名称，再提供贴合候选**：
  - 在启动澄清（`/clarify/start`）上下文中为已有项目补充紧凑只读背景（`description` 与最多 2 条已关联样例活动标题），让模型能准确判断某个已有项目是否真正与当前活动相关。
  - 在启动 Prompt 中明确两步生成规则：
    1. **先推测项目名称**：基于每组待整理活动的标题、摘要和应用线索，先提炼最贴切、简洁、可读的候选工作项目名（输出在问题结构 `inferredProject` 字段中）；
    2. **再提供语义相关的候选选项**：围绕推测项目名给出 2～4 个清晰可点选的候选（如推荐项目名、备选命名/粒度拆分方案、或日常杂务/暂不归类）；仅当某个已有项目在名称、描述、别名或已关联样例活动上与当前组**存在明确语义关联**时才将其纳入候选，严禁将语义无关或占位性的已有项目硬塞进问题或选项。
- **在问题卡片中显式呈现推测项目名**：
  - 后端 `QuestionView` 增量扩展可选字段 `inferredProject`（同样经服务端展示清洗，不暴露 `A1`/`P1` 编号，且绝不自动写入本地库）。
  - 前端在问题卡片头部展示「推测项目：{name}」提示标签（若有），下方紧跟自然语言提问、涉及记录预览与候选选项按钮，用户点选或补充说明后仍须经预览卡显式确认才会原子提交。

## Capabilities

### New Capabilities
- （无）

### Modified Capabilities
- `personal-ontology`: 细化 `SPEC-ONTO-015`（会话澄清整理与草案原子提交）——增加“生成澄清问题前须先基于待整理活动线索推测合理项目名称，再据此提供语义相关的候选选项，且不将语义无关的已有项目强行塞入问题或选项”的行为契约。

## Impact

- 后端服务：`self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java`
- 前端与样式/词条：`self-analyst-app/src/main/resources/desktop-ui/ontology.js`、`ontology.css`、`locales/zh.json`、`locales/en.json`
- 测试：`self-analyst-app/src/test/java/com/selfanalyst/ontology/OntologyClarificationServiceTest.java`、`self-analyst-app/src/test/js/ontology.test.mjs`、`ontology-style.test.mjs`
- 规格与文档：`openspec/specs/personal-ontology/spec.md`、`docs/personal-ontology.md`
- 存储与路由：无破坏性变更，`QuestionView` 仅增量新增可选 `inferredProject` 字段，不改 `ontology.db` 结构或 Agent 只读工具。
