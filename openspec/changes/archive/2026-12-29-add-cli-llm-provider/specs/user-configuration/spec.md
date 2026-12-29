## MODIFIED Requirements

### Requirement: SPEC-TOML-API-002 结构化端点与 ConfigTools
结构化配置端点和 ConfigTools SHALL 继续使用点分键、后端白名单、统一生效策略、应用结果及同一 config.toml。
LLM 与 Embedding 连接测试端点 SHALL 保持可用并遵循待测配置中的 `llm.proxy`。结构化写入 MAY 重排并重生成 TOML，但 MUST 产生与
输入 flat map 等价的可解析结果。
结构化配置 SHALL 使用 `events` 事件服务分组及 `collection.title.enabled/pollMs` 标题采集字段；LLM 结构化配置包含 `provider`、`chatgpt-account`、`chatgpt-model`、`cli-backend`、`cli-command`、`cli-model` 与 `proxy` 非敏感字段，其余配置分组、字段与端点路径保持原有契约。旧 `aw` 分组中的本次移除配置以及 `collection.content`、`collection.content.pollMs` MUST 按 SPEC-TOML-RENAME-002 拒绝，不能静默跳过后报告成功。Agent 配置工具 SHALL 使用新点分键，并保持原有可写项范围，MUST NOT 将 `llm.proxy`、`llm.provider`、`llm.cli-backend`、`llm.cli-command` 或 `llm.cli-model` 加入 Agent 可写白名单。

#### Scenario: Agent 修改配置
- **WHEN** ConfigTools 设置允许键
- **THEN** 值经统一校验写入 config.toml，并返回新工作生效、需重启或不可用等准确结果

#### Scenario: Agent 尝试修改代理配置
- **WHEN** Agent 配置工具尝试设置 `llm.proxy`
- **THEN** 工具拒绝该键，不写入配置、不报告成功

#### Scenario: Agent 尝试修改 CLI 执行配置
- **WHEN** Agent 配置工具尝试设置 `llm.provider`、`llm.cli-backend`、`llm.cli-command` 或 `llm.cli-model`
- **THEN** 工具拒绝该键，不写入配置、不报告成功

#### Scenario: Agent 在当前轮修改模型
- **WHEN** Agent 配置工具在正在执行的聊天轮次中保存新模型
- **THEN** 保存及时返回，当前轮继续完成，下一轮采用新模型，不等待当前轮结束而产生自锁

#### Scenario: 三种保存入口拒绝非法模型参数
- **WHEN** raw、结构化或 Agent 工具提交类型错误、非有限或超出 0..2 的温度、非法 `llm.proxy`、不受支持的 `llm.provider`/`llm.cli-backend`、非法 `llm.cli-command` 或不可用作 HTTP(S) 基础地址的值
- **THEN** 系统按相同规则拒绝，保留原文件和当前运行配置；API Key 模式的缺失或空密钥按未配置状态处理，ChatGPT 模式按所选账户、模型和授权状态判断可用性，CLI 模式按可执行目标解析结果判断可用性

#### Scenario: 结构化新采集配置
- **WHEN** 当前事件服务以默认标题配置运行，客户端提交 `{"collection":{"title":{"enabled":false,"pollMs":800}}}`
- **THEN** 保存 `events.collection.title.enabled=false` 和 `events.collection.title.pollMs=800`，输出 TOML 可解析，响应准确报告事件服务组件需重启

#### Scenario: Agent 使用已移除键
- **WHEN** Agent 配置工具尝试设置 `aw.collection.content`
- **THEN** 工具返回该名称已移除及应使用 `events.collection.title.enabled` 的错误，不写入配置、不报告成功

