# 桌面会话页规格

## Purpose

定义桌面会话页的导航、会话缓存、消息发送与流式响应、取消和重试、业务上下文、建议任务、长期记忆入口及可访问性行为；持久化和 REST 细节由 chat-sessions 能力约束。

## Requirements

### Requirement: SPEC-CHAT-TAB-001 导航入口
桌面顶部导航 SHALL 同时保留 Agent、会话和配置入口；会话页 MUST NOT 取代 Agent 首页。从 Agent
摘要、时间线或建议入口进入会话页时，系统 MAY 携带本轮业务上下文和预填问题。

#### Scenario: 从主导航进入会话
- **WHEN** 用户选择“会话”入口
- **THEN** 桌面切换到会话页，并保留其它顶级入口

#### Scenario: 从 Agent 上下文进入
- **WHEN** 用户从摘要、时间线或建议操作选择继续追问
- **THEN** 会话页收到相应业务上下文和可编辑草稿

### Requirement: SPEC-CHAT-TAB-002 会话页布局与降级消息面
会话页 SHALL 提供会话列表、主消息区和可选上下文或记忆区域。列表 SHALL 支持新建、选择、重命名、
删除、搜索和继续加载；主消息区 SHALL 优先使用增强消息组件，并在组件未升级、超时或内部消息面不可用
时切换到原生 fallback。窄窗口 MUST 保持主要操作可用，独立区域 SHALL 可滚动且不得造成不可操作的
横向溢出。

#### Scenario: 增强消息组件可用
- **WHEN** 消息组件正常升级并完成渲染
- **THEN** 会话页使用该消息面显示 canonical 消息，并提供与 fallback 一致的一体式 composer

#### Scenario: 消息组件不可用
- **WHEN** 消息组件未在等待期内升级或内部消息面不可用
- **THEN** 页面在 2 秒内启用原生 fallback，持久化和 API 语义保持不变

#### Scenario: 窄窗口
- **WHEN** 页面宽度接近最小桌面窗口
- **THEN** 面板折叠或纵向重排，列表、composer 和主要按钮仍可操作

### Requirement: SPEC-CHAT-TAB-003 创建与激活
新会话 SHALL 通过后端创建，并且会话 ID、时间戳和初始字段 MUST 使用服务端返回值；前端 MUST NOT
预生成会话或消息 ID。激活会话 SHALL 持久化后端 active 指针，刷新或重启后 SHALL 从后端恢复。
从上下文入口发送首条消息且没有现有会话时，前端 SHALL 先创建会话再发送。

#### Scenario: 创建新会话
- **WHEN** 用户创建新会话
- **THEN** 前端调用后端创建接口，并使用返回的 server-owned 会话数据激活该会话

#### Scenario: 恢复 active 会话
- **WHEN** 页面初始化且后端保存了 active session
- **THEN** 前端恢复该会话；若其不在首屏列表，则单独读取而不改写后端指针

#### Scenario: 上下文入口首次发送
- **WHEN** 用户从业务上下文入口确认发送且当前没有会话
- **THEN** 前端先创建并激活会话，再执行消息追加与模型请求

### Requirement: SPEC-CHAT-TAB-004 列表、搜索与正文懒加载
初始列表 SHALL 请求最多 50 条会话元数据，并按后端顺序显示；继续加载 SHALL 由稳定 cursor 和
`hasMore` 驱动。搜索 SHALL 把查询交给后端，不在前端扫描全部正文。列表缓存 MUST 只把元数据视为
已加载；选中会话后 SHALL 懒加载完整消息。并发列表、搜索、分页、正文读取和 mutation 响应 MUST
通过 request generation、mutation generation 与当前会话 ID 丢弃陈旧结果。

#### Scenario: 初始元数据列表
- **WHEN** 会话页首次加载
- **THEN** 前端请求首批元数据，不为每个列表项预先加载完整消息

