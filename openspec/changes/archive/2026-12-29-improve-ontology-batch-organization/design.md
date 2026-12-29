## Context

动机与问题背景见 `proposal.md - Why`。当前个人本体与桌面「知识」页的关键实现约束如下：

- `self-analyst-ontology`：`Ontology.UserState` 持久化为 `ontology.db`（schema v2）中 `user_state.body` 的单条 JSON 记录；`OntologyService.workspace()` 将未确认的 `inferred`、`candidate`、`unclassified` 全部计入 `pendingCount`；`Ontology.BatchPlan` 当前硬限制 `activityDecisions.size() <= 200`；`UndoRecord` 通过保存提交前后的完整 `UserState` 实现原子撤销与并发冲突检测。
- `self-analyst-app`：`OntologyClarificationService.start()` 按时间倒序截取前 30 条单条待整理活动（`MAX_PENDING_ACTIVITIES = 30`），用短编号 `A1..A30` / `P1..P30` 构造有界提示词并严格校验模型 JSON 输出；`DesktopOntologyController` 暴露 `/desktop/ontology/*` 接口；`desktop-ui/ontology.js` 在主工作区原地渲染概览、问答流、草案预览与撤销条，且进入页面时不自动调用模型。
- 兼容性守卫：`RuntimeStorageCompatibility` 验证 `ontology.db` 为 `user_version = 2` 并使用 Jackson 反序列化 `UserState` 与 `Snapshot`。

## Goals / Non-Goals

### Goals
- 在不增大模型上下文预算的前提下，通过**本地确定性预聚类 + 服务端全量历史扇出**，让用户一次澄清决策可覆盖全部匹配的同类/同标题历史活动。
- 引入与 `dismissed` 明确区分的持久化 **`deferred`（暂留/跳过）** 状态，彻底消除跳过项永久卡在整理队列头部的问题，同时提供随时可见与一键恢复路径。
- 提供两条透明、用户确认后才写入且全程可撤销的批量收敛路径：
  1. **离线高置信度 `inferred` 一键预览与批量确认**（纯本地确定性规则，零模型调用）；
  2. **已记住偏好规则的手动批量预整理**（复用统一会话预览与原子提交/撤销链路）。
- 保持 `ontology.db` schema v2 向后兼容，不引入破坏性数据库迁移。

### Non-Goals
- 不引入新的外部向量模型或无界自动后台整理任务（进入「知识」页仍不得自动调用模型）。
- 不允许偏好规则试跑在未经交互澄清的情况下静默创建新项目，也不允许任何自动匹配或批量确认将活动升级为“任务已完成”事实。
- 不改变既有 Wiki 摘要层级与投影范围（由独立变更 `prune-wiki-summary-levels` 负责）。

## Decisions

### 1. 本地确定性预聚类与服务端全量历史扇出
- **决策**：
  - `OntologyClarificationService` 在发起整理前，扫描全部可整理活动（`!dismissed && !deferred && !"confirmed".equals(status)`），按确定性分组键 `(Ontology.normalize(title), "inferred".equals(status) ? projectId : "")` 聚合成簇（`ActivityCluster`）。
  - 簇排序策略：按 `memberActivityIds.size() DESC`、`latestStart DESC`、`representativeTitle ASC` 排序，截取前 `MAX_CLUSTERS = 30` 簇并分配短编号 `C1..C30` 发送给模型。每簇向模型提供代表标题、历史总条数、时间跨度、最多 4 个高频应用、紧凑代表摘要及当前推断/候选项目。
  - **两阶段服务端扇出**：
    1. **簇成员展开**：草案中模型对 `C1` 输出 `assign` / `dismiss` / `defer` 时，服务端确定性展开为 `C1` 全部成员 `activityIds`（同时保持解析单个真实 `activityId` 的兼容路径）。
    2. **新建项目与新增别名匹配扩散**：若草案包含 `newProjects` 或 `aliasAdditions`，服务端使用与 `OntologyService.matches()` 一致的词边界规则，扫描所有未被本次簇决定覆盖的其余可整理活动（排除已确认、已折叠、已暂留及对应项目已被用户 `reject` 的活动）；仅当某活动**唯一命中**单个项目且命中别名满足高置信度最小有效长度时，将其加入同一草案的拟归入列表，并在预览中显式标出“按新项目/别名自动匹配的历史记录数”。
  - `sanitizeDisplayText` 同步覆盖 `C1..C30` 短编号清洗，防止内部编号泄漏到问题、选项、追问或规则文案。
  - `BatchPlan.activityDecisions` 上限由 `200` 调整为 `20000`（对齐 `OntologySources.ENTITY_LIMIT`）；`ProposalProjectGroup` 与预览面板返回真实总数 `totalCount` 与有界展示样例（如前 12 条），避免大批量渲染阻塞 UI。
