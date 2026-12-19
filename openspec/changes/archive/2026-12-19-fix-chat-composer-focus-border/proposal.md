## Why

会话页共享输入区（`.chat-composer`）在鼠标点击或键盘聚焦文本框时，原样式同时命中外层容器的 `:focus-within` 蓝色边框与 `:has(textarea:focus-visible)` 带偏移量的蓝色 `outline`；按用户最新反馈，聚焦输入框时不仅不需要双层蓝框，也不需要外层容器变蓝的单层蓝色聚焦边框。去除这两类蓝色聚焦边框特效后，输入区保持常态柔和边框，仅以输入光标与输入区按钮键盘焦点清晰提示交互状态。

## What Changes

- **行为修改**：移除会话页共享输入区聚焦时的 `.chat-composer:has(textarea:focus-visible)` 外层 `outline`/`outline-offset` 规则以及 `.chat-composer:focus-within` 蓝色 `border-color` 规则，使鼠标点击或键盘聚焦共享文本框时，外层容器维持常态 `var(--border-color)` 边框，不显示单层或双层蓝色边框。
- **保持不变**：继续关闭共享 `<textarea>` 自身默认聚焦轮廓（`outline: none`）；保持输入区内按钮（如添加图片按钮、发送/停止按钮）独立的键盘 `:focus-visible` 焦点提示；不改变输入区布局、自适应高度、图片附件、快捷键、输入法组合保护及消息发送流程。
- **验证更新**：同步更新桌面样式单元测试与合成浏览器验证脚本，验证聚焦共享文本框时内外均不产生额外 `outline` 叠加，也不改变外层容器边框颜色为强调蓝，同时输入区按钮键盘焦点仍可见。

## Capabilities

### New Capabilities

无，复用现有能力边界。

### Modified Capabilities

- `desktop-chat`：更新 `SPEC-CHAT-TAB-017` 的输入聚焦场景要求，明确点击或键盘聚焦共享文本框时，文本框内部不出现聚焦轮廓，外层输入容器保持常态边框而不切换为蓝色聚焦边框或叠加外侧偏移轮廓，且输入区按钮仍可独立通过键盘聚焦。

## Impact

- 前端样式：`self-analyst-app/src/main/resources/desktop-ui/styles.css`
- 自动化测试与验证脚本：`self-analyst-app/src/test/js/chat-style.test.mjs`、`scripts/check-chat-composer-ui.py`
- 主规格同步：实施并验证完成后同步至 `openspec/specs/desktop-chat/spec.md`
- 不涉及后端 Java、Tauri 外壳、Rust sidecar、数据存储、REST/SSE 契约或 README 变更
