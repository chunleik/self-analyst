## Context

动机见 `proposal.md`。现有 `ChatImageStore` / `DesktopChatImageController` / `ChatImageModel` 与前端 `chat-images.js` 已建立受管二进制上传、SQLite `chat.db` 关联、会话删除联动和 24 小时草稿清理机制；`self-analyst-app/pom.xml` 已包含 `pdfbox:3.0.8` 与 `poi-ooxml:5.5.1`。本次在不破坏既有 `SPEC-CHAT-IMG-*` 契约和零新增外部依赖的前提下，新增平行的 `chat-files` 通道并在前端统一呈现图文附件栏。

## Goals / Non-Goals

**Goals:**
- 复用 `pdfbox` 与 `poi-ooxml` 及 JDK 能力，在上传时完成严格格式校验与有界 UTF-8 文本提取（上限 250,000 字符），避免发送或工具查询时重复解析大文档。
- 实现混合上下文注入：小文件（`<= 8,000` 字符且当轮总内联 `<= 16,000` 字符且未截断）直接内联；大文件仅注入元数据与 `<= 1,200` 字符头部预览，并由 `RuntimeContext` 绑定会话身份的只读工具 `list_chat_attachments` / `read_chat_attachment` / `search_chat_attachment` 按需查询。
- 前端以 `chat-files.js` 扩展 `chat-images.js`，在 `#chat-image-previews` 中统一展示图片缩略图与带类型徽标、截断文件名和右上角浮动圆形 `×` 的文件胶囊，同时保持 `chat-images.test.mjs` 独立运行兼容。

**Non-Goals:**
- 不支持 ZIP 压缩包或任意可执行/二进制文件解析。
- 不修改后台文件采集器（`self-analyst-file`）只采集元数据的隐私边界。
- 不新增前端构建工具或外部 Maven 依赖。

## Decisions

### 1. 上传即提取并缓存有界文本 `{id}.txt`
二进制原文件存放在 `{memoryDir}/chat-files/{sessionId}/{id}`，提取出的标准化 UTF-8 文本原子写入 `{id}.txt`，数据库 `chat_files` 仅存元数据（`filename/ext/mime/size/char_count/page_count/truncated/created_at`）。这样损坏/加密文件在上传阶段即快速失败，`chat.db` 保持轻量，且内联注入与工具分页/检索无需重复解析大文件。

### 2. 混合模型注入 + RuntimeContext 只读工具
沿用 `DocumentExecution` 的身份隔离模式：新增 `ChatAttachmentExecution(sessionId, managed)` 随 `RuntimeContext` 注入，`ChatAttachmentTools` 的三个 `@Tool(readOnly = true)` 方法仅从 `execution.sessionId()` 读取当前会话附件，杜绝跨会话越权。已绑定文件在会话存活期间保留（会话删除时彻底清理），因此即便历史对话被 `TransactionalAgentStateCompactor` 压缩，模型仍可通过 `list_chat_attachments` / `read_chat_attachment` / `search_chat_attachment` 找回大文件内容。

### 3. 前端模块化扩展与 Shadow DOM 兼容
新增 `chat-files.js` 并在 `index.html` 中早于 `chat-images.js` 引入；`chat-images.js` 通过 `typeof ... === "function"` 协作调用，确保 `chat-images.test.mjs` 单独加载 `chat-images.js` 时行为 100% 兼容。已发送消息中的文件胶囊通过 `chatFileHtml(message)` 输出内联样式，确保在 Deep Chat Shadow DOM 与原生 fallback 中一致呈现。

## Risks / Trade-offs

- **Windows 中文文本编码差异**：部分本地 `.txt`/`.csv` 使用 GBK/GB18030 → `ChatFileExtractor` 先严格按 UTF-8 解码，失败时再严格回退 `GB18030`，同时拒绝含 `0x00` 字节的伪装二进制文件。
- **Deep Chat Shadow DOM 样式隔离**：外部 `styles.css` 不穿透 Shadow DOM → 已发送消息里的文件胶囊使用紧凑内联样式。
- **PDFBox 3.x API 变化**：PDFBox 3.0.8 使用 `Loader.loadPDF(File)` 而非 2.x 的 `PDDocument.load` → 在 `ChatFileExtractor` 中直接使用 3.x API 并通过真实 PDF 单元测试验证。
