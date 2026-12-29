## ADDED Requirements

### Requirement: SPEC-CFG-PROXY-001 模型网络代理配置与解析规则
系统 SHALL 支持点分配置键 `llm.proxy`（默认 `system`，环境变量兜底 `LLM_PROXY`），用于控制全部模型相关远端 HTTP 请求（API Key 对话/摘要/探测/状态检查、ChatGPT 授权/目录/Responses 推理、以及 Embedding 客户端与连接测试）的代理路由策略。`llm.proxy` 的有效值 MUST 为：
- `system`（不区分大小写，归一化为小写）：自动跟随网络代理环境与系统代理；
- `direct`（不区分大小写，归一化为小写）：强制直连，忽略环境变量与系统代理；
- 显式 HTTP 代理地址 `http://<host>:<port>`（端口位于 `1..65535`，去除末尾 `/` 后归一化），MUST NOT 包含用户凭据、非根路径、查询参数或片段，MUST NOT 接受 `https://`、`socks5://` 等不受支持的代理协议。

在 `system` 模式下，针对每个非回环 `http`/`https` 请求目标，系统 SHALL 按以下顺序解析 HTTP 代理：
1. 若目标主机命中 `NO_PROXY`/`no_proxy` 绕过规则，则直连；否则优先使用进程环境变量 `HTTPS_PROXY`/`https_proxy`（针对 `https`）或 `HTTP_PROXY`/`http_proxy`（针对 `http`）；
2. 若未由上述环境变量决定代理，则在 Windows 平台读取当前用户系统代理设置（启用状态、HTTP/HTTPS 代理服务器及绕过列表，含 `<local>` 与通配规则）；
3. 若仍未命中，则在存在对应 JVM 代理属性时沿用该 HTTP 代理设置，否则直连。

任何模式下，发往本机回环目标（`localhost`、`127.0.0.1`、`::1` 及其他回环地址）的请求 MUST 始终直连，不受代理配置或环境变量影响。`llm.proxy` 的作用范围 MUST 仅限于模型相关远端 HTTP 客户端；本地事件查询、外部 MCP 固定 IP 连接与开发者观测传输 MUST 保持既有直连策略，不得被 `llm.proxy` 路由到代理。非法 `llm.proxy` 值在启动解析与所有配置保存入口（raw、结构化、模型设置）中均 MUST 被拒绝并保持既有文件与运行配置不变。

#### Scenario: 默认跟随系统或环境变量代理
- **WHEN** 用户未配置 `llm.proxy` 与 `LLM_PROXY`，但进程环境设置了 `HTTPS_PROXY=http://127.0.0.1:7897` 或 Windows 当前用户系统代理已启用并指向 `127.0.0.1:7897`
- **THEN** 有效 `llm.proxy` 为 `system`（来源 `default`），发往远端 HTTPS 模型服务的请求经由 `127.0.0.1:7897` 代理发送，发往 `http://localhost:5700` 等回环地址的请求保持直连

#### Scenario: 显式设置强制直连
- **WHEN** 系统或环境中存在代理设置，但用户在 `config.toml` 或模型设置中保存 `llm.proxy = "direct"`
- **THEN** 后续模型相关远端请求忽略环境变量与系统代理并直接连接目标服务

#### Scenario: 显式指定手动 HTTP 代理
- **WHEN** 用户配置 `llm.proxy = "http://127.0.0.1:7897/"`
- **THEN** 系统归一化保存为 `http://127.0.0.1:7897`，后续模型相关远端请求经由该代理发送，本机回环请求仍直连

#### Scenario: 拒绝非法代理值
- **WHEN** 用户通过 raw 编辑器、结构化接口、模型设置或 `LLM_PROXY` 提交 `socks5://127.0.0.1:7897`、`http://user:pass@127.0.0.1:7897`、`http://127.0.0.1` 或任意非合法字符串
- **THEN** 系统拒绝该配置并报告可读错误，不写入磁盘且不改变当前运行配置

#### Scenario: 代理不影响本地事件与受保护直连通道
- **WHEN** 用户保存 `llm.proxy = "http://127.0.0.1:7897"`
- **THEN** 本地事件查询、外部 MCP 固定 IP 连接与开发者观测传输均不经由该代理

## MODIFIED Requirements

### Requirement: SPEC-CFG-LIVE-001 LLM 应用范围与组件差异
应用内保存 SHALL 支持 `llm.api-key`、`llm.base-url`、`llm.model`、`llm.temperature`、`llm.provider`、`llm.chatgpt-account`、`llm.chatgpt-model`、`llm.proxy`
对新工作生效。温度变更 SHALL 影响支持该参数的 API Key 聊天模型，plain/summary 与压缩 SHALL 保持既有低温策略；ChatGPT 仅发送其支持的参数，不修改另一认证方式的温度。`llm.proxy` 变更 SHALL 在保存后无需重启即对新的 API Key 模型工作、ChatGPT 授权/推理请求、LLM 状态检查及已启用 Embedding 客户端的新请求生效，MUST NOT 列为需重启，也不得自动启用原本禁用的 Embedding 功能。
系统 SHALL 按解析后的组件配置比较差异；只有注释或来源变化而有效模型参数相同时 MUST NOT 重建模型。
非热更新组件的重启提示 SHALL 对比其实际运行配置与最新已保存配置，恢复原值后 SHALL 清除该待重启提示。
配置生效策略 SHALL 由后端集中声明，桌面接口和 Agent 工具 MUST 使用同一声明。

