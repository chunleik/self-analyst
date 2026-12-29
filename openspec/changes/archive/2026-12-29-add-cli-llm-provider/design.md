## Context

参见 `proposal.md` 的背景与变更目标。当前 SelfAnalyst 在 `self-analyst-app` 中以 `LlmRuntimeManager` 统一管理热更新的模型运行版本，由 `SelfAnalystAgent.buildRuntime(LlmSettings)` 根据 `llm.provider` 构造两类 `io.agentscope.core.model.Model` 实例：

1. **对话与定时任务模型（`chatModel`）**：挂载于 `ReActAgent`，包裹 `MailGuardedModel`、`ChatImageModel` 与 `AgentObservability`，通过串行 `Toolkit` 执行 15+ 组本地/受控工具（`EventQueryTools`、`WikiTools`、`FileTools`、`OntologyTools`、`MemoryTools`、`DocumentTools`、`ChatAttachmentTools`、`ScheduledTaskTools`、`ConfigTools`、外部 MCP 与受管邮箱工具），并由 `PlanMiddleware` 与 `UsageMeter` 执行预算与计量。
2. **纯文本模型（`plainModel`）**：由 `PlainTask`、`TransactionalAgentStateCompactor`、`WikiSummaryPipeline` 与 `SummaryRepairChatService` 消费，不携带工具定义，采用单次尝试与最长 5 分钟调用方超时。

外部 AI CLI（`codex`、`agy`、`claude`）本身是带工具循环的独立终端代理程序，而非无状态 OpenAI HTTP 端点；同时 Windows 环境下 `agy.exe` 为原生 PE 二进制，而 `codex`、`claude` 常见经 npm 全局安装的 `.cmd` / `.ps1` shim，且 Windows `CreateProcess` 命令行长度限制在 32 KB。设计必须在保持现有 `ReActAgent` 安全审批、隐私边界、热切换与测试可控性的前提下，把本机 CLI 稳定封装进现有模型体系。

## Goals / Non-Goals

**Goals:**
- 将 `cli` 纳入与 `api-key`、`chatgpt` 对等的活动模型连接，零新增 Maven 模块，全部位于 `self-analyst-app` 的 `com.selfanalyst.llm.cli` 与既有配置/控制器/UI 层。
- 复用 `ReActAgent`、`LlmRuntimeManager`、`MailGuardedModel`、`MailNativeToolGuard`、`ApprovalRegistry`、`UsageMeter` 与 `WikiGenerationStore` 全套既有能力与测试语义。
- 为 `codex`、`antigravity`、`claude` 提供强类型驱动适配器，严格隔离工作目录与内置工具，在 Windows/POSIX 上杜绝 shell 命令注入与孤儿进程泄漏。
- 在 `CliDriver` SPI 中预留长驻双向流会话（如 `codex app-server --stdio` / `claude --input-format stream-json` / `agy --input-format stream-json`）扩展点，以便后续在不改配置与 UI 契约的前提下降低多步冷启动延迟。
- 所有自动化测试可基于跨平台假 CLI 夹具离线运行，不依赖真实外网账号或额度。

**Non-Goals:**
- 不在本期开放任意自定义命令行模板或自由参数拼接。
- 不直接读取、导入或解密 `~/.codex/`、`~/.gemini/`、`~/.claude/` 等其他应用的凭据文件或 OAuth 令牌。
- 不将 CLI 模式扩展到 Embedding 向量生成。
- 不在本期引入第二套绕过 `ReActAgent` 的外部 Agent 编排引擎或接管 CLI 本地历史会话存储。

## Decisions

### 1. 模型层集成架构：采用方案 C（纯 `Model` 适配基线 + Driver SPI 扩展预留）

