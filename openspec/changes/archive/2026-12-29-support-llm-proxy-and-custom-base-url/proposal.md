## Why

用户配置 Google AI Studio 等非 `/v1` 路径的 OpenAI-compatible 模型接口（如 `https://generativelanguage.googleapis.com/v1beta/openai`）时，设置页的连通测试直接拼接 `/chat/completions` 可通过，但实际聊天与摘要调用由 AgentScope `OpenAIClient` 默认拼接 `/v1/chat/completions`（仅当 `baseUrl` 以 `/v<数字>` 结尾时才去掉 `/v1`），导致请求发往 `.../v1beta/openai/v1/chat/completions` 并返回 404。同时，后端 `HttpClient` 当前默认直连，不读取 Windows 系统代理或标准代理环境变量，也无法配置手动 HTTP 代理，在需要代理访问海外模型服务（Google AI Studio、OpenAI、ChatGPT 等）的环境中仅开系统 HTTP 代理无法连通。

## What Changes

本次变更包含**新行为**与**行为修改**（不涉及旧文档基线迁移）：

- **【行为修改】修复非 `/v1` Base URL 的聊天与摘要路径拼接**：API Key 模式的对话模型与 plain/summary 模型显式使用 `/chat/completions` 相对端点，与模型探测和状态检查保持一致，使 `https://generativelanguage.googleapis.com/v1beta/openai` 及任意自定义路径前缀的 OpenAI-compatible 服务端均可正常对话与生成摘要。
- **【新行为】增加 Google AI Studio 连接预设**：在 `GET /desktop/llm-settings/presets` 及模型设置预设下拉中新增 `Google AI Studio`（Base URL 为 `https://generativelanguage.googleapis.com/v1beta/openai`）。
- **【新行为】支持模型相关网络请求的网络代理配置与自动发现**：
  - 新增受支持配置键 `llm.proxy`（默认 `system`，环境变量 `LLM_PROXY`），接受 `system`（跟随系统代理与 `HTTPS_PROXY`/`HTTP_PROXY`/`NO_PROXY` 环境变量）、`direct`（强制直连）或合法的无凭据 HTTP 代理地址 `http://host:port`。
  - 在模型设置页面与接口中提供跨认证方式共享的网络代理设置（模式选择 + 手动 HTTP 代理地址），支持草稿测试、定向 TOML 保存和运行热生效，不纳入 Agent `ConfigTools` 可写范围。
  - 覆盖全部模型相关远端 HTTP 请求：API Key 对话/摘要/探测/状态检查、ChatGPT 登录授权（OAuth 发现/换票/刷新/JWKS/撤销）与模型目录/Responses 推理、以及 OpenAI-compatible Embedding 客户端与连接检查。
  - 本机回环目标（`localhost`、`127.0.0.1`、`::1` 及回环地址）始终强制直连；外部 MCP 固定 IP 连接与 Langfuse 观测传输继续保持原有直连安全策略不受影响。

## Capabilities

### New Capabilities

（无独立新增能力域，全部需求纳入既有相关主规格的增量更新。）

### Modified Capabilities

- `llm-settings`: 新增 `Google AI Studio` 连接预设；模型设置查询、校验、定向保存、草稿探测及桌面表单增加 `proxy` 字段支持，并在 `keep` 凭据配合明文 `http://` Base URL 修改代理时要求重输凭据。
- `agent-runtime`: API Key 模式 OpenAI-compatible 对话与 plain/summary 模型显式请求 `<baseUrl>/chat/completions` 兼容非 `/v1` 路径前缀；API Key 与 ChatGPT 模型运行时使用有效模型代理配置，并在 `llm.proxy` 变更保存后作为新模型版本热生效。
- `user-configuration`: 新增受支持配置键 `llm.proxy`（默认 `system`，环境变量 `LLM_PROXY`），纳入 LLM 热更新策略组与双语模板，保持不开放给 Agent `ConfigTools` 写入。
- `chatgpt-auth`: ChatGPT OAuth 远端元数据、令牌交换、刷新、JWKS 与撤销请求按有效 `llm.proxy` 配置路由，同时保持本机回环回调直连、受信任目标与禁止重定向约束。
- `llm-wiki`: OpenAI-compatible Embedding 客户端按有效 `llm.proxy` 配置路由远端请求，回环地址保持直连，维持原有错误与凭据隔离。

## Impact

- **后端配置与代理**：`self-analyst-app` 的 `Config`、`ConfigResolver`、`SupportedKeys`、`ConfigPolicy`、`LlmSettings`、`LlmTomlEditor`、`application.properties` 及新增的模型代理选择/解析组件（Windows 平台通过既有 JNA 依赖读取当前用户系统代理设置，不要求修改 Tauri 外壳）。
- **模型运行与探测**：`SelfAnalystAgent`、`LlmSettingsService`、`LlmConnectionProbe`、`DesktopLlmSettingsController`、`DesktopChatGptController`、`DesktopConfigController`、`DesktopStatusController`、`ChatGptSessionService`、`ChatGptModelCatalog`、`ChatGptResponsesModel`。
- **Embedding 模块**：`self-analyst-wiki` 的 `OpenAiCompatibleEmbeddingClient` 及 `AppSession` 装配。
- **桌面 UI 与文案**：`llm-settings.js`、`llm-settings.css`（如有需要）、`locales/zh.json`、`locales/en.json`、`docs/llm-settings.md`、`README.md`、`README.zh-CN.md`。
- **测试覆盖**：Java 单元测试与本地 HTTP / 代理回环集成测试，以及桌面 UI Node 测试套件。
