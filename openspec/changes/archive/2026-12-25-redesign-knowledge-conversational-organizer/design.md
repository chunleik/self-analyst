## Context

背景与动机见 [proposal.md](proposal.md)。当前知识功能尚未对外发布，因此本次重构无需背负旧版桌面界面、旧桌面 HTTP 路由或旧版 `ontology.db` 结构的兼容包袱。

既有可复用基础包括：
- `self-analyst-ontology`（`Ontology`、`OntologyService`、`OntologyStore`）：纯本地、零网络、零模型运行，维护来源投影（Wiki/Memory）与用户状态分离持久化，并为 Agent 提供只读本体工具（`SPEC-ONTO-010`）。
- `self-analyst-app`：已有 `SummaryRepairChatService` 复用 `SelfAnalystAgent.plainTask()` 完成受全局预算约束的结构化模型编排范式。

## Goals / Non-Goals

**Goals:**
- 按新模型干净设计 `UserState` 与 `OntologyStore`，直接支持杂项折叠、有界自然语言偏好规则、原子批量应用及冲突感知的单批次撤销。
- 在 `self-analyst-app` 中新增独立的结构化会话澄清编排服务，复用 `SelfAnalystAgent.plainTask()` 的全局预算、准入与模型热切换，对模型输出做严格白名单校验，仅在用户确认预览后原子提交。
- 将 `DesktopOntologyController` 与桌面「知识」页整体重写为面向工作项目与会话澄清的极简接口与界面，同时保持离线/无模型降级和 Agent 只读本体工具可用。

**Non-Goals:**
- 不保留旧版 7 类实体桌面界面、手动合并弹窗、手工重建菜单及旧版桌面专用管理接口。
- 不为未发布的旧版 `ontology.db` 编写数据迁移或兼容构造器。
- 不将澄清过程写入通用聊天历史 `ChatSessionStore`，避免污染用户常规对话列表。
- 不改变上游事件采集、Wiki 摘要生成口径或新增外部同步通道；不臆造项目总耗时。

## Decisions

### 1. 直接按新模型定义 `UserState` 与 `OntologyStore`（无历史兼容负担）
- **决策**：直接在 `Ontology.UserState` 中定义 `dismissedActivities`（`Set<String>`，上限 50,000）与 `preferences`（`List<PreferenceRule>`，上限 50 条，每条包含 `id`、`rule` ≤ 200 字符、`createdAt`）；在 `OntologyStore` 中将 `PRAGMA user_version` 升级为 `2`，不保留旧版 3 参数兼容构造或旧库迁移逻辑。
- **理由**：知识功能尚未正式发布，直接采用干净的单一模型可以避免历史兼容分支和冗余测试，降低维护复杂度。
- **替代方案**：保留 `user_version=1` 并为缺失字段做兼容反序列化。否决原因：功能未发布，无外部存量用户需要迁就。

### 2. 原子批量应用与基于状态快照比对的撤销
- **决策**：在 `OntologyService` 中新增 `applyBatch(BatchPlan plan)`，在单次 `synchronized` + `commit(nextState)` 事务内依次校验并执行：新建手工项目、追加项目别名、确认/否定活动归属、设置/取消杂项折叠、追加自然语言偏好规则。提交成功后在内存中保留最近一次批次的 `(undoToken, beforeState, afterState)`；调用 `undoBatch(undoToken)` 时仅当当前 `users.equals(afterState)` 才原子恢复 `beforeState`，否则返回 `409 Conflict`。
- **理由**：单次事务消除半完成状态；精确比对 `afterState` 确保用户在应用后若又做了新的手工微调，撤销不会静默覆盖最新修改。
- **替代方案**：持久化完整操作日志表支持无限次 Undo。否决原因：复杂度过高，日常整理仅需覆盖“刚应用完不满意立即撤销”的高频场景。