- **决策**：新增 `CliChatModel implements io.agentscope.core.model.Model, AutoCloseable`，在 `SelfAnalystAgent.buildRuntime(LlmSettings)` 中同时服务 `chatModel`（`plain=false`，对话超时 120s）与 `builtPlainModel`（`plain=true`，超时上限 5 分钟）。
- **理由**：
  - 100% 复用 `ReActAgent`、`AgentState`、`TransactionalAgentStateCompactor`、`MailGuardedModel`、`MailNativeToolGuard`、`ApprovalRegistry`、`DocumentExecution`、`ScheduledTask`、`UsageMeter` 与 `LlmRuntimeManager`，避免为 CLI 单独维护第二套聊天、历史回放、取消回滚与权限控制链路。
  - 天然兼容全部 3 个目标 CLI（无需依赖每个 CLI 均支持单次隔离 `--mcp-config` 与完全屏蔽内置工具）。
  - 所有 SelfAnalyst 工具调用与邮箱写入审批 100% 保留在 Java 进程内，隐私边界最稳固。
- **备选方案与取舍**：
  - *方案 B（临时回环 MCP 桥接 + CLI 驱动循环）*：通过一次性 `127.0.0.1` MCP 暴露本轮工具并让 CLI 自身执行多步循环。虽然单轮只需拉起一次 CLI 进程且走原生 function calling，但各 CLI 对单次隔离 MCP 注入的支持差异大（`agy` 尚无等价 `--strict-mcp-config` 的无副作用临时注入参数），且会绕过 `ReActAgent` 导致会话状态、取消回滚与定时任务执行链双轨分裂，维护成本显著高于收益。
  - *长驻流式会话优化*：作为 `CliDriver` SPI 的演进能力预留，后续可在同一 `CliChatModel` 接口下透明升级。

### 2. 强类型 `CliDriver` SPI 与内置驱动协议映射

```text
CliChatModel (io.agentscope.core.model.Model)
    |
    +--> CliToolProtocol (仅当 tools 非空时启用结构化工具编码/流式状态机解析)
    +--> CliDriver (SPI: backendId / detect / buildInvocation / parseEventLine / classifyFailure)
           ├── CodexCliDriver       (codex)
           ├── AntigravityCliDriver (antigravity -> agy)
           └── ClaudeCliDriver      (claude)
    +--> CliExecutableResolver      (原生可执行文件 + Windows npm shim 只读安全解包)
    +--> CliProcessRunner           (空目录沙箱 + stdin 管道 + 有界 NDJSON + 进程树回收)
```

各内置驱动的隔离调用约定（所有 Prompt 均经 UTF-8 `stdin` 传递并立即关闭写端，禁止经命令行参数传业务正文）：

| 驱动 | `backend` 值 | 非交互与隔离参数基线 | 模型参数 | 流事件与用量来源 | 模型发现 |
|---|---|---|---|---|---|
| `CodexCliDriver` | `codex` | `exec --ephemeral --json --skip-git-repo-check --sandbox read-only --no-subagents --ignore-rules -` | 非空时 `-m <model>` | JSONL：`item.*` / agent message 增量与完成、`turn.completed.usage` | 返回 `unsupported_discovery`（允许留空或手填） |
| `AntigravityCliDriver` | `antigravity` | `-p --output-format stream-json --disable-slash-commands --sandbox`（实装前须以本机 `agy --help` 核验确切隔离/工具禁用参数并记录测试夹具） | 非空时 `--model <model>` | NDJSON：`stream-json` 文本增量、最终结果与 `usage` | 调用 `agy models` 解析去重模型 ID；失败或格式不兼容时降级提示手填 |
| `ClaudeCliDriver` | `claude` | `-p --output-format stream-json --include-partial-messages --verbose --no-session-persistence --tools "" --strict-mcp-config --disable-slash-commands --permission-mode dontAsk --permission-prompts none` | 非空时 `--model <model>` | NDJSON：`stream_event` delta、`assistant`/`result` 与 `usage` | 返回 `unsupported_discovery`（允许留空或手填） |

> 注：所有驱动均 MUST 省略客户端 `max_tokens` / `max_output_tokens` 与 `temperature` 参数；当 `llm.cli-model` 为空时，不传 `-m`/`--model`，由 CLI 使用其自身默认模型。

### 3. `CliToolProtocol`：无工具直通与有工具结构化协议

- **无工具路径（`tools == null || tools.isEmpty()`，涵盖 `PlainTask`、Wiki 摘要、上下文压缩、最小生成测试）**：
  - 不注入任何工具协议包装，直接将 `SYSTEM` 与 `USER` 消息渲染为清晰的分节输入发往 `stdin`，CLI 的文本增量原样作为 `TextBlock` 流式透出，完全兼容 Wiki 摘要的严格 JSON 输出要求。