#### Scenario: 选择未加载会话
- **WHEN** 用户选择只有元数据缓存的会话
- **THEN** 页面立即显示加载状态，并单独请求该会话的完整正文

#### Scenario: 搜索与分页响应乱序
- **WHEN** 旧查询或旧 cursor 响应晚于新查询、mutation 或会话选择返回
- **THEN** 前端丢弃陈旧响应，不覆盖当前列表或活动会话

#### Scenario: 删除冲突或失败
- **WHEN** 用户确认删除但后端返回 409 或其它失败
- **THEN** 前端保留当前缓存和会话，不伪造成功删除

### Requirement: SPEC-CHAT-TAB-005 新消息发送、流与取消顺序
新消息发送 SHALL 先确认 active 会话和正文可用，再由后端原子追加 server-owned user 与 pending
assistant，然后使用返回的 session/user ID 和业务 context 发起模型流。delta MUST 只显示在发起请求的
会话；完成后 SHALL 用后端 canonical message 更新原 pending，不追加第二条 assistant。若 terminal
文本为空但已有非空 delta，后端 SHALL 先把累计 delta 安全写回同一 turn，再作为 canonical 结果；
无法安全写回或 result/delta 都为空时发送 MUST 失败。同一前端时刻只允许一个发送流程。

#### Scenario: 正常流式发送
- **WHEN** user 与 pending 已持久化且模型持续产生文本 delta
- **THEN** delta 只显示在所属会话，完成后原 pending 被 canonical assistant 替换

#### Scenario: 发送期间切换会话
- **WHEN** 用户在流式响应期间切换到其他会话
- **THEN** 请求仍属于原 session，delta 不写入新活动会话

#### Scenario: 只有 delta 没有 terminal 文本
- **WHEN** 模型流产生非空 delta，但 terminal result 为空
- **THEN** 后端将累计 delta 原子写回同一 AgentState turn 后返回 canonical 结果；写回失败则返回错误

#### Scenario: 用户停止生成
- **WHEN** 用户点击停止按钮
- **THEN** 前端请求取消当前会话执行，并终止本地流读取；取消请求失败或超时不阻止本地终止

### Requirement: SPEC-CHAT-TAB-006 有界业务上下文
聊天请求 context MAY 包含来源、时间范围、时间线条目、建议任务和用户选择的记忆信息。后端 SHALL
限制 JSON 深度、节点数、容器宽度和字节数，并在超限时保留可识别字段的有界投影。context MUST NOT
包含 API key、完整配置或 UI transcript；本轮 context SHALL 通过运行时上下文临时注入，不写入
持久 user 消息正文。

#### Scenario: 合法上下文
- **WHEN** 用户从时间线或建议入口发送带来源和时间范围的问题
- **THEN** 模型收到有界业务上下文，而持久 user message 只保存用户输入与规范化 contextSnapshot

#### Scenario: 超限或敏感上下文
- **WHEN** context 过深、过宽、过大或包含敏感配置字段
- **THEN** 后端拒绝或规范化不安全部分，不把完整配置或密钥注入模型

### Requirement: SPEC-CHAT-TAB-007 跨入口联动
Agent 页“继续追问”等入口 SHALL 切换到会话页、设置本轮 context 并聚焦 composer。入口提供的预填
问题 SHALL 只成为草稿，MUST NOT 在用户确认前自动发送。同一次入口操作 MUST NOT 同时打开 legacy
drawer 和会话页。

#### Scenario: 预填追问
- **WHEN** 上下文入口提供预填问题
- **THEN** 会话页显示可编辑草稿并聚焦输入框，等待用户确认发送

### Requirement: SPEC-CHAT-TAB-008 建议任务操作
assistant 消息中的 `suggestedTasks` SHALL 由服务端规范化并持久化。消息 action 或 fallback 按钮 MAY
把单项建议转换为任务；创建成功后 SHALL 禁用或标记该操作。渲染 MUST 使用服务端消息 ID、规范化
任务和本地转义模板，MUST NOT 执行模型提供的任意 HTML。

