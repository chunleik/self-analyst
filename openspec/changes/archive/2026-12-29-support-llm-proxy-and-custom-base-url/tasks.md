## 1. 模型网络代理核心与配置体系

- [x] 1.1 在 `self-analyst-app/src/main/java/com/selfanalyst/config/` 新增模型代理规范化与选择组件（`ModelProxy` / `ModelProxySelector`），实现 `system`、`direct` 与 `http://<host>:<port>` 校验归一化、回环地址强制直连、`HTTPS_PROXY`/`HTTP_PROXY`/`NO_PROXY` 解析、Windows 注册表当前用户系统代理（JNA `Advapi32Util`）读取及 JVM 代理属性回退，并补充 `ModelProxyTest.java` 使用 `mvn -pl self-analyst-app -am '-Dtest=ModelProxyTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。
- [x] 1.2 在 `SupportedKeys.java`、`ConfigPolicy.java`、`ConfigResolver.java`、`Config.java`、`LlmSettings.java`、`LlmTomlEditor.java` 与 `application.properties` 中接入 `llm.proxy`（默认 `system`，环境变量 `LLM_PROXY`，纳入 `ConfigPolicy.LLM` 热更新组，不加入 `ConfigTools` 可写白名单），补充或更新配置与 TOML 编辑测试并运行 `mvn -pl self-analyst-app -am '-Dtest=ConfigTest,ConfigResolverTest,LlmTomlEditorTest,ConfigToolsTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。

## 2. 非 /v1 Base URL 修复与 API Key 模型链路

- [x] 2.1 在 `SelfAnalystAgent.java` 的 `buildRuntime` 中为流式 `chatModel` 和非流式 `builtPlainModel` 显式设置 `.endpointPath("/chat/completions")`，并在 `OwnedModelTransport` 中按 `settings.proxy()` 注入 `ModelProxy.selector(...)`（保留 `Redirect.NEVER`）；在 `SelfAnalystAgentOpenAiCompatibilityTest.java` 新增 `/v1beta/openai` 路径前缀和代理路由/回环直连回归测试，运行 `mvn -pl self-analyst-app -am '-Dtest=SelfAnalystAgentOpenAiCompatibilityTest,LlmHotReloadIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。
- [x] 2.2 在 `LlmSettingsService.java`、`LlmConnectionProbe.java`、`DesktopLlmSettingsController.java`、`DesktopStatusController.java` 与 `DesktopConfigController.java` 中新增 `Google AI Studio` 连接预设（`https://generativelanguage.googleapis.com/v1beta/openai`），支持 `proxy` 字段查询、校验、定向保存、草稿探测与连接状态检查，并实现明文 `http://` 地址修改草稿代理时 `keep` 凭据拒绝（`credential_required`）；更新 `LlmSettingsServiceTest.java`、`LlmConnectionProbeTest.java` 及相关控制器测试并运行定向 Maven 测试验证。

## 3. ChatGPT 授权/推理与 Embedding 代理接入

- [x] 3.1 更新 `ChatGptSessionService.java`、`ChatGptModelCatalog.java`、`ChatGptResponsesModel.java` 与 `DesktopChatGptController.java`，使 OAuth 元数据/换票/刷新/JWKS/撤销、目录发现与 Responses 推理遵循有效/草稿 `llm.proxy`（保留 `Redirect.NEVER`、受信任目标校验与回环直连），并在 `llm.proxy` 变更保存时切换传输客户端而非复用旧代理连接池；补充代理转发与热切换回归测试并运行 ChatGPT 相关测试验证。
- [x] 3.2 在 `self-analyst-wiki` 的 `OpenAiCompatibleEmbeddingClient.java` 中增加无额外外部依赖的动态代理支持构造器（代理配置变更时重建并关闭旧 `HttpClient`），在 `AppSession.java` 与 `ConfigApplicationService.java` 中接入 `llm.proxy` 内存热更新广播并保持不自动启用已禁用的 Embedding；补充 `OpenAiCompatibleEmbeddingClientTest.java` 代理路由与回环直连测试并运行 `mvn -pl self-analyst-wiki -am '-Dtest=OpenAiCompatibleEmbeddingClientTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。

## 4. 桌面模型设置界面、文案与文档

- [x] 4.1 更新 `self-analyst-app/src/main/resources/desktop-ui/llm-settings.js`、`llm-settings.css`（如有布局微调）、`locales/zh.json`、`locales/en.json` 以及后端错误消息资源，展示跨 `api-key` 与 `chatgpt` 共享的网络代理模式选择（跟随系统代理/环境变量、直连、手动 HTTP 代理）与地址输入框、来源和恢复继承入口，并随探测请求发送草稿 `proxy`；补充/更新 `self-analyst-app/src/test/js/` 中的模型设置 UI 测试并运行 Node 测试验证。
- [x] 4.2 同步更新 `docs/llm-settings.md`、`README.zh-CN.md` 与 `README.md`（确认英文 README 不含中文说明、中文 README 同步覆盖），说明 Google AI Studio 预设、非 `/v1` Base URL 支持、以及 `llm.proxy` / `LLM_PROXY` 代理配置与适用范围。

## 5. 全量验证与规格同步

- [x] 5.1 在仓库根目录执行跨模块完整测试 `mvn test` 与 OpenSpec 严格校验 `openspec validate "support-llm-proxy-and-custom-base-url" --strict`，确认全部 JUnit 5 与桌面 UI Node 测试通过且无规格校验问题。
- [x] 5.2 检查并核对 `git diff`（确认无无关修改、`README.md` 保持纯英文、所有新增配置键与测试覆盖一致），完成主规格同步准备并汇报验证结果。