#### Scenario: 同时保存模型与端口
- **WHEN** 一次保存同时修改 LLM 模型与服务端口
- **THEN** 新 LLM 工作采用新模型，端口保持当前监听值并列为需重启，不因重建模型提前应用端口或其它启动期配置

#### Scenario: 修改代理设置热生效
- **WHEN** 用户在模型设置或高级配置中修改 `llm.proxy` 并保存
- **THEN** 保存结果不报告 `llm.proxy` 需重启，新的模型对话、摘要、ChatGPT 授权与推理以及已启用 Embedding 请求均采用新代理配置，且不会自动启用已禁用的 Embedding

#### Scenario: 仅修改注释
- **WHEN** 用户只修改 TOML 注释或空行后保存
- **THEN** 原文逐字保存，模型运行版本不变化，不产生额外连接或重启提示

#### Scenario: 恢复待重启配置
- **WHEN** 用户将尚未生效的启动期配置改回当前运行值
- **THEN** 对应待重启提示消失，其它尚未生效的组件提示继续保留

#### Scenario: Embedding 继承密钥变化
- **WHEN** 已运行的 Embedding 客户端继承 LLM 密钥，用户改变有效 LLM 密钥
- **THEN** 新 LLM 工作采用新密钥，Embedding 继续使用当前运行配置，结果明确指出 Embedding 密钥差异需重启；未运行的 Embedding MUST NOT 被自动启用

#### Scenario: 外部编辑文件
- **WHEN** 用户仅通过外部编辑器修改 config.toml，未经过应用保存入口
- **THEN** 本期不保证运行时自动切换；后续启动或应用内保存 SHALL 重新解析当前文件

#### Scenario: provider 缺省与认证方式切换
- **WHEN** 旧配置缺少 provider，或用户显式切换至 ChatGPT
- **THEN** 旧配置继续使用 API Key；显式切换后新工作使用独立 ChatGPT 账户与模型，原有 API Key 连接字段保留

### Requirement: SPEC-TOML-API-002 结构化端点与 ConfigTools
结构化配置端点和 ConfigTools SHALL 继续使用点分键、后端白名单、统一生效策略、应用结果及同一 config.toml。
LLM 与 Embedding 连接测试端点 SHALL 保持可用并遵循待测配置中的 `llm.proxy`。结构化写入 MAY 重排并重生成 TOML，但 MUST 产生与
输入 flat map 等价的可解析结果。
结构化配置 SHALL 使用 `events` 事件服务分组及 `collection.title.enabled/pollMs` 标题采集字段；LLM 结构化配置包含 `provider`、`chatgpt-account`、`chatgpt-model` 与 `proxy` 非敏感字段，其余配置分组、字段与端点路径保持原有契约。旧 `aw` 分组中的本次移除配置以及 `collection.content`、`collection.content.pollMs` MUST 按 SPEC-TOML-RENAME-002 拒绝，不能静默跳过后报告成功。Agent 配置工具 SHALL 使用新点分键，并保持原有可写项范围，MUST NOT 将 `llm.proxy` 加入 Agent 可写白名单。

#### Scenario: Agent 修改配置
- **WHEN** ConfigTools 设置允许键
- **THEN** 值经统一校验写入 config.toml，并返回新工作生效、需重启或不可用等准确结果

#### Scenario: Agent 尝试修改代理配置
- **WHEN** Agent 配置工具尝试设置 `llm.proxy`
- **THEN** 工具拒绝该键，不写入配置、不报告成功

#### Scenario: Agent 在当前轮修改模型
- **WHEN** Agent 配置工具在正在执行的聊天轮次中保存新模型
- **THEN** 保存及时返回，当前轮继续完成，下一轮采用新模型，不等待当前轮结束而产生自锁

#### Scenario: 三种保存入口拒绝非法模型参数
- **WHEN** raw、结构化或 Agent 工具提交类型错误、非有限或超出 0..2 的温度、非法 `llm.proxy` 或不可用作 HTTP(S) 基础地址的值
- **THEN** 系统按相同规则拒绝，保留原文件和当前运行配置；API Key 模式的缺失或空密钥按未配置状态处理，ChatGPT 模式按所选账户、模型和授权状态判断可用性

#### Scenario: 结构化新采集配置
- **WHEN** 当前事件服务以默认标题配置运行，客户端提交 `{"collection":{"title":{"enabled":false,"pollMs":800}}}`
- **THEN** 保存 `events.collection.title.enabled=false` 和 `events.collection.title.pollMs=800`，输出 TOML 可解析，响应准确报告事件服务组件需重启

#### Scenario: Agent 使用已移除键
- **WHEN** Agent 配置工具尝试设置 `aw.collection.content`
- **THEN** 工具返回该名称已移除及应使用 `events.collection.title.enabled` 的错误，不写入配置、不报告成功
