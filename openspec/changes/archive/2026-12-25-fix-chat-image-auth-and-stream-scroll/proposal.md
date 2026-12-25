## Why

在受管 Tauri 桌面环境中，后端 `/desktop/*` 接口要求携带 `X-SelfAnalyst-Token` 认证头，而原生壳仅对 `window.fetch` 注入了该头；导致已发送消息中的 `<img src="/desktop/chat/sessions/.../images/...">` 请求返回 401 并显示“图片不可用”破图图标。同时，模型快速流式输出时每次 SSE delta 都同步调用 `renderChatTab()`，且增强消息面每次都执行 `clearMessages(false)` 全量重建并强制 `scrollToBottom()`，导致消息列表高度反复归零、滚动条剧烈卡顿跳动且无法向上翻阅。

## What Changes

- **缺陷修复**：在受管桌面模式下，已发送聊天图片不再直接发起未认证的原生 `<img>` 请求，而是通过受管 `window.fetch` 获取受保护图片并缓存为会话级 `blob:` URL 渲染，并在删除会话时回收对应缓存；普通浏览器模式保持兼容。
- **缺陷修复**：增强消息面改为增量更新——当仅最后一条消息内容变化（流式输出）时使用 `updateMessage` 原地更新，新消息追加时增量 `addMessage`，不再清空并重建整段消息列表；仅在切换会话或用户原本位于底部附近时自动滚动到底部；并在 `chat-composer.js` 中对快速 `onDelta` 渲染做 `requestAnimationFrame` 合帧。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

- `chat-image-input`: 补充 `SPEC-CHAT-IMG-004` 在受管桌面环境下通过受认证通道恢复与展示历史图片、并在会话删除时回收本地预览缓存的要求。
- `desktop-chat`: 补充 `SPEC-CHAT-TAB-005` 流式增量更新不重建整段消息列表、合帧渲染以及尊重用户向上滚动位置的要求。

## Impact

- 前端修改：`self-analyst-app/src/main/resources/desktop-ui/chat-images.js`、`deep-chat-adapter.js`、`chat-composer.js`、`chat.js`。
- 测试更新：`self-analyst-app/src/test/js/chat-images.test.mjs`、`deep-chat-adapter.test.mjs`。
- 无需修改 Rust 壳或放宽后端 `/desktop/*` 鉴权策略。
