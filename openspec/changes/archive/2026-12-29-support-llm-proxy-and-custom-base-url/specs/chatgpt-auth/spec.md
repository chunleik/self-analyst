## MODIFIED Requirements

### Requirement: SPEC-CGAUTH-001 明确授权能力与服务端支持边界
系统 SHALL 仅在用户主动启动 ChatGPT 登录时使用官方动态客户端注册授权流程，以本应用真实身份和稳定安装标识建立注册；首次使用官方规定的动态注册标识，随后使用本应用获发的 client ID。授权 SHALL 使用 authorization code、S256 PKCE、不可预测的 state 和 nonce 及本机回环 redirect URI，并请求所需身份、离线刷新及直接模型访问 scope。生产远端端点 MUST 使用受信任的 HTTPS 目标，令牌请求 MUST NOT 跟随重定向。远端授权元数据发现、令牌交换、刷新、JWKS 获取与远端撤销请求 SHALL 遵循有效 `llm.proxy` 配置路由（保存变更后无需重启即对新请求生效），本机回环回调与回环地址 MUST 始终保持直连，且代理设置不得放宽受信任目标校验或禁止重定向约束。系统 MUST 验证返回身份的签名、发行者、受众、有效期、nonce 和重授权账户标识，不信任仅解码的 JWT。服务端拒绝注册或授权时 SHALL 明确报告失败，MUST NOT 使用其它应用身份、浏览器 Cookie 或其它应用凭据代替。界面和文档 SHALL 说明 ChatGPT 订阅与 API 额度并非等价，实际模型权限由服务端预览能力、账户资格和授予 scope 决定。

#### Scenario: 首次动态注册
- **WHEN** 用户主动添加 ChatGPT 账户且服务端支持该授权流程
- **THEN** 系统使用本应用真实身份生成带 S256 challenge、state 和 nonce 的授权地址，通过系统浏览器完成注册及授权，在验证签名身份后保存本应用获发的客户端注册

#### Scenario: 通过有效代理执行 OAuth 远端交互
- **WHEN** 有效 `llm.proxy` 为显式 HTTP 代理或系统代理，系统发起 OAuth 元数据发现、令牌交换、刷新、JWKS 或远端撤销请求
- **THEN** 远端 HTTPS 请求经由该代理发送并继续维持禁止重定向与受信任目标校验；本机回环回调保持直连不受代理影响

#### Scenario: 身份有效但缺少直接访问权限
- **WHEN** 返回签名身份有效但令牌未包含所需直接模型访问 scope
- **THEN** 系统保留可供重新授权的注册，明确报告 chatgpt_plan_permission_required，不允许模型推理、不静默回退 API Key；再次授权使用已注册客户端请求用户同意

#### Scenario: 无效签名或错误账户
- **WHEN** 返回身份的签名、发行者、受众、有效期、nonce 或重授权账户标识不匹配
- **THEN** 系统拒绝该授权结果，不把其保存为可用账户，也不覆盖已有有效凭据

#### Scenario: 注册后令牌交换或身份验证未完成
- **WHEN** 受保护回调已带回本应用获发 client ID，但令牌交换、JWKS 请求或身份验证未完成
- **THEN** 系统可保留不含有效身份和 token 的待验证客户端注册供后续重试，不将其展示为可选账户或允许模型访问，只有后续签名身份验证成功才能激活账户
