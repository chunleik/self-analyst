package com.selfanalyst.config;

import com.selfanalyst.desktop.store.UserConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfigApplicationServiceTest {

    @Test void privacyRawAndStructuredSavesApplyBeforeReturning() throws Exception {
        var store = new UserConfigStore(dir);
        var service = service(store);
        var privacy = new PrivacyRuntime(service.saved().config());
        var calls = new AtomicInteger();
        service.attachPrivacy(config -> {
            assertEquals(config.collectionExcludeApps(), store.loadUser().getProperty("events.collection.excludeApps", ""));
            privacy.apply(config.collectionExcludeApps(), config.wikiExcludeApps(), config.wikiExcludeSites());
            calls.incrementAndGet();
        });
        var result = service.saveRaw("[events.collection]\nexcludeApps='capture.exe'\n"
                + "[wiki.privacy]\nexcludeApps='hidden.exe'\nexcludeSites='private.test'\n");
        assertEquals(1, calls.get());
        assertTrue(privacy.captureExcluded().test("capture.exe"));
        assertTrue(privacy.modelPolicy().get().excludedApp("hidden.exe"));
        assertTrue(privacy.modelPolicy().get().excludedHost("private.test"));
        var running = (Map<?, ?>) service.effectivePayload().get("running");
        for (String key : ConfigPolicy.PRIVACY) {
            assertFalse(ConfigPolicy.requiresRestart(key));
            assertFalse(result.restartRequired().contains(key));
            assertEquals(service.saved().values().get(key).value(), running.get(key));
        }
        service.update(Map.of("events.collection.excludeApps", "", "wiki.privacy.excludeApps", "capture.exe"));
        assertEquals(2, calls.get());
        assertFalse(privacy.captureExcluded().test("capture.exe"));
        assertTrue(privacy.modelPolicy().get().excludedApp("capture.exe"));
        assertEquals("", ((Map<?, ?>) service.effectivePayload().get("running")).get("events.collection.excludeApps"));
    }

    @Test void invalidAndFailedWritesDoNotApplyPrivacy() throws Exception {
        var failWrite = new AtomicBoolean();
        var store = new UserConfigStore(dir) {
            @Override public void saveRaw(String text) throws IOException {
                if (failWrite.get()) throw new IOException("test failure");
                super.saveRaw(text);
            }
        };
        store.saveRaw("[events.collection]\nexcludeApps='old.exe'\n");
        var service = service(store);
        var privacy = new PrivacyRuntime(service.saved().config());
        var calls = new AtomicInteger();
        service.attachPrivacy(config -> {
            calls.incrementAndGet();
            privacy.apply(config.collectionExcludeApps(), config.wikiExcludeApps(), config.wikiExcludeSites());
        });
        String before = store.readRaw();
        assertThrows(TomlValidationException.class, () -> service.saveRaw(
                "[events.collection]\nexcludeApps='new.exe'\nwindow='invalid'\n"));
        failWrite.set(true);
        assertThrows(IOException.class, () -> service.update(Map.of("events.collection.excludeApps", "new.exe")));
        assertEquals(0, calls.get());
        assertEquals(before, store.readRaw());
        assertTrue(privacy.captureExcluded().test("old.exe"));
        assertFalse(privacy.captureExcluded().test("new.exe"));
        assertEquals("old.exe", ((Map<?, ?>) service.effectivePayload().get("running")).get("events.collection.excludeApps"));
    }


    @Test void retiredOutputLimitIsIgnoredAndDoesNotRebuildModels() throws Exception {
        var store = new UserConfigStore(dir);
        var environment = Map.of("LLM_MAX_TOKENS", "8");
        store.saveRaw("[llm]\nmodel='old'\nmax-tokens=64\n");
        var service = new ConfigApplicationService(store, Config.load(dir, environment), environment);
        var closes = new AtomicInteger();
        try (var runtime = attach(service, closes)) {
            long revision = ((Number) runtime.status().get("revision")).longValue();
            for (String value : List.of("204800", "0", "-1", "'legacy-value'")) {
                String text = "[llm]\nmodel='old'\nmax-tokens=" + value + "\n";
                var result = service.saveRaw(text);
                assertEquals(text, store.readRaw());
                assertEquals(revision, result.llmRevision());
                assertFalse(result.restartRequired().contains("llm.max-tokens"));
                assertFalse(service.saved().values().containsKey("llm.max-tokens"));
                assertDoesNotThrow(() -> Config.load(dir, environment));
            }
            assertEquals(revision, service.saveRaw("[llm]\nmodel='old'\n").llmRevision());
            assertEquals(0, closes.get());
        }
        assertTrue(DeprecatedKeys.contains("llm.max-tokens"));
        assertFalse(SupportedKeys.contains("llm.max-tokens"));
        assertFalse(ConfigPolicy.LLM.contains("llm.max-tokens"));
        assertThrows(IllegalArgumentException.class, () -> service.update(Map.of("llm.max-tokens", "64")));
    }

    @Test void languageSaveAndModelReloadKeepStartupLanguage() throws Exception {
        var store = new UserConfigStore(dir.resolve("language"));
        store.saveRaw("[app]\nlanguage='zh'\n");
        Config startup = ConfigResolver.resolve(store.loadUser(), Map.of()).config();
        var service = new ConfigApplicationService(store, startup, Map.of());
        try (var runtime = attach(service, new AtomicInteger())) {
            var result = service.update(Map.of("app.language", "en", "llm.model", "new-model"));
            assertTrue(result.restartRequired().contains("app.language"));
            assertEquals("zh", startup.effectiveLanguage().code());
            assertEquals("en", service.saved().config().effectiveLanguage().code());
            assertEquals("new-model", runtime.settings().model());
            assertTrue(service.update(Map.of("llm.temperature", "0.4")).restartRequired().contains("app.language"));
        }
    }

    @Test void parentDirectoryChangeCannotRedirectExistingRawPartitions() throws Exception {
        var store = new UserConfigStore(dir.resolve("config"));
        Path events = dir.resolve("events");
        store.saveRaw("[events]\ndata-dir='" + events + "'\n");
        var service = service(store);
        Path raw = service.saved().config().eventsRawDir();
        try (var catalog = new com.selfanalyst.events.raw.RawPartitionCatalog(raw)) {
            catalog.insert(new com.selfanalyst.events.raw.RawPartitionMetadata(
                    "2026-09", "2026/raw-events-2026-09.db", java.time.Instant.parse("2026-09-01T00:00:00Z"),
                    null, com.selfanalyst.events.raw.RawPartitionStatus.ACTIVE, 0, null, null,
                    0, null, null, 1));
        }
        String before = store.readRaw();
        assertThrows(TomlValidationException.class,
                () -> service.update(Map.of("events.data-dir", dir.resolve("new-parent").toString())));
        assertEquals(before, store.readRaw());
        assertThrows(TomlValidationException.class,
                () -> service.update(Map.of("events.raw.dir", dir.resolve("new-raw").toString())));
        assertEquals(before, store.readRaw());
        assertEquals(raw, service.saved().config().eventsRawDir());

        // 显式原始目录优先于父目录，父目录更改不应误判为原始目录迁移。
        Map<String, String> env = Map.of("EVENTS_RAW_DIR", raw.toString());
        var fixed = new ConfigApplicationService(store, ConfigResolver.resolve(store.loadUser(), env).config(), env);
        assertTrue(fixed.update(Map.of("events.data-dir", dir.resolve("new-parent").toString())).restartRequired()
                .contains("events.data-dir"));
        assertEquals(raw, fixed.saved().config().eventsRawDir());
    }
    @TempDir Path dir;
    @Test void llmPatchPreservesLatestTextAndExplicitEmptyCredential() throws Exception {
        var store = new UserConfigStore(dir);
        store.saveRaw("# keep\n[llm]\napi-key='old'\nmodel='old'\n[embedding]\nenabled=true\n");
        var service = service(store);
        try (var runtime = attach(service, new AtomicInteger())) {
            service.saveRaw(store.readRaw() + "# other writer\n");
            var result = service.updateLlm(Map.of("llm.api-key", "", "llm.model", "new"));
            assertTrue(store.readRaw().startsWith("# keep"));
            assertTrue(store.readRaw().endsWith("# other writer\n"));
            assertEquals("", store.loadUser().getProperty("llm.api-key"));
            assertFalse(runtime.available());
            assertTrue(result.restartRequired().contains("embedding.api-key"));
            String before = store.readRaw();
            assertThrows(IllegalStateException.class, () -> service.updateLlm(Map.of("llm.model", "reject")));
            assertEquals(before, store.readRaw()); assertEquals("new", runtime.settings().model());
        }
    }
    @Test void llmPatchReadAndWriteFailureCannotReplaceFile() throws Exception {
        AtomicBoolean failRead = new AtomicBoolean(), failWrite = new AtomicBoolean();
        var store = new UserConfigStore(dir) {
            @Override public String readRaw() throws IOException { if (failRead.get()) throw new IOException("test"); return super.readRaw(); }
            @Override public void saveRaw(String text) throws IOException { if (failWrite.get()) throw new IOException("test"); super.saveRaw(text); }
        };
        store.saveRaw("[llm]\nmodel='old'\n"); var service = service(store);
        try (var runtime = attach(service, new AtomicInteger())) {
            failRead.set(true); assertThrows(IOException.class, () -> service.updateLlm(Map.of("llm.model", "new")));
            failRead.set(false); failWrite.set(true); assertThrows(IOException.class, () -> service.updateLlm(Map.of("llm.model", "new")));
            assertEquals("[llm]\nmodel='old'\n", store.readRaw()); assertEquals("old", runtime.settings().model());
        }
    }
    private ConfigApplicationService service(UserConfigStore store) {
        Config initial = ConfigResolver.resolve(store.loadUser(), Map.of()).config();
        return new ConfigApplicationService(store, initial, Map.of());
    }
    private LlmRuntimeManager<AutoCloseable> attach(ConfigApplicationService service, AtomicInteger closes) {
        var runtime = new LlmRuntimeManager<AutoCloseable>(service.commitLock(),
                LlmSettings.from(service.saved().config()), settings -> {
                    if (settings.model().equals("reject")) throw new IllegalStateException("secret-should-not-leak");
                    return closes::incrementAndGet;
                });
        service.attach(runtime);
        return runtime;
    }
    @Test void mixedSavePublishesOnlyLlmAndPendingRestartPersists() throws Exception {
        var store = new UserConfigStore(dir);
        var service = service(store);
        try (var runtime = attach(service, new AtomicInteger())) {
            var result = service.update(Map.of("llm.model", "new", "llm.api-key", "secret",
                    "events.port", "5799", "agent.compaction.triggerTokens", "8000"));
            assertEquals("new", runtime.settings().model());
            assertTrue(result.restartRequired().contains("events.port"));
            assertFalse(result.restartRequired().contains("llm.model"));
            long generation = result.llmRevision();
            assertEquals(generation, service.saveRaw(store.readRaw() + "\n# comment").llmRevision());
            assertTrue(service.update(Map.of("llm.temperature", "0.4")).restartRequired().contains("events.port"));
            String port = ConfigResolver.resolve(new Properties(), Map.of()).config().eventsPort() + "";
            assertFalse(service.update(Map.of("events.port", port)).restartRequired().contains("events.port"));
            assertFalse(service.effectivePayload().toString().contains("secret"));
        }
    }
    @Test void embeddingInheritanceReportsPendingDifference() throws Exception {
        var store = new UserConfigStore(dir);
        store.saveRaw("[llm]\napi-key='old'\n[embedding]\nenabled=true\n");
        var service = service(store);
        try (var runtime = attach(service, new AtomicInteger())) {
            var result = service.update(Map.of("llm.api-key", "new"));
            assertTrue(result.restartRequired().contains("embedding.api-key"));
            assertEquals("new", runtime.settings().apiKey());
        }
    }
    @Test void explicitDefaultWinsOverEnvironmentAndDeletionRestoresIt() throws Exception {
        var store = new UserConfigStore(dir);
        Map<String, String> env = Map.of("LLM_MODEL", "env-model");
        var service = new ConfigApplicationService(store, ConfigResolver.resolve(new Properties(), env).config(), env);
        service.update(Map.of("llm.model", "gpt-4o"));
        assertEquals("gpt-4o", store.loadUser().getProperty("llm.model"));
        assertEquals("gpt-4o", service.saved().config().llmModel());
        service.update(Map.of("llm.model", ""));
        assertEquals("env-model", service.saved().config().llmModel());
    }
    @Test void prepareAndWriteFailureRetainBothOldStatesAndDisposeCandidate() throws Exception {
        AtomicBoolean failWrite = new AtomicBoolean();
        var store = new UserConfigStore(dir) {
            @Override public void saveRaw(String text) throws IOException {
                if (failWrite.get()) throw new IOException("secret-io");
                super.saveRaw(text);
            }
        };
        store.saveRaw("[llm]\nmodel='old'\n");
        var service = service(store);
        AtomicInteger closes = new AtomicInteger();
        try (var runtime = attach(service, closes)) {
            String before = store.readRaw();
            var error = assertThrows(IllegalStateException.class, () -> service.update(Map.of("llm.model", "reject")));
            assertFalse(error.toString().contains("secret"));
            assertEquals(before, store.readRaw());
            failWrite.set(true);
            assertThrows(IOException.class, () -> service.update(Map.of("llm.model", "new")));
            assertEquals(before, store.readRaw());
            assertEquals("old", runtime.settings().model());
            assertEquals(1, closes.get());
        }
    }
    @Test void concurrentPatchesKeepBothKeysAndCloseRejectsSaves() throws Exception {
        var store = new UserConfigStore(dir);
        var service = service(store);
        try (var runtime = attach(service, new AtomicInteger());
             var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> service.update(Map.of("llm.model", "new")));
            var b = pool.submit(() -> service.update(Map.of("llm.temperature", "0.3")));
            var first = a.get(5, TimeUnit.SECONDS);
            var second = b.get(5, TimeUnit.SECONDS);
            assertNotEquals(first.revision(), second.revision());
            assertEquals("new", service.saved().config().llmModel());
            assertEquals(.3, runtime.settings().temperature());
            service.close();
            assertThrows(IllegalStateException.class, () -> service.update(Map.of("llm.model", "closed")));
        }
    }
    @Test void shutdownDuringPreparationAllowsAcceptedCommitButRejectsNewSaves() throws Exception {
        var store = new UserConfigStore(dir);
        var service = service(store);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var runtime = new LlmRuntimeManager<AutoCloseable>(service.commitLock(),
                LlmSettings.from(service.saved().config()), settings -> {
                    if (settings.model().equals("slow")) {
                        entered.countDown();
                        try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("timeout"); }
                        catch (InterruptedException error) { throw new IllegalStateException(error); }
                    }
                    return () -> {};
                });
        service.attach(runtime);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var accepted = pool.submit(() -> service.update(Map.of("llm.model", "slow")));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            service.close();
            var shutdown = pool.submit(runtime::close);
            var rejected = pool.submit(() -> assertThrows(IllegalStateException.class,
                    () -> service.update(Map.of("llm.model", "too-late"))));
            release.countDown();
            assertEquals(1, accepted.get(5, TimeUnit.SECONDS).revision());
            shutdown.get(5, TimeUnit.SECONDS);
            rejected.get(5, TimeUnit.SECONDS);
            assertEquals("slow", service.saved().config().llmModel());
            assertThrows(IllegalStateException.class, runtime::acquire);
        } finally {
            release.countDown();
            runtime.close();
        }
    }

    @Test void invalidSettingsCannotReplaceSavedFile() throws Exception {
        var store = new UserConfigStore(dir);
        var service = service(store);
        for (var update : List.of(Map.of("llm.temperature", "NaN"), Map.of("llm.temperature", "2.1"),
                Map.of("llm.base-url", "file:///secret"))) {
            assertThrows(TomlValidationException.class, () -> service.update(update));
            assertFalse(Files.exists(store.filePath()));
        }
    }

    @Test void legacyNeo4jKeysAreTreatedAsOrdinaryUnknownKeys() throws Exception {
        var store = new UserConfigStore(dir);
        var service = service(store);
        String raw = "[neo4j]\nenabled = true\nuri = 'bolt://localhost:7687'\n";
        var saved = service.saveRaw(raw);
        assertEquals(raw, store.readRaw());
        assertTrue(saved.unknownKeys().containsAll(List.of("neo4j.enabled", "neo4j.uri")));
        assertTrue(saved.restartRequired().isEmpty());
        assertFalse(saved.application().containsKey("neo4j"));
        assertFalse(service.effectivePayload().get("configured").toString().contains("neo4j."));
    }

    @Test void desktopKnowledgeUiSavesApplyImmediatelyWithoutRestartAndPreserveOnFailure() throws Exception {
        var failWrite = new AtomicBoolean();
        var store = new UserConfigStore(dir) {
            @Override public void saveRaw(String text) throws IOException {
                if (failWrite.get()) throw new IOException("disk failure");
                super.saveRaw(text);
            }
        };
        var service = service(store);
        var liveEnabled = new AtomicBoolean(service.saved().config().desktopKnowledgeEnabled());
        var calls = new AtomicInteger();
        service.attachDesktopUi(config -> {
            liveEnabled.set(config.desktopKnowledgeEnabled());
            calls.incrementAndGet();
        });

        assertFalse(liveEnabled.get());
        assertFalse(ConfigPolicy.requiresRestart("desktop.knowledge.enabled"));

        var rawResult = service.saveRaw("[desktop]\nknowledge.enabled = true\n");
        assertEquals(1, calls.get());
        assertTrue(liveEnabled.get());
        assertFalse(rawResult.restartRequired().contains("desktop.knowledge.enabled"));
        assertEquals("true", ((Map<?, ?>) service.effectivePayload().get("running")).get("desktop.knowledge.enabled"));

        var structuredResult = service.update(Map.of("desktop.knowledge.enabled", "false"));
        assertEquals(2, calls.get());
        assertFalse(liveEnabled.get());
        assertFalse(structuredResult.restartRequired().contains("desktop.knowledge.enabled"));
        assertEquals("false", ((Map<?, ?>) service.effectivePayload().get("running")).get("desktop.knowledge.enabled"));

        String before = store.readRaw();
        assertThrows(TomlValidationException.class,
                () -> service.saveRaw("[desktop]\nknowledge.enabled = 'not-a-bool'\n"));
        failWrite.set(true);
        assertThrows(IOException.class, () -> service.update(Map.of("desktop.knowledge.enabled", "true")));
        assertEquals(2, calls.get());
        assertFalse(liveEnabled.get());
        assertEquals(before, store.readRaw());
        assertEquals("false", ((Map<?, ?>) service.effectivePayload().get("running")).get("desktop.knowledge.enabled"));
    }
}
