## 1. 概览交互与 DOM 结构调整

- [x] 1.1 在 `self-analyst-app/src/main/resources/desktop-ui/ontology.js` 中合并最近一次批次整理的结果摘要与撤销条：在客户端状态记录最近一次可撤销批次的结果摘要（`undoSummary`），在 `knowledge.undoBar` 中以单条通知栏同时呈现摘要与「撤销本次整理」按钮，不再在 `#knowledge-message` 重复渲染同一摘要；撤销或清除凭证时同步清空摘要；完成标准：批次应用及高置信度批量确认后 DOM 中仅出现单条反馈撤销栏，且点击撤销后正确隐藏。
- [x] 1.2 在 `self-analyst-app/src/main/resources/desktop-ui/ontology.js` 中将「如何理解活动时间？」入口移至页头右侧控制区（与「已记住规则」并排），默认收起，点击后在页头下方展开轻量说明面板（包含周期时间说明及重叠粗粒度条目省略提示 `knowledge.omitted`），不再横插在撤销条与主工作区之间；完成标准：页头按钮支持点击与键盘展开/收起，且主工作区上方不再出现独立的 `<details class="knowledge-period-help">` 阻隔条。
- [x] 1.3 在 `self-analyst-app/src/main/resources/desktop-ui/ontology.js` 中重构 `renderOrganizerWorkspace` 与 `renderHighConfidenceSection`：当 `pendingCount > 0` 且 `highConfidenceInferredCount > 0` 时，将高置信度离线快捷区直接内嵌于 `.knowledge-organizer-intro` 主卡片内部（位于标题操作区与待整理记录预览之间），展开项目分组与勾选确认时在主卡片内全宽展示；保留 `pendingCount === 0 && highConfidenceInferredCount > 0` 时的独立降级渲染；底部保留 `.knowledge-deferred-card` 暂留附属区及恢复入口；完成标准：DOM 层级确认高置信度快捷区作为 `.knowledge-organizer-intro` 子节点渲染，离线预览/勾选/确认/撤销交互无回归。

## 2. 样式层级与多语言文案

- [x] 2.1 在 `self-analyst-app/src/main/resources/desktop-ui/ontology.css` 中更新概览布局样式：全部使用 `styles.css` 定义的主题 CSS 变量（不引入硬编码颜色），为合并撤销条、页头帮助按钮与展开面板、待整理主卡片、内嵌高置信度子条、弱化的底部暂留附属区建立清晰主次层级，消除撤销条与离线区的绿色撞色，并保持 `[hidden]` 隐藏规则、焦点轮廓与 `@media (max-width: 650px)` 窄屏适配；完成标准：`node --test self-analyst-app/src/test/js/ontology-style.test.mjs` 通过。
- [x] 2.2 在 `self-analyst-app/src/main/resources/desktop-ui/locales/zh.json` 与 `self-analyst-app/src/main/resources/desktop-ui/locales/en.json` 中同步更新高置信度子集文案与概览说明，明确传达高置信度记录属于待整理总数的子集，并核对无缺失或孤立翻译键；完成标准：`ontology.test.mjs` 的双语键完整度用例通过。

## 3. 回归测试、规格同步与验证

- [x] 3.1 在 `self-analyst-app/src/test/js/ontology.test.mjs` 与 `self-analyst-app/src/test/js/ontology-style.test.mjs` 中更新并补充回归测试，覆盖：合并撤销条不重复显示摘要、页头周期时间说明的默认收起与点击展开、高置信度快捷区内嵌于待整理主卡片及全宽分组勾选确认、暂留区渲染与恢复，以及新增样式类的主题变量与 `[hidden]` 规则校验；完成标准：执行 `node --test self-analyst-app/src/test/js/ontology.test.mjs self-analyst-app/src/test/js/ontology-style.test.mjs` 全部通过。
- [x] 3.2 同步主规格与用户文档，执行完整针对性验证：通过 `openspec-sync-specs` 将变更增量同步至 `openspec/specs/personal-ontology/spec.md`，更新 `docs/personal-ontology.md` 中关于高置信度入口与周期时间说明位置的描述，运行 `openspec validate refine-knowledge-overview-layout --strict` 与 `mvn -pl self-analyst-app -am '-Dtest=DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`（以及 `node --test self-analyst-app/src/test/js/*.test.mjs`）确认全部通过。
