## Why

当前桌面端「知识」页仍处于未发布阶段，现行原型采用 7 类本体实体平权的通用检索与表单纠错方式，用户在维护日常工作任务与项目归属时需要在实体列表、关系弹窗、别名编辑框间反复操作，认知和维护成本过高。SelfAnalyst 已具备本地 `personal-ontology` 投影以及受预算约束的 `PlainTask` 模型调用能力；由于知识功能尚未发布，无需背负旧版界面、旧桌面接口或旧库结构兼容包袱，直接将其重做为「平时极简结果页 + 整理时由大模型提出少量高杠杆澄清问题并一键确认应用」，可以在保持隐私边界与用户控制权的前提下显著降低日常整理成本。

## What Changes

- **BREAKING（桌面知识界面与接口整体替换，不保留未发布旧版兼容）**：直接以极简工作项目结果页（支持「按项目」与「按日期」视角切换、单条点击项目胶囊原地微调归属、按需折叠来源证据与周期时间说明）替换原 7 类实体桌面知识界面，移除原 7 类全量浏览器、手动合并弹窗、手工重建菜单与旧版桌面专用实体管理 HTTP 路由；保留 `desktop.knowledge.enabled` 开关控制与即时生效语义，并保持底层 `OntologyService` 投影与 Agent 只读本体工具（`SPEC-ONTO-010`）正常运行。
- **新增 AI 会话澄清整理流程**：当存在未归类、歧义候选或待确认活动时，在知识页顶部展示待整理入口，点击后打开专用右侧澄清抽屉；服务端通过独立 `PlainTask` 结构化接口将待整理记录聚合并生成少量（默认 2～4 个）高杠杆问题卡片（支持预设选项、重选回退与自然语言自由补充），答完后展示可审阅的整理草案，仅在用户明确点击确认应用后原子写入，并支持撤销本次整理。
- **新增杂项折叠与自然语言偏好规则**：直接按新模型更新本地 `UserState` 与 `ontology.db` 存储格式（不保留未发布旧库格式兼容），支持将非项目活动标记为折叠杂项（不干扰主视图与待整理计数，但可按需展开并恢复归入项目），以及持久化有界的自然语言归类偏好规则（随澄清确认自动沉淀，供后续大模型澄清时读取，并允许用户在界面中查看与删除）。
- **保持离线与无模型降级**：`OntologyService` 内核继续保持零网络、零模型离线运行；未配置模型、模型不可用或额度耗尽时，知识页结果浏览、单条点击项目胶囊微调与偏好规则管理仍完全可用。

## Capabilities

### New Capabilities

（无新增独立能力目录，全部作为 `personal-ontology` 能力的演进纳入增量规格。）

### Modified Capabilities

- `personal-ontology`: 移除未发布的旧版桌面界面规格 `SPEC-ONTO-009` 与 `SPEC-ONTO-013`，新增 `SPEC-ONTO-014`（桌面工作项目知识界面）、`SPEC-ONTO-015`（会话澄清整理与草案原子提交）与 `SPEC-ONTO-016`（杂项折叠与自然语言偏好规则）。

## Impact

- **后端本体模块（`self-analyst-ontology`）**：按新模型更新 `Ontology`、`OntologyService`、`OntologyStore`，新增工作区聚合查询、杂项折叠、自然语言偏好规则、原子批量应用与单批次撤销（无需保留旧版 `ontology.db` 兼容逻辑）。
- **后端应用模块（`self-analyst-app`）**：新增 `OntologyClarificationService`（复用 `SelfAnalystAgent.plainTask()` 全局预算与准入），精简并重写 `DesktopOntologyController` 路由及 `DesktopServer` 装配。
- **桌面前端与文案（`self-analyst-app/src/main/resources/desktop-ui/`）**：重写 `ontology.js` 与 `ontology.css`，更新 `locales/zh-CN.json` 与 `locales/en.json`。
- **测试与文档**：更新 `OntologyServiceTest`、`DesktopOntologyHttpTest`、`ontology.test.mjs`、`ontology-style.test.mjs`，新增 `OntologyClarificationServiceTest`，并在归档前同步更新 `docs/personal-ontology.md`。
