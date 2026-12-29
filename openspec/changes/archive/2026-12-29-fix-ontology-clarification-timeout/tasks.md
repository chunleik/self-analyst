## 1. 后端澄清服务瘦身、超时与错误分类修复

- [x] 1.1 更新 `self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java`：将单批待整理活动上限收敛至 30 条、过滤非手工的超长长期记忆背景项目、在 Prompt 与响应解析层引入会话内短编号映射（`A1..A30`、`P1..PN`，同时兼容真实白名单 ID），并将 `LLM_TIMEOUT` 调整为 120 秒；通过 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。
- [x] 1.2 在 `OntologyClarificationService.java` 中区分 `WikiSummaryPipeline.CallFailure`（`TIMEOUT` → `504 ontology.clarify.timeout`、`GLOBAL_BUDGET`/`PERIOD_BUDGET` → `503 ontology.clarify.budgetExceeded`、`TRANSPORT`/`CONFIGURATION`/`INTERRUPTED` 及其他 `RuntimeException` → `503 ontology.clarify.requestFailed`）与真正未配置/不可用（`503 ontology.clarify.llmUnavailable`），记录不含用户正文的安全告警日志，并补充对应单元测试通过 `OntologyClarificationServiceTest` 与 `DesktopOntologyHttpTest`。

## 2. 前端错误提示、重试入口与词条更新

- [x] 2.1 更新 `self-analyst-app/src/main/resources/desktop-ui/locales/zh.json`、`locales/en.json`、`ontology.js` 与 `ontology.css`：新增 `ontology.clarify.timeout`、`ontology.clarify.requestFailed`、`ontology.clarify.retry` 中英文词条，并在内联整理面板启动失败且非加载态时展示原地「重试」按钮；通过 `node --test self-analyst-app/src/test/js/ontology.test.mjs self-analyst-app/src/test/js/ontology-style.test.mjs self-analyst-app/src/test/js/i18n-catalog.test.mjs` 验证。

## 3. 回归验证、规格同步与本地实测

- [x] 3.1 同步主规格 `openspec/specs/personal-ontology/spec.md` 与用户指南 `docs/personal-ontology.md`，运行 `openspec validate --change fix-ontology-clarification-timeout --strict` 与 `openspec validate --specs` 全部通过。
- [ ] 3.2 运行 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest,DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`（含全量桌面 UI Node 测试）确认无回归，并按 `reuse-portable-shell` 流程重新打包替换 `.tmp/portable-shell/self-analyst-app.jar`、重启 `SelfAnalyst.exe` 实测点击「开始整理 →」可正常生成问题。