- **有工具路径（`ReActAgent` 聊天与定时任务）**：
  - 将系统提示、对话历史（含先前助手消息、工具调用与工具结果）及本轮 `List<ToolSchema>`（遵循 `ToolChoice` 过滤）编码为明确边界的协议指令，要求模型：
    - 直接回复用户时正常输出自然语言文本；
    - 需要调用本地工具时，输出带专用唯一边界标记（如每轮随机 nonce 前缀的 `<sa_tool_call_nonce>{"name": "...", "arguments": {...}}</sa_tool_call_nonce>`）的 JSON 块，防止用户正文或邮件内容伪造普通标签造成提示注入。
  - `CliToolProtocol` 采用增量流式状态机：在未命中边界前缀前持续实时吐出 `TextBlock` 增量（保留流畅打字机体验），遇到可能的边界前缀时短暂缓冲匹配；流结束时将完整 JSON 校验为已知白名单 `ToolSchema` 名称与合法 JSON 对象，生成 `ToolUseBlock`（附带本地生成唯一 `call_id`）并设置 `finishReason = "tool_calls"`，交回 `ReActAgent` 串行执行与权限守卫校验；若出现未知工具名或损坏 JSON 则按 `PROTOCOL` 失败处理，不静默执行。

### 4. Windows 与 POSIX 安全可执行文件解析（`CliExecutableResolver`）

参考 `NativeStdioMcpTransport` 的防注入原则，同时适配 Windows 上 npm 全局安装 `codex` / `claude` 的真实分发形态：
- **禁止路径与目标**：拒绝相对路径、包含 `\0`/`\r`/`\n`/Windows `"` 的路径、Windows UNC 路径（`\\server\share`），以及所有已知通用 shell（`cmd`、`powershell`、`pwsh`、`sh`、`bash`、`zsh`、`wsl`、`mshta`、`wscript`、`cscript`、`env`、`rundll32` 等）。
- **原生可执行文件**：Windows 检查 `.exe` 后缀与 `MZ` 文件头；POSIX 检查可执行权限与 ELF / Mach-O 魔数，校验 `toRealPath()` 仍非 shell 后直接作为 `argv[0]`。
- **Windows npm `.cmd` shim 只读受控解包**（仅用于 `codex` / `claude`）：
  - 实测本机 npm shim 形态：
    - `claude.cmd` 指向同目录 `node_modules\@anthropic-ai\claude-code\bin\claude.exe`（原生 PE）；
    - `codex.cmd` 指向同目录 `node_modules\@openai\codex\bin\codex.js`（由本地 `node.exe` 执行）。
  - 解析器仅以纯文本只读解析单行固定模式（限制文件大小 <= 16 KB），提取相对 `%dp0%` 的子路径，校验其 `toRealPath()` 严格位于该 shim 所在根目录的 `node_modules` 下且无符号链接越界：
    - 若指向 `.exe`，按原生二进制校验后直接启动该 `.exe`；
    - 若指向 `.js`，额外定位并校验原生 `node.exe`（优先同目录 `node.exe`，其次 `PATH` 中原生 `node.exe`），以 `[nodeExeRealPath, scriptRealPath, ...args]` 形式直接启动，**全程绝不调用 `cmd.exe` 或 `powershell`**。
- **自动探测顺序（当 `llm.cli-command` 为空）**：依次搜索进程 `PATH` 及对应厂商常见本地安装目录（如 Windows `%LOCALAPPDATA%\agy\bin\agy.exe`、`%APPDATA%\npm\codex.cmd`、`%APPDATA%\npm\claude.cmd`、`%USERPROFILE%\.local\bin\claude.exe` 等），找到首个通过安全校验的目标即返回。

### 5. 空目录沙箱、环境变量与进程树生命周期（`CliProcessRunner`）

