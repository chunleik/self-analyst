## 1. 受管桌面图片认证渲染修复

- [x] 1.1 更新 `self-analyst-app/src/main/resources/desktop-ui/chat-images.js`，实现 `chatImageBlobCache`、`hydrateChatMessageImages()` 与 `revokeChatSessionImageBlobs()`，在 `window.__SELF_ANALYST_DESKTOP__` 模式下通过受管 `fetch` 水合已发送图片并在 `deep-chat-adapter.js` / `chat.js` 渲染后调用。

## 2. 流式原地增量更新与滚动条修复

- [x] 2.1 更新 `self-analyst-app/src/main/resources/desktop-ui/deep-chat-adapter.js`，引入 `renderedMeta`/`renderedMessages` 增量比对、`element.updateMessage` 原地更新、增量 `addMessage` 及 `isDeepChatNearBottom()` 底部邻近判断。
- [x] 2.2 更新 `self-analyst-app/src/main/resources/desktop-ui/chat-composer.js`，对高频 `onDelta` 增加 `requestAnimationFrame` 合帧并在请求结束时取消挂起帧。

## 3. 测试、规格同步与重启验证

- [x] 3.1 补充 `chat-images.test.mjs` 与 `deep-chat-adapter.test.mjs` 回归测试，运行全部桌面 UI Node 测试确认通过。
- [x] 3.2 同步主规格 `openspec/specs/chat-image-input/spec.md` 与 `openspec/specs/desktop-chat/spec.md`，运行 `openspec validate "fix-chat-image-auth-and-stream-scroll" --strict` 与 `openspec validate --specs --strict` 确认零错误。
- [x] 3.3 重新执行 `mvn package -DskipTests`，替换 `.tmp/portable-shell/self-analyst-app.jar` 并重启 `SelfAnalyst.exe` 验证窗口与后端健康就绪。
