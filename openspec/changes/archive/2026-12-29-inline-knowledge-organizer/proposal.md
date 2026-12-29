## Why

当前桌面「知识」页在下方展示「项目目录 + 按日工作记录流」双栏主工作区，将「AI 智能整理」收纳在右侧滑出抽屉中。实际使用中，长期记忆自动投影的长段背景说明会混入项目目录且活动数为 0，双栏主工作区反成干扰；用户打开「知识」页的核心诉求是直接完成 AI 会话澄清整理与偏好规则管理。

## What Changes

本次为**行为修改**（不改变底层本体存储格式、后端 API 与 Agent 只读工具）：

- 移除桌面「知识」页原双栏主工作区（左侧项目目录、右侧按日活动卡片流及单条项目胶囊微调弹窗）与顶部「按项目 / 按日期」视角切换控件。
- 移除「AI 智能整理」的右侧滑出抽屉遮罩，将完整的「AI 智能整理」交互（待整理概览与手动启动入口、步骤进度条、问答流与涉及记录预览、预设选项与自由文本补充、重选回退、结构化整理方案预览及确认应用）直接放入「知识」页主工作区原地承载。
- 默认进入「知识」页时不自动调用模型，在主工作区显示待整理条数、可展开待整理记录预览与「开始整理」入口（全部整理完毕时展示完成状态；模型不可用或额度耗尽时展示明确提示）；保留顶部「已记住规则」查看/删除面板、撤销本次整理条、异常来源覆盖警告与按需展开的「如何理解活动时间？」说明。

## Capabilities

### New Capabilities
- （无）

### Modified Capabilities
- `personal-ontology`: 移除 `SPEC-ONTO-014`、新增 `SPEC-ONTO-017` 并更新 `SPEC-ONTO-015`、`SPEC-ONTO-016` 中桌面「知识」界面的布局与交互契约——删除旧双栏结果工作区与右侧滑出抽屉，由主工作区直接内联承载「AI 智能整理」及待整理/完成/离线状态；保留底层存储、后端路由兼容与 Agent 只读本体工具不变。

## Impact

- 前端资源：`self-analyst-app/src/main/resources/desktop-ui/ontology.js`、`ontology.css`、`locales/zh.json`、`locales/en.json`
- 前端测试：`self-analyst-app/src/test/js/ontology.test.mjs`、`ontology-style.test.mjs`
- 规格与用户文档：`openspec/specs/personal-ontology/spec.md`、`docs/personal-ontology.md`
- 后端与存储：无破坏性变更，`/desktop/ontology/*` 路由、`OntologyService`、`OntologyClarificationService`、`OntologyStore` 与 Agent 只读工具（`searchOntology` / `inspectOntology`）均保持不变。