- **隔离目录**：每次调用在 `{memory.dir}/cli-sandbox/run-<uuid>` 下创建临时空目录作为 `ProcessBuilder.directory(...)`；在 `finally` 阶段递归删除，启动阶段亦清理上次异常崩溃遗留的陈旧临时目录。
- **环境变量策略**：
  - 从父进程环境复制基础变量后，**显式剔除 SelfAnalyst 自身敏感变量**：`LLM_API_KEY`、`EMBEDDING_API_KEY`、`SELFANALYST_DESKTOP_TOKEN` 及所有 `SELFANALYST_*` 内部令牌变量。
  - 根据有效 `llm.proxy`：
    - `direct`：移除 `HTTP_PROXY`、`HTTPS_PROXY`、`ALL_PROXY` 及其小写变体；
    - `http://host:port`：显式设置 `HTTP_PROXY`、`HTTPS_PROXY`（大小写均设以兼容不同运行时）并确保 `NO_PROXY`/`no_proxy` 包含 `localhost,127.0.0.1,::1`；
    - `system`：保留进程原有系统代理环境变量。
- **有界流读取与进程树回收**：
  - 使用独立虚拟线程读取 `stdout`（单行帧上限 2 MiB，总响应上限 32 MiB）与 `stderr`（有界 64 KiB 环形/截断缓冲，仅用于错误分类，绝不写日志正文或返前端）。
  - 通过 `ProcessHandle.descendants()` 持续跟踪派生子进程；在取消、超时、订阅销毁或 `CliChatModel.close()` 时先终止所有后代进程再终止根进程，确保 Windows 下 `node.exe` -> 原生 `codex.exe` 两级进程树完整退出。
  - 模型运行版本切换（`LlmRuntimeManager`）遵循既有租约语义：旧工作持有的 `CliChatModel` 在最后一个租约释放后才关闭，应用关闭先停止接受新任务再取消并强杀活跃子进程。

### 6. 超时、目标核对、检查点指纹与多模态适配

- **超时策略**：
  - 在 `SelfAnalystAgent.buildRuntime` 中，为 `cli` provider 构造的 `ReActAgent` 设置 `modelExecutionConfig` 超时为 **120 秒**（`api-key` 与 `chatgpt` 保持 45 秒），`maxAttempts = 1`；
  - `CliChatModel` 内部同步维护总截止定时器（Chat 120s，Plain 5min，且受外层 `completePlainDetailed` 调用方超时约束）。
- **邮箱会话目标核对（`ModelRecipient`）**：
  - 扩展 `ModelRecipient.from(LlmSettings)`：当 `settings.usesCli()` 时返回规范化固定标识 `cli://<backend>`（例如 `cli://codex`、`cli://antigravity`、`cli://claude`）。
  - 同步扩展 `ModelRecipient.normalize(String)` 支持白名单 `cli://(codex|antigravity|claude)`，保证 `MailSessionPolicy` 在数据库持久化与校验阶段无缝识别，且仅更换同驱动本机路径不会误触发目标变更，而切换不同厂商 CLI 或跨 provider 必然触发确认。
- **Wiki 检查点指纹（`SelfAnalystAgent.plainCacheIdentity`）**：
  - 当 `settings.usesCli()` 时，不再对 `requestBaseUrl()` 做 HTTP `URI` 解析，改为使用 `cli:<backend>:<normalizedModelOrDefault>:plain-v1:<lang>:<systemPrompt>` 计算 SHA-256，既保证跨重启稳定复用，又不含本机路径或凭据。
- **多模态图片（`ChatImageModel`）**：
  - `CliDriver` 暴露 `supportsHeadlessImages()` 能力位：
    - `codex`（支持 `exec -i <file>`）可将 `ChatImageModel` 展开后的图片受控落盘到本次调用的隔离临时目录（`run-<uuid>/img-<n>.<ext>`）并随调用结束立即删除；
    - 不支持无头图片的驱动（如默认状态下的 `antigravity` / `claude`，除非后续启用 `stream-json` base64 图像输入并经测试验证）在收到 `ImageBlock` 时立即抛出 `CHAT_IMAGE_UNSUPPORTED` 对应的安全异常，符合 `SPEC-CHAT-IMG-003` 不静默丢图的契约。

### 7. 桌面 API 与前端三卡片模型设置

