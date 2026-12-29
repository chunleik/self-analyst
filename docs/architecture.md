# SelfAnalyst 架构

## 1. 总览

SelfAnalyst 使用 Java 21 Maven 多模块后端、Tauri 桌面壳和 Rust accessibility sidecar。系统以
“事实采集—本地存储—派生分析—Agent 查询”为主链路；内容事实限定为标题，不保存屏幕正文。

```text
Win32 前台窗口 ───────────────┐
Rust UIAutomation（临时树） ──┼─> TitleCapture ─> 内容事件 v2 ─┐
窗口/AFK watcher ────────────────────────────────> window/AFK ─┼─> 事件服务 ─> Wiki 聚合

用户配置的监控目录 ─> 文件系统元数据采集 ─> file-watch.db ─> FileTools / 桌面 API
                                   └─> metadata-only heartbeat ─> 事件服务通用历史

通过策略的 heartbeat/events/import ─> 事务性合并存储 ─> events.db（权威活动区间）
                                      └─> 24 小时重试回执（到期回收）
```

## 国际化资源与语言生效

`self-analyst-app/src/main/resources/i18n/languages.json` 注册正式语言及日期 Locale。后端启动时解析有效语言并固定在 Config 中，经桌面状态通道返回语言元数据；普通模型配置热更新不应用待重启语言。原生壳嵌入同一注册表和原生消息资源，使用本次受管端口及 token 读取后端语言后建立正常桌面入口。

页面消息位于 `desktop-ui/locales/<语言>.json`，后端固定消息位于 `i18n/messages/<语言>.json`，原生消息位于 `i18n/native/<语言>.json`；Agent Markdown 提示词继续位于 `prompts/agent/`。查找依次使用当前语言、英文、key，参数只替换一次。桌面错误可携带 `errorCode` 和 `errorParams`，保留既有错误字段及 HTTP 状态；未知错误保留可公开诊断信息，由本地化通用文案包裹。

扩展语言时增加注册项及上述各域资源，提供对应 Markdown 提示词，并运行 Java、Node 和 Rust 测试。各语言的目录 key、参数集合和提示词占位符需通过完整性校验；测试用第三语言仅放在测试资源中，不加入正式清单。无需修改业务渲染点或引入前端打包器。日期 Locale 仅影响展示，不改变时区、存储时间戳或聚合时间窗。

## 2. 模块边界

| 模块 | 边界 |
|------|------|
| `self-analyst-events` | 嵌入式事件服务、SQLite 事件存储、内容事件策略和迁移 |
| `self-analyst-content` | 前台窗口查询、UIA 临时读取、标题候选提取和 heartbeat |
| `self-analyst-file` | 文件监控及文件名、路径、大小、创建/修改时间等元数据；除解析 `.gitignore` 过滤规则外禁止读取正文 |
| `self-analyst-wiki` | 按半天、日、周和月聚合标题事实（`HALF_DAY` 为直读合并事件的叶子层），维护摘要、生成账本与派生索引；已退役 `HOUR` / `BIWEEK` |
| `self-analyst-ontology` | 本地知识实体、关系、纠错、暂留、离线高置信度确认与 `DAY` 级来源投影 |
| `self-analyst-app` | 生命周期、配置、Agent、桌面 REST/SSE 与静态 UI |
| `self-analyst-mail` | 固定邮箱预设、有界 IMAP 读取、草稿和受批准的 SMTP |
| `self-analyst-axsidecar` | OS 无障碍树查询协议；失败返回空，不负责持久化 |
| `self-analyst-desktop` | Tauri 窗口、Java 后端启动与关闭、端口握手 |

## 3. 标题采集链路

`WindowsCapture` 读取前台应用、系统窗口标题和句柄。`TitleCapture` 在窗口变化或稳定刷新时查询
UIA，将整棵树作为单次调用内的临时输入，依次尝试应用专用标题和 `Document.Name`。它返回不含
树或正文的 `TitleCaptureResult`，由 `ContentWatcher` 构造固定字段 heartbeat。

边车不可用、超时或解析失败时，系统保留窗口标题采集，不启动任何截图回退。敏感应用由
`ContextCapturePolicy` 在查询前排除。

## 4. 持久化边界

嵌入式模式以 `events.db` 为权威活动存储。连续相同 heartbeat 在 pulsetime 内更新同一活动区间，
结束时间取较大值；状态变化、采集中断或新会话新建区间。events 与导入保留独立事件语义。
事件、bucket 更新时间和 24 小时幂等回执同事务提交，失败全部回滚。回执不保存事件正文并定期回收。

旧 raw/投影双层数据经独占锁、旁路复制、待处理提交核对和完整性校验后切换，旧库作为显式清理的备份。
新格式不再提供逐心跳查询或从 raw 重建的保证。Wiki 与语义索引仍为派生数据，事件库需要独立备份。

内容事件 v2 允许 `app`、`title`、可选 `context_title/context_kind`、`title_source`、可选
`title_confidence`、`uia_chars` 和时间元数据。共享写入策略覆盖 HTTP heartbeat/events、导入和
内部存储调用。历史 v1 内容会在 watcher 启动前净化。

