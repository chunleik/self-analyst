# 用户配置与桌面编辑器规格

## Purpose

定义便携包 UTF-8 TOML 用户配置的路径、点分键映射、类型校验、加载优先级、raw 文本编辑器、结构化兼容接口和桌面端口握手行为。

## Requirements

### Requirement: SPEC-TOML-DEC-001..004、007 配置文件与两种写入语义
用户覆盖文件 SHALL 固定为进程工作目录下 `./data/config/config.toml`，使用 TOML v1.0 和 UTF-8；
classpath application.properties SHALL 继续提供打包默认值。内部消费方 SHALL 继续使用拍平点分键和
字符串属性值。raw 写入 SHALL 逐字保存完整文本；原有通用结构化端点和 ConfigTools SHALL 重新生成整个 TOML，
不承诺保留注释。独立模型设置专用保存 SHALL 按 SPEC-LLMSET-004 定向修改目标键并保留未修改原文，不沿用整文件重生成语义。
写入 SHALL 使用同目录临时文件后 REPLACE_EXISTING；当前不承诺崩溃级 ATOMIC_MOVE。

#### Scenario: raw 逐字往返
- **WHEN** 用户保存包含注释、空行、键顺序和中文路径的合法 TOML
- **THEN** 再次 raw 读取与提交文本逐字符一致

#### Scenario: 结构化单键写入
- **WHEN** ConfigTools 或原有通用结构化端点修改一个点分键
- **THEN** 系统重新生成可解析 TOML，值生效但用户原注释不保证保留

#### Scenario: 模型表单定向写入
- **WHEN** 独立模型设置修改单个模型参数
- **THEN** 原有非目标配置和注释保留，所有保存入口仍使用同一配置文件及运行提交协调

### Requirement: SPEC-TOML-GOAL-001..006 TOML 配置目标
用户覆盖 SHALL 以 UTF-8 TOML 持久化；Windows 反斜杠路径 SHALL 可通过字面量字符串所见即所得。
配置路径 MUST 与 memory.dir 解耦，使 TOML 中 memory.dir 在启动时生效。raw 编辑、连接测试、白名单
与重启键 SHALL 使用当前受支持的点分命名空间。非法 TOML、结构或已知键类型 MUST NOT 落盘，错误 SHALL
提供可读原因和可用行列信息。

#### Scenario: Windows 字面量路径
- **WHEN** 用户配置 `memory.dir = 'D:\docs\中文'`
- **THEN** 解析结果保留反斜杠和中文字符，不发生 properties 转义损坏

### Requirement: SPEC-CFGUI-DEC-001..005 raw 编辑器安全边界
配置编辑器 SHALL 展示用户覆盖原文，而不是合并默认值后的有效配置。raw text MUST 不脱敏，以避免
保存占位符破坏密钥；接口 SHALL 继续受回环 Host/Origin 和桌面 token/cookie 边界保护。保存 SHALL
提交完整文本并使用 UTF-8 临时文件替换。受支持键与需重启键 MUST 由后端单一声明，UI 和 Agent 工具
不得维护独立列表。

#### Scenario: 配置包含真实 API key
- **WHEN** 已认证本地用户打开 raw 编辑器
- **THEN** 编辑器显示真实配置文本；未通过回环和桌面认证的请求不能读取该文本

### Requirement: SPEC-CFGUI-UI-001..005 配置编辑器交互
配置入口 SHALL 默认打开独立的“模型设置”结构化视图，并提供“高级配置”原文视图；打开时只加载所选视图所需数据，不自动读取 raw 密钥文本到模型表单。
高级配置 SHALL 展示单个等宽、多行、可滚动纯文本编辑器，进入时 SHALL 读取 raw API；文件缺失或为空时 SHALL 显示完整注释模板但不自动写盘。加载失败 SHALL 使编辑器只读。
原文脏状态 SHALL 按当前文本与最近成功基准逐字符比较；放弃恢复基准，保存期间禁止重复提交。保存成功
SHALL 更新基准并显示 restartRequired/unknownKeys 及各组件的运行时应用结果；未保存成功时 SHALL
保留脏态和文本。不可用状态或仍有旧版本任务时 MUST 给出准确说明，不将“已保存”解释为全部组件已切换。
来源与运行状态 SHALL 作为只读辅助信息呈现，不替换原文编辑器。任一视图存在未保存修改时关闭或切换
SHALL 先确认；取消确认保留视图和草稿，确认放弃后进入目标视图并读取最新已保存配置，MUST NOT 静默互相覆盖。
原文视图 LLM/Embedding 连接检查 SHALL 使用编辑器当前 TOML，缺失密钥可按后端语义回退有效配置；新模型设置的生成测试遵循 SPEC-LLMSET-006。

#### Scenario: 打开空配置
- **WHEN** config.toml 不存在或为空且用户进入高级配置
- **THEN** 编辑器显示合法注释模板，exists/path 状态准确，磁盘仍不创建文件

#### Scenario: 保存校验失败
- **WHEN** 当前文本有 TOML 语法或类型错误
- **THEN** 页面显示完整错误并保留编辑文本、脏态与旧磁盘文件

#### Scenario: 关闭脏编辑器
- **WHEN** 当前文本不同于基准且用户点击关闭或遮罩
- **THEN** 页面先确认，不静默丢弃修改

#### Scenario: 运行中修改模型
- **WHEN** 当前回答尚未结束且用户成功保存新的 LLM 模型配置
- **THEN** 编辑器显示保存成功、新一轮采用新配置及当前回答继续使用旧配置；不得提示全部请求已切换

#### Scenario: 未配置有效密钥
- **WHEN** 保存后所选 API Key 连接的有效密钥为空或占位值，或所选 ChatGPT 账户未连接或缺少直接模型访问权限
- **THEN** 界面更新已保存基准并显示 LLM 不可用及配置指引，不显示连接成功

#### Scenario: 从脏原文切换模型设置
- **WHEN** 原文有未保存修改且用户确认放弃后切换模型设置
- **THEN** 模型表单从已保存配置重新读取，不使用被放弃原文构建表单

### Requirement: SPEC-CFGUI-API-001..003 raw 与兼容 API
`GET /desktop/config/raw` SHALL 返回 text、path、exists；文件缺失/空时 text 为模板。`PUT` SHALL 在写盘
前完成 TOML 语法、结构、已知键类型和文件过滤语义校验；通过后逐字替换文件，响应 SHALL 包含 saved、
restartRequired、unknownKeys，并 SHALL 附带保存版本和运行时应用结果。任何校验、候选运行资源准备或写入失败 MUST NOT 替换目标或报告成功。结构化
`GET/PUT /desktop/config`、LLM/Embedding 测试端点和 ConfigTools SHALL 继续使用同一存储；本次事件配置键及结构化事件分组的改名遵循 SPEC-TOML-RENAME-001、002，不提供旧名称兼容。

#### Scenario: raw 保存未知键
- **WHEN** TOML 合法但包含普通未知点分键，且没有本次移除的已知旧名称
- **THEN** 文本可保存，响应在 unknownKeys 中报告该键

#### Scenario: raw 写入失败
- **WHEN** 临时文件或替换目标失败
- **THEN** 原配置保持不变，API 返回错误且 saved 不为 true

### Requirement: SPEC-TOML-FMT-001 文件与覆盖项
config.toml SHALL 只包含用户覆盖，不把打包默认值固化进文件。文件 SHALL 按 UTF-8 TOML v1.0 解析。

