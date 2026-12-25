## 1. 修复三类内联确认卡片的宽度坍缩

- [x] 1.1 更新 `self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.css` 与 `scheduled-tasks.js`（`scheduledTaskCardStyles`）：通过 `.message-bubble:has(.chat-scheduled-slot:not(:empty))`、`.html-message:has(.chat-scheduled-slot:not(:empty))`、`.chat-scheduled-slot` 兜底宽度（桌面宽屏 `min-width: min(100%, 440px); max-width: 640px`）及窄屏（`<= 640px`）重置规则，消除新建、修改、删除三类内联确认卡片在 Deep Chat 与原生 fallback 中的宽度坍缩与横向溢出问题。

## 2. 重构三类内联确认卡片层级、实时预览与无 MCP 引导

- [x] 2.1 在 `self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.js` 重构 `renderDraftConfirmationCard` 与 `renderUpdateProposalCard`：增加统一柔和底色顶栏（日程图标、任务标题、随频率/时间输入实时更新的调度预览副标题、语义状态胶囊）、结构化响应式网格（新建卡片 3 字段并排、修改卡片 4 字段 2×2 平衡网格、条件补充规则与内联 `misfirePolicy` 选择器，核对后端修改确认接口字段兼容）、易读高度的多行提示词输入框，以及带顶部分隔线的底部操作栏（左侧本机运行时区说明，右侧操作按钮）；同步重构 `renderDeleteProposalCard`，增加柔和危险态警示块与带分隔线的底部危险确认操作栏。
- [x] 2.2 在新建与修改确认卡片中补充无可用已批准外部 MCP 工具时的空态引导条（说明当前仅使用本地只读工具、引导前往“配置 → 连接与工具”启用并批准并提供刷新工具列表按钮），同步在 `desktop-ui/locales/zh.json` 与 `desktop-ui/locales/en.json` 添加一致的键与占位符；运行 `node --test src/test/js/i18n-catalog.test.mjs` 通过。

## 3. 统一主题变量、右侧摘要与只读查看弹窗视觉

- [x] 3.1 替换 `scheduled-tasks.css` 与 `scheduledTaskCardStyles` 中所有硬编码色值为 `styles.css` 主题变量，统一输入控件、圆角、阴影与 `:focus-visible` 焦点环；同步优化右侧上下文面板 `#chat-scheduled-tasks` 摘要卡片（`.scheduled-sidebar-item`）与只读查看弹窗 `#scheduled-tasks-modal`（`.scheduled-detail-prompt`、`.scheduled-detail-meta`、`.is-focused` 定位高亮与 `.scheduled-runs-list` 运行历史语义状态胶囊）。

## 4. 自动化测试、规格同步与实机视觉验收

- [x] 4.1 扩展 `self-analyst-app/src/test/js/scheduled-tasks.test.mjs`，覆盖三类卡片宽布局规则、新建/修改卡片实时调度预览与修改卡片 4 字段 2×2 布局、删除卡片危险态样式、无外部 MCP 空态引导与刷新、只读弹窗运行历史状态胶囊以及中英文目录一致性；运行 `node --test src/test/js/scheduled-tasks.test.mjs src/test/js/i18n-catalog.test.mjs` 通过。
- [x] 4.2 将 `specs/desktop-chat/spec.md` 同步到 `openspec/specs/desktop-chat/spec.md`，运行 `openspec validate "polish-scheduled-task-ui" --type change --strict --no-interactive` 与 `mvn test`，并在桌面端复核三类内联确认卡片、右侧摘要列表与只读查看弹窗在浅色/窄屏下的实际渲染效果。
