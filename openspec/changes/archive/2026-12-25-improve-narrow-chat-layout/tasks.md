## 1. 结构与国际化

- [x] 1.1 更新 `self-analyst-app/src/main/resources/desktop-ui/index.html`，为会话栏和上下文面板补充 ID、顶栏抽屉切换按钮（含定时任务未读圆点）、抽屉关闭按钮与遮罩层；验证所有新增 `aria-controls`、`aria-expanded` 与文案 `data-i18n` 属性完整。
- [x] 1.2 在 `self-analyst-app/src/main/resources/desktop-ui/locales/en.json` 与 `zh.json` 中同步新增抽屉展开/收起文案键；运行 `node --test self-analyst-app/src/test/js/i18n-catalog.test.mjs` 验证双语键完全一致且无重复。

## 2. 响应式样式修复

- [x] 2.1 更新 `self-analyst-app/src/main/resources/desktop-ui/styles.css`：修正 `.tab-content` 高度为 `100%`，为 `.chat-session-item` 预留右侧删除按钮空间，补充顶栏省略号截断及抽屉基础样式。
- [x] 2.2 替换并合并 `styles.css` 中两处 `@media (max-width: 1100px)` 规则，按 `> 1100px`（三栏）、`901–1100px`（两栏 + 右侧上下文抽屉）、`<= 900px`（单栏全高主对话区 + 左右互斥滑出抽屉）及 `<= 520px`（图标化按钮）实现渐进折叠并兼容 `.has-summary-repair`。

## 3. 抽屉状态与交互联动

- [x] 3.1 更新 `state.js`、`init.js`、`chat.js`、`events.js`、`ui.js` 与 `summary-repair.js`，实现抽屉状态同步、互斥展开、关闭后焦点恢复、选择/新建会话自动收起、切页与拉宽自动复位、定时任务未读圆点同步以及 `Esc` 上层弹窗优先处理，并确保最小 `vm` 测试上下文下防御性不报错。

## 4. 测试与规格验证

- [x] 4.1 更新 `self-analyst-app/src/test/js/chat-style.test.mjs` 并新增 `self-analyst-app/src/test/js/chat-responsive.test.mjs`，覆盖三档断点 CSS、列表删除按钮间距、抽屉状态机、焦点恢复、自动收起与 `Esc` 优先级；运行 `node --test self-analyst-app/src/test/js/*.test.mjs` 确认全部通过。
- [x] 4.2 同步主规格 `openspec/specs/desktop-chat/spec.md` 中 `SPEC-CHAT-TAB-002`，运行 `openspec validate "improve-narrow-chat-layout" --strict` 与 `openspec validate --specs --strict` 确认零错误。
- [x] 4.3 运行 `mvn -pl self-analyst-app test` 确认模块 Java 与桌面 UI 测试全部通过。