#### Scenario: 仅有注释模板
- **WHEN** 模板中所有配置赋值均被注释
- **THEN** 解析产生空用户覆盖集，运行时继续使用默认值

### Requirement: SPEC-TOML-FMT-002 表与点分键拍平
解析器 SHALL 把表路径和键以 `.` 连接为内部点分键；表内写法和顶层点分写法 SHALL 等价。TOML 对
同一键的重复定义 MUST 作为解析错误，不采用后者覆盖。

#### Scenario: 嵌套表拍平
- **WHEN** 文档包含 `[events.collection]` 下的 `window = false`
- **THEN** 内部覆盖键为 `events.collection.window=false`

#### Scenario: 重复定义
- **WHEN** 同一有效点分键由表内和顶层写法重复定义
- **THEN** 保存返回 400，目标文件不变

### Requirement: SPEC-TOML-FMT-003 值归一化、类型与文件过滤校验
字符串 SHALL 原样归一，boolean 和数字 SHALL 转成十进制字符串；同类基本数组 SHALL 转成逗号列表。
内联表、日期时间、混合数组及嵌套复杂值 MUST 被拒绝。已知键 SHALL 接受声明类型本身或可无损解析的
字符串，类型不匹配时整次拒绝；普通未知键 MAY 归一化并只警告；本次移除的已知旧名称 MUST 按 SPEC-TOML-RENAME-002 拒绝。文件过滤扩展名、目录名、glob 与最大大小
SHALL 额外执行 fail-closed 语义校验，非法值不得静默放宽采集。

#### Scenario: 基本数组
- **WHEN** `file.watch.extensions` 是字符串数组 `['md','txt']`
- **THEN** 内部值归一为 `md,txt`

#### Scenario: 已知键类型错误
- **WHEN** `events.port='abc'` 或 `llm.temperature=true`
- **THEN** 保存被整体拒绝并报告违规键与期望类型

### Requirement: SPEC-TOML-FMT-004 双语注释模板
空文件模板 SHALL 按功能表组织全部受支持键，以注释形式提供默认值、声明类型及中文和 English 说明。
模板本身 MUST 是合法 TOML 且不产生覆盖。模板 SHALL 指导 Windows 路径使用单引号字面量或正斜杠。
`events.mode`、`events.port`、`events.base-url`、`events.timeout`、`events.data-dir` 的双语说明 SHALL 使用事件服务用语，
MUST NOT 使用 ActivityWatch 品牌名；键名保持 `events.*`。

#### Scenario: 模板可解析
- **WHEN** 后端生成完整配置模板
- **THEN** 解析成功、用户覆盖集为空，所有受支持键均有双语说明

#### Scenario: aw 键说明不含品牌名
- **WHEN** 后端生成完整配置模板
- **THEN** `events.mode`、`events.port`、`events.base-url`、`events.timeout`、`events.data-dir` 的中英注释均不包含
  字符串 ActivityWatch

### Requirement: SPEC-TOML-LOAD-001 便携配置路径
后端 SHALL 把进程工作目录视为运行根，只读写 `./data/config/config.toml`；运行根不再隐含等同于程序分发目录。桌面默认使用当前用户应用数据目录，显式便携模式使用 EXE 所在目录，直接运行 JAR 保留调用者工作目录。配置目录 MUST 不依赖 memory.dir；系统 SHALL 在数据根准入通过后先正常加载 TOML 再解析有效 memory.dir。准入所需的已有配置及有效路径 SHALL 可在持锁后只读解析，但不得保存配置、应用运行设置或初始化业务存储。当前版本 MUST NOT 自动读取或迁移旧 config.properties、memoryDir/config.toml、用户主目录旧 properties 路径或其他运行根的 portable 配置。

#### Scenario: TOML 覆盖 memory.dir
- **WHEN** config.toml 设置新的 memory.dir
- **THEN** 本次启动后续存储使用该目录，而 config.toml 自身路径保持不变

#### Scenario: 默认桌面配置路径
- **WHEN** 用户以默认模式从新的解压位置启动同一应用
- **THEN** 配置仍从同一用户运行根的 `data/config/config.toml` 读取，既有配置优先级不变

#### Scenario: 直接运行 JAR
- **WHEN** 用户在指定工作目录直接启动后端且通过数据根准入
- **THEN** 配置使用该工作目录下的 `data/config/config.toml`，不自动重定向到用户目录

### Requirement: SPEC-TOML-LOAD-002 加载优先级
配置 SHALL 按用户 TOML 显式值、支持入口的环境变量、classpath defaults、硬编码默认值顺序
解析。未配置或删除用户覆盖后 SHALL 恢复环境变量兜底；显式空值 MUST NOT 被环境变量覆盖，
其合法性与默认值处理 SHALL 保持各键的既有规则。memory.dir 的显式 JVM property SHALL 继续优先于 TOML。
应用启动、有效配置查询、保存差异计算与连接测试 SHALL 复用同一解析规则；用户覆盖原文 SHALL
与解析后的有效配置分开呈现。events.port MUST 只由用户 TOML 或
默认值决定，不接受环境变量覆盖。

#### Scenario: 用户配置覆盖环境变量
- **WHEN** 同一支持键同时存在环境变量和 TOML 值
- **THEN** 用户 TOML 值生效

#### Scenario: 删除覆盖恢复环境变量
- **WHEN** 用户删除一个支持环境变量的 TOML 配置项
- **THEN** 后续加载使用非空环境变量；环境变量未设置时使用内置默认值

#### Scenario: 连接测试与配置加载一致
- **WHEN** 连接测试未显式提供模型连接参数
- **THEN** LLM 与 Embedding 测试使用当前已保存配置按同一优先级解析的参数；未配置独立 Embedding 密钥时沿用有效 LLM 密钥

#### Scenario: aw.port 环境变量
- **WHEN** 环境变量尝试设置 events.port 而 TOML 另有值
- **THEN** Java 使用 TOML/default 端口，不接受环境覆盖

#### Scenario: 仅由环境变量配置模型
- **WHEN** 用户 TOML 未设置模型而环境变量提供模型值
- **THEN** 有效配置查询与 Agent 配置工具显示环境变量模型及其来源，不误显示内置默认值

#### Scenario: 显式恢复为内置默认模型
- **WHEN** 环境变量提供非默认模型，用户通过结构化接口或 Agent 配置工具显式设置内置默认模型
- **THEN** 系统保存该 TOML 覆盖，并使后续有效配置采用用户显式模型，不因其等于内置默认值而忽略写入

#### Scenario: 删除覆盖后的运行配置
- **WHEN** 用户通过应用内保存删除 LLM 配置项并存在对应环境变量
- **THEN** 后续新工作采用环境变量兜底值，应用结果根据实际解析后的变化报告

### Requirement: SPEC-TOML-PORT-001 桌面端口握手
Java SHALL 是 events.port 的唯一解析者，并在监听和认证生命周期路由就绪后原子发布 `1..65535` 的十进制
端口到本次唯一握手文件。Tauri SHALL 等待该文件，并用端口执行健康检查、WebView、浏览器链接和退出；
消费和退出时 SHALL 清理文件。内嵌事件服务 base URL SHALL 由有效端口派生。端口发布和健康检查各最多等待
30 秒；失败 MUST 退出，不回退硬编码端口。

