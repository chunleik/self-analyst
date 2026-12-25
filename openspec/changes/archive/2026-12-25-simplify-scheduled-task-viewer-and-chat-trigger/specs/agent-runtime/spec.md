## MODIFIED Requirements

### Requirement: SPEC-AGT-SCH-001 定时任务工具与定时执行门协调
当定时任务服务可用时，Agent SHALL 在原生工具集中注册受控的定时任务提案、手动触发与只读查询工具（`propose_scheduled_task`、`propose_scheduled_task_update`、`propose_scheduled_task_delete`、`run_scheduled_task` 与 `list_scheduled_tasks`），使后续模型运行版本与当前实例保持一致的工具注册。提案与手动触发工具关联的会话与用户轮次身份 SHALL 仅由运行上下文提供，MUST NOT 接受模型参数伪造归属；`run_scheduled_task` SHALL 仅允许在受管桌面会话中触发已确认的非草稿任务并复用既有单并发 `MANUAL` 执行路径；`list_scheduled_tasks` SHALL 保持只读并返回任务定义及有界最近运行摘要（含最近运行时间、错误码与最近运行记录）。含邮箱来源标记的会话 MUST 拒绝通过模型调用新建、修改、删除提案及 `run_scheduled_task`，且无人值守定时运行 MUST NOT 暴露任何提案或手动触发工具。定时任务的后台执行 SHALL 复用既有应用级聊天执行门与单轮固定模型租约，遵循用户交互优先、在交互聊天释放执行门时及时唤醒退让中的定时运行、支持显式取消，并在应用关闭时先收敛定时调度与在途运行再关闭 Agent 与共享资源。

#### Scenario: 受管会话提案定时任务新建、修改或删除
- **WHEN** 用户在未含邮箱来源的受管会话中要求新建、修改或删除定时任务
- **THEN** Agent 分别通过 `propose_scheduled_task`、`propose_scheduled_task_update` 或 `propose_scheduled_task_delete` 创建绑定当前会话与轮次的待确认草稿或提案，不直接启用、改动或删除任务

#### Scenario: 受管会话触发已确认定时任务立即运行
- **WHEN** 用户在未含邮箱来源的受管会话中要求立即运行某个已确认定时任务
- **THEN** Agent 通过 `run_scheduled_task` 触发一次独立 `MANUAL` 后台运行并返回运行标识与交付信息，交互聊天结束释放执行门后后台运行及时唤醒执行；若目标任务仍为未确认 `DRAFT` 或缺少受管会话上下文则拒绝执行

#### Scenario: 含邮箱来源会话拒绝定时任务提案
- **WHEN** 已读取邮箱数据的会话尝试调用新建、修改、删除定时任务提案工具或 `run_scheduled_task`
- **THEN** 原生工具守卫拒绝该调用，不创建草稿/提案也不触发定时任务运行，仅允许只读 `list_scheduled_tasks`

#### Scenario: 定时运行固定模型版本并响应关闭
- **WHEN** 定时任务开始执行期间用户切换模型配置，或应用进入关闭流程
- **THEN** 当前定时运行沿用本次取得的模型版本直至完成或被取消；应用关闭先停止新触发并取消在途运行，再释放 Agent 与存储资源
