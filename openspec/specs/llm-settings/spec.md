# 独立模型设置规格

## Purpose

定义桌面端独立的大模型连接设置能力，使用户无需编辑整份配置文件即可管理当前模型连接、验证草稿和发现可用模型，并明确凭据保护、配置保真及运行时应用结果的边界。

## Requirements

### Requirement: SPEC-LLMSET-001 独立设置查询与单连接范围
系统 SHALL 提供受既有桌面认证及回环来源约束保护的 `GET /desktop/llm-settings`，返回当前活动连接的 provider、API Key 连接的有效 baseUrl、model、temperature、独立的 chatgptAccount/chatgptModel、独立的 cliBackend/cliCommand/cliModel、跨认证方式共享的模型网络代理设置 proxy、用户覆盖及其来源、凭据配置状态和运行应用结果。provider SHALL 区分 `api-key`、`chatgpt` 与 `cli`，缺省保持 `api-key`；proxy 缺省保持 `system`；ChatGPT 登录状态 SHALL 通过专用接口返回受限账户信息，不返回 OAuth 令牌；CLI 本地安装状态 SHALL 通过专用状态接口返回受限检测结果，不返回环境变量或他方凭据。凭据 MUST 仅返回 configured、source 和是否存在用户覆盖，不返回明文、掩码后缀或密钥派生摘要。查询及打开页面 MUST NOT 写盘或发起远端模型推理请求。界面 SHALL 仅提供当前运行时支持的字段，允许选择已授权 ChatGPT 账户或受支持的内置 CLI 预设，但同时只有一个活动模型连接。查询不得导入其它应用凭据。

#### Scenario: 仅通过环境变量配置
- **WHEN** 用户没有对应 TOML 覆盖而环境变量提供模型连接、`LLM_PROXY` 或 `LLM_CLI_*`
- **THEN** 查询和界面展示实际有效值及环境来源，凭据仅显示配置状态，打开页面不固化环境值

#### Scenario: 未认证访问
- **WHEN** 请求未满足桌面认证或回环来源约束
- **THEN** 所有模型设置接口拒绝访问，不读取或修改设置，不发送探测请求，不启动任何 CLI 进程

#### Scenario: 查看已授权 ChatGPT 账户
- **WHEN** 用户打开模型设置且存在多个已授权 ChatGPT 账户
- **THEN** 界面展示可选账户及受限连接状态，保持独立 API Key 与 CLI 配置，并展示当前共享的模型网络代理设置，不返回令牌或自动发起模型请求

#### Scenario: 查看 CLI 模式配置
- **WHEN** 用户打开模型设置且当前活动连接或草稿为 `cli`
- **THEN** 查询返回独立的 `cliBackend`、`cliCommand`、`cliModel` 及来源，保留已有 API Key 与 ChatGPT 配置，不导入外部 CLI 凭据也不自动发起生成测试

### Requirement: SPEC-LLMSET-002 连接预设与参数校验
系统 SHALL 通过 `GET /desktop/llm-settings/presets` 提供 OpenAI、DeepSeek、OpenRouter、Google AI Studio（`https://generativelanguage.googleapis.com/v1beta/openai`）和自定义 OpenAI-compatible 连接预设；另提供 ChatGPT 登录认证方式及 CLI 模式内置预设（`codex`、`antigravity`、`claude`）；API Key 预设 SHALL 仅辅助填写连接地址和协议，不包含密钥，不锁定模型 ID，不自动发现、测试或保存。API Key 用户 SHALL 能手工编辑地址和模型；ChatGPT 模式 SHALL 使用受信任目标和独立模型字段，不允许把 OAuth 令牌发送到任意 Base URL；CLI 模式 SHALL 仅接受受支持的内置 `cliBackend`（`codex`、`antigravity`、`claude`）、可选的本机常规绝对路径 `cliCommand`（留空表示自动探测，禁止通用 shell、相对路径、UNC 路径或控制字符）及可选的 `cliModel`（允许留空以使用所选 CLI 的默认模型，禁止控制字符及超长值）。保存及探测输入 MUST 校验 HTTP(S) 地址、代理配置、CLI 参数和字段类型；Base URL MUST NOT 包含 URL 用户凭据、查询参数或片段。proxy MUST 为 `system`、`direct` 或合法的 `http://<host>:<port>`（端口位于 `1..65535`，允许省略或归一化去除末尾 `/`），MUST NOT 包含用户凭据、非根路径、查询参数、片段或不受支持的协议（如 `socks5://`、`https://`）。保存时 API Key 与 ChatGPT 模式下的对应模型 MUST 非空，温度 MUST 为 0..2 的有限数。ChatGPT 与 CLI 模式不支持客户端温度参数时 SHALL 明确说明该参数不适用，不能覆盖已保存 API Key 温度。maxTokens 为退役字段，接口 MUST 拒绝该字段的更新或继承重置。不支持的字段、provider 或协议 MUST 被明确拒绝，不能静默忽略后报告成功。

