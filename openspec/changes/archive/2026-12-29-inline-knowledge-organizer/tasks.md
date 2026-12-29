## 1. 桌面「知识」主工作区重构与文案更新

- [x] 1.1 更新 `self-analyst-app/src/main/resources/desktop-ui/ontology.js`，删除原双栏项目目录/活动卡片流/项目胶囊弹窗、顶部「按项目 / 按日期」切换及右侧滑出抽屉遮罩，改由主工作区直接承载待整理概览、手动启动入口与原地展开的「AI 智能整理」完整流程，保留偏好规则管理、撤销条、覆盖警告与周期说明，并通过 `node --test self-analyst-app/src/test/js/ontology.test.mjs` 验证。
- [x] 1.2 更新 `self-analyst-app/src/main/resources/desktop-ui/ontology.css` 与 `locales/zh.json`、`locales/en.json`，移除废弃样式并完善内联整理主工作区样式与中英文文案，通过 `node --test self-analyst-app/src/test/js/ontology-style.test.mjs` 与 `ontology.test.mjs` 验证无缺失键与样式完整性。

## 2. 回归测试、规格同步与文档更新

- [x] 2.1 更新 `self-analyst-app/src/test/js/ontology.test.mjs` 与 `ontology-style.test.mjs`，覆盖无旧双栏工作区与抽屉、主工作区手动触发原地澄清（开始/自由文本/重选/预览/确认应用/退出/撤销）、无模型降级、偏好规则删除、安全文本渲染及中英文全键检查，运行 `node --test self-analyst-app/src/test/js/ontology.test.mjs self-analyst-app/src/test/js/ontology-style.test.mjs` 全部通过。
- [x] 2.2 同步更新主规格 `openspec/specs/personal-ontology/spec.md` 与用户指南 `docs/personal-ontology.md`（必要时核对 `README.md` / `README.zh-CN.md`），运行 `openspec validate --change inline-knowledge-organizer --strict` 与 `openspec validate --specs` 全部通过。

## 3. 全量验证与本地桌面实测

- [x] 3.1 运行针对性 Java/Node 测试（`mvn -pl self-analyst-app -am '-Dtest=DesktopOntologyHttpTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 与全部桌面 UI Node 测试）确认无回归。
- [x] 3.2 按 `reuse-portable-shell` 流程重新构建 `self-analyst-app.jar`、替换 `.tmp/portable-shell/self-analyst-app.jar` 并重启 `SelfAnalyst.exe`，核对进程与外壳/后端日志正常就绪。