Wiki 只能消费标题事实；文件采集器不得读取普通文件正文、计算内容哈希或调用内容摘要/embedding；
只允许通过不跟随链接且有大小/身份校验的入口，在内存中读取监控树内 `.gitignore` 以决定路径是否排除；
规则及其编译后的 matcher 只可保留在进程内缓存，不得进入持久化、日志、错误记录或外发数据。
任何日志、异常、失败记录或备份都不得绕开相应规格保存原始输入。

### Wiki 标题事实采样

小时、半天与日摘要直接读取各自区间的完整活动事实，先由共享统计计算全量时长，再生成有界的结构化标题样本。
样本包含应用、标题、类型、来源事件 ID 和时间区间；重复标题归组，但 A → B → A 保留 A 的分离区间。
窗口样本采用扣除 AFK 后的有效区间，上下文按同应用、同系统标题的时间交集关联；无法关联的区间标为
`activityMatched=false`，仅说明观察到该标题。上下文与窗口是同一活动的不同视角，不相加计时。
内容源回退到系统标题时，先扣除被同应用、同完整标题有效窗口覆盖的重复区间，未覆盖部分仍作为观察保留；
额外的聊天、文章、文档或页面标题保持独立事实。部分匹配不会抹掉其余观察区间。

常规单次采样的标题事实预算由 `wiki.prompt.maxContentChars` 控制，默认 24000 字符，显式合法配置继续生效；
Wiki 长输入另用该值控制分块标题投影。单次采样预算计入紧凑 JSON Lines 的结构开销；窗口和新增语义上下文各预留一半，缺失一类时另一类可用全额，
未用余量回收；回退系统标题的未匹配观察只参加余量竞争。采样在统计周期的四个时间层之间轮流选取，
活动标题按有效交集参与对应时间层，纯观察仅用起点定位；层内以有效时长和渐进的应用/相似标题惩罚选择，避免短时工具
无条件挤掉主要应用的其他主题。词片只用于排序，不将不同标题合并为推断出的任务；观察时长不作为活跃权重。
每个标题最多展示四个代表区间，每区间最多四个来源 ID，并报告省略数量；标题按最多 160 Unicode code point
安全截短，完整标题身份仍用于去重。本地事实保留原始精度时间和有界来源引用；单次采样的模型输入使用短事实 ID、
短键和相对于周期起点的秒偏移区间（毫秒显示精度），避免反复展开来源 ID 及长时间戳。
固定提示词和全量统计指标位于这段标题事实预算之外；扩大预算可能增加输入 token 和费用。

常规单次采样携带候选数、选中数及省略区间数量，不应把样本当作完整活动列表，也不能仅凭标题声称任务已完成。
采样元数据保存于摘要指标的 `titleSampling` 中，被任务引用的有界证据目录保存在派生指标的 `evidenceFacts` 中。
短摘要使用一次模型调用，长输入按有界树形生成；不依赖 Python/LlamaIndex，也不自动重算历史。

新生成 Wiki 的自然语言字段（summary、primaryTask、任务标题/描述/证据）只叙述活动、项目和技术主题。
AFK 覆盖与活动时长留在内部判断数据及结构化 metrics/sourceCoverage，不在任务文案中复述。
覆盖不足时任务片段置信度最多为 medium，模型使用“涉及/查看/相关开发”等谨慎描述，不推断任务完成。
提示词不再要求模型生成 metrics，本地指标仍按原口径填充；常见统计播报泄漏会返回固定校验错误并进入
现有退避重试，单次生成不额外请求模型修补，也不通过删除句子拼接摘要。技术主题中的 AFK 采集器名称、
连接超时参数等保持可描述。旧摘要、看板独立统计详情及其估计说明继续保留。

### Wiki 主题组织、周期预算和恢复

长输入从完整白名单事实开始规划，不先按一次请求的采样上限丢掉后续事实。`WikiTopicPlanner` 结合全局
词面候选、来源和时间层分配有界分块及归并调用；词面归组只是组织线索，不自动证明同一真实任务。
`WikiTopicProtocol` 区分 DIRECT、LEAF、MERGE、FINAL 阶段：叶卡保存全部 `memberInputIds` 和少量
`representativeFactIds`；上层通过 `sourceTopicIds` 合并卡片，本地沿成员链保留原事实与应用。根汇总优先
压缩卡片投影，不因减少一条展示引用而连带删除整项主题；预算不可行时明确记录省略和未归类项。
应用列表及展示 evidence 均从已验证引用本地派生，模型兼容字段不能覆盖事实来源。未知 ID、结构和长度
错误仍被拒绝，标题中的动作字样不直接等同于用户执行了动作，跨层合并不能提升原证据的断言强度。

单棵树由 `wiki.summary.maxCalls=6`、`wiki.summary.maxRequestChars=32000` 和总超时约束；应用通过
`PlainTask` 租约固定整次生成的模型。另有按层级、周期起止和时区标识的终身累计额度：
`wiki.summary.periodMaxCalls=12`、`wiki.summary.periodMaxTokens=256000`，键不含输入、模型、版本或
执行日期。更换模型、补齐输入、跨日及重启均不能获得一份新额度；全局 `UsageMeter` 仍独立按执行日计量。

