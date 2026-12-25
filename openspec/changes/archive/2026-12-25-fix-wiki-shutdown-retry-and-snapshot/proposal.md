## Why

排查本地桌面时间轴“上午摘要生成失败”时发现三个相互关联的缺陷：
1. 应用正常退出时，`WikiWorker.shutdown()` 调用 `executor.shutdownNow()` 中断正在进行的 LLM 摘要请求，`WikiWorker.processEntry()` 将退出中断按普通失败落库为 `FAILED`、增加 `retry_count` 并设置退避时间，导致重启后在轮到重试前误报“摘要生成失败”。
2. 桌面时间轴前端对 `interrupted`、`transport`、`timeout` 等可自动重试状态未提供对应说明，一律回退为“摘要生成失败，详情显示已保存的重试信息。”，且重试时间隐藏在默认折叠的详情区中。
3. `SummarySnapshotStore` 的 `ObjectMapper` 未注册 `JavaTimeModule`，当时间轴条目包含携带 `Instant` 时间戳的 `repairTarget` 时，快照持久化持续失败，并连带阻断 `DesktopSummaryAssembler` 的当前窗增强准入。

## What Changes

- **行为修改（`llm-wiki`）**：`WikiWorker` 区分应用正常关闭中断与运行期失败；关闭期间触发的中断不再将条目改为 `FAILED`、增加 `retry_count` 或写入退避时间，而是保留原状态（`PENDING` 保持 `PENDING`，既有 `FAILED` 保留原错误与重试时间）并保留已结算预算与检查点。
- **行为修改（`desktop-summary`）**：
  - `SummarySnapshotStore` 注册 `JavaTimeModule` 并禁用时间戳数字序列化，使包含 `repairTarget`（`Instant` 字段）的摘要快照可以正常以 ISO-8601 字符串原子写入与恢复。
  - 看板时间轴为 `interrupted`、`transport`、`timeout` 提供对应的中英文自动重试提示文案，并在条目折叠状态直接展示有效的非暂停下次重试时间（详情区不重复渲染）。

## Capabilities

### New Capabilities

### Modified Capabilities

- `llm-wiki`: 细化 `SPEC-WIKI-WKR-001..023` 关闭中断时的状态与重试计数保留契约。
- `desktop-summary`: 细化 `SPEC-DSUM-SNAP-001` 含 `Instant` 修复目标的快照序列化与恢复契约，以及 `SPEC-DSUM-FALL-002` 可自动重试状态文案与折叠态重试时间展示契约。

## Impact

- 受影响模块与文件：
  - `self-analyst-wiki`: `WikiWorker.java`、`WikiWorkerTest.java`
  - `self-analyst-app`: `SummarySnapshotStore.java`、`SummarySnapshotStoreTest.java`、`desktop-ui/agent.js`、`desktop-ui/locales/zh.json`、`desktop-ui/locales/en.json`、`src/test/js/summary-load.test.mjs`
- 不涉及数据库 schema 变更，不破坏现有快照与 API 兼容性。