- **后端路由**：新增独立 `DesktopCliLlmController`（挂载于既有桌面认证与回环校验保护组）：
  - `POST /desktop/llm-settings/cli/status`：接收可选 `{ cliBackend, cliCommand }` 草稿，返回所有内置预设的探测状态（`installed`、`version`、`source`: `auto|override`、`errorCode`），仅做本地轻量可执行文件与 `--version` 检查（每次限制 3 秒超时），不触发推理。
  - `POST /desktop/llm-settings/cli/models`：接收 `{ cliBackend, cliCommand, proxy }` 草稿，仅在用户主动点击时执行，返回 `{ ok, code, models, latencyMs }`。
  - `POST /desktop/llm-settings/cli/test`：接收 `{ cliBackend, cliCommand, cliModel, proxy }` 草稿，在空沙箱发送固定短提示 `"Reply with OK only."`，返回 `{ ok, code, latencyMs }`。
- **前端 `llm-settings.js` / `llm-settings.css`**：
  - `llm-mode-grid` 在桌面宽度下由 2 列升级为 3 列（`repeat(3, minmax(0, 1fr))`），窄屏断点下折叠为 1 列。
  - 草稿状态扩展 `cliBackend`、`cliCommand`、`cliModel` 与 `cliStatus` 独立状态机，变更 `cliBackend`/`cliCommand`/`proxy` 时立即使旧探测和发现结果失效并递增请求代次（`generation`）。
  - CLI 模式下“模型 ID”留空允许保存；测试按钮在草稿有效且非 `provider` 待恢复继承状态时可点击；文案同时维护 `desktop-ui/locales/{zh,en}.json` 与 `i18n/messages/{zh,en}.json`。

## Risks / Trade-offs

- **[Risk] 外部 CLI 版本升级导致命令行参数或 NDJSON 事件字段微调** → **Mitigation**：将参数构造与流事件解析封装在各自的 `CliDriver` 内，提供宽容的 JSON 字段兼容提取与严格的完成态判定（必须有有效输出文本或工具调用且进程退出码为 0），并通过可回归的真实事件样例夹具测试保护解析器；实施前对本机 `codex`、`agy`、`claude` 进行一次只读参数与事件样例核验。
- **[Risk] Prompt 模拟工具调用在极少数复杂多参场景下格式漂移** → **Mitigation**：使用每轮随机 nonce 边界标记、严格 JSON Schema 校验、未知工具名/损坏参数 fail-closed，并在提示词中提供极简精确示例；同时在 `CliDriver` SPI 预留长驻流 / 可选原生 MCP 演进能力。
- **[Risk] 每次 ReAct 迭代拉起 CLI 子进程带来 1~3 秒冷启动延迟** → **Mitigation**：Chat 单次超时放宽至 120 秒以覆盖冷启动与深度思考；无工具 `PlainTask` 仅拉起一次进程；`CliDriver` SPI 预留长驻双向流会话池作为后续性能优化路径。
- **[Risk] CLI 自身默认系统提示词与 SelfAnalyst 角色指令冲突，或尝试访问默认工具** → **Mitigation**：在独立空沙箱目录启动，传足各 CLI 禁用工具/规则/持久化参数，并在 `stdin` 顶部以高优先级系统指令限定模型仅作为 SelfAnalyst 推理后端工作。
- **[Risk] Windows 上 npm shim 变更或目标环境未安装 Node.js** → **Mitigation**：优先定位包内原生 `.exe`，其次解析同目录/PATH 原生 `node.exe`；解析失败时返回清晰的受限错误码（`cli_not_found` / `cli_invalid_command`）并允许用户通过 `llm.cli-command` 指定原生 `.exe` 路径覆盖。
- **[Risk] 子进程在超时或用户取消后残留后台孙进程** → **Mitigation**：`CliProcessRunner` 复用 `ProcessHandle.descendants()` 跟踪与递归强杀机制，配合 `LlmRuntimeManager` 租约与 `AppSession.beginShutdown()` 统一回收。

## Migration Plan

- **向后兼容**：`llm.provider` 默认值保持 `api-key`，新增的 `llm.cli-*` 键默认安全且不影响既有 API Key 与 ChatGPT 配置；旧 `config.toml` 无需迁移即可继续运行。
- **回滚策略**：用户可随时在模型设置中将连接方式切回 `API Key` 或 `ChatGPT 登录` 并保存，既有连接配置与凭据完整保留且立即在新工作热生效。