`WikiGenerationStore` 使用独立 `{memory.dir}/wiki-generation.db`、专用连接和 `BEGIN IMMEDIATE`
短事务原子预留一次调用及完整输入 token 估计加 `wiki.summary.outputTokenReserve=4096`。
配置不可用或全局预算在发出前阻断时不记调用；发出后失败、超时、取消及崩溃不确定请求占用额度。
真实 usage 通过 call ID 幂等结算，未知结果保留预留，迟到的已知 receipt 可替换保守估计。
API Key 连接的正式 plain 固定温度 0.2；ChatGPT Responses 连接省略温度。两者都不发送输出上限；真实
usage 可超过预留，因此额度控制后续准入，不承诺账单硬上限。API Key plain 显式设置 SDK `maxAttempts=1`，
保留原有超时及其他执行默认值；ChatGPT 适配器使用 45 秒总截止时间和一次 HTTP 生成尝试。429、5xx 和传输
失败不会在一次周期预留下隐式重复发送生成请求，后续尝试须重新经过外层准入。一次模型 receipt 对应一次生成尝试。
全局用量与周期账本没有跨库原子事务，不能当作全局所有并发模型调用的统一持久配额。

已验证的叶、归并及最终结果保存为检查点，不保存完整 prompt、原始模型响应或凭据。检查点键包括规范化
输入、稳定模型指纹、提示词/管线/事实/统计/日历版本及计划参数；模型指纹包含 provider、ChatGPT 账户标识
（API Key 连接为空）、endpoint、model、固定 plain 协议标记、system prompt 和语言的散列，不包含 API Key、
OAuth 令牌或进程内 revision。凭据轮换和重启可复用兼容
结果，配置 revision 仅负责唤醒配置暂停。最终检查点先持久化，再幂等发布到 `llm-wiki.db`；跨库发布失败
只重试本地保存。发布满 7 天的检查点在后续清理时回收，未发布检查点不按时间删除，调用及周期账本不随
检查点清理归零。独立库使用 schema 1，只读数据准入拒绝未知或损坏格式，不擅自替换为空库。

entry 保留 PENDING、SUMMARIZED、FAILED、SKIPPED 四状态，结构化 generation 信息区分周期/全局预算、
模型配置、网络/超时、质量拒绝、输入不可行及本地发布失败。暂停条目排除在普通到期队列之外；查询和
历史时间轴继续展示本地统计，并返回暂停原因与消耗。周期额度耗尽不随次日恢复，用户显式调高相应额度并
重启后，只有剩余额度可满足下一次预留才恢复，旧消耗不清零。关闭先拒绝新任务，再停止 worker、等待已发
请求及检查点结算完成，最后 flush 用量并关闭数据库，避免取消后的回调向已关闭资源写入。

## 5. 生命周期

`AppSession` 的主要顺序是：取得数据根锁与格式准入 → 受控事件迁移/恢复 → 开放权威事件库 →
内容策略准备 → watcher 与派生工作。启动失败阻止采集和端口发布；停止时关闭采集器、事务写入器及数据库。
事件服务持有独立目录锁至关闭，生产数据根锁保守保留至 JVM 退出。

Windows 登录自启动由 Tauri 壳管理当前用户 Run 入口 `SelfAnalystDesktop`，注册桌面 EXE 的
`--autostart` 启动方式。首次使用默认关闭；自动启动复用后端生命周期并从创建时隐藏主窗口。
单实例 mutex 与固定窗口唤起事件按当前用户、登录会话隔离，手动第二实例请求恢复已有窗口，自动第二实例
静默退出；窗口尚未就绪的唤起请求会保留到创建完成。系统注册状态不进入 Java 用户配置。

## 6. 配置兼容

`SupportedKeys` 是现行配置白名单。`DeprecatedKeys` 仅记录仍需忽略的退役设置。
其他未知键加载时不生效，raw 保存报告 `unknownKeys`，结构化保存忽略未知字段且不写入。

配置解析区分用户覆盖、环境变量兜底和当前运行快照。ConfigApplicationService 统一协调应用内的
raw、结构化及 Agent 工具保存；候选模型准备和写盘成功后发布新版本，失败则保留旧文件与运行实例。
文件设置专用接口参加同一持久化协调，并继续报告实际已应用的采集配置。

SelfAnalystAgent 保持稳定的工具、会话存储和 UsageMeter，LlmRuntimeManager 管理可替换的聊天、
plain 和压缩执行资源。聊天取得应用级 gate 后固定一轮租约；独立摘要在任务开始时取得租约。旧模型
在最后一个使用者离开后释放，模型切换不顺带应用待重启参数。缺少模型配置时，本地服务继续运行，
Wiki LLM 工作保持可重试，补齐所选连接的配置与授权后可恢复。关闭先拒绝新的配置与模型工作，再等待租约退出并释放资源。

GET /desktop/config/effective 提供脱敏的已保存值、来源、实际运行值和各组件应用结果；raw 配置接口
继续用于受保护的原文编辑。LLM 与隐私可热更新的键及其它键的重启策略由 ConfigPolicy 统一声明。
本期不监听外部配置文件修改，也不热更新 Embedding 客户端或迁移索引。