#### Scenario: 选择预设
- **WHEN** 用户选择 Google AI Studio 等连接预设
- **THEN** 只修改当前表单草稿的 Base URL（例如 `https://generativelanguage.googleapis.com/v1beta/openai`），仍可编辑地址与模型，运行连接不变

#### Scenario: 无效输出上限
- **WHEN** 旧客户端在保存草稿或继承重置中提交 maxTokens（包括正值、零、负数或非整数）
- **THEN** 返回不支持字段或请求无效错误，保留原配置与运行实例，页面保留草稿

#### Scenario: 切换认证方式草稿
- **WHEN** 用户将草稿在 API Key、ChatGPT 与 CLI 模式间切换
- **THEN** 显示对应模式的独立连接与模型控件，其它模式的地址、账户、CLI 选择、模型和温度不被替换，共享的代理草稿保持不变，未保存前活动连接不变

#### Scenario: 非法代理配置
- **WHEN** 用户在保存或探测中提交 `socks5://127.0.0.1:7897`、含凭据的 `http://user:pass@127.0.0.1:7897`、缺少端口的 `http://127.0.0.1` 或含路径/查询参数的代理值
- **THEN** 接口返回参数校验错误，不落盘、不发起探测，并保留原配置与页面草稿

#### Scenario: 非法 CLI 参数校验
- **WHEN** 用户提交不受支持的 `cliBackend`、包含相对路径/UNC 路径/通用 shell 的 `cliCommand` 或包含控制字符的 `cliModel`
- **THEN** 接口返回参数校验错误，不落盘、不启动 CLI 子进程，并保留原配置与页面草稿

### Requirement: SPEC-LLMSET-003 凭据操作语义
API Key 保存和探测 SHALL 使用明确的凭据操作：keep 保留现有覆盖与继承关系；replace 使用新非空密钥；clear 采用显式空覆盖并阻止环境兜底；reset 移除用户覆盖并恢复既有解析优先级。只有成功保存 SHALL 持久化这些操作，探测 SHALL 仅在内存中解析相应草稿值。未提供操作 SHALL 等价 keep；界面中空白密码输入 SHALL 使用 keep，MUST NOT 将空白输入解释为清除。清除和恢复继承 SHALL 分别提供明确操作及确认。互相矛盾的操作或携带值的 keep/clear/reset MUST 被拒绝。密码输入在保存成功或关闭后 SHALL 清空，不进入浏览器持久存储、URL、日志或错误；高级原文编辑的既有权限边界继续有效。

#### Scenario: 修改模型但未输入新密钥
- **WHEN** 用户只修改模型并保存
- **THEN** 已有密钥和来源关系保持不变，不把脱敏值写回配置

#### Scenario: 清空与恢复环境来源
- **WHEN** 存在有效环境密钥，用户先确认 clear 保存，再确认 reset 保存
- **THEN** 第一次保存后新 LLM 工作报告未配置，第二次保存后按环境兜底恢复，不以 keep 替代任一操作

ChatGPT OAuth 凭据 SHALL 由独立登录、刷新和断开操作管理，不接受 API Key replace/clear/reset 作为 OAuth 凭据修改；CLI 模式不持久化或接管目标 CLI 凭据，切换 provider 至 `cli` 或从 `cli` 切出 MUST NOT 删除或修改 API Key 或 ChatGPT OAuth 凭据。

#### Scenario: ChatGPT 模式保留 API Key
- **WHEN** 用户保存 ChatGPT 账户和模型选择
- **THEN** 未显式修改的 API Key 配置保持不变，OAuth 令牌不进入定向 TOML 更新

#### Scenario: CLI 模式保留已有凭据
- **WHEN** 用户保存 CLI 模式配置（`provider=cli`、`cliBackend`、`cliCommand`、`cliModel`）
- **THEN** 原有 API Key 密钥与 ChatGPT OAuth 凭据均保持不变，CLI 凭据不进入配置存储