- **备选方案**：在本地做激进模糊文本聚类（如编辑距离/词袋合并）。否决原因：容易在用户不知情的情况下把不同任务误并入同一簇，导致批处理误伤；保守的规范化同标题聚类 + 交给模型跨簇归纳问题 + 唯一别名扩散，既高杠杆又完全透明可解释。

### 2. 独立持久化「暂留（`deferred`）」状态与 v2 兼容
- **决策**：
  - 在 `Ontology.UserState` 中新增 `Set<String> deferredActivities`（上限 `MAX_DEFERRED = 50000`），在 compact constructor 中将 `null` 规范为空集合；旧版 `ontology.db` v2 JSON 缺少该字段时无缝反序列化为空集合，无需提升 `user_version`。
  - 状态互斥与转换规则：
    - `assign`（`confirm`）：从 `dismissedActivities` 与 `deferredActivities` 同时移除；
    - `dismiss`：加入 `dismissedActivities`，从 `deferredActivities` 移除；
    - `defer`：加入 `deferredActivities`，从 `dismissedActivities` 移除，并保留既有 `reject` 决策（防止被否定关系复活）；
    - `undefer` / `restoreDeferred`：从 `deferredActivities` 移除，恢复进入待整理队列。
  - `OntologyService.workspace()`：
    - `pendingCount` 仅统计 `!dismissed && !deferred && !"confirmed".equals(status)`；
    - `WorkspaceView` 新增 `deferredCount` 与 `highConfidenceInferredCount`；`WorkspaceActivity` 新增 `boolean deferred`（对应 `status = "deferred"`）。
  - `OntologyService.classification()` 对暂留活动返回 `"deferred"`，因此 `search(..., unclassified=true)` 同步排除暂留项。
  - `BatchPlan` 新增 `defer` / `undefer` 动作；`BatchResult` 新增 `deferredCount`；`OntologyClarificationService` 草案 JSON 新增 `"deferredActivityIds"` 字段，提示词明确指导模型将用户选择的“暂留 / 暂不立项 / 跳过”写入 `deferredActivityIds` 而不是留空丢弃。
  - 提供单条与全量恢复 API（`POST /desktop/ontology/activities/{id}/defer` 与 `POST /desktop/ontology/deferred/restore`），恢复全部暂留项后可重新进入正常整理流程。
- **备选方案**：给“跳过”设置仅存于内存的会话黑名单。否决原因：刷新页面或重启应用后跳过项立刻回到队头，无法解决跨会话持续堵队列的痛点。

### 3. 高置信度 `inferred` 离线批量确认
- **决策**：
  - 在 `OntologyService` 内定义确定性高置信度判定（不依赖模型，完全离线）：
    1. 活动状态为 `inferred`（非 `confirmed` / `dismissed` / `deferred`），唯一匹配 1 个项目且 `candidateProjectIds` 为空；
    2. 不存在针对该 `(activity, project)` 的用户 `reject` 记录；
    3. 命中的项目名称或别名经 `Ontology.normalize` 后，若仅包含 ASCII/数字/下划线则长度 ≥ 3，否则（含中文等非拉丁字符）长度 ≥ 2；同时记忆来源项目的名称长度不超过紧凑上限（复用已有可读项目名阈值，避免长段描述文本意外匹配）。
  - 接口与提交路径：
    - `GET /desktop/ontology/inferred/preview` 返回按项目分组的 `HighConfidencePreview`（每个项目含 `projectId`、`projectName`、`totalCount`、有界样例活动列表 `sampleActivities`（上限 50 条）、组级命中词列表 `matchedTerms` 及按活动 ID 映射的命中依据 `matchedTermByActivityId`）；前端在用户点击预览后默认展开各项目分组的活动明细（标题、日期、应用、简短摘要及命中依据，超出上限时明示未展开条数），并支持按项目勾选确认；
    - `POST /desktop/ontology/inferred/confirm` 接收可选的 `projectIds` 列表（为空时确认全部高置信度分组），服务端基于当前最新图谱实时重算并筛选符合条件的活动，构造 `BatchPlan` 原子提交并返回 `BatchResult`（含 `undoToken`），支持一键撤销与并发冲突检测。
