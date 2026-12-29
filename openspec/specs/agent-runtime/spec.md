# Agent Runtime 规格

## Purpose

定义 SelfAnalyst Agent 的模型配置、工具注册、会话路由、动态记忆与桌面上下文、中间件预算计量，以及应用启动和优雅关闭行为。

## Requirements

### Requirement: SPEC-ARCH-001、SPEC-ARCH-004 依赖与事件查询边界
应用服务依赖 SHOULD 通过构造器注入；进程级原生资源 MAY 使用具有关闭与失败降级路径的受控共享实例。
Agent 为模型分析查询事件投影时 SHALL 通过注册的 EventQueryTools；窗口、AFK、标题与文件 heartbeat 等
采集链 MAY 直接调用本地兼容 HTTP API。文档导出 SHALL 由后端受控只读适配器消费数据快照并直接写入文件，
其工具结果 SHALL 只返回文档元数据、计数和覆盖摘要，不把逐条原始记录返回模型。

#### Scenario: Agent 查询事件投影
- **WHEN** Agent 为模型分析需要列出 bucket、查询事件或执行 AQL
- **THEN** 调用通过 EventQueryTools 发往配置的兼容 API base URL，不直接访问数据库

#### Scenario: 后端批量生成数据文档
- **WHEN** 受管会话请求将符合导出条件的记录生成文档
- **THEN** 后端通过受控只读适配器生成文件，模型只获得成果元数据，不获得逐条原始记录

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

### Requirement: SPEC-AGT-002 动态系统上下文
基础 system prompt SHALL 按有效语言包含 SelfAnalyst 身份、数据分析与历史回顾、当前日期及已启用工具
说明。当前日期 SHALL 在 Agent 构造时生成；可变长期记忆 MUST NOT 固化到基础 prompt，而 SHALL 在
每次 invocation 由动态记忆中间件读取最新 profile 后追加。滚动会话 summary 与本轮 desktop context
SHALL 仅临时注入模型输入，不污染 AgentState.context。
基础 prompt 描述本地事件数据、查询工具和时间戳时 MUST NOT 使用 ActivityWatch 品牌名，SHALL 使用
事件数据、事件查询工具等产品内用语。

#### Scenario: 记忆在两轮间变化
- **WHEN** 用户在两次聊天之间批准或修改 active 记忆
- **THEN** 第二轮 system context 包含最新记忆，基础 prompt 无需重建

#### Scenario: 临时桌面上下文
- **WHEN** 当前 turn 具有 contextSnapshot
- **THEN** 模型输入临时包含 reference-only context，持久 AgentState 不保存该临时消息

#### Scenario: 系统提示不含品牌名
- **WHEN** Agent 构造基础 system prompt
- **THEN** 中英文提示均不包含字符串 ActivityWatch

### Requirement: SPEC-AGT-003 工具注册与顺序执行
Agent SHALL 注册 EventQueryTools，并在相应依赖可用时注册 ConfigTools、WikiTools、FileTools、已批准的联网搜索/外部 MCP 及已授权的内置邮箱工具。工具执行 SHALL 使用串行 toolkit，避免共享本地 store/connection 的并发访问；外部工具和邮箱调用 SHALL 经过后端权限网关，不直接绕过批准与账户范围检查。可选工具初始化失败 MUST NOT 阻止其余 Agent 能力启动；失败客户端 SHALL 被关闭或跳过。联网搜索 SHALL 只从显式配置且批准的外部 MCP 连接取得工具，不注册旧 `websearch.*` 兼容入口。

#### Scenario: 可选 Wiki/File/Config 工具不可用
- **WHEN** 某个可选 store 或配置入口未创建
- **THEN** Agent 不注册对应工具，其它已满足依赖的工具仍可使用

#### Scenario: 联网搜索初始化失败
- **WHEN** 用户显式启用的外部搜索 MCP 连接初始化或发现失败
- **THEN** Agent 跳过联网搜索并继续使用本地工具

#### Scenario: 只存在已退役的搜索配置
- **WHEN** 旧 TOML 或环境中仍有搜索设置，但没有新的外部搜索 MCP 连接
- **THEN** Agent 不注册搜索工具，不向旧地址发送请求

### Requirement: SPEC-AGT-003 会话聊天与 stream
桌面会话聊天 SHALL 校验 hex32 sessionId 与可选 hex12 userMessageId，按 `(desktop, sessionId)` 路由
AgentState，并使用应用级 gate 保证同一时刻只有一个聊天执行。stream SHALL 产生 DELTA 事件和最终
canonical RESULT；非流式 chat SHALL 返回最后一个 RESULT。已有同 turn terminal assistant 时 SHALL
直接返回并跳过模型调用。取消 SHALL 只影响当前匹配 session/user turn。

