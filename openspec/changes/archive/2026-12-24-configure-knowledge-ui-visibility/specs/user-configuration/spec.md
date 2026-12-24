## ADDED Requirements

### Requirement: SPEC-TOML-KNOWLEDGE-001 知识界面显示配置与热生效
系统 SHALL 支持布尔配置项 `desktop.knowledge.enabled`，默认值为 `false`，环境变量兜底为 `DESKTOP_KNOWLEDGE_ENABLED`；配置模板 SHALL 提供中英文注释说明。该键 SHALL 同时支持 `config.toml` 原文编辑、结构化配置接口（`desktop.knowledgeEnabled` / `desktop.knowledge.enabled`）以及 Agent 配置工具读取与更新。

`desktop.knowledge.enabled` SHALL 热生效：通过任一受支持的配置保存入口持久化成功后，系统 SHALL 立即更新内存中的界面可见状态及有效配置运行值，MUST NOT 将该键列为需重启；校验或写盘失败时 MUST 保持原有运行状态不变。`GET /desktop/status` SHALL 在 `ui.knowledgeEnabled` 中返回当前生效的布尔值。

配置弹窗的「高级配置」工具栏 SHALL 提供「显示知识界面」复选框开关，与当前 TOML 编辑草稿保持同步，仅定向修改该布尔键并保留注释与其他未保存改动；当 TOML 存在语法冲突或无法无损编辑时，该开关 SHALL 禁用并提示在文本编辑器中修改。保存成功后页面 SHALL 立即刷新状态并同步顶部导航栏可见性。

#### Scenario: 默认配置与环境变量兜底
- **WHEN** `config.toml` 未设置 `desktop.knowledge.enabled`
- **THEN** 无环境变量时有效值为 `false`；设置 `DESKTOP_KNOWLEDGE_ENABLED=true` 时有效值为 `true`，且显式 TOML 值优先于环境变量

#### Scenario: 热生效保存与失败回滚
- **WHEN** 用户通过高级配置或结构化接口保存 `desktop.knowledge.enabled = true`
- **THEN** 保存结果不将该键列为需重启，有效配置运行值与 `GET /desktop/status` 的 `ui.knowledgeEnabled` 立即变为 `true`；若同次提交因非法配置或写盘失败被拒绝，原有运行值保持不变

#### Scenario: 高级配置开关双向同步与安全降级
- **WHEN** 用户在高级配置勾选「显示知识界面」并保存，或在编辑器中输入存在冲突的 TOML
- **THEN** 勾选仅更新草稿中的 `desktop.knowledge.enabled` 并保留原注释与其他未保存修改，保存后顶部「知识」页签立即出现；存在语法或结构冲突时复选框自动禁用并给出提示
