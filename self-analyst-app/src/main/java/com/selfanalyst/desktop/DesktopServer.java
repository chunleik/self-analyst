package com.selfanalyst.desktop;

import com.selfanalyst.agent.SelfAnalystAgent;
import com.selfanalyst.events.store.EventStore;
import com.selfanalyst.events.watcher.WatcherManager;
import com.selfanalyst.config.Config;
import com.selfanalyst.content.ContentWatcher;
import com.selfanalyst.desktop.controller.*;
import com.selfanalyst.desktop.service.BehaviorAdviceService;
import com.selfanalyst.desktop.service.ChatSummaryService;
import com.selfanalyst.desktop.service.MemoryExtractionService;
import com.selfanalyst.desktop.service.SummaryService;
import com.selfanalyst.desktop.service.SummarySnapshotStore;
import com.selfanalyst.desktop.store.ChatSessionDeletionCoordinator;
import com.selfanalyst.desktop.store.ChatSessionStore;
import com.selfanalyst.desktop.store.TaskStore;
import com.selfanalyst.desktop.store.UserConfigStore;
import com.selfanalyst.file.FileWatchStore;
import com.selfanalyst.memory.LongTermMemoryService;
import com.selfanalyst.memory.MemoryStore;
import io.javalin.config.RoutesConfig;
import io.javalin.http.ContentType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * Desktop dashboard API server.
 * Registers desktop APIs on the shared event server before it starts.
 */
public class DesktopServer {

    private static final Logger log = LoggerFactory.getLogger(DesktopServer.class);

    private final DesktopAgentController agentCtrl;
    private final DesktopSummaryRepairController repairCtrl;
    private final DesktopConfigController configCtrl;
    private final DesktopPrivacyController privacyCtrl;
    private final DesktopLlmSettingsController llmSettings;
    private final DesktopChatGptController chatGpt;
    private final DesktopCliLlmController cliLlm;
    private final com.selfanalyst.chatgpt.ChatGptSessionService chatGptSessions;
    private final com.selfanalyst.i18n.Lang language;
    private final DesktopTaskController taskCtrl;
    private final DesktopStatusController statusCtrl;
    private final DesktopFileController fileCtrl;
    private final DesktopChatSessionController chatSessionCtrl;
    private final DesktopMemoryController memoryCtrl;
    private final ChatSessionStore chatSessionStore;
    private final DesktopDocumentController documentCtrl;
    private final com.selfanalyst.mcp.McpManager integrations;
    private final DesktopIntegrationController integrationCtrl;
    private final com.selfanalyst.mcp.McpMailManagement mcpMailManagement;
    private final com.selfanalyst.observability.ObservabilityService observability;
    private final DesktopObservabilityController observabilityCtrl;
    private com.selfanalyst.ontology.OntologyService ontology;
    private com.selfanalyst.ontology.OntologyClarificationService ontologyClarification;
    private com.selfanalyst.scheduler.ScheduledTaskService scheduledTasks;
    private DesktopScheduledTaskController scheduledTaskCtrl;

    /**
     * Create and register all desktop API routes.
     *
     * @param config         application configuration
     * @param agent          LLM agent (nullable – chat/summary enhancement disabled when null)
     * @param eventStore     AW event store for querying activity data
     * @param memoryStore    optional memory store for goal context in summaries
     * @param watcherManager optional – for collector status reporting
     * @param contentWatcher optional – for collector status reporting
     */
    public DesktopServer(Config config,
                         SelfAnalystAgent agent,
                         EventStore eventStore,
                         MemoryStore memoryStore,
                         WatcherManager watcherManager,
                         ContentWatcher contentWatcher) {
        this(config, agent, eventStore, memoryStore,
                watcherManager, contentWatcher, true, null);
    }

    public DesktopServer(Config config,
                         SelfAnalystAgent agent,
                         EventStore eventStore,
                         MemoryStore memoryStore,
                         WatcherManager watcherManager,
                         ContentWatcher contentWatcher,
                         boolean contentPersistenceReady,
                         String contentMigrationError) {
        this(config, agent, eventStore, memoryStore, watcherManager, contentWatcher,
                contentPersistenceReady, contentMigrationError,
                null, null, null);
    }

