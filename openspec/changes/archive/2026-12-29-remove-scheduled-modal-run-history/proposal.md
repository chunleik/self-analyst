## Why

在定时任务只读查看弹窗（`#scheduled-tasks-modal`）中，任务卡片底部展示了一组不可点击的运行历史条目（`.scheduled-runs-list`），用户看到这些记录会预期可以点开查看当次结果或跳转对应会话，实际点击却无任何响应，造成困惑且挤占详情视图空间。按用户确认的方向，应直接移除弹窗中的运行历史列表界面，使查看弹窗聚焦于任务定义与上次运行状态摘要；用户仍可在会话中通过 `list_scheduled_tasks` 或受管管理接口查询运行历史。

## What Changes

本变更为行为修改（前端定时任务只读查看弹窗界面简化，非新后端能力或基线迁移）：

- **移除查看弹窗中的运行历史列表区域与前端拉取**：
  - 从 `self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.js` 的 `renderScheduledTasksModal()` 中移除 `.scheduled-runs-list` / `.scheduled-run-row` 渲染逻辑。
  - 从 `openScheduledTasksModal()` 及 `scheduledUiState` 中移除不再使用的运行历史缓存（`runsCache`）、请求函数（`loadScheduledTaskRuns`）及状态样式辅助函数（`scheduledRunStatusClass`），打开弹窗时不再额外发起 `GET /desktop/scheduled-tasks/{id}/runs` 请求。
  - 从 `self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.css` 中清理仅用于弹窗运行历史列表的 `.scheduled-runs-list`、`.scheduled-run-row`、`.scheduled-run-meta` 与 `.scheduled-run-status*` 样式。
- **保留其余详情与后端运行历史能力**：
  - 查看弹窗继续只读展示任务名称、状态胶囊、触发规则/时区、下次运行时间、上次运行状态（及错误码）、错过处理、结果投放、完整提示词和已预授权外部工具，且不渲染任何卡片操作按钮。
  - 后端 SQLite 运行账本（`scheduled_task_runs`）、`GET /desktop/scheduled-tasks/{id}/runs` 受管分页接口与 Agent 只读工具 `list_scheduled_tasks` 的最近运行摘要保持不变。
- **同步规格、测试与架构文档**：
  - 更新 `desktop-chat` 规格中 `SPEC-CHAT-SCH-001` 关于查看弹窗展示范围的表述，更新 Node 前端测试与 `docs/architecture.md`。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

- `desktop-chat`: 更新 `SPEC-CHAT-SCH-001`，明确右侧上下文面板「查看」打开的纯只读详情弹窗仅展示任务定义与状态信息（完整提示词、预授权工具、下次运行与上次状态摘要等），不再自动加载或渲染运行历史列表。

## Impact

- **前端代码与测试**：`self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.js`、`self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.css`、`self-analyst-app/src/test/js/scheduled-tasks.test.mjs`。
- **规格与文档**：`openspec/specs/desktop-chat/spec.md`、`docs/architecture.md`。
- **不受影响范围**：不改动 Java 后端（`ScheduledTaskStore`、`ScheduledTaskService`、`ScheduledTaskRunner`、`ScheduledTaskTools`、`DesktopScheduledTaskController`）、`scheduled-tasks` 主规格（`SPEC-SCH-005` 的接口与会话查询能力保留）、`README.md` / `README.zh-CN.md` 或 Rust/Tauri 外壳。
