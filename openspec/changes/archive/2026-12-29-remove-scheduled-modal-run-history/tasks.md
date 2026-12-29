## 1. 移除定时任务查看弹窗中的运行历史列表界面

- [x] 1.1 修改 `self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.js`：从 `renderScheduledTasksModal()` 移除 `.scheduled-runs-list` / `.scheduled-run-row` 渲染，从 `openScheduledTasksModal()` 移除 `loadScheduledTaskRuns(...)` 调用，并清理不再使用的 `runsCache`、`loadScheduledTaskRuns` 与 `scheduledRunStatusClass`，确认弹窗仍保留任务详情（名称、状态、触发规则、下次运行、上次状态摘要、错过处理、结果投放、提示词与已预授权外部工具）且不发起 `/runs` 请求。
- [x] 1.2 修改 `self-analyst-app/src/main/resources/desktop-ui/scheduled-tasks.css`：移除仅用于弹窗运行历史列表的 `.scheduled-runs-list`、`.scheduled-run-row`、`.scheduled-run-meta` 与 `.scheduled-run-status*` 样式规则，确认其余卡片与弹窗样式保持主题变量一致且无硬编码颜色。

## 2. 更新测试、主规格与架构文档

- [x] 2.1 更新 `self-analyst-app/src/test/js/scheduled-tasks.test.mjs`：调整 CSS 与弹窗测试断言，验证打开弹窗（含聚焦单任务与查看全部任务）时既不请求 `/runs` 也不渲染 `.scheduled-runs-list` / `.scheduled-run-row` / `.scheduled-run-status`，同时仍保留聚焦高亮、提示词展示与无操作按钮约束；运行 `node --test self-analyst-app/src/test/js/scheduled-tasks.test.mjs` 验证通过。
- [x] 2.2 同步主规格 `openspec/specs/desktop-chat/spec.md`（`SPEC-CHAT-SCH-001`）并更新 `docs/architecture.md` 中关于定时任务查看弹窗的表述；运行 `openspec validate remove-scheduled-modal-run-history --strict` 与 `openspec validate --all --strict` 验证规格通过。
- [x] 2.3 运行针对性前端与打包校验（`node --test self-analyst-app/src/test/js/scheduled-tasks.test.mjs self-analyst-app/src/test/js/i18n-catalog.test.mjs`），确认全部通过且未改动无关文件。
