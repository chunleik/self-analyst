## Why

当前桌面会话页（`#tab-chat`）在窗口宽度缩小至 `1100px` 以下（尤其是最小桌面窗口 `800×600`）时，会将左、中、右三栏直接纵向堆叠为三层（顶部会话列表固定最高 `180px`、底部上下文面板固定最高 `200px`），导致中间主消息区被挤压至不可见，底部输入区的工具栏与发送按钮被截断；同时会话列表项的删除按钮（`×`）未预留右侧空间，会与会话预览文字重叠。需要将该响应行为改为渐进折叠的滑出抽屉布局，并修复重叠与高度差问题。

## What Changes

- **行为修改**：将桌面会话页窄窗口布局从三栏纵向堆叠改为渐进折叠：
  - 宽窗口（`> 1100px`）保持三栏网格布局不变。
  - 中等宽度（`901px–1100px`）保持左侧会话栏常驻 + 中间全高主对话区的两栏布局，将右侧上下文面板收起为右侧滑出抽屉（在摘要修复模式 `has-summary-repair` 下继续隐藏上下文入口）。
  - 窄窗口（`<= 900px`，含 `800×600` 最小桌面窗口）切换为全宽全高的单栏主对话区，左右会话列表与上下文面板均收起为互斥的滑出抽屉，通过主对话区顶栏按钮呼出，确保消息区与一体式输入区完整可见可操作。
- **行为修改**：为会话抽屉与上下文抽屉补齐可访问交互：互斥打开、点击遮罩或关闭按钮关闭、按 `Esc` 优先关闭更上层弹窗再关闭抽屉、关闭后恢复触发按钮焦点、选择或新建会话时自动收起会话抽屉、窗口拉宽跨越断点时自动复位抽屉状态，并在会话栏折叠时于触发按钮上保留定时任务未读圆点提示。
- **缺陷修复**：为 `.chat-session-item` 预留右侧内边距，避免删除按钮与标题/预览文字重叠；将 `.tab-content` 高度修正为 `100%`，消除与 `--nav-height` 的 `4px` 高度差。

## Capabilities

### New Capabilities
（无）

### Modified Capabilities
- `desktop-chat`: 细化 `SPEC-CHAT-TAB-002` 在中等与窄窗口下的渐进折叠抽屉布局、全高主对话区保障、抽屉键盘/焦点/遮罩交互、定时任务未读提示与会话删除按钮不遮挡文本等要求。

## Impact

- 前端桌面 UI：`self-analyst-app/src/main/resources/desktop-ui/` 下的 `index.html`、`styles.css`、`state.js`、`init.js`、`chat.js`、`events.js`、`ui.js`、`summary-repair.js` 及 `locales/en.json`、`locales/zh.json`。
- 前端测试：`self-analyst-app/src/test/js/chat-style.test.mjs` 与新增的 `self-analyst-app/src/test/js/chat-responsive.test.mjs`。
- OpenSpec 规格：`openspec/specs/desktop-chat/spec.md`。
- 不涉及后端 REST API、数据库 schema 或 Tauri 原生壳改动。
