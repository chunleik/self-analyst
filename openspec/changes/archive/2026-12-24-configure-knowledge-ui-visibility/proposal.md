## Why

当前桌面端顶部导航始终展示「知识」页签，对于以日常看板和会话为主的用户而言会增加主导航干扰。将「知识」界面入口改为可配置且默认隐藏，可以让默认主界面更聚焦，同时保留按需开启「知识」界面以及后台本体与会话查询工具的完整能力。

## What Changes

- **新行为**：新增布尔配置项 `desktop.knowledge.enabled`（默认 `false`，支持环境变量 `DESKTOP_KNOWLEDGE_ENABLED` 兜底），控制桌面端顶部导航「知识」页签是否可见；修改后热生效，无需重启后端或桌面应用。
- **新行为**：在配置弹窗的「高级配置」工具栏中新增「显示知识界面」开关，与 `config.toml` 草稿双向同步（保守编辑 TOML，保留注释与其他未保存改动），并在保存成功后立即同步顶部导航状态。
- **新行为**：`GET /desktop/status` 增加 `ui.knowledgeEnabled` 字段，实时反映当前知识界面显示状态；结构化配置接口与 Agent `ConfigTools` 同步支持 `desktop.knowledge.enabled`。
- **行为修改**：桌面端顶部导航「知识」页签初始默认隐藏，未启用时不可切换到 `knowledge` 视图；在浏览「知识」页签时将其关闭并保存，界面自动切换回「看板」。
- **边界保持**：隐藏「知识」界面仅控制前端导航与界面入口，不关闭后台 `OntologyService`、`/desktop/ontology/*` 接口、Agent 只读本体查询工具及帮助菜单中的「个人知识指南」。

## Capabilities

### New Capabilities
（无）

### Modified Capabilities
- `personal-ontology`: 修改 `SPEC-ONTO-009` 桌面知识界面入口的可见性契约，改为默认隐藏且通过 `desktop.knowledge.enabled` 热生效控制，同时保持后台本体与 Agent 本体工具可用。
- `user-configuration`: 新增 `SPEC-TOML-KNOWLEDGE-001` 知识界面显示配置与热生效契约，定义配置键、默认值、环境变量兜底、状态上报、热应用及高级配置工具栏开关交互。

## Impact

- **后端配置与状态**：`application.properties`、`SupportedKeys`、`Config`、`ConfigResolver`、`ConfigPolicy`、`ConfigApplicationService`、`DesktopConfigController`、`ConfigTools`、`DesktopStatusController`、`DesktopServer`。
- **桌面端 UI 与本地化**：`index.html`、`init.js`、`ui.js`、`config.js`、`config-layout.css`、`locales/zh.json`、`locales/en.json`。
- **测试与文档**：对应 Java 单元测试、Node.js 桌面 UI 测试，以及 `README.md`、`README.zh-CN.md`、`docs/personal-ontology.md` 和 `openspec/specs/` 主规格同步。
