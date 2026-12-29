## 1. 后端澄清会话与追问明细补齐（`self-analyst-app`）

- [x] 1.1 在 `self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java` 扩展 `ActivitySnippet` 记录增加 `description`（最长 500 字符）与 `evidence`（最多 5 条去重、每条最长 160 字符的可用证据文本），保留既有 5 参重载；更新 `toSnippet(WorkspaceActivity)` 仅提取 `available && !text.isBlank()` 证据，并更新 `buildFreeTextPrompt()` 为 `affectedActivities` 补充 `date`、有界 `summary`（≤300 字符）与最多 4 条可用 `evidence`（≤120 字符）；运行 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest,DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证编译通过
- [x] 1.2 在 `OntologyClarificationServiceTest.java` 与 `DesktopOntologyHttpTest.java` 补充回归测试，覆盖问题样例与草案样例透出 `description` 与可用 `evidence`、过滤不可用证据不伪造、超出上限有界裁剪，以及单题追问提示词携带日期/摘要/线索；运行 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest,DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 确认全部通过

## 2. 桌面「知识」页统一结构化记录明细预览（`desktop-ui`）

- [x] 2.1 更新 `self-analyst-app/src/main/resources/desktop-ui/ontology.js`、`ontology.css`、`locales/zh.json` 与 `locales/en.json`：
  - 增强 `renderActivityDetailList` 支持 500 字符摘要正文展示、最多 4 个应用展示、兼容字符串数组与 `{ text, available }` 对象数组的有界可用线索渲染（过滤重复与不可用项，超出 4 条显示「另有 N 条线索」），并按场景区分未展开记录提示（`ontology.preview.moreCount` / `ontology.preview.morePlain`）；
  - 将澄清问题卡（`查看涉及的 N 条记录`）、待整理概览预览（`预览待整理的 N 条记录`）与暂留记录预览（`预览已暂留的 N 条记录`）统一接入 `renderActivityDetailList`；
  - 为澄清问题卡记录预览持久化展开/折叠状态（`knowledge.organizer.previewExpanded`），并在当前未作答且涉及记录数 `<= 3` 时默认展开；
  - 新增样式严格使用 `styles.css` 主题变量且全部类名有对应规则，双语翻译键成对补齐；运行 `node --test self-analyst-app/src/test/js/ontology.test.mjs self-analyst-app/src/test/js/ontology-style.test.mjs` 验证通过
- [x] 2.2 在 `self-analyst-app/src/test/js/ontology.test.mjs` 补充回归测试，覆盖澄清问题卡展示摘要正文与可用线索、小批量（≤3）默认展开与手动折叠后追问重绘保持状态、大批量（>3）默认折叠与未展开条数提示、待整理/暂留/草案/高置信度预览的线索展示与 XSS 纯文本安全渲染、以及中英文翻译键完整性；运行 `mvn -pl self-analyst-app -am '-Dtest=DesktopUi*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test` 确认通过

## 3. 全量验证、规格同步与文档更新

- [x] 3.1 运行全量测试 `mvn test`（含所有模块 JUnit 5 与桌面 UI Node 测试），确认全部通过且无回归
- [x] 3.2 运行 `openspec validate enrich-ontology-record-previews --strict` 确认严格校验通过，按流程将增量规格同步至 `openspec/specs/personal-ontology/spec.md` 并更新 `docs/personal-ontology.md`
