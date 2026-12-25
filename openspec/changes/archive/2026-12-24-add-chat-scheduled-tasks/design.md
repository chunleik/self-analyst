## Context

SelfAnalyst 是本地优先的桌面个人活动分析应用，会话权威数据存放在 `{memoryDir}/chat-sessions/chat.db`，Agent 模型历史按 `(userId=desktop, sessionId)` 保存在独立 `AgentStateStore`，所有聊天轮次共享 `SelfAnalystAgent` 的应用级独占执行门（`chatRunning`），外部 MCP 调用通过 `McpManager` 与 `ApprovalRegistry` 逐次弹窗确认。变更动机与范围见 [proposal.md](proposal.md)，行为契约见各增量规格 `specs/*/spec.md`。

本次设计需要跨越存储、调度、Agent 运行时、MCP 授权、会话删除协调与桌面 UI 六个边界，并确保在“每天工作日 15:05 总结今日 A 股信息”这类需要联网搜索 MCP 的场景下既能无人值守跑通，又守住 SelfAnalyst 的安全与资源边界。

## Goals / Non-Goals

**Goals:**
- 在 `self-analyst-app` 中新增独立 `com.selfanalyst.scheduler` 子系统，不引入新 Maven/Rust 依赖，不改动 Tauri 壳。
- 以独立 SQLite（`{memoryDir}/scheduled-tasks.db`）持久化任务定义与运行账本，保证重启恢复与 `(taskId, scheduledFor)` 幂等防重。
- 设计安全可控的任务级外部 MCP 预授权校验机制，支持无人值守联网搜索等已批准工具，同时在定义/配置变更或撤权时 fail-closed。
- 保证每次定时运行在干净隔离的推理上下文中执行，并将结果原子交付到目标会话且无缝衔接后续追问。
- 复用现有独占聊天门与模型租约，确保用户交互聊天优先、支持取消、遵守预算与优雅关闭。

**Non-Goals:**
- 不替代或改动人工待办清单 `TaskStore`（`tasks.json`）。
- 不内置易过期的中国股市或全球法定节假日日历（A 股场景通过 `weekdays` + 提示词说明“休市则简短说明休市”解决）。
- 首期不新增系统级桌面弹窗通知插件（不引入 `tauri-plugin-notification`），不改动 Rust/Tauri 壳。
- 首期不支持定时任务读取邮箱、发送邮件或修改本地配置/长期记忆，也不提供云端托管触发。

## Decisions

### 1. 独立存储 `{memoryDir}/scheduled-tasks.db`
- **选择**：沿用 `ontology.db` 与 `wiki-generation.db` 模式，在 `ScheduledTaskStore` 中使用独立 SQLite 数据库（WAL、`synchronous=FULL`、`foreign_keys=ON`、schema 版本 2，支持从 v1 无损增量迁移）。
- **表结构要点**：
  - `scheduled_tasks`：`id`（hex16）、`name`、`prompt`、`status`（`DRAFT` / `ENABLED` / `PAUSED`）、`schedule_kind`（`once`/`daily`/`weekdays`/`weekly`/`monthly`/`cron`）、`schedule_spec_json`、`timezone`、`misfire_policy`（`catch_up_once` / `skip`）、`misfire_window_minutes`（默认 120）、`delivery_mode`（`bound_session` / `new_session_per_run`）、`target_session_id`（可空）、`source_session_id`（草稿发起会话）、`source_turn_id`（草稿发起用户轮次）、`allowed_mcp_tools_json`（JSON 数组：`[{sourceId, toolName, definitionDigest, approvedConfigRevision, maxCallsPerRun}]`）、`next_run_at`、`last_run_at`、`last_run_status`、`last_error_code`、`created_at`、`updated_at`。
  - `scheduled_task_runs`：`id`（hex16）、`task_id`（外键级联删除）、`scheduled_for`（ISO 时间或可空；当 `trigger_type IN ('SCHEDULED','CATCH_UP')` 时通过唯一索引 `(task_id, scheduled_for)` 保证幂等）、`trigger_type`（`SCHEDULED` / `CATCH_UP` / `MANUAL`）、`status`（`RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED` / `SKIPPED_BUSY` / `SKIPPED_BUDGET` / `SKIPPED_QUOTA` / `SKIPPED_LLM_UNAVAILABLE` / `SKIPPED_AUTH_REVOKED`）、`result_session_id`、`result_user_msg_id`、`result_assistant_msg_id`、`error_code`、`error_message`、`started_at`、`finished_at`。
  - `scheduled_task_proposals`：`id`（hex16）、`action`（`UPDATE` / `DELETE`）、`task_id`（不设 `ON DELETE CASCADE`，确保已确认删除的提案卡片在会话历史中保留“已删除”状态）、`status`（`PENDING` / `APPLIED` / `CANCELLED`）、`source_session_id`、`source_turn_id`、`payload_json`、`created_at`、`updated_at`。
