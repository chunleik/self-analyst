package com.selfanalyst;

import com.selfanalyst.agent.SelfAnalystAgent;
import com.selfanalyst.events.EventServer;
import com.selfanalyst.events.watcher.WatcherManager;
import com.selfanalyst.config.Config;
import com.selfanalyst.config.PrivacyRuntime;
import com.selfanalyst.content.ContentWatcher;
import com.selfanalyst.desktop.DesktopServer;
import com.selfanalyst.desktop.controller.DesktopFileController;
import com.selfanalyst.desktop.store.ContentEventV2Migration;
import com.selfanalyst.desktop.store.UserConfigStore;
import com.selfanalyst.usage.UsageMeter;
import com.selfanalyst.wiki.*;
import com.selfanalyst.wiki.semantic.*;
import com.selfanalyst.file.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class AppSession implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AppSession.class);
    private final Config config;
    private final PrivacyRuntime privacyRuntime;
    private UsageMeter usageMeter;
    private SelfAnalystAgent agent;
    private EventServer eventServer;
    private final String desktopToken;
    private final Runnable desktopShutdownSignal;
    private WatcherManager watcherManager;
    private ContentWatcher contentWatcher;
    private DesktopServer desktopServer;
    private WikiStore wikiStore;
    private WikiGenerationStore wikiGenerationStore;
    private WikiSummaryPipeline wikiSummaryPipeline;
    private WikiWorker wikiWorker;
    private WikiSummaryWatcher wikiSummaryWatcher;
    private WikiSemanticIndex wikiSemanticIndex;
    private WikiEmbeddingWorker wikiEmbeddingWorker;
    private FileWatchStore fileWatchStore;
    private FileTools fileTools;
    private FileIndexWorker fileIndexWorker;
    private FileWatcher fileWatcher;
    private PathFilter filePathFilter;
    private boolean fileWatchEnabled;
    private List<Path> fileWatchRoots = List.of();
    private String fileWatchStartupReason;
    private String fileWatchStartupError;
    private String fileWatchInitializationError;
    private boolean contentPersistenceReady = true;
    private String contentMigrationError;
    private final AtomicBoolean closed = new AtomicBoolean();
    // 当前部分工作线程的 shutdown 是有界等待，不能证明所有写入已经结束。
    // 生产会话的锁因此保留至 JVM 退出，由 OS 释放，不在 close 中提前释放。
    private RuntimeStorageGuard runtimeStorage;
    private static final List<RuntimeStorageGuard> PROCESS_STORAGE_LEASES =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    private record Prepared(RuntimeStorageGuard guard, Config config, UserConfigStore store) {}

    private static Prepared prepare() throws IOException {
        RuntimeStorageGuard guard = RuntimeStorageGuard.acquire(Path.of("data"));
        try {
            Config config = Config.load();
            if (config.eventsEmbedded()) {
                try (var migration = new com.selfanalyst.events.store.MergedStorageMigration(
                        config.eventsDataDir(), config.eventsRawDir(), () -> {
                            try { guard.publishMergedFormat(); }
                            catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
                        })) {
                    guard.publishMergedFormat();
                }
            }
            Prepared prepared = new Prepared(guard, config, new UserConfigStore(Config.resolveConfigDir()));
            PROCESS_STORAGE_LEASES.add(guard);
            return prepared;
        } catch (IOException | RuntimeException | Error failure) {
            guard.close();
            throw failure;
        }
    }

    public AppSession() throws IOException {
        this(null, () -> {});
    }

    /**
     * Desktop lifecycle routes must be in place before the HTTP server starts, so the
     * token and shutdown signal are supplied up front rather than registered later.
     */
    public AppSession(String desktopToken, Runnable desktopShutdownSignal) throws IOException {
        this(desktopToken, desktopShutdownSignal, prepare());
    }

    private AppSession(String desktopToken, Runnable desktopShutdownSignal, Prepared prepared) throws IOException {
        this(desktopToken, desktopShutdownSignal, prepared.config(), prepared.store());
        runtimeStorage = prepared.guard();
        if (eventServer != null) {
            try { runtimeStorage.publishMergedFormat(); }
            catch (IOException failure) { close(); throw failure; }
        }
    }

    AppSession(String desktopToken, Runnable desktopShutdownSignal, Config initialConfig,
               UserConfigStore userConfigStore) throws IOException {
        this.desktopToken = desktopToken;
        this.desktopShutdownSignal =
                desktopShutdownSignal != null ? desktopShutdownSignal : () -> {};
        this.config = initialConfig;
        this.privacyRuntime = new PrivacyRuntime(config);
        userConfigStore.application(config).attachPrivacy(next -> privacyRuntime.apply(
                next.collectionExcludeApps(), next.wikiExcludeApps(), next.wikiExcludeSites()));
        try {
            this.usageMeter = new UsageMeter(config, config.memoryDir());
            if (config.eventsEmbedded()) {
                prepareEmbeddedAW();
            }
            if (!com.selfanalyst.config.LlmSettings.from(config).available()) {
                log.warn("LLM 连接未配置，Agent 对话功能不可用。");
            }

            // Wiki store
            if (config.wikiEnabled()) {
                try {
                    wikiStore = new WikiStore(config.memoryDir().resolve("llm-wiki.db"));
                    log.info("WikiStore 已初始化");
                } catch (Exception e) {
                    log.warn("WikiStore 初始化失败，Wiki 功能不可用: {}", e.getMessage());
                    wikiStore = null;
                }
            }

            // Wiki semantic index + embedding
            EmbeddingClient embeddingClient = null;
            if (wikiStore != null && config.embeddingEnabled() && config.wikiSemanticEnabled()) {
                try {
                    wikiSemanticIndex = new WikiSemanticIndex(config.wikiSemanticIndexDir(),
                            config.embeddingDimensions());
                    try {
                        wikiSemanticIndex.deleteByLevels(List.of("HOUR", "BIWEEK"));
                    } catch (Exception cleanupError) {
                        log.warn("清理退役语义索引文档失败: {}", cleanupError.getMessage());
                    }
                    if (config.embeddingApiKey() != null && !config.embeddingApiKey().isBlank()) {
                        var appConfig = userConfigStore.application(config);
                        embeddingClient = new OpenAiCompatibleEmbeddingClient(
                                config.embeddingBaseUrl(), config.embeddingApiKey(),
                                config.embeddingModel(), config.embeddingDimensions(),
                                Duration.ofSeconds(30), config.embeddingSendEncodingFormat(),
                                usageMeter, appConfig::currentProxy, com.selfanalyst.config.ModelProxy::selector);
                        log.info("Embedding client 已初始化 (model={})", config.embeddingModel());
                    }
                } catch (Exception e) {
                    log.warn("语义索引初始化失败，语义检索不可用: {}", e.getMessage());
                    wikiSemanticIndex = null;
                    embeddingClient = null;
                }
            }

            // WikiTools with optional semantic support
            WikiTools wikiTools = null;
            if (wikiStore != null) {
                wikiTools = new WikiTools(wikiStore, wikiSemanticIndex, embeddingClient,
                        config.wikiSemanticTopK());
            }



            // Metadata-only file store + tools (SPEC-FILE-001/050/060).
            fileTools = null;
            fileWatchEnabled = config.fileWatchEnabled();
            fileWatchRoots = List.copyOf(parseWatchRoots(config.fileWatchPaths()));
            try {
                if (config.fileWatchConfigurationError() != null) {
                    throw new IllegalArgumentException(config.fileWatchConfigurationError());
                }
                int purgedLegacyIndexFiles = LegacyFileSemanticIndexPurger.purge(
                        config.legacyFileSemanticIndexDir());
                if (purgedLegacyIndexFiles > 0) {
                    log.info("已清理旧文件内容语义索引 ({} 个索引文件)", purgedLegacyIndexFiles);
                }
                // The store and FileTools stay available while collection is disabled so the
                // dedicated settings page can enable the complete pipeline without a restart.
                fileWatchStore = new FileWatchStore(config.memoryDir().resolve("file-watch.db"));
                FileFilterConfig filterConfig = FileFilterConfig.parse(
                        config.fileWatchMaxFileSizeKb(),
                        FileFilterConfig.splitCsv(config.fileWatchExcludeDirs()),
                        FileFilterConfig.splitCsv(config.fileWatchExcludeGlobs()),
                        FileFilterConfig.splitCsv(config.fileWatchExtensions()),
                        config.fileWatchRespectGitIgnore());
                filePathFilter = new PathFilter(filterConfig);
                fileTools = new FileTools(fileWatchStore);
                fileTools.updateWatchRoots(List.of());
                log.info("FileWatchStore 已初始化 ({} 个已配置目录)", fileWatchRoots.size());
            } catch (Exception e) {
                fileWatchInitializationError = e.getMessage();
                fileWatchStartupReason = "initialization_failed";
                fileWatchStartupError = fileWatchInitializationError;
                log.warn("文件监控初始化失败，文件功能不可用: {}", e.getMessage());
                if (fileWatchStore != null) {
                    fileWatchStore.close();
                }
                fileWatchStore = null;
                filePathFilter = null;
                fileTools = null;
            }

            SelfAnalystAgent a = null;
            try {
                a = new SelfAnalystAgent(config, wikiStore, wikiTools, userConfigStore, fileTools,
                        usageMeter, privacyRuntime.modelPolicy());
            } catch (Exception e) {
                log.warn("Agent 初始化失败 (API key 无效?): {}", e.getMessage());
            }
            this.agent = a;

            // Wiki embedding worker
            if (wikiStore != null && wikiSemanticIndex != null && embeddingClient != null) {
                try {
                    wikiEmbeddingWorker = new WikiEmbeddingWorker(wikiStore, wikiSemanticIndex,
                            embeddingClient, config.embeddingModel(), config.embeddingDimensions(),
                            config.wikiWorkerIntervalSeconds());
                    wikiEmbeddingWorker.start();
                    log.info("WikiEmbeddingWorker 已启动");
                } catch (Exception e) {
                    log.warn("WikiEmbeddingWorker 启动失败: {}", e.getMessage());
                    wikiEmbeddingWorker = null;
                }
            }

            // Wiki summarization worker
            if (wikiStore != null && a != null && eventServer != null
                    && contentPersistenceReady && eventServer.projectionReady()) {
                try {
                    wikiGenerationStore = new WikiGenerationStore(config.memoryDir().resolve("wiki-generation.db"));
                    drainRetiredGenerationPeriods(wikiStore, wikiGenerationStore, config.memoryDir());
                    WikiFactBuilder factBuilder = new WikiFactBuilder(
                            eventServer.eventStore(), config.wikiPromptMaxContentChars(), () -> 0L,
                            privacyRuntime.modelPolicy());
                    SelfAnalystAgent summaryAgent = a;
                    wikiSummaryPipeline = new WikiSummaryPipeline(() -> {
                        SelfAnalystAgent.PlainTask task = summaryAgent.plainTask();
                        return new WikiSummaryPipeline.Session() {
                            public String complete(String prompt, Duration timeout) { return task.complete(prompt, timeout); }
                            public WikiSummaryPipeline.Completion completeDetailed(String prompt, Duration timeout) {
                                return task.completeDetailed(prompt, timeout);
                            }
                            public void preflight() { task.preflight(); }
                            public String identity() { return task.cacheIdentity(); }
                            public String configurationRevision() { return task.configurationRevision(); }
                            public int overheadChars() { return task.requestOverheadChars(); }
                            public long estimateInputTokens(String prompt) { return task.estimateInputTokens(prompt); }
                            public void close() { task.close(); }
                        };
                    }, new WikiSummaryPipeline.Limits(config.wikiPromptMaxContentChars(),
                            config.wikiSummaryMaxRequestChars(), config.wikiSummaryMaxCalls()),
                            wikiGenerationStore, new WikiGenerationStore.BudgetLimits(config.wikiSummaryPeriodMaxCalls(),
                                    config.wikiSummaryPeriodMaxTokens(), config.wikiSummaryOutputTokenReserve()));
                    wikiWorker = new WikiWorker(wikiStore, factBuilder, wikiSummaryPipeline,
                            ZoneId.systemDefault(),
                            Duration.ofMinutes(3),
                            config.wikiWorkerIntervalSeconds(),
                            config.wikiBackfillEnabled(),
                            wikiEmbeddingWorker, java.time.Instant::now, privacyRuntime.modelPolicy());
                    wikiWorker.start();
                    log.info("WikiWorker 已启动");
                } catch (Exception e) {
                    log.warn("WikiWorker 启动失败: {}", e.getMessage());
                }
            }

            // Wiki summary buckets (feeds halfday/daily axes in AW timeline)
            if (wikiStore != null) {
                drainRetiredGenerationPeriods(wikiStore, wikiGenerationStore, config.memoryDir());
            }
            if (wikiStore != null && eventServer != null && eventServer.projectionReady()) {
                try {
                    wikiSummaryWatcher = new WikiSummaryWatcher(wikiStore,
                            eventServer.bucketStore(), eventServer.eventStore());
                    wikiSummaryWatcher.start();
                    log.info("WikiSummaryWatcher 已启动");
                } catch (Exception e) {
                    log.warn("WikiSummaryWatcher 启动失败: {}", e.getMessage());
                }
            }

            if (eventServer != null) {
                var memoryStore = agent != null ? agent.memory() : null;
                desktopServer = new DesktopServer(config, agent,
                        eventServer.eventStore(), memoryStore,
                        watcherManager, contentWatcher,
                        contentPersistenceReady, contentMigrationError,
                        fileWatchStore, this::fileCollectorState, this::applyFileWatchSettings,
                        userConfigStore, wikiStore, wikiGenerationStore, privacyRuntime);
                desktopServer.statusController().setRawStatusSupplier(eventServer::rawStatus);
                eventServer.configureRoutes(desktopServer::registerRoutes);
                eventServer.registerWebUi();
                eventServer.start();
                log.info("嵌入式 AW 服务已启动 (端口 {})", eventServer.port());
                startEmbeddedCollectors();
                log.info(desktopUiStartupLogMessage(eventServer.port()));
            }

            // Metadata-only workers do not depend on Agent or LLM availability.
            applyFileWatchSettings(fileWatchEnabled, fileWatchRoots);
        } catch (RuntimeException | Error failure) {
            try { close(); } catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private void prepareEmbeddedAW() {
        try {
            eventServer = new EventServer(
                    config.eventsDataDir(), config.eventsRawDir(), config.eventsPort(),
                    config.eventsRawQueryMaxRangeDays(), config.eventsRawQueryMaxPageSize(),
                    config.eventsRawLowDiskWarnBytes(), config.eventsRawLowDiskBlockBytes(),
                    config.eventsRawProjectorBatchSize(),
                    config.eventsRawIntegrityStartupScope() == com.selfanalyst.config.RawIntegrityPolicy.ALL);
            try {
                var migration = ContentEventV2Migration.migrate(eventServer.db());
                contentPersistenceReady = migration.ready();
                log.info("内容事件标题化迁移完成 (scanned={}, sanitized={})",
                        migration.scanned(), migration.sanitized());
            } catch (Exception migrationFailure) {
                contentPersistenceReady = false;
                contentMigrationError = migrationFailure.getMessage();
                log.error("内容事件标题化迁移失败，内容采集与 Wiki 已禁用: {}",
                        contentMigrationError);
            }
            registerDesktopLifecycle();
            watcherManager = new WatcherManager(
                    "http://localhost:" + config.eventsPort(), privacyRuntime.captureExcluded());
            if (config.collectWindow()) {
                watcherManager.addWindowWatcher();
            }
            if (config.collectAfk()) {
                watcherManager.addAfkWatcher();
            }
            try {
                if (config.collectTitle() && contentPersistenceReady) {
                    contentWatcher = new ContentWatcher("http://localhost:" + config.eventsPort(),
                            config.titlePollIntervalMs(), privacyRuntime.captureExcluded());
                } else if (!contentPersistenceReady) {
                    log.warn("上下文标题识别因历史数据迁移失败而禁用");
                } else {
                    log.info("上下文标题识别已按配置禁用 (events.collection.title.enabled=false)");
                }
            } catch (Exception e2) {
                log.warn("上下文标题识别未启动: {}", e2.getMessage());
            }
        } catch (Exception e) {
            if (e instanceof com.selfanalyst.events.raw.RawStartupIntegrityException integrityFailure) {
                throw integrityFailure;
            }
            throw new IllegalStateException("事件存储启动失败，已阻止采集；请检查数据格式和迁移状态", e);
        }
    }

    private void startEmbeddedCollectors() {
        watcherManager.startAll();
        if (contentWatcher != null) {
            try {
                contentWatcher.start();
                log.info("上下文标题识别已启动 (UIA)");
            } catch (Exception failure) {
                log.warn("上下文标题识别未启动: {}", failure.getMessage());
            }
        }
    }

    static String desktopUiStartupLogMessage(int port) {
        return "Desktop UI 已就绪: http://localhost:" + port + "/desktop-ui/";
    }

    public Config config() { return config; }
    public SelfAnalystAgent agent() { return agent; }

    private void registerDesktopLifecycle() {
        String token = desktopToken;
        Runnable shutdownSignal = desktopShutdownSignal;
        if (eventServer == null || token == null || token.isBlank()) {
            return;
        }
        eventServer.configureRoutes(routes -> {
            routes.get("/desktop/session", ctx -> {
                if (!token.equals(ctx.queryParam("token"))) {
                    ctx.status(403).json(java.util.Map.of("error", "Invalid desktop session token"));
                    return;
                }
                ctx.header("Set-Cookie", desktopSessionCookie(token));
                ctx.redirect("/desktop-ui/");
            });
            routes.get("/desktop/lifecycle/health", ctx -> {
                if (!token.equals(ctx.header("X-SelfAnalyst-Token"))) {
                    ctx.status(403);
                    return;
                }
                ctx.status(204);
            });
            routes.post("/desktop/lifecycle/shutdown", ctx -> {
                if (!token.equals(ctx.header("X-SelfAnalyst-Token"))) {
                    ctx.status(403);
                    return;
                }
                ctx.status(202).json(java.util.Map.of("accepted", true));
                Thread.ofPlatform().name("desktop-shutdown-signal").start(() -> {
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    shutdownSignal.run();
                });
            });
        });
    }

    static String desktopSessionCookie(String token) {
        return "self_analyst_session=" + token
                + "; Path=/desktop; HttpOnly; SameSite=Strict";
    }

    private synchronized void applyFileWatchSettings(boolean enabled, List<Path> requestedRoots) {
        if (closed.get()) {
            throw new IllegalStateException("SelfAnalyst 正在关闭，无法更新文件采集设置");
        }
        stopFileWatchWorkers();
        fileWatchEnabled = enabled;
        fileWatchRoots = requestedRoots == null ? List.of() : requestedRoots.stream()
                .map(path -> path.toAbsolutePath().normalize())
                .distinct()
                .toList();
        fileWatchStartupReason = null;
        fileWatchStartupError = null;
        if (fileTools != null) fileTools.updateWatchRoots(List.of());
        if (!enabled) {
            log.info("文件采集已在运行时禁用");
            return;
        }
        if (fileWatchRoots.isEmpty()) {
            fileWatchStartupReason = "paths_unavailable";
            log.warn("文件采集已启用，但没有可用的监控目录");
            return;
        }
        if (fileWatchStore == null || filePathFilter == null) {
            fileWatchStartupReason = "initialization_failed";
            fileWatchStartupError = fileWatchInitializationError;
            return;
        }
        if (!filePathFilter.hasAllowedExtensions()) {
            fileWatchStartupReason = "extensions_required";
            log.warn("文件采集已启用，但扩展名白名单为空；使用 * 可显式允许全部类型");
            return;
        }
        if (fileTools != null) fileTools.updateWatchRoots(fileWatchRoots);
        try {
            fileWatchStartupReason = "starting";
            fileIndexWorker = new FileIndexWorker(fileWatchStore, filePathFilter,
                    fileWatchRoots, config.fileWatchWorkerIntervalSeconds());
            fileIndexWorker.start();

            String fileHeartbeatUrl = "http://localhost:" + config.eventsPort();
            fileWatcher = new FileWatcher(fileWatchStore, filePathFilter, fileWatchRoots,
                    fileHeartbeatUrl, config.fileWatchDebounceSeconds(),
                    config.fileWatchHeartbeatThrottleSeconds(),
                    fileIndexWorker::requestReconcile);
            fileWatcher.start();
            log.info("文件采集配置已在运行时生效 ({} 个监控目录)", fileWatchRoots.size());
        } catch (Exception e) {
            fileWatchStartupReason = "worker_start_failed";
            fileWatchStartupError = e.getMessage();
            log.warn("文件监控 worker 启动失败: {}", e.getMessage());
            stopFileWatchWorkers();
            if (fileTools != null) fileTools.updateWatchRoots(List.of());
        }
    }

    private synchronized DesktopFileController.CollectorState fileCollectorState() {
        boolean watcherRunning = fileWatcher != null && fileWatcher.isRunning();
        boolean indexWorkerRunning = fileIndexWorker != null && fileIndexWorker.isRunning();
        if ("starting".equals(fileWatchStartupReason) && watcherRunning && indexWorkerRunning) {
            fileWatchStartupReason = null;
            fileWatchStartupError = null;
        } else if ("starting".equals(fileWatchStartupReason)
                && fileWatcher != null && fileWatcher.isRegistrationComplete() && !watcherRunning) {
            fileWatchStartupReason = "worker_start_failed";
            fileWatchStartupError = fileWatcher.registrationError();
        }
        return new DesktopFileController.CollectorState(
                fileWatchEnabled,
                fileWatchRoots,
                watcherRunning,
                indexWorkerRunning,
                fileWatchStartupReason,
                fileWatchStartupError);
    }

    private void stopFileWatchWorkers() {
        if (fileWatcher != null) {
            fileWatcher.shutdown();
            fileWatcher = null;
        }
        if (fileIndexWorker != null) {
            fileIndexWorker.shutdown();
            fileIndexWorker = null;
        }
    }

    public void saveAndShutdown() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (desktopServer != null) desktopServer.stopScheduledTasks();
        if (desktopServer != null) desktopServer.stopSummaryEnhancement();
        if (agent != null) agent.beginShutdown();
        boolean interrupted = Thread.interrupted();
        try {
            try {
                if (agent != null) {
                    agent.saveMemory();
                }
            } catch (IOException e) {
                log.warn("memory not saved: {}", e.getMessage());
            }
            synchronized (this) {
                stopFileWatchWorkers();
                if (fileWatchStore != null) {
                    fileWatchStore.close();
                }
            }
            if (wikiSummaryWatcher != null) {
                wikiSummaryWatcher.shutdown();
            }
            if (wikiWorker != null) {
                wikiWorker.shutdown();
            }
            if (wikiSummaryPipeline != null) {
                interrupted |= Thread.interrupted();
                while (!wikiSummaryPipeline.awaitIdle(Duration.ofSeconds(5))) {
                    interrupted |= Thread.interrupted();
                    log.debug("等待 Wiki 已发出请求完成结算后关闭存储");
                }
            }
            if (wikiEmbeddingWorker != null) {
                wikiEmbeddingWorker.shutdown();
            }
            if (desktopServer != null) desktopServer.closeOntology();
            // Workers settle their last call and checkpoint before any database or usage writer closes.
            if (agent != null) {
                agent.close();
            }
            if (usageMeter != null) {
                usageMeter.flush();
            }
            if (wikiGenerationStore != null) {
                wikiGenerationStore.close();
            }
            if (wikiSemanticIndex != null) {
                wikiSemanticIndex.close();
            }
            if (wikiStore != null) {
                wikiStore.close();
            }
            if (desktopServer != null) {
                desktopServer.shutdown();
            }
            shutdownEmbeddedAW();
        } finally {
            if (agent != null) {
                agent.close();
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void shutdownEmbeddedAW() {
        if (contentWatcher != null) {
            contentWatcher.shutdown();
        }
        if (watcherManager != null) {
            watcherManager.stopAll();
        }
        if (eventServer != null) {
            eventServer.stop();
        }
    }

    /** Idempotently purges retired HOUR/BIWEEK periods from wiki-generation.db and clears pending keys. */
    static void drainRetiredGenerationPeriods(WikiStore wikiStore, WikiGenerationStore existingStore, Path memoryDir) {
        try {
            List<String> retired = wikiStore.retiredPeriodKeys();
            if (retired.isEmpty()) return;
            if (existingStore != null) {
                existingStore.purgePeriods(retired);
                wikiStore.clearRetiredPeriodKeys();
                log.info("已清理 {} 个退役 Wiki 周期的生成记录", retired.size());
                return;
            }
            Path genDb = memoryDir.resolve("wiki-generation.db");
            if (java.nio.file.Files.exists(genDb)) {
                try (WikiGenerationStore temp = new WikiGenerationStore(genDb)) {
                    temp.purgePeriods(retired);
                }
            }
            wikiStore.clearRetiredPeriodKeys();
            log.info("已清理 {} 个退役 Wiki 周期的待处理记录", retired.size());
        } catch (Exception e) {
            log.warn("清理退役 Wiki 周期生成记录失败（下次启动将重试）: {}", e.getMessage());
        }
    }

    /** Parse comma-separated absolute watch paths into existing directories (SPEC-FILE-001). */
    static List<Path> parseWatchRoots(String csv) {
        List<Path> roots = new ArrayList<>();
        if (csv == null || csv.isBlank()) return roots;
        for (String p : csv.split(",")) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) continue;
            try {
                Path path = Path.of(trimmed).toAbsolutePath().normalize();
                if (java.nio.file.Files.isDirectory(path)) {
                    roots.add(path);
                } else {
                    log.warn("file.watch.paths 中的目录不存在或不是目录，已跳过: {}", trimmed);
                }
            } catch (java.nio.file.InvalidPathException invalidPath) {
                log.warn("file.watch.paths 中的目录不存在或不是目录，已跳过: {}", trimmed);
            }
        }
        return roots;
    }

    @Override
    public void close() {
        saveAndShutdown();
    }
}