#### Scenario: 握手成功
- **WHEN** Java 发布合法端口且 token 健康检查成功
- **THEN** 桌面所有入口使用同一端口，握手文件被清理

### Requirement: SPEC-TOML-API-001 raw TOML 端点
raw GET SHALL 在 text/path/exists 基础上返回 SupportedKeys 顺序的 supportedKeys，每项包含点分 key、
小写 type 和默认值 TOML assignment。raw PUT SHALL 返回带行列原因的语法错误，并执行已知键类型与
结构校验，并按 SPEC-TOML-RENAME-002 拒绝本次移除的已知旧名称。保存成功后原文 SHALL 逐字符 round-trip，一并返回 restartRequired 和 unknownKeys。

#### Scenario: supportedKeys 兼容元数据
- **WHEN** 客户端请求 raw 配置
- **THEN** 响应同时包含原文和后端声明的只读键元数据，UI 不必依赖它才能编辑

#### Scenario: 新事件键元数据
- **WHEN** 客户端请求 raw 配置或有效配置
- **THEN** 受支持键、有效值、继承来源键和重启差异使用 `events.*`，不把旧名称列为可用配置；raw 用户原文仍逐字呈现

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

### Requirement: SPEC-TOML-UI-001..004 TOML 编辑器呈现
桌面配置模态的“高级配置”视图 SHALL 直接显示 config.toml 纯文本和实际路径，不显示“全部可配置项”逐项插入面板。
模板打开本身不写盘，只有取消注释或编辑进入脏态。400 错误的行列和违规键 SHALL 完整显示且不清脏态。
原文连接检查 SHALL 从当前编辑文本解析 llm/embedding 配置，同时支持表内和顶层点分写法。
来自其它功能的配置键定位入口 SHALL 直接打开高级配置并定位对应键，同时遵循未保存草稿确认规则。

#### Scenario: 编辑器当前文本连接测试
- **WHEN** 用户修改但尚未保存 llm 或 embedding 配置并点击原文连接检查
- **THEN** 检查使用当前 TOML 文本解析值，而不是仅使用磁盘旧值

#### Scenario: 其它功能定位配置键
- **WHEN** 用户从文件设置指引请求定位一个配置键
- **THEN** 配置窗口进入高级配置并保留现有键定位能力，不停留在模型表单

### Requirement: SPEC-TOML-NON-001..005 配置功能边界
classpath application.properties SHALL 继续作为打包默认值；事件配置 SHALL 按 SPEC-TOML-RENAME-001 一次性改名并移除列明的旧名称；其它既有点分配置键 MUST 保持不变，
新增能力 MAY 通过明确规格定义的受支持键扩展配置集合。raw 编辑器不承诺语法高亮、补全或行内诊断；
结构化写入不承诺注释保真。系统 MUST NOT 提供旧配置路径自动迁移、回滚或已移除的配置历史功能。

#### Scenario: 旧 properties 文件存在
- **WHEN** 旧用户配置路径仍有 properties 文件
- **THEN** 当前启动不自动读取、迁移或删除该文件

### Requirement: SPEC-TOML-RAW-001 原始事件配置集合
系统 SHALL 使用 `events.export.maxRangeDays`、`events.storage.lowDisk.warnBytes` 和 `events.storage.lowDisk.blockBytes` 配置导出范围及活动库空间阈值。`events.raw.*` SHALL 标为退役并提示不再控制在线存储，只有 `events.raw.dir` 保留用于定位旧迁移输入。系统 MUST NOT 提供关闭合并事实记录或自动删除历史的普通保留策略。

#### Scenario: 默认原始事件配置
- **WHEN** 用户没有覆盖事件存储配置
- **THEN** 旧 raw 迁移输入默认位于 `{events.data-dir}/raw`，合并事件导出范围默认为 31 天，活动库默认 10 GiB 告警、1 GiB 阻断；不创建新的原始分区

#### Scenario: 禁止关闭永久保存
- **WHEN** 用户保留旧 raw 开关、保留天数、最大分区数或自动删除键
- **THEN** 这些键不控制新格式行为，不恢复永久逐心跳记录，也不触发历史删除

### Requirement: SPEC-TOML-RAW-002 原始事件配置校验
旧迁移目录 SHALL 接受可解析的本地路径。当前导出范围和磁盘阈值 MUST 为正整数，阻断阈值 MUST 小于告警阈值；无效当前配置 SHALL 拒绝整次保存并保持旧文件。退役 raw 数值和完整性枚举 SHALL 不再控制新格式，既有 TOML 类型检查保持生效。新格式 SHALL 独立执行事件库健康检查和迁移校验。

#### Scenario: 磁盘阈值关系错误
- **WHEN** `events.storage.lowDisk.blockBytes` 大于或等于 `events.storage.lowDisk.warnBytes`
- **THEN** 配置保存返回校验错误，磁盘上的 TOML 不变

#### Scenario: 无效完整性策略
- **WHEN** 旧 `events.raw.integrity.startupScope` 包含已不生效的字符串值
- **THEN** 系统提示该键已退役，不根据它关闭当前事件库或迁移完整性校验

### Requirement: SPEC-TOML-RAW-003 原始目录变更边界
尚未产生原始事件时，系统 MAY 接受 `events.raw.dir` 变更；已经存在任何原始分区后，普通配置保存 MUST 拒绝改变有效原始目录，并说明需要独立的显式转存流程。配置修改或路径不可用 MUST NOT 导致系统遗忘或自动删除旧分区。

#### Scenario: 有数据后修改原始目录
- **WHEN** 原始 catalog 已记录至少一个分区且用户修改 `events.raw.dir`
- **THEN** 系统拒绝该配置变更，原配置和全部原始分区保持不变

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

### Requirement: SPEC-CFG-LIVE-002 有效配置和应用结果可见性
系统 SHALL 提供受既有桌面认证保护的 GET /desktop/config/effective，区分最新已保存配置及来源、
新工作将使用的 LLM 版本、尚在使用旧版本的工作，以及其它组件待重启差异。来源 SHALL 区分 TOML、
环境变量、JVM property、默认值及继承值。普通配置查询、运行状态、日志及错误中的密钥 MUST 脱敏，
MUST NOT 输出密钥派生的可比对摘要；已认证 raw 原文编辑的既有边界保持不变。
保存响应 SHALL 保留兼容字段，并提供保存版本、LLM 运行版本和组件应用结果；saved=true 只表示
本次持久化成功，MUST NOT 作为远端模型可调用或全部组件已切换的证明。
应用结果 SHALL 区分已应用、仍有旧版本工作、需重启和未配置不可用；应用失败 SHALL 通过失败响应报告。已移除的 `neo4j.*` 键 MUST NOT 出现在受支持键清单、配置模板、有效配置或组件应用结果中，旧 `config.toml` 中残留的合法 `neo4j.*` 键 SHALL 按普通未知键处理。

#### Scenario: 新旧版本同时存在
- **WHEN** 保存成功后一个旧版本回答仍在运行
- **THEN** 查询显示新工作采用的版本及仍有旧版本工作；旧工作结束后相应状态消失

#### Scenario: 重新打开配置
- **WHEN** 用户关闭后重新打开配置编辑器
- **THEN** 仍可看到当前生效来源及尚未生效的组件，不依赖上一条保存提示