### Requirement: SPEC-LLMSET-004 定向保存与运行应用
`PUT /desktop/llm-settings` SHALL 接受局部字段更新、字段恢复继承及凭据操作，只修改既有四个 LLM 连接与生成参数配置键及 `llm.provider`、`llm.chatgpt-account`、`llm.chatgpt-model`、`llm.proxy`、`llm.cli-backend`、`llm.cli-command`、`llm.cli-model`；未提交字段 MUST 保留原覆盖关系。新入口 SHALL 保留未修改配置原文、注释、空行和换行风格，不整文件重新生成。对无法安全定位的合法复杂 TOML SHALL 明确拒绝定向编辑并指引高级配置；不能破坏原文或静默丢失内容。文件不存在时只在成功保存后创建实际覆盖，MUST NOT 将全部默认值写入文件。保存 SHALL 复用统一配置校验、解析优先级及运行版本提交语义；任何失败保持原文件和当前运行实例。响应 SHALL 区分持久化成功、已应用、旧工作仍在运行、未配置及其它组件需重启，保存成功不等价连接测试成功。

#### Scenario: 保留其它配置与注释
- **WHEN** 用户只修改模型、代理或 CLI 设置，原文件含中文注释、文件监控设置和未知合法键
- **THEN** 仅目标赋值发生必要变化，其它原文保留；原有配置值及覆盖关系不变

#### Scenario: 模型与运行工作切换
- **WHEN** 一个回答仍使用旧模型、旧代理或旧连接方式时用户保存新模型、新代理或切换至 CLI 模式
- **THEN** 保存及时完成，新工作采用新版本，旧回答继续使用原版本，界面显示旧工作状态直到结束

#### Scenario: 同进程交错保存
- **WHEN** Agent 或其它配置接口先成功修改非 LLM 配置，随后模型表单保存局部更新
- **THEN** 后一次提交基于最新文件处理，只更新指定键，不覆盖先前非 LLM 更新

#### Scenario: 无法安全更新或写盘失败
- **WHEN** TOML 无法安全定向编辑，或候选资源准备、校验、写盘失败
- **THEN** 保存返回可操作错误，旧文件及运行版本保持不变，前端保留草稿

#### Scenario: 保存 ChatGPT 连接
- **WHEN** 用户保存所选 ChatGPT 账户和模型
- **THEN** 仅对应非敏感配置键写入 TOML，新工作使用该选择，原有 API Key 连接字段及当前工作保持不变，保存成功不证明账户具备推理权限

#### Scenario: 保存 CLI 连接
- **WHEN** 用户保存所选 CLI 预设、可选路径与模型（含留空使用默认模型）
- **THEN** 仅对应非敏感 CLI 配置键写入 TOML，新工作使用该 CLI 版本，原有 API Key 与 ChatGPT 配置及当前工作保持不变，保存成功不证明 CLI 已登录或具备远端推理额度

### Requirement: SPEC-LLMSET-005 草稿模型发现
API Key 的 `POST /desktop/llm-settings/discover-models`、ChatGPT 专用发现接口与 CLI 专用发现接口 `POST /desktop/llm-settings/cli/models` SHALL 按当前草稿（含草稿中的代理设置、所选账户或 CLI 预设与路径）及对应凭据操作查询目标模型目录，只返回去重后的有效模型 ID 和结果状态，不持久化目录或猜测模型容量。失败或不支持目录时 SHALL 保留手工模型输入能力（CLI 模式亦保留留空默认能力）及原草稿。发现操作 MUST NOT 保存设置或切换运行模型。界面 SHALL 只在用户主动点击时请求，连接参数、代理设置、provider、ChatGPT 账户或 CLI 预设/路径变化后旧结果 MUST 失效；过期响应不能覆盖新结果。

#### Scenario: 发现并选择模型
- **WHEN** 模型目录返回重复 ID 和无效条目
- **THEN** 界面提供去重有效候选，忽略无效条目，用户选中后只更新模型草稿

#### Scenario: 服务不支持目录
- **WHEN** 模型目录请求失败或服务不支持该接口
- **THEN** 显示原因并允许手工填写模型，不能据此断言该模型生成不可用

#### Scenario: 切换账户后目录迟到
- **WHEN** 旧 ChatGPT 账户的模型目录尚未返回而用户选择另一账户
- **THEN** 旧结果被忽略，不覆盖新账户的模型草稿，不伪造新账户授权模型清单

