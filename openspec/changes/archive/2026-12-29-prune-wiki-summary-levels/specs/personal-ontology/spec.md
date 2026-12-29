## MODIFIED Requirements

### Requirement: SPEC-ONTO-003 来源投影与身份解析
系统 SHALL 从当前有效统计与日历版本中的 `DAY` 级已完成 Wiki 任务片段、应用及 active 记忆和有效 legacy 目标/模式/改进记录构建投影；`HALF_DAY`、`WEEK`、`MONTH` 及已退役层级 MUST NOT 作为本体活动投影来源，避免日内重复拆分与跨日活动身份漂移。名称与别名匹配 SHALL 为可解释规则，多个项目匹配时保留歧义，无匹配保留未归类，不自动合并实体。系统 SHALL 允许为未归类活动手工指定项目和主题。

#### Scenario: 仅投影日级任务片段
- **WHEN** Wiki 中同一时间范围内同时存在已完成的 `HALF_DAY`、`DAY` 和 `WEEK` 摘要
- **THEN** 本体仅将 `DAY` 摘要中的任务片段投影为活动实体，不把 `HALF_DAY` 或 `WEEK` 摘要重复投影为活动

#### Scenario: 跨应用项目
- **WHEN** 两个不同日期和应用的日级活动唯一匹配同一项目别名
- **THEN** 两者关联同一稳定项目 ID，显示匹配依据并保留 inferred 性质

#### Scenario: 歧义
- **WHEN** 同一活动匹配两个项目
- **THEN** 显示候选或歧义状态，不将其确认为任一项目