#### Scenario: 创建建议任务
- **WHEN** 用户选择 assistant 消息中的一项建议并且任务创建成功
- **THEN** 对应 action 被标记为已处理，重复点击不会再次创建同一操作

#### Scenario: 不可信模型标记
- **WHEN** suggested task 文本包含 HTML 或脚本片段
- **THEN** 页面按文本或本地转义模板渲染，不执行模型标记

### Requirement: SPEC-CHAT-TAB-009 上下文与长期记忆入口
上下文区域 SHALL 显示本轮来源、时间范围和用户选择的信息，MUST NOT 回显配置敏感值。会话 SHALL
提供记忆策略及候选管理入口，并遵循长期记忆能力的确认和安全规则。删除会话 MUST NOT 隐式删除已独立
保存的长期记忆。

#### Scenario: 查看本轮上下文
- **WHEN** 当前请求来自时间线、建议或记忆入口
- **THEN** 页面显示有界来源摘要和时间范围，不显示密钥或完整配置

#### Scenario: 删除会话
- **WHEN** 用户删除一个已有独立长期记忆的会话
- **THEN** 会话及其模型状态按删除流程处理，独立长期记忆继续保留

### Requirement: SPEC-CHAT-TAB-010 LLM 不可用时的降级
状态接口显示 LLM 未配置或不可用时，页面 SHALL 禁用发送并提供可操作提示；会话浏览、搜索、删除和
记忆管理 SHALL 继续可用。页面 MUST NOT 因模型不可用永久 loading 或静默丢弃输入。

#### Scenario: LLM 不可用
- **WHEN** 桌面状态报告模型未配置或不可用
- **THEN** composer 发送被禁用并显示配置提示，其它本地会话操作仍可使用

### Requirement: SPEC-CHAT-TAB-011 失败、重试与 pending 恢复
持久化前失败时，页面 SHALL 保留输入草稿且不伪造消息。user/pending 已持久化后失败时，原 pending
SHALL 更新为 error；重试 MUST 复用原 session/user/pending/context ID，不追加重复 user turn。空或
非字符串成功响应、502、SSE error、网络或解析中断均 SHALL 保留重试入口，不得写成功占位文本。
刷新后只允许恢复最新未完成 turn；若 AgentState 已有 terminal 回复，系统 SHALL 返回既有结果而不再次
调用模型。busy SHALL 返回 409。sent PUT 与确认 GET 均失败时，页面 SHALL 进入 reconciliation-required，
并在 canonical GET 成功前冻结新发送。

#### Scenario: 持久化前失败
- **WHEN** user/pending 追加失败
- **THEN** 输入保留为草稿，页面不创建本地成功消息

#### Scenario: 已持久化 turn 失败
- **WHEN** user/pending 已保存但模型、网络或 canonical 更新失败
- **THEN** 原 pending 转为 error，重试仍使用原 turn ID

#### Scenario: 重载 pending 且已有 terminal
- **WHEN** 页面恢复 pending，但 AgentState 已保存同一 user turn 的 terminal assistant
- **THEN** 后端返回既有结果，不再次调用模型或工具

#### Scenario: reconciliation required
- **WHEN** terminal assistant 的 sent 更新和后续 canonical GET 都失败
- **THEN** 页面冻结该会话的新发送，直到 canonical GET 成功

### Requirement: SPEC-CHAT-TAB-012 键盘、焦点与内容安全
桌面 composer SHALL 使用 Enter 发送、Shift+Enter 换行，并在输入法组合期间忽略 Enter 发送。进入
会话页或从上下文入口进入后 SHALL 聚焦 composer。交互按钮 MUST 可键盘操作并具有可读标签；
disabled/loading/error MUST NOT 只依赖颜色表达。用户和模型纯文本 SHALL 按文本节点或关闭 raw HTML
的 Markdown 渲染；结构化 HTML 只能由本地转义模板生成。