    public DesktopServer(Config config,
                         SelfAnalystAgent agent,
                         EventStore eventStore,
                         MemoryStore memoryStore,
                         WatcherManager watcherManager,
                         ContentWatcher contentWatcher,
                         boolean contentPersistenceReady,
                         String contentMigrationError,
                         FileWatchStore fileWatchStore,
                         Supplier<DesktopFileController.CollectorState> fileStateSupplier,
                         DesktopFileController.SettingsApplier fileSettingsApplier) {
        this(config, agent, eventStore, memoryStore, watcherManager, contentWatcher,
                contentPersistenceReady, contentMigrationError, fileWatchStore,
                fileStateSupplier, fileSettingsApplier,
                new UserConfigStore(Config.resolveConfigDir()), null);
    }

    public DesktopServer(Config config,
                         SelfAnalystAgent agent,
                         EventStore eventStore,
                         MemoryStore memoryStore,
                         WatcherManager watcherManager,
                         ContentWatcher contentWatcher,
                         boolean contentPersistenceReady,
                         String contentMigrationError,
                         FileWatchStore fileWatchStore,
                         Supplier<DesktopFileController.CollectorState> fileStateSupplier,
                         DesktopFileController.SettingsApplier fileSettingsApplier,
                         UserConfigStore userConfigStore) {
        this(config, agent, eventStore, memoryStore, watcherManager, contentWatcher,
                contentPersistenceReady, contentMigrationError, fileWatchStore,
                fileStateSupplier, fileSettingsApplier, userConfigStore, null);
    }

    public DesktopServer(Config config,
                         SelfAnalystAgent agent,
                         EventStore eventStore,
                         MemoryStore memoryStore,
                         WatcherManager watcherManager,
                         ContentWatcher contentWatcher,
                         boolean contentPersistenceReady,
                         String contentMigrationError,
                         FileWatchStore fileWatchStore,
                         Supplier<DesktopFileController.CollectorState> fileStateSupplier,
                         DesktopFileController.SettingsApplier fileSettingsApplier,
                         UserConfigStore userConfigStore,
                         com.selfanalyst.wiki.WikiStore wikiStore) {
        this(config, agent, eventStore, memoryStore, watcherManager, contentWatcher,
                contentPersistenceReady, contentMigrationError, fileWatchStore, fileStateSupplier,
                fileSettingsApplier, userConfigStore, wikiStore, null);
    }

    public DesktopServer(Config config, SelfAnalystAgent agent, EventStore eventStore,
                         MemoryStore memoryStore, WatcherManager watcherManager, ContentWatcher contentWatcher,
                         boolean contentPersistenceReady, String contentMigrationError,
                         FileWatchStore fileWatchStore, Supplier<DesktopFileController.CollectorState> fileStateSupplier,
                         DesktopFileController.SettingsApplier fileSettingsApplier, UserConfigStore userConfigStore,
                         com.selfanalyst.wiki.WikiStore wikiStore,
                         com.selfanalyst.wiki.WikiGenerationStore generationStore) {
        this(config, agent, eventStore, memoryStore, watcherManager, contentWatcher,
                contentPersistenceReady, contentMigrationError, fileWatchStore, fileStateSupplier,
                fileSettingsApplier, userConfigStore, wikiStore, generationStore,
                new com.selfanalyst.config.PrivacyRuntime(config));
    }

