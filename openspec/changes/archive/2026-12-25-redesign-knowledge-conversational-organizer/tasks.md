## 1. 本体核心存储与批量事务扩展（`self-analyst-ontology`）

- [x] 1.1 按新模型更新 `self-analyst-ontology/src/main/java/com/selfanalyst/ontology/Ontology.java` 与 `OntologyStore.java`（在 `UserState` 中定义 `dismissedActivities` 与有界 `PreferenceRule` 列表，将 `PRAGMA user_version` 升级为 `2`，并定义 `BatchPlan`、`BatchResult` 及 `WorkspaceView` 数据结构），通过 `mvn -pl self-analyst-ontology '-Dtest=OntologyServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证模型与存储边界校验。
- [x] 1.2 在 `self-analyst-ontology/src/main/java/com/selfanalyst/ontology/OntologyService.java` 中实现 `workspace(...)` 聚合查询、`assignActivity(activityId, projectId)`、`setActivityDismissed(id, dismissed)`、`deletePreference(id)`、`applyBatch(BatchPlan)` 原子提交及基于快照比对的 `undoBatch(undoToken)`（冲突时抛出明确冲突异常），并确保已折叠杂项不计入待整理数量且在刷新/重启后保留；更新 `OntologyServiceTest.java` 并运行针对性测试通过。

## 2. AI 会话澄清编排服务（`self-analyst-app`）

- [x] 2.1 新增 `self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java`，复用 `SelfAnalystAgent.plainTask()` 实现内存态有界 TTL 会话（`start` 生成 2～4 个高杠杆问题卡片、`answer` 支持选项/自由文本/回退重选并产出结构化草案、`apply` 校验后调用 `OntologyService.applyBatch`、`undo` 调用 `OntologyService.undoBatch`），严格执行 JSON 解析约束、白名单 ID 校验、隐私输入边界与无模型/额度耗尽降级。
- [x] 2.2 新增 `self-analyst-app/src/test/java/com/selfanalyst/ontology/OntologyClarificationServiceTest.java`，覆盖正常 3 问聚类、自由文本补充、重选回退、非法/编造 ID 拦截、模型不可用与预算耗尽错误返回及冲突撤销，通过 `mvn -pl self-analyst-app -am '-Dtest=OntologyClarificationServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。

## 3. 桌面 HTTP 接口与服务装配

- [x] 3.1 重写 `self-analyst-app/src/main/java/com/selfanalyst/desktop/controller/DesktopOntologyController.java` 并更新 `self-analyst-app/src/main/java/com/selfanalyst/desktop/DesktopServer.java`，注入 `OntologyClarificationService`，移除旧版桌面专用路由，提供 `GET /desktop/ontology/status`、`GET /desktop/ontology/workspace`、`POST /desktop/ontology/activities/{id}/assign`、`POST /desktop/ontology/activities/{id}/dismiss`、`POST /desktop/ontology/clarify/start`、`POST /desktop/ontology/clarify/{sessionId}/answer`、`POST /desktop/ontology/clarify/{sessionId}/apply`、`POST /desktop/ontology/clarify/undo` 与 `DELETE /desktop/ontology/preferences/{id}`。
- [x] 3.2 重写 `self-analyst-app/src/test/java/com/selfanalyst/events/DesktopOntologyHttpTest.java`，覆盖工作区聚合查询、澄清完整流程、单条改归属、杂项折叠恢复、偏好删除、409 撤销冲突与 503 无模型降级响应，运行 `mvn -pl self-analyst-app -am '-Dtest=DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 通过。

## 4. 桌面「知识」页重构与国际化

- [x] 4.1 重写 `self-analyst-app/src/main/resources/desktop-ui/ontology.js` 与 `self-analyst-app/src/main/resources/desktop-ui/ontology.css`，实现极简「按项目 / 按日期」结果视图、顶部待整理提醒横幅、右侧会话澄清抽屉（问题卡片、受影响记录折叠预览、重选、自由文本输入、草案预览与确认应用）、单条项目胶囊原地微调、已折叠杂项展开恢复、已记住偏好规则面板与撤销提示，并保持无障碍键盘操作、非纯颜色状态标识及安全文本渲染。
- [x] 4.2 更新 `self-analyst-app/src/main/resources/desktop-ui/locales/zh.json` 与 `self-analyst-app/src/main/resources/desktop-ui/locales/en.json` 中 `ontology.*` 词条，移除废弃旧词条并确保中英文无缺失键。
- [x] 4.3 重写 `self-analyst-app/src/test/js/ontology.test.mjs` 与 `self-analyst-app/src/test/js/ontology-style.test.mjs`，覆盖视角切换、澄清抽屉全流程、撤销、单条项目胶囊微调、杂项折叠恢复、偏好删除、无模型降级、开关隐藏行为及中英文文案检查，运行 `node --test self-analyst-app/src/test/js/ontology.test.mjs self-analyst-app/src/test/js/ontology-style.test.mjs` 通过。

## 5. 全量验证与文档同步

- [x] 5.1 运行 `mvn test` 验证全仓库 Java（含 Agent 只读本体工具）与桌面 UI Node 测试套件全部通过。
- [x] 5.2 运行 `openspec validate "redesign-knowledge-conversational-organizer" --strict` 确认 OpenSpec 校验通过，并更新 `docs/personal-ontology.md` 说明新版工作项目视图、会话澄清整理、杂项折叠与自然语言偏好规则。
