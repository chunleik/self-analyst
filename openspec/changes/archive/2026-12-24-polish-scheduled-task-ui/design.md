## Context

实机审阅会话内定时任务界面（见 [proposal.md](proposal.md)）暴露了确认卡片宽度坍缩、无外部 MCP 工具空态静默省略以及硬编码色值等问题。随着定时任务交互重构为“会话内新建/修改/删除三类确认卡片 + 右侧上下文面板摘要（`#chat-scheduled-tasks`）+ 只读详情与运行历史弹窗（`#scheduled-tasks-modal`）”，本设计完全聚焦前端 CSS 与 DOM 结构优化，使三类内联卡片、右侧摘要与只读查看弹窗在排版与主题体系上保持一致，不触及 Java 后端或安全契约。

## Goals / Non-Goals

**Goals:**
- 彻底修复 Deep Chat HTML 气泡内 `.chat-scheduled-slot` 挂载的新建、修改、删除三类 `.scheduled-card` 收缩为约 210px 窄条的布局缺陷，同时不影响其它小型 HTML 气泡（如单行动作按钮组）的紧凑宽度。
- 建立三类内联卡片的统一视觉骨架与差异化排布：新建卡片 3 字段并排、修改卡片 4 字段 2×2 平衡网格、删除卡片危险态提示块，并统一提供实时调度预览、内联补跑策略选择与无可用外部 MCP 时的引导条。
- 移除全部硬编码色值，使内联卡片、右侧摘要列表（`#chat-scheduled-tasks`）与只读详情/运行历史弹窗（`#scheduled-tasks-modal`）在圆角、阴影、语义色彩、表单控件与焦点环上与 SelfAnalyst `styles.css` 主题体系完全融合。

**Non-Goals:**
- 不改动 `/desktop/scheduled-tasks` REST API、数据库 schema 或 MCP 预授权校验逻辑。
- 不恢复已移除的聊天区顶栏“定时任务”按钮或可编辑管理弹窗表单。
- 不引入第三方 UI 组件库、图标库或前端打包工具，保持原生 DOM + `textContent` 安全渲染。

## Decisions

### 1. 定向修复三类内联卡片的 Deep Chat 宽度坍缩
- **根因**：`deep-chat-adapter.js` 中 `messageStyles.html.shared.bubble` 设定了 `width: "auto"; maxWidth: "85%"`。在 CSS 块级格式化上下文中，`width: auto` 的 flex/inline 气泡会按内部表单控件的固有宽度收缩，导致挂在 `.chat-scheduled-slot` 中的新建、修改、删除三类 `.scheduled-card` 均退化为约 210px。
- **方案**：
  - 在注入 Shadow DOM 的 `scheduledTaskCardStyles` 中使用现代 CSS `:has()` 定向扩展包含非空定时任务槽位的气泡，一次覆盖全部三类内联确认卡片：
    ```css
    .message-bubble:has(.chat-scheduled-slot:not(:empty)),
    .html-message:has(.chat-scheduled-slot:not(:empty)) {
      width: min(85%, 640px) !important;
      max-width: min(100%, 640px) !important;
      flex: 0 1 min(85%, 640px) !important;
    }
    ```
  - 同时在 `scheduled-tasks.css` 与 `scheduledTaskCardStyles` 中为 `.chat-scheduled-slot` 设置 `width: 100%; min-width: min(100%, 440px); max-width: 640px; box-sizing: border-box;`、为 `.scheduled-card` 设置 `width: 100%; box-sizing: border-box;`（原生 fallback 中同步生效），并在 `@media (max-width: 640px)` 媒体查询下重置 `min-width: 0; width: 100%;`，保证窄窗口自然占满 `100%` 且无横向溢出。
- **备选方案**：直接把 `messageStyles.html.shared.bubble.width` 全局改为 `"100%"`。未采用原因：会撑宽所有其它小型 HTML 消息（如短建议按钮条、紧凑文件卡）。使用 `:has(.chat-scheduled-slot:not(:empty))` 精准限定影响面，且 Edge WebView2（Chromium 105+）与现代浏览器原生支持。

### 2. 三类内联确认卡片的统一结构与差异化排布
- **公共 Header Strip**：柔和底色 `var(--bg-surface)` + 底部分隔线 `1px solid var(--border-color)`；左侧内联极简 SVG 时钟图标 + 加粗卡片标题 + 灰色副标题（新建/修改卡片实时调用 `formatScheduleSummary` 显示当前频率/时间/时区，监听 `kindSelect`/`timeInput`/`extraInput` 的 `input`/`change` 事件即时刷新）；右侧语义状态胶囊（`is-draft` 用 `var(--orange)`/`var(--orange-dim)`，`is-enabled` 用 `var(--green)`/`var(--green-dim)`，`is-paused` 用 `var(--gray)`/`var(--gray-dim)`，`is-deleted` 用 `var(--red)`/`var(--red-dim)`，`is-running` 用 `var(--accent)`/`var(--accent-dim)` 或醒目主题语义色）。
- **`renderDraftConfirmationCard`（新建草稿卡片）**：
  - 行 1：任务名称（全宽）。
  - 行 2：`.scheduled-row` 采用 `grid-template-columns: repeat(3, minmax(0, 1fr))`，常规桌面宽度下“触发频率 / 时间 / 结果投放”整齐三列并排（窄于 520px 自动折为单列）。
  - 行 3：次级两列网格排布条件补充规则（Cron/每月日期/星期/单次时间）与内联 `misfirePolicy`（错过补跑策略）下拉选择，并在点击确认时一并提交至 `POST /{id}/confirm`。
  - 行 4：执行提示词 `<textarea>` 默认 4 行，`min-height: 96px; max-height: 240px; resize: vertical; line-height: 1.55;`，完整呈现长指令。
  - 行 5（MCP 预授权区块）：有可用已批准外部 MCP 工具时以柔和分组面板（`var(--bg-surface)` + 细边框）展示标题、无人值守披露、单次调用上限说明（`≤ 8 次/轮`）与复选列表；无可用外部 MCP 工具时展示克制信息条（说明当前仅使用本地只读工具，引导前往“配置 → 连接与工具”启用并批准 MCP 工具）并附轻量“刷新工具列表”按钮（调用 `refreshScheduledTasks({ force: true })`）。
  - Footer Bar：顶部分隔线 + `justify-content: space-between`，左侧为弱化的本机运行时区说明，右侧为次级描边“取消”按钮与 `var(--accent)` 主按钮“确认启用”。