#### Scenario: 非 raw 查询密钥
- **WHEN** 已认证客户端读取有效配置，或发生包含密钥的底层异常
- **THEN** 响应和日志只提供脱敏值、来源及可操作错误，不暴露密钥或原始认证请求

#### Scenario: 保存 Neo4j 配置
- **WHEN** 用户旧 `config.toml` 或 raw 提交中包含合法的 `neo4j.*` 键（如 `neo4j.enabled`）
- **THEN** 启动与保存不被阻断，`neo4j.*` 不作为受支持键生效、不触发重启提示且不产生 `neo4j` 组件应用结果；raw 保存保留原文并在 `unknownKeys` 中报告这些键

### Requirement: SPEC-CFG-LIVE-003 保存失败与并发一致性
配置更新 SHALL 协调校验、候选运行资源准备、持久化和版本发布。校验、候选资源准备或写盘失败时
MUST 保持原磁盘文件和当前可用运行版本，并释放候选资源。保存的本地成功 MUST NOT 依赖额外远端
连接测试；新模型后续返回认证、限流或网络错误时 SHALL 报告实际错误，MUST NOT 自动回退到旧供应商或密钥。
同进程配置写入 SHALL 串行提交，后提交的版本 MUST NOT 被较早构建的候选覆盖。关闭开始后 SHALL 拒绝
新保存且不留下已落盘但未发布的普通成功响应。本期不新增配置历史、自动恢复旧文件或跨进程事务承诺。

#### Scenario: 构建新运行资源失败
- **WHEN** 新模型运行资源无法完成本地构建
- **THEN** 保存返回失败，原配置文件和旧模型仍可使用，错误不泄露密钥

#### Scenario: 写入失败
- **WHEN** 候选资源已准备完成但配置文件替换失败
- **THEN** 保存返回失败并释放候选资源，旧文件和旧运行版本保持不变

#### Scenario: 连续提交两个模型
- **WHEN** 两个保存请求依次被接受并成功提交不同模型
- **THEN** 新工作使用后一次提交的模型，返回的版本与实际提交顺序一致

#### Scenario: 新模型返回认证失败
- **WHEN** 保存成功后新模型在实际调用中返回认证错误
- **THEN** 系统报告该调用失败，不把请求发送给旧供应商，不静默修改文件

#### Scenario: 关闭期间保存
- **WHEN** 应用已开始关闭后收到配置保存请求
- **THEN** 请求被拒绝，关闭过程不创建新模型或重启后台服务

### Requirement: SPEC-TOML-RENAME-001 事件服务配置命名

系统 SHALL 以下表新名称作为事件配置的唯一受支持入口；旧名称只用于拒绝诊断和手动改名说明，MUST NOT 作为别名、兜底或自动迁移输入。表中环境变量映射 SHALL 显式生效，MUST NOT 为端口增加环境入口，也 MUST NOT 支持省略 TITLE_ENABLED 或 COLLECTION 的推测别名。

| 旧配置键 | 新配置键 | 旧环境变量 | 新环境变量 |
|---|---|---|---|
| `aw.mode` | `events.mode` | `AW_MODE` | `EVENTS_MODE` |
| `aw.port` | `events.port` | — | — |
| `aw.base-url` | `events.base-url` | `AW_BASE_URL` | `EVENTS_BASE_URL` |
| `aw.timeout` | `events.timeout` | `AW_TIMEOUT` | `EVENTS_TIMEOUT` |
| `aw.data-dir` | `events.data-dir` | `AW_DATA_DIR` | `EVENTS_DATA_DIR` |
| `aw.raw.dir` | `events.raw.dir` | `AW_RAW_DIR` | `EVENTS_RAW_DIR` |
| `aw.raw.query.maxRangeDays` | `events.raw.query.maxRangeDays` | `AW_RAW_QUERY_MAX_RANGE_DAYS` | `EVENTS_RAW_QUERY_MAX_RANGE_DAYS` |
| `aw.raw.query.maxPageSize` | `events.raw.query.maxPageSize` | `AW_RAW_QUERY_MAX_PAGE_SIZE` | `EVENTS_RAW_QUERY_MAX_PAGE_SIZE` |
| `aw.raw.lowDisk.warnBytes` | `events.raw.lowDisk.warnBytes` | `AW_RAW_LOW_DISK_WARN_BYTES` | `EVENTS_RAW_LOW_DISK_WARN_BYTES` |
| `aw.raw.lowDisk.blockBytes` | `events.raw.lowDisk.blockBytes` | `AW_RAW_LOW_DISK_BLOCK_BYTES` | `EVENTS_RAW_LOW_DISK_BLOCK_BYTES` |
| `aw.raw.integrity.verifyOnStartup` | `events.raw.integrity.startupScope` | `AW_RAW_INTEGRITY_VERIFY_ON_STARTUP` | `EVENTS_RAW_INTEGRITY_STARTUP_SCOPE` |
| `aw.raw.projector.batchSize` | `events.raw.projector.batchSize` | `AW_RAW_PROJECTOR_BATCH_SIZE` | `EVENTS_RAW_PROJECTOR_BATCH_SIZE` |
| `aw.collection.window` | `events.collection.window` | `AW_COLLECTION_WINDOW` | `EVENTS_COLLECTION_WINDOW` |
| `aw.collection.afk` | `events.collection.afk` | `AW_COLLECTION_AFK` | `EVENTS_COLLECTION_AFK` |
| `aw.collection.content` | `events.collection.title.enabled` | `AW_COLLECTION_CONTENT` | `EVENTS_COLLECTION_TITLE_ENABLED` |
| `aw.collection.content.pollMs` | `events.collection.title.pollMs` | `AW_CONTENT_POLL_MS` | `EVENTS_COLLECTION_TITLE_POLL_MS` |

各项默认值、声明类型、合法范围、有效值计算、服务模式、事件服务组件归属及重启要求 SHALL 沿用改名前行为。修改配置名称 MUST NOT 改变采集数据范围、HTTP 路径、事件 schema、bucket ID 或文件位置。环境变量兜底与 TOML 显式值的优先级 SHALL 遵循 SPEC-TOML-LOAD-002。

#### Scenario: 仅使用新环境变量
- **WHEN** TOML 未覆盖事件配置，环境变量设置 `EVENTS_MODE=external`、`EVENTS_BASE_URL=http://localhost:5600/api/0`，且没有已移除环境变量
- **THEN** 应用连接该外部地址，有效配置显示新键及环境来源，外部模式的原始事件能力仍为 unavailable

#### Scenario: 新旧输入值的行为对应
- **WHEN** 用户按对照表手动替换全部名称并保留有效值、路径及工作目录
- **THEN** 下次启动使用相同端口、数据目录、采集开关、查询限制、磁盘阈值和校验范围，不因为改名迁移或重建数据

#### Scenario: 端口不接受环境覆盖
- **WHEN** TOML 设置 `events.port=5810`，启动环境另有 `EVENTS_PORT` 或从未受支持的 `AW_PORT`
- **THEN** Java 仍使用 5810，通过握手通知桌面壳，并由该端口派生内嵌事件 API 地址

### Requirement: SPEC-TOML-RENAME-002 已移除名称拒绝与手动更新

