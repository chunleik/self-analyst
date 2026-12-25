## Why

桌面会话输入区当前仅支持 `PNG/JPEG` 图片，用户在对话中无法直接附加常见文本、代码、PDF 或 Office 文档让模型协同分析，且期望在输入框上方以统一的横向卡片条同时展示图片缩略图与带类型徽标和移除按钮的文件胶囊。本次变更旨在补齐聊天文件附件的前后端完整链路，并采用“小文件直传 + 大文件只读工具按需读取”的混合策略兼顾效果与上下文预算。

## What Changes

- **新行为**：新增聊天文件附件上传、本地有界文本提取与会话持久化绑定能力，支持常见文本/代码文件（`txt`/`md`/`csv`/`tsv`/`json`/`jsonl`/`xml`/`yaml`/`yml`/`toml`/`ini`/`conf`/`log`/`html`/`htm`/`css`/`js`/`mjs`/`ts`/`tsx`/`jsx`/`java`/`py`/`rs`/`go`/`sql`/`sh`/`ps1`/`c`/`cpp`/`h`/`hpp`/`cs`/`kt`/`rb`/`php`）及 `pdf`/`docx`/`xlsx`/`pptx` 文档（复用现有 `pdfbox` 与 `poi-ooxml` 依赖，不引入新依赖）。
- **新行为**：模型执行采用混合注入策略——小文件（单文件 `<= 8,000` 字符且当轮内联总预算 `<= 16,000` 字符且未截断）直接作为数据块随本轮输入提交；大文件或超出当轮内联预算的文件仅注入元数据与有界头部预览（`<= 1,200` 字符），并通过绑定当前会话 `RuntimeContext` 的只读工具 `list_chat_attachments`、`read_chat_attachment`、`search_chat_attachment` 供 Agent 按需分页读取或检索。
- **行为修改**：将输入区上方的待发预览升级为统一横向附件栏，同时展示图片缩略图卡片与带类型徽标、截断文件名和右上角圆形 `×` 移除按钮的文件胶囊；底栏左侧统一为“添加附件”入口，支持一次选择或拖入图片与文件，已发送消息在增强消息面和原生 fallback 同步展示图片与文件徽标。

## Capabilities

### New Capabilities

- `chat-file-attachments`: 定义会话中用户主动附加文本/代码及 Office/PDF 文件的输入草稿、有界上传与本地提取、混合上下文注入、会话级只读查询工具及资源生命周期清理契约。

### Modified Capabilities

- `desktop-chat`: 扩展 `SPEC-CHAT-TAB-015` 一体式自适应输入区，使其支持在同一横向附件栏与统一入口中同时管理图片与文件附件。

## Impact

- 后端新增：`ChatFileExtractor`、`ChatFileStore`、`DesktopChatFileController`、`ChatAttachmentExecution`、`ChatAttachmentTools`；修改 `ChatSessionStore`、`DesktopServer`、`DesktopAgentController`、`SelfAnalystAgent` 及中英文系统提示词 `system.zh.md` / `system.en.md`。
- 前端新增：`self-analyst-app/src/main/resources/desktop-ui/chat-files.js`；修改 `index.html`、`chat-images.js`、`chat-composer.js`、`chat.js`、`deep-chat-adapter.js`、`styles.css`、`locales/zh.json`、`locales/en.json`。
- 测试新增与更新：`ChatFileExtractorTest`、`ChatFileStoreTest`、`ChatAttachmentToolsTest`、`chat-files.test.mjs`、`chat-style.test.mjs`。
- 严格限于用户在聊天中主动选择或拖入的单个文件，不扩展后台文件采集器，不新增外部 Maven 依赖。
