## 1. 配置体系、安全白名单与策略接入

- [x] 1.1 在 `self-analyst-app` 的 `SupportedKeys.java`、`ConfigPolicy.java`、`Config.java`、`ConfigResolver.java`、`LlmSettings.java`、`LlmTomlEditor.java` 与 `application.properties` 中接入 `llm.provider = cli` 以及 `llm.cli-backend`（默认 `codex`，环境变量 `LLM_CLI_BACKEND`）、`llm.cli-command`（默认空，环境变量 `LLM_CLI_COMMAND`）、`llm.cli-model`（默认空，环境变量 `LLM_CLI_MODEL`），纳入 `ConfigPolicy.LLM` 热更新组、双语配置模板和定向 TOML 编辑；确认 `ConfigTools.java` 的可写白名单排除 `llm.provider` 与全部 `llm.cli-*` 键；补充或更新 `ConfigTest`、`ConfigResolverTest`、`LlmTomlEditorTest`、`ConfigToolsTest`，并运行 `mvn -pl self-analyst-app -am '-Dtest=ConfigTest,ConfigResolverTest,LlmTomlEditorTest,ConfigToolsTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。
- [x] 1.2 扩展 `ModelRecipient.java` 支持稳定 CLI 接收方标识（`cli://codex`、`cli://antigravity`、`cli://claude`）及 `MailSessionPolicy` 持久化/校验兼容，并在 `SelfAnalystAgent.plainCacheIdentity` 中适配 `cli` provider 的稳定检查点指纹（不含本地路径与凭据）；补充 `ModelRecipientTest` 与邮箱目标变更拦截测试，运行 `mvn -pl self-analyst-app -am '-Dtest=ModelRecipientTest,*Mail*' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。

## 2. CLI 可执行文件解析、进程运行与内置驱动

- [x] 2.1 在 `self-analyst-app/src/main/java/com/selfanalyst/llm/cli/` 中实现 `CliBackend`、`CliExecutableResolver` 与 `CliProcessRunner`：支持原生二进制校验（Windows PE `MZ` / POSIX ELF & Mach-O）、Windows npm `.cmd` shim 同包安全只读解包（无 `cmd.exe`/`powershell` shell 拼接）、拒绝通用 shell/相对路径/UNC/控制字符、独立空沙箱临时目录创建与清理、敏感环境变量剔除、基于 `llm.proxy` 的代理环境变量透传/清除、UTF-8 `stdin` 传参、有界 `stdout`/`stderr` 读取以及基于 `ProcessHandle.descendants()` 的取消/超时进程树强杀；编写 `CliExecutableResolverTest` 与 `CliProcessRunnerTest`（基于假可执行夹具）并运行 `mvn -pl self-analyst-app -am '-Dtest=CliExecutableResolverTest,CliProcessRunnerTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。
- [x] 2.2 实现 `CliDriver` SPI（预留长驻流扩展边界）与三个内置驱动 `CodexCliDriver`、`AntigravityCliDriver`、`ClaudeCliDriver`（实装前先在本机核对 `codex`、`agy`、`claude` 的真实 `--help`、隔离参数与 JSON 事件样例）：覆盖非交互隔离参数构造、可选模型参数、NDJSON/JSONL 流事件与 `usage` 解析、`stderr`/退出码到受限错误分类映射，以及 `AntigravityCliDriver` 的 `agy models` 发现解析与 `CodexCliDriver`/`ClaudeCliDriver` 的 `unsupported_discovery`；编写驱动事件样例解析单元测试 `CliDriversTest`，运行 `mvn -pl self-analyst-app -am '-Dtest=CliDriversTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。

## 3. 结构化工具协议、`CliChatModel` 与 Agent 运行时集成