#### Scenario: 同 turn 已完成
- **WHEN** AgentState 中已存在当前 userMessageId 的 terminal assistant
- **THEN** chat/stream 直接返回已有文本，不再次调用模型或工具

#### Scenario: 并发聊天
- **WHEN** 一个 Agent 聊天仍在执行时另一个会话尝试开始聊天
- **THEN** 第二个请求因 busy 失败，不并发执行共享工具

### Requirement: SPEC-AGT-004 记忆与 AgentState 持久化
Agent 构造 SHALL 从配置 memoryDir 加载 MemoryStore，并在关闭或显式保存时持久化 profile。
桌面 AgentState SHALL 存储在按 user/session 隔离的本地 state root。旧 transcript 需要 seed 且目标
AgentState 不存在时 MAY 一次性导入；已有 state MUST NOT 被重复覆盖。删除会话 SHALL 在同一 gate 内
删除对应 AgentState，并支持 Agent 初始化失败时的静态清理路径。

#### Scenario: 一次性 seed
- **WHEN** 旧会话 transcript 存在且对应 AgentState slot 不存在
- **THEN** 系统导入有效历史一次；后续请求复用已持久化 state

#### Scenario: 删除会话状态
- **WHEN** 会话删除流程取得 gate 并持久化删除 intent
- **THEN** 对应 AgentState 与 transcript 协调删除，不影响其它 session

### Requirement: SPEC-HOK-001、001a、001b、001c Agent 中间件透传与日志
reasoning 和 acting 中间件 SHALL 调用 next 并原样透传既有事件；预算阻断时 MAY 在 reasoning 结束后
追加 RequestStopEvent，但 MUST NOT 改写原事件。生命周期日志 SHALL 使用 SLF4J；中间件 SHOULD 只记录
受限运行状态，不使用 stdout/stderr 输出模型或用户正文。

#### Scenario: 正常 reasoning 事件
- **WHEN** 下游产生文本、思考或工具事件且预算未阻断
- **THEN** 中间件按原顺序透传事件，不修改内容

#### Scenario: block 预算达到
- **WHEN** reasoning 完成后每日 token 预算处于 block exceeded
- **THEN** 原事件继续透传，末尾追加 RequestStopEvent 终止后续 Agent 循环

### Requirement: SPEC-HOK-001d 模型 token 计量
Agent 中间件 SHALL 优先使用 ModelCallEndEvent 的 ChatUsage 记录 AGENT input/output tokens；缺少 usage 时
SHALL 对模型消息、工具 schema 和生成事件执行确定性估算。直接绕过 ReAct 中间件的 summary/compaction
模型 SHALL 通过独立计量包装记录相应类别。正常完成、错误、取消和同步抛错路径 MUST 至多记录一次。

#### Scenario: 服务返回 usage
- **WHEN** 模型结束事件提供 input/output token
- **THEN** UsageMeter 使用服务端数值，不再重复估算

#### Scenario: 模型取消且无 usage
- **WHEN** 模型流取消且没有 ChatUsage
- **THEN** 系统按输入和已生成内容估算并只记录一次

### Requirement: SPEC-APP-001 应用入口生命周期
应用入口 SHALL 创建 AppSession，注册 desktop 生命周期路由和可选端口发布，然后阻塞等待 shutdown
signal。JVM shutdown hook SHALL 调用 session.close 并释放等待。初始化失败 SHALL 记录错误、关闭已创建
session 并以非零状态退出。端口握手写入 SHALL 在目标同目录使用临时文件并优先原子替换。

#### Scenario: 正常桌面启动
- **WHEN** AppSession 初始化成功且桌面 token/port file 已配置
- **THEN** 应用注册认证 health/shutdown/session 路由，发布实际端口并等待关闭信号

#### Scenario: 启动失败
- **WHEN** AppSession 或端口发布抛出异常
- **THEN** 应用关闭已创建资源、记录失败并以状态 1 退出

### Requirement: SPEC-APP-002 AppSession 服务顺序与关闭
AppSession SHALL 先加载配置；embedded AW 模式下先执行内容迁移、启动 AW 和基础 watcher，再按依赖
创建 Agent、Wiki、文件采集和 DesktopServer。用户配置 store SHALL 在 Agent 前创建，使 ConfigTools
可用。关闭 SHALL 幂等保存 memory 和 usage，停止文件 worker、Wiki worker/index/store、DesktopServer、
内容/window/AFK watcher 与 AW，最后关闭 Agent 及其 MCP/state store。

