## MODIFIED Requirements

### Requirement: SPEC-CHAT-TAB-005 新消息发送、流与取消顺序
新消息发送 SHALL 先确认 active 会话和正文可用，再由后端原子追加 server-owned user 与 pending
assistant，然后使用返回的 session/user ID 和业务 context 发起模型流。delta MUST 只显示在发起请求的
会话；增强消息面在流式增量更新时 SHALL 对末条消息执行原地更新并对新增消息执行增量追加，MUST NOT 在每次
delta 到达时清空并重建整段消息列表，且应对高频 delta 做帧级合帧，避免滚动条跳动或卡顿；当用户已主动向上
滚动阅读历史内容时，流式增量更新 MUST NOT 强行把滚动条拉回底部。完成后 SHALL 用后端 canonical message 更新
原 pending，不追加第二条 assistant。若 terminal 文本为空但已有非空 delta，后端 SHALL 先把累计 delta 安全写回
同一 turn，再作为 canonical 结果；无法安全写回或 result/delta 都为空时发送 MUST 失败。同一前端时刻只允许一个
发送流程。

#### Scenario: 正常流式发送
- **WHEN** user 与 pending 已持久化且模型持续产生文本 delta
- **THEN** delta 只显示在所属会话并平滑原地更新末条消息，不清空重建整段消息流，完成后原 pending 被 canonical assistant 替换

#### Scenario: 流式输出期间用户向上滚动
- **WHEN** 模型快速输出长回复期间用户已向上滚动离开底部区域
- **THEN** 后续增量更新保持用户当前阅读位置，不强制拉回底部；当用户位于底部附近时继续自动跟随最新内容

#### Scenario: 发送期间切换会话
- **WHEN** 用户在流式响应期间切换到其他会话
- **THEN** 请求仍属于原 session，delta 不写入新活动会话

#### Scenario: 只有 delta 没有 terminal 文本
- **WHEN** 模型流产生非空 delta，但 terminal result 为空
- **THEN** 后端将累计 delta 原子写回同一 AgentState turn 后返回 canonical 结果；写回失败则返回错误

#### Scenario: 用户停止生成
- **WHEN** 用户点击停止按钮
- **THEN** 前端请求取消当前会话执行，并终止本地流读取；取消请求失败或超时不阻止本地终止
