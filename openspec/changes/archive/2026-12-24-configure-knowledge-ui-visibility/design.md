## Context

当前「知识」页签在 `index.html` 中固定可见，没有任何配置开关；而文件采集页签已采用“初始带 `hidden` 类、由 `/desktop/status` 驱动显隐并在隐藏时自动切回看板”的模式。后端配置系统已有 `ConfigApplicationService` 串行提交与 `attachPrivacy` 内存热发布机制，高级配置工具栏也已有 `languageDraft` / `editLanguageDraft` 保守编辑 TOML 草稿的模式。动机见 `proposal.md`。

## Goals / Non-Goals

**Goals:**
- 通过单一配置键 `desktop.knowledge.enabled`（默认 `false`）统一控制桌面端「知识」页签显隐，支持 TOML、结构化 API、Agent `ConfigTools`、环境变量兜底与高级配置工具栏开关。
- 保存后立即热生效，不触发重启提示，且在状态接口 `GET /desktop/status`（`ui.knowledgeEnabled`）与 `/desktop/config/effective`（`running`）保持一致。
- 避免页面首次加载时「知识」页签闪烁，并在禁用状态下阻止进入 `knowledge` 视图或自动从 `knowledge` 切回 `agent`。

**Non-Goals:**
- 不关闭或延迟初始化 `OntologyService`、`/desktop/ontology/*` 接口或 Agent 只读本体工具。
- 不隐藏帮助菜单中的「个人知识指南」。
- 不在设置弹窗中新增独立「常规/界面」页签。

## Decisions

1. **配置键与热生效发布链路**：
   - 选用 `desktop.knowledge.enabled`（`KeyType.BOOLEAN`，默认 `false`，环境变量 `DESKTOP_KNOWLEDGE_ENABLED`），与现有 `desktop.*` 命名空间一致，在 TOML 模板与生成中自然归入 `[desktop]` 表。
   - 在 `ConfigPolicy` 新增 `DESKTOP_UI` 集合并在 `requiresRestart` 中排除；在 `ConfigApplicationService` 新增 `attachDesktopUi(Consumer<Config>)`，与 `attachPrivacy` 共用提交锁，在 `store.saveRaw` 成功后立即回调更新 `DesktopServer` 中的 `AtomicBoolean` 并同步写入 `running` 映射。
   - `DesktopStatusController` 新增 `setKnowledgeUiEnabledSupplier(BooleanSupplier)`（保留既有构造方法向后兼容），在 `statusPayload()` 返回 `ui: { knowledgeEnabled: boolean }`。
   - *备选方案*：每次 `/desktop/status` 读磁盘配置。放弃原因：轮询频繁，且内存原子快照与现有 `PrivacyRuntime` 一致、无额外 I/O。

2. **前端显隐与高级配置开关**：
   - `index.html` 中 `[data-tab="knowledge"]` 初始带 `hidden` 类；`ui.js` 新增 `isKnowledgeUiEnabled` / `syncKnowledgeUiVisibility` 并在 `updateStatusBar` 与 `init.js` 初始化时同步，`switchTab("knowledge")` 在未启用时直接返回。
   - `config.js` 在 `.config-toolbar-row` 中与语言选择并列渲染 `#config-knowledge-setting` 复选框，复用与 `languageDraft` 相同的保守 TOML 行解析策略（`knowledgeDraft` / `editKnowledgeDraft`），支持 `[desktop]`、`[desktop.knowledge]`、顶层点分写法及缺失时插入，遇到冲突/非法 TOML 自动禁用复选框并提示。
   - 替换 `#config-knowledge-setting` DOM 时若焦点原在 `#config-knowledge-ui` 上则恢复焦点，保证键盘无障碍体验；`saveAllConfig()` 成功后主动刷新 `api.getStatus()` 立即驱动导航显隐。

## Risks / Trade-offs

- [风险] 复杂合法 TOML（如内联表、多行字符串）无法被行级保守解析器安全改写 → 缓解：与语言下拉一致，`knowledgeDraft` 返回 `null` 并禁用复选框，引导用户直接在原始编辑器中编辑保存。
- [风险] 既有测试可能依赖 `Config` 构造方法或假设「知识」页签默认可见 → 缓解：`new Config(` 仅在 `Config.java` 内部调用；前端单元测试单独验证 `index.html` 初始隐藏及开启/关闭态切换，并运行完整 `mvn test` 回归。