#### Scenario: CLI 预设不支持目录或切换预设后目录迟到
- **WHEN** 所选 CLI 预设不支持模型目录发现，或旧 CLI 预设的模型目录尚未返回而用户切换到另一 CLI 预设
- **THEN** 不支持发现时显示原因并允许手工填写或留空默认模型；迟到的旧 CLI 预设结果被忽略，不覆盖新草稿模型

#### Scenario: 使用草稿代理发现模型
- **WHEN** 用户在表单中修改代理草稿为可用的 HTTP 代理但尚未保存，并点击加载模型列表
- **THEN** 发现请求经由该草稿代理发起且不修改已保存配置，随后改变代理草稿会使既有候选列表与结果失效

### Requirement: SPEC-LLMSET-006 最小生成测试
API Key 的 `POST /desktop/llm-settings/test`、ChatGPT 专用测试接口与 CLI 专用测试接口 `POST /desktop/llm-settings/cli/test` SHALL 使用草稿中的目标模型、连接参数或 CLI 预设/路径与代理设置发送固定短提示，并返回非流式的最终测试结果；ChatGPT 与 CLI 模式 MUST NOT 发送任何输出上限参数，返回成功与否、受限错误分类和耗时。只有成功响应包含符合协议的生成结果才能报告通过，HTTP 成功、目录可访问或检测到本机 CLI 可执行文件本身不足以证明生成成功。测试前界面 SHALL 提示会产生模型服务端决定的用量和相应计费或订阅额度消耗；测试 MUST NOT 携带会话、标题事实、文件信息或业务提示词，MUST NOT 保存配置、启动业务任务或切换运行实例。旧 `/desktop/config/test-llm` SHALL 保留兼容行为并遵循当前待测配置中的 `llm.proxy`，界面明确区分目录连通检查与新生成测试。

#### Scenario: 目录可访问但模型无法生成
- **WHEN** 目录接口可访问或本机已检测到 CLI 可执行文件，而所选模型生成返回认证、权限、限流或模型错误
- **THEN** 新测试报告对应失败，不能沿用目录检查或安装检测成功状态

#### Scenario: 生成测试成功
- **WHEN** 草稿指向的模型或 CLI 经由草稿或有效代理返回符合协议的生成结果
- **THEN** 页面显示该草稿测试成功和耗时，配置文件及当前运行版本均不变

#### Scenario: 测试省略输出上限
- **WHEN** 用户测试当前草稿，旧配置仍包含 llm.max-tokens
- **THEN** 实际生成请求不含 max_tokens、max_completion_tokens 或同类限制；仍遵循既有超时、响应大小和有效结果校验

#### Scenario: 已登录但无推理权限
- **WHEN** ChatGPT 账户已登录而服务端未授予直接模型访问权限
- **THEN** 测试明确提示所需权限或套餐条件，不把本地登录状态报告为生成成功，不改用已有 API Key

#### Scenario: CLI 未登录或可执行文件缺失时测试
- **WHEN** 用户在 CLI 模式下点击最小生成测试，但目标 CLI 未安装、路径非法或尚未在本地完成登录
- **THEN** 测试返回受限错误分类并提示排查方向，不修改配置、不回退到已有 API Key 或 ChatGPT 连接

### Requirement: SPEC-LLMSET-007 远端调用与状态保护
三种连接方式的发现和测试 SHALL 限制超时、响应大小与返回条目数；HTTP 探测拒绝携带凭据跟随重定向，CLI 探测在隔离空目录运行并终止超时或被取消的子进程树；错误和返回数据 MUST NOT 暴露请求密钥、CLI 原始 `stderr` 全文、命令行参数或完整远端响应。使用 keep 引用现有密钥进行探测时，草稿基础地址与已保存有效地址不同时 SHALL 要求用户重新输入目标服务密钥；当目标基础地址使用明文 `http://` 且草稿代理不同于已保存有效代理时，系统 MUST 同样要求重新输入密钥，避免未经确认将明文凭据发往新的代理目标。界面关闭、切换编辑视图或连接参数、代理设置、provider、账户或 CLI 预设/路径变化后 SHALL 取消或忽略旧请求，并清除不再适用于当前草稿的测试状态。非密钥文本展示 SHALL 转义，避免模型 ID、检测路径或远端数据被解释为 HTML。

#### Scenario: 修改地址后测试
- **WHEN** 用户修改 Base URL 且未输入新密钥，尝试用 keep 探测
- **THEN** 不发送已有密钥，页面提示重新输入目标服务凭据