- **`renderUpdateProposalCard`（修改提案卡片）**：
  - 复用上述公共 Header Strip（含实时调度预览副标题）、全宽任务名称、4 行可读提示词、MCP 预授权/空态引导条及带顶部分隔线的底部操作栏。
  - 核心参数区含 4 个字段（目标状态 / 触发频率 / 时间 / 结果投放），使用 `.scheduled-row.is-four-col` 在常规桌面宽度下以 `grid-template-columns: repeat(2, minmax(0, 1fr))` 组成 2×2 平衡网格，避免 4 列过窄挤压或 3+1 孤立行；窄屏折为单列。
  - 次级两列排布条件补充规则与内联 `misfirePolicy` 选择器（实施时核对后端 `confirmUpdateProposal` 接口 DTO 是否接收 `misfirePolicy` 字段，支持则直接透传并在测试中验证）。
- **`renderDeleteProposalCard`（删除提案卡片）**：
  - 顶栏配危险态语义胶囊（`is-deleted` / 待确认删除态）。
  - 正文展示目标任务摘要（名称、触发规则与状态），并以柔和危险提示块（`background: var(--red-dim); border: 1px solid var(--red); color: var(--red)`）突出 `scheduled.deleteWarning` 不可恢复警示。
  - 底部通过带顶部分隔线的操作栏独立呈现“取消”与红色危险主按钮“确认删除”（`button.danger`）。

### 3. 全面统一主题变量、右侧摘要与只读查看弹窗视觉
- **移除全部硬编码色值**：替换 `scheduled-tasks.css` 与 `scheduledTaskCardStyles` 中所有硬编码色值（如 `#ddd`、`#222`、`#f3f4f6`、`#2563eb`、`#dc2626`、`#047857`、`#b45309`、`#b91c1c`、`#f59e0b`、`#6b7280`、`#d1d5db`、`#f8fafc`、`#111`），统一采用 `styles.css` 主题变量（`--bg-card`、`--bg-surface`、`--bg-input`、`--border-color`、`--border-light`、`--text-primary`、`--text-secondary`、`--text-muted`、`--accent`、`--accent-hover`、`--green`/`--green-dim`、`--orange`/`--orange-dim`、`--red`/`--red-dim`、`--gray`/`--gray-dim`、`--radius-sm`/`--radius-md`/`--radius-lg`、`--shadow-sm`），并为输入控件与按钮统一清晰的 `:focus-visible` 焦点环。
- **右侧上下文面板摘要（`#chat-scheduled-tasks`）**：保持现有只读摘要结构，优化 `.scheduled-sidebar-item` 的背景层次、边框悬停/聚焦反馈、名称与 `.scheduled-sidebar-meta` 排版对比度，以及右侧状态胶囊的紧凑对齐。
- **只读详情与运行历史弹窗（`#scheduled-tasks-modal`）**：严格维持只读定位（不添加新建/编辑/删除表单），优化 `.scheduled-detail-meta` 信息层级、`.scheduled-detail-prompt` 多行文本块可读性与滚动上限、`.scheduled-card.is-focused` 定位高亮过渡，以及 `.scheduled-runs-list` 中各运行结果状态的语义胶囊（`SUCCEEDED`/`FAILED`/`SKIPPED_*`/`CANCELLED`/`RUNNING`）。

## Risks / Trade-offs

- **[Shadow DOM 选择器随 Deep Chat 版本变化]** `.message-bubble` / `.html-message` 类名依赖当前内置的 `deep-chat.bundle.js`（2.5.0）→ 同时在桌面宽屏下给 `.chat-scheduled-slot` 设置 `min-width: min(100%, 440px)` 作为无 `:has()` 时的兜底宽度，并在窄屏媒体查询中保持 `min-width: 0`，形成双保险。
- **[修改提案 4 字段网格的宽度权衡]** 在 560–640px 卡片宽度下，4 列并排会导致下拉框文字截断，3+1 会产生孤立末行 → 采用 2×2 平衡网格（`.scheduled-row.is-four-col`），每个控件拥有约 260–290px 可读宽度，同时与下方条件规则/补跑策略两列视觉对齐。
- **[修改提案 `misfirePolicy` 透传兼容性]** 若后端修改提案确认 DTO 尚未显式接收 `misfirePolicy`，前端盲目提交可能被忽略或触发校验差异 → 在实施 `2.1` 时先核对后端 `confirmUpdateProposal` 请求体结构，若已支持则直接透传并补测试，若未支持则以只读展示当前策略或向规划阶段反馈。
