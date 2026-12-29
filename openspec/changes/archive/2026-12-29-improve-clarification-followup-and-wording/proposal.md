## Why

实测桌面「知识」主工作区的「AI 智能整理」时发现两处直接影响理解与操作的体验缺陷：
1. 用户在底部输入框提出追问（例如 `"test1 (P1) 是什么"`）时，后端未调用模型理解与回复，而是直接将该句当作当前题目的最终答案并跳过本题进入下一题，导致用户无法在作答前先弄清已有项目或活动背景。
2. 仅用于模型 JSON 映射的内部短编号（`A1..A30`、`P1..PN`）外露到界面给用户看的问题标题和选项按钮中（如 `以下……活动（A1、A3、A4……）是否整体归入项目 test1 (P1)？`、`全部归入 P1`），语义生硬且造成理解干扰。

## What Changes

本次为**行为修改与体验优化**（不改变底层存储格式、Agent 只读本体工具及确认提交原子性）：

- **自由文本支持中途追问与原地解释（不跳题）**：
  - 点击预设选项仍直接作为当前题回答并推进，不额外调用模型。
  - 提交自由文本时，服务端经当前模型结合本地项目元信息（名称、描述、别名、来源、关联条数与少量样例活动标题）、当前问题涉及的活动及会话上下文判定用户意图：
    - 若为**追问/求证**（`intent = "followup"`）：模型基于本地已知事实在当前题内原地回复解释（不虚构不存在的项目信息），保留本题选项并停留在当前题，不推进题号；
    - 若为**归类决定**（`intent = "answer"`）：记录本题回答并推进至下一题（答完最后一题后继续生成整理方案草案）。
  - 前端在当前问题卡片内联渲染追问对话气泡，保留选项与底部输入框以便用户看完解释后直接点选或继续作答；在「重选」某前序题期间发起追问时也保持停留在所重选题目。
- **隐藏展示文案中的内部短编号（Prompt 约束 + 服务端清洗双保险）**：
  - 在启动与追问 Prompt 中明确要求短编号（`A1..A30`、`P1..PN`、`new:*`）仅用于 JSON ID 字段，严禁出现在面向用户的 `category`、`prompt`、`options[].title`、`options[].description` 与 `reply` 文案中。
  - 在服务端对面向用户的展示字段做安全后置清洗：剥离括号内的内部活动/项目编号列表，将残留的独立项目短编号（如 `P1`）替换为对应可读项目名（避免误伤正常英文缩写或与短编号同名的真实项目）。

## Capabilities

### New Capabilities
- （无）

### Modified Capabilities
- `personal-ontology`: 细化 `SPEC-ONTO-015`（会话澄清整理与草案原子提交）——增加“自由文本追问原地解答且不跳过当前题”以及“面向用户的澄清问题、选项与回复不得暴露内部短编号”的行为契约。

## Impact

- 后端服务：`self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java`
- 前端与样式/词条：`self-analyst-app/src/main/resources/desktop-ui/ontology.js`、`ontology.css`、`locales/zh.json`、`locales/en.json`
- 测试：`self-analyst-app/src/test/java/com/selfanalyst/ontology/OntologyClarificationServiceTest.java`、`DesktopOntologyHttpTest.java`、`self-analyst-app/src/test/js/ontology.test.mjs`、`ontology-style.test.mjs`
- 规格与文档：`openspec/specs/personal-ontology/spec.md`、`docs/personal-ontology.md`
- 存储与路由：复用现有 `/desktop/ontology/clarify/{sessionId}/answer` 端点（响应 `QuestionView` 增量扩展 `followUps` 字段，向后兼容），不改 `ontology.db` 结构或 Agent 只读工具。
