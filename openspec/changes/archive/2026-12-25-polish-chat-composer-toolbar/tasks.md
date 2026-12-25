## 1. 结构与文案调整

- [x] 1.1 更新 `self-analyst-app/src/main/resources/desktop-ui/index.html`，将 `#chat-composer-hint` 移入 `.chat-composer-toolbar` 右侧的 `.chat-composer-actions` 容器并为 `#chat-tab-send-btn` 增加 `.chat-composer-send-btn` 类，保留 `#chat-image-previews` 在文本输入框之前且 `hidden`、保留 `aria-describedby="chat-composer-hint chat-composer-status"`。
- [x] 1.2 更新 `self-analyst-app/src/main/resources/desktop-ui/locales/zh.json` 与 `en.json`，精简 `chat.composerPlaceholder` 去除与底栏重复的快捷键说明，运行 `node --test self-analyst-app/src/test/js/i18n-catalog.test.mjs` 验证双语键一致。

## 2. 图片入口与底栏样式优化

- [x] 2.1 更新 `self-analyst-app/src/main/resources/desktop-ui/chat-images.js` 中 `renderChatImages()`，将添加图片按钮升级为带 15×15 内联 SVG 图标与 `.chat-image-add-label` 的 `.btn.btn-outline.chat-image-add-btn`，并将待发图片预览升级为 `.chat-image-preview` 卡片与圆形 `.chat-image-remove-btn` 图标按钮（保留 `data-add-image`、`data-remove-image`、`aria-label` 与 `title`）。
- [x] 2.2 更新 `self-analyst-app/src/main/resources/desktop-ui/styles.css`，将 `.chat-composer-toolbar` 调整为左右分布与顶部细分隔线，统一 `.chat-image-add-btn` 与 `.chat-composer-send-btn` 为 `32px` 高度，添加 `.chat-image-error:empty { display: none; }` 消除对齐偏移，合并清理重复的 `.chat-image-previews` 规则并补充卡片与窄视口（`<= 600px` / `<= 520px`）响应样式，确保不引入任何禁止的聚焦边框规则。

## 3. 测试与规格同步验证

- [x] 3.1 更新 `self-analyst-app/src/test/js/chat-style.test.mjs` 与 `self-analyst-app/src/test/js/chat-images.test.mjs`，补充底栏左右分布、等高按钮、空错误隐藏、图标按钮结构及预览卡片断言，运行 `node --test self-analyst-app/src/test/js/*.test.mjs` 确认全部通过。
- [x] 3.2 同步主规格 `openspec/specs/desktop-chat/spec.md` 中 `SPEC-CHAT-TAB-015`，运行 `openspec validate "polish-chat-composer-toolbar" --strict` 与 `openspec validate --specs --strict` 确认零错误。
- [x] 3.3 运行 `mvn -pl self-analyst-app test` 确认模块 JUnit 与桌面 UI 测试全部通过。
