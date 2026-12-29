## MODIFIED Requirements

### Requirement: SPEC-AGT-001 配置驱动的对话模型
Agent SHALL 根据有效 provider 使用 OpenAI-compatible API Key chat model、ChatGPT OAuth Responses model 或本地受控 CLI model；API Key 模式读取 base URL、model、temperature 与 proxy，ChatGPT 模式读取独立账户、模型选择与 proxy，CLI 模式读取 `llm.cli-backend`、`llm.cli-command`、`llm.cli-model` 与 proxy，maxIters 继续使用既有配置。API Key 模式的对话模型与 plain/summary 模型 SHALL 直接向归一化后的 `<baseUrl>/chat/completions` 发送请求，MUST NOT 在 `baseUrl` 不以 `/v<数字>` 结尾时额外插入 `/v1` 路径段，确保兼容 `/v1`、`/api/v1`、`/v1beta/openai` 及自定义路径前缀的 OpenAI-compatible 服务。所有生成调用 MUST NOT 发送客户端输出上限参数，包括 max_tokens 与 max_completion_tokens。对话模型 SHALL 支持流式输出；plain/summary 模型 SHALL 向调用方提供非流式完整结果；API Key 模式使用低温配置，ChatGPT 与 CLI 模式只发送其协议支持的生成参数。API Key 与 ChatGPT 模型的远端 HTTP 请求 SHALL 遵循有效 `llm.proxy` 配置路由且本机回环目标 MUST 始终直连；CLI 模式 SHALL 按有效 `llm.proxy` 配置为 CLI 子进程设置或清除标准代理环境变量。
API Key 与 ChatGPT 模式的每次对话模型执行 SHALL 使用 45 秒超时和单次尝试；CLI 模式的每次对话模型执行 SHALL 使用 120 秒超时和单次尝试；三种模式的 plain/summary 调用均 SHALL 单次尝试并以调用方超时为准（内部上限 5 分钟），除非未来显式修改契约。所选连接缺少有效 API key、缺少具备推理权限的 ChatGPT 授权或目标 CLI 可执行文件缺失/非法时，
应用本地服务 SHALL 继续启动，聊天 SHALL unavailable/degraded；之后通过应用保存有效密钥、选择具备推理权限的已授权 ChatGPT 账户或修复有效 CLI 配置 SHALL
允许新的聊天恢复可用。LLM 连接参数（含 `llm.proxy` 与 `llm.cli-*`）SHALL 在新工作开始时生效，maxIters 仍在 Agent 重建或应用重启后生效。

#### Scenario: 自定义模型配置
- **WHEN** 用户通过应用保存不同 model、base URL、temperature、proxy 或 CLI 配置
- **THEN** 后续新工作使用保存后的有效配置，无需重启；plain/summary 保持既有策略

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
- **THEN** 当前 Agent 的迭代上限保持不变并提示需重启；随后仅修改模型、代理或 CLI 配置也不得意外应用该上限

#### Scenario: ChatGPT 没有直接模型权限
- **WHEN** 所选 ChatGPT 账户只有有效登录身份但缺少直接模型访问授权
- **THEN** 本地服务继续运行，新模型工作明确要求补充授权或套餐权限，不自动使用已保存 API Key

#### Scenario: CLI 模式全量服务对话与后台摘要
- **WHEN** 用户将活动连接保存为 `provider=cli` 并指向已安装的内置 CLI 预设
- **THEN** 交互对话、定时任务、Wiki 摘要、上下文压缩与摘要修复均采用该 CLI 运行版本，对话单次推理遵循 120 秒超时且单次尝试，plain/summary 遵循调用方超时（上限 5 分钟）

#### Scenario: CLI 可执行目标不可用时降级启动
- **WHEN** 配置为 `provider=cli` 但所选 CLI 未安装或覆盖路径不可用
- **THEN** 本地采集和桌面服务继续启动，聊天与摘要报告模型不可用，不自动回退到已保存的 API Key 或 ChatGPT

### Requirement: SPEC-AGT-LIVE-001 一轮工作固定模型版本
一轮聊天 SHALL 在获得既有应用级聊天 gate 后、开始压缩或推理前固定模型版本。该轮的压缩、推理、
工具调用和后续模型调用 SHALL 使用同一版本（包括其对应的连接地址、模型名、温度、CLI 预设与可执行路径以及代理传输配置）；其它独立摘要、Wiki 或长期记忆 LLM 工作 SHALL 在各自
工作开始时固定版本。配置发布 MUST NOT 中断现有流、清空上下文或解除应用级聊天互斥。
保存成功后开始的新工作 SHALL 采用新版本，包括先创建惰性请求、后实际开始的工作。