- **服务端上限**：任务总数上限 50；提案表保留上限 200（超限时优先裁剪最旧非 `PENDING` 记录）；名称 ≤ 128 code point；提示词 ≤ 8,000 code point；单任务预授权 MCP 工具 ≤ 16 项，单工具默认单次调用上限 8（可配 1..20）；单任务保留最近 100 条运行记录（写入新记录时同事务裁剪最旧记录）；管理接口请求体 ≤ 64 KiB。
- **备选方案**：直接把表塞进 `chat.db`。未采用原因：`ChatSessionStore` 已超 2,000 行且承担高频聊天事务与 FTS 维护，独立库职责更清晰，且只需在 `ChatSessionDeletionCoordinator` 中注入轻量回调（类似现有 `repairs::deleteSession`）即可完成跨库协调。

### 2. 调度计算与补跑（`ScheduleCalculator`）
- **选择**：纯函数 `ScheduleCalculator`，所有触发时间以任务保存的 `ZoneId`（默认系统本地时区）通过 `ZonedDateTime` 计算并转换为 UTC `Instant` 持久化为 `next_run_at`。
- **补跑逻辑（`catch_up_once`）**：调度器启动或心跳轮询（每 15 秒扫描 `status='ENABLED' AND next_run_at <= now`）发现任务过期时：
  - 若 `misfire_policy == skip`：直接计算大于 `now` 的下一个未来槽位并更新 `next_run_at`，不执行。
  - 若 `misfire_policy == catch_up_once`：计算 `<= now` 的**最近一个**计划槽位 `latestSlot`；若 `now - latestSlot <= misfire_window_minutes`（默认 120 分钟），则以 `trigger_type=CATCH_UP` 尝试抢占 `(taskId, latestSlot)` 并执行 1 次；无论是否落入窗口，均将 `next_run_at` 推进到 `> now` 的下一次未来槽位，杜绝长假回归后连环补跑。
- **幂等性**：执行前先在 `scheduled_task_runs` 中插入 `status='RUNNING'` 行；若 `(task_id, scheduled_for)` 唯一约束冲突则视为已处理并跳过。进程异常崩溃遗留的 `RUNNING` 记录在下次启动恢复时统一结算为 `FAILED`（`error_code='interrupted_by_restart'`）。

### 3. 隔离推理上下文与目标会话交付（含后续追问衔接）
- **选择**：**执行隔离 + 交付同步**两段式设计：
  1. **推理阶段**：`ScheduledTaskRunner` 为本次运行生成临时隔离 `ephemeralSessionId`（不复用目标会话的历史 `AgentState`，避免旧日行情污染本次推理与无谓上下文压缩），通过 `RuntimeContext` 注入当前本地日期时间与定时任务只读/预授权工具快照，调用 `SelfAnalystAgent` 在独占聊天门内完成推理。
  2. **交付阶段**：推理成功后（在释放独占门前）：
     - 若 `delivery_mode == new_session_per_run`：通过 `ChatSessionStore` 创建新会话（标题如 `{taskName} · yyyy-MM-dd`，`source='scheduled'`），再写入本轮触发消息与助手结果。
     - 若 `delivery_mode == bound_session`：确认目标会话存在且未在 `pending_deletions` 中，在 `chat.db` 单事务中原子追加 `user`（触发标识与本次任务提示摘要）和 `assistant`（模型最终结果）两条 canonical 消息，更新 `updatedAt`、递增 `generation` 并记录该会话的未读定时交付标记。
     - **后续追问衔接**：若目标会话在 `AgentStateStore` 中已有持久化的 `AgentState` 槽位，则在独占门内将本次交付的 `(user, assistant)` 两条 `Msg` 追加并保存到目标会话的 `AgentState`（若目标会话尚无 `AgentState` 槽位，后续首次交互聊天会按现有 `seedSessionHistoryIfAbsent` 自动从 `chat.db` 导入，包含本次交付结果）。推理结束后立即清理临时 `ephemeralSessionId` 的状态缓存与临时文件，不留垃圾状态。
