# CLI LLM 提供方规格

## Purpose

定义本地 AI CLI 模型提供方（`codex`、`antigravity`、`claude`）在 SelfAnalyst 中的运行时行为契约，涵盖安全可执行文件解析、空目录沙箱与内置工具隔离、无头流式推理、结构化工具调用协议、超时与进程树清理、用量计量、多模态边界及本地诊断接口，确保在复用用户既有本机 CLI 登录态与额度的同时守住本地隐私与安全边界。

## Requirements

### Requirement: SPEC-CLILLM-001 强类型 CLI 预设与安全可执行文件解析
系统 SHALL 仅支持内置的强类型 CLI 预设：`codex`（OpenAI Codex CLI）、`antigravity`（Google Antigravity CLI `agy`）和 `claude`（Claude Code CLI），MUST NOT 在本期开放任意自定义命令行模板或任意 shell 表达式执行。用户未配置覆盖路径时，系统 SHALL 按所选预设自动探测本机可用可执行目标；用户显式提供 `llm.cli-command` 时，系统 MUST 校验该路径为本机常规绝对路径且不含空字符、换行、控制字符或 Windows 网络 UNC 前缀。系统启动任何 CLI 子进程时 MUST 通过参数数组直接启动目标进程，MUST NOT 经由 `cmd`、`powershell`、`pwsh`、`sh`、`bash` 等通用 shell 拼接命令字符串。在 Windows 平台上，若自动探测或受控覆盖命中已知 npm 包包装脚本（如 `.cmd`），系统 MAY 在严格校验目标位于同安装目录后只读解析其指向的同包原生二进制或本地 Node 运行时加入口脚本并以参数数组直接启动，但 MUST 拒绝通用 shell 可执行文件、未受控脚本及越界路径。系统 MUST NOT 读取、复制或解析其他 CLI 应用的本地登录令牌、Cookie 或凭据文件。

#### Scenario: 自动探测本机已安装 CLI
- **WHEN** 用户选择 `codex`、`antigravity` 或 `claude` 且未填写自定义路径，而本机存在对应的受支持安装
- **THEN** 系统解析出规范化的本地可执行目标并直接以参数数组启动，不调用通用 shell

#### Scenario: 拒绝通用 shell 或非法覆盖路径
- **WHEN** 用户将 `llm.cli-command` 指向 `C:\Windows\System32\cmd.exe`、`powershell.exe`、相对路径、UNC 路径或包含换行符的路径
- **THEN** 系统拒绝校验与执行并返回受限错误码，不启动任何外部进程

#### Scenario: Windows npm 安装包装脚本安全解析
- **WHEN** Windows 本机通过 npm 全局安装了 `codex` 或 `claude` 且存在同包入口脚本或原生二进制
- **THEN** 系统只读解析并校验同目录内受控入口目标，通过原生二进制或本地 `node.exe` 参数数组直接拉起进程，不经由 `cmd.exe /c` 执行

### Requirement: SPEC-CLILLM-002 空目录沙箱、内置工具禁用与环境变量边界
每次 CLI 推理、模型发现或最小测试调用 MUST 在独立创建且不含用户项目文件、Git 仓库或外部规则文件的临时空工作目录中启动，并在调用结束、失败、取消或进程终止后清理该临时目录。启动各内置 CLI 时，系统 MUST 传递对应驱动的隔离与非交互参数以禁用持久化会话落盘、禁用项目/用户扩展规则自动加载、并尽可能禁用 CLI 自身的文件读写、命令执行、子代理与联网工具，确保模型不得绕过 SelfAnalyst 隐私与审批边界直接访问本机磁盘或外部系统。CLI 子进程环境变量 MUST 剔除 SelfAnalyst 自身敏感变量（包括 `LLM_API_KEY`、`EMBEDDING_API_KEY` 及桌面会话认证令牌），仅按需保留对应 CLI 正常运行与读取其自身登录态所需的最小环境集合，并按有效 `llm.proxy` 策略注入或清除标准 HTTP/HTTPS 代理环境变量（`direct` 模式显式清除代理变量，手动 HTTP 代理显式设置 `HTTP_PROXY`/`HTTPS_PROXY` 及回环 `NO_PROXY`，`system` 模式保留系统环境代理变量）。

#### Scenario: 在空隔离目录运行且不泄露 SelfAnalyst 密钥
- **WHEN** 进程环境同时存在 `LLM_API_KEY` 与工作区源码目录，系统以 CLI 模式发起一次模型调用
- **THEN** CLI 子进程在新建临时空目录中以非交互隔离参数启动，子进程环境中不包含 `LLM_API_KEY`，调用结束后临时空目录被回收

