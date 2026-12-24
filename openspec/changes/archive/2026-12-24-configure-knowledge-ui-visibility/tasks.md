## 1. 后端配置与状态热生效

- [x] 1.1 在 `self-analyst-app/src/main/resources/application.properties`、`SupportedKeys.java`、`Config.java`、`ConfigResolver.java` 中新增 `desktop.knowledge.enabled`（布尔，默认 `false`，环境变量 `DESKTOP_KNOWLEDGE_ENABLED`）及中英文模板说明；通过 `ConfigTest` 与 `TomlSupportTest` 验证默认值、TOML/环境优先级和类型校验。
- [x] 1.2 在 `ConfigPolicy.java`、`ConfigApplicationService.java`、`DesktopConfigController.java`、`ConfigTools.java`、`DesktopStatusController.java` 与 `DesktopServer.java` 中接入 `desktop.knowledge.enabled` 的热生效回调、`running` 同步、结构化配置字段、Agent 工具支持及 `/desktop/status` 的 `ui.knowledgeEnabled` 输出（保持后台本体和 Agent 本体工具不变）；通过 `ConfigApplicationServiceTest`、`DesktopConfigControllerTest` 和 `DesktopStatusControllerTest` 验证。

## 2. 桌面端界面显隐与设置开关

- [x] 2.1 在 `index.html`、`init.js` 和 `ui.js` 中将顶部「知识」页签默认设为隐藏，接入 `isKnowledgeUiEnabled` / `syncKnowledgeUiVisibility` 与 `switchTab("knowledge")` 守卫，实现未启用时不可切换及热关闭时自动切回看板；通过 `self-analyst-app/src/test/js/ontology.test.mjs` 验证。
- [x] 2.2 在 `config.js`、`config-layout.css`、`locales/zh.json` 和 `locales/en.json` 中为高级配置工具栏新增「显示知识界面」开关（`knowledgeDraft` / `editKnowledgeDraft` / `renderKnowledgeSetting`）、焦点保持、冲突降级提示及保存后立即刷新状态同步显隐；通过 `self-analyst-app/src/test/js/config-runtime.test.mjs` 与 `i18n-catalog.test.mjs` 验证。

## 3. 验证、文档与规格同步

- [x] 3.1 先运行针对性测试 `mvn -pl self-analyst-app -am '-Dtest=ConfigTest,ConfigApplicationServiceTest,DesktopStatusControllerTest,DesktopConfigControllerTest,TomlSupportTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`，再运行全量 `mvn test`（含所有 JUnit 5 与桌面 UI Node 测试）确认全部通过。
- [x] 3.2 同步更新 `README.md`（保持纯英文）、`README.zh-CN.md` 与 `docs/personal-ontology.md` 中关于「知识」页签默认隐藏与开启方式的说明，并核对英文 README 无中文混入。
- [x] 3.3 运行 `openspec validate configure-knowledge-ui-visibility --strict`，将增量规格同步至 `openspec/specs/personal-ontology/spec.md` 与 `openspec/specs/user-configuration/spec.md`，确认全部任务完成后归档变更。
