## Why

当前 SelfAnalyst 的模型设置仅支持 `API Key`（OpenAI-compatible）与 `ChatGPT 登录`（预览 OAuth）两种连接方式：前者需要额外维护 API 密钥或本机反代服务，后者受 OpenAI `chatgpt.tokens.use.direct` 预览权限限制，多数已订阅并登录本机 AI CLI（如 Codex CLI、Antigravity CLI `agy`、Claude Code CLI）的用户无法直接复用现有本机 CLI 登录态与订阅额度。参照 Orca 等工具驱动本机 CLI 的模式，在模型设置中新增 `CLI 模式` 可让用户零反代、零凭据导入地直接通过受控 CLI 子进程完成大模型调用，同时保持 SelfAnalyst 的本地工具链、隐私边界、预算计量与热切换契约。

## What Changes

本次变更包含**新行为**与**行为修改**（不涉及旧文档基线迁移）：

- **【新行为】新增 `cli` 模型提供方与受控 CLI 驱动运行时（`cli-llm-provider`）**：
  - 在 `self-analyst-app` 内新增基于 `io.agentscope.core.model.Model` 的统一 CLI 模型适配层，首期内置支持 3 个强类型 CLI 预设：`codex`（OpenAI Codex CLI）、`antigravity`（Google Antigravity CLI `agy`）和 `claude`（Claude Code CLI），暂不开放任意自定义命令行模板，支持可选的本机可执行文件绝对路径覆盖。
  - 采用**方案 C（纯 `Model` 适配基线 + Driver SPI 扩展预留）**：无工具的 `PlainTask`（Wiki 摘要、上下文压缩、摘要修复）直接通过无头单轮 CLI 执行；带工具的对话与定时任务由 SelfAnalyst 既有 `ReActAgent` 与串行 `Toolkit` 保持掌控，经统一结构化工具调用协议驱动 CLI 推理并解析文本增量与 `ToolUseBlock`，Driver SPI 同时预留后续长驻双向流会话优化扩展点。
  - 强化本地执行安全与隐私隔离：通过 `ProcessBuilder` 参数数组直启（Windows 上安全解析原生 `.exe` 或 npm shim 背后的 `node.exe` + 同包入口脚本，禁止经由 `cmd.exe`/`powershell` 等通用 shell 拼接）；每次调用在独立空沙箱工作目录运行并禁用 CLI 内置文件/命令工具与会话落盘；Prompt 经 UTF-8 `stdin` 传递以规避 Windows 命令行长度限制；支持取消、超时、关闭时递归强杀子进程树；不读取其他应用的登录凭据文件。
  - 提供独立受认证的 CLI 诊断接口（本机安装检测、按需模型发现、最小生成测试），明确区分“已检测到 CLI 可执行文件”“本地配置已应用”与“远端生成测试通过”。
- **【行为修改】模型设置扩展三连接模式与 CLI 表单（`llm-settings`）**：
  - `llm.provider` 扩展支持 `api-key`、`chatgpt` 与 `cli`，桌面端「连接方式」升级为三卡片单选切换，三种模式各自配置字段与凭据完全独立隔离、互不覆盖。
  - 新增 `cliBackend`、`cliCommand`、`cliModel` 字段的查询、校验、定向 TOML 保存与就地恢复继承；CLI 模式下允许 `cliModel` 留空以采用 CLI 默认模型，明确说明不支持客户端温度参数，并说明共享 `llm.proxy` 通过子进程代理环境变量透传的行为边界。
- **【行为修改】Agent 运行时、目标核对与检查点指纹适配（`agent-runtime`）**：
  - `SelfAnalystAgent` 支持 `cli` 作为统一活动连接，全量服务交互对话、定时任务、Wiki 摘要、上下文压缩与摘要修复；CLI 模式对话单次推理超时放宽至 120 秒，plain/summary 沿用调用方超时（内部上限 5 分钟），单次尝试不隐式重试。
  - `ModelRecipient` 扩展支持稳定 CLI 接收方标识（如 `cli://codex`、`cli://antigravity`、`cli://claude`），确保含邮箱来源会话在切换不同提供方或不同 CLI 驱动时仍触发受管目标确认。
  - Wiki 检查点模型指纹适配 CLI 模式且不包含本机路径或凭据；多模态图片按驱动能力受控支持或显式返回 `CHAT_IMAGE_UNSUPPORTED`，不静默丢弃图片。