    public DesktopServer(Config config, SelfAnalystAgent agent, EventStore eventStore,
                         MemoryStore memoryStore, WatcherManager watcherManager, ContentWatcher contentWatcher,
                         boolean contentPersistenceReady, String contentMigrationError,
                         FileWatchStore fileWatchStore, Supplier<DesktopFileController.CollectorState> fileStateSupplier,
                         DesktopFileController.SettingsApplier fileSettingsApplier, UserConfigStore userConfigStore,
                         com.selfanalyst.wiki.WikiStore wikiStore,
                         com.selfanalyst.wiki.WikiGenerationStore generationStore,
                         com.selfanalyst.config.PrivacyRuntime privacyRuntime) {
        userConfigStore.application(config).attachPrivacy(next -> privacyRuntime.apply(
                next.collectionExcludeApps(), next.wikiExcludeApps(), next.wikiExcludeSites()));
        var privacy = privacyRuntime.modelPolicy();

        Path memoryDir = config.memoryDir();
        TaskStore taskStore = new TaskStore(memoryDir);
        ChatSessionStore chatSessionStore = ChatSessionStore.openExclusive(memoryDir);
        DesktopDocumentController documentController = null;
        try {
            var documents = new com.selfanalyst.document.DocumentService(memoryDir, chatSessionStore);
            documents.setDataSources(new com.selfanalyst.document.DocumentDataSources(config, eventStore, fileWatchStore, wikiStore, privacy));
            documentController = new DesktopDocumentController(documents, config);
            if (agent != null) agent.registerDocumentTools(documents);
        } catch (Exception failure) {
            log.warn("Document service unavailable: {}", failure.getClass().getSimpleName());
        }
        if (agent != null) agent.registerChatAttachmentTools(chatSessionStore.files());
        this.documentCtrl = documentController;
        var repairFacts = eventStore == null ? null : new com.selfanalyst.wiki.WikiFactBuilder(
                eventStore, config.wikiPromptMaxContentChars(), () -> 0L, privacy);
        var repairs = wikiStore == null || repairFacts == null ? null : new com.selfanalyst.wiki.WikiRepairService(
                wikiStore, (entry, policy) -> com.selfanalyst.wiki.WikiRepairService.buildRepairFacts(wikiStore, repairFacts, entry, policy),
                privacy, policy -> repairConfigurationStamp(config, agent, policy));
        this.repairCtrl = new DesktopSummaryRepairController(repairs, chatSessionStore);
        var repairChat = repairs == null ? null : new com.selfanalyst.desktop.service.SummaryRepairChatService(
                repairs, chatSessionStore, generationStore,
                new com.selfanalyst.wiki.WikiGenerationStore.BudgetLimits(config.wikiSummaryPeriodMaxCalls(),
                        config.wikiSummaryPeriodMaxTokens(), config.wikiSummaryOutputTokenReserve()),
                com.selfanalyst.desktop.service.SummaryRepairChatService.modelSessions(agent), config.effectiveLanguage());
        if (agent != null) agent.setSummaryRepairChatService(repairChat);
        com.selfanalyst.scheduler.ScheduledTaskStore scheduledTaskStore = null;
        try {
            scheduledTaskStore = new com.selfanalyst.scheduler.ScheduledTaskStore(memoryDir);
        } catch (RuntimeException failure) {
            log.warn("Scheduled task store unavailable: {}", failure.getMessage());
            scheduledTaskStore = null;
        }
        final com.selfanalyst.scheduler.ScheduledTaskStore finalScheduledStore = scheduledTaskStore;
        ChatSessionDeletionCoordinator deletionCoordinator =
                new ChatSessionDeletionCoordinator(chatSessionStore, agent, config,
                        repairs == null ? ignored -> { } : repairs::deleteSession,
                        sessionId -> {
                            if (scheduledTasks != null) {
                                scheduledTasks.onSessionDeleted(sessionId);
                            } else if (finalScheduledStore != null) {
                                finalScheduledStore.pauseAndUnbindSession(sessionId, java.time.Instant.now());
                            }
                        });
        try {
            deletionCoordinator.recoverPendingDeletions();
        } catch (RuntimeException recoveryFailure) {
            chatSessionStore.close();
            throw recoveryFailure;
        }
        this.chatSessionStore = chatSessionStore;
        var mailPolicy = new com.selfanalyst.integrations.policy.MailSessionPolicy(chatSessionStore);
        try {
            var integrationStore = new com.selfanalyst.integrations.IntegrationStore(Config.resolveConfigDir().toAbsolutePath().normalize().getParent());
            integrations = new com.selfanalyst.mcp.McpManager(integrationStore,
                    new com.selfanalyst.integrations.IntegrationCredentialStore(), mailPolicy, config,
                    new com.selfanalyst.integrations.PinnedHttpsClient(), new com.selfanalyst.mcp.ApprovalRegistry());
            mcpMailManagement = new com.selfanalyst.mcp.McpMailManagement(
                    Config.resolveConfigDir().toAbsolutePath().normalize().getParent(), integrations::config,
                    new com.selfanalyst.integrations.IntegrationCredentialStore(), com.sun.jna.Platform::isWindows);
            integrations.setMailManagement(mcpMailManagement);
            integrationCtrl = new DesktopIntegrationController(integrations,
                    () -> agent == null ? "" : agent.currentModelTarget());
            if (agent != null) {
                agent.setMailSessionPolicy(mailPolicy);
                agent.setIntegrationGateway(integrations);
            }
        } catch (java.io.IOException failure) {
            chatSessionStore.close();
            throw new IllegalStateException("Integration configuration unavailable", failure);
        }
        // Telemetry is optional: invalid configuration disables it, never the desktop or chat.
        observability = new com.selfanalyst.observability.ObservabilityService(
                Config.resolveConfigDir().toAbsolutePath().normalize().getParent());
        observabilityCtrl = new DesktopObservabilityController(observability);
        var observation = new com.selfanalyst.agent.AgentObservability(observability);
        integrations.setObservability(observation);
        if (agent != null) agent.setObservability(observation);
        SummaryService summaryService = new SummaryService(eventStore, memoryStore, config.effectiveLanguage(),
                privacy);
        BehaviorAdviceService adviceService = new BehaviorAdviceService(config.effectiveLanguage());
        LongTermMemoryService longTermMemoryService = memoryStore != null
                ? new LongTermMemoryService(memoryStore)
                : null;
        MemoryExtractionService memoryExtractionService = longTermMemoryService != null
                ? new MemoryExtractionService(longTermMemoryService, config.effectiveLanguage())
                : null;

        try {
            java.util.function.Supplier<com.selfanalyst.memory.GrowthProfile> memorySource = longTermMemoryService != null
                    ? longTermMemoryService::ontologySnapshot
                    : () -> {
                        try { return MemoryStore.load(memoryDir).profile(); }
                        catch (java.io.IOException failure) { throw new IllegalStateException("Memory unavailable", failure); }
                    };
            ontology = new com.selfanalyst.ontology.OntologyService(
                    new com.selfanalyst.ontology.OntologyStore(memoryDir.resolve("ontology.db")),
                    new com.selfanalyst.ontology.OntologySources(wikiStore, memorySource,
                            privacy));
            ontologyClarification = new com.selfanalyst.ontology.OntologyClarificationService(
                    ontology,
                    com.selfanalyst.ontology.OntologyClarificationService.fromAgent(agent),
                    config.effectiveLanguage());
            if (agent != null) agent.registerOntologyTools(ontology);
        } catch (RuntimeException failure) {
            if (ontology != null) ontology.close();
            ontology = null;
            ontologyClarification = null;
            log.warn("Ontology unavailable: {}", failure.getClass().getSimpleName());
        }
        if (longTermMemoryService != null && agent != null) {
            agent.registerMemoryTools(longTermMemoryService);
            pendingMemoryReview = new com.selfanalyst.desktop.service.PendingMemoryReview(longTermMemoryService, config.effectiveLanguage());
            pendingMemoryReview.start((prompt, timeout) -> {
                try (var task = agent.plainTask()) {
                    if (!task.available() || agent.isBudgetBlocked()) throw new IllegalStateException("LLM unavailable");
                    return task.complete(prompt, timeout);
                }
            });
        }

        this.agentCtrl = new DesktopAgentController(summaryService, adviceService, agent, taskStore,
                config, chatSessionStore, new SummarySnapshotStore(memoryDir), wikiStore);
        this.agentCtrl.setSummaryRepairChatService(repairChat);
        var configuration = userConfigStore.application(config);
        this.chatGptSessions = agent != null ? agent.chatGptSessions()
                : new com.selfanalyst.chatgpt.ChatGptSessionService(config.memoryDir().resolve("chatgpt-auth"), configuration::currentProxy);
        var chatGptGate = agent != null ? agent.chatGptGate() : new com.selfanalyst.chatgpt.ChatGptInferenceGate();
        this.chatGpt = new DesktopChatGptController(chatGptSessions, chatGptGate, configuration::currentProxy);
        this.cliLlm = new DesktopCliLlmController(configuration, memoryDir);
        this.configCtrl = new DesktopConfigController(config, userConfigStore);
        this.configCtrl.setChatGptSessions(chatGptSessions);
        var knowledgeUiEnabled = new java.util.concurrent.atomic.AtomicBoolean(config.desktopKnowledgeEnabled());
        configuration.attachDesktopUi(next -> knowledgeUiEnabled.set(next.desktopKnowledgeEnabled()));
        this.privacyCtrl = new DesktopPrivacyController(configuration, eventStore);
        this.llmSettings = new DesktopLlmSettingsController(userConfigStore.application(config));
        this.language = config.effectiveLanguage();
        this.taskCtrl = new DesktopTaskController(taskStore);
        this.fileCtrl = new DesktopFileController(
                fileWatchStore, userConfigStore,
                fileStateSupplier, fileSettingsApplier);
        this.statusCtrl = new DesktopStatusController(
                config, watcherManager, contentWatcher,
                contentPersistenceReady, contentMigrationError,
                fileCtrl::collectorStatus);
        this.statusCtrl.setKnowledgeUiEnabledSupplier(knowledgeUiEnabled::get);
        if (agent != null) this.statusCtrl.setLlmSettingsSupplier(agent::llmSettings);
        this.statusCtrl.setChatGptAvailability(account -> chatGptSessions.isConnected(account) && chatGptGate.available(account));
        this.memoryCtrl = longTermMemoryService != null
                ? new DesktopMemoryController(longTermMemoryService)
                : null;

        ChatSummaryService chatSummaryService = new ChatSummaryService(config.effectiveLanguage());
        this.chatSessionCtrl = new DesktopChatSessionController(
                chatSessionStore, chatSummaryService, agent, config, memoryExtractionService,
                deletionCoordinator);
        this.chatSessionCtrl.setSummaryRepairChatService(repairChat);

        if (finalScheduledStore != null) {
            this.scheduledTasks = new com.selfanalyst.scheduler.ScheduledTaskService(
                    finalScheduledStore, chatSessionStore, agent, integrations);
            this.scheduledTasks.start();
            if (agent != null) {
                agent.setChatGateReleaseListener(this.scheduledTasks::onChatGateReleased);
                agent.registerScheduledTaskTools(finalScheduledStore, this.scheduledTasks::triggerManualRun);
            }
        }
        this.scheduledTaskCtrl = new DesktopScheduledTaskController(this.scheduledTasks);
    }

