## Context

参见 `proposal.md` 的背景说明。当前实现中有两项基础约束直接影响设计：

1. **AgentScope URL 拼接逻辑**：`SelfAnalystAgent` 使用 `OpenAIChatModel`（`agentscope-extensions-model-openai`），默认端点路径为 `/v1/chat/completions`，且底层 `OpenAIClient` 仅当 `baseUrl` 路径匹配 `.*/v\d+$` 时才剥离 `/v1`。而 `LlmConnectionProbe`、`DesktopStatusController`、`DesktopConfigController` 与 `OpenAiCompatibleEmbeddingClient` 均直接向归一化后的 `baseUrl` 拼接 `/chat/completions`、`/models` 或 `/embeddings`。
2. **HTTP 客户端与安全隔离边界**：全仓模型相关请求分布在 `SelfAnalystAgent`、`LlmConnectionProbe`、`DesktopStatusController`、`DesktopConfigController`、`ChatGptSessionService`、`ChatGptModelCatalog`、`ChatGptResponsesModel` 及 `self-analyst-wiki` 的 `OpenAiCompatibleEmbeddingClient` 中，全部基于 JDK `java.net.http.HttpClient`。同时，本地事件查询（`EventQueryTools`）、外部 MCP 固定 IP 连接（`PublicEndpointPolicy`/`PinnedHttpsClient`）与 Langfuse 观测传输（`ObservabilityTransport`）必须保持直连且不得受代理配置污染。
3. **分发与多模块边界**：用户常复用预构建的 Tauri 外壳（`SelfAnalyst.exe`）仅替换 `self-analyst-app.jar`，也可能直接执行 `java -jar`；`self-analyst-wiki` 不依赖 `self-analyst-app` 与 JNA；`self-analyst-app` 已引入 `net.java.dev.jna:jna-platform`。

## Goals / Non-Goals

**Goals:**
- 统一 API Key 对话/摘要运行时与探测/状态检查的路径拼接规则，支持 Google AI Studio（`/v1beta/openai`）等任意非 `/v1` 路径前缀的 OpenAI-compatible 服务端，并新增 Google AI Studio 连接预设。
- 为全部模型相关远端 HTTP 客户端提供统一的代理路由能力（默认跟随系统代理与标准环境变量，支持手动 HTTP 代理与强制直连，并支持热生效），且不修改 Tauri 桌面壳或影响本地回环与受保护直连通道。
- 在桌面“模型设置”表单、TOML 配置、raw 编辑与连接探测中保持既有凭据保护、注释保真和单轮版本固定契约。

**Non-Goals:**
- 不实现原生 Gemini API 协议或原生 Anthropic 协议。
- 不支持 SOCKS5 代理、HTTPS-to-proxy 或带用户名/密码认证的代理 URL（JDK `java.net.http.HttpClient` 不支持 `Proxy.Type.SOCKS`，且拒绝 URL 凭据可避免在非敏感配置、错误与日志中暴露代理密码）。
- 不修改 Tauri Rust 壳的 GitHub 更新检查或发布信息抓取客户端。
- 不向外部 MCP、Langfuse 观测传输或本地事件查询开放代理，也不允许 Agent `ConfigTools` 修改 `llm.proxy`。

## Decisions

### 1. 显式指定 OpenAI-compatible 端点路径为 `/chat/completions`
- **决策**：在 `SelfAnalystAgent.buildRuntime` 创建 `chatModel` 和 `builtPlainModel` 时显式调用 `.endpointPath("/chat/completions")`。
- **原因**：`OpenAIClient.buildApiUrl(baseUrl, "/chat/completions")` 会直接将 `baseUrl` 路径与 `/chat/completions` 拼接，不再依赖 `.*/v\d+$` 正则去猜是否移除 `/v1`。对 `/v1`、`/api/v1`、`/v1beta/openai` 以及带尾部 `/` 的地址均产生一致的 `<baseUrl>/chat/completions`，与 `LlmConnectionProbe` 完全对齐。
- **备选方案**：在 `SelfAnalystAgent` 中判断后缀再决定是否传 `endpointPath`。放弃该方案，因为 SelfAnalyst 的配置与预设契约始终要求 `llm.base-url` 是完整版本前缀（探活端点 `LlmConnectionProbe` 与 `DesktopStatusController` 也一直直接拼接 `/models` 和 `/chat/completions`），统一显式传 `/chat/completions` 语义最一致、分支最少。

