## 1. 后端自由文本追问分流与展示文案清洗

- [x] 1.1 更新 `self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java`：在 `QuestionView` 中增加有界 `followUps` 列表，启动会话时收集候选项目的只读背景元信息与最多 3 条关联活动标题样例；在 `answer(...)` 收到非空 `freeText` 时调用模型判定 `intent`（`followup` 原地回复并停留在当前题不推进 `stepIndex`，`answer` 记录回答并按既有逻辑推进/生成草案），保留预设选项零额外模型调用；通过 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。
- [x] 1.2 在 `OntologyClarificationService.java` 的 Prompt 中明确禁止将 `A1..A30` / `P1..PN` 等内部映射编号写入展示文案，并实现基于当前会话短编号表的确定性后置清洗（移除括号内内部编号列表、将残留独立项目短编号替换为可读项目名且不误伤正常文本），补充单元测试通过 `OntologyClarificationServiceTest` 与 `DesktopOntologyHttpTest`。

## 2. 前端追问对话展示、重选保位与词条更新

- [x] 2.1 更新 `self-analyst-app/src/main/resources/desktop-ui/ontology.js`、`ontology.css`、`locales/zh.json` 与 `locales/en.json`：在问题卡片内联渲染 `q.followUps`（用户追问 + 助手解释气泡），追问返回未推进时不重置 `revisitIndex` 并保留当前题选项与输入框，更新底部输入框提示文案；补充 `self-analyst-app/src/test/js/ontology.test.mjs` 与 `ontology-style.test.mjs` 回归用例并通过 `node --test self-analyst-app/src/test/js/ontology.test.mjs self-analyst-app/src/test/js/ontology-style.test.mjs self-analyst-app/src/test/js/i18n-catalog.test.mjs`。

## 3. 规格同步、全量验证与本地重启

- [x] 3.1 同步主规格 `openspec/specs/personal-ontology/spec.md` 与用户指南 `docs/personal-ontology.md`，运行 `openspec validate --change improve-clarification-followup-and-wording --strict` 与 `openspec validate --specs` 全部通过。
- [x] 3.2 运行 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest,DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`（含全量桌面 UI Node 测试）确认无回归，并按 `reuse-portable-shell` 流程重新打包替换 `.tmp/portable-shell/self-analyst-app.jar`、重启 `SelfAnalyst.exe` 验证就绪。