#### Scenario: 明文 HTTP 地址修改代理后测试
- **WHEN** 目标 Base URL 为 `http://` 且用户修改代理草稿但未输入新密钥，尝试用 keep 探测
- **THEN** 系统拒绝复用已有密钥并发起探测，页面提示重新输入目标服务凭据

#### Scenario: HTTPS 地址修改代理后测试
- **WHEN** 目标 Base URL 与已保存有效地址一致且为 `https://`，用户仅修改代理草稿并使用 keep 探测
- **THEN** 系统在保持端到端 TLS 校验与禁止重定向的前提下使用草稿代理完成探测，不泄露密钥

#### Scenario: 过期请求返回
- **WHEN** 探测发起后用户修改连接参数、代理设置、CLI 预设/路径或关闭窗口，旧请求随后返回
- **THEN** 旧结果不显示为当前连接结果，不覆盖草稿或重新打开窗口

#### Scenario: ChatGPT 信任目标
- **WHEN** ChatGPT 模型发现或测试返回重定向到其它目标
- **THEN** 不跟随重定向传递 OAuth 凭据，界面报告受限错误并保留草稿

### Requirement: SPEC-LLMSET-008 独立界面与草稿生命周期
模型设置 SHALL 提供卡片式单选连接方式切换（涵盖 API Key、ChatGPT 登录与 CLI 模式，支持键盘导航与无障碍状态表达）；API Key 模式 SHALL 提供一键分段连接预设、Base URL、一体式可见性切换的密码输入与凭据操作区，以及精确数字输入与滑动条双向联动的温度控件；ChatGPT 模式 SHALL 提供账户选择、连接状态指示、主次分层的账户管理操作（添加账户、重新登录、刷新状态、断开账户）以及授权等待与取消入口；CLI 模式 SHALL 提供内置 CLI 预设选择（Codex CLI、Antigravity CLI、Claude Code CLI）、本机安装检测状态与重新检测入口、可选可执行文件路径覆盖输入以及明确说明复用本机 CLI 登录态与空目录沙箱隔离的提示；三种模式均 SHALL 共享网络代理设置（可在跟随系统代理/环境变量、直连、手动 HTTP 代理间切换，并在手动模式下填写 `http://host:port`、查看来源及就地恢复继承/撤销，并在 CLI 模式下说明通过子进程代理环境变量透传的行为边界），并提供模型选择与手工输入（CLI 模式允许留空使用默认模型）、发现、测试、保存和放弃操作，在各可继承字段标题行就地展示配置来源、恢复继承及撤销待恢复继承操作。所有界面文本 SHALL 使用正式中英文语言资源，支持完整键盘操作与可见焦点，且状态与错误不得仅依赖颜色表达。加载失败时 SHALL 禁止保存而不使用默认值伪装已读取设置；失败请求 SHALL 保留草稿并允许重试。保存期间 SHALL 禁止修改和重复提交。切换到高级配置或关闭有脏草稿时 SHALL 提供确认；用户取消确认时保留当前视图和全部草稿，确认放弃后重新加载目标视图的已保存配置。运行状态刷新 MUST NOT 覆盖草稿。

#### Scenario: 表单与高级编辑器切换
- **WHEN** 表单有未保存更改（包括代理或 CLI 设置修改），用户切换高级配置并取消放弃确认
- **THEN** 继续显示原表单和草稿，不读取原文来替换它

#### Scenario: 首次配置
- **WHEN** 应用没有模型凭据，用户填写合法设置（含可选代理或 CLI 设置）并成功保存
- **THEN** 无需重启即可让新 LLM 工作按已保存配置尝试调用，页面区分本地应用状态、CLI 安装状态和远端测试状态

#### Scenario: 手动代理模式输入与保存
- **WHEN** 用户在模型设置中将代理模式切换为手动 HTTP 代理，输入 `http://127.0.0.1:7897` 并保存
- **THEN** 界面标记脏草稿并在保存后定向写入 `llm.proxy`，恢复继承时移除用户覆盖并回退到环境变量或 `system` 默认值

#### Scenario: 登录完成时已有模型草稿
- **WHEN** 用户编辑未保存模型草稿时 ChatGPT 登录状态发生变化
- **THEN** 仅更新账户状态与可用操作；新发起的登录成功后可将该账户选入当前草稿，但不得覆盖模型、代理、CLI 及其它字段，不自动保存模型配置

#### Scenario: 系统浏览器不可用
- **WHEN** 用户点击登录但当前环境不能安全打开授权地址
- **THEN** 界面明确报告浏览器打开限制并保留重试或取消入口，不报告登录成功，不开放任意 URL 的原生浏览器调用