- **备选方案**：直接在目标会话的 `AgentState` 中运行定时任务。未采用原因：连续运行多天后目标会话历史会迅速膨胀触发压缩，且昨日行情/搜索结果极易污染当日回答并浪费 token。

### 4. 任务级外部 MCP 预授权与安全边界
- **扩展点**：在 `AgentIntegrationGateway.TurnContext`（或新增 `ScheduledToolPolicy`）中区分交互式桌面轮次与受管定时运行，并在 `McpManager` 中增加任务级预授权校验路径：
  - 定时运行快照阶段：`McpManager` 仅暴露 `allowed_mcp_tools_json` 中显式列出、当前连接仍 `enabled`、目录在线且 `digest(tool) == definitionDigest` 且 `config.revision() == approvedConfigRevision` 的外部 MCP 工具，**不暴露邮箱工具、写操作工具或未勾选的其它 MCP 工具**。
  - 定时运行调用阶段：每次调用前先扣减本次运行剩余调用计数（超限抛出 `scheduled_mcp_call_limit`），再重新核对连接启用状态、最新 `listTools()` 摘要和配置版本未变化；满足条件时跳过 `ApprovalRegistry` 弹窗直接执行，否则立即 fail closed（返回 `scheduled_mcp_revoked`，并将本次运行标为 `SKIPPED_AUTH_REVOKED` / 失败原因提示用户重新确认）。
- **原生工具安全**：
  - 定时运行仅向临时 `Toolkit` 注入受隐私策略约束的本地只读工具（`EventQueryTools`、`WikiTools`、`FileTools`、`OntologyTools` 及只读 `MemoryTools` 查询与 `list_scheduled_tasks`），不注入 `ConfigTools`、记忆写入或 `propose_scheduled_task` / `propose_scheduled_task_update` / `propose_scheduled_task_delete`（防止定时任务递归自创建/篡改定时任务）。
  - 在交互式会话中，将 `list_scheduled_tasks` 加入 `MailNativeToolGuard.LOCAL_READS`；`propose_scheduled_task`、`propose_scheduled_task_update` 与 `propose_scheduled_task_delete` 均不在 `LOCAL_READS` 和 `CONFIRMED_WRITES` 中，因此含邮箱来源的会话自动 fail-closed 拒绝调用，防止邮件内容诱导创建、修改或删除定时任务。

### 5. 独占聊天门协调、取消与优雅关闭
- **Busy 退让**：`SelfAnalystAgent` 新增受控定时执行入口（复用 `chatRunning`、`runtimes.acquire()` 固定单轮模型版本、`UsageMeter` 与 `ChatGptInferenceGate` 检查）。若 `chatRunning` 已被交互式聊天占用，调度器不报错也不抢占，而是每 10 秒重试获取门，最长等待 10 分钟；超时则将本次运行记为 `SKIPPED_BUSY`。
- **可取消性**：定时运行期间记录当前活动任务 ID 与取消句柄；用户可通过 `/desktop/scheduled-tasks/{id}/cancel` 随时中止当前定时运行并迅速释放 `chatRunning`，从而立即恢复交互式聊天。
- **单次超时与不隐式重试**：定时运行单次总超时 180 秒（与普通聊天一致）；失败、超时或取消均直接写入运行账本，不做后台自动重试。
- **关闭顺序（`AppSession.close()`）**：在关闭 `DesktopServer`、watchers 和 `SelfAnalystAgent` 之前，先调用 `scheduledTaskService.close()`——拒绝新触发、取消在途运行并等待其释放门与结算账本（有界等待），最后关闭 `ScheduledTaskStore`。