    /**
     * Register all routes on the shared Javalin instance.
     * Call this <b>before</b> {@code EventServer.start()}.
     */
    public void registerRoutes(RoutesConfig app) {
        integrationCtrl.register(app);
        new com.selfanalyst.desktop.controller.DesktopMcpManagementController(mcpMailManagement).register(app);
        var localMcp = new com.selfanalyst.mcp.LocalMcpHttpEndpoint(mcpMailManagement);
        String mcpPath = com.selfanalyst.mcp.LocalMcpHttpEndpoint.PATH;
        app.post(mcpPath, localMcp::handle);
        app.get(mcpPath, localMcp::handle);
        app.delete(mcpPath, localMcp::handle);
        observabilityCtrl.register(app);
        new DesktopOntologyController(ontology, ontologyClarification).register(app);
        var imageCtrl = new com.selfanalyst.desktop.controller.DesktopChatImageController(chatSessionStore.images());
        chatSessionStore.images().startMaintenance();
        app.post("/desktop/chat/sessions/{id}/images", imageCtrl::upload);
        app.get("/desktop/chat/sessions/{id}/images/{image}", imageCtrl::content);
        app.delete("/desktop/chat/sessions/{id}/images/{image}", imageCtrl::delete);
        var chatFileCtrl = new com.selfanalyst.desktop.controller.DesktopChatFileController(chatSessionStore.files());
        chatSessionStore.files().startMaintenance();
        app.post("/desktop/chat/sessions/{id}/files", chatFileCtrl::upload);
        app.delete("/desktop/chat/sessions/{id}/files/{file}", chatFileCtrl::delete);
        app.get("/desktop-ui/locales/{file}", ctx -> {
            String file = ctx.pathParam("file");
            boolean supported = com.selfanalyst.i18n.LanguageRegistry.bundled().supported().stream()
                    .anyMatch(lang -> file.equals(lang.resource() + ".json"));
            if (!supported) { ctx.status(404); return; }
            try (var input = getClass().getResourceAsStream("/desktop-ui/locales/" + file)) {
                if (input == null) { ctx.status(404); return; }
                ctx.contentType("application/json").header("Cache-Control", "no-store")
                        .result(input.readAllBytes());
            }
        });
        // ── Desktop frontend static files (from classpath) ───
        app.get("/desktop-ui/{f}", ctx -> {
            String file = ctx.pathParam("f");
            String path = "/desktop-ui/" + file;
            try (var in = getClass().getResourceAsStream(path)) {
                if (in != null) {
                    ctx.result(in.readAllBytes());
                    ctx.header("Cache-Control", "no-cache, no-store, must-revalidate");
                    if (file.endsWith(".css")) ctx.contentType("text/css");
                    else if (file.endsWith(".js")) ctx.contentType("application/javascript");
                    else if (file.endsWith(".html")) ctx.contentType("text/html");
                    else if (file.endsWith(".svg")) ctx.contentType("image/svg+xml");
                    else if (file.endsWith(".png")) ctx.contentType("image/png");
                } else {
                    ctx.status(404);
                }
            }
        });
        app.get("/desktop-ui", ctx -> ctx.redirect("/desktop-ui/index.html"));
        app.get("/desktop-ui/", ctx -> ctx.redirect("/desktop-ui/index.html"));

        repairCtrl.register(app);

        // ── Agent tab ────────────────────────────────────────
        app.get("/desktop/summary", agentCtrl::getSummary);
        app.post("/desktop/chat", agentCtrl::chat);
        app.post("/desktop/chat/stream", agentCtrl::chatStream);
        app.get("/desktop/usage", agentCtrl::getUsage);
        if (documentCtrl != null) {
            app.get("/desktop/chat/sessions/{id}/documents", documentCtrl::list);
            app.get("/desktop/chat/sessions/{id}/documents/{artifact}", documentCtrl::detail);
            app.get("/desktop/chat/sessions/{id}/documents/{artifact}/content", documentCtrl::content);
            app.post("/desktop/chat/sessions/{id}/documents/{artifact}/save-target", documentCtrl::validateSaveTarget);
        } else {
            app.get("/desktop/chat/sessions/{id}/documents", ctx -> ctx.status(503).json(java.util.Map.of("error", "文档服务不可用")));
        }

        // ── Config tab ───────────────────────────────────────
        app.get("/desktop/config", configCtrl::getConfig);
        app.get("/desktop/privacy", privacyCtrl::getPrivacy);
        app.put("/desktop/privacy", privacyCtrl::putPrivacy);
        app.before("/desktop/*", ctx -> ctx.attribute("selfanalyst.language", language));
        app.get("/desktop/config/effective", configCtrl::getEffectiveConfig);
        app.get("/desktop/llm-settings", llmSettings::get);
        app.put("/desktop/llm-settings", llmSettings::put);
        app.get("/desktop/llm-settings/presets", llmSettings::presets);
        app.post("/desktop/llm-settings/test", llmSettings::test);
        app.post("/desktop/llm-settings/discover-models", llmSettings::discover);
        app.get("/desktop/llm-settings/chatgpt/status", chatGpt::status);
        app.post("/desktop/llm-settings/chatgpt/login", chatGpt::login);
        app.post("/desktop/llm-settings/chatgpt/cancel", chatGpt::cancel);
        app.post("/desktop/llm-settings/chatgpt/logout", chatGpt::logout);
        app.post("/desktop/llm-settings/chatgpt/models", chatGpt::models);
        app.post("/desktop/llm-settings/chatgpt/test", chatGpt::test);
        app.post("/desktop/llm-settings/cli/status", cliLlm::status);
        app.post("/desktop/llm-settings/cli/models", cliLlm::models);
        app.post("/desktop/llm-settings/cli/test", cliLlm::test);
        app.put("/desktop/config", configCtrl::putConfig);
        app.get("/desktop/config/raw", configCtrl::getRawConfig);
        app.get("/desktop/config/runtime-storage", configCtrl::getRuntimeStorage);
        app.put("/desktop/config/raw", configCtrl::putRawConfig);
        app.post("/desktop/config/test-llm", configCtrl::testLlm);
        app.post("/desktop/config/test-embedding", configCtrl::testEmbedding);

        // ── Tasks CRUD ───────────────────────────────────────
        app.get("/desktop/tasks", taskCtrl::listTasks);
        app.post("/desktop/tasks", taskCtrl::createTask);
        app.put("/desktop/tasks/{id}", taskCtrl::updateTask);
        app.post("/desktop/tasks/{id}/complete", taskCtrl::completeTask);
        app.post("/desktop/tasks/{id}/archive", taskCtrl::archiveTask);
        app.delete("/desktop/tasks/{id}", taskCtrl::deleteTask);

        // ── Scheduled Tasks ──────────────────────────────────
        scheduledTaskCtrl.register(app);

        // ── Chat sessions CRUD ───────────────────────────────
        app.get   ("/desktop/chat/sessions",                      chatSessionCtrl::listSessions);
        app.post  ("/desktop/chat/sessions",                      chatSessionCtrl::createSession);
        app.get   ("/desktop/chat/sessions/{id}",                 chatSessionCtrl::getSession);
        app.put   ("/desktop/chat/sessions/{id}",                 chatSessionCtrl::updateSession);
        app.delete("/desktop/chat/sessions/{id}",                 chatSessionCtrl::deleteSession);
        app.post  ("/desktop/chat/sessions/{id}/messages",        chatSessionCtrl::appendMessages);
        app.put   ("/desktop/chat/sessions/{id}/messages/{msgId}", chatSessionCtrl::updateMessage);
        app.put   ("/desktop/chat/active-session",                chatSessionCtrl::setActiveSession);
        app.put   ("/desktop/chat/sessions/{id}/memory-policy",   chatSessionCtrl::setMemoryPolicy);
        app.post  ("/desktop/chat/sessions/{id}/cancel",          agentCtrl::cancelChat);

        // ── Long-term memory ────────────────────────────────────
        if (memoryCtrl != null) {
            app.get   ("/desktop/memory",                     memoryCtrl::list);
            app.post  ("/desktop/memory",                     memoryCtrl::create);
            app.put   ("/desktop/memory/{id}",                memoryCtrl::update);
            app.delete("/desktop/memory/{id}",                memoryCtrl::delete);
            app.post  ("/desktop/chat/sessions/{id}/memory", memoryCtrl::createFromSession);
        }

        // ── Status ───────────────────────────────────────────
        app.get("/desktop/status", statusCtrl::getStatus);

        // ── File collector visibility ────────────────────────
        app.get("/desktop/files", fileCtrl::getOverview);
        app.put("/desktop/files/settings", fileCtrl::putSettings);

        // Catch-all exception handler so no error returns an empty body
        app.exception(Exception.class, (e, ctx) -> {
            log.error("Unhandled exception on {} {}", ctx.method(), ctx.path(), e);
            try {
                String msg = e.getMessage();
                if (msg == null) msg = e.getClass().getName();
                ctx.status(500).result("{\"error\":\"" + escapeJson(msg) + "\"}").contentType("application/json");
            } catch (Throwable ignored) {
                ctx.status(500).result("{\"error\":\"Internal server error\"}").contentType("application/json");
            }
        });

        log.info("Registered /desktop/* routes on shared Javalin instance");
    }