### 独立模型设置

`com.selfanalyst.llm.settings` 提供单连接设置服务、只写凭据操作、预设目录和有界 HTTP 探测；
桌面控制器通过 `/desktop/llm-settings` 及其子路径提供专用 API。`LlmSettingsRepository` 的 TOML
适配器进入 `ConfigApplicationService` 的同一提交锁，严格读取最新原文，由 `LlmTomlEditor` 定向
编辑并重新解析比对，再复用已有候选资源准备及版本发布。不增加独立进程或 Maven 模块。

`desktop-ui/llm-settings.js` 管理独立草稿和请求代次，前端不读取 raw 文本来构建模型表单。
配置窗口默认显示模型设置；高级配置保留原文编辑与键定位。切换会确认脏态，运行状态刷新不替换草稿。
API Key 输入不进入浏览器持久存储，普通查询仅返回凭据状态与来源；按现有规则保存的 API Key 仍可存在于 TOML，
已认证的高级原文编辑可读取它。测试与发现是显式诊断，
不携带业务内容，不自动保存；超时、大小上限和禁止重定向限制远端响应。详见[模型设置指南](llm-settings.md)。

### ChatGPT 授权与运行连接

`llm.provider` 区分默认的 `api-key` 与显式选择的 `chatgpt`。`llm.chatgpt-account` 和
`llm.chatgpt-model` 保存账户及模型选择，不保存 OAuth 凭据；三个键均经过既有定向 TOML 保存与运行版本
发布。API Key 地址、模型、温度和凭据独立保留。同一时间只有一个活动连接，不提供自动账户或供应商回退。

`com.selfanalyst.chatgpt` 位于现有 app 模块内。Agent 持有跨模型版本的 `ChatGptSessionService` 与
`ChatGptInferenceGate`，桌面控制器复用这两个实例；未提供 Agent 的桌面服务仍可独立管理授权。
模型工厂按 provider 创建原有 Chat Completions 模型或 `ChatGptResponsesModel`，租约固定账户及模型，
每次生成前只向会话服务取得该账户的有效令牌。刷新不改变租约身份；切换配置不清除另一种连接的凭据。
运行可用性另外检查账户连接、直接访问 scope 和本进程额度暂停状态，配置已应用不代表远端生成成功。

桌面授权入口位于 `/desktop/llm-settings/chatgpt/{status,login,cancel,logout,models,test}`，复用桌面认证与
回环来源限制。查询只读取本地状态，不刷新凭据或探测服务端。登录由用户主动发起，Tauri 的受限浏览器入口
仅接受官方授权目标和有效回环回调参数；前端管理独立请求代次，关闭、切换及取消后丢弃过期响应。
成功登录只把账户选入草稿，保存后才改变活动连接；授权凭据的保存与断开不属于模型草稿事务。

授权采用 OpenAI 的 Sign in with ChatGPT 开源客户端预览：首次使用官方动态注册标识
`dynamic_agent_client`、真实应用名 SelfAnalyst 和稳定 `ext_agent_host_id`；后续复用本应用获发的 client ID。
系统浏览器访问 `https://auth.openai.com/api/accounts/authorize`，临时 `HttpServer` 只监听
`127.0.0.1` 的随机端口和 `/auth/callback`。每次尝试使用 S256 PKCE、随机 state/nonce、5 分钟有效期和
单次消费检查；取消、替换或关闭后旧回调不能激活账户。获发客户端 ID 可以先作为待验证注册保存以便重试，
但只有令牌交换及签名身份验证通过后才保存账户凭据。

令牌交换固定访问 `https://auth.openai.com/api/accounts/oauth/token`；身份通过受信任 OIDC 元数据及
JWKS 验证 RS256 签名、issuer、audience、有效期、nonce 和重授权账户 subject。认证请求只允许受信任源，
拒绝重定向并限制超时及响应大小。`chatgpt.tokens.use.direct` 未获授予时保留注册并报告权限不足，不允许推理。
应用不借用 Codex 客户端身份，不读取浏览器 Cookie 或其它应用登录文件；订阅资格、授权及预览可用性仍由服务端决定。

`ChatGptCredentialStore` 把账户注册、安装标识及令牌存放在 `{memory.dir}/chatgpt-auth/credentials.json`。
进程内锁与文件锁协调读取、刷新和持久化；轮换令牌成功落盘后才返回，写入要求原子替换，不提供非原子降级。
POSIX 目录/文件权限为 `0700`/`0600`，Windows 使用仅当前用户 ACL；路径、所有者和权限校验失败时拒绝操作。
这是文件权限保护，没有应用层加密，也不是系统凭据保险库，不隔离同一操作系统账户下的进程或管理员。
令牌不出现在普通配置、页面状态、提示词、日志或错误中。

