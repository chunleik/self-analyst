# SelfAnalyst

[English](README.md) | **简体中文**

[下载 Windows 版](https://github.com/chunleik/self-analyst/releases) · [官网](https://chunleik.github.io/self-analyst/zh-CN/) · [v0.6.1 发布说明](docs/releases/v0.6.1.md)

SelfAnalyst 在本机记录你用过的应用、窗口标题和使用时长，按时间排列成活动时间轴。
无需配置模型就能回顾一天的工作。接入模型后，你可以问“**这周我主要做了什么？**”，再让助手把回答整理成周报。

![SelfAnalyst 桌面端会话界面](docs/mockups/desktop-chat-screenshot.png)

## 核心功能

- **回顾一天的工作。** 在[看板时间轴](docs/activity-statistics.md)按日期查看活动。每天从本地时间 04:00 开始统计。
  看板会标出部分摘要。即使没有模型，也可以在本地[修复失败的摘要](docs/summary-repair.md)。
- **围绕活动提问。** 从时间轴条目继续追问，或在会话中选择、粘贴、拖入 PNG/JPEG 图片。
  每条消息最多 4 张，每张不超过 5 MiB 和 2000 万像素，合计不超过 20 MiB。
- **生成工作报告。** 让助手制作表格、Word 报告或演示文稿，在会话中继续修改，再从[文件卡片](docs/document-generation.md)另存为副本。
- **整理项目与知识。** 把不同日期的活动关联到项目、主题和目标。对于助手保存在长期记忆中的信息，可以在会话中要求更正或忘记。
- **接入工具与邮箱。** 在**配置 → 连接与工具**中审阅 [MCP 工具](docs/integrations.md)并确认调用。邮箱授权后才会启用。
  [邮箱预设](docs/mail-integration.md)支持 QQ、163、126 和可使用应用专用密码的个人 Gmail 账户。

### v0.6.1 之后合入 `main` 的功能

以下功能**不包含在 v0.6.1 下载包中**。

- **[文件附件](openspec/specs/chat-file-attachments/spec.md)**　可将文本、Markdown、代码、PDF、DOCX、XLSX 或 PPTX 与图片一起发送。
  每条消息最多 4 个文件，单个不超过 10 MiB，合计不超过 25 MiB。也可以只发文件，再在同一会话中追问。
- **[定时任务](openspec/specs/scheduled-tasks/spec.md)**　试试“每周五下午五点总结我这周的工作”。确认计划后保持应用运行，结果会发到会话中。
  外部 MCP 工具需要按任务单独授权。无人值守时不能访问邮箱或使用写入工具。
- **[个人知识](docs/personal-ontology.md)**　基于 `DAY` 级摘要在主工作区直接使用「AI 智能整理」（先预聚类再全量历史扇出），支持离线高置信度批量确认、手动按规则批量预整理及暂留项管理，整理结果可预览、可撤销。
  “知识”页签默认隐藏，可在**配置 → 高级配置**中勾选“显示知识界面”，或设置 `desktop.knowledge.enabled = true`。

## 快速开始

1. 从 [GitHub Releases](https://github.com/chunleik/self-analyst/releases) 下载 **Windows 10/11** 安装包或免安装 ZIP。
   完成安装，或解压 ZIP 后运行 `SelfAnalyst.exe`。两种包均自带 Java 运行环境。目前尚无 macOS 安装包。
2. 打开**看板**查看逐步积累的活动记录。在**配置 → 隐私**中设置敏感应用和网站的排除规则。
   关闭窗口后应用仍会运行，完全退出请使用系统托盘菜单。
3. 如需聊天或 AI 摘要，打开**配置 → 模型设置**，填写 **API Key**，选择 **ChatGPT 登录**（预览）并在浏览器中授权，或选择 **CLI 模式**调用本机已登录的 Codex CLI / Antigravity CLI（`agy`）/ Claude Code CLI。
   选好模型（CLI 模式可留空使用默认模型）后点击**保存并应用**。
4. 在**会话**中问“今天哪件事花的时间最多？”，再追问“把它整理成一段简短的工作日志。”

ChatGPT 登录取决于账户资格和模型访问权限。订阅不包含 API 额度。登录成功后，所选模型仍可能无法生成回复。
CLI 模式复用本机已安装 CLI 的登录态与额度，每次调用在独立空沙箱目录运行并禁用 CLI 内置文件/命令工具，不读取他方凭据文件。
可选的生成测试会消耗服务端用量。详见[模型设置指南](docs/llm-settings.md)。

> **升级前请完全退出应用并[备份数据](docs/runtime-storage.md)。**
> 两种安装方式默认都使用 `%LOCALAPPDATA%\com.selfanalyst.desktop`。
> 旧 Wiki 数据库迁移到 schema 6（仅保留半天/日/周/月四个活跃层级并生成 `llm-wiki.db.before-level-prune-v6.bak` 备份）后，旧版无法打开。请保留兼容的升级前备份，以便降级。

## 隐私与数据边界

活动历史保存在本机。使用模型时，应用会将相关输入发送到你配置的服务。分享敏感数据前，请阅读[隐私说明](PRIVACY.md)。

| 数据来源 | 如何处理 |
| --- | --- |
| 窗口活动 | 内容事件只保存允许的标题字段。后台采集不保存截图、正文、控件树、OCR 或音频。 |
| 监控目录 | 只监控你指定的目录。采集器记录文件元数据，除解析 `.gitignore` 外不读取文件正文。 |
| 会话附件 | 你主动发送的图片可能传给模型。`main` 还会在本地提取附件文本，可能将正文、预览或按需读取的片段发送给模型。应用排除规则不会自动遮盖附件内容。 |
| 邮箱 | 读取正文需单独授权，向模型提供邮件数据也需征得同意。邮件可能留在会话历史中，不参与自动长期记忆提炼。保存草稿和发信默认关闭，每封都需确认。 |

在**配置 → 隐私**中，选择**不采集**会停止记录该应用新的窗口和内容事件，选择**仅对模型隐藏**则继续保留本地记录。
两种模式都会从新的模型请求中排除匹配的历史和后续事件。网站规则隐藏匹配的标题和主机名，浏览器采集仍会继续。
保存规则不会删除历史、改写摘要或改变执行中的请求。时长统计仍可能包含已隐藏的活动。
没有可识别标记的无痕窗口可能无法被检测到，请手动添加敏感网站。

ChatGPT 令牌保存在独立于 TOML 的文件中，仅当前用户有权访问，没有应用层加密。同一用户运行的其他进程仍可读取。
邮箱凭据保存在 Windows 凭据管理器中。[Langfuse 开发者观测](docs/developer-observability.md)默认关闭。

## 配置

配置文件默认位于运行目录下的 `data/config/config.toml`。显式 TOML 配置优先于环境变量，环境变量优先于默认值。
使用外部编辑器修改后，请重启后端或在应用内重新保存。配置界面会标明哪些设置需要重启。

| 配置键 | 环境变量 | 默认值 |
| --- | --- | --- |
| `llm.base-url` | `LLM_BASE_URL` | `https://api.openai.com/v1` |
| `llm.model` | `LLM_MODEL` | `gpt-4o` |
| `llm.api-key` | `OPENAI_API_KEY` | 空 |
| `llm.provider` | `LLM_PROVIDER` | `api-key` |
| `llm.cli-backend` | `LLM_CLI_BACKEND` | `codex` |
| `llm.cli-command` | `LLM_CLI_COMMAND` | 空 |
| `llm.cli-model` | `LLM_CLI_MODEL` | 空 |
| `llm.proxy` | `LLM_PROXY` | `system` |
| `events.mode` | `EVENTS_MODE` | `embedded` |
| `events.port` | — | `5700` |

保存模型设置后，新会话和摘要任务会采用新配置。OpenAI-compatible Base URL 支持 `/v1` 以及 Google AI Studio（`https://generativelanguage.googleapis.com/v1beta/openai`）等非 `/v1` 路径前缀。`llm.proxy` 默认自动跟随系统代理或 `HTTPS_PROXY`/`HTTP_PROXY` 环境变量，也可设为 `direct` 或 `http://host:port`，作用于 API Key、ChatGPT、CLI 子进程代理环境与 Embedding 远端请求（本机回环始终直连）。ChatGPT 单独选择账户和模型，CLI 模式单独选择内置 CLI 预设、可选绝对路径与模型（可留空默认），Embedding 始终使用独立的 API Key 配置。
切换界面语言时，将 `app.language` 设为 `auto`（默认）、`en` 或 `zh`，然后重启应用。详见[用户配置规格](openspec/specs/user-configuration/spec.md)。

## 开发与构建

在仓库根目录运行以下命令。需要 JDK 21、Maven 3.9+ 和 Node.js 20+。
Windows 桌面壳和无障碍边车还需要 Rust 稳定版与 Cargo。

```powershell
mvn test                         # 运行 JUnit 与桌面 UI 测试
mvn package -DskipTests          # 构建 JAR
cargo test --manifest-path self-analyst-axsidecar/Cargo.toml
cargo check --manifest-path self-analyst-desktop/src-tauri/Cargo.toml
```

[Windows 发布工作流](.github/workflows/windows-release.yml)统一构建免安装 ZIP 和 NSIS 安装包，并生成 SHA-256 校验和。
本地构建可参考[脚本说明](scripts/README.md)。

| 模块 | 职责 |
| --- | --- |
| `self-analyst-app` | 启动编排、智能体、桌面 API 和界面 |
| `self-analyst-events` | 嵌入式事件服务、存储与迁移 |
| `self-analyst-content` | 前台窗口和上下文标题 |
| `self-analyst-file` | 指定目录中的文件元数据 |
| `self-analyst-mail` | 邮件读取与发送 |
| `self-analyst-wiki` | 活动摘要与索引 |
| `self-analyst-ontology` | 实体、关系与本地知识查询 |
| `self-analyst-axsidecar` | Windows UI Automation 无障碍边车 |
| `self-analyst-desktop` | Tauri 桌面壳 |

## 文档

[文档与规格索引](docs/README.md) · [架构](docs/architecture.md) ·
[测试与集成验证](docs/testing.md) · [摘要质量评测](docs/summary-quality-evaluation.md) ·
[官网预览与发布](docs/website.md)

## 贡献

欢迎提交缺陷报告、功能建议和 PR。动手前请阅读[贡献指南](CONTRIBUTING.md)和[行为准则](CODE_OF_CONDUCT.md)。
现行行为契约以 [OpenSpec 主规格](openspec/specs/) 为准。安全漏洞请按[安全策略](SECURITY.md)私密报告。

## 许可证

[Apache License 2.0](LICENSE) · [NOTICE](NOTICE) · [第三方声明](THIRD-PARTY-NOTICES.md)