    public void shutdown() {
        stopScheduledTasks();
        observability.close();
        mcpMailManagement.close();
        integrations.close();
        closeOntology();
        stopSummaryEnhancement();
        if (pendingMemoryReview != null) pendingMemoryReview.close();
        try {
            if (statusCtrl != null) statusCtrl.close();
            chatGptSessions.close();
        } finally {
            chatSessionStore.close();
        }
    }

    public void stopScheduledTasks() {
        if (scheduledTasks != null) scheduledTasks.close();
    }

    public void closeOntology() {
        if (ontology != null) ontology.close();
    }

    public void stopSummaryEnhancement() {
        if (agentCtrl != null) agentCtrl.closeSummaryEnhancement();
    }

    private com.selfanalyst.desktop.service.PendingMemoryReview pendingMemoryReview;

    private static String repairConfigurationStamp(Config config, SelfAnalystAgent agent,
                                                   com.selfanalyst.wiki.WikiPrivacyPolicy privacy) {
        var llm = agent == null ? com.selfanalyst.config.LlmSettings.from(config) : agent.llmSettings();
        return privacy.fingerprint() + "|"
                + config.wikiPromptMaxContentChars() + "|" + config.wikiSummaryMaxRequestChars() + "|"
                + config.wikiSummaryPeriodMaxCalls() + "|" + config.wikiSummaryPeriodMaxTokens() + "|"
                + config.wikiSummaryOutputTokenReserve() + "|" + llm.provider() + "|" + llm.chatgptAccount() + "|"
                + llm.requestBaseUrl() + "|" + llm.requestModel() + "|" + (llm.usesChatGpt() ? "default" : llm.temperature());
    }

    private static String escapeJson(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 20);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) { sb.append(String.format("\\u%04x", (int) c)); }
                    else { sb.append(c); }
            }
        }
        return sb.toString();
    }

    /** Expose controllers for testing or advanced use. */
    public DesktopAgentController agentController() { return agentCtrl; }
    public DesktopConfigController configController() { return configCtrl; }
    public DesktopTaskController taskController() { return taskCtrl; }
    public DesktopStatusController statusController() { return statusCtrl; }
    public DesktopChatSessionController chatSessionController() { return chatSessionCtrl; }
    public DesktopMemoryController memoryController() { return memoryCtrl; }
}
