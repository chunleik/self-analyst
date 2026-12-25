## Context

当前 `#tab-chat` 的 `.chat-tab-layout` 在 `@media (max-width: 1100px)` 下直接切为 `grid-template-columns: 1fr; grid-template-rows: auto 1fr auto;`，并在 `styles.css` 末尾对 `.has-summary-repair` 重复定义了纵向堆叠规则。动机见 `proposal.md - Why`，行为契约见 `specs/desktop-chat/spec.md`。

## Goals / Non-Goals

**Goals:**
- 在 `> 1100px`、`901px–1100px`、`<= 900px` 三个宽度档位下实现渐进折叠，保证任意支持的桌面窗口尺寸下主对话区始终拥有完整视口高度。
- 保持既有 DOM ID、消息渲染管线（Deep Chat / fallback）、删除确认弹窗与定时任务查看弹窗完全兼容。
- 抽屉交互在 `vm` 单元测试环境下具备完整防御性（不依赖 `window.matchMedia` 或可选 DOM 节点必存）。

**Non-Goals:**
- 不改造非会话标签页（看板、知识、文件）或后端 API。
- 不引入第三方 UI/抽屉依赖，继续沿用仓库原生 CSS + Vanilla JS 风格。

## Decisions

1. **三档渐进断点（`> 1100px` / `901–1100px` / `<= 900px`）**：
   - `> 1100px`：保持三栏 `260px minmax(400px, 1fr) minmax(280px, 360px)`，行高 `minmax(0, 1fr)`。
   - `901–1100px`：改为两栏 `240px minmax(0, 1fr)`，行高 `minmax(0, 1fr)`；仅 `.chat-context-panel` 转为右侧 `position: absolute` 抽屉（宽度 `min(340px, calc(100vw - 40px))`）。
   - `<= 900px`：改为单栏 `minmax(0, 1fr)`，行高 `minmax(0, 1fr)`；`.chat-session-sidebar` 同时转为左侧 `position: absolute` 抽屉（宽度 `min(300px, calc(100vw - 40px))`），与右侧抽屉互斥打开。
   - 替代方案：在 `800px` 仍保留左侧 `220px` 固定栏；最终按用户确认采用 `<= 900px` 双抽屉方案，使 `800×600` 最小窗口下对话区和定时任务确认卡片获得完整宽度。
2. **层级（z-index）与弹窗共存**：
   - `.chat-tab-layout` 设为 `position: relative` 建立局部层叠上下文：`.chat-drawer-backdrop` 为 `z-index: 30`，抽屉面板为 `z-index: 40`。
   - 高优先级覆盖层保持原有更高层级：旧版 `#chat-drawer` (`100`)、配置/定时任务/文件设置弹窗 (`150`)、错误遮罩 (`200`)、帮助菜单 (`250`)、原生 `<dialog>` (`#session-delete-dialog`、`#help-dialog`) 位于浏览器 top-layer。
   - `Escape` 处理按上层优先：`state.chatOpen` → `state.fileSettingsOpen` → `state.configOpen` → 若 `state.scheduledTasksOpen` 或 `<dialog>` 处于 `open` 则不关闭抽屉 → 否则关闭 `state.chatDrawerOpen`。
3. **抽屉隐藏与焦点可访问性**：
   - 关闭态使用 `visibility: hidden; pointer-events: none;` 并配合延迟 `visibility` 过渡，确保收起的抽屉不可被 Tab 聚焦或误点，同时保留平滑滑出动画。
   - 抽屉状态集中由 `chat.js` 的 `syncChatDrawerState()` 同步，并在 `renderChatSessionList()`、`refreshSummaryRepair()`、`window.resize` 与 `switchTab()` 中联动更新。
4. **合并重复媒体查询并修正 `.tab-content` 高度**：
   - 将 `styles.css` 中分散的两处 `@media (max-width: 1100px)` 规则（含 `.has-summary-repair`）统一纳入渐进断点；`.tab-content` 改为 `height: 100%` 消除 `4px` 底部缝隙。

## Risks / Trade-offs

- [旧版 `vm` 单元测试仅构造最小 `state.dom` 且无 `window.matchMedia`] → 抽屉辅助函数全面判空并在无 `matchMedia` 时回退 `window.innerWidth`。
- [`scheduled-tasks.css` 在 `styles.css` 之后加载并定义 `.chat-workspace-header`] → 保持两处 `flex` 声明一致，窄窗差异规则放在 `styles.css` 的媒体查询与专用子容器类上，避免样式覆盖冲突。
- [会话栏折叠后可能错过后台定时任务未读圆点] → 在 `#chat-sessions-toggle-btn` 内增加 `#chat-sessions-unread-dot` 并在渲染会话列表时同步显示状态。
