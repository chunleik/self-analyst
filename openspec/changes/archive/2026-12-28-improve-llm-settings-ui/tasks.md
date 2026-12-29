## 1. 国际化资源与模型层增强

- [x] 1.1 在 `self-analyst-app/src/main/resources/desktop-ui/locales/zh.json` 与 `locales/en.json` 中成对补齐方案 A 新增界面文案键（连接方式卡片描述、预览标签、自定义预设短标签、撤销恢复继承、温度三段刻度、服务端控制输出上限摘要、仅验证当前草稿、实时状态等），运行 `node --test self-analyst-app/src/test/js/i18n-catalog.test.mjs self-analyst-app/src/test/js/i18n.test.mjs` 确认中英文键集与参数一致。
- [x] 1.2 在 `self-analyst-app/src/main/resources/desktop-ui/llm-settings.js` 的 `createLlmSettingsModel` 中新增 `cancelInherit(field)`（从 `reset` 移除单字段、清空提示并使旧探测结果失效），同时保持 `inherit`/`change`/`setCredential`/`save`/`run` 及竞态取消语义不变；通过新增模型单元测试验证 `node --test self-analyst-app/src/test/js/llm-settings.test.mjs` 通过。

## 2. 方案 A 紧凑卡片流 DOM 结构与交互重构

- [x] 2.1 重构 `self-analyst-app/src/main/resources/desktop-ui/llm-settings.js` 的 `form(data)`、`render(data)` 与 `renderAuth(data)`：实现紧凑页头与实时 `llm` 运行状态摘要徽章、原生单选框双卡片连接方式切换（含键盘与 `provider` 来源/恢复继承）、卡片 `01 连接设置`（标题栏内置分段连接预设胶囊 + `Base URL` / 一体式 `API Key` 显示切换与凭据操作双列）及卡片 `01 连接 ChatGPT 账户`（琥珀色预览说明条、连接状态徽章、分层操作按钮与授权等待提示条）；验证 `mountLlmSettings` 在 API Key 与 ChatGPT 模式下均正确差量更新且不丢失焦点。
- [x] 2.2 在 `llm-settings.js` 中重构卡片 `02 模型与生成`（`模型 ID` + `加载模型列表` 与候选胶囊、API Key 温度数字框与区间滑动条双向同步且保留越界草稿、ChatGPT 参数说明卡）以及底部双列「测试生成连接」与「配置生效状态」卡片；确保字段标题行统一展示来源徽章与「恢复继承 / 撤销」切换且未保存草稿、凭据与探测保护行为完整保留。

## 3. 样式收口与响应式适配

- [x] 3.1 重写 `self-analyst-app/src/main/resources/desktop-ui/llm-settings.css` 并清理 `self-analyst-app/src/main/resources/desktop-ui/config-layout.css` 中与模型设置重复覆盖的旧规则：落地浅灰绿滚动底色、分组白卡、双卡片选中与焦点态、分段预设胶囊、一体式密钥输入组、待恢复继承虚线弱化态、状态徽章与温度滑动条样式，且全部限定在 `#config-modal .llm-settings` 作用域内。
- [x] 3.2 在 `llm-settings.css` 中实现 `<= 740px`（双列字段与底部并排区转单列）与 `<= 620px`（模式双卡片转单列、标题栏与操作按钮自然换行）响应式断点，并确认不引入横向溢出且不改变配置弹窗其余页签样式。

## 4. 自动化回归测试与浏览器本地验证

- [x] 4.1 更新 `self-analyst-app/src/test/js/chatgpt-settings.test.mjs` 的挂载测试辅助函数以兼容原生单选卡片，并在 `self-analyst-app/src/test/js/llm-settings.test.mjs` 与 `chatgpt-settings.test.mjs` 中补充回归测试（单字段恢复继承与撤销、预设胶囊仅改草稿、温度滑动条与数字框同步及越界草稿保留、双卡片模式切换与 XSS 转义、页头状态与远端测试解耦）；运行 `node --test self-analyst-app/src/test/js/llm-settings.test.mjs self-analyst-app/src/test/js/chatgpt-settings.test.mjs self-analyst-app/src/test/js/i18n.test.mjs self-analyst-app/src/test/js/i18n-catalog.test.mjs` 全部通过。
- [x] 4.2 通过本地浏览器打开合成评审服务（如 `node self-analyst-app/src/test/js/chatgpt-settings-review-server.mjs` 或桌面 UI 评审入口），在中英文环境下分别核对桌面宽屏（`980px`）与窄屏（`<= 600px`）的 API Key 模式、ChatGPT 模式（已连接/授权等待/用量暂停）、候选模型展开、生成测试反馈、键盘 Tab/方向键导航以及相邻配置页签无样式回归，并记录验证结果。
- [x] 4.3 运行完整验证 `mvn test` 与 `openspec validate "improve-llm-settings-ui" --strict` 确认所有 Java/Node 测试与规格校验全部通过，并在归档前同步更新 `openspec/specs/llm-settings/spec.md` 主规格。
