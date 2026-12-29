# Design: 模型设置界面样式与布局优化（方案 A）

## Context

参见 `proposal.md` 的背景说明。当前模型设置视图由 `self-analyst-app/src/main/resources/desktop-ui/llm-settings.js` 动态渲染，样式分散在 `llm-settings.css` 与 `config-layout.css` 中，所有配置接口经由 `/desktop/llm-settings*` 与后端交互。配置弹窗 `#config-modal` 已确立以灰绿色（`--accent: #28745b`、`--border-color: #e0e6de`、`--config-wash: #f3f6f0`、`--bg-input: #fafbf8`）为核心的视觉体系，且包含多个平级页签（连接与工具、开发者功能、隐私、高级配置、运行数据）。

同时，`self-analyst-app/src/test/js/llm-settings.test.mjs` 与 `chatgpt-settings.test.mjs` 直接对 `llm-settings.js` 进行模型单测与轻量 DOM 挂载测试，`i18n-catalog.test.mjs` 强制要求 `en.json` 与 `zh.json` 键集及参数占位符完全一致。

## Goals / Non-Goals

**Goals:**
- 落地用户确认的**方案 A（紧凑卡片流布局）**：浅灰绿滚动底色 + 分组白卡 + 桌面双列分栏 + 窄屏单列回退，使桌面默认宽屏下 API Key 视图一屏可见核心字段、测试与生效状态。
- 提升关键交互控件的直接性与层次感：双卡片连接方式切换、分段胶囊连接预设、标签同行来源与恢复继承（含保存前单字段撤销）、一体式 API Key 显示/隐藏输入组、温度数字框与滑动条双向同步、ChatGPT 账户卡片分层操作。
- 保持 100% 后端协议、凭据语义、ChatGPT OAuth 安全边界与既有脏草稿/竞态保护行为不变。
- 收口样式作用域至 `#config-modal .llm-settings`，零影响配置弹窗其它页签与外部页面。

**Non-Goals:**
- 不修改任何 Java 后端控制器、服务、TOML 定向保存算法或 OAuth 授权实现。
- 不实现方案 B（双栏常驻侧边栏）或保留旧通栏布局开关。
- 不引入第三方 UI 组件库、图标字体或前端构建打包链路（SVG 图标采用轻量内联矢量）。
- 不调整配置弹窗外框尺寸、页签顺序或底部固定操作栏的全局交互契约。

## Decisions

### 1. 布局结构与视觉层次：采用方案 A 紧凑卡片流

- **决策**：将 `.llm-settings .config-scroll-area` 背景调整为浅灰绿画布（`#f5f7f4`），内部依次组织为：
  1. **紧凑页头行**：左侧标题与说明，右侧实时生效状态徽章（取自 `snapshot.runtime.application.llm.status`，带状态点与中文/英文标签，不只依赖颜色）。
  2. **连接方式双卡片区**：桌面端 `grid-template-columns: 1fr 1fr`，分别展示 `API Key（OpenAI-compatible）` 与带 `预览` 徽章的 `ChatGPT 登录`；标题行右侧同行展示 `provider` 来源与 `恢复继承`。
  3. **卡片 `01 连接设置`（API Key）/ `01 连接 ChatGPT 账户`（ChatGPT）**：
     - API Key 卡片标题栏右侧内置分段预设胶囊（`DeepSeek`、`OpenAI`、`OpenRouter`、`自定义`），正文采用 `1.05fr 1fr` 双列并排 `Base URL` 与 `API Key`。
     - ChatGPT 卡片标题栏右侧展示实时连接状态徽章；正文顶部以暖琥珀提示条（复用配置弹窗既有 `#fffaf1` / `#e9dfc8` 语义色）展示预览与订阅边界说明，下方双列放置账户选择与分层操作按钮（主操作 `添加账户`、次操作 `重新登录`/`刷新状态`、右侧弱化危险操作 `断开账户`），授权等待期间展开独立等待提示与打开链接/取消条。
  4. **卡片 `02 模型与生成`**：
     - 标题栏右侧提示服务端控制输出上限策略；正文采用 `minmax(0, 1.75fr) minmax(210px, 0.95fr)` 双列：左侧为模型 ID 输入 + 同高 `加载模型列表` 按钮及下方候选模型胶囊；右侧在 API Key 模式为温度数字框 + 滑动条，在 ChatGPT 模式为生成参数说明卡。
     - 卡片底部以细分隔线承接输出上限与候选说明。
  5. **底部双列并排区（`minmax(0, 1.5fr) minmax(220px, 0.95fr)`）**：左侧为「测试生成连接」卡片（按钮、就地结果徽章与计费/用量提示），右侧为「配置生效状态」卡片（紧凑组件状态行）。
