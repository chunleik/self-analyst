## Context

当前桌面前端将 MCP 管理与连接配置拆分在两个交互表面之间（动机见 `proposal.md`）：
- `index.html` 在顶栏主导航放置了 `#mcp-nav-tab` 与一级内容区 `#tab-mcp`，同时在 `#config-modal` 的 `.config-view-tabs` 中保留了 `data-config-view="integrations"`。
- `ui.js` 的 `switchConfigView("integrations")` 直接调用 `closeConfigModal()` 并 `switchTab("mcp")`，而顶栏切换由 `state.mcpView` 维护生命周期；与此同时，`ui.js` 中仍留有 `state.integrationsView` 的脏态与销毁检查逻辑，当前处于未挂载状态。
- `mcp.js` 中的 `mountMcpManagement(root)` 已将“本机 MCP 客户端接入”“邮箱写操作请求”以及 `mountIntegrations(connectionsRoot)` 组合在单一视图内，并对外暴露与弹窗视图一致的 `{ dirty(), saving(), destroy() }` 生命周期接口。
- `#config-modal .config-grid` 采用固定高度 Flex 布局（`overflow: hidden`），内部子视图（如 `llm-settings`、`runtime-storage`）各自负责内部滚动区域。

## Goals / Non-Goals

**Goals:**
- 移除顶栏一级 `MCP` Tab 及其独立页面容器，恢复“看板 / 知识 / 会话”主导航结构。
- 在配置弹窗的“连接与工具”页签中原地挂载完整的 `mountMcpManagement(root)`，统一通过 `state.integrationsView` 管理脏态、保存态和销毁清理。
- 保证弹窗内（桌面宽度、窄屏及矮窗口）垂直滚动正常、无横向溢出，所有操作按钮、对话框与表单在弹窗内保持可访问。

**Non-Goals:**
- 不修改任何后端 Java 接口（`/desktop/integrations/**`、`/desktop/mcp/**`、`/mcp/**`）、凭据存储策略、逐次审批机制或 MCP Server 协议。
- 不拆分或删减现有“本机 MCP 客户端接入”“邮箱写操作请求”和“连接与工具”中的业务功能。
- 不改变配置弹窗默认打开“模型设置”的行为。

## Decisions

### 1. 在 `配置 -> 连接与工具` 原地挂载完整 `mountMcpManagement`
- **决定**：`switchConfigView("integrations")` 在校验并清理前一个配置视图后，直接在 `state.dom.configGrid` 上调用 `state.integrationsView = mountMcpManagement(state.dom.configGrid)`，并移除 `switchTab("mcp")` 与 `state.mcpView`。
- **理由**：`mountMcpManagement` 已完整封装回环 MCP 接入、邮箱写操作审批与嵌套 `mountIntegrations`，且其返回的 `{ dirty, saving, destroy }` 与 `ui.js` 既有 `state.integrationsView` 生命周期守卫完全契合；用户无需在两个入口间跳转，也不会丢失任何 MCP 管理能力。
- **备选方案**：仅把 `mountIntegrations` 放回弹窗而保留顶栏 MCP 页（被否决：与“移除顶栏 MCP 页面”的需求冲突，且仍存在入口割裂）；或把 MCP 管理再拆成配置弹窗里的两个页签（被否决：增加配置页签拥挤度，而回环邮箱共享与邮箱连接本身强关联，合并展示更直观）。

### 2. 配置弹窗内的滚动与布局适配
- **决定**：在 `config-layout.css` / `mcp.css` 中为 `#config-modal .mcp-management` 提供独立纵向滚动容器样式（如 `flex: 1; min-height: 0; overflow-y: auto; width: 100%;`），并取消外层整页居中留白带来的多余嵌套滚动或裁剪；同时保持内部 `.integrations-settings` 与其底部操作栏（`.config-action-bar`）在弹窗内清晰可见、不与 `#config-modal` 全局 `.config-scroll-area` 规则产生高度塌陷冲突。
- **理由**：`#config-modal .config-grid` 设置了 `overflow: hidden`，若 `.mcp-management` 未成为可滚动子项，下方“连接与工具”及保存栏将被截断不可见。
- **备选方案**：把 `#config-modal .config-grid` 整体改为 `overflow: auto`（被否决：会破坏“模型设置”和“高级配置”底部固定 `.config-action-bar` 的既有粘底布局）。

### 3. 防御陈旧调用与清理顶栏残留
- **决定**：从 `index.html` 删除 `#mcp-nav-tab` 和 `#tab-mcp`；从 `ui.js` 删除 `state.mcpView` 与 `tab === "mcp"` 分支；若外部代码意外传入 `switchTab("mcp")`，回退忽略或保持现有合法 tab 校验，不挂载隐藏节点。国际化键 `mcp.title` 如无其他引用可核查保留或同步更新检查脚本，避免误报未覆盖键。
- **理由**：彻底消除死 DOM、无效焦点跳转和双生命周期状态。

## Risks / Trade-offs

- **弹窗内嵌套滚动高度受限** → 通过在 `config-layout.css` / `mcp.css` 中将 `#config-modal .mcp-management` 设为单一主滚动区并取消内部重复固定高度裁剪，同时在桌面与窄屏/矮屏视口（含 Playwright 回归）验证无截断、无横向溢出。
- **配置弹窗内嵌套 `<dialog>`（工具目录弹窗）与确认弹窗层级** → 原生 `<dialog>.showModal()` 渲染在浏览器 Top Layer，天然高于 `#config-modal` 遮罩；在实施与浏览器测试中需重点验证“查看 MCP 接口”弹窗打开/关闭后焦点正确返回触发按钮，且不会误关闭外层配置弹窗。
- **主规格与既有文档/测试多处引用“顶栏 MCP 页面”** → 必须在实施阶段同步更新 `mcp.test.mjs`、`integrations.test.mjs`、`scripts/check-integrations-ui.py`、`openspec/specs/*`（含 `mcp-management/spec.md` 的 `Purpose`）、`README.md`、`README.zh-CN.md`、`docs/integrations.md` 与 `docs/architecture.md`。
