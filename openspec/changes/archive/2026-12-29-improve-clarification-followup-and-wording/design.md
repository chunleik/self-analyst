## Context

背景与实测现象见 [proposal.md](proposal.md)。当前 `OntologyClarificationService.answer(...)` 对自由文本（`freeText` 非空）不做任何意图判断，直接将其写入 `session.answers` 并推进 `stepIndex`；同时 `buildStartPrompt` 引入的 `A1..A30` / `P1..PN` 内部短编号被模型抄入了面向用户的问题正文和选项标题。

## Goals / Non-Goals

**Goals:**
- 允许用户在任意澄清问题下通过底部输入框直接追问（如询问某已有项目的来历/关联记录），由模型基于本地事实原地回复且停留在当前题，不丢失选项与进度。
- 仅在用户给出明确归类决定（或点击预设选项）时记录本题回答并推进。
- 通过 Prompt 强约束 + 服务端安全清洗双保险，彻底消除展示文案中的 `A1..A30` / `P1..PN` 内部映射编号。

**Non-Goals:**
- 不改变「点击预设选项零延迟直接推进」的快捷体验。
- 不把澄清追问记录持久化到 `ChatSessionStore` 或 `ontology.db`（仍为内存短期澄清会话）。
- 不新增单独 HTTP 路由，复用 `POST /desktop/ontology/clarify/{sessionId}/answer`。

## Decisions

### 1. 自由文本意图分流（`followup` vs `answer`）与每题有界追问线程
- **决策**：
  - 在 `Session` 启动时，除了 `promptProjects`，额外为每个候选项目收集最多 3 条本地已关联活动标题样例（来自同一份 `ws.activities()`，纯只读、有界），连同项目的 `name`、`description`、`aliases`、`source`、`activityCount`、`dayCount` 存入会话只读上下文，供追问回复时作为事实依据。
  - 在 `OntologyClarificationService` 中新增 `FollowUpView(String userText, String assistantReply)`，并在 `QuestionView` 中增加 `List<FollowUpView> followUps`（默认空列表，向后兼容）。每题最多保留 `MAX_FOLLOWUPS_PER_QUESTION = 6` 轮追问。
  - `answer(sessionId, questionId, optionKey, freeText)` 行为分流：
    - **预设选项**（`freeText` 为空）：与现行逻辑一致，直接写入 `session.answers` 并推进，不额外调用模型。
    - **自由文本**（`freeText` 非空）：先调用 `callWithOneRetry("reply", buildFreeTextPrompt(...), ...)` 请求模型返回严格 JSON `{"intent":"followup"|"answer","reply":"...","answerSummary":"..."}`：
      - 当 `intent == "followup"`：将 `(freeText, sanitizedReply)` 追加到当前题的 `followUps`，**不写入 `session.answers`、不截断后续已答记录、不推进 `stepIndex`**，立即返回更新后的 `SessionView`。
      - 当 `intent == "answer"`：将 `AnswerView(qId, "", sanitizedSummaryOrFreeText, freeText)` 写入 `session.answers`（按既有重选规则清理该题之后的回答与旧 `proposal`）并推进；若全部题目已答完，继续生成 `PreparedProposal`。
  - 前端 `ontology.js`：
    - 在每个问题卡片中渲染 `q.followUps`（用户追问气泡 + 助手解释卡片，紧跟在涉及记录预览下方、预设选项上方），让用户看完回复可直接点击选项或继续输入。
    - 当 `submitClarificationAnswer` 返回结果中目标题的 `followUps` 增长且 `answers` 未推进时，保持 `revisitIndex` 不变（即便在「重选」第 1 题时追问，也稳稳停留在第 1 题）。
    - 更新输入框占位提示（如 `有疑问可直接追问，或直接说明你的归类想法…` / `Ask a question or type how you want these grouped…`）。
- **理由**：对用户而言底部只有一个自然的输入框，无需学习“追问按钮 vs 回答按钮”两种模式；点击预设选项仍然零额外延迟；所有追问回复严格锚定在本地已知元信息上，不虚构项目背景。
- **替代方案**：把底部输入框拆成“提问”和“自定义回答”两个按钮。否决原因：增加操作心智负担，且用户本能就是直接打字回车。

### 2. Prompt 约束 + 服务端确定性清洗双保险隐藏 `A1 / P1`
- **决策**：
  - 在 `buildStartPrompt` 与 `buildFreeTextPrompt` 中明确声明：`A1..A30`、`P1..PN` 仅用于 JSON 的 ID 字段（`activityIds`、`projectId`、`activityId`），**严禁**出现在 `category`、`prompt`、`options[].title`、`options[].description`、`reply`、`answerSummary` 等展示文本中；已有项目必须直接写可读项目名，活动集合用主题概括和数量描述即可。
  - 在服务端新增确定性清洗方法 `sanitizeDisplayText(String text, IdIndex idIndex, Map<String, WorkspaceProject> projectsById)`，对上述所有展示字段生效：
    1. 清除括号包裹的内部编号列表或单编号注释，例如 `（A1、A3、A4）`、`(A1, A3)`、`（P1）`、`(P1)`（仅当括号内全部由已知会话短编号 `A1..A30` / `P1..PN` 及分隔符组成时才移除，绝不误删正常括号说明）。
    2. 对剩余独立出现的已知项目短编号（带非 ASCII 字母数字边界，且不与真实项目名同名），替换为对应 `project.name()`（例如 `全部归入 P1` → `全部归入 test1`）。
    3. 折叠因清理产生的多余空白或重复项目名（如 `test1 test1`），并保留原意与合法长度上限。
- **理由**：仅靠 Prompt 约束无法保证小模型 100% 遵守；加上基于当前会话已知短编号白名单的确定性后置清洗，既能彻底兜底又不会误伤真实文本（如 `A100`、`P2P`、`API`）。
- **替代方案**：放弃短编号，改回在 Prompt 中传完整 SHA-256 ID。否决原因：会导致单次 Prompt 体积回涨并重现 45s+ 超时问题。

## Risks / Trade-offs

- **[自由文本每次提交都会多一次轻量模型判定调用] → Mitigation**：只有用户手动输入自由文本时触发（点击预设选项零额外调用），且 `buildFreeTextPrompt` 仅包含当前题与少量项目元信息，体积小、响应快，并复用既有 120s 超时与精准错误分类。
- **[模型误判极短自由文本的意图] → Mitigation**：在 Prompt 中给出清晰示例（带问号/“是什么/有哪些/为什么/解释一下”等一律判 `followup`；明确指示“归入/新建/折叠/跳过/都算杂务”等判 `answer`）；即便偶发判错，用户仍可通过「重选」或再发一句纠正。