- [x] 3.1 在 `com.selfanalyst.llm.cli` 中实现 `CliToolProtocol` 与 `CliChatModel`（`implements io.agentscope.core.model.Model, AutoCloseable`）：支持无工具 `plain` 路径直通流式文本，有工具路径采用带随机 nonce 边界的提示词渲染与流式状态机解析（实时输出文本增量并在流结束严格校验白名单工具名与 JSON 对象生成 `ToolUseBlock`），实现 Chat 120s / Plain 5m 总截止超时、单次尝试、取消/关闭强杀进程树、真实 `ChatUsage` 透传、以及按驱动能力支持隔离临时图片或返回 `CHAT_IMAGE_UNSUPPORTED`；编写 `CliToolProtocolTest` 与 `CliChatModelTest` 并运行 `mvn -pl self-analyst-app -am '-Dtest=CliToolProtocolTest,CliChatModelTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。
- [x] 3.2 在 `SelfAnalystAgent.java` 的 `buildRuntime`、`connectionAvailable` 与 `AgentRuntime.close` 中接入 `cli` provider：为 `cli` 模式设置 `ReActAgent` 120s 单次模型超时与单次尝试，统一驱动聊天、定时任务、`PlainTask`（Wiki 摘要、上下文压缩、摘要修复），并在 `LlmRuntimeManager` 版本退休与关闭时释放 `CliChatModel`；补充端到端假 CLI 集成测试 `CliRuntimeIntegrationTest`（覆盖热切换租约、工具调用往返、取消回滚、Wiki 检查点、用量计量与降级启动），运行 `mvn -pl self-analyst-app -am '-Dtest=CliRuntimeIntegrationTest,LlmHotReloadIntegrationTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。

## 4. 独立模型设置服务、CLI 诊断接口与桌面控制器

- [x] 4.1 扩展 `LlmSettingsService.java`、`DesktopLlmSettingsController.java`、`DesktopConfigController.java` 与 `DesktopStatusController.java`：在 `GET/PUT /desktop/llm-settings` 中支持 `provider = cli` 与 `cliBackend`/`cliCommand`/`cliModel` 字段的局部更新、参数校验、三模式独立隔离及 `protocol = "cli"` 返回；新增 `CliProbeService` 与受桌面认证及回环保护的诊断路由 `POST /desktop/llm-settings/cli/status`、`POST /desktop/llm-settings/cli/models`、`POST /desktop/llm-settings/cli/test`；补充 `LlmSettingsServiceTest`、`CliProbeServiceTest` 与桌面控制器测试，运行 `mvn -pl self-analyst-app -am '-Dtest=LlmSettingsServiceTest,CliProbeServiceTest,*DesktopLlm*Test' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证。

## 5. 桌面模型设置界面、国际化与用户文档

- [x] 5.1 更新 `self-analyst-app/src/main/resources/desktop-ui/api.js`、`llm-settings.js`、`llm-settings.css`、`locales/zh.json`、`locales/en.json` 以及后端 `i18n/messages/{zh,en}.json`：实现三卡片连接方式切换（API Key / ChatGPT 登录 / CLI 模式）与窄屏折叠布局、CLI 工具预设卡片、本地安装检测徽章与重新检测操作、可选可执行文件路径输入、模型留空默认与温度不适用说明、共享代理的 CLI 透传提示、草稿脏态与请求代次失效保护，确保完整键盘访问与非仅颜色状态表达；在 `self-analyst-app/src/test/js/` 补充 CLI 模式 UI 测试并运行 Node 测试套件（`node --test self-analyst-app/src/test/js/*.test.mjs` 或 Maven 前端测试目标）验证。
- [x] 5.2 同步更新 `docs/llm-settings.md`、`docs/architecture.md`、`README.zh-CN.md` 与 `README.md`（核对英文 `README.md` 保持纯英文、中文 `README.zh-CN.md` 同步覆盖），说明 CLI 模式支持范围、安全隔离边界、新增配置键/环境变量与测试注意事项。

## 6. 全量验证与规格同步

- [x] 6.1 在仓库根目录执行跨模块全量测试 `mvn test` 与 OpenSpec 严格校验 `openspec validate "add-cli-llm-provider" --strict`，确认所有 JUnit 5 与桌面 UI Node 测试通过且无规格校验问题。
- [x] 6.2 在桌面浏览器中完成三模式切换、CLI 检测/模型发现/最小生成测试与窄屏布局的本地手动验证，检查 `git diff`（确认无无关修改、`README.md` 纯英文、敏感信息不落盘）后同步更新主规格并准备归档。
