## 1. WikiWorker 关闭中断处理

- [x] 1.1 在 `self-analyst-wiki/src/main/java/com/selfanalyst/wiki/WikiWorker.java` 引入 `shuttingDown` 标志并在 `processEntry` 中忽略关闭导致的中断写失败，验证 `WikiWorkerTest` 通过
- [x] 1.2 在 `self-analyst-wiki/src/test/java/com/selfanalyst/wiki/WikiWorkerTest.java` 新增正常关闭中断 `PENDING`、正常关闭中断 `FAILED` 重试以及运行期非关闭中断的回归测试，运行 `mvn -pl self-analyst-wiki -am '-Dtest=WikiWorkerTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证通过

## 2. 桌面时间轴可自动重试状态展示

- [x] 2.1 在 `self-analyst-app/src/main/resources/desktop-ui/locales/zh.json` 与 `en.json` 新增 `timeline.historyInterrupted`、`timeline.historyTransport`、`timeline.historyTimeout` 文案，并在 `agent.js` 映射状态及在折叠态展示有效下次重试时间（详情不重复），验证 `i18n-catalog.test.mjs` 与 `summary-load.test.mjs` 通过
- [x] 2.2 在 `self-analyst-app/src/test/js/summary-load.test.mjs` 新增回归测试覆盖上述三种状态文案、折叠态重试时间及 `9999-` 暂停占位不展示，运行 `node --test self-analyst-app/src/test/js/summary-load.test.mjs self-analyst-app/src/test/js/i18n-catalog.test.mjs self-analyst-app/src/test/js/summary-repair.test.mjs` 验证通过

## 3. SummarySnapshotStore Instant 序列化修复

- [x] 3.1 在 `self-analyst-app/src/main/java/com/selfanalyst/desktop/service/SummarySnapshotStore.java` 为 `MAPPER` 注册 `JavaTimeModule` 并禁用 `WRITE_DATES_AS_TIMESTAMPS`，验证 `SummarySnapshotStoreTest` 通过
- [x] 3.2 在 `self-analyst-app/src/test/java/com/selfanalyst/desktop/service/SummarySnapshotStoreTest.java` 新增含 `WikiRepairService.Target` 的序列化与恢复回归测试，运行 `mvn -pl self-analyst-app -am '-Dtest=SummarySnapshotStoreTest,SummaryTimelineAssemblerTest,DesktopSummaryAssemblerTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 验证通过

## 4. 全量验证与 OpenSpec 收尾

- [x] 4.1 运行全量测试 `mvn test` 验证所有 Java 与 Node UI 测试通过
- [x] 4.2 运行 `openspec validate "fix-wiki-shutdown-retry-and-snapshot" --strict`，同步 delta specs 到主规格 `openspec/specs/llm-wiki/spec.md` 与 `openspec/specs/desktop-summary/spec.md`，再次严格校验并归档变更