### Requirement: SPEC-CFG-LIVE-001 LLM 应用范围与组件差异
应用内保存 SHALL 支持 `llm.api-key`、`llm.base-url`、`llm.model`、`llm.temperature`、`llm.provider`、`llm.chatgpt-account`、`llm.chatgpt-model`、`llm.cli-backend`、`llm.cli-command`、`llm.cli-model`、`llm.proxy`
对新工作生效。温度变更 SHALL 影响支持该参数的 API Key 聊天模型，plain/summary 与压缩 SHALL 保持既有低温策略；ChatGPT 与 CLI 模式仅发送其支持的参数，不修改另一认证方式的温度。`llm.proxy` 变更 SHALL 在保存后无需重启即对新的 API Key 模型工作、ChatGPT 授权/推理请求、CLI 子进程代理环境、LLM 状态检查及已启用 Embedding 客户端的新请求生效，MUST NOT 列为需重启，也不得自动启用原本禁用的 Embedding 功能。
系统 SHALL 按解析后的组件配置比较差异；只有注释或来源变化而有效模型参数相同时 MUST NOT 重建模型。
非热更新组件的重启提示 SHALL 对比其实际运行配置与最新已保存配置，恢复原值后 SHALL 清除该待重启提示。
配置生效策略 SHALL 由后端集中声明，桌面接口和 Agent 工具 MUST 使用同一声明。

#### Scenario: 同时保存模型与端口
- **WHEN** 一次保存同时修改 LLM 模型或 CLI 设置与服务端口
- **THEN** 新 LLM 工作采用新配置，端口保持当前监听值并列为需重启，不因重建模型提前应用端口或其它启动期配置

#### Scenario: 修改代理设置热生效
- **WHEN** 用户在模型设置或高级配置中修改 `llm.proxy` 并保存
- **THEN** 保存结果不报告 `llm.proxy` 需重启，新的模型对话、摘要、ChatGPT 授权与推理、CLI 子进程调用以及已启用 Embedding 请求均采用新代理配置，且不会自动启用已禁用的 Embedding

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
- **WHEN** 旧配置缺少 provider，或用户显式切换至 ChatGPT 或 CLI 模式
- **THEN** 旧配置继续使用 API Key；显式切换后新工作使用独立 ChatGPT 或 CLI 配置，原有 API Key 连接字段保留

## ADDED Requirements

### Requirement: SPEC-CFG-CLI-001 CLI 模式配置键与凭据/Embedding 隔离
系统 SHALL 支持以下非敏感 CLI 模式点分配置键并纳入双语配置模板、受支持键白名单及 LLM 热更新组：
- `llm.cli-backend`（STRING，默认 `codex`，环境变量兜底 `LLM_CLI_BACKEND`）：允许值固定为 `codex`、`antigravity`、`claude`；
- `llm.cli-command`（STRING，默认空字符串，环境变量兜底 `LLM_CLI_COMMAND`）：留空时自动探测；非空时 MUST 为合法的本机常规绝对路径且排除通用 shell 与 UNC 路径；
- `llm.cli-model`（STRING，默认空字符串，环境变量兜底 `LLM_CLI_MODEL`）：留空时采用目标 CLI 默认模型；非空时 MUST 排除控制字符且长度受限。

`llm.provider` 允许值 SHALL 扩展为 `api-key`、`chatgpt` 与 `cli`，缺省保持 `api-key`。系统 MUST NOT 将任何 CLI 登录令牌、外部 CLI 凭据文件内容或额外认证秘密写入 `config.toml`、普通配置导出或日志。Embedding SHALL 继续使用独立的有效 API Key 配置，MUST NOT 通过 CLI 子进程执行向量化，切换 `llm.provider` 为 `cli` MUST NOT 自动启用或关闭 Embedding。

#### Scenario: CLI 配置环境变量兜底与 TOML 覆盖
- **WHEN** 用户未在 `config.toml` 中设置 CLI 键而环境设置 `LLM_PROVIDER=cli`、`LLM_CLI_BACKEND=antigravity`、`LLM_CLI_MODEL=gemini-4-neon`
- **THEN** 有效配置解析为对应环境变量值并标注环境来源；后续在 `config.toml` 显式写入新值时以 TOML 为准

#### Scenario: 使用 CLI 模式并保持 Embedding 独立
- **WHEN** 当前对话连接切换为 `llm.provider = "cli"` 且用户原先启用了或禁用了 Embedding
- **THEN** Embedding 保持原启用状态并继续按自身 `embedding.*` API Key 配置运行，绝不改走 CLI 进程
