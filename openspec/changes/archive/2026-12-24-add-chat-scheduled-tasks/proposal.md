## Why

用户希望在桌面会话中直接创建和管理定时执行的 Agent 任务（例如“每个工作日 15:05 A 股收盘后总结今日 A 股信息”），在指定时间自动生成汇总并交付到对应会话，便于随时查看和继续追问。当前系统仅有人工待办清单（`TaskStore`）和固定的内部 Wiki 摘要后台任务，尚不支持由用户在会话内按计划定义、受控预授权并自动执行的定时 Agent 任务；同时，现行外部 MCP 每次调用均要求交互式弹窗批准，在无人值守场景下会导致需要联网搜索的定时任务超时失败。

## What Changes

本变更引入全新能力并同步调整既有协作与安全边界（非纯文档基线迁移）：

- **新增能力（会话定时任务）**：
  - 支持在会话中通过自然语言由 Agent 生成受管定时任务提案（新建 `DRAFT` 草稿、修改 `UPDATE` 提案与删除 `DELETE` 提案），并在会话界面通过本地渲染的确认卡片由用户显式确认后生效，防止提示词注入绕过用户静默创建、修改或删除后台任务；同时在会话页右侧上下文面板展示全部定时任务摘要并提供「查看」入口（查看详情、运行历史、跳转目标会话及手动运行/取消），取消聊天区顶栏「定时任务」按钮，且界面不提供独立的新建/编辑/删除按钮。
  - 支持本地时区下的多种触发规则（`once`、`daily`、`weekdays`、`weekly`、`monthly` 与可选 5 段 `cron`），默认采用有界补跑策略 `catch_up_once`（默认 2 小时窗口内最多补跑 1 次，可按任务设为 `skip`），并按 `(taskId, scheduledFor)` 持久化幂等防重。
  - 支持独立有界 SQLite 存储 `{memoryDir}/scheduled-tasks.db`（与既有人工待办 `tasks.json` 完全隔离），每次定时运行在干净隔离的推理上下文中执行并动态注入当前本地日期时间；默认将规范化结果轮次原子交付到绑定会话（可选新建专属会话或每次运行新建独立会话），支持用户直接在该会话继续追问。
  - 在定时任务层面限制默认可用工具为受隐私策略约束的本地只读工具；禁止写操作原生工具、邮箱写操作与定时任务读取邮箱。
- **行为修改（既有能力协同与安全边界）**：
  - **外部 MCP 预授权边界**：在保留交互式聊天逐次弹窗批准原则的前提下，为受管定时任务增加显式、任务级预授权例外——用户须在受管桌面 UI 确认启用/编辑任务时主动勾选已批准的外部 MCP 工具，严格绑定 `(sourceId, toolName, definitionDigest, configRevision)` 与单次调用次数上限，任何定义变更、配置改动或撤权均 fail-closed，且禁止与邮箱来源混用。
  - **Agent 运行时与独占聊天门协同**：注册 `propose_scheduled_task`、`propose_scheduled_task_update`、`propose_scheduled_task_delete` 与 `list_scheduled_tasks` 原生工具（会话与轮次归属仅由运行时上下文提供，含邮箱来源会话拒绝新建/修改/删除提案）；定时运行复用应用级聊天门并保证用户交互优先（busy 时有界退让重试，超时记为 `SKIPPED_BUSY`），遵守日 token 预算、模型可用性与 ChatGPT 配额暂停门，并接入 `AppSession` 优雅关闭顺序。
  - **聊天会话与删除协调**：定时交付通过服务端原子写入 `chat.db` 并更新 `updatedAt` 与 `generation`；删除绑定会话时自动暂停并解绑关联定时任务（若该会话的定时运行正持有执行门则返回 409）。
  - **桌面会话页交互**：在增强消息面和原生 fallback 中统一展示服务端权威的定时任务新建/修改/删除确认卡片；在右侧上下文面板展示全部定时任务摘要（名称、状态、触发规则/下次运行）及「查看」按钮（打开只读详情与运行历史面板，取消顶栏「定时任务」按钮与独立新建/编辑/删除按钮）；保留运行中横幅及取消操作；后台结果到达后无感刷新会话列表排序、未读提示与当前线程，不清空输入框草稿、不抢占键盘焦点。

## Capabilities

### New Capabilities

- `scheduled-tasks`: 会话内定时任务的生命周期、受管确认、本地时区调度与补跑、隔离推理与会话交付、任务级工具边界、执行协调及独立有界持久化。

### Modified Capabilities

- `mcp-integrations`: 在 `SPEC-MCP-006` 中为受管定时任务补充绑定定义摘要、配置版本与调用上限的显式任务级预授权例外及 fail-closed 撤权约束，保持交互式聊天逐次确认与防邮件外泄边界不变。
- `agent-runtime`: 补充定时任务原生工具注册、运行时上下文归属、邮箱来源限制、共享聊天门的用户优先/取消策略及关闭顺序。
- `chat-sessions`: 补充定时任务结果交付对会话元数据/预算的维护，以及会话删除与绑定定时任务的协调约束。
- `desktop-chat`: 补充会话内定时任务草稿确认卡片、定时任务管理面板，以及后台结果刷新与焦点/草稿保护。

## Impact

- **受影响模块**：集中在 `self-analyst-app`（新增 `com.selfanalyst.scheduler` 包；扩展 `SelfAnalystAgent`、`MailNativeToolGuard`、`McpManager`、`ChatSessionStore`、`ChatSessionDeletionCoordinator`、`DesktopServer`、`AppSession` 以及 `desktop-ui/` 前端脚本、样式与 `locales/{zh-CN,en}.json`）。
- **无需改动模块**：不新增 Maven/Rust 依赖，不改动 `self-analyst-desktop`（Tauri/Rust 壳）和 `self-analyst-axsidecar`，保持现有便携壳复用方式不变；不改变窗口/标题/文件采集边界与人工待办 `TaskStore` 契约。
- **文档与验证**：实施后需同步更新对应 OpenSpec 主规格、`docs/architecture.md`、`README.md`（英文）和 `README.zh-CN.md`（中文），并通过 Java 单元/集成测试、Node UI 测试、浏览器交互核对及 `openspec validate --all --strict`。
