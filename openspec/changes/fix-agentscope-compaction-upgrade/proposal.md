## Why

依赖升级 PR #171 的 Windows CI 在会话压缩上出现四项失败。升级不得破坏原摘要、工具状态、图片引用或临时桌面上下文的隔离。

## What Changes

- 核对新版压缩输出与原有事务性保存契约，兼容新版返回形状。
- 使用足够长的模拟早期会话验证成功压缩，并保留失败不覆盖磁盘状态的验证。

## Capabilities

不新增或更改行为契约；继续遵守 `agent-context-compaction`。

## Impact

影响 AgentScope 压缩适配和相关 Java 测试；不更改接口、数据格式或用户配置。
