## Why

当前主导航顶栏新增了一级 `MCP` 页面，而配置弹窗内仍保留外观与其他页签完全一致的“连接与工具”按钮，并在点击时直接关闭弹窗跳转到顶栏 `MCP` 页面。这种双入口与隐式关窗跳转既让主导航出现低频配置项，也在用户从配置弹窗点击“连接与工具”（尤其是底层已停留在 `MCP` 页时）造成“弹窗突然消失”的割裂体验。将 MCP 管理与连接配置完整移回配置弹窗的“连接与工具”原位置，可恢复清晰的顶栏主导航与一致的配置弹窗交互。

## What Changes

- **移除顶栏入口（行为修改）**：从桌面端主导航顶栏移除独立一级 `MCP` Tab（`#mcp-nav-tab`）与主页面板 `#tab-mcp`，主导航恢复为“看板、知识、会话”（文件页仍按既有规则隐藏）。
- **回归配置弹窗原位（行为修改）**：在配置弹窗内点击“连接与工具”（`data-config-view="integrations"`）时，不再关闭弹窗或切换顶栏页面，而是直接在弹窗内挂载完整的 MCP 管理与连接视图（包含本机 MCP 客户端接入、邮箱写操作请求审批以及外部 MCP / 内置邮箱 / 联网搜索预设连接与工具管理）。
- **统一生命周期与弹窗布局**：复用配置弹窗既有的未保存草稿确认、保存中禁止切换/关闭、切换页签与关闭弹窗时停止轮询并清理内存敏感态（如临时令牌、SMTP 输入）的生命周期守卫，并适配弹窗内垂直滚动与窄屏布局。
- **同步测试、规格与文档**：更新受影响的主规格、前端单元测试、合成浏览器脚本及中英文 README 和集成文档中的入口说明；后端 API、回环 MCP Server 协议、系统凭据库隔离及逐次审批边界均保持不变。

## Capabilities

### New Capabilities

无，复用现有能力边界。

### Modified Capabilities

- `mcp-management`：修改 `SPEC-MCP-UI-001..005`，移除顶栏独立一级 `MCP` Tab，将本机 MCP 接入、邮箱写操作审批及连接与工具统一承载于配置弹窗的“连接与工具”视图内。
- `web-search`：修改 `SPEC-WS-UI-001..005`，将联网搜索连接的配置入口由顶栏 `MCP` 页面更新为配置弹窗的“连接与工具”视图。
- `user-configuration`：修改 `SPEC-CFG-INTEGRATIONS-003`，明确“连接与工具”在配置弹窗内原地挂载完整 MCP 与连接管理视图，不再关闭弹窗跳转，并对其脏态、保存态、轮询与迟到响应执行独立生命周期保护。

## Impact

- 前端页面与脚本：`self-analyst-app/src/main/resources/desktop-ui/` 下的 `index.html`、`ui.js`、`mcp.css`、`config-layout.css`（及必要时的 `mcp.js`、`locales/zh.json`、`locales/en.json`）。
- 自动化测试与验证脚本：`self-analyst-app/src/test/js/mcp.test.mjs`、`self-analyst-app/src/test/js/integrations.test.mjs`、`scripts/check-integrations-ui.py`。
- 规格与文档：`openspec/specs/mcp-management/spec.md`、`openspec/specs/web-search/spec.md`、`openspec/specs/user-configuration/spec.md`、`README.md`、`README.zh-CN.md`、`docs/integrations.md`、`docs/architecture.md`。
- 不涉及 Java 后端路由、MCP Server 传输/鉴权协议、系统凭据存储、Tauri 壳或数据库结构变更。