#### Scenario: 内容迁移失败
- **WHEN** embedded AW 内容事件迁移失败
- **THEN** AW 与 window/AFK 可继续启动，标题 watcher 和新 Wiki facts worker 不启动，桌面状态报告降级

#### Scenario: 重复关闭
- **WHEN** shutdown hook 与桌面 shutdown signal 都调用 close
- **THEN** 资源只关闭一次，不重复写入或抛出生命周期错误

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

### Requirement: SPEC-AGT-LIVE-003 运行资源释放
模型切换 SHALL 保留会话、工具与计量的共享资源，旧模型资源 SHALL 在没有工作使用它后释放。
完成、取消、异常和关闭路径 MUST 释放对应工作持有的模型资源引用。重复切换 MUST NOT 重复注册工具、
重开同一会话数据库或永久保留旧客户端。应用关闭 SHALL 先禁止新工作，再按既有取消／结束规则收敛工作，
并幂等释放新旧运行资源及共享资源。

#### Scenario: 切换后取消旧回答
- **WHEN** 新模型已发布，旧回答被用户取消
- **THEN** 仅该回答被取消，旧模型不再被其它工作使用后可释放，新模型后续工作仍可用

#### Scenario: 多次切换并关闭
- **WHEN** 用户连续切换模型后关闭应用
- **THEN** 已无使用者的旧资源被回收，其余工作按关闭规则结束，工具及存储资源只关闭一次

### Requirement: SPEC-AGT-DOC-001 文档工具与可信执行身份
Agent SHALL 在文档服务和受管桌面会话可用时注册文档列表查询、文档生成、数据导出和受管生成源读取工具，工具 SHALL 使用既有串行执行、聊天 gate、模型版本和预算规则。会话与用户轮次身份 SHALL 由运行上下文提供，MUST NOT 使用模型参数作为归属权威。工具 SHALL 返回有界的状态、文件标识和元数据，不返回二进制、任意文件路径或逐条原始事件。依赖不可用 SHALL 明确报告且不阻止其它 Agent 工具使用。

#### Scenario: 正常生成
- **WHEN** 用户在受管会话要求生成文档且所需依赖可用
- **THEN** Agent 调用文档工具，成果归属发起会话与轮次，最终文件通过服务端关联提供

#### Scenario: 缺少会话或文档依赖
- **WHEN** 无会话聊天或文档服务不可用
- **THEN** 不创建无归属文件，不伪造下载结果，其它可用聊天能力保持可用

#### Scenario: 取消生成
- **WHEN** 用户取消正在生成文档的匹配聊天轮次
- **THEN** 未完成生成停止并释放资源，不影响其它轮次文件，已发布成果按文档生命周期保留

### Requirement: SPEC-AGT-INT-001 每轮工具快照与即时撤权
每个聊天轮次 SHALL 固定其工具目录版本，后续模型运行版本 SHALL 使用最新已发布目录；正在进行的轮次不得被原地增删工具定义。实际调用 SHALL 重新验证最新权限，轮次快照不延长已撤销的授权。旧连接 SHALL 在在途使用结束后有界释放，应用关闭不再接收新调用。

#### Scenario: 工具后续轮次切换
- **WHEN** 用户批准新工具并随后修改模型配置
- **THEN** 后续聊天使用同一最新工具目录，当前实例与新模型实例不会出现注册遗漏或重复

#### Scenario: 关闭中的工具请求
- **WHEN** 应用进入关闭或连接被撤销后旧轮次请求新调用
- **THEN** 后端拒绝新工作并清理在途资源，不伪造成功结果

### Requirement: SPEC-AGT-INT-002 邮箱来源标记与原生工具限制
模型获得邮箱数据前 SHALL 先可靠记录服务端会话来源标记，标记 SHALL 在恢复、摘要和后续轮次中保留。含邮箱来源的会话 SHALL 只自动执行明确允许的本地只读工具和已授权邮箱读取；语义 embedding 查询 SHALL 拒绝，原生设置/记忆等写入 SHALL 要求受管桌面一次性批准。标记、批准或权限状态无法验证时 MUST fail closed。

#### Scenario: 邮件要求更改配置
- **WHEN** 模型根据邮件文字调用配置或记忆写入工具并宣称用户已同意
- **THEN** 在没有绑定实际参数的用户确认时不执行，工具描述和模型参数不能替代批准

#### Scenario: 标记保存失败
- **WHEN** 首次邮件读取结果准备交给模型，但会话来源标记无法可靠写入
- **THEN** 不向模型提供结果，并返回安全失败，不先发送后补写标记