#### Scenario: 键盘发送与输入法
- **WHEN** 用户按 Enter、Shift+Enter 或在输入法组合期间按 Enter
- **THEN** 页面分别发送、插入换行或保持输入，不误发送组合文本

#### Scenario: 模型文本包含 HTML
- **WHEN** 模型文本包含 HTML 标签或事件属性
- **THEN** 消息面不执行 raw HTML，结构化操作仍由本地模板生成

### Requirement: SPEC-CHAT-DOC-001 文件卡片和会话成果列表
增强消息面和原生 fallback SHALL 根据服务端文档关联，在生成文件的轮次中、对应助手回复之后显示名称、格式、大小、版本及“另存为”或“下载”操作。助手仍在生成或回答失败时，该轮次的文件卡片 SHALL 仍可显示。会话 SHALL 在主会话区域提供可展开的成果列表，以访问历史或已裁剪轮次的文件；右侧上下文区 MUST NOT 再常驻展示文档列表。处理中、失败和取消状态 SHALL 与可保存的成功成果区分。文件名和错误 SHALL 安全渲染；模型正文链接 MUST NOT 代替服务端权威数据。

#### Scenario: 切换会话和恢复
- **WHEN** 生成期间切换会话，随后返回或刷新
- **THEN** 文件状态仅更新所属会话，恢复后成功成果仍可保存，在两种消息面行为一致

#### Scenario: 生成成功后重试聊天
- **WHEN** 文件已成功但聊天回答失败，用户重试
- **THEN** 原文件卡片保持可用，同一成功请求不会出现重复卡片

#### Scenario: 文件出现在对应轮次
- **WHEN** 多轮对话分别生成文件，或同一轮次生成多个文件
- **THEN** 每个文件只在所属轮次的助手回复之后显示一次，流式回复期间可更新状态且不改变消息正文

#### Scenario: 已裁剪轮次和历史成果
- **WHEN** 用户展开会话成果列表，且文件对应轮次已不在消息流中
- **THEN** 仍可分页访问和保存这些成果，不将其错误关联到其他轮次

#### Scenario: 窄窗口和降级显示
- **WHEN** 窗口变窄或增强消息面不可用
- **THEN** 会话中的卡片仍可读、可键盘操作，长文件名不造成横向溢出，另存为或下载保持可用

### Requirement: SPEC-CHAT-DOC-002 保存反馈
用户触发保存后 SHALL 收到与实际阶段一致的反馈：原生保存成功、已取消或保存失败；浏览器仅确认已发起下载，不宣称文件已落盘。保存失败 SHALL 保留成果并允许重试，不触发模型重新生成。

#### Scenario: 取消或磁盘错误
- **WHEN** 用户取消另存为或目标目录不可写
- **THEN** 页面分别显示取消或失败，原生成文件仍可再次保存

### Requirement: SPEC-CHAT-TAB-013 居中删除确认
用户触发会话删除时，界面 SHALL 在应用视口水平、垂直中央显示带遮罩的模态确认框，阻止操作背景内容；窗口缩放或变窄时弹窗 SHALL 保持居中且文案和按钮可读可操作。弹窗 SHALL 按当前有效语言呈现标题、不可恢复的删除后果以及取消和删除按钮，删除按钮 SHALL 使用危险操作视觉样式并具有明确文字。中文标题 SHALL 为“删除会话？”，正文 SHALL 为“将删除此会话及其所有消息，无法恢复。”，按钮 SHALL 为“取消”和“删除”。

#### Scenario: 打开删除确认
- **WHEN** 用户点击任意会话的删除按钮
- **THEN** 应用视口中央显示上述弹窗，删除请求尚未发送，背景有遮罩且不可操作

#### Scenario: 窗口大小及语言
- **WHEN** 用户在窄窗口或英文界面触发会话删除并调整窗口大小
- **THEN** 弹窗持续居中，不发生按钮不可见或横向溢出，固定文案使用当前有效语言