启动解析、raw/结构化配置保存、Agent 配置写入及使用配置文本的连接测试 SHALL 检查 SPEC-TOML-RENAME-001 列明的旧键与旧环境变量。只要这些旧名称显式存在，即使值为空、被 TOML 遮蔽或与新名称同时出现，系统 MUST 拒绝该次配置解析或提交，并指出旧名称、对应新名称和手动修改/移除要求；MUST NOT 读取旧值作为有效配置，也 MUST NOT 自动改写输入。

启动失败 SHALL 发生在事件服务、采集器或数据目录初始化之前。raw/结构化 HTTP 配置提交与文本连接测试 SHALL 返回 400；Agent 工具 SHALL 返回明确失败。失败 MUST 保留磁盘文件和现有运行配置。诊断 SHALL 仅展示名称与来源，不包含配置值或完整配置文本。

该规则 SHALL 只针对表内已移除名称及对应结构化字段。普通未知键仍按现有未知键规则处理；旧采集功能键不再享有专用兼容规则，与普通未知键一致：加载不生效，raw 保存报告 unknownKeys，结构化保存忽略未知字段且不写入。旧 raw 开关/TTL/容量/删除键 SHALL 作为退役配置忽略，不控制合并存储，也不能触发自动删除历史。

#### Scenario: 旧目录配置阻止启动回退
- **WHEN** 启动 TOML 中仍包含 `aw.raw.dir`
- **THEN** 启动报出应改为 `events.raw.dir` 的错误，不使用默认 raw 目录启动采集，不改动配置或原始分区

#### Scenario: 新旧名称并存
- **WHEN** 用户同时提交 `aw.mode` 和 `events.mode`，或进程同时设置 `AW_MODE` 和 `EVENTS_MODE`
- **THEN** 即使两者值相同也拒绝解析，要求移除旧名称，不选择任一名称优先

#### Scenario: 被遮蔽的旧环境变量
- **WHEN** TOML 已配置 `events.collection.title.enabled=false`，启动环境仍定义 `AW_COLLECTION_CONTENT`
- **THEN** 启动拒绝并提示更新环境变量；不因新 TOML 已覆盖而忽略旧名称

#### Scenario: 结构化旧事件分组
- **WHEN** 客户端提交 `{"aw":{"mode":"embedded"}}` 或 `{"collection":{"content":false}}`
- **THEN** 返回 400 及对应新配置名称，原磁盘与运行配置不变

#### Scenario: 旧名称仅出现在注释中
- **WHEN** 合法 TOML 的注释中包含 `aw.mode`，但实际赋值全部使用新名称且环境干净
- **THEN** 允许保存和解析，raw 往返保留原注释

#### Scenario: 已移除采集功能仍被忽略
- **WHEN** 旧配置包含 `aw.ocr.engine` 或 `aw.audio.enabled`，但没有本次改名表中的旧键
- **THEN** 不因这些键触发本次改名错误；加载不生效，raw 保存将它们列为 unknownKeys，结构化保存忽略相应未知字段且不写入

#### Scenario: 未支持的永久层关闭配置
- **WHEN** 用户提交 `aw.raw.enabled=false` 或 `events.raw.enabled=false`，或在任一前缀下配置 retentionDays、maxPartitions、autoDelete
- **THEN** 系统忽略这些退役保留策略，不关闭合并记录或自动删除历史

### Requirement: SPEC-TOML-RENAME-003 标题配置结构与校验范围

标题采集 SHALL 使用 `events.collection.title.enabled` 布尔开关和 `events.collection.title.pollMs` 整数间隔；默认值分别为 true 与 500 毫秒，间隔范围及越界处理 SHALL 保持既有行为。标题采集 SHALL 继续只保存标题事实，不因改名采集正文、控件树、截图、OCR 或音频。旧 `events.raw.integrity.startupScope` SHALL 标为退役；当前事件库健康检查和旧格式迁移校验独立执行，不受该旧枚举控制。

模板、结构化生成和 raw 元数据中的赋值 SHALL 允许同时启用标题开关与轮询间隔，不产生 TOML 标量/表冲突。

#### Scenario: 标题开关与间隔共同保存
- **WHEN** 用户在 `[events.collection.title]` 表内设置 `enabled=false` 和 `pollMs=800`
- **THEN** 两项独立解析为对应新键；结构化保存后再次解析得到相同覆盖值

#### Scenario: 完整性校验全部分区
- **WHEN** 用户设置 `events.raw.integrity.startupScope='all'`
- **THEN** 该旧键不控制新格式；迁移仍校验已有输入，新库仍执行健康检查，错误 TOML 类型按通用规则拒绝

### Requirement: SPEC-CFGUI-LAYOUT-003 完整配置页签与模型表单

配置窗口 SHALL 提供模型设置、隐私、高级配置、运行数据等可键盘操作的页签（以及其它已启用功能的独立页签），MUST NOT 显示“Neo4j 同步”页签；默认打开模型设置，按需加载所选页签数据。任一编辑页存在未保存修改时，切换到其它页签 SHALL 先确认，取消保留草稿。模型表单 SHALL 按连接设置、模型与生成、测试与运行状态分组，保存及放弃操作持续可见。模型候选 SHALL 支持点选并保留手工输入；密钥显隐 SHALL 仅操作用户新输入值，不请求或展示已有密钥。页面 SHALL 保持现有凭据、定向保存及测试计费提示语义。

#### Scenario: 切换运行数据
- **WHEN** 用户在有未保存草稿的模型设置或高级配置中点击运行数据
- **THEN** 先确认放弃，取消时保留原页签与草稿；确认后才加载运行数据，不读取原文密钥到该页签

#### Scenario: 模型表单滚动
- **WHEN** 用户在窄窗口中编辑连接或生成参数并滚动
- **THEN** 保存与放弃按钮仍可见，测试结果、字段来源及可访问焦点保持可用

#### Scenario: 带草稿进入 Neo4j 同步
- **WHEN** 用户在配置窗口查看可用页签或尝试切换到已移除的 `neo4j` 视图
- **THEN** 页签栏不再提供“Neo4j 同步”入口，不挂载 Neo4j 面板且不改变当前视图与未保存草稿

#### Scenario: 配置页签按需加载
- **WHEN** 用户打开默认模型设置或切换到高级配置、运行数据
- **THEN** 仅按需加载当前选中页签数据，页面不加载 Neo4j 脚本也不请求 Neo4j 状态接口

### Requirement: SPEC-CFGUI-LAYOUT-004 运行数据分区与反馈

运行数据页 SHALL 只读展示实际运行模式、运行目录及数据目录，提供刷新和受管桌面目录打开入口；浏览器环境 SHALL 说明原生打开不可用。合并事件存储 SHALL 展示活动库、辅助文件、旧库备份、迁移临时文件的容量及合计，明确该统计不等于磁盘剩余空间。只有迁移完成且存在备份时 SHALL 显示清理操作，确认中说明无法恢复逐心跳历史或回退旧格式。清理成功 SHALL 重新读取容量，失败 SHALL 保留活动数据说明和重试入口。加载中、查询失败、无备份和非合并存储 SHALL 准确呈现，不以虚构成功或未知容量零值代替失败。

#### Scenario: 清理备份
- **WHEN** 用户确认清理当前迁移备份
- **THEN** 清理期间禁止重复提交，成功后刷新真实容量；失败显示未完成并允许重试，不报告释放成功

#### Scenario: 离开时查询仍在运行
- **WHEN** 运行数据查询尚未返回而用户切换页签或关闭配置
- **THEN** 过期响应不修改新页签或重新打开后的内容