#### Scenario: 按有效代理策略传递子进程代理环境
- **WHEN** 有效 `llm.proxy` 分别为 `direct` 和 `http://127.0.0.1:7897` 时发起 CLI 调用
- **THEN** `direct` 模式下子进程清除 `HTTP_PROXY`/`HTTPS_PROXY`/`ALL_PROXY`；手动代理模式下子进程获得对应代理环境变量与回环 `NO_PROXY`

### Requirement: SPEC-CLILLM-003 无头流式推理、结构化工具调用与单次尝试边界
CLI 模型提供方 SHALL 同时服务 SelfAnalyst 的流式对话、定时任务以及非流式 `plain`/摘要/上下文压缩请求。模型输入（系统指令、对话历史、工具声明与用户内容）MUST 通过 UTF-8 标准输入管道（`stdin`）传递并关闭写端触发输入结束，MUST NOT 将完整 Prompt 或业务历史拼接进命令行参数，以避免操作系统命令行长度截断与进程参数泄露。CLI 提供方 MUST 解析各内置 CLI 的结构化流式事件（NDJSON/JSONL），实时向下游输出文本增量，并在收到有效终止完成事件且进程正常退出后才报告完成；进程非零退出、未产出有效终止结果、输出超限或流提前截断时 MUST 报告失败，MUST NOT 将部分输出误报为完整成功。当调用包含 SelfAnalyst 工具定义时，CLI 提供方 SHALL 通过统一结构化工具调用协议将工具定义与历史工具结果传达给模型，并将模型请求的工具调用准确还原为标准工具调用块交由 SelfAnalyst 既有串行工具执行与权限审批链路处理；纯文本 `plain`/摘要/压缩调用 MUST 不携带工具定义。每次模型调用 MUST 为单次尝试，MUST NOT 在单次预算准入内隐式重试或自动回退到其他 CLI 或其他 provider。

#### Scenario: 大体量 Prompt 通过 stdin 传输并流式输出
- **WHEN** Wiki 摘要或长对话上下文超过 64 KB 且使用 CLI 模式发起调用
- **THEN** 完整提示词通过 UTF-8 `stdin` 传给 CLI 子进程而不受命令行长度限制，下游实时接收文本增量并在有效终止事件后完成

#### Scenario: 对话轮次触发 SelfAnalyst 本地工具调用
- **WHEN** 用户在 CLI 模式下提问触发本地事件查询或 Wiki 查询工具
- **THEN** CLI 提供方将模型输出的结构化工具调用还原为工具调用块交由 SelfAnalyst 串行工具链与权限守卫执行，再将工具结果送回下一轮推理并生成最终回答

#### Scenario: 子进程提前崩溃或非零退出
- **WHEN** CLI 子进程已输出部分文本增量后异常退出或未发出有效完成事件
- **THEN** 本次调用报告失败且不重试，不把半截文本报告为完整成功，也不自动回退到已保存的 API Key 或 ChatGPT 连接

### Requirement: SPEC-CLILLM-004 超时、取消、进程树回收与错误脱敏
CLI 模式下的单次交互对话与定时任务模型推理 SHALL 使用 120 秒总截止超时；`plain`/摘要/压缩调用 SHALL 遵循调用方给定的超时且内部上限保持 5 分钟。系统 SHALL 对单帧与总响应体施加有界字节限制（单行帧上限 2 MiB，单次调用输出上限 32 MiB），并仅保留有界 `stderr` 缓冲用于受限错误分类。当发生用户取消、超时、响应超限、流订阅销毁、模型版本退休或应用关闭时，系统 MUST 及时终止 CLI 根进程及其全部可观察后代进程树，释放标准输入输出句柄与临时目录，避免遗留孤儿后台进程。返回给界面、日志或调用方的错误信息 MUST 仅包含受限错误分类（如未安装、非法命令、需要登录、模型不可用、限流/额度不足、超时、协议错误、执行失败），MUST NOT 暴露 CLI 原始 `stderr` 全文、完整命令行参数、本地环境变量或用户业务正文。

#### Scenario: 取消进行中的 CLI 聊天
- **WHEN** CLI 子进程及其派生进程正在推理时用户取消当前聊天轮次
- **THEN** 系统立即终止该 CLI 根进程及全部后代进程，释放临时工作目录并按既有取消回滚规则收敛会话状态

