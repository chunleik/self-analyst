## 1. 后端提取、存储与接口

- [x] 1.1 新增 `ChatFileExtractor` 实现扩展名白名单、文件名净化、UTF-8/GB18030 文本提取及 PDF/DOCX/XLSX/PPTX 有界提取与损坏/加密校验。
- [x] 1.2 新增 `ChatFileStore` 并接入 `ChatSessionStore`（`chat_files` 表、原子绑定 `fileIds`、读取 `files`、会话删除与崩溃恢复清理、24 小时草稿与孤儿回收）。
- [x] 1.3 新增 `DesktopChatFileController` 并在 `DesktopServer` 挂载 `POST /desktop/chat/sessions/{id}/files` 与 `DELETE /desktop/chat/sessions/{id}/files/{file}`，启动维护任务。

## 2. 混合模型上下文与只读附件工具

- [x] 2.1 新增 `ChatAttachmentExecution` 与 `ChatAttachmentTools`（`list_chat_attachments`、`read_chat_attachment`、`search_chat_attachment`），通过 `RuntimeContext` 绑定当前会话身份。
- [x] 2.2 更新 `SelfAnalystAgent`、`DesktopAgentController` 与中英文系统提示词 `system.zh.md` / `system.en.md`，实现小文件直传、大文件元数据+预览及历史轮次保留。

## 3. 前端统一图文附件栏与交互

- [x] 3.1 新增 `desktop-ui/chat-files.js` 并更新 `index.html`、`chat-images.js`、`chat-composer.js`、`chat.js`、`deep-chat-adapter.js`，支持统一选择/拖入图文、仅发文件、胶囊卡片展示与已发送消息渲染。
- [x] 3.2 更新 `styles.css` 与 `locales/zh.json` / `en.json`，实现带类型徽标、截断文件名与右上角浮动圆形 `×` 的文件胶囊样式和完整双语文案。

## 4. 测试、规格同步与本地桌面重启验证

- [x] 4.1 新增 `ChatFileExtractorTest`、`ChatFileStoreTest`、`ChatAttachmentToolsTest`、`chat-files.test.mjs` 并更新 `chat-style.test.mjs`，运行全部 JS 测试与相关 Java 测试确认全绿。
- [x] 4.2 同步主规格 `openspec/specs/chat-file-attachments/spec.md` 与 `openspec/specs/desktop-chat/spec.md`，运行 `openspec validate "add-chat-file-attachments" --strict` 与 `openspec validate --specs --strict` 确认零错误。
- [x] 4.3 执行 `mvn package -DskipTests`，按 `reuse-portable-shell` 替换 `.tmp/portable-shell/self-analyst-app.jar` 并以常驻后台方式启动 `SelfAnalyst.exe`，验证主窗口与后端健康就绪。
- [x] 4.4 补齐剪贴板粘贴文件（含 `.md`）路由及 `.mdx`/`.mkd`/`.mdown` 扩展名与 `MD`/`MDX` 徽标支持，补充回归测试并重新验证与重启本地桌面程序。