刷新遵循有效期及 `earliest_refresh_at`，临时失败保留凭据，明确失效则清除 token 并保留注册。
断开先阻止该账户新请求，再尝试由可信元数据声明的远端撤销及本地令牌清理；远端结果未确认时明确报告。
代次和断开标记阻止迟到结果重新恢复已断开的连接。注册信息、独立 API Key 和聊天历史保留，已发送请求及
远端数据不承诺撤回。应用关闭会停止授权监听和刷新客户端，不以退出代替远端撤销。

### ChatGPT Responses、用量与独立 Embedding

Responses 适配固定请求 `https://api.openai.com/v1/responses`，不向可编辑 Base URL 发送 OAuth 令牌。
请求使用 `store: false`、流式输出以及所选模型，转换已有消息、用户图片、函数工具和工具结果，不传递
API Key 温度或输出 token 上限。`store: false` 不构成对服务端全部日志或数据保留的保证。
工具参数在完成事件后组装，接入现有串行工具执行；已验证的加密 reasoning 项通过响应元数据保留并在后续轮次
回传，不解密为可见思考文本。plain 和上下文压缩继续取得合并后的完整文本；缺少有效终止事件、失败或取消
均不能把部分输出报告为成功。

适配器按 45 秒总截止时间、单次生成尝试和有界响应读取执行，取消释放网络资源；认证刷新在业务请求前完成，
不形成隐式生成重试。有完整 usage 时交给现有计量路径，否则使用既有估算，不重复记账。
`ChatGptInferenceGate` 按账户记录本进程的限流/用量耗尽暂停，阻止后续普通模型调用；独立的显式生成测试
成功可恢复该账户，重启清除本地暂停标记但不改变服务端配额。权限失败不切换其它账户或供应商。

`ChatGptModelCatalog` 仅在主动发现时查询固定 OpenAI 模型端点，返回服务端允许列出的有效模型条目，
不维护假定授权的静态列表。目录失败仍保留手工 ID；最小测试只发送固定短提示，目录、授权和测试均不保存
模型草稿。Embedding 仍由独立 `embedding.*` API Key 客户端处理，可按既有规则继承 `llm.api-key`，
绝不继承 OAuth 令牌，不因切换 provider 自动启用或热更新；文件采集和标题事实边界保持不变。

### 本地 CLI 模型提供方

`llm.provider` 支持 `api-key`、`chatgpt` 与 `cli` 三种活动连接，切换时各自独立保留配置与凭据。`com.selfanalyst.llm.cli`
位于现有 `self-analyst-app` 模块内，通过 `CliChatModel`（实现 `io.agentscope.core.model.Model`）将受控本地 CLI
统一接入既有 `ReActAgent`、`PlainTask`、`LlmRuntimeManager` 租约、`UsageMeter` 与 `MailGuardedModel` 链路，不维护第二套
Agent 编排引擎。首期内置强类型驱动 `codex`、`antigravity`（`agy`）与 `claude`，并在 `CliDriver` SPI 中预留长驻流扩展边界。

`CliExecutableResolver` 拒绝通用 shell、相对路径、UNC 路径和未受控脚本，通过 `ProcessBuilder` 参数数组直启原生二进制，并在
Windows 上对已知 npm `.cmd` shim 仅做同包 `node_modules` 内的只读解包（拉起同包 `.exe` 或原生 `node.exe` + `.js`）。
`CliProcessRunner` 每次在 `{memory.dir}/cli-sandbox/run-*` 独立空目录执行，经 UTF-8 `stdin` 传递大 Prompt，剔除 `LLM_API_KEY`、
`EMBEDDING_API_KEY` 及 `SELFANALYST_*` 变量，按 `llm.proxy` 注入或清除子进程代理变量，限制单行 2 MiB / 总输出 32 MiB /
stderr 64 KiB，并在取消、超时（对话 120 秒、plain 上限 5 分钟）或关闭时递归终止后代进程树。带工具对话通过带随机 nonce 边界的
`CliToolProtocol` 保持本地工具执行与权限审批完全留在 Java 进程内；邮箱出口 `ModelRecipient` 使用稳定 `cli://<backend>` 标识，
Wiki 检查点指纹基于 `cli:<backend>:<model>` 生成且不含本地路径或凭据；`/desktop/llm-settings/cli/{status,models,test}`
提供受认证的本地安装检测、模型发现与最小生成测试。

## 7. 发布结构

```text
dist/
├── SelfAnalyst.exe
├── self-analyst-app.jar
└── portable.marker             # 用户可选创建，启用程序旁数据

dist-portable/
├── SelfAnalyst.exe
├── self-analyst-app.jar
├── runtime/                    # jlink JRE
└── portable.marker             # 标准 ZIP 不预置

artifacts/
├── SelfAnalyst-portable.zip
├── SelfAnalyst-portable.zip.sha256
├── SelfAnalyst_0.6.0_x64-setup.exe
└── SelfAnalyst_0.6.0_x64-setup.exe.sha256
```

NSIS 安装包把后端 JAR、jlink runtime 和安装布局标记作为 Tauri resource 安装。桌面壳识别该标记后，
从 resource 目录启动后端，但把工作目录切换到当前用户应用数据目录；因此应用升级或卸载不会把用户
数据库与配置当作安装文件处理。免安装包默认使用同一用户运行目录，只有 EXE 同级存在有效
`portable.marker` 时才以程序目录为工作目录。Java 在业务初始化前持有 `data/app.lock` 并检查格式；
没有标记的兼容旧数据经只读验证后原地登记，不搬运数据。生产锁保留至 JVM 终止，防止后台写入
尚未结束时提前释放。详见[运行数据指南](runtime-storage.md)。

