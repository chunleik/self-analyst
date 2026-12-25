## 1. 更新项目 Skill

- [x] 1.1 更新 `.agents/skills/reuse-portable-shell/SKILL.md`：扩展 frontmatter `description` 触发场景，补充既有 `.tmp/portable-shell/` 直接复用说明，拆分步骤 4 为停旧换包与 `IsDaemon: true` + `BypassSandbox: true` + `-Wait` 常驻启动，并记录 Windows Job Object 回收子进程树的坑点。
- [x] 1.2 更新 `.agents/skills/reuse-portable-shell/SKILL.md` 验证清单：补充启动约 10–15 秒后检查 `MainWindowHandle`/`MainWindowTitle`、Java 后端进程及 `self-analyst-shell.log` 中 `backend healthy` / `main window created` 的核验命令。

## 2. 校验与归档

- [x] 2.1 运行 `openspec validate "update-portable-shell-launch-skill" --strict` 确认变更产物合法（`skip_specs: true`）。
- [x] 2.2 归档变更并运行 `openspec validate --specs --strict` 确认主规格校验通过。