### Requirement: SPEC-CFGUI-LAYOUT-001 高级配置工作区布局

高级配置 SHALL 将文件信息、辅助工具、原文编辑、运行信息和保存操作分区呈现。原文编辑器 SHALL 是主要内容区；保存与放弃操作及草稿状态 SHALL 位于持续可见的底部操作区。连接测试和语言选择 SHALL 作为辅助操作呈现，继续作用于当前原文草稿。运行信息 SHALL 提供简明状态摘要和按需展开的来源明细，异常、待重启及旧版本任务提示 MUST NOT 仅隐藏在折叠内容内。

#### Scenario: 编辑较长配置
- **WHEN** 用户进入高级配置并滚动较长的配置文本
- **THEN** 文件信息与编辑区层级明确，保存、放弃和草稿状态仍可见，不必滚回编辑区顶部才能保存

#### Scenario: 保存后核对运行结果
- **WHEN** 保存成功但仍存在待重启组件、不可用组件或使用旧版本的任务
- **THEN** 保存结果靠近操作区呈现，运行信息区明确展示对应状态；来源明细可以展开而不遮挡保存操作

### Requirement: SPEC-CFGUI-LAYOUT-002 小窗口与可访问性

高级配置 SHALL 在窄窗口和低高度窗口内保持编辑器及主要操作可达，工具自动换行或纵向排列，长路径和错误文本 MUST NOT 撑宽整个弹窗。原文长行 SHALL 在编辑器内部滚动。编辑器 SHALL 具有可访问名称，辅助操作、折叠明细和保存操作 SHALL 可用键盘访问且具有可见焦点。

#### Scenario: 小窗口编辑
- **WHEN** 在 800×600 或 390×700 CSS 像素视口中打开高级配置
- **THEN** 弹窗保持在视口内，编辑区仍可操作，底部按钮不重叠、不被裁切，页面不会因长路径或原文长行产生整体横向滚动

#### Scenario: 键盘操作与长错误
- **WHEN** 用户通过键盘编辑并收到较长的校验错误
- **THEN** 编辑器名称可被辅助技术识别，完整错误可阅读，焦点可见，用户仍可到达保存与放弃操作

### Requirement: SPEC-CFG-OUTPUT-001 输出上限退役兼容

系统 SHALL 停用 llm.max-tokens 及 LLM_MAX_TOKENS，配置模板、有效配置、热更新策略、模型设置与 Agent 配置工具 MUST NOT 将其作为可用选项。合法 TOML 原文中的旧键 SHALL 保留但不参与解析或模型版本比较，其值不因数字范围或旧类型规则阻止正常配置保存。模型设置 API MUST 拒绝 maxTokens 的显式更新或恢复继承请求。其它预算、用量计量、迭代次数、输入压缩、超时及响应大小限制 SHALL 保持原有语义。

#### Scenario: 旧配置升级
- **WHEN** 旧 TOML 含正值、零、负值或字符串形式的 llm.max-tokens，或环境设置 LLM_MAX_TOKENS
- **THEN** 新程序忽略旧值，不发送输出上限，不因该退役值拒绝合法配置，raw 原文仍保留旧行

#### Scenario: 仅改变退役键
- **WHEN** 用户通过 raw 保存仅改变或删除 llm.max-tokens
- **THEN** 不重建 LLM 资源、不报告该键需重启，正常调用依旧不发送输出上限

### Requirement: SPEC-CFG-CGAUTH-001 OAuth 凭据与 Embedding 隔离
配置 SHALL 仅保存 llm.provider、llm.chatgpt-account、llm.chatgpt-model 等非敏感选择，OAuth token 和客户端秘密 MUST NOT 写入 TOML、配置导出、Agent 配置工具或普通有效配置响应。provider 缺省 SHALL 为 api-key；不支持的 provider 或错误字段类型 MUST 被明确拒绝。Embedding SHALL 继续使用独立的有效 API Key 配置，MUST NOT 继承 ChatGPT OAuth token 或把 OAuth 请求发往 Embedding 服务；切换 ChatGPT 不得自动启用 Embedding。

#### Scenario: 导出或读取配置
- **WHEN** 已登录 ChatGPT 后用户读取 TOML 或通过 Agent 查询配置
- **THEN** 只可见非敏感认证方式、账户与模型选择，响应不包含 OAuth token 或客户端秘密

#### Scenario: 使用 ChatGPT 并启用 Embedding
- **WHEN** 当前对话连接选择 ChatGPT 且用户原先启用了 Embedding
- **THEN** Embedding 继续依照自身 API Key 解析和运行策略执行，绝不使用 ChatGPT OAuth 凭据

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

### Requirement: SPEC-TOML-PRIV-001 应用排除配置与热生效
系统 SHALL 支持 `events.collection.excludeApps` 字符串键，默认空，表示前台时完全不采集的应用；`wiki.privacy.excludeApps` 与 `wiki.privacy.excludeSites` SHALL 保持原键名，语义为对模型隐藏的应用与网站。三个键均 SHALL 接受逗号或分号分隔的列表，去除首尾空白并忽略空项，按不区分大小写比较；应用 SHALL 按可执行文件名完整匹配。

三个键 SHALL 热生效：通过隐私页签、高级配置 raw 编辑器或结构化配置接口保存成功后，系统 SHALL 立即把新值应用到采集排除和模型可见过滤，保存结果 MUST NOT 把这三个键列为需重启，有效配置中的运行值 SHALL 与保存值一致。保存失败时运行中的排除规则 MUST 保持不变。三个键 MUST NOT 加入 Agent 配置工具的可写范围。配置说明 SHALL 分别描述“不采集”与“对模型隐藏”，并说明不采集的应用同样对模型隐藏。

#### Scenario: raw 编辑器保存采集排除
- **WHEN** 用户在高级配置的 `[events.collection]` 表中设置 `excludeApps = "PotPlayerMini64.exe; PotPlayerMini.exe"` 并保存
- **THEN** 保存成功，结果不报告需重启，有效配置的运行值为该列表，采集按新列表生效

#### Scenario: 保存失败不改变运行规则
- **WHEN** 同一次保存包含其他非法配置导致整体校验失败
- **THEN** 配置文件与运行中的排除规则均保持原值

#### Scenario: Agent 尝试修改排除列表
- **WHEN** Agent 配置工具尝试设置 `events.collection.excludeApps` 或 `wiki.privacy.excludeApps`
- **THEN** 工具拒绝该键，不写入配置、不报告成功

### Requirement: SPEC-CFGUI-PRIV-001 隐私设置页签
配置弹窗 SHALL 提供“隐私”页签，以一张应用清单管理应用隐私。每个应用 SHALL 恰好出现一次，并通过模式下拉在“不采集”与“仅对模型隐藏”之间选择，可单独移除；保存时“不采集”的应用写入 `events.collection.excludeApps`，“仅对模型隐藏”的应用写入 `wiki.privacy.excludeApps`。加载时同一应用同时出现在两个键中 SHALL 显示为“不采集”。

添加应用 SHALL 使用可搜索下拉：候选为近 30 天窗口活动中出现过的应用，按扣除前的累计时长降序，最多 100 个，已在清单中的应用不重复列出；用户 SHALL 也能输入不在候选中的可执行文件名。候选读取失败或为空时 SHALL 仍允许手动输入并提示原因。页签 SHALL 提供排除网站的手动添加与移除。

