## Context

三个问题均在本地桌面时间轴与后台 Wiki 摘要链路中暴露，横跨 `self-analyst-wiki` 与 `self-analyst-app` 两个模块。

## Goals / Non-Goals

**Goals:**
- 应用正常关闭中断 `WikiWorker` 生成调用时，不把条目错误标记为 `FAILED` 或递增 `retry_count`。
- 看板时间轴对 `interrupted`、`transport`、`timeout` 提供清晰自动重试文案，并在折叠状态直接显示条目自身的有效下次重试时间。
- 修复 `SummarySnapshotStore` 无法序列化 `java.time.Instant` 的问题，确保含 `repairTarget` 的快照可稳定落盘且不阻断当前窗增强准入。

**Non-Goals:**
- 不改变 `WikiRepairService.repairable(...)` 对真正 `FAILED` 或周期额度耗尽条目的可修复范围。
- 不改变 `WikiWorker` 每轮处理单条目的调度优先级与退避算法。
- 不修改数据库表结构或 `WikiSummaryPipeline` 的预算结算语义。

## Decisions

1. **`WikiWorker` 引入独立 `shuttingDown` 原子标志**：
   - 现有单元测试（如 `workerCapturesPolicyOncePerPeriodWithoutChangingPreviouslyGeneratedSummary`）会不调用 `start()` 而直接反射调用 `processEntry`，此时 `running` 为 `false`。若直接判断 `!running.get()` 会影响未启动实例的测试行为。
   - 新增 `shuttingDown`（`start()` 置 `false`，`shutdown()` 在 `executor.shutdownNow()` 前置 `true`），在 `CallFailure(INTERRUPTED)` 以及 `!generated && !published && isInterrupted(e)` 分支中判断 `shuttingDown.get()`，命中时仅记录 debug 日志并直接返回，不调用 `recordFailure`，也不掩盖 `generated == true` 后的真实 `publish_failed`。
2. **折叠态展示自身重试时间且详情不重复**：
   - `agent.js` 为 `interrupted` / `transport` / `timeout` 增加对应 i18n 键（中英文同步维护）。
   - 提取 `formatRetryTime(progress)`，折叠区为 `history.generationProgress` 直接渲染下次重试时间，展开详情区传 `includeRetryAt = false` 避免重复，而 `dependencies` 仍保留默认 `includeRetryAt = true` 在详情区展示。
3. **`SummarySnapshotStore` 启用 `JavaTimeModule` 并输出 ISO-8601 字符串**：
   - 与同模块 `TaskStore`、`ChatSessionStore` 一致，配置 `.registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)`。
   - 禁用数字时间戳是必需的，因为前端 `validSummaryRepairTarget` 使用 `Date.parse(target.periodStart)` 校验时间字符串。

## Risks / Trade-offs

- **关闭时预算结算仍保留**：`WikiSummaryPipeline.call()` 在捕获 `InterruptedException` 时会先对在途调用做保守结算，本改动保留该结算逻辑以遵守 `SPEC-WIKI-GEN-025`，仅避免把条目本身标为 `FAILED`。
- **老快照兼容**：本次仅修复写入序列化格式，已落盘旧快照结构不变，读取完全向后兼容。