- **备选方案**：方案 B（左表单 + 右侧常驻摘要/验证侧边栏）。虽利于极长企业代理 URL 显示，但会压缩表单区宽度并引入额外信息冗余；用户已确认采用方案 A。
- **响应式断点**：`<= 740px` 时双列字段网格与底部并排区折叠为单列；`<= 620px` 时连接方式双卡片亦折叠为单列，延续 `config-layout.css` 既有窄屏内边距约定。

### 2. 连接方式双卡片采用原生单选框组而非自定义 DIV 按钮

- **决策**：使用 `<div role="radiogroup">` 包裹两个 `<label class="llm-mode-card">`，内嵌视觉隐藏但保持可访问的原生 `<input type="radio" name="llm-provider" data-llm-field="provider" value="api-key|chatgpt">`。
- **理由**：
  - 原生 `radio` 天然具备完整的浏览器键盘交互（单 Tab 落点、方向键切换、Space 选中）、屏幕阅读器语义以及 `change` 事件；配合 `:focus-within` / `:has(:focus-visible)` 与卡片边框高亮即可实现清晰的可见焦点，无需手写 roving tabindex。
  - 在 `llm-settings.js` 中，渲染同步逻辑对 `provider` 单独按 `querySelectorAll('[data-llm-field="provider"]')` 设置 `checked`、`disabled` 及父卡片 `is-selected` 类名，不破坏其它文本/选择字段的通用渲染循环。
- **备选方案**：使用 `<button role="radio">` + 手写左右键切换逻辑。实现复杂且容易漏掉屏幕阅读器或测试桩差异，故不采用。
- **测试兼容说明**：`chatgpt-settings.test.mjs` 的轻量正则 DOM 桩通过 `h.select('provider', value)` 查找 `[data-llm-field="provider"]` 触发切换。实现时将同步把该测试辅助函数更新为能准确选择目标单选项（兼容 `<select>` 与 `<input type="radio">`），同时保留原有断言覆盖。

### 3. 连接预设胶囊交互边界与自定义项处理

- **决策**：按后端 `/presets` 返回列表渲染分段按钮（`[data-llm-preset-id]`，`aria-pressed="true|false"`），将 `custom` 固定排列在末尾并映射为「自定义」标签。
- **交互细节**：
  - 当前草稿 `baseUrl`（忽略末尾 `/`）匹配某具名预设时，该预设胶囊激活；不匹配时 `custom` 胶囊激活。
  - 点击具名预设时调用 `model.change("baseUrl", preset.baseUrl)`，与既有逻辑一致，不触发发现/测试/保存。
  - 点击 `custom` 胶囊时不清空当前已有 `baseUrl`（防止误删已填写地址），仅把焦点移至 `#llm-baseUrl` 并选中文本以便快速替换为自定义网关地址。
- **备选方案**：保留原生 `<select>`。需要两次点击才能切换预设，且无法一眼看到内置支持的提供商。

### 4. 字段标题同行元信息与保存前撤销「恢复继承」

