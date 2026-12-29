## Why

当前「知识」页的「AI 智能整理」中，澄清问题卡的「查看涉及的 N 条记录」仅展示一条泛化活动标题（例如“企业平台与 AI 编程协作”），且后端 `ActivitySnippet` 丢弃了活动摘要正文（`description`）与已过滤的标题事实证据（`evidence`）。当模型基于摘要内容提出具体判断问题时，用户无法看到该记录的日期、涉及应用、摘要内容和具体窗口/标题线索，因而无法据此做出归类判断；同时，整理草案预览、待整理预览、暂留记录预览及单题追问上下文也存在同类信息缺失或过度截断问题。

## What Changes

### 行为修改（Modified）
- **补齐澄清会话与整理草案的活动明细载荷（`ActivitySnippet`）**：
  - 服务端在返回澄清问题与整理方案预览的活动样例时，除 `id`、`title`、`start`、`end`、`apps` 外，透出有界的活动摘要正文 `description`（最长 500 字符，与 `DAY` 级任务片段摘要上限一致）以及已通过隐私策略过滤的可用标题事实线索 `evidence`（有界去重，剔除不可用或空引用，不伪造证据）；
  - 单题追问提示词（`buildFreeTextPrompt`）同步携带当前题受影响活动样例的日期、有界摘要与可用线索，使用户追问“这条记录具体内容是什么”时模型也能基于本地事实准确作答。
- **统一升级「知识」页全部活动记录预览明细展示**：
  - 将澄清问题卡的「查看涉及的 N 条记录」、概览区「预览待整理的 N 条记录」与「预览已暂留的 N 条记录」统一接入结构化活动明细列表（与高置信度自动推断预览、整理方案预览复用同一组件），展示标题、摘要日期/周期、关联应用、充分长度的摘要正文（由 140 字符提升至 500 字符，不与标题重复时展示）以及有界可用线索列表；
  - 当记录数超出预览样例上限时，各预览区域均明示未展开条数；
  - 对当前未作答澄清问题，在状态刷新（如发送追问）时保持记录预览的展开/折叠状态，且当涉及记录数较少（如 ≤ 3 条）时默认展开以便直接审阅判断（仍可手动折叠）。

### 新行为（Added）
- *(无新增独立能力模块；全部为既有个人知识与内联整理预览行为的增强)*

## Capabilities

### New Capabilities
- *(无)*

### Modified Capabilities
- `personal-ontology`: 修改 `SPEC-ONTO-015`（澄清问题受影响记录预览、草案样例与单题追问上下文需提供标题、日期、应用、有界摘要正文与可用标题事实线索，并明示未展开条数）、`SPEC-ONTO-017`（知识主工作区待整理与暂留记录预览统一展示结构化活动明细与未展开条数）以及 `SPEC-ONTO-018`（高置信度预览明细同步支持更充分的摘要正文与可用标题事实线索）。

## Impact

- **受影响模块与代码**：
  - `self-analyst-app`：
    - `com.selfanalyst.ontology.OntologyClarificationService`（扩展 `ActivitySnippet` 字段并保持向后兼容构造重载；扩展 `toSnippet` 与 `buildFreeTextPrompt`）；
    - `src/main/resources/desktop-ui/ontology.js`、`ontology.css`、`locales/zh.json`、`locales/en.json`（统一使用结构化明细组件展示所有活动预览、渲染有界证据线索、保持问题预览展开态及小批量默认展开）；
    - 补充 `OntologyClarificationServiceTest.java`、`DesktopOntologyHttpTest.java`、`ontology.test.mjs` 与 `ontology-style.test.mjs` 回归测试。
- **数据与兼容性影响**：
  - 不变更 `ontology.db` 存储格式，不新增采集范围或模型调用次数；所有透出线索均复用 `OntologySources` 已过滤脱敏的 `Entity.evidence`。
- **文档影响**：
  - 同步更新 `openspec/specs/personal-ontology/spec.md` 与 `docs/personal-ontology.md`。
