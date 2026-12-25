## 1. 数据存储与调度计算

- [x] 1.1 在 `self-analyst-app/src/main/java/com/selfanalyst/scheduler/` 实现 `ScheduledTaskStore`（独立 `{memoryDir}/scheduled-tasks.db`、WAL、`synchronous=FULL`、外键、schema 版本校验、损坏保护、`scheduled_tasks` 与 `scheduled_task_runs` 事务 CRUD、任务数/字段/历史条数上限、`(task_id, scheduled_for)` 唯一约束与重启遗留 `RUNNING` 恢复），并通过 `ScheduledTaskStoreTest`（`@TempDir`）验证；运行 `mvn -pl self-analyst-app -am '-Dtest=ScheduledTaskStoreTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 通过。
- [x] 1.2 实现 `ScheduleCalculator`（基于本地 `ZoneId`/`ZonedDateTime` 支持 `once`、`daily`、`weekdays`、`weekly`、`monthly` 与标准 5 段 `cron`，包含月末日期对齐、跨午夜/闰年与 `catch_up_once` 有界窗口/单次补跑及 `skip` 逻辑），并通过 `ScheduleCalculatorTest` 验证边界条件；运行针对性测试通过。

## 2. Agent 工具、MCP 任务级预授权与安全边界

- [x] 2.1 在 `McpManager` 与 `AgentIntegrationGateway` 扩展受管定时任务工具快照与任务级预授权校验路径（绑定 `sourceId`、`toolName`、`definitionDigest`、`approvedConfigRevision` 与 `maxCallsPerRun`；每次调用前重新校验连接启用、定义摘要、配置版本与剩余次数，失效或涉及邮箱来源时 fail closed），并通过 `McpScheduledPreAuthTest` 验证放行、超限、定义变更、配置版本变更与撤权场景。
- [x] 2.2 实现 `ScheduledTaskTools`（`propose_scheduled_task` 仅创建 `DRAFT` 草稿且会话/轮次归属仅来自 `RuntimeContext`；`list_scheduled_tasks` 只读返回摘要），并在 `SelfAnalystAgent` 注册原生工具且同步到后续模型运行版本；在 `MailNativeToolGuard` 中将 `list_scheduled_tasks` 列入只读白名单并确认含邮箱来源会话拒绝 `propose_scheduled_task`；通过 `ScheduledTaskToolsTest` 与 `MailNativeToolGuardTest` 验证。
- [x] 2.3 在 `ChatSessionDeletionCoordinator` 接入定时任务协调回调：空闲绑定会话删除后自动将关联定时任务置为 `PAUSED` 并解绑 `target_session_id`，若目标会话正由定时运行占用执行门则返回 409；通过 `ChatSessionDeletionCoordinatorTest` 新增回归用例验证。

## 3. 调度执行器与生命周期集成

- [x] 3.1 在 `SelfAnalystAgent` 新增受控定时运行入口（复用独占聊天门 `chatRunning`、固定单轮模型版本租约、本地只读工具集 + 预授权 MCP 快照、干净隔离的临时 `AgentState`、动态当前本地时间注入、预算与 ChatGPT 配额门校验及显式取消支持），并在交付成功后同步追加 `(user, assistant)` 到已存在目标会话的 `AgentState` 与清理临时状态；通过 `SelfAnalystAgentScheduledRunTest` 验证。
- [x] 3.2 实现 `ScheduledTaskRunner` 与 `ScheduledTaskService`（15 秒周期唤醒、用户聊天优先的 busy 10 秒轮询/10 分钟退让宽限期与 `SKIPPED_BUSY`、180 秒单次超时且不隐式重试、手动立即运行 `MANUAL`、在途取消、绑定会话与每次新建会话交付到 `ChatSessionStore`），接入 `DesktopServer` 与 `AppSession` 启动/关闭顺序（关闭时先停调度并取消在途运行）；通过 `ScheduledTaskServiceIntegrationTest` 验证。

## 4. 受管桌面 REST API

- [x] 4.1 实现 `DesktopScheduledTaskController` 并在 `DesktopServer` 挂载 `/desktop/scheduled-tasks` 全套受管端点（列表与可预授权 MCP 目录、UI 新建、草稿确认启用、编辑/启停/重绑、手动运行、取消、删除、分页运行历史），统一校验受管桌面认证、回环来源与 64 KiB 请求体上限，并扩展中英文错误消息资源；通过 `DesktopScheduledTaskControllerTest` 验证正常、认证拒绝、409 冲突与超限场景。

## 5. 桌面会话页 UI、确认卡片与双语国际化

- [x] 5.1 新增 `self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.js` 及样式，并接入 `index.html`、`api.js`、`state.js`、`chat.js`、`deep-chat-adapter.js` 与 `locales/{zh-CN,en}.json`：在增强消息面与原生 fallback 均渲染服务端权威的定时任务草稿确认卡片（支持微调参数、勾选预授权 MCP 工具与确认/取消，不执行模型 HTML），并实现定时任务管理面板（新建/编辑/启停/立即运行/取消/删除/跳转会话/运行历史，支持中英文、窄窗口与键盘访问）。
- [x] 5.2 实现后台运行状态与新结果无感刷新（显示正在运行的定时任务与取消入口；检测到新交付结果时刷新会话列表排序、未读标记与当前会话线程，严格保留输入框文本/图片草稿、焦点与光标位置）；在 `self-analyst-app/src/test/js/` 新增 Node UI 单元测试覆盖确认卡片、管理面板、XSS 转义、焦点/草稿保护与 i18n 完整性；运行 `mvn -pl self-analyst-app '-Dtest=DesktopUi*Test' test` 及 Node 测试套件通过。
- [x] 5.3 调整定时任务交互为“右侧摘要查看 + 全程会话操作”：取消聊天区顶栏「定时任务」按钮，在 `.chat-context-panel` 底部新增全部定时任务摘要区块（名称、状态、触发规则/下次运行）及「查看」按钮；将弹窗重构为只读详情与运行历史查看器（移除独立新建/编辑/删除/暂停恢复按钮）；在后端新增 `scheduled_task_proposals`（schema v1→v2 无损迁移）、`propose_scheduled_task_update` 与 `propose_scheduled_task_delete` 工具及提案确认/取消端点，在前端渲染修改/删除确认卡片，补充 Java/Node 测试并同步主规格与中英文文档。

## 6. 文档更新、主规格同步与全量验证

- [x] 6.1 同步更新 `docs/architecture.md`、`README.md`（纯英文）与 `README.zh-CN.md`（简体中文），检查完整 diff 确认英文版无中文说明、中文版同步完整，并使用 `openspec-sync-specs` 将 5 份增量规格同步到 `openspec/specs/`。
- [x] 6.2 运行全量 `mvn test`（含 Java 与 Node 测试）及 `openspec validate --all --strict --no-interactive`，并在浏览器中手工验证中英文、窄窗口、键盘焦点、草稿确认卡片与后台结果刷新交互，记录验证证据。

## 验证记录

- **全量 Maven 测试**：`mvn test` 全部 8 个模块（含 7 个子模块）构建并通过（`BUILD SUCCESS`，耗时 2m18s）；Node 桌面 UI 测试套件 509 项中 508 通过、0 失败、1 条件跳过（含更新后的 `scheduled-tasks.test.mjs` 与 `i18n-catalog.test.mjs` 中英目录完整性校验）。
- **OpenSpec 严格校验**：`openspec validate add-chat-scheduled-tasks --strict --no-interactive` 与 `openspec validate --specs --strict --no-interactive`（全部 39 份主规格）均通过。
- **验收与归档确认**：用户已确认完成全部任务并同意归档。