### Requirement: SPEC-CHAT-TAB-014 删除确认的安全交互
确认框 SHALL 默认聚焦取消，提供可访问的标题和描述，Tab 和 Shift+Tab SHALL 将焦点保持在弹窗内。取消按钮和 Esc SHALL 关闭弹窗且不发送删除请求，点击遮罩 SHALL 不执行删除。只有明确激活删除按钮才 SHALL 对打开弹窗时的目标会话执行既有删除流程，一次确认 MUST NOT 重复提交。关闭时 SHALL 将焦点恢复到仍存在的触发按钮；该按钮失效时 SHALL 转移至会话列表中的合理可操作入口。删除失败 SHALL 继续遵循既有失败反馈和缓存保留契约。

#### Scenario: 取消和键盘操作
- **WHEN** 弹窗打开后用户按 Tab、Shift+Tab、Esc 或激活取消按钮
- **THEN** 焦点仅在弹窗内移动，取消后恢复焦点，不发送删除请求

#### Scenario: 确认删除
- **WHEN** 用户明确激活删除按钮，包括快速重复点击
- **THEN** 仅对该弹窗绑定的目标会话发送一次删除请求，并按既有成功或失败流程更新界面

#### Scenario: 默认 Enter
- **WHEN** 弹窗打开且默认取消按钮保持焦点，用户按 Enter
- **THEN** 弹窗按取消关闭，会话保持不变

### Requirement: SPEC-CHAT-REPAIR-001 修复会话绑定与多轮连续性
对话修复入口 SHALL 创建或恢复绑定一个目标的专用会话，显示时段和失败原因并预填可编辑问题；用户发送前 MUST NOT 自动发起模型请求。绑定 SHALL 在多轮对话、刷新和重启后保持，切换普通会话后不得沿用另一个会话的修复权限。正在发送时的重复入口 SHALL 遵循现有单发送约束，不丢弃输入。会话可继续解释与纠正，保存资格由服务端目标及草稿状态决定。

#### Scenario: 进入与继续修订
- **WHEN** 用户点击失败小时的对话修复并连续发送修改意见
- **THEN** 会话明确展示该小时，后续轮次沿用同一草稿而不漂移至最近活动或整天

#### Scenario: 切换目标
- **WHEN** 用户切换到其他失败时段或普通会话
- **THEN** 各会话独立保留输入和草稿，旧响应不能改变新会话的目标

### Requirement: SPEC-CHAT-REPAIR-002 修订卡片与保存反馈
增强消息面和原生 fallback SHALL 根据服务端草稿数据展示修订卡片，包含目标、修订摘要、任务片段、可追溯引用、待确认用户陈述、校验结果及“保存修订”和本地编辑入口。模型自行输出 HTML 或“已保存”文字 MUST NOT 创建权威操作或改变状态。无效草稿不得保存；保存中防止重复操作，成功显示实际版本，失败保留输入，版本冲突提供读取最新状态的操作。中英文文案和窄窗口交互 SHALL 可用。

#### Scenario: 字段校验失败
- **WHEN** 服务端报告任务描述仍含无依据断言
- **THEN** 卡片指出字段和可读原因，保留草稿供继续对话或本地修改，保存不可用

#### Scenario: 模型不可用或预算阻断
- **WHEN** 修复会话不能生成新的候选
- **THEN** 卡片仍可查看、编辑并本地校验；不得把不可生成误报成无法读取或无法保存已有有效修订

#### Scenario: 两种消息面
- **WHEN** 增强组件不可用或用户刷新会话
- **THEN** fallback 和恢复后的卡片使用相同服务端草稿及保存语义

### Requirement: SPEC-CHAT-TAB-015 一体式自适应输入区
增强消息面和原生 fallback SHALL 在主会话区域底部提供一个一体式输入区，含多行文本、待发图片预览、添加图片和发送/停止操作。空草稿 SHALL 显示约 2～3 行文本空间；文本增加 SHALL 自动增高，达到有界高度后仅文本区内部滚动，清空后恢复初始高度。消息列表 SHALL 独立滚动，输入区不得遮挡最后一条消息或随消息滚出视口。