### 6. REST API 与前端交互设计
- **后端控制器**：`DesktopScheduledTaskController` 挂载于 `DesktopServer`，所有端点统一要求受管桌面认证（`managedDesktop` + 回环来源校验）：
  - `GET /desktop/scheduled-tasks`：返回任务列表、会话变更提案列表（`proposals`）、当前运行中任务摘要（含 `taskId`/`runId`/`name`）以及当前可供预授权的已批准外部 MCP 工具清单（含 `sourceId`/`toolName`/`definitionDigest`/`configRevision`/`description`）。
  - `POST /desktop/scheduled-tasks`：保留受管直接创建接口。
  - `POST /desktop/scheduled-tasks/{id}/confirm`：确认并启用 `DRAFT` 草稿（接受用户在卡片上微调后的名称、时间、提示词、交付方式及显式勾选的预授权 MCP 工具列表）。
  - `POST /desktop/scheduled-tasks/proposals/{id}/confirm`：确认并应用 `UPDATE` 或 `DELETE` 会话提案（`UPDATE` 支持用户在卡片上微调字段与预授权 MCP 工具；`DELETE` 运行中返回 409）。
  - `DELETE /desktop/scheduled-tasks/proposals/{id}`：取消并移除待确认的会话提案。
  - `PUT /desktop/scheduled-tasks/{id}`：保留受管更新接口。
  - `POST /desktop/scheduled-tasks/{id}/run`：手动立即触发一次（`MANUAL`）。
  - `POST /desktop/scheduled-tasks/{id}/cancel`：取消正在执行的定时运行。
  - `DELETE /desktop/scheduled-tasks/{id}`：删除任务及其运行历史（运行中返回 409）。
  - `GET /desktop/scheduled-tasks/{id}/runs?limit=20&offset=0`：分页查询运行历史。
- **前端接入（`desktop-ui/scheduled-tasks.js` + `chat.js` + `deep-chat-adapter.js`）**：
  - **会话内确认卡片**：通过定时任务列表与提案列表按 `(sourceSessionId, sourceTurnId)` 关联到对应助手回复之后渲染新建（`DRAFT`）、修改（`UPDATE`）与删除（`DELETE`）结构化确认卡片，完全由本地转义 DOM 模板构建，兼容 `deep-chat` 与原生 fallback。
  - **右侧摘要区块与只读查看弹窗**：移除聊天区顶栏右侧的“定时任务”按钮；在右侧上下文面板（`.chat-context-panel`）底部新增“定时任务”区块，展示全部定时任务摘要（名称、状态、触发规则、下次运行）及一个「查看」按钮。点击「查看」或摘要条目打开只读详情与运行历史弹窗（支持查看完整提示词、预授权工具、运行历史、跳转目标会话、立即运行与取消运行；不提供独立的新建/编辑/删除/启停按钮，引导通过会话操作）。
  - **后台刷新与焦点保护**：复用现有定时轮询周期拉取轻量定时状态与会话 `generation`；检测到新交付结果时更新会话列表排序与未读标记，若当前正在查看目标会话且未处于发送中，则增量更新消息列表并严格保留 composer 草稿、焦点与光标选区。

## Risks / Trade-offs

- **[应用未运行时错过触发]** 桌面应用关闭或休眠期间无法触发 → 通过 `catch_up_once`（默认 2 小时有界单次补跑）覆盖短时休眠/延迟开机，并在 UI 清晰提示“仅在 SelfAnalyst 运行期间触发，可配合开机自启与托盘驻留”。
- **[MCP 配置变动导致定时任务失效]** 用户编辑任意连接配置使 `configRevision` 递增，可能导致已预授权定时任务触发 fail-closed → 这是刻意的纵深防御；在任务列表与运行历史中展示明确状态“MCP 授权已过期，请重新确认”，提供一键核对并重新授权入口。
- **[A 股法定节假日误触发]** `weekdays` 会在法定节假日（如春节、国庆）触发 → 避免维护容易过期的内置节假日表，在预置或生成提示词中明确要求休市时简短说明休市即可，消耗极低且零维护成本。
- **[定时任务与交互聊天争抢独占门]** 定时任务运行长达数十秒时用户恰好想聊天 → 交互发起时若门被定时任务占用，界面明确显示正在运行的定时任务并提供“立即取消”按钮，避免不透明的 409 报错。
- **[会话裁剪导致早期定时结果被移出消息流]** 绑定会话超过 200 条消息时会按最旧完整 turn 裁剪 → 这是 `chat.db` 既有有界存储契约，可在任务编辑中切换为“每次运行新建独立会话”以长期保留全部历史报告。

## Migration Plan

- 纯增量新库 `{memoryDir}/scheduled-tasks.db`，首次启动按需创建 schema v1，不影响现有 `chat.db`、`tasks.json`、`events.db` 或 `integrations.json`。
- `ChatSessionStore` 若需为会话列表补充轻量未读定时结果标记，采用向后兼容的可选列或内存/衍生字段，确保旧库无破坏性迁移。
- 回滚安全：停用或回退版本时仅停止调度器，已交付到 `chat.db` 的普通会话消息保持完全可读。
