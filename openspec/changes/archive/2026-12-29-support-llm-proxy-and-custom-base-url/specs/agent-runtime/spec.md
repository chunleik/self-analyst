## MODIFIED Requirements

### Requirement: SPEC-AGT-001 配置驱动的对话模型
Agent SHALL 根据有效 provider 使用 OpenAI-compatible API Key chat model 或 ChatGPT OAuth Responses model；API Key 模式读取 base URL、model、temperature 与 proxy，ChatGPT 模式读取独立账户、模型选择与 proxy，maxIters 继续使用既有配置。API Key 模式的对话模型与 plain/summary 模型 SHALL 直接向归一化后的 `<baseUrl>/chat/completions` 发送请求，MUST NOT 在 `baseUrl` 不以 `/v<数字>` 结尾时额外插入 `/v1` 路径段，确保兼容 `/v1`、`/api/v1`、`/v1beta/openai` 及自定义路径前缀的 OpenAI-compatible 服务。所有生成调用 MUST NOT 发送客户端输出上限参数，包括 max_tokens 与 max_completion_tokens。对话模型 SHALL 支持流式输出；plain/summary 模型 SHALL 向调用方提供非流式完整结果；API Key 模式使用低温配置，ChatGPT 模式只发送其协议支持的生成参数。API Key 与 ChatGPT 模型的远端 HTTP 请求 SHALL 遵循有效 `llm.proxy` 配置路由，且本机回环目标 MUST 始终直连。
每次对话模型执行 SHALL 使用 45 秒超时和单次尝试，plain/summary 调用 SHALL 单次尝试并以调用方超时为准（内部上限 5 分钟），除非未来显式修改契约。所选连接缺少有效 API key 或具备推理权限的 ChatGPT 授权时，
应用本地服务 SHALL 继续启动，聊天 SHALL unavailable/degraded；之后通过应用保存有效密钥或选择具备推理权限的已授权 ChatGPT 账户 SHALL
允许新的聊天恢复可用。LLM 连接参数（含 `llm.proxy`）SHALL 在新工作开始时生效，maxIters 仍在 Agent 重建或应用重启后生效。

#### Scenario: 自定义模型配置
- **WHEN** 用户通过应用保存不同 model、base URL、temperature 或 proxy
- **THEN** 后续新工作使用保存后的有效配置，无需重启；plain/summary 保持低温非流式策略

#### Scenario: 非 /v1 路径前缀的 OpenAI-compatible 服务
- **WHEN** 用户配置 Base URL 为 `https://generativelanguage.googleapis.com/v1beta/openai`（或末尾带 `/`）并执行对话或摘要生成
- **THEN** 流式对话与非流式 plain/summary 请求均发往 `/v1beta/openai/chat/completions`，不附加多余 `/v1`，且继续不发送输出上限参数

#### Scenario: 模型请求按代理配置路由且回环直连
- **WHEN** 有效 `llm.proxy` 配置为显式 HTTP 代理或系统代理，目标模型地址分别为远端域名和本机回环地址
- **THEN** 发往远端域名的对话与摘要请求经由解析出的 HTTP 代理发送且不跟随重定向；发往本机回环地址的请求始终直连不经代理

#### Scenario: API key 缺失
- **WHEN** LLM API key 为空或占位值
- **THEN** 本地采集和桌面服务继续启动，Agent 对话报告不可用

#### Scenario: maxIters 启动期配置
- **WHEN** 用户修改 maxIters 但未重启应用
- **THEN** 当前 Agent 的迭代上限保持不变并提示需重启；随后仅修改模型或代理也不得意外应用该上限

#### Scenario: ChatGPT 没有直接模型权限
- **WHEN** 所选 ChatGPT 账户只有有效登录身份但缺少直接模型访问授权
- **THEN** 本地服务继续运行，新模型工作明确要求补充授权或套餐权限，不自动使用已保存 API Key

### Requirement: SPEC-AGT-LIVE-001 一轮工作固定模型版本
一轮聊天 SHALL 在获得既有应用级聊天 gate 后、开始压缩或推理前固定模型版本。该轮的压缩、推理、
工具调用和后续模型调用 SHALL 使用同一版本（包括其对应的连接地址、模型名、温度与代理传输配置）；其它独立摘要、Wiki 或长期记忆 LLM 工作 SHALL 在各自
工作开始时固定版本。配置发布 MUST NOT 中断现有流、清空上下文或解除应用级聊天互斥。
保存成功后开始的新工作 SHALL 采用新版本，包括先创建惰性请求、后实际开始的工作。

#### Scenario: 工具调用期间切换模型
- **WHEN** 当前轮完成首次推理、等待工具执行时用户保存新模型
- **THEN** 该轮工具之后的推理仍使用旧模型，下一轮使用新模型，历史和工具结果保持完整

#### Scenario: 工具调用期间切换代理
- **WHEN** 当前轮完成首次推理、等待工具执行时用户保存新 `llm.proxy`
- **THEN** 该轮工具之后的推理仍使用旧版本代理传输，下一轮使用新版本代理传输，历史和工具结果保持完整

#### Scenario: 新版本摘要与旧回答并行
- **WHEN** 保存后旧回答仍在输出且新的独立摘要任务开始
- **THEN** 旧回答使用旧版本，摘要使用新版本，各自的模型名、参数、代理配置和计量对应实际调用

#### Scenario: 惰性请求在保存后开始
- **WHEN** 请求对象在保存前创建，但实际执行在保存成功后开始
- **THEN** 请求采用新版本，不因提前创建对象而固定旧配置
