## MODIFIED Requirements

### Requirement: SPEC-WIKI-EMB-001..007 embedding 客户端边界
embedding SHALL 通过 OpenAI-compatible `/embeddings` 接口生成，发送 model、input，并 MAY 按配置发送
float encoding_format 和 dimensions。发往远端服务的 embedding 请求 SHALL 遵循有效 `llm.proxy` 配置路由（保存变更后无需重启即对新请求生效），且发往本机回环目标的请求 MUST 始终直连。返回向量长度 MUST 等于配置 dimensions，否则文档 FAILED。
请求失败 MUST NOT 改变 Wiki 摘要状态。API key、请求体、完整索引文本和向量 MUST NOT 写入日志或
last_error；客户端对调用方 SHALL 只暴露生成向量所需的最小接口。

#### Scenario: 向量维度不匹配
- **WHEN** embedding 服务返回长度与配置不同的向量
- **THEN** 当前语义文档标记 FAILED，普通摘要保持 SUMMARIZED

#### Scenario: embedding 服务错误
- **WHEN** HTTP 请求失败或响应无效
- **THEN** 保存受限错误和重试时间，不记录 key、完整输入或响应体

#### Scenario: embedding 请求按模型代理路由且回环直连
- **WHEN** 有效 `llm.proxy` 指向可用 HTTP 代理且 embedding 目标分别为远端地址与本机回环地址
- **THEN** 远端 embedding 请求经由该代理发送，本机回环请求保持直连，且代理变更无需重启即可用于后续新请求
