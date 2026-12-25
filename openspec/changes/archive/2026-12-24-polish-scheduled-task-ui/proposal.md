## Why

在真实桌面端实机审阅会话内定时任务界面时发现明显的布局与视觉缺陷：内联确认卡片在 Deep Chat 中因 HTML 气泡 `width: auto` 收缩为约 210px 的极窄竖条，导致多列调度表单被迫纵向堆叠、提示词文本框严重挤压截断且右侧留出大片空白；新建与修改卡片缺少与助手提示词呼应的无外部 MCP 工具空态说明，且样式使用大量硬编码色值，与 SelfAnalyst 既有设计体系不够协调。

结合当前代码重构现状，定时任务已转为纯会话提案驱动——新建草稿卡片、修改提案卡片与删除提案卡片三类内联卡片均挂载在 `.chat-scheduled-slot` 中，同样受宽度坍缩与硬编码色值影响；同时聊天区顶栏的“定时任务”按钮与计数徽标已取消，改为右侧上下文面板摘要列表（`#chat-scheduled-tasks`）及只读详情与运行历史弹窗（`#scheduled-tasks-modal`）。本变更专门优化三类内联确认卡片、右侧摘要列表与只读查看弹窗的排版、信息层级与主题一致性，不改动后端接口、调度逻辑或安全契约。

## What Changes

本变更为前端 UI 呈现与交互样式优化（行为修改，非新后端能力或基线迁移）：

- **修复三类内联确认卡片宽度坍缩**：覆盖新建草稿（`renderDraftConfirmationCard`）、修改提案（`renderUpdateProposalCard`）与删除提案（`renderDeleteProposalCard`）三类卡片，消除 Deep Chat HTML 气泡 `width: auto` 导致的过度收缩问题，使确认卡片在常规桌面宽度下与消息流对齐（约 560–640px，上限 85%），窄窗口下平滑自适应为 100% 且无横向溢出。
- **重构三类内联卡片信息层级与表单布局**：
  - 统一柔和底色顶栏：包含日程图标、卡片标题、新建/修改卡片随编辑实时更新的触发规则/时区预览副标题，以及语义化状态胶囊。
  - **新建草稿卡片**：任务名称独立全宽行；常规桌面宽度下“触发频率 / 时间 / 结果投放”三列并排展示；条件补充规则（Cron、每月日期、星期、单次时间）与内联“错过处理（补跑策略）”双列排布；提示词文本域放大至易读多行高度并支持纵向调整；增加带顶部分隔线的底部操作栏（左侧本机运行时区说明，右侧“取消”与“确认启用”按钮）。
  - **修改提案卡片**：任务名称独立全宽行；常规桌面宽度下采用平衡的 2×2 网格排布 4 个核心字段（目标状态 / 触发频率 / 时间 / 结果投放），避免 4 列拥挤或 3+1 孤立行；次级排布条件补充规则与内联补跑策略；配合易读多行提示词文本域与带顶部分隔线的底部操作栏。
  - **删除提案卡片**：使用柔和危险态提示块（`--red` / `--red-dim`）展示删除警告与目标任务摘要，底部通过分隔操作栏独立呈现“取消”与危险主按钮“确认删除”。
- **补充外部 MCP 预授权空态引导**：在新建与修改确认卡片中，当尚无可用且已批准的外部 MCP 工具时不再静默隐藏该区域，而是以克制的提示条说明当前仅使用本地只读工具，引导前往“配置 → 连接与工具”启用并批准 MCP 工具，并提供轻量刷新操作。
- **统一设计变量并优化右侧摘要与只读查看弹窗**：移除 `scheduled-tasks.css` 与 `scheduledTaskCardStyles` 中全部硬编码颜色，全面复用 `styles.css` 主题变量（`--bg-card`、`--bg-surface`、`--bg-input`、`--border-color`、`--border-light`、`--text-primary`、`--text-secondary`、`--text-muted`、`--accent`、`--green`/`--orange`/`--red`/`--gray` 等），并同步优化右侧上下文面板 `#chat-scheduled-tasks` 摘要卡片（`.scheduled-sidebar-item`）与只读详情/运行历史弹窗 `#scheduled-tasks-modal`（`.scheduled-detail-prompt`、`.scheduled-detail-meta`、`.is-focused` 定位高亮与运行历史语义状态胶囊）。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

- `desktop-chat`: 细化 `SPEC-CHAT-SCH-001` 中三类会话内定时任务确认卡片（新建、修改、删除）的响应式宽度、信息层级、实时调度预览、内联补跑策略、无外部 MCP 空态引导，以及右侧摘要列表与只读查看弹窗的主题变量一致性要求。

## Impact

- **受影响文件**：仅限 `self-analyst-app` 前端与 UI 测试资源（`desktop-ui/scheduled-tasks.css`、`desktop-ui/scheduled-tasks.js`、`desktop-ui/locales/{zh,en}.json`、`src/test/js/scheduled-tasks.test.mjs`），以及同步更新主规格 `openspec/specs/desktop-chat/spec.md`（宽度修复通过 `scheduledTaskCardStyles` 与 `scheduled-tasks.css` 实现，无需改动 `deep-chat-adapter.js`）。
- **不受影响范围**：不改动 Java 后端、REST API、SQLite 表结构、MCP 安全预授权契约、Rust/Tauri 外壳或任何外部依赖。