#### Scenario: 工具调用期间切换模型
- **WHEN** 当前轮完成首次推理、等待工具执行时用户保存新模型或切换至 CLI 模式
- **THEN** 该轮工具之后的推理仍使用旧模型，下一轮使用新模型，历史和工具结果保持完整

#### Scenario: 工具调用期间切换代理
- **WHEN** 当前轮完成首次推理、等待工具执行时用户保存新 `llm.proxy`
- **THEN** 该轮工具之后的推理仍使用旧版本代理传输，下一轮使用新版本代理传输，历史和工具结果保持完整

#### Scenario: 新版本摘要与旧回答并行
- **WHEN** 保存后旧回答仍在输出且新的独立摘要任务开始
- **THEN** 旧回答使用旧版本，摘要使用新版本，各自的模型名、参数、代理配置、CLI 目标和计量对应实际调用

#### Scenario: 惰性请求在保存后开始
- **WHEN** 请求对象在保存前创建，但实际执行在保存成功后开始
- **THEN** 请求采用新版本，不因提前创建对象而固定旧配置

### Requirement: SPEC-AGT-LIVE-002 首次配置恢复与移除配置
本地存储、桌面会话和基础采集 SHALL 能在 LLM 未配置时保持可用。首次补填有效连接配置（API Key、ChatGPT 或可用 CLI）后，新的聊天、
摘要以及其它依赖已满足的 Wiki LLM 工作 SHALL 无需重启恢复，状态接口与界面 SHALL 反映实际可用性。
系统 MUST NOT 因恢复 LLM 而打开用户禁用的 Wiki、Embedding、联网搜索或采集功能。
删除或清空配置后若所选 API Key 为空或占位值、所选 ChatGPT 账户已断开或不具备推理权限、或所选 CLI 不可执行，后续新 LLM 工作 SHALL 报告未配置或不可用，正在执行的旧工作
SHALL 按既有完成、取消及超时流程结束；重新补齐有效配置后 SHALL 可再次恢复。

#### Scenario: 初次填写密钥
- **WHEN** 应用因没有 LLM 配置而启动为降级状态，用户随后保存有效连接配置
- **THEN** 后续聊天可开始，已满足其它依赖的摘要服务可使用模型，已有会话与长期记忆仍可访问

#### Scenario: 清空后再次填写
- **WHEN** 用户将有效密钥清空，之后再次保存有效密钥
- **THEN** 中间的新工作明确不可用，后续恢复且不丢失原会话和用量

#### Scenario: 更换已授权账户
- **WHEN** 用户保存另一个具备所需授权的 ChatGPT 账户和模型
- **THEN** 新工作使用新连接，既有工作继续持有原模型版本，不清空本地会话、不绕过预算、不自动启用 Embedding

#### Scenario: 切换有效 CLI 恢复可用
- **WHEN** 应用因缺少配置或所选 CLI 不可执行处于降级状态，用户随后保存可用的本机 CLI 预设配置
- **THEN** 新工作无需重启即采用该 CLI 连接，既有工作继续持有原模型版本，不清空本地会话、不绕过预算、不自动启用 Embedding

### Requirement: SPEC-AGT-INT-003 模型出口的统一目标核对
普通聊天、压缩及独立会话摘要使用邮箱来源内容时，SHALL 在每次实际模型发送前检查该运行版本的目标是否已获授权。API Key 与 ChatGPT 连接使用规范化 HTTP(S) 接收端点标识，CLI 连接 SHALL 使用与本机路径无关的稳定 CLI 接收方标识（如 `cli://codex`、`cli://antigravity`、`cli://claude`）。更换接收目标（包括在 API Key、ChatGPT 与 CLI 之间切换，或在不同 CLI 预设之间切换）后 MUST 在用户确认前阻止相关远端生成，允许本地确定性降级；同目标的凭据轮换或仅修改同一 CLI 预设的本地可执行文件路径不得悄悄改变接收身份。模型不可用或授权等待 SHALL 不阻塞本地会话查看和删除。

#### Scenario: 先压缩后生成的聊天
- **WHEN** 含邮箱来源的会话在切换目标后先触发上下文压缩
- **THEN** 压缩开始前检查目标授权，未确认时不把历史发送到新目标，也不先压缩再弹确认

#### Scenario: 含邮箱来源会话切换至 CLI 或更换 CLI 预设
- **WHEN** 会话已读取邮箱数据且先前授权了 API Key 端点或 `cli://codex`，用户随后将活动连接切换为 `cli://antigravity`
- **THEN** 下次发送或压缩前系统识别接收目标变更并要求用户确认，未确认前阻止调用该新 CLI