### 3. 专用 `OntologyClarificationService` + 短期内存会话（复用 `PlainTask`）
- **决策**：在 `self-analyst-app` 新增 `OntologyClarificationService`，维护有界、带 TTL（30 分钟、最多 8 个活跃会话）的内存态澄清会话；模型调用统一经 `SelfAnalystAgent.plainTask()` 发起，自动复用全局额度拦截、调用计数和模型热切换。
  - **阶段 1（`POST /desktop/ontology/clarify/start`）**：读取当前未归类、歧义候选及待确认推测活动（有界上限，如最近 60 条）、现有项目/别名与全部 `preferences`，请求模型输出严格 JSON，包含 2～4 个高杠杆问题（每题绑定合法 `activityIds`、2～3 个选项及推荐项）以及高置信度预分配项；服务端对所有 `activityId` / `projectId` 执行白名单校验。
  - **阶段 2（`POST /desktop/ontology/clarify/{sessionId}/answer`）**：记录用户针对某题的选项选择或自由文本补充，支持回到任意前序题重选；当所有问题回答完成时，构造结构化 `ClarificationProposal`（纯预设选项可直接合成或轻汇总，含自由文本时调用 `PlainTask` 解析意图）并经服务端全量校验后返回前端预览。
  - **阶段 3（`POST /desktop/ontology/clarify/{sessionId}/apply`）**：复核会话与目标活动有效后调用 `OntologyService.applyBatch(...)`，返回变更摘要与 `undoToken`。
- **理由**：与 `SummaryRepairChatService` 一致，天然满足“模型只给建议、服务端强校验、用户显式确认才写入”的安全边界，且内存态短期会话不会给 `ChatSessionStore` 增加无关对话。
- **替代方案**：复用通用聊天抽屉。否决原因：通用聊天流缺乏进度条、结构化点选卡片、重选回退与一键预览提交的原生体验。

### 4. 精简 `DesktopOntologyController` 为新版工作区与澄清专用 API
- **决策**：移除仅服务于旧版 7 类界面的桌面路由（如 `/entities` 增删改、`/merge`、`/rebuild`、`/relations`），将 `DesktopOntologyController` 收敛为干净的新版接口集合：
  - `GET /desktop/ontology/status`（健康/覆盖状态）
  - `GET /desktop/ontology/workspace`（一次返回项目列表、按时间倒序的活动列表及归属/证据/折叠状态、待整理数量、偏好规则、覆盖状态与 `llmAvailable`）
  - `POST /desktop/ontology/activities/{id}/assign`（点击项目胶囊单条改归属）
  - `POST /desktop/ontology/activities/{id}/dismiss`（单条移至日常杂务或恢复）
  - `POST /desktop/ontology/clarify/start`、`POST /desktop/ontology/clarify/{sessionId}/answer`、`POST /desktop/ontology/clarify/{sessionId}/apply`、`POST /desktop/ontology/clarify/undo`
  - `DELETE /desktop/ontology/preferences/{id}`（删除单条偏好规则）
  底层 `OntologyService` 仍保留 `search` / `detail` 供 `OntologyTools`（Agent 只读本体工具，`SPEC-ONTO-010`）调用。
- **理由**：避免为未发布的旧界面保留死路由与双重测试，聚合读接口消除 N+1 请求并简化前端状态管理。

## Risks / Trade-offs

- **[模型输出 JSON 格式不稳定或编造实体 ID] → Mitigation**：使用严格 Jackson 解析（禁用重复键与超深嵌套）、对所有 `activityId` / `projectId` 执行白名单校验，格式异常时最多自动重试 1 次并附格式纠错提示；仍失败则返回可理解错误，不修改本地状态，用户仍可通过点击项目胶囊完成本地微调。
- **[澄清期间后台 Wiki 刷新导致个别活动失效] → Mitigation**：`apply` 阶段忽略已从最新投影中消失的活动并在返回摘要中如实报告跳过数量，不因单条过期而阻断其余有效归属或产生悬空关系。
- **[自然语言偏好规则过多膨胀 Prompt 体积] → Mitigation**：硬性限制偏好规则最多 50 条、每条 ≤ 200 字符，送入模型前按时间倒序截断在固定字符预算内，并提供一键删除入口。