accessibility sidecar 随内容模块资源打包并按平台释放。所有发布结构都没有 `tools/PaddleOCR-json`、
`tools/whisper` 或声音模型。

ChatGPT 本机 OAuth 回调依赖 `jdk.httpserver`，便携发布脚本的 jlink 模块集合显式包含该模块。
模块列表的静态回归检查不替代 Windows 下实际构建、启动、浏览器授权和回调验证。

## 8. 文档生成与另存为

`self-analyst-app` 的 `com.selfanalyst.document` 提供有界结构化渲染、数据快照导出、文件发布和版本管理。DesktopServer 创建会话 writer 后注入文档服务及 Agent 工具；工具身份从本轮 RuntimeContext 注入，不接受模型指定的会话归属。现有 ReActAgent 持有工具集副本，因此当前实例与后续模型版本的工具模板均注册文档工具。

文档元数据使用 chat.db 的附加表，正文和生成源独立保存于 `memoryDir/documents/`。完整文件通过格式检查后才发布 READY，发布失败、取消或重启恢复清理半成品；删除会话复用删除 intent，用户另存副本不参与清理。直接导出使用只读快照和磁盘行集，原始记录不进入模型结果；原始数据导出仅开放给受管桌面聊天，普通事件查询工具继续读取派生投影。

桌面文件接口位于 `/desktop/chat/sessions/{id}/documents`，统一要求受管认证。Tauri 保存命令只接收会话和文件标识，使用系统对话框选目标，再校验来源、长度与摘要，最后替换目标文件。浏览器使用 cookie 认证下载。生成和保存的用户行为见[文档生成指南](document-generation.md)。

## 9. 验证

摘要使用共享标题事实目录：窗口、上下文和当前窗均经 AFK 交集及确定性预算采样。中文 n-gram、
按来源的时间覆盖约束、首尾标题和最长区间代表改善主题保留；观察跨度不充当活动时长。
新任务携带 evidenceFactIds 与 observed/inferred，写入前验证结构与引用，再本地派生应用和证据目录；
旧 TaskSegment 缺省为 legacy，不伪造来源。引用正确不等于动作完成，常见成果断言仍受限制。

WikiSummaryPipeline 的 `generation` 指标分别记录 `processedFacts/omittedFacts`（输入处理）、
`assignedFacts/unresolvedFacts`（模型成员归类）、`topicCardsPresented/omittedTopicCards/unresolvedTopicCards`
（卡片合并传递）和 `finalReferencedFacts`（展示引用）。`assignmentMeaning` 明确这些归属是模型分类，
不是语义验证；少量展示引用不代表其余成员丢失，结构传递完整也不证明自然语言无遗漏或无依据断言。
确定性规划、预算、引用链和恢复由自动回归验证，真实主题聚合仍需独立人工审阅。最终时长等指标来自全量本地统计。
周/月输入带子周期日期、任务和 child 引用，sourceEntryIds 记录实际子条目。看板当前窗保持一次小请求、
5 秒超时、主题指纹缓存及本地降级，不因打开页面重算历史。评测默认离线，显式正式模式复用 PlainTask、
隔离用量及同一 system prompt，不使用临时聊天温度或输出上限作为正式基线。方法见
[摘要质量评测指南](summary-quality-evaluation.md)。

ChatGPT 的本地协议夹具及 UI 测试覆盖授权状态、凭据隔离、Responses、模型设置与失败分类，但不证明真实
账户已获预览资格、模型权限或订阅额度。真实账户浏览器授权、模型生成、刷新和断开需另行验收；
Node、Java、Rust、可视检查及 Windows 发布检查应分别记录结果，未执行的阶段不能由其它测试替代。

- Java：`mvn test`
- Rust sidecar：`cargo test --manifest-path self-analyst-axsidecar/Cargo.toml`
- 便携发布：`.\scripts\build-portable.ps1`
- NSIS 发布：`.\scripts\build-installer.ps1` 后运行 `.\scripts\check-installer.ps1`
- 可执行 JAR：`.\scripts\check-packaged-jar.ps1`
- 数据边界：内容策略、迁移、标题提取和配置墓碑的自动化测试

## 10. 个人活动本体（0.6）

`self-analyst-ontology` 提供类型化实体、关系白名单、用户决定、SQLite 持久化和有界查询。`ontology.db`
以独立记录保存用户实体/别名/合并/纠错和可替换来源投影，事务写入并拒绝未知版本与损坏格式。
`OntologySources` 在 app 内通过 Wiki 独立只读连接（仅投影当前口径 `DAY` 级已完成条目）与受控记忆快照构建当前来源，不依赖 LLM、embedding
或文件正文。查询前刷新来源，来源失效不再返回旧正文。来源处理上限返回覆盖说明。