- **备选方案**：直接把所有 `inferred` 自动当作 `confirmed` 不计入 `pendingCount`。否决原因：违背 `SPEC-ONTO-002` / `SPEC-ONTO-004`“自动规则推断与用户明确确认分离”的原则；提供零模型调用的一键预览确认，既保留显式确认边界又把确认成本降到一次点击。

### 4. 已记住偏好规则的显式批量预整理
- **决策**：
  - 新增手动触发端点 `POST /desktop/ontology/clarify/apply-rules`，复用 `OntologyClarificationService` 的会话缓存、`POST /clarify/{sessionId}/apply` 和 `POST /clarify/undo` 链路。
  - 执行机制：
    - 仅由用户显式点击触发，页面加载时不自动运行；前置校验存在至少一条偏好规则、存在待整理簇且 LLM 可用（沿用既有错误码与超时/额度降级）；
    - 构造单次有界模型调用，输入紧凑已有项目（`P1..P30`）、全部已持久化偏好规则及前 30 个待整理簇（`C1..C30`）；
    - 提示词严格要求模型**仅对明确命中偏好规则的簇**给出动作（`assignments` 仅限已有项目 `P*`、`dismissedActivityIds`、`deferredActivityIds`），并输出对应的命中规则说明 `matchedRules`；严禁创建新项目，严禁对规则未覆盖或存疑的簇猜测归类；
    - 服务端校验返回结构与全部 ID（拒绝任何 `newProjects` 或无效引用），清洗展示文案中的内部编号，将命中的簇展开为全部匹配历史活动，组装带就绪 `ProposalView`（`totalQuestions = 0`）的 `SessionView` 返回前端；
    - 若无任何簇命中规则，返回空草案提示（0 条命中）且不写入任何数据；用户审阅草案并显式点击确认应用后，通过既有 `apply` 原子提交并生成可撤销凭证。
- **备选方案**：用硬编码正则直接解析用户的自然语言偏好规则。否决原因：偏好规则是自由中文自然语言（如“没有明确项目目标的 AI 工具动态作为工具资讯暂不立项”），无法用确定性正则可靠覆盖；通过有界单次模型试跑 + 服务端严格校验 + 用户确认预览，既能真正落地自然语言规则，又不牺牲可控性与可撤销性。

## Risks / Trade-offs

- **[Risk] 簇扇出与别名扩散一次可能提交数百甚至数千条活动决定，如果用户误选导致批量误归类** → **Mitigation**：提交前在草案卡片明确展示展开后的完整历史总条数、按项目/折叠/暂留的明细计数与样例记录；整批写入通过单个 `BatchPlan` 原子提交并返回 `undoToken`，一次点击即可完整回滚；超过 200 条仍受 20,000 硬上限保护。
- **[Risk] 用户把大量活动“暂留”后忘记处理，导致它们长期隐藏在视图外** → **Mitigation**：知识主工作区概览持续展示轻量「已暂留 N 条」摘要，提供按需展开预览与一键「恢复全部暂留项」（或按需重新整理暂留项），确保暂留记录始终可见且随时可回流。
- **[Risk] 偏好规则批量预整理时，模型可能过度外推、把模糊活动错误折叠或错误归类** → **Mitigation**：提示词强制要求“宁漏勿错、仅明确命中规则才输出、禁止新建项目”；服务端校验拒绝非法引用与隐式建项；草案必须经用户预览并点击确认后才生效，且附带一键撤销。
- **[Risk] 并发修改导致高置信度预览与实际提交瞬间数据变化** → **Mitigation**：`POST /inferred/confirm` 在服务端同步锁内基于最新图谱重新验证每条活动仍满足高置信度规则，绝不盲信客户端传回的活动列表；若期间已有用户修改，不会覆盖用户否定或确认决定。

## Migration Plan

- `ontology.db` 保持 schema v2，`UserState.deferredActivities` 为向后兼容的可选 JSON 字段（旧数据缺失时反序列化为空集合），升级无需执行数据迁移脚本。
- 若后续需要回退旧版本，旧版本可能因 Jackson 默认未知属性校验拒绝包含 `deferredActivities` 的新 `user_state.body`；因此在文档中说明升级前备份 `ontology.db`（手工项目与偏好规则位于其中），与既有本体备份指南保持一致。