保存 SHALL 一次提交全部应用与网站，成功后提示已生效且无需重启；失败时 SHALL 保留用户编辑并显示错误。存在未保存修改时切换页签或关闭弹窗 SHALL 沿用既有的放弃确认。页签文案 SHALL 支持中英文，并说明“不采集”期间不留本地记录、已生成摘要与会话中模型已看到的内容不会被追溯修改。

#### Scenario: 从下拉添加并设为不采集
- **WHEN** 用户在隐私页签的下拉中搜索 `potplayer`，选择 `PotPlayerMini64.exe`，模式选“不采集”并保存
- **THEN** `events.collection.excludeApps` 包含该应用，页签提示已生效，该应用不再出现在添加下拉的候选中

#### Scenario: 切换模式
- **WHEN** 清单中 `PotPlayerMini64.exe` 为“不采集”，用户改为“仅对模型隐藏”并保存
- **THEN** 该应用从 `events.collection.excludeApps` 移除并写入 `wiki.privacy.excludeApps`，不需要重启即恢复本地采集

#### Scenario: 手动输入未出现过的应用
- **WHEN** 候选中没有目标应用，用户输入 `vlc.exe` 并添加
- **THEN** 清单新增该应用，默认模式为“仅对模型隐藏”，保存后按所选模式生效

#### Scenario: 未保存时离开
- **WHEN** 用户修改了清单但未保存就切换到其他配置页签
- **THEN** 系统先请求确认放弃修改，取消后保留当前编辑

### Requirement: SPEC-CFG-INTEGRATIONS-001 独立版本化连接配置
新增外部 MCP 和邮箱元数据 SHALL 保存于运行根的 `data/config/integrations.json`，与现有 `config.toml` 各有唯一职责，不通过普通点分键读写复杂对象。文件 SHALL 含明确格式版本和保存 revision；未知版本、损坏、非法类型、重复 ID 或过期 revision MUST 拒绝保存且保留原文件。缺失文件 SHALL 等价没有新连接，不自动创建或联网。

#### Scenario: 并发编辑同一连接
- **WHEN** 两个界面基于同一 revision 修改连接，后一个在新版本发布后保存
- **THEN** 后一个收到冲突并保留草稿，不覆盖较新的账户或权限设置

#### Scenario: 未知文件版本
- **WHEN** 已有连接文件采用当前版本无法理解的 schemaVersion
- **THEN** 保留文件并禁用新连接配置写入，不重置成空文件或部分导入

### Requirement: SPEC-CFG-INTEGRATIONS-002 秘密与兼容配置隔离
连接文件及导出 SHALL 只含公共配置和受控凭据引用，不含授权码、Bearer 秘密或任意系统保险库访问路径。导入 SHALL 清除原机器凭据引用和授权结果并默认关闭。旧 `websearch.*` 与 `WEBSEARCH_*` 配置 SHALL 退役，不作为有效配置、凭据或新连接来源；旧 `legacy-websearch` 身份不得重新注册，历史批准不得授权新连接。普通 TOML 保存不得覆盖连接文件或秘密。

#### Scenario: 配置备份在新电脑恢复
- **WHEN** 用户导入导出的邮箱/MCP 配置
- **THEN** 元数据作为关闭的草稿恢复，需要重新配置凭据、核对目标和批准工具，不继承原机器授权

#### Scenario: 保存高级 TOML
- **WHEN** 用户通过高级配置或模型设置保存无关 TOML 修改
- **THEN** 不重写连接 JSON，不删除邮箱账户或系统保险库项

#### Scenario: 旧搜索配置残留
- **WHEN** 旧 TOML 中保留 `websearch.*` 三键或进程仍继承旧搜索环境变量
- **THEN** 不读取为有效连接、不写入连接文件、不尝试传输旧凭据，也不为旧键报告重启要求

### Requirement: SPEC-CFG-INTEGRATIONS-003 草稿和真实生效状态
“连接与工具” SHALL 作为配置弹窗内的独立设置视图原地挂载（包含本机 MCP 客户端接入、邮箱写操作审批及外部 MCP / 邮箱连接管理），点击该页签 MUST NOT 关闭配置弹窗或跳转到顶栏其他页面；默认打开模型设置的既有行为不变。各视图的脏态、保存中阻断、关闭确认、轮询停止与迟到响应 SHALL 独立处理。连接保存 SHALL 返回实际 revision、启用/认证/批准状态及应用阶段；工具目录变更在下一轮生效而撤权在下一次发送前生效，不能把保存成功或诊断成功解释为全部运行实例已切换。

#### Scenario: 在配置弹窗内切换至连接与工具
- **WHEN** 用户打开配置弹窗并点击“连接与工具”页签
- **THEN** 配置弹窗保持打开，页签激活态切换到“连接与工具”并在弹窗内容区加载完整连接与 MCP 管理视图，不关闭弹窗也不切换主导航页面

#### Scenario: 从未保存的邮箱表单切换
- **WHEN** 用户在“连接与工具”中的邮箱、外部 MCP、本机 MCP 策略或 SMTP 表单存在未保存内容时切换到模型设置、高级配置或尝试关闭配置弹窗
- **THEN** 先确认放弃，取消则保留原视图与草稿；确认后销毁当前视图并停止轮询，再加载目标视图或关闭弹窗，不自动保存秘密或连接

#### Scenario: 旧回答尚未完成
- **WHEN** 用户保存新的已批准工具目录而旧回答仍在执行
- **THEN** 界面说明新轮次采用新目录，旧轮次保留定义但仍受即时撤权检查

### Requirement: SPEC-CFG-MAIL-FOLDERS-001 统一默认与显式范围
新建邮箱表单 SHALL 固定使用全部文件夹，包含未来新增目录；正文默认关闭，账户明确确认前保持未启用。新 UI MUST 只接受、保存和启用 `folderScope: all`，不自动迁移或隐藏旧指定范围。不支持的范围 MUST 明确拒绝，不得显示全部但实际保存指定名单。底层独立配置校验与导入安全不变。

#### Scenario: 创建新账户
- **WHEN** 用户添加邮箱
- **THEN** 使用动态全部范围，无目录选择控件；正文关闭且未启用

#### Scenario: 不支持的旧范围
- **WHEN** 新 UI 加载指定或缺失范围的邮箱配置
- **THEN** 明确拒绝该配置，不迁移为全部、不修改原配置

### Requirement: SPEC-CFG-MAIL-ACTIVATION-001 明确操作替代三个邮箱开关
邮箱表单 MUST NOT 显示“读取范围及模型处理授权”“后续轮次启用”“保存到本机系统凭据库”三个勾选项或同类开关。系统 SHALL 用明确的保存/启用按钮和一次操作确认承载知情授权，确认内容包含账户、当前/未来目录范围、正文许可、实际配置的模型目标、系统安全持久化和会话留存。普通保存 SHALL 只修改元数据，不能借提交隐藏启用/披露字段绕过确认；只有专用确认操作可赋予新启用状态。正文选择 SHALL 保留，外部 MCP 的控件和默认存储规则 SHALL 不受此邮箱 UI 改动影响。