### 2. 单一配置键 `llm.proxy` 承载模式与手动地址
- **决策**：新增单一配置键 `llm.proxy`（TOML 类型 `STRING`，默认值 `system`，环境变量 `LLM_PROXY`），合法值为：
  - `system`（大小写不敏感，归一化为小写）
  - `direct`（大小写不敏感，归一化为小写）
  - `http://<host>:<port>`（端口 `1..65535`，允许并归一化去除末尾 `/`；拒绝 userinfo、非根路径、query、fragment 及非 `http` 协议）
- **原因**：
  1. 避免拆成 `llm.proxy-mode` + `llm.proxy-url` 后出现“模式为 `manual` 但地址为空”或“切回 `system` 后残留无用地址”的状态不一致。
  2. 直接契合 `LlmTomlEditor` 现有的 `llm.<key>` 单行定向编辑与 `ConfigPolicy.LLM` 热更新集合。
  3. 前端表单仍可将单一值拆呈现为“模式下拉（跟随系统代理/环境变量、直连、手动 HTTP 代理）+ 手动模式地址输入框”，交互直观且底层状态唯一。

### 3. 作用域受控的 `ModelProxySelector`，不修改全局 JVM 代理状态
- **决策**：在 `self-analyst-app` 新增集中式代理规范化与选择组件（`ModelProxy` / `ModelProxySelector`），仅注入到模型相关 `HttpClient.newBuilder().proxy(...)` 中，不设置 `java.net.useSystemProxies` 全局属性，也不替换 `ProxySelector.setDefault(...)`。
- **解析顺序**：
  1. **回环强制直连**：对 `localhost`、`.localhost`、`127.0.0.1`、`::1` 以及任意解析为回环地址的字面 IP（含 `127.0.0.0/8`、`0:0:0:0:0:0:0:1`），所有模式均直接返回 `Proxy.NO_PROXY`。
  2. **`direct` 模式**：始终返回 `Proxy.NO_PROXY`。
  3. **显式 `http://<host>:<port>` 模式**：对非回环 `http`/`https` 目标返回 `new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))`。
  4. **`system` 模式**（按请求实时解析）：
     - 先查进程环境变量 `NO_PROXY`/`no_proxy`；若目标命中绕过规则则直连。
     - 再按目标协议查 `HTTPS_PROXY`/`https_proxy`（`https`）或 `HTTP_PROXY`/`http_proxy`（`http`），仅接受合法 HTTP 代理（拒绝或忽略 SOCKS / 非法条目）。
     - 若环境变量未指定代理，在 Windows 平台通过既有 JNA `Advapi32Util` 读取 `HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings`（`ProxyEnable`、`ProxyServer`、`ProxyOverride`），支持统一代理串（如 `127.0.0.1:7897`）、分协议列表（如 `http=...;https=...`）及绕过规则（`<local>` 与通配符），读取异常时安全降级为直连。
     - 若仍未命中，最后回退读取 JVM 属性 `https.proxyHost`/`https.proxyPort`、`http.proxyHost`/`http.proxyPort` 与 `http.nonProxyHosts`。
- **备选方案**：在 Tauri 启动 Java 时追加 `-Djava.net.useSystemProxies=true`。放弃原因：一是会影响全局默认 `ProxySelector`，可能波及本地事件请求或未显式关闭代理的客户端；二是直接运行 `java -jar` 或复用旧版 `SelfAnalyst.exe` 时不生效；三是无法提供应用内手动覆盖与 `direct` 强制直连。

### 4. 全模型链路热更新与连接池生命周期管理
- **API Key 模型运行时（`SelfAnalystAgent`）**：将 `proxy` 加入 `LlmSettings` 记录字段与 `ConfigPolicy.LLM`。`OwnedModelTransport` 按 `settings.proxy()` 构建 `HttpClient`（保留 `Redirect.NEVER`）。修改 `llm.proxy` 保存后，`LlmSettings` 变化触发 `LlmRuntimeManager` 准备并发布新版本，新工作使用新连接池，旧工作完成后自动释放旧 `HttpClient`。
- **ChatGPT 推理与探测（`ChatGptResponsesModel`、`ChatGptModelCatalog`、`DesktopChatGptController`）**：
  - `ChatGptResponsesModel` 改为在运行时按 `settings.proxy()` 创建并持有自有 `HttpClient`（在 `close()` 中 `shutdownNow()`），替代原静态固定直连 `HTTP` 客户端，既支持热更新代理，又遵循 `SPEC-AGT-LIVE-001` 一轮固定版本与释放语义。
  - `ChatGptModelCatalog` 与 `DesktopChatGptController` 的 `/chatgpt/models`、`/chatgpt/test` 支持接受草稿 `proxy`（省略时使用已保存有效 `llm.proxy`），按请求构造短生命周期 `HttpClient` 并用后关闭。