- **【行为修改】受支持配置键与 Agent 工具写边界（`user-configuration`）**：
  - 新增受支持配置键 `llm.cli-backend`（默认 `codex`，环境变量 `LLM_CLI_BACKEND`）、`llm.cli-command`（默认空，环境变量 `LLM_CLI_COMMAND`）、`llm.cli-model`（默认空，环境变量 `LLM_CLI_MODEL`），纳入 `ConfigPolicy.LLM` 热更新组、双语配置模板与有效配置查询。
  - 严禁将 `llm.cli-backend`、`llm.cli-command`、`llm.cli-model` 与 `llm.provider` 纳入 Agent `ConfigTools` 可写白名单；Embedding 继续保持独立于 CLI 模式。

## Capabilities

### New Capabilities

- `cli-llm-provider`: 定义本地 AI CLI 模型提供方（`codex`、`antigravity`、`claude`）的安全可执行文件解析、空目录沙箱与工具隔离、无头流式推理、结构化工具调用协议、超时/取消与进程树清理、用量计量、多模态边界及本地诊断接口行为契约。

### Modified Capabilities

- `llm-settings`: 扩展 `provider` 支持 `cli` 与独立 `cliBackend`/`cliCommand`/`cliModel` 字段，增加三卡片连接方式切换、CLI 工具状态检测、按需模型发现与最小生成测试契约，保持三模式配置与凭据隔离。
- `agent-runtime`: 支持 `cli` 提供方全量驱动对话、定时任务、plain/summary 与上下文压缩；CLI 模式单次对话推理超时调整为 120 秒；扩展邮箱出口 `ModelRecipient` 与 Wiki 检查点指纹，并在租约退休和关闭时回收 CLI 子进程。
- `user-configuration`: 新增 `llm.cli-backend`、`llm.cli-command`、`llm.cli-model` 受支持键及对应环境变量兜底，扩展 `llm.provider` 枚举并纳入 LLM 热更新组，禁止通过 Agent `ConfigTools` 修改 CLI 执行配置，保持 Embedding 独立。

## Impact

- **后端配置与安全策略**：`self-analyst-app` 的 `SupportedKeys`、`ConfigPolicy`、`Config`、`ConfigResolver`、`LlmSettings`、`LlmTomlEditor`、`ModelRecipient`、`application.properties` 及 `DesktopConfigController`。
- **CLI 模型提供方与运行时**：`self-analyst-app` 新增 `com.selfanalyst.llm.cli` 包（驱动抽象、Codex/Antigravity/Claude 驱动实现、Windows/POSIX 安全可执行文件解析、进程运行与进程树回收、结构化工具协议、`CliChatModel`、诊断探测服务），并集成到 `SelfAnalystAgent`、`LlmSettingsService`、`DesktopLlmSettingsController` 与新增的 `DesktopCliLlmController`（或同级桌面路由）。
- **桌面 UI、国际化与用户文档**：`desktop-ui/llm-settings.js`、`desktop-ui/llm-settings.css`、`desktop-ui/api.js`、`desktop-ui/locales/zh.json`、`desktop-ui/locales/en.json`、后端 `i18n/messages/{zh,en}.json`、`docs/llm-settings.md`、`docs/architecture.md`、`README.zh-CN.md`、`README.md`。
- **测试覆盖**：基于假 CLI 可执行夹具（fake CLI stubs）的 Java 单元测试与集成测试（覆盖可执行文件校验、npm shim 解析、stdin 大输入、NDJSON 流解析、工具协议往返、取消/超时进程树清理、热更新租约、邮箱目标隔离、Wiki 检查点与用量计量），以及 `src/test/js/` 桌面 UI 模型设置 Node 测试。