#### Scenario: 分段预设与温度滑动条草稿联动
- **WHEN** 用户在 API Key 模式下点击某个内置连接预设（含 Google AI Studio），随后拖动温度滑动条或在数字输入框中键入数值
- **THEN** 连接预设仅更新 Base URL 草稿并高亮当前匹配项，不自动触发发现、测试或保存；温度数字框与滑动条保持草稿同步，保存失败或输入越界值时仍保留数字框草稿供修正

#### Scenario: 就地恢复继承与撤销
- **WHEN** 用户在某字段标题行（含网络代理与 CLI 字段）触发恢复继承，随后在保存前点击该字段的撤销操作
- **THEN** 恢复继承期间该字段呈待恢复继承视觉状态并禁用编辑，使旧探测结果失效；撤销后恢复该字段编辑并保留其余未保存草稿

#### Scenario: 切换至 CLI 模式并调整预设与路径
- **WHEN** 用户选中 CLI 模式卡片，切换 CLI 预设或在可执行文件路径覆盖框中输入合法路径后点击重新检测
- **THEN** 界面仅更新草稿与本地检测状态，旧探测与发现结果失效，未保存前活动连接不变，已保存的 API Key 与 ChatGPT 草稿不受影响

### Requirement: SPEC-LLMSET-009 紧凑卡片流布局与状态呈现
模型设置 SHALL 采用分组卡片流布局组织内容，依次呈现页头与生效状态摘要、连接方式切换卡片、连接设置（或 ChatGPT 账户、或 CLI 工具设置）卡片、共享网络代理卡片、模型与生成卡片，以及连通性测试与配置生效状态区域。在标准桌面弹窗宽度下，三项连接方式卡片 SHALL 等宽横向排布，连接设置的双字段、模型与生成的模型 ID 与温度（或 ChatGPT/CLI 参数说明），以及底部的生成测试与配置生效状态 SHALL 采用紧凑网格排布，使核心配置、测试与生效状态清晰浏览；在窄窗口下 SHALL 自动折叠为单列并保持全部控件可操作且无横向溢出。页头与底部展示的本地配置生效状态 SHALL 与 CLI 本机安装检测状态及远端生成测试结果明确区分，不得将本地已生效或已检测到 CLI 表述为远端连通或具备推理权限。

#### Scenario: 桌面宽屏首屏呈现
- **WHEN** 用户在标准桌面配置弹窗中打开 API Key 模式的模型设置
- **THEN** 页面以分组卡片与紧凑网格呈现三项连接方式、连接预设、Base URL、API Key、模型 ID、温度、生成测试入口及配置生效状态，各字段来源与恢复继承与标签同行对齐

#### Scenario: ChatGPT 模式分层呈现
- **WHEN** 用户将连接方式切换为 ChatGPT 登录
- **THEN** 连接卡片替换为 ChatGPT 账户卡片，醒目展示预览与订阅边界说明、连接状态徽章、分层账户操作按钮及授权等待提示区，API Key 与 CLI 专属控件隐藏且原草稿不被覆盖

#### Scenario: CLI 模式卡片呈现
- **WHEN** 用户将连接方式切换为 CLI 模式
- **THEN** 连接卡片替换为 CLI 工具设置卡片，清晰展示隔离边界提示、内置 CLI 预设切换、本机安装检测徽章与重新检测按钮、可选可执行文件路径输入，以及模型与生成区的留空默认提示与温度不适用说明，API Key 与 ChatGPT 专属控件隐藏且原草稿不被覆盖

#### Scenario: 窄窗口自适应
- **WHEN** 配置弹窗缩小至窄窗口断点以下
- **THEN** 三项模式卡片、双列字段网格及底部测试与生效状态区折叠为单列，预设选项、候选模型与操作按钮自然换行，不产生遮挡或不可操作的横向溢出

#### Scenario: 区分本地生效与远端测试状态
- **WHEN** 用户查看页头生效状态摘要或保存设置完成但尚未执行生成测试
- **THEN** 界面仅依据运行时应用状态展示本地生效、过渡中、不可用或需重启后端，同时保持远端生成测试区域独立，不伪造测试通过结果

#### Scenario: 区分本地生效、CLI 检测与远端测试状态
- **WHEN** 用户保存 CLI 模式设置完成但尚未执行生成测试
- **THEN** 界面分别展示本地运行时生效状态、本机 CLI 安装检测状态与远端生成测试区域，不将已检测到可执行文件或本地已生效伪称为远端生成测试通过
