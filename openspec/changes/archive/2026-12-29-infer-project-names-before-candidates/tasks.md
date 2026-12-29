## 1. 后端先推测项目名再生成候选与背景透传

- [x] 1.1 更新 `self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java`：在 `buildStartPrompt` 中为已有项目补充紧凑只读背景（`description` 与最多 2 条已关联活动样例标题），明确两步生成指令（先基于待整理活动线索推测具体项目名称，再给出 2～4 个贴合语境的候选选项，不将语义无关的已有项目强行塞入问题或选项）；在 `QuestionView` 中增量扩展经展示清洗的可选 `inferredProject` 字段并在 `buildQaPairs` 中透传给草案生成；通过 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest,DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。

## 2. 前端推测项目徽章呈现与回归测试

- [x] 2.1 更新 `self-analyst-app/src/main/resources/desktop-ui/ontology.js`、`ontology.css`、`locales/zh.json` 与 `locales/en.json`：当问题包含 `inferredProject` 时在问题卡片头部展示「推测项目：{name}」安全文本徽章；补充 `self-analyst-app/src/test/js/ontology.test.mjs` 与 `ontology-style.test.mjs` 回归用例并通过 `node --test self-analyst-app/src/test/js/ontology.test.mjs self-analyst-app/src/test/js/ontology-style.test.mjs self-analyst-app/src/test/js/i18n-catalog.test.mjs`。

## 3. 规格同步、全量验证与本地重启

- [x] 3.1 同步主规格 `openspec/specs/personal-ontology/spec.md` 与用户指南 `docs/personal-ontology.md`，运行 `openspec validate --change infer-project-names-before-candidates --strict` 与 `openspec validate --specs` 全部通过。
- [x] 3.2 运行 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest,DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`（含全量桌面 UI Node 测试）确认无回归，并按 `reuse-portable-shell` 流程重新打包替换 `.tmp/portable-shell/self-analyst-app.jar`、重启 `SelfAnalyst.exe` 验证就绪。
