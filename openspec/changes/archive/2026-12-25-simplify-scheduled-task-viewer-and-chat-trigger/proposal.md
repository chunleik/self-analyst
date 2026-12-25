## Why

在定时任务只读查看弹窗中，底部卡片操作栏保留了「立即运行」「查看会话」「运行历史」三个按钮，但点击「立即运行」后弹窗不会关闭或跳转，用户难以感知结果去向；同时全部定时任务管理已转向会话内驱动，弹窗应当回归纯只读详情展示，并允许用户直接在受管会话中向助手发起立即运行与查询最近运行记录。

## What Changes

本变更为行为修改（结合新增会话内触发工具与前端只读弹窗简化，非基线迁移）：

- **移除定时任务查看弹窗中的卡片底部按钮**：从 `#scheduled-tasks-modal` 的任务卡片中移除「立即运行」「查看会话」「运行历史」以及卡片内「取消运行」按钮与底部操作栏，使查看弹窗成为纯只读详情与最近运行记录视图；在途运行的取消入口继续保留在会话页运行状态横幅 `#scheduled-task-running-banner`。
- **支持在受管会话中直接触发定时任务立即运行**：为 Agent 新增原生工具 `run_scheduled_task`，允许用户在未含邮箱来源的受管桌面会话中直接要求助手立即运行已确认的定时任务（产生 `MANUAL` 运行记录且不消费未来计划槽位）；同步扩展只读工具 `list_scheduled_tasks`，返回 `lastRunAt`、`lastErrorCode` 与最近 5 条运行记录摘要。
- **优化会话触发后的执行门唤醒与前端刷新**：交互聊天释放应用级执行门时立即唤醒因忙碌退让的后台定时运行（避免等待 10 秒轮询间隔）；前端在会话发送完成后立即刷新定时任务状态，并在存在活跃运行时以更短间隔轮询以便及时呈现运行横幅与结果。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

- `scheduled-tasks`: 更新 `SPEC-SCH-005`，明确支持通过受管会话触发手动立即运行（`MANUAL`）、通过运行状态横幅取消在途运行及分页查看运行历史。
- `agent-runtime`: 更新 `SPEC-AGT-SCH-001`，纳入 `run_scheduled_task` 工具的注册、受管上下文校验、`DRAFT` 拒绝、含邮箱来源会话拒绝、无人值守运行隔离及执行门释放即时唤醒契约，以及 `list_scheduled_tasks` 的最近运行摘要返回。
- `desktop-chat`: 更新 `SPEC-CHAT-SCH-001`，明确右侧上下文面板「查看」弹窗为纯只读详情与最近运行记录展示，不渲染「立即运行」「查看会话」「运行历史」或卡片底部操作按钮，提示文案引导在会话中新建、修改、删除或立即运行。

## Impact

- **后端代码**：`self-analyst-app` 中 `ScheduledTaskTools`、`ScheduledTaskRunner`、`ScheduledTaskService`、`SelfAnalystAgent`、`DesktopServer` 及相关单元测试（`ScheduledTaskToolsTest`、`ScheduledTaskServiceIntegrationTest`、`MailNativeToolGuardTest`）。既有受管桌面 REST API（`POST /desktop/scheduled-tasks/{id}/run`、`POST /{id}/cancel`、`GET /{id}/runs`）保持兼容不变。
- **前端代码**：`self-analyst-app/src/main/resources/desktop-ui/` 下 `scheduled-tasks.js`、`chat.js`、`locales/zh.json`、`locales/en.json` 及 `src/test/js/scheduled-tasks.test.mjs`。
- **文档与规格**：同步更新 `openspec/specs/{scheduled-tasks,agent-runtime,desktop-chat}/spec.md`、`README.md`、`README.zh-CN.md` 与 `docs/architecture.md`。