DesktopServer 创建本体服务，注册 `/desktop/ontology` 的受认证 API（含离线高置信度推断预览/批量确认、暂留与一键恢复、手动按规则批量预整理）和 Agent 只读工具；当前 toolkit
与后续模型模板同步注册。AppSession 在关闭来源存储前关闭本体，初始化失败只禁用本体。桌面知识页
以单栏内联「AI 智能整理」承载预聚类会话澄清、全量历史扇出预览、暂留管理、离线高置信度确认及规则批量预整理。活动周期不得当作任务持续时间或相加为项目耗时。
本体用户决定（含折叠与暂留）属于备份内容，重建不能通过删除整个数据库实现。详见[个人知识指南](personal-ontology.md)。

## 11. MCP 与进程内邮箱

本节新增的本机回环 MCP 共享与邮箱写入能力统一承载于配置弹窗的“连接与工具”视图（原 `add-mcp-tool-management` 顶栏入口已回迁），不能从源码存在推断已经发版或通过实机验收。

`IntegrationStore` 在数据根准入之后管理独立版本化 JSON 与 revision CAS，`IntegrationCredentialStore` 提供默认 session 与显式 Windows 系统凭据库实现，凭据绑定精确目标。`websearch.*` 和 `WEBSEARCH_*` 在配置解析、状态与管理接口中退役，合法 TOML 原文可保留；不会创建 `legacy-websearch` 连接、复制地址与凭据或沿用历史批准。Parallel Search 预设仅提供公共端点和协议，重新添加后采用现有外部 MCP 连接和批准流程。

管理器异步发现启用连接，运行目录在每轮独占聊天门内生成快照，当前运行与后续模型版本使用同一策略。旧快照调用前仍检查配置、工具摘要与撤权。真实确认保存在 `ApprovalRegistry`，绑定 session/turn/参数，等待期间不持有配置锁；取消关闭收回记录与网络操作。

现有 `PinnedMcpTransport` 复用 MCP SDK 的协议语义，通过受限 `PinnedHttpsClient` 连接已校验 DNS 地址，校验原始 TLS 主机名，限制绝对截止时间、头部/消息体和并发，不重定向、不重试不确定调用。Streamable HTTP 的有限 JSON/SSE POST 不等于旧 SSE transport；旧版 SSE 有独立生命周期，保持公网 HTTPS、DNS 固定与 TLS 边界，不重放业务请求；stdio 以已审核的绝对可执行文件和参数启动，不经过通用 shell，不自动运行导入配置、应用启动或普通聊天轮次。

`ReadOnlyMailService` 维持独立读取路径，默认只由 SelfAnalyst Agent 使用。固定服务商预设、Angus IMAP、READ_ONLY/PEEK、UIDVALIDITY 引用、有界 MIME 与取消共同约束读取边界。向本机客户端开放时仍复用相同读服务与文件夹、正文和预算校验。除既有 QQ/163 外，新增普通 126 和符合条件的个人 Gmail 应用专用密码预设；Exchange Online、自定义与其它企业邮箱不在本次范围内。

邮箱范围使用显式 `folderScope=all|selected`。新表单固定全部，但账户启用、正文和处理授权仍关闭；缺失或当前表单不支持的范围不会静默扩权。全部模式在操作时处理服务商可见的完整目录名，支持新增及嵌套目录，并保留目录数量、协议与时间预算。范围和目录列表随配置 revision 参与即时复核，收窄后旧引用/游标失效；不改变单目录按需搜索或模型接收方授权。

邮箱启用使用独立受管桌面操作：前端用一次明确确认替代处理授权、启用、持久化三个勾选项，后端核对披露版本、预期 revision 和展示的模型目标。授权码先进入真实 Windows Credential Manager 并回读核验，再提交引用及启用状态，最后清理旧引用；失败不能降级为 session 或明文。旧会话凭据保留读取兼容，外部 MCP 存储规则不变。元数据入口不能赋予新的启用/披露状态；服务商、地址、目录范围及正文许可变化先停用，显示名编辑不影响启用。

管理快照在与修改事务相同的 manager 监视器内完整采集，再序列化不可变结果，避免启用期间刷新返回旧配置与新状态的混合。激活传输或响应无法确认时，前端保留公共快照和恢复标记，不保存秘密、不自动重试；只有有效当前 GET 能解除恢复限制，关闭重开仍需核对。

`MailSessionPolicy` 在 chat.db 保存来源和接收目标。Agent 模型包装、会话摘要、压缩及修复模型租约在实际发送时检查目标；源标记优先于自动记忆策略。原生工具采用本地只读 allowlist，拒绝 embedding 出口，确认后才能写设置或记忆。管理接口要求 `managedDesktop`，不沿用无 token 本机兼容访问。

### 本机 MCP 接入

`LocalMcpHttpEndpoint` 在已有 `127.0.0.1` 后端端口上处理 `/mcp/{serverId}`，包括聚合 `/mcp/all`；不新增可访问的网络监听地址。入口使用独立 Bearer 认证，校验回环 Host 和端口并拒绝带 Origin 的浏览器请求。只支持无会话 JSON Streamable HTTP 的初始化、ping、工具目录和调用；不代理外部 MCP、不提供订阅、resources 或 prompts。`/desktop/mcp-management` 是独立受认证管理面。

