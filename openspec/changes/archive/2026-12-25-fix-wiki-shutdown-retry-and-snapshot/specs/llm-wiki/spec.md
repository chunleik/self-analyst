## MODIFIED Requirements

### Requirement: SPEC-WIKI-WKR-001..023 Wiki worker 发现、处理与重试
wiki.enabled 且 store、Agent、AW 和内容持久化可用时，系统 SHALL 使用单线程后台 worker。启用 backfill
时启动阶段 SHALL 发现最近 7 天缺失周期；关闭 backfill 时首次轮次仍 SHALL 对账最近已结束小时，之后
持续发现新结束周期。发现 SHALL 幂等，不覆盖 SUMMARIZED。每轮默认最多处理一个 due entry，优先
低层级 PENDING，再处理到期 FAILED；父级只有依赖齐备时处理。失败 SHALL 增加 retry_count、保存受限
last_error，并按递增退避设置 next_retry_at。对账失败 MUST NOT 推进游标。关闭时 SHALL 等待正在提交
的事务完成后停止。

应用正常关闭（`shutdown`）中断正在进行的摘要生成调用时，worker MUST NOT 将该条目改写为 `FAILED`、
增加 `retry_count` 或设置退避延迟，而 SHALL 保持该条目原有状态与重试信息（例如 `PENDING` 保持
`PENDING`，既有 `FAILED` 保留原有错误与重试时间），同时保留已结算的调用预算与已完成检查点，以便
重启后立即恢复。非关闭原因引起的运行期中断仍 SHALL 按失败重试路径记录。

#### Scenario: 关闭历史 backfill
- **WHEN** wiki.backfill.enabled=false 且 worker 首次运行
- **THEN** 系统仍发现最近一个已结束小时，之后持续发现新结束周期，不补齐 7 天历史

#### Scenario: 单条失败不阻塞队列
- **WHEN** 一个 entry 生成失败或父级依赖不完整
- **THEN** worker 记录失败/等待状态，并继续扫描其它可处理低层级或到期条目

#### Scenario: 对账失败
- **WHEN** 时间块发现过程中读取或写入失败
- **THEN** 发现游标不推进，下一轮重试同一窗口

#### Scenario: 正常关闭中断生成
- **WHEN** worker 正在处理一个 `PENDING` 条目且应用触发正常关闭中断进行中的模型请求
- **THEN** 该条目保持 `PENDING` 且 `retry_count` 为 0、`last_error` 与 `next_retry_at` 不被写入，同时已结算的调用预算保留

#### Scenario: 正常关闭中断已有失败条目的重试
- **WHEN** worker 正在重试一个既有 `FAILED` 条目且应用触发正常关闭中断进行中的模型请求
- **THEN** 该条目保持 `FAILED`、`retry_count` 不增加，且原有 `last_error` 与 `next_retry_at` 保持不变
