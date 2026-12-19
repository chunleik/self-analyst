## 1. 样式调整

- [x] 1.1 修改 `self-analyst-app/src/main/resources/desktop-ui/styles.css`，移除 `.chat-composer:has(textarea:focus-visible)` 的外层 `outline`/`outline-offset` 规则以及 `.chat-composer:focus-within` 的蓝色 `border-color` 规则，保留 `.chat-composer` 常态边框（`var(--border-color)`）、`.chat-composer textarea { outline: none; }` 及 `.chat-composer button:focus-visible` 按钮键盘焦点样式；确认样式改动仅涉及此处。

## 2. 自动化回归测试

- [x] 2.1 更新 `self-analyst-app/src/test/js/chat-style.test.mjs`，改为回归断言确认不对外层 `.chat-composer` 设置 `textarea:focus-visible` 的 `outline` 或 `:focus-within` 的 `border-color` 变色规则，同时保留 `.chat-composer textarea` 的 `outline: none` 与 `.chat-composer button:focus-visible`；运行 `node --test self-analyst-app/src/test/js/chat-style.test.mjs` 确认通过。
- [x] 2.2 更新 `scripts/check-chat-composer-ui.py`，在聚焦 `#chat-tab-input` 后断言 `#chat-tab-input` 与 `#chat-composer` 的 `outlineStyle == 'none'`，且 `#chat-composer` 聚焦前后边框颜色保持不变；运行 `uv run python -m py_compile scripts/check-chat-composer-ui.py` 与 `node --test self-analyst-app/src/test/js/*.test.mjs` 确认通过。

## 3. 浏览器验证与规格同步

- [x] 3.1 运行 `mvn package -DskipTests` 更新本地 JAR 并在浏览器中验证会话页点击和键盘聚焦输入框时保持常态边框、无单层或双层蓝色聚焦边框，且输入区按钮键盘焦点仍可见。
- [x] 3.2 使用 `openspec-sync-specs` 将更新后的增量规格同步至 `openspec/specs/desktop-chat/spec.md`，并运行 `openspec validate fix-chat-composer-focus-border --strict` 与 `openspec validate --specs` 确认校验通过。
