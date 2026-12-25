## Context

动机见 `proposal.md`。当前共享输入区位于 `index.html` 的 `#chat-composer`，由 `chat-composer.js` 管理文本自适应高度与发送/停止状态，`chat-images.js` 在 `#chat-image-composer` 内渲染添加图片按钮、隐藏文件选择器和内联错误，并在 `#chat-image-previews` 内渲染待发缩略图。`SPEC-CHAT-TAB-017` 与 `chat-style.test.mjs` 明确约束：禁止给 textarea 或外层容器添加蓝色聚焦边框，同时要求 `bar.innerHTML` 不包含 `<img>` 标签且保留 `aria-describedby="chat-composer-hint chat-composer-status"`。

## Goals / Non-Goals

**Goals:**
- 将输入区底栏调整为左附件工具、右快捷键提示与主动作的平衡布局，消除左下角拥挤与右侧留白。
- 给添加图片按钮提供统一的轻描边表面、线性图片 SVG 图标和本地化标签，并与主发送按钮保持一致的 `32px` 高度。
- 消除空 `.chat-image-error` 造成的垂直偏移，去除占位符与底栏快捷键提示的重复文案，美化待发图片预览卡片与移除按钮。
- 兼容浅/深色主题变量、中英文切换以及窄窗口（`<= 900px` / `<= 600px` / `<= 520px`）响应。

**Non-Goals:**
- 不修改 `chat-composer.js` 的发送、流式、取消与重试状态机。
- 不改变后端图片接口、格式/大小/像素限额或 `SPEC-CHAT-TAB-017` 的焦点边界契约。

## Decisions

### 1. 底栏左右分布并内聚 `#chat-composer-hint`
将 `#chat-composer-hint` 移入 `.chat-composer-toolbar` 右侧的 `.chat-composer-actions` 容器（位于 `#chat-tab-send-btn` 左侧），保持其原始 `id="chat-composer-hint"`，既保留 `textarea` 的 `aria-describedby` 可访问关联，又减少底部多余行高。`.chat-composer-toolbar` 使用 `justify-content: space-between; flex-wrap: wrap; align-items: flex-end;` 并以 `border-top: 1px solid var(--border-color)` 轻微分隔；`.chat-composer-actions` 使用 `margin-left: auto`，确保折行时主动作仍靠右对齐。

### 2. 隐藏空错误容器与等高按钮
为 `.chat-image-error:empty` 增加 `display: none`，彻底消除空错误 `<div>` 在 `flex-direction: column; gap` 下产生的 6px 假间距。添加图片按钮使用 `.btn.btn-outline.chat-image-add-btn` 与内联 15×15 Feather 风格 `<svg>` 图标 + `.chat-image-add-label` 文本，不引入 `<img>`；与 `.chat-composer-send-btn` 同为 `height: 32px`，视觉基线完全一致。

### 3. 窄视口渐进收敛与预览卡片化
在 `<= 600px` 隐藏 `.chat-composer-hint`；在 `<= 520px` 隐藏 `.chat-image-add-label` 并将 `.chat-image-add-btn` 收敛为 `32×32` 图标按钮（与顶栏 `.chat-panel-toggle-btn` 行为一致，仍保留 `aria-label` 与 `title`）。待发图片使用 `76×60` 圆角边框卡片（`object-fit: contain` 避免裁切截图边缘），右上角放置 `20×20` 圆形关闭图标按钮 `.chat-image-remove-btn`，保留带序号的 `aria-label` 与键盘焦点样式。

## Risks / Trade-offs

- **CSS 首匹配断言**：`chat-style.test.mjs` 的 `cssRule()` 取首个匹配选择器 → 合并清理 `styles.css` 中重复的 `.chat-image-previews` / `.chat-image-preview` 定义，确保首个 `.chat-image-previews` 保留 `max-height: 112px`。
- **中英文长度差异**：英文提示与按钮文字更宽 → `.chat-composer-toolbar` 允许 `flex-wrap: wrap`，并在 `<= 600px` 隐藏快捷键提示、`<= 520px` 折叠按钮文字，避免任何断点出现横向溢出。
