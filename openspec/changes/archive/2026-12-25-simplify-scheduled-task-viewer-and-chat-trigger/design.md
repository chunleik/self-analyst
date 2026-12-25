## Context

定时任务已转为会话内提案驱动，右侧上下文面板提供摘要列表与「查看」弹窗。此前查看弹窗底部卡片操作栏保留了「立即运行」「查看会话」「运行历史」按钮，但点击「立即运行」后缺少直观的会话反馈，与纯会话驱动交互不一致。本设计说明将手动运行迁移到受管会话工具 `run_scheduled_task` 并保持只读查看弹窗的关键边界与并发协调。

## Goals / Non-Goals

- **Goals**
  - 移除 `#scheduled-tasks-modal` 任务卡片底部的「立即运行」「查看会话」「运行历史」及卡片内「取消运行」按钮，保留纯只读详情与自动加载的最近运行历史。
  - 在 `ScheduledTaskTools` 中新增 `run_scheduled_task`，支持用户在受管会话中直接触发已确认任务的 `MANUAL` 运行，并复用既有隔离上下文、MCP 预授权校验、预算门与单并发约束。
  - 消除会话内触发后因应用级聊天执行门冲突导致的 10 秒轮询延迟，使交互聊天结束释放执行门后后台运行立即启动。
- **Non-Goals**
  - 不移除既有受管桌面 REST API（`POST /desktop/scheduled-tasks/{id}/run`、`POST /{id}/cancel`、`GET /{id}/runs`）。
  - 不改动 SQLite 表结构、调度计算或外部 MCP 预授权 fail-closed 机制。

## Decisions

1. **直接触发工具 `run_scheduled_task` 与安全边界**
   - 仅触发已由用户在受管界面显式确认的非草稿任务（`ScheduledTaskService.triggerManualRun` 拒绝 `DRAFT`），不创建/修改配置也不新增外部 MCP 授权。
   - 通过 `RuntimeContext` 中的 `ScheduledTaskExecution` 强制校验受管桌面会话与轮次身份，禁止模型参数伪造。
   - 不将 `run_scheduled_task` 加入 `MailNativeToolGuard.LOCAL_READS` 或 `CONFIRMED_WRITES`，确保含邮箱来源会话默认拒绝；不将其加入 `SelfAnalystAgent.SCHEDULED_LOCAL_READ_TOOLS`，防止无人值守运行递归触发。
2. **无丢失唤醒的执行门释放通知**
   - 当会话内调用 `run_scheduled_task` 时，当前交互聊天仍持有 `SelfAnalystAgent.chatRunning`，后台 `ScheduledTaskRunner` 首次尝试会收到 `BUSY`。
   - 在 `ScheduledTaskRunner` 中使用 `busyWaitMonitor` + 单调递增 `gateReleaseEpoch` 替代固定 `Thread.sleep`：调用 `agentExecutor.execute` 前读取 `epochBefore`，收到 `BUSY` 后仅当 `gateReleaseEpoch == epochBefore` 且未取消时等待至多 `busyPollInterval`。
   - `SelfAnalystAgent` 在释放 `chatRunning` 时调用 `chatGateReleaseListener`（`ScheduledTaskService::onChatGateReleased`），`ScheduledTaskService.cancelActiveRun` 取消时也一并唤醒，彻底消除丢失唤醒并实现毫秒级启动与取消响应。
3. **纯只读查看弹窗与前端及时刷新**
   - `openScheduledTasksModal` 自动加载聚焦任务或全部任务的最近运行记录，仅在存在记录时只读渲染 `.scheduled-runs-list`，彻底移除卡片 `footer` / `actions`。
   - `chat.js` 在会话消息发送完成后调用 `refreshScheduledTasks({ force: true })`；`scheduled-tasks.js` 在存在 `scheduledActiveRun` 时使用 2 秒快速轮询，结束后回到既有 10 秒周期。