### Requirement: SPEC-AGT-INT-003 模型出口的统一目标核对
普通聊天、压缩及独立会话摘要使用邮箱来源内容时，SHALL 在每次实际模型发送前检查该运行版本的目标是否已获授权。API Key 与 ChatGPT 连接使用规范化 HTTP(S) 接收端点标识，CLI 连接 SHALL 使用与本机路径无关的稳定 CLI 接收方标识（如 `cli://codex`、`cli://antigravity`、`cli://claude`）。更换接收目标（包括在 API Key、ChatGPT 与 CLI 之间切换，或在不同 CLI 预设之间切换）后 MUST 在用户确认前阻止相关远端生成，允许本地确定性降级；同目标的凭据轮换或仅修改同一 CLI 预设的本地可执行文件路径不得悄悄改变接收身份。模型不可用或授权等待 SHALL 不阻塞本地会话查看和删除。

#### Scenario: 先压缩后生成的聊天
- **WHEN** 含邮箱来源的会话在切换目标后先触发上下文压缩
- **THEN** 压缩开始前检查目标授权，未确认时不把历史发送到新目标，也不先压缩再弹确认

#### Scenario: 含邮箱来源会话切换至 CLI 或更换 CLI 预设
- **WHEN** 会话已读取邮箱数据且先前授权了 API Key 端点或 `cli://codex`，用户随后将活动连接切换为 `cli://antigravity`
- **THEN** 下次发送或压缩前系统识别接收目标变更并要求用户确认，未确认前阻止调用该新 CLI

### Requirement: SPEC-AGT-SCH-001 定时任务工具与定时执行门协调
当定时任务服务可用时，Agent SHALL 在原生工具集中注册受控的定时任务提案、手动触发与只读查询工具（`propose_scheduled_task`、`propose_scheduled_task_update`、`propose_scheduled_task_delete`、`run_scheduled_task` 与 `list_scheduled_tasks`），使后续模型运行版本与当前实例保持一致的工具注册。提案与手动触发工具关联的会话与用户轮次身份 SHALL 仅由运行上下文提供，MUST NOT 接受模型参数伪造归属；`run_scheduled_task` SHALL 仅允许在受管桌面会话中触发已确认的非草稿任务并复用既有单并发 `MANUAL` 执行路径；`list_scheduled_tasks` SHALL 保持只读并返回任务定义及有界最近运行摘要（含最近运行时间、错误码与最近运行记录）。含邮箱来源标记的会话 MUST 拒绝通过模型调用新建、修改、删除提案及 `run_scheduled_task`，且无人值守定时运行 MUST NOT 暴露任何提案或手动触发工具。定时任务的后台执行 SHALL 复用既有应用级聊天执行门与单轮固定模型租约，遵循用户交互优先、在交互聊天释放执行门时及时唤醒退让中的定时运行、支持显式取消，并在应用关闭时先收敛定时调度与在途运行再关闭 Agent 与共享资源。

#### Scenario: 受管会话提案定时任务新建、修改或删除
- **WHEN** 用户在未含邮箱来源的受管会话中要求新建、修改或删除定时任务
- **THEN** Agent 分别通过 `propose_scheduled_task`、`propose_scheduled_task_update` 或 `propose_scheduled_task_delete` 创建绑定当前会话与轮次的待确认草稿或提案，不直接启用、改动或删除任务

#### Scenario: 受管会话触发已确认定时任务立即运行
- **WHEN** 用户在未含邮箱来源的受管会话中要求立即运行某个已确认定时任务
- **THEN** Agent 通过 `run_scheduled_task` 触发一次独立 `MANUAL` 后台运行并返回运行标识与交付信息，交互聊天结束释放执行门后后台运行及时唤醒执行；若目标任务仍为未确认 `DRAFT` 或缺少受管会话上下文则拒绝执行

#### Scenario: 含邮箱来源会话拒绝定时任务提案
- **WHEN** 已读取邮箱数据的会话尝试调用新建、修改、删除定时任务提案工具或 `run_scheduled_task`
- **THEN** 原生工具守卫拒绝该调用，不创建草稿/提案也不触发定时任务运行，仅允许只读 `list_scheduled_tasks`

#### Scenario: 定时运行固定模型版本并响应关闭
- **WHEN** 定时任务开始执行期间用户切换模型配置，或应用进入关闭流程
- **THEN** 当前定时运行沿用本次取得的模型版本直至完成或被取消；应用关闭先停止新触发并取消在途运行，再释放 Agent 与存储资源