`McpMailManagement` 在 `config/local-mcp.json` 原子保存 revision、按账户的显式开放/草稿/发信规则及非秘密凭据引用。专用 MCP 令牌和 SMTP 授权码各自写入 Windows 系统凭据库，分别绑定本机接入身份与该邮箱的固定 SMTP 目的地。不通过普通连接导出，不在状态中回显，无明文或会话降级。初始账户不开放，聚合目录仅包含开放账户并以账户 ID 区分工具；所有开放账户共用接入令牌。权限绑定账户身份、认证引用及读取范围，待批准操作还绑定配置 revision；重配、撤权和令牌轮换会阻断旧授权。

### 隔离邮箱写入

管理视图分别决定允许申请草稿/发送，默认关闭；保存 SMTP 授权码不等于开启发送。应用内调用走聊天审批，本机客户端的待审草稿/发送在配置弹窗的“连接与工具”视图通过受管桌面审批。请求的发件账号、收件人、主题和完整正文规范化成不可变载荷，逐次批准不可复用，服务端写入前重新校验当前授权；仅持有客户端令牌不能写入。

`MailWriteService` 和 `AngusMailWriteTransport` 与既有只读路径分开，使用有界纯文本和有限执行时间。草稿需要服务商返回唯一且在授权范围内的 `\Drafts`，只执行一次 IMAP APPEND；发信走服务商固定 SMTPS 端点，使用独立授权码且不自动追加 Sent。TLS 继续校验证书链与名称。失败、不确定后果或超时不自动重试；SMTP 接收仅能证明提交被服务端接收，不能证明送达。合成测试不能替代真实邮箱、Windows 凭据库、原生分发或具体的同机客户端互操作验收。用户说明见[连接指南](integrations.md)、[邮箱指南](mail-integration.md)和[隐私说明](../PRIVACY.md)。

## 12. 会话内定时任务

`self-analyst-app` 的 `com.selfanalyst.scheduler` 提供独立于人工待办清单 `TaskStore` 的受管定时任务能力。任务定义、会话变更提案与运行账本持久化于独立的 `{memoryDir}/scheduled-tasks.db`（WAL、`synchronous=FULL`、外键、schema 版本 2，支持从 v1 无损增量迁移），包含任务总数、变更提案总数、字段长度、预授权工具数与单任务最近 100 条运行历史裁剪上限，并通过 `(task_id, scheduled_for)` 唯一索引保证重启幂等防重。

Agent 通过 `ScheduledTaskTools` 暴露 `propose_scheduled_task`（新建 `DRAFT` 草稿）、`propose_scheduled_task_update`（修改/暂停/恢复 `UPDATE` 提案）、`propose_scheduled_task_delete`（删除 `DELETE` 提案）、`run_scheduled_task`（在受管会话中触发已确认任务的 `MANUAL` 立即运行）与只读 `list_scheduled_tasks`（含最近运行摘要）；归属由运行上下文注入，含邮箱来源的会话由 `MailNativeToolGuard` 拒绝全部提案工具与 `run_scheduled_task`，定时运行本身也不暴露任何提案或手动触发工具。所有新建、修改与删除提案均须在受管桌面 UI 的会话内确认卡片（兼容增强消息面与原生 fallback）中经用户显式确认后才生效。会话页右侧上下文面板展示全部定时任务摘要（名称、状态、触发规则与下次运行时间）并提供「查看」按钮以打开纯只读详情弹窗（不渲染运行历史列表与卡片底部操作按钮，在途运行的取消入口保留在会话运行状态横幅）。交互聊天释放应用级执行门时即时唤醒因忙碌退让的后台定时运行。调度器基于任务本地时区支持 `once`、`daily`、`weekdays`、`weekly`、`monthly` 与 5 段 `cron`，默认采用 2 小时窗口的 `catch_up_once` 有界单次补跑（可按任务切换为 `skip`）。

定时运行复用 `SelfAnalystAgent` 应用级独占聊天门与单轮模型租约：用户交互聊天优先，门被占用时按有限宽限期退让重试，超时记为 `SKIPPED_BUSY`；同时遵守日 token 预算、模型可用性与 ChatGPT 配额暂停门，不做隐式自动重试。推理期间使用临时隔离的 `AgentState` 与受隐私策略约束的本地只读工具集，禁止写操作原生工具与邮箱读写；若任务在受管 UI 显式勾选了已批准外部 MCP 工具，则通过 `McpManager.snapshotScheduled` 绑定 `(sourceId, toolName, definitionDigest, approvedConfigRevision)` 与单次调用上限，每次调用前重验定义与配置未变更，失效即 fail closed。运行成功后将规范化触发与回复轮次原子交付到绑定会话（或新建独立会话）并同步追加到已存在的目标会话 `AgentState`，便于后续直接追问。删除绑定会话由 `ChatSessionDeletionCoordinator` 自动暂停并解绑关联任务；`AppSession.saveAndShutdown()` 在关闭 Agent 与存储前先停止调度并取消在途定时运行。
