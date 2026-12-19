## 1. 移除顶栏 MCP 入口并回归配置弹窗

- [x] 1.1 修改 `self-analyst-app/src/main/resources/desktop-ui/index.html`，移除顶栏导航按钮 `#mcp-nav-tab`（`data-tab="mcp"`）与主内容区 `<section id="tab-mcp">`，保留配置弹窗中的“连接与工具”页签按钮（`data-config-view="integrations"`）；确认静态 HTML 中不再出现顶栏 `mcp` tab 标记。
- [x] 1.2 修改 `self-analyst-app/src/main/resources/desktop-ui/ui.js`，移除 `switchTab` 中的 `state.mcpView` 与 `tab === "mcp"` 分支，并将 `switchConfigView("integrations")` 从“关闭弹窗并跳转 MCP 页”改为在 `#config-grid` 上原地挂载 `state.integrationsView = mountMcpManagement(state.dom.configGrid)`，确保复用既有的脏态确认、保存中阻断与销毁清理守卫；检查重复点击当前 `integrations` 页签时不重复挂载。
- [x] 1.3 调整 `self-analyst-app/src/main/resources/desktop-ui/mcp.css` 与 `config-layout.css`，使挂载在 `#config-modal .config-grid` 内的 `.mcp-management` 具备正常纵向滚动、自适应宽度与窄屏/矮屏显示，不裁剪底部连接与保存栏且不产生横向溢出，同时不影响“模型设置”“高级配置”“隐私”“运行数据”等其他配置页签布局。

## 2. 自动化回归测试与脚本更新

- [x] 2.1 更新 `self-analyst-app/src/test/js/mcp.test.mjs` 与 `self-analyst-app/src/test/js/integrations.test.mjs`，移除要求顶栏 `#mcp-nav-tab`/`#tab-mcp` 与关窗跳转的旧断言，补充回归用例验证：顶栏不存在 `MCP` tab；在配置弹窗内点击“连接与工具”保持弹窗打开并挂载 `mountMcpManagement`；存在脏态或保存中时切换其他配置页签或关闭弹窗受守卫保护；离开或关闭后触发 `destroy()` 停止轮询并清空临时敏感态；运行 `node --test self-analyst-app/src/test/js/mcp.test.mjs self-analyst-app/src/test/js/integrations.test.mjs` 确认全部通过。
- [x] 2.2 更新 `scripts/check-integrations-ui.py`，改为通过配置弹窗“连接与工具”视图验证本机 MCP 接入、邮箱写操作审批、连接 CRUD、工具目录弹窗及桌面/窄屏布局无横向溢出；运行 `python -m py_compile scripts/check-integrations-ui.py`、`node --test self-analyst-app/src/test/js/*.test.mjs` 与 `.\scripts\check-desktop-i18n.ps1` 确认全部通过。（注：`uv run python -m py_compile` 与全量 Node 495/495 通过；`check-desktop-i18n.ps1` 报既有未改动的 `agent.js` 含中文硬编码，本次修改的 `ui.js` 经核对无中文硬编码。）

## 3. 文档、主规格同步与浏览器验收

- [x] 3.1 同步更新 `README.md`（纯英文，不得混入中文）、`README.zh-CN.md`（简体中文）、`docs/integrations.md` 与 `docs/architecture.md`，将“顶栏 MCP 页面”相关入口说明统一更新为配置弹窗内的“连接与工具”视图，并核对英文版 README 完整差异无中文残留。
- [x] 3.2 运行 `mvn package -DskipTests` 并在本地浏览器实测验证：顶栏不再显示 `MCP`；打开配置弹窗点击“连接与工具”弹窗保持打开并完整展示三块区域且滚动正常；“查看 MCP 接口”弹窗、保存/取消及未保存切页确认正常；未修改后端协议与凭据安全行为。（注：本地无桌面 token 的独立浏览器模式下，受管管理接口按契约返回 403 不可用提示，弹窗原地挂载、三块区域渲染、纵向滚动、无横向溢出及切页往返均已在内置浏览器实测通过；工具目录与受管审批由合成测试与 Node 回归覆盖。）
- [x] 3.3 使用 `openspec-sync-specs` 同步 `mcp-management`（同时更新主规格 `Purpose` 移除“顶栏独立 MCP 管理页面”表述）、`web-search` 与 `user-configuration` 三份主规格，并运行 `openspec validate move-mcp-management-to-config --strict` 与 `openspec validate --all --strict` 确认全部通过。（注：38/38 主规格及本次两个 change 严格校验均通过；`--all` 中仅既有无关空目录 `add-python-release-assistant` 失败。）
