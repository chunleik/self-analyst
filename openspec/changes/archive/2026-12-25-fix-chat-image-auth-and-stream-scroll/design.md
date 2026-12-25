## Context

动机见 `proposal.md`。`self-analyst-desktop/src-tauri/src/lib.rs` 的 `desktop_auth_script` 仅拦截 `window.fetch` 注入 `X-SelfAnalyst-Token`，而 `EventServer` 保护所有 `/desktop/*` 路径；同时 `deep-chat.bundle.js` 2.5.0 原生支持 `element.updateMessage(messageBody, index)` 原地更新文本/HTML 气泡而不销毁其他消息。

## Goals / Non-Goals

**Goals:**
- 受管桌面下通过 `fetch` + 内存 `blob:` 缓存无闪烁渲染已发送聊天图片，不弱化服务端鉴权，也不需重编 Rust。
- 消除高频流式输出时的全量重建与滚动条卡顿跳动，并在用户向上滚动阅读时保持位置。

**Non-Goals:**
- 不修改 `EventServer` 鉴权策略或 Tauri 壳代码。
- 不更换 Deep Chat 版本。

## Decisions

### 1. 受管图片 `fetch` 水合与会话级 Blob 缓存
在 `window.__SELF_ANALYST_DESKTOP__` 为真时，`chatImageHtml` 对未缓存图片不写未认证 `src`，仅写 `data-chat-image-src`；渲染后 `hydrateChatMessageImages()` 扫描 `document` 与 `deepChat.shadowRoot`，经 `window.fetch` 读取图片并缓存为 `blob:` URL，避免先 401 触发破图再恢复的闪烁。删除会话时通过 `revokeChatSessionImageBlobs` 回收内存。

### 2. 原地增量更新 + 帧合并 + 底部邻近判断
`renderDeepChatThread()` 记录上一次渲染的 `renderedMeta` 与每条消息序列化快照 `renderedMessages`：
- 同会话且仅最后一条变化时，调用 `element.updateMessage(messages[last], last)` 原地更新；
- 同会话且末尾新增消息时，仅对新增项调用 `element.addMessage(msg, true)`；
- 仅在切换会话或原本位于底部 `<= 80px` 内时调用 `scrollToBottom()`。
`chat-composer.js` 在存在 `requestAnimationFrame` 时合并同一帧内的多次 `onDelta`，并在流结束时清理未执行的帧回调；Node `vm` 测试无 `requestAnimationFrame` 时保持同步以兼容现有断言。

## Risks / Trade-offs

- **Blob 缓存生命周期**：长期打开大量图片会话可能占用内存 → 按会话归属记录，删除会话时统一 `URL.revokeObjectURL`。
- **Web Component 内部重绘**：`onComponentRender` / `observeDeepChatRenders` 触发组件重建时需同时重置 `renderedMeta` 与 `renderedMessages`，确保回退到完整重绘。
