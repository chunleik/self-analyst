## Why

在 Windows 智能体终端中按 `.agents/skills/reuse-portable-shell/SKILL.md` 的旧命令启动 `SelfAnalyst.exe` 时，由于旧步骤在普通短命令中直接调用 `Start-Process` 后立即退出，命令执行器的 Windows Job Object 会同步终止 `SelfAnalyst.exe` 及其刚拉起的 Java 后端子进程（此时后端尚未完成约 10–15 秒初始化、主窗口尚未创建），导致用户看不到程序窗口。需要把常驻后台启动方式与启动后窗口/日志核验步骤沉淀到项目 skill 中，防止后续重复踩坑。

## What Changes

本变更为纯项目 skill 文档更新（非应用行为变更，设置 `skip_specs: true`）：

- 扩展 `.agents/skills/reuse-portable-shell/SKILL.md` 的触发描述，覆盖本地启动、重启 `SelfAnalyst.exe` 或排查“没看到程序”的场景。
- 补充复用既有 `.tmp/portable-shell/` 与未改代码跳过 `mvn package` 的快捷路径说明。
- 将步骤 4 拆分为「4a. 停止旧进程并替换 JAR」与「4b. 以常驻后台方式启动 `SelfAnalyst.exe`」，明确记录 Windows Job Object 回收子进程树的坑点及 `IsDaemon: true` + `BypassSandbox: true` + `Start-Process ... -WorkingDirectory ... -Wait` 的正确启动方式。
- 更新验证清单，补充启动约 10–15 秒后对 `SelfAnalyst` 进程（含非零 `MainWindowHandle` 与 `MainWindowTitle`）、`java.exe` 后端进程以及 `%LOCALAPPDATA%\com.selfanalyst.desktop\self-analyst-shell.log` 中 `backend healthy` / `main window created` 的核验命令。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

（无。本变更仅更新项目开发 skill 文档，不改变任何产品行为契约，设置 `skip_specs: true`，按条件规则不创建 `design.md`。）

## Impact

- 仅影响 `.agents/skills/reuse-portable-shell/SKILL.md`，不改动业务代码、测试、主规格或依赖。