#### Scenario: CLI 未登录或额度耗尽
- **WHEN** 本机 CLI 尚未完成登录认证或远端返回限流/额度不足错误
- **THEN** 系统将错误映射为受限分类（`cli_auth_required` 或 `cli_rate_limit`），不在前端或普通日志中回显原始 `stderr` 文本或敏感信息

### Requirement: SPEC-CLILLM-005 用量计量、检查点指纹与多模态图片边界
当 CLI 的结构化完成事件包含有效输入与输出 token 用量时，CLI 模型提供方 SHALL 将真实用量传递给既有 `UsageMeter` 与 Wiki 周期账本；当 CLI 未返回用量或调用异常终止时，系统 SHALL 交由既有确定性估算与失败预留路径处理，且单次调用 MUST 至多记账一次。Wiki 检查点模型指纹 MUST 基于 `cli` 提供方、CLI 预设标识、规范化模型名（含默认模型标记）、固定 plain 协议版本、语言与系统提示词计算稳定哈希，MUST NOT 包含本机可执行文件路径、操作系统用户名、凭据或进程内 revision。对于携带受管图片的对话轮次，若当前 CLI 预设支持无头本地图片输入，系统 MAY 在本次调用的隔离临时目录写入受控图片副本并通过对应参数传递，并在调用结束后立即删除；若当前 CLI 预设不支持无头图片输入，系统 MUST 明确返回既有的模型不支持图片错误（`CHAT_IMAGE_UNSUPPORTED`），MUST NOT 静默丢弃图片按纯文本发送。

#### Scenario: CLI 返回真实 usage 与缺失 usage 回退
- **WHEN** 某次 CLI 调用完成事件携带 `input_tokens` 与 `output_tokens`，而另一次调用未携带用量字段
- **THEN** 前者记录真实服务端用量，后者走既有确定性估算且各自至多记录一次

#### Scenario: 不支持无头图片的 CLI 预设收到图片轮次
- **WHEN** 用户在不支持无头图片输入的 CLI 预设下发送含图片的聊天轮次
- **THEN** 系统明确报告当前模型不支持图片并保留原轮次重试能力，不静默丢弃图片继续生成

### Requirement: SPEC-CLILLM-006 本地 CLI 安装检测、模型发现与最小生成测试
系统 SHALL 在受既有桌面认证与回环来源约束保护的路径下提供 CLI 专用诊断接口：
- `POST /desktop/llm-settings/cli/status`（或等价只读状态查询）：根据草稿或有效配置检查各内置 CLI 预设的安装可用性、解析状态与版本号，只执行本地轻量检查，MUST NOT 发起任何大模型生成请求、修改配置或写入磁盘；
- `POST /desktop/llm-settings/cli/models`：按当前草稿（`cliBackend`、`cliCommand`、`proxy`）在用户主动触发时查询该 CLI 实际支持的模型列表并返回去重后的有效模型 ID；若对应 CLI 预设不提供模型目录命令，MUST 返回不支持发现状态（`unsupported_discovery`）并保留手工输入与留空默认能力，MUST NOT 将静态猜想列表伪称为服务端授权清单；
- `POST /desktop/llm-settings/cli/test`：按当前草稿（`cliBackend`、`cliCommand`、`cliModel`、`proxy`）在空沙箱隔离目录发送固定短提示执行真实生成校验，返回成功与否、受限错误分类与耗时；测试 MUST NOT 携带任何会话、标题事实、文件元数据或业务提示词，MUST NOT 保存设置或切换运行连接。

#### Scenario: 仅检测本机 CLI 安装状态
- **WHEN** 用户打开模型设置切换到 CLI 模式或点击重新检测
- **THEN** 接口仅报告各内置 CLI 是否检测到与版本状态，不发起远端推理请求，不消耗模型额度，也不将“已安装”表述为“测试通过”

#### Scenario: 所选 CLI 不支持模型发现
- **WHEN** 用户在不支持模型列举命令的 CLI 预设下点击加载模型列表
- **THEN** 接口返回不支持发现提示并保留手工输入与留空使用默认模型的能力，不虚构模型列表

#### Scenario: 最小生成测试通过
- **WHEN** 用户填写或留空模型并点击运行最小生成测试，所选本机 CLI 已登录且返回符合协议的短响应
- **THEN** 接口返回测试成功与耗时，配置文件与当前活动模型版本保持不变