#### Scenario: 保存元数据与确认启用
- **WHEN** 用户保存邮箱元数据后输入授权码并点击加密保存启用
- **THEN** 显示完整确认；取消不提交秘密或启用请求，确认后系统安全持久化成功才启用；成功后默认启用而无需额外开关，结果不冒称已完成服务商连接测试；不自动触发目录发现

#### Scenario: 复用匹配的系统凭据
- **WHEN** 用户重新启用未改变账户目标的邮箱且没有输入新授权码
- **THEN** 只允许复用匹配且可读取的已持久化安全凭据；没有匹配凭据时要求输入，不降级到仅会话存储

#### Scenario: 重复点击、保存失败与关闭
- **WHEN** 用户重复点击、取消确认、关闭表单或请求返回错误/迟到结果
- **THEN** 不重复保存凭据或启用，失败不覆盖用户草稿且不声称已保存，晚到结果不能改写另一账户或重开已关闭界面

#### Scenario: 撤销权限仍可见
- **WHEN** 用户查看已启用邮箱的设置
- **THEN** 保留清晰的启用状态及断开操作，断开停止读取并清理凭据，同时说明不会撤回已发送内容或删除已存聊天

### Requirement: SPEC-CFG-INTEGRATIONS-004 明确删除与草稿隔离
连接页 SHALL 提供“删除连接”，确认说明对象和影响。未保存连接 SHALL 仅从当前草稿删除；已保存连接 SHALL 通过定向删除提交，不自动保存其它草稿。成功后 SHALL 保留其它连接的未保存编辑；取消、冲突或失败 SHALL 不丢弃草稿。删除结果不明时 MUST 提示重新读取状态，在核实前禁止重复写入且不宣称成功；重新加载丢弃草稿 SHALL 再明确确认。

#### Scenario: 删除多个空草稿中的一个
- **WHEN** 用户确认删除所选新建空白条目
- **THEN** 仅移除该草稿，不发删除或保存请求，其它空草稿和已保存连接仍保留

#### Scenario: 删除时其它连接有编辑
- **WHEN** 用户确认删除已保存连接而另一个连接存在未保存编辑
- **THEN** 仅提交所选连接的删除，另一个连接的草稿仍未保存且不丢失

#### Scenario: 删除响应丢失
- **WHEN** 删除请求返回结果无法确认是否提交
- **THEN** 保留草稿并显示状态待确认，用户读取当前保存状态之前不重试删除或覆盖配置

### Requirement: SPEC-CFG-INTEGRATIONS-005 可访问工具弹窗
MCP 连接 SHALL 有明确的“查看 MCP 接口”入口。弹窗 SHALL 有可访问名称、连接身份、目录状态、关闭按钮和中文/英文文案，支持键盘进入、焦点限制、Escape 关闭及焦点返回；长 schema 和窄屏 SHALL 可滚动。远端名称和描述 MUST 作为文本显示，不执行 HTML。

#### Scenario: 键盘查看接口
- **WHEN** 用户通过键盘打开弹窗、浏览内容并按 Escape
- **THEN** 弹窗关闭且焦点回到触发入口，背景不可在弹窗打开时误操作

#### Scenario: 远端描述含 HTML
- **WHEN** MCP 名称、描述或 schema 包含 HTML 片段
- **THEN** 显示原始文本，不执行脚本或加载远端资源

### Requirement: SPEC-CFG-INTEGRATIONS-006 独立观测设置与准确状态
Langfuse SHALL 位于开发者功能，独立于 MCP 连接，提供自定义地址、项目、只写秘密、采样、元数据/分范围内容选择及保存/启用/合成测试/停用/凭据清理入口。中英文说明 SHALL 展示真实接收方、类别及来源、授权期限、图片未支持、保险库可用性和远端保留风险，说明内容可能省略及授权期限，并分别显示未启用、已启用、失败/丢弃及清理待处理。显示开发者设置、保存或测试 MUST NOT 自动授权持续内容发送。

#### Scenario: 仅保存观测配置
- **WHEN** 用户完成地址与凭据设置但未明确启用
- **THEN** 配置状态显示未启用，不产生业务观测上传，也不把测试成功作为自动启用

#### Scenario: 查看本地观测失败
- **WHEN** Langfuse 断开或认证失效
- **THEN** 界面显示安全的错误分类和丢弃计数，不显示秘密、正文或异常原文，聊天仍可继续

### Requirement: SPEC-CFG-MAIL-PICKER-001 固定全部范围的简洁设置
邮箱配置页 MUST NOT 展示范围选择、目录搜索、加载、刷新、全选、清空和复选列表；SHALL 以简短说明告知读取全部文件夹，包括以后新增目录。打开、保存或启用配置 MUST NOT 自动发起目录发现。按需邮件工具读取及独立连接测试保持原权限和安全预算。

#### Scenario: 配置邮箱
- **WHEN** 用户打开邮箱设置、保存或确认启用
- **THEN** 固定全部范围，无目录选择器，也不因这些操作自动列举目录；正文与模型授权仍独立

### Requirement: SPEC-TOML-KNOWLEDGE-001 知识界面显示配置与热生效
系统 SHALL 支持布尔配置项 `desktop.knowledge.enabled`，默认值为 `false`，环境变量兜底为 `DESKTOP_KNOWLEDGE_ENABLED`；配置模板 SHALL 提供中英文注释说明。该键 SHALL 同时支持 `config.toml` 原文编辑、结构化配置接口（`desktop.knowledgeEnabled` / `desktop.knowledge.enabled`）以及 Agent 配置工具读取与更新。

`desktop.knowledge.enabled` SHALL 热生效：通过任一受支持的配置保存入口持久化成功后，系统 SHALL 立即更新内存中的界面可见状态及有效配置运行值，MUST NOT 将该键列为需重启；校验或写盘失败时 MUST 保持原有运行状态不变。`GET /desktop/status` SHALL 在 `ui.knowledgeEnabled` 中返回当前生效的布尔值。

配置弹窗的「高级配置」工具栏 SHALL 提供「显示知识界面」复选框开关，与当前 TOML 编辑草稿保持同步，仅定向修改该布尔键并保留注释与其他未保存改动；当 TOML 存在语法冲突或无法无损编辑时，该开关 SHALL 禁用并提示在文本编辑器中修改。保存成功后页面 SHALL 立即刷新状态并同步顶部导航栏可见性。

#### Scenario: 默认配置与环境变量兜底
- **WHEN** `config.toml` 未设置 `desktop.knowledge.enabled`
- **THEN** 无环境变量时有效值为 `false`；设置 `DESKTOP_KNOWLEDGE_ENABLED=true` 时有效值为 `true`，且显式 TOML 值优先于环境变量

#### Scenario: 热生效保存与失败回滚
- **WHEN** 用户通过高级配置或结构化接口保存 `desktop.knowledge.enabled = true`
- **THEN** 保存结果不将该键列为需重启，有效配置运行值与 `GET /desktop/status` 的 `ui.knowledgeEnabled` 立即变为 `true`；若同次提交因非法配置或写盘失败被拒绝，原有运行值保持不变

#### Scenario: 高级配置开关双向同步与安全降级
- **WHEN** 用户在高级配置勾选「显示知识界面」并保存，或在编辑器中输入存在冲突的 TOML
- **THEN** 勾选仅更新草稿中的 `desktop.knowledge.enabled` 并保留原注释与其他未保存修改，保存后顶部「知识」页签立即出现；存在语法或结构冲突时复选框自动禁用并给出提示
