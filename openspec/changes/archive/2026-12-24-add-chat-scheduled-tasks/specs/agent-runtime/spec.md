## ADDED Requirements

### Requirement: SPEC-AGT-SCH-001 定时任务工具与定时执行门协调
当定时任务服务可用时，Agent SHALL 在原生工具集中注册受控的定时任务提案与只读查询工具（`propose_scheduled_task`、`propose_scheduled_task_update`、`propose_scheduled_task_delete` 与 `list_scheduled_tasks`），使后续模型运行版本与当前实例保持一致的工具注册。提案工具关联的会话与用户轮次身份 SHALL 仅由运行上下文提供，MUST NOT 接受模型参数伪造归属；含邮箱来源标记的会话 MUST 拒绝通过模型调用新建、修改或删除定时任务提案，且无人值守定时运行 MUST NOT 暴露任何提案工具。定时任务的后台执行 SHALL 复用既有应用级聊天执行门与单轮固定模型租约，遵循用户交互优先、支持显式取消，并在应用关闭时先收敛定时调度与在途运行再关闭 Agent 与共享资源。

#### Scenario: 受管会话提案定时任务新建、修改或删除
- **WHEN** 用户在未含邮箱来源的受管会话中要求新建、修改或删除定时任务
- **THEN** Agent 分别通过 `propose_scheduled_task`、`propose_scheduled_task_update` 或 `propose_scheduled_task_delete` 创建绑定当前会话与轮次的待确认草稿或提案，不直接启用、改动或删除任务

#### Scenario: 含邮箱来源会话拒绝定时任务提案
- **WHEN** 已读取邮箱数据的会话尝试调用新建、修改或删除定时任务提案工具
- **THEN** 原生工具守卫拒绝该调用，不创建草稿或变更提案

#### Scenario: 定时运行固定模型版本并响应关闭
- **WHEN** 定时任务开始执行期间用户切换模型配置，或应用进入关闭流程
- **THEN** 当前定时运行沿用本次取得的模型版本直至完成或被取消；应用关闭先停止新触发并取消在途运行，再释放 Agent 与存储资源