#### Scenario: 长消息与清空
- **WHEN** 用户输入或粘贴多行文本、继续输入超过高度上限，然后成功发送或手动清空
- **THEN** 文本区依次增高、内部滚动、恢复初始高度，光标仍可见，未发送时不丢失文本

#### Scenario: 窄窗口和主题
- **WHEN** 用户在支持的最小桌面窗口或浅色、深色主题下输入长文本并添加多张图片
- **THEN** 输入、图片移除与发送/停止保持可见可操作，无横向溢出，消息区仍有可用空间

#### Scenario: 消息面降级
- **WHEN** 增强消息面失效并切换到 fallback
- **THEN** 当前会话文字和图片草稿保持，只有一个可操作输入区，不重复发送或重复绑定操作

### Requirement: SPEC-CHAT-TAB-016 输入区动作与状态反馈
输入区 SHALL 只有一个主发送动作；无非空文字且无有效图片时禁用发送，有有效图片时允许仅发图片。图片校验、上传或消息追加期间 SHALL 展示准备状态并阻止重复提交，模型生成期间 SHALL 显示可操作的停止动作。模型不可用、会话未就绪或待协调状态 SHALL 禁止新发送并给出原因，停止已有生成不得因新发送不可用而失效。失败 SHALL 遵循既有草稿保留或原轮次重试契约，不伪造成功。

#### Scenario: 空文本与纯图片
- **WHEN** 草稿只有空白，随后用户添加一张有效图片
- **THEN** 发送由禁用变为可用，发送后仅形成一个图片用户轮次

#### Scenario: 重复触发与停止
- **WHEN** 用户连续点击发送或重复按 Enter，并在模型生成时点击停止
- **THEN** 仅开始一个发送流程，主动作按阶段显示准备或停止，停止取消该流程所属会话而不误取消新选中的会话

#### Scenario: 准备失败与流失败
- **WHEN** 图片上传或消息追加失败，或者已持久化的模型流失败
- **THEN** 前者保留图文草稿供再次发送；后者保留原轮次重试入口，不产生重复用户消息

### Requirement: SPEC-CHAT-TAB-017 输入区键盘与可访问反馈
输入区 SHALL 延续 Enter 发送、Shift+Enter 换行和输入法组合保护；键盘触发和按钮触发 SHALL 使用相同发送条件。所有图标按钮 SHALL 具有当前语言的可读名称与可见焦点，状态和错误 SHALL 通过文字及可访问状态区域表达而非仅靠颜色。聚焦共享文本输入框时，外层输入容器 SHALL 保持常态边框，MUST NOT 在文本框内部显示聚焦轮廓、将外层边框切换为蓝色强调色或在外层容器外侧叠加偏移轮廓。打开图片选择后取消 SHALL 保留草稿并恢复输入区焦点，移除图片后 SHALL 保持合理键盘焦点；后台状态更新不得抢走用户焦点或移动编辑中的光标。

#### Scenario: 中文输入与快捷键
- **WHEN** 用户用中文输入法按 Enter 确认候选、用 Shift+Enter 换行，或在非组合状态按 Enter
- **THEN** 分别只确认候选、插入换行、按发送条件发送，不因组合结束事件重复发送

#### Scenario: 键盘与语言
- **WHEN** 用户以键盘操作添加、取消选择、移除图片和发送，或切换中英文
- **THEN** 各操作具有清晰名称、焦点与状态反馈，草稿不被重绘清空，原生文件选择控件不常驻占用布局

#### Scenario: 输入聚焦无双重边框
- **WHEN** 用户通过鼠标点击或键盘聚焦共享文本输入框
- **THEN** 文本框内部不出现额外聚焦轮廓，外层容器保持常态柔和边框而不显示单层或双层蓝色聚焦边框，图片按钮与发送/停止按钮仍可独立通过键盘聚焦并显示焦点指示
