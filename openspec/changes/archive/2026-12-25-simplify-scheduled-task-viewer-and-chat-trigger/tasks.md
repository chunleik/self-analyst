## 1. 后端工具与执行门唤醒

- [x] 1.1 更新 `ScheduledTaskRunner.java` 与 `ScheduledTaskService.java`：用带 `gateReleaseEpoch` 的条件监视器等待替代 `BUSY` 固定 `Thread.sleep`，新增 `onChatGateReleased()` 并在 `cancelActiveRun()` 时同步唤醒。
- [x] 1.2 更新 `SelfAnalystAgent.java`：新增 `chatGateReleaseListener` 回调并在所有 `chatRunning` 释放点触发，重载 `registerScheduledTaskTools(store, manualRunTrigger)`，确保 `run_scheduled_task` 不进入 `SCHEDULED_LOCAL_READ_TOOLS`。
- [x] 1.3 更新 `ScheduledTaskTools.java` 与 `DesktopServer.java`：新增 `run_scheduled_task` 工具（校验受管桌面上下文、拒绝未确认草稿与服务不可用、返回运行与交付元数据），扩展 `list_scheduled_tasks` 返回 `lastRunAt`、`lastErrorCode` 与最近 5 条 `recentRuns`，并在 `DesktopServer` 中完成服务与门释放监听器接线。

## 2. 前端只读查看弹窗与刷新优化

- [x] 2.1 更新 `self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.js`：移除查看弹窗任务卡片中的 `footer` 及「立即运行」「查看会话」「运行历史」「取消运行」按钮，改为弹窗打开时自动加载最近运行记录（仅非空时只读展示），并在存在活跃运行时启用 2 秒快速轮询。
- [x] 2.2 更新 `self-analyst-app/src/main/resources/desktop-ui/chat.js` 与 `locales/{zh,en}.json`：在会话发送完成后触发 `refreshScheduledTasks({ force: true })`，并更新中英文 `scheduled.chatManagedHint` 引导在会话中新建、修改、删除或立即运行。

## 3. 测试与验证

- [x] 3.1 补充 Java 测试：`ScheduledTaskToolsTest`（`run_scheduled_task` 与 `list_scheduled_tasks` 最近运行摘要）、`ScheduledTaskServiceIntegrationTest`（`onChatGateReleased` 立即唤醒 `BUSY` 退让运行）、`MailNativeToolGuardTest`（含邮箱来源会话拒绝 `run_scheduled_task`）。
- [x] 3.2 更新前端 Node 测试 `self-analyst-app/src/test/js/scheduled-tasks.test.mjs`：断言查看弹窗任务卡片不再渲染任何底部操作按钮，且自动加载并展示只读运行历史胶囊。
- [x] 3.3 运行针对性 Java/Node 测试及全量 `mvn test`，确认全部通过。

## 4. 规格同步、文档更新与归档

- [x] 4.1 运行 `openspec validate "simplify-scheduled-task-viewer-and-chat-trigger" --strict` 确认变更产物合法。
- [x] 4.2 将增量规格同步至主规格 `openspec/specs/{scheduled-tasks,agent-runtime,desktop-chat}/spec.md`，并同步更新 `README.md`（英文）、`README.zh-CN.md`（简体中文）与 `docs/architecture.md`。
- [x] 4.3 归档变更并运行 `openspec validate --strict` 确认主规格校验通过。