- **决策**：每个可继承字段的标题行采用左右两端对齐：左侧 `<label>`，右侧紧凑放置来源徽章与 `恢复继承` 文本按钮。
- **模型层小幅增强**：在 `createLlmSettingsModel` 中新增 `model.cancelInherit(field)`（仅从 `model.reset` 中移除对应字段、清空提示并使旧探测结果失效），并在该字段处于 `reset` 状态时将按钮文案切换为「撤销」（`data-llm-action="cancel-reset-<field>"`），输入框附加虚线弱化态 `is-reset`。
- **理由**：原版点击某字段 `恢复继承` 后若误点，只能点底部「放弃更改」丢弃全部字段草稿；支持单字段撤销后交互更可逆且完全遵守既有的草稿与探测失效契约。

### 5. 温度数字框与滑动条双向同步策略

- **决策**：保留 `#llm-temperature`（`type="number" min="0" max="2" step="0.1" data-llm-field="temperature"`）作为唯一字段提交源，旁侧增加辅助 `<input type="range" min="0" max="2" step="0.1" data-llm-range="temperature">` 与三段语义刻度（`0 精准` / `1 均衡` / `2 发散`）。
- **同步规则**：
  - 拖动滑动条：触发 `model.change("temperature", range.value)`，并同步更新数字输入框值。
  - 编辑数字框：触发 `model.change("temperature", input.value)`；仅当输入为 `0..2` 有限数时同步滑动条位置，若输入为空或越界值（如保存校验错误用例中的 `3`），滑动条按边界钳位展示但不回写覆盖数字框草稿，确保失败草稿完整保留。
  - 保存中、登出中或 `temperature` 待恢复继承时，数字框与滑动条同步禁用。

### 6. 样式治理与国际化资源策略

- **样式收口**：清理 `llm-settings.css` 与 `config-layout.css` 之间重复覆盖的 `.llm-settings` 规则，将模型设置组件样式统一归口到 `llm-settings.css` 并限定于 `#config-modal .llm-settings`（保留非弹窗降级可读性），`config-layout.css` 仅保留弹窗通用容器、页签与操作栏样式。
- **静态构建与局部更新**：沿用 `llm-settings.js` 既有「结构一次性构建 + 差量属性更新」模式，避免输入或后台状态轮询时重建 DOM 导致焦点丢失或光标跳动。
- **中英文资源**：新增约 12–16 个简短 UI 键（如模式描述、预览徽章、预设短标签、撤销继承、温度刻度、服务端控制输出摘要、仅验证草稿、实时等），同步维护 `locales/zh.json` 与 `locales/en.json`，通过 `i18n-catalog.test.mjs` 与 `i18n.test.mjs` 校验。

## Risks / Trade-offs

- **[测试桩与 DOM 结构耦合风险]** `chatgpt-settings.test.mjs` 使用基于正则的极简 `Element` 测试桩，不支持复杂复合 CSS 选择器或动态事件冒泡解析 → **缓解**：保持所有核心可测元素拥有简单单属性选择器（如 `#llm-auth-open`、`[data-llm-provider-section="..."]`、`[data-llm-field="..."]`、`[data-llm-action="..."]`），并同步更新测试辅助函数与新增回归测试，避免破坏既有测试覆盖。
- **[英文文案较长导致双列或标题栏换行挤压风险]** 英文标签（如 `Restore inherited value`、`Model ID (manual entry supported)`、`Load models`）比中文更长 → **缓解**：字段标题行与卡片标题栏统一允许 `flex-wrap: wrap`，预设胶囊与来源徽章使用紧凑英文文案（如 `Restore` / `Undo` 或简短徽章），在桌面 980px 与窄屏 560px 下分别做中英文视觉核对。
- **[不同高度视口下的首屏溢出风险]** 在 `max-height: 650px` 等小屏笔记本上，弹窗高度会自动收缩 → **缓解**：保留 `.config-scroll-area` 的自然纵向滚动能力与底部固定 `.config-action-bar`，确保小屏下依然可完整滚览、不裁切控件。
- **[样式意外泄漏至其它配置页签风险]** `config-layout.css` 与 `llm-settings.css` 为全局加载 → **缓解**：所有新增布局、画布背景与卡片样式严格限定在 `#config-modal .llm-settings` 及其专属类名前缀（`.llm-*`）下，实施时抽检「连接与工具」「隐私」「高级配置」「运行数据」页签无样式偏移。
