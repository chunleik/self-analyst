## Context

背景与实测证据见 [proposal.md](proposal.md)。当前 `OntologyClarificationService` 在单次 `/clarify/start` 中直接把最多 60 条活动的 73 字符 SHA-256 `activityId`、标题/摘要以及全部 `ws.projects()`（包含 31 条 100～300 字长期记忆长段落与 71 字符 `memory:<sha256>` ID）原样序列化为约 24,500+ 字符 JSON 发送给模型，且请求超时硬编码为 45 秒；`SelfAnalystAgent.PlainTask` 在 45 秒触发 `WikiSummaryPipeline.CallFailure(FailureKind.TIMEOUT, "WIKI_MODEL_TIMEOUT")` 后，`OntologyClarificationService.callWithOneRetry` 未区分 `CallFailure` 类型也未记日志，直接将其映射为 `ontology.clarify.llmUnavailable`。

## Goals / Non-Goals

**Goals:**
- 将单次澄清请求的输入/输出体量压缩到轻量紧凑范围，显著缩短模型首轮与方案生成耗时并降低 JSON ID 拼写错误率。
- 将澄清请求超时放宽至与摘要修复一致的合理上限（120 秒）。
- 精确区分超时、传输/HTTP 请求失败、额度耗尽、格式错误与真正未配置模型，补齐不含用户正文/Prompt 的安全告警日志。
- 在桌面内联整理面板的错误态提供原地「重试」按钮，提升失败恢复体验。

**Non-Goals:**
- 不修改 `OntologyStore` 数据格式、不修改 `OntologySources` 对 `memory.json` 的底层投影逻辑（不改变 Agent `searchOntology` / `inspectOntology` 的数据面）。
- 不引入流式 SSE 协议或新的 HTTP 端点，继续复用现有 `/desktop/ontology/clarify/*` 同步 JSON 协议。

## Decisions

### 1. 会话内短编号映射（`A1..A30`、`P1..PN`）与紧凑有界 Prompt
- **决策**：
  - 将单批待整理活动上限 `MAX_PENDING_ACTIVITIES` 从 60 收敛为 **30**，并按单条摘要紧凑截断（`title` ≤ 120 字符、`summary` ≤ 100 字符），单批整理完后用户可继续发起下一批。
  - 构造传给模型的 `Existing projects` 列表时，优先纳入全部手工项目（`source = "manual"`），仅纳入名称简洁的来源项目（例如 `source != "memory"` 或名称 ≤ 60 字符且上限 20 个，总计最多 30 个项目），不再把数十段 100～300 字的长期记忆口径说明整段塞入 `Existing projects`；项目 `aliases` 最多取前 8 条、每条 ≤ 40 字符。
  - 在 `Session` 内为本批次待整理活动和候选项目建立双向短编号表（`A1..A30` ↔ 真实 `activityId`，`P1..PN` ↔ 真实 `projectId`，避免与测试或业务中的小写短 ID 碰撞）。发送给模型的 Prompt 使用短编号；解析模型响应（`questions[].activityIds`、`preAssigned`、`assignments`、`dismissedActivityIds`、`aliasAdditions`）时，优先按白名单匹配真实 ID（及 `newProjects` 的 `clientKey`），未命中再通过短编号表还原真实 ID（兼容现有单元测试桩及偶发返回真实 ID 的模型输出）。
- **理由**：实测输入字符数可从 ~24,500 降至 ~3,500～5,000，且模型在 JSON 中只需输出 `"a1"` 而非 73 字符 SHA-256 哈希，输出 Token 减少 70%+、解析失败率大幅下降，同时完全保持服务端白名单与零虚构 ID 约束。
- **替代方案**：修改 `OntologySources` 彻底移除 `memory` 项目投影。否决原因：会同时影响 `searchOntology` / `inspectOntology` 等 Agent 只读查询契约，超出本次缺陷修复边界。

### 2. 超时放宽至 120 秒并基于 `WikiSummaryPipeline.CallFailure` 分类异常
- **决策**：
  - 将 `OntologyClarificationService.LLM_TIMEOUT` 从 `Duration.ofSeconds(45)` 调整为 `Duration.ofSeconds(120)`（与 `SummaryRepairChatService` 一致）。
  - 在 `callWithOneRetry` 捕获顺序中显式处理 `WikiSummaryPipeline.CallFailure`：
    - `GLOBAL_BUDGET` / `PERIOD_BUDGET` → `503 ontology.clarify.budgetExceeded`
    - `TIMEOUT` → `504 ontology.clarify.timeout`
    - `CONFIGURATION` → 若为明确鉴权/模型未就绪（或 `LlmUnavailableException`）按配置不可用或请求失败准确归类；这里对 `CONFIGURATION` 映射到 `503 ontology.clarify.requestFailed`（或保留 `llmUnavailable` 仅用于真正未配置/`LlmUnavailableException`），对 `TRANSPORT` / `INTERRUPTED` / 其他未知 `RuntimeException` 映射到 `503 ontology.clarify.requestFailed`。
  - 每次失败仅记录安全告警日志（例如 `log.warn("Ontology clarification failed: stage={}, kind={}, code={}", ...)`），严禁打印 prompt、模型原始输出或任何用户标题/正文。
- **理由**：让状态栏 `● LLM` 绿色与澄清报错不再自相矛盾，用户和开发者都能立即分辨“未配置”“超时”和“网络/接口错误”。
- **替代方案**：把底层 SDK 异常消息直接透传到前端。否决原因：SDK 消息可能夹带上游响应体或路径，违反项目隐私与安全日志约定。

### 3. 内联整理面板出错时提供原地「重试」入口
- **决策**：在 `ontology.js` 的内联 `.knowledge-organizer` 面板出现错误且不处于 `busy` 状态时：
  - 若尚未成功创建 `session`（`/clarify/start` 超时或失败），在错误提示下方显示「重试」按钮（`ontology.clarify.retry`），点击直接重新触发 `startClarification()`；
  - 若已有 `session` 但在回答或提交阶段失败，保留当前问答进度和错误提示，用户可直接重新点击选项/重发自由文本/重新点击应用，无需从头再来。
  - 在 `locales/zh.json` 与 `locales/en.json` 中同步新增 `ontology.clarify.timeout`、`ontology.clarify.requestFailed`、`ontology.clarify.retry`。
- **理由**：避免用户遇到偶发网络抖动或超时时被迫关闭面板再重新打开。

## Risks / Trade-offs

- **[单批活动数从 60 降到 30 后，记录很多的用户需要多点几次整理] → Mitigation**：本批次确认应用后自动刷新剩余待整理数，且已记住的别名与自然语言偏好规则会自动复用到下一批，整体完成速度和成功率远高于单次大 Prompt 超时失败。
- **[部分被过滤掉的较长 `memory` 投影项目不再出现在 `Existing projects` 候选里] → Mitigation**：这些项目本身名称超过 60 字属于背景说明而非项目名；真正有意义的手工项目（无论长度）始终保留，且模型可按用户回答新建简洁项目或归入现有手工项目。
