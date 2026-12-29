## Context

背景与动机见 [proposal.md](proposal.md)。当前桌面「知识」页在 `ontology.js` / `ontology.css` 中由顶部待整理横幅、底部双栏结果工作区（左侧项目目录 + 右侧按日活动卡片流 + 项目胶囊弹窗）和右侧滑出抽屉（`aside.knowledge-drawer`）三部分构成；后端由 `DesktopOntologyController` 提供 `/workspace`、`/clarify/*`、`/preferences/{id}` 与 `/activities/{id}/*` 接口。

## Goals / Non-Goals

**Goals:**
- 精简桌面「知识」页布局，移除旧双栏结果工作区、顶部「按项目 / 按日期」切换以及右侧滑出抽屉遮罩。
- 让主工作区（`.knowledge-workspace`）以单一连贯的容器直接内联承载「AI 智能整理」的完整生命周期：未开始概览态（手动点击启动）、加载/思考态、多步问答态、方案预览态、全部完成态及离线/错误态。
- 保留顶部「已记住规则」管理面板、批次撤销条、异常覆盖警告、按需折叠的周期时间说明，以及全部后端 API 契约与 Agent 只读本体工具。

**Non-Goals:**
- 不修改 `OntologyStore` 存储格式、不改动 `OntologyService` / `OntologyClarificationService` / `DesktopOntologyController` 路由或数据结构。
- 进入「知识」页时不自动调用 `/clarify/start`，避免每次切换页签产生意外的模型 Token 消耗。

## Decisions

### 1. 将待整理概览与「AI 智能整理」会话合并为单一内联主工作区状态机
- **决策**：移除独立的 `knowledge.banner` 与 `knowledge.drawerBackdrop` / `knowledge.drawerEl`，由 `knowledge.body`（`.knowledge-workspace`）根据 `knowledge.organizer.active` 与 `knowledge.workspace` 渲染对应视图：
  - **未激活态（`organizer.active === false`）**：
    - `pendingCount > 0`：渲染居中的内联启动卡（待整理标题、说明或无模型提示、「开始整理 →」按钮、可折叠的待整理记录预览，最多展示前 12 条）。
    - `pendingCount === 0`：渲染已完成状态卡（含已折叠杂项计数提示，如有）。
  - **激活态（`organizer.active === true`）**：
    - 在同一 `.knowledge-workspace` 容器内直接渲染「AI 智能整理」面板（`.knowledge-organizer`）：头部包含标题、步骤徽章（`问题 X / N` 或 `确认整理方案`）及「关闭 / 返回概览」按钮；下方依次是进度条、可滚动问答流（问题卡片、受影响记录预览、选项按钮、已答气泡及「重选」按钮、整理方案预览卡及「✓ 确认应用全部整理」/「重新回答」）以及底部自由文本输入框。
- **理由**：彻底消除旧双栏工作区与顶部横幅+右侧抽屉之间的视觉割裂与重复信息，同时保持 100% 复用既有 `/clarify/*` 后端交互协议。
- **替代方案**：保留顶部横幅并在下方空区展开整理流。否决原因：开始整理后上方横幅与下方整理界面会同时展示冗余的待整理标题与按钮，占用垂直空间。

### 2. 手动触发优先，退出整理保留工作区状态
- **决策**：打开「知识」页只请求 `/desktop/ontology/workspace` 获取最新统计与偏好规则；仅当用户点击「开始整理 →」时才发起 `POST /clarify/start`。进行中点击头部关闭按钮或按 `Escape` 可退出本次整理并回到概览态；确认应用成功后自动收起会话、重新加载 `/workspace` 并在上方展示「撤销本次整理」条。
- **理由**：避免用户只是路过「知识」页或查看「已记住规则」时误触大模型调用。
- **替代方案**：进入页面自动调用 `/clarify/start`。已由用户明确排除。

### 3. 保持后端路由与未用键清理边界清晰
- **决策**：后端 `DesktopOntologyController` 保留现有全部路由（`/workspace`、`/clarify/*`、`/preferences/{id}`、`/activities/{id}/assign`、`/activities/{id}/dismiss`）及既有 Java 集成测试不变；前端清理不再使用的旧工作区代码、CSS 选择器与仅用于旧抽屉/胶囊的测试断言，并同步更新中英文文案（例如 `ontology.subtitle` 与 `ontology.banner.noLlmDesc` 不再提及“按项目与日期查看”或“点击项目胶囊”）。
- **理由**：零后端回归风险，且避免中英文文案出现已移除功能的过时指引。

## Risks / Trade-offs

- **[用户失去桌面端单条记录手工改归属或展开已折叠杂项的 UI 入口] → Mitigation**：批次提交后立即提供一键「撤销本次整理」，复杂归类或杂项调整可通过自由文本在「AI 智能整理」中直接表达；底层服务、API 与 Agent 只读查询工具（`searchOntology` / `inspectOntology`）保持完整可用。
- **[长时间对话问答流高度超出视口] → Mitigation**：为内联 `.knowledge-organizer` 设置合理最大高度与内部可滚动的 `.knowledge-chat-stream`，使头部进度条与底部自由文本输入框始终易达。
