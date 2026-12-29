## Why

在已配置且状态正常的模型下点击「知识」页「开始整理 →」时，界面仍误报“当前未配置模型或模型暂不可用，无法发起会话澄清”。排查证实真实原因是：单次整理把最多 60 条带 73 字符 SHA-256 ID 的待整理活动和全部长期记忆长段落投影项目（约 24,500+ 字符）一次性送给模型，在 45 秒硬编码超时后请求被中断，而 `OntologyClarificationService` 吞掉了超时/传输异常且未记录日志，统一将其映射为 `ontology.clarify.llmUnavailable`。

## What Changes

本次为**缺陷修复与行为细化**（不改变底层存储格式、Agent 只读本体工具或澄清提交原子性）：

- **收紧澄清 Prompt 体积并使用短 ID 映射**：在 `OntologyClarificationService` 中对单批待整理活动数量与项目列表做有界裁剪（默认单批最多 30 条活动；排除或截断非手工的过长长期记忆说明型项目，避免把数十段 100～300 字背景说明塞入项目列表），并在模型 Prompt 与响应解析层使用短会话编号（如 `a1..a30`、`p1..pN`）映射到真实 `activityId` / `projectId`（同时兼容模型偶发直接回传真实 ID）。
- **放宽澄清模型超时**：将单次澄清模型请求超时从 45 秒提升至 120 秒（与 `SummaryRepairChatService` 对齐），避免正常长推理/大 JSON 生成中途被取消。
- **区分超时/请求失败/未配置错误码并记录安全日志**：区分 `TIMEOUT`（`ontology.clarify.timeout`）、传输或服务异常（`ontology.clarify.requestFailed`）、额度耗尽（`ontology.clarify.budgetExceeded`）与真正的模型未配置/不可用（`ontology.clarify.llmUnavailable`），在后端记录不含用户正文或 Prompt 内容的诊断告警日志。
- **内联整理面板出错时支持原地重试**：当「AI 智能整理」会话启动或回答失败时，主工作区错误态直接提供「重试」按钮，无需先关闭再重新进入，并同步补齐中英文词条。

## Capabilities

### New Capabilities
- （无）

### Modified Capabilities
- `personal-ontology`: 细化 `SPEC-ONTO-015`（会话澄清整理与草案原子提交）——明确澄清请求须使用紧凑有界上下文（过滤长段落记忆噪声并收敛单批规模）、区分超时/请求失败/额度耗尽与模型未配置错误、记录不含正文的诊断日志，并在主工作区错误态提供原地重试入口。

## Impact

- 后端服务：`self-analyst-app/src/main/java/com/selfanalyst/ontology/OntologyClarificationService.java`
- 前端与词条：`self-analyst-app/src/main/resources/desktop-ui/ontology.js`、`ontology.css`、`locales/zh.json`、`locales/en.json`
- 测试：`self-analyst-app/src/test/java/com/selfanalyst/ontology/OntologyClarificationServiceTest.java`、`DesktopOntologyHttpTest.java`、`self-analyst-app/src/test/js/ontology.test.mjs`、`ontology-style.test.mjs`
- 规格与文档：`openspec/specs/personal-ontology/spec.md`、`docs/personal-ontology.md`
- 存储与路由：无破坏性变更，`ontology.db` 结构、`/desktop/ontology/*` 路由和 Agent 只读工具不变。
