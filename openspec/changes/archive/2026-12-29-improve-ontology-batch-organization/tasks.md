## 1. 本体核心数据模型与暂留/高置信度能力（`self-analyst-ontology`）

- [x] 1.1 在 `self-analyst-ontology/src/main/java/com/selfanalyst/ontology/Ontology.java` 扩展 `UserState` 增加向后兼容的 `deferredActivities`（默认空集合、上限 50000），扩展 `ActivityDecision` 支持 `defer` 与 `undefer`，将 `BatchPlan.activityDecisions` 上限提升至 20000，扩展 `BatchResult`（`deferredCount`）、`WorkspaceActivity`（`deferred`）、`WorkspaceView`（`deferredCount`、`highConfidenceInferredCount`），并补充序列化/反序列化旧版 v2 `UserState` 兼容单测（`mvn -pl self-analyst-ontology '-Dtest=Ontology*Test' test`）
- [x] 1.2 在 `OntologyService.java` 实现 `deferred` 状态完整生命周期：支持 `setActivityDeferred`、`restoreAllDeferred`、`applyBatch` 的 `defer`/`undefer` 与互斥清理（`assign`/`dismiss` 自动清暂留、`defer` 自动清折叠且保留否定记录），在 `workspace()`、`classification()` 与 `search(..., unclassified=true)` 中排除暂留项，并确保 `undoBatch` 原子回滚暂留状态与并发冲突保护；运行单测验证（`mvn -pl self-analyst-ontology '-Dtest=OntologyServiceTest' test`）
- [x] 1.3 在 `OntologyService.java` 实现离线高置信度 `inferred` 判定（唯一项目匹配、无歧义、未否定、纯拉丁别名≥3字符/含非拉丁字符≥2字符）、按项目分组的预览方法 `previewHighConfidenceInferred()` 以及基于最新图谱重校验的原子提交方法 `confirmHighConfidenceInferred(Collection<String> projectIds)`（返回 `BatchResult` 与 `undoToken`）；补充正常、短别名排除、歧义排除、已否定排除及撤销回滚测试（`mvn -pl self-analyst-ontology '-Dtest=OntologyServiceTest' test`）

## 2. 会话澄清预聚类、全量历史扇出与偏好规则批量预整理（`self-analyst-app`）

- [x] 2.1 在 `self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java` 实现本地确定性预聚类器：扫描全部非确认/非折叠/非暂留活动按规范化标题与唯一推断项目聚合成簇（按成员数降序+最新时间降序取前 30 簇、分配短编号 `C1..C30`），更新提示词与 `sanitizeDisplayText` 剥离 `C1..C30` 内部编号，并在问题预览中返回展开后的真实历史条数与代表样例
- [x] 2.2 更新 `OntologyClarificationService.java` 草案解析与构建：支持 `deferredActivityIds`，将簇级 `assign`/`dismiss`/`defer` 确定性扇出展开至该簇全部历史活动，并在存在 `newProjects` 或 `aliasAdditions` 时扫描其余待整理历史记录中唯一且高置信度命中者纳入同一草案预览（含分组总数与有界样例），确保确认前不写入、确认后原子提交并支持一键撤销
- [x] 2.3 在 `OntologyClarificationService.java` 新增手动触发的偏好规则批量预整理入口 `applyPreferences()`：校验规则非空与模型可用，单次有界调用仅对明确命中规则的簇产出已有项目归属、杂项折叠或暂留草案（严禁建项、严禁猜测未命中簇），展开全量历史后返回带 `ProposalView` 的会话供用户确认，复用既有 `apply` / `undo` 与错误码降级路径
- [x] 2.4 补充 `OntologyClarificationServiceTest.java` 回归测试，覆盖 >30 条同名历史活动聚类扇出、新建项目/别名匹配扩散、暂留决定不堵队头、短编号清洗、偏好规则批量预整理（命中、零命中、拒绝私自建项与错误降级）并运行通过（`mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`）

## 3. 桌面 API 与内联「知识」界面扩展

- [x] 3.1 更新 `DesktopOntologyController.java`：在 `/workspace` 响应中透出 `deferredCount` 与 `highConfidenceInferredCount`，新增 `GET /inferred/preview`、`POST /inferred/confirm`、`POST /activities/{id}/defer`、`POST /deferred/restore` 与 `POST /clarify/apply-rules`，并补充控制器集成测试（`mvn -pl self-analyst-app -am '-Dtest=*OntologyController*Test,*Ontology*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test`）
- [x] 3.2 更新 `desktop-ui/ontology.js`、`ontology.css` 与 `locales/zh.json`、`locales/en.json`：保持进入页面零模型调用的单栏内联布局，新增暂留计数/按需预览与一键恢复入口、离线高置信度 `inferred` 预览与确认卡片、手动「按已记住规则批量预整理」按钮，以及草案预览卡中“归入项目 / 折叠杂项 / 暂留稍后处理”的展开总数与样例展示（纯文本安全渲染、中英文无缺键、键盘可操作）
- [x] 3.3 补充桌面 UI Node 测试（`self-analyst-app/src/test/js/`），验证离线高置信度批量确认、手动规则批量预整理预览/应用/撤销、暂留计数与恢复交互、中英文切换与 XSS 安全渲染（`mvn -pl self-analyst-app -am '-Dtest=DesktopUi*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test`）
- [x] 3.4 补齐高置信度自动推断预览明细与命中依据（`Ontology.HighConfidenceGroup` 透出 `matchedTerms` 与 `matchedTermByActivityId`、预览样例上限调整为 50），在 `ontology.js` / `ontology.css` / `locales/{zh,en}.json` 中为高置信度预览卡片默认展开展示各项目具体活动记录（标题、日期、应用、摘要与命中依据、未展开条数提示）及按项目勾选确认，并为草案预览卡补齐各分组/杂项/暂留样例明细展开；补充 Java 与 Node 回归测试并全量验证

## 4. 全量验证、规格同步与文档更新

- [x] 4.1 运行全量测试 `mvn test`（含所有模块 JUnit 5 与桌面 UI Node 测试），确认全部通过且无回归
- [x] 4.2 运行 `openspec validate improve-ontology-batch-organization --strict` 确认严格校验通过，并按流程同步增量规格至 `openspec/specs/personal-ontology/spec.md`
- [x] 4.3 同步更新 `README.md`（纯英文）、`README.zh-CN.md`（简体中文）及知识功能指南文档，核对完整 `git diff` 无中英文混写