- **ChatGPT OAuth 会话（`ChatGptSessionService`）**：
  - 注入 `Supplier<String> proxySupplier` 读取当前有效 `llm.proxy`；内部按当前代理值维护可切换的 `HttpClient`（保留 `Redirect.NEVER`），当有效 `llm.proxy` 变化时创建新客户端并关闭旧客户端，避免复用到旧代理的 keep-alive 连接，同时保留现有包级测试构造器。
  - ChatGPT OAuth 元数据/换票/刷新/JWKS/撤销调用自动走最新已保存代理；本机回环回调监听器与测试中的回环地址因回环直连规则不受影响。
- **Embedding（`OpenAiCompatibleEmbeddingClient`）**：
  - 在 `self-analyst-wiki` 保持仅依赖 JDK 标准库：为 `OpenAiCompatibleEmbeddingClient` 新增支持动态代理配置的构造器（例如传入代理键 `Supplier<String>` 与工厂 `Function<String, ProxySelector>`），仅在代理键变更时重建内部 `HttpClient` 并关闭旧实例，实现热生效且不依赖 `self-analyst-app` 模块。
  - `AppSession` 通过 `ConfigApplicationService` 挂载轻量内存原子引用（类似 `PrivacyRuntime`）向 Embedding 客户端与 ChatGPT 会话提供最新有效 `llm.proxy`，确保不增加额外磁盘读取，也不会自动启用原本禁用的 Embedding。
- **状态检查、探活与原文测试（`LlmConnectionProbe`、`DesktopStatusController`、`DesktopConfigController`）**：均使用 `ModelProxy.selector(...)` 构造短生命周期 `HttpClient` 并在请求结束后关闭。
- **安全校验补充**：`LlmSettingsService.connection` 在 `credential.action == keep` 时，除继续校验 `baseUrl` 未变化外，当 `baseUrl` 为 `http://` 且草稿 `proxy` 与已保存 `proxy` 不同时返回 `credential_required`。

### 5. 前端交互与连接预设
- `LlmSettingsService.presets()` 在既有 OpenAI、DeepSeek、OpenRouter 之外新增 `Google AI Studio`（`id = "google-ai-studio"`，`name = "Google AI Studio"`，`baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai"`）。
- `llm-settings.js` 将网络代理渲染为跨 `api-key` 与 `chatgpt` 共享的表单区块，模式下拉在 `system`、`direct`、`manual` 之间切换；选 `manual` 时显示地址输入框（占位提示 `http://127.0.0.1:7897`），提供来源展示与“恢复继承”操作。修改代理同样标记草稿为脏、使既有发现/测试结果失效，并随 API Key 与 ChatGPT 的 discover/test 请求一起提交草稿代理值。

## Risks / Trade-offs

- **[Risk] 用户填入 `socks5://` 代理或只开了系统 SOCKS 代理** → 校验明确拒绝 `socks5://` 并提示填写本地 HTTP 代理地址（如 Clash/V2RayN 混合端口 `http://127.0.0.1:7897`）；Windows 注册表分协议串中若仅配置 `socks=` 而无 `http=`/`https=`，不错误构造 HTTP 代理，安全回退直连并在文档中说明。
- **[Risk] `system` 模式下环境变量与 Windows 系统代理同时存在时的预期偏差** → 遵循主流开发工具惯例：进程显式环境变量 `HTTPS_PROXY`/`HTTP_PROXY`（含 `NO_PROXY`）优先于 Windows 注册表系统代理，并在规格与用户文档中明确说明。
- **[Risk] 代理切换后旧 `HttpClient` 复用 keep-alive 连接导致代理未即时生效** → 对所有长生命周期客户端（`OwnedModelTransport`、`ChatGptResponsesModel`、`ChatGptSessionService`、`OpenAiCompatibleEmbeddingClient`）在代理配置变化时重建新 `HttpClient` 并关闭旧实例；短生命周期探测客户端每次新建并关闭。
- **[Risk] 明文 `http://` Base URL 下草稿修改代理把已保存 API Key 发往新代理** → 在 `LlmSettingsService.connection` 中强制要求 `http://` 目标修改代理时重新输入密钥（`credential_required`）；`https://` 目标继续依靠端到端 TLS 与 `Redirect.NEVER` 保护。
- **[Risk] `SelfAnalystAgent` 显式传 `/chat/completions` 后，依赖旧自动补 `/v1` 行为（如只填 `https://api.openai.com` 未带 `/v1`）的配置失效** → 既有 `LlmConnectionProbe`、`DesktopStatusController`、`DesktopConfigController` 与所有预设及默认值均已要求带 `/v1`（或目标完整版本前缀），本次消除运行时与探活不一致，文档中继续明确给出含版本路径的示例。
