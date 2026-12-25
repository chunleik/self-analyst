## Why

桌面会话页共享输入区底部的“添加图片”入口目前是一个无边框、无背景、无 hover 反馈的纯文本 `+` 按钮，且因空错误容器占据 flex 间距与 `align-items: flex-end` 产生纵向错位；同时它与“发送消息”主按钮一同挤在左下角，导致右侧大片留白，输入框 placeholder 也与下方快捷键提示行重复，已选图片预览的移除按钮亦缺少统一样式。本次变更旨在优化输入区底栏与图片附件交互的视觉层级和可用性。

## What Changes

- **行为修改**：将共享输入区底栏改为左右分布布局——左侧放置带线性图片 SVG 图标与本地化文字标签的轻描边“添加图片”按钮及已选图片数量胶囊（超窄视口自动折叠为等高图标按钮，保留 `aria-label` 与 `title`），右侧放置弱化样式的快捷键提示与等高“发送消息 / 停止生成”主按钮。
- **行为修改**：在空错误状态下隐藏 `.chat-image-error`，消除导致底栏控件错位的冗余垂直间距；精简输入框中英文 placeholder，不再与底栏快捷键提示重复。
- **行为修改**：将待发图片预览统一为紧凑圆角卡片与右上角圆形移除图标按钮，保留原有图片校验、焦点恢复与会话草稿隔离契约。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

- `desktop-chat`: 细化 `SPEC-CHAT-TAB-015` 一体式自适应输入区的底栏分布、添加图片按钮视觉可识别性、快捷键提示去重及待发图片预览卡片展示要求。

## Impact

- 影响桌面 UI 静态资源：`self-analyst-app/src/main/resources/desktop-ui/index.html`、`chat-images.js`、`styles.css`、`locales/zh.json`、`locales/en.json`。
- 影响桌面 UI 单元测试：`self-analyst-app/src/test/js/chat-style.test.mjs`、`chat-images.test.mjs`。
- 不涉及后端 API、数据存储、图片上传限制或安全边界变更。
