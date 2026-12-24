package com.selfanalyst.config;

import com.selfanalyst.file.FileFilterConfig;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigTest {

    @Test
    void collectionExclusionsHaveStringDefaultAndFlattenFromTable() {
        assertEquals("", SupportedKeys.defaults().get("events.collection.excludeApps"));
        assertEquals(TomlSupport.KeyType.STRING, SupportedKeys.types().get("events.collection.excludeApps"));
        assertEquals("PotPlayer.exe; vlc.exe", TomlSupport.parseAndFlatten(
                "[events.collection]\nexcludeApps = 'PotPlayer.exe; vlc.exe'\n")
                .get("events.collection.excludeApps"));
    }


    @Test
    void explicitTomlWinsAndDeletionRestoresEnvironment(@TempDir Path dir) throws Exception {
        var environment = java.util.Map.of(
                "OPENAI_API_KEY", "env-key", "LLM_MODEL", "env-model",
                "LLM_BASE_URL", "https://env.invalid/v1", "LLM_TEMPERATURE", "0.9",
                "EMBEDDING_API_KEY", "env-embedding", "APP_LANGUAGE", "en",
                "FILE_WATCH_EXTENSIONS", "md");
        Path file = dir.resolve("config.toml");
        Files.writeString(file, """
                [llm]
                api-key = "toml-key"
                model = "toml-model"
                base-url = "https://toml.invalid/v1"
                temperature = 0.3
                [embedding]
                api-key = "toml-embedding"
                [app]
                language = "zh"
                [file.watch]
                extensions = []
                """);
        Config configured = Config.load(dir, environment);
        assertEquals("toml-key", configured.llmApiKey());
        assertEquals("toml-model", configured.llmModel());
        assertEquals("https://toml.invalid/v1", configured.llmBaseUrl());
        assertEquals(0.3, configured.llmTemperature());
        assertEquals("toml-embedding", configured.embeddingApiKey());
        assertEquals("zh", configured.appLanguage());
        assertEquals("", configured.fileWatchExtensions());

        Files.writeString(file, "");
        Config fallback = Config.load(dir, environment);
        assertEquals("env-key", fallback.llmApiKey());
        assertEquals("env-model", fallback.llmModel());
        assertEquals("https://env.invalid/v1", fallback.llmBaseUrl());
        assertEquals(0.9, fallback.llmTemperature());
        assertEquals("env-embedding", fallback.embeddingApiKey());
        assertEquals("en", fallback.appLanguage());
        assertEquals("md", fallback.fileWatchExtensions());
        assertEquals("gpt-4o", Config.load(dir, java.util.Map.of()).llmModel());
    }

    @Test
    void embeddingFallbackUsesEffectiveLlmKey(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.toml"), "[llm]\napi-key = 'toml-key'\n");
        Config config = Config.load(dir, java.util.Map.of("OPENAI_API_KEY", "env-key"));
        assertEquals("toml-key", config.embeddingApiKey());
    }

    @Test
    void explicitBlankKeyDoesNotUseEnvironment(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.toml"), "[llm]\napi-key = ''\n");
        Config config = Config.load(dir, java.util.Map.of("OPENAI_API_KEY", "env-key"));
        assertEquals("", config.llmApiKey());
    }

    @Test
    void classpathDefaultsKeepNetworkFeaturesOptIn() throws Exception {
        Properties props = new Properties();
        try (var in = Config.class.getClassLoader().getResourceAsStream("application.properties")) {
            assertNotNull(in, "application.properties must be available on the test classpath");
            props.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        }

        assertEquals("false", props.getProperty("wiki.enabled"));
        assertEquals("false", props.getProperty("embedding.enabled"));
        assertTrue(props.stringPropertyNames().stream().noneMatch(k -> k.startsWith("websearch.")));
        assertEquals("0", props.getProperty("file.watch.maxFileSizeKb"));
        assertEquals(FileFilterConfig.DEFAULT_EXTENSIONS_CSV,
                props.getProperty("file.watch.extensions"));
        assertEquals("true", props.getProperty("file.watch.respectGitIgnore"));
        assertFalse(props.stringPropertyNames().stream()
                .anyMatch(DeprecatedKeys::contains));
        assertEquals("true", props.getProperty("agent.compaction.enabled"));
        assertEquals("30", props.getProperty("agent.compaction.triggerMessages"));
        assertEquals("60000", props.getProperty("agent.compaction.triggerTokens"));
        assertEquals("./data/events", props.getProperty("events.data-dir"));
        assertEquals("./data/events/raw", props.getProperty("events.raw.dir"));
        assertEquals("31", props.getProperty("events.raw.query.maxRangeDays"));
        assertEquals("1000", props.getProperty("events.raw.query.maxPageSize"));
        assertEquals("10737418240", props.getProperty("events.raw.lowDisk.warnBytes"));
        assertEquals("1073741824", props.getProperty("events.raw.lowDisk.blockBytes"));
        assertEquals("latest", props.getProperty("events.raw.integrity.startupScope"));
        assertEquals("1000", props.getProperty("events.raw.projector.batchSize"));
    }

    @Test
    void testDefaultsDisableCompaction(@TempDir Path dir) {
        Config c = Config.testDefaults(dir);
        assertFalse(c.agentCompactionEnabled(), "unit tests opt in to compaction explicitly");
    }

    @Test
    void retiredWebSearchKeysNeverBecomeEffectiveFromTomlOrEnvironment(@TempDir Path dir) throws Exception {
        var environment = java.util.Map.of("WEBSEARCH_ENABLED", "true", "WEBSEARCH_MCP_URL",
                "https://env.invalid/mcp", "WEBSEARCH_API_KEY", "legacy-environment-secret");
        var legacy = """
                [websearch]
                enabled = true
                mcp-url = "https://toml.invalid/mcp"
                api-key = "legacy-toml-secret"
                [llm]
                model = "unchanged-model"
                """;
        var file = dir.resolve("config.toml");
        Files.writeString(file, legacy);
        assertEquals("unchanged-model", Config.load(dir, environment).llmModel());
        assertEquals(legacy, Files.readString(file));

        var user = new Properties();
        TomlSupport.parseAndFlatten(legacy).forEach(user::setProperty);
        for (var input : java.util.List.of(user, new Properties())) {
            var snapshot = ConfigResolver.resolve(input, environment);
            for (String key : java.util.List.of("websearch.enabled", "websearch.mcp-url", "websearch.api-key")) {
                assertTrue(DeprecatedKeys.contains(key));
                assertFalse(SupportedKeys.contains(key));
                assertFalse(ConfigPolicy.requiresRestart(key));
                assertFalse(snapshot.values().containsKey(key));
                assertFalse(snapshot.properties().containsKey(key));
                assertFalse(snapshot.publicValues().containsKey(key));
            }
        }
    }

    @Test
    void wikiTitleBudgetDefaultsAreConsistent(@TempDir Path dir) {
        assertEquals("24000", Config.loadClasspathProps().getProperty("wiki.prompt.maxContentChars"));
        assertEquals("24000", SupportedKeys.defaults().get("wiki.prompt.maxContentChars"));
        assertEquals(24_000, Config.load(dir, java.util.Map.of()).wikiPromptMaxContentChars());
        assertEquals(24_000, Config.testDefaults(dir).wikiPromptMaxContentChars());
    }

    @Test
    void wikiGenerationBudgetsAreBoundedAndConfigurable(@TempDir Path dir) throws Exception {
        assertEquals(6, Config.load(dir, java.util.Map.of()).wikiSummaryMaxCalls());
        assertEquals(32000, Config.load(dir, java.util.Map.of()).wikiSummaryMaxRequestChars());
        Files.writeString(dir.resolve("config.toml"), "[wiki.summary]\nmaxCalls=2\nmaxRequestChars=16000\n");
        assertEquals(2, Config.load(dir, java.util.Map.of()).wikiSummaryMaxCalls());
        assertEquals(16000, Config.load(dir, java.util.Map.of()).wikiSummaryMaxRequestChars());
        Files.writeString(dir.resolve("config.toml"), "[wiki.summary]\nmaxCalls=100\nmaxRequestChars=1\n");
        assertEquals(6, Config.load(dir, java.util.Map.of()).wikiSummaryMaxCalls());
        assertEquals(32000, Config.load(dir, java.util.Map.of()).wikiSummaryMaxRequestChars());
    }

    @Test
    void wikiTitleBudgetKeepsExplicitOverridesAndFallsBackBelowMinimum(@TempDir Path dir) throws Exception {
        var environment = java.util.Map.of("WIKI_PROMPT_MAX_CONTENT_CHARS", "36000");
        assertEquals(36_000, Config.load(dir, environment).wikiPromptMaxContentChars());

        Path file = dir.resolve("config.toml");
        Files.writeString(file, "[wiki]\nprompt.maxContentChars = 12000\n");
        assertEquals(12_000, Config.load(dir, environment).wikiPromptMaxContentChars());

        Files.writeString(file, "[wiki]\nprompt.maxContentChars = 999\n");
        assertEquals(24_000, Config.load(dir, environment).wikiPromptMaxContentChars());

        Files.writeString(file, "[wiki]\nprompt.maxContentChars = 1000\n");
        assertEquals(1_000, Config.load(dir, environment).wikiPromptMaxContentChars());
    }

    @Test
    void wikiPeriodBudgetsPreserveDefaultsOverridesAndRejectInvalidValues(@TempDir Path dir) throws Exception {
        for (String key : java.util.List.of("periodMaxCalls", "periodMaxTokens", "outputTokenReserve")) {
            assertEquals(SupportedKeys.defaults().get("wiki.summary." + key),
                    Config.loadClasspathProps().getProperty("wiki.summary." + key));
            assertTrue(ConfigPolicy.requiresRestart("wiki.summary." + key));
        }
        Config defaults = Config.load(dir, java.util.Map.of());
        assertEquals(12, defaults.wikiSummaryPeriodMaxCalls());
        assertEquals(256000L, defaults.wikiSummaryPeriodMaxTokens());
        assertEquals(4096, Config.testDefaults(dir).wikiSummaryOutputTokenReserve());
        var environment = java.util.Map.of("WIKI_SUMMARY_PERIOD_MAX_CALLS", "24",
                "WIKI_SUMMARY_PERIOD_MAX_TOKENS", "512000", "WIKI_SUMMARY_OUTPUT_TOKEN_RESERVE", "8192");
        Config configured = Config.load(dir, environment);
        assertEquals(24, configured.wikiSummaryPeriodMaxCalls());
        assertEquals(512000L, configured.wikiSummaryPeriodMaxTokens());
        assertEquals(8192, configured.wikiSummaryOutputTokenReserve());
        Files.writeString(dir.resolve("config.toml"), """
                [wiki.summary]
                periodMaxCalls = 18
                periodMaxTokens = 400000
                outputTokenReserve = 2048
                """);
        Config explicit = Config.load(dir, environment);
        assertEquals(18, explicit.wikiSummaryPeriodMaxCalls());
        assertEquals(400000L, explicit.wikiSummaryPeriodMaxTokens());
        assertEquals(2048, explicit.wikiSummaryOutputTokenReserve());
        for (String invalid : java.util.List.of("-1", "0", "1000000001", "\"invalid\"")) {
            Files.writeString(dir.resolve("config.toml"), "[wiki.summary]\nperiodMaxCalls=" + invalid
                    + "\nperiodMaxTokens=" + invalid + "\noutputTokenReserve=" + invalid + "\n");
            Config fallback = Config.load(dir, java.util.Map.of());
            assertEquals(12, fallback.wikiSummaryPeriodMaxCalls(), invalid);
            assertEquals(256000L, fallback.wikiSummaryPeriodMaxTokens(), invalid);
            assertEquals(4096, fallback.wikiSummaryOutputTokenReserve(), invalid);
        }
    }

    @Test
    void explicitEmptyFileExtensionListRemainsFailClosed(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.toml"), """
                [file.watch]
                extensions = []
                respectGitIgnore = false
                """, StandardCharsets.UTF_8);

        Config config = Config.load(dir);

        assertEquals("", config.fileWatchExtensions());
        assertFalse(config.fileWatchRespectGitIgnore());
        assertNull(config.fileWatchConfigurationError());
    }

    @Test
    void fileFilterStartupParsingMatchesRawValidationRangeAndBooleanRules(@TempDir Path dir)
            throws Exception {
        Files.writeString(dir.resolve("config.toml"), """
                [file.watch]
                maxFileSizeKb = 3000000000
                respectGitIgnore = true
                """, StandardCharsets.UTF_8);
        Config large = Config.load(dir);
        assertEquals(3_000_000_000L, large.fileWatchMaxFileSizeKb());
        assertNull(large.fileWatchConfigurationError());

        Files.writeString(dir.resolve("config.toml"), """
                [file.watch]
                respectGitIgnore = "maybe"
                """, StandardCharsets.UTF_8);
        Config invalid = Config.load(dir);
        assertNotNull(invalid.fileWatchConfigurationError());
        assertTrue(invalid.fileWatchConfigurationError().contains("true 或 false"));
    }

    @Test
    void loadsAndNormalizesCompactionSettings(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.toml"), """
                [agent.compaction]
                enabled = true
                triggerMessages = 12
                triggerTokens = 20000
                keepMessages = 4
                keepTokens = 5000
                """, StandardCharsets.UTF_8);

        withConfigDir(dir, () -> {
            Config c = Config.load(dir);
            assertTrue(c.agentCompactionEnabled());
            assertEquals(12, c.agentCompactionTriggerMessages());
            assertEquals(20000, c.agentCompactionTriggerTokens());
            assertEquals(4, c.agentCompactionKeepMessages());
            assertEquals(5000, c.agentCompactionKeepTokens());
        });
    }

    @Test
    void singleThresholdCompactionKeepsABoundedUsableCutoff(@TempDir Path dir)
            throws Exception {
        Files.writeString(dir.resolve("config.toml"), """
                [agent.compaction]
                enabled = true
                triggerMessages = 12
                triggerTokens = 0
                keepMessages = 999999
                keepTokens = 999999
                """, StandardCharsets.UTF_8);

        withConfigDir(dir, () -> {
            Config c = Config.load(dir);
            assertEquals(4, c.agentCompactionKeepMessages());
            assertEquals(0, c.agentCompactionKeepTokens(),
                    "message-only mode must use AgentScope's message cutoff");
        });

        Files.writeString(dir.resolve("config.toml"), """
                [agent.compaction]
                enabled = true
                triggerMessages = 0
                triggerTokens = 20000
                keepMessages = 999999
                keepTokens = 0
                """, StandardCharsets.UTF_8);

        withConfigDir(dir, () -> {
            Config c = Config.load(dir);
            assertEquals(10, c.agentCompactionKeepMessages());
            assertEquals(5000, c.agentCompactionKeepTokens(),
                    "token-only mode needs a positive cutoff below its trigger");
        });
    }

    @Test
    void removedFeatureKeysAreAcceptedButHaveNoRuntimeComponents(@TempDir Path dir)
            throws Exception {
        Files.writeString(dir.resolve("config.toml"), """
                [aw.ocr]
                engine = "paddle"
                [aw.audio]
                enabled = true
                """, StandardCharsets.UTF_8);

        withConfigDir(dir, () -> {
            Config config = Config.load(dir);
            assertNotNull(config);
            var componentNames = java.util.Arrays.stream(Config.class.getRecordComponents())
                    .map(java.lang.reflect.RecordComponent::getName)
                    .toList();
            assertFalse(componentNames.stream().anyMatch(name ->
                    name.toLowerCase().contains("ocr") || name.toLowerCase().contains("audio")));
        });
    }

    // ── TOML overlay load priority (SPEC-TOML-LOAD-002a) ──────────────────

    @Test
    void tomlOverridesClasspathDefault(@TempDir Path dir) throws Exception {
        Properties props = new Properties();
        props.setProperty("llm.model", "gpt-4o"); // classpath default
        Files.writeString(dir.resolve("config.toml"), "[llm]\nmodel = \"custom-x\"\n",
                StandardCharsets.UTF_8);

        Config.overlayUserConfig(props, dir);

        assertEquals("custom-x", props.getProperty("llm.model"));
    }

    @Test
    void configuredAwPortComesFromToml(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.toml"), "[events]\nport = 45731\n",
                StandardCharsets.UTF_8);

        withConfigDir(dir, () -> {
            Config config = Config.load(dir);
            assertEquals(45731, config.eventsPort());
            assertEquals("http://localhost:45731/api/0", config.eventsBaseUrl());
        });
    }

    @Test
    void rawEventSettingsUseDefaultsAndParseTomlOverrides(@TempDir Path dir) throws Exception {
        Config defaults = Config.testDefaults(dir);
        assertEquals(dir.resolve("events"), defaults.eventsDataDir());
        assertEquals(dir.resolve("events/raw"), defaults.eventsRawDir());
        assertEquals(31, defaults.eventsRawQueryMaxRangeDays());
        assertEquals(1000, defaults.eventsRawQueryMaxPageSize());
        assertEquals(10_737_418_240L, defaults.eventsRawLowDiskWarnBytes());
        assertEquals(1_073_741_824L, defaults.eventsRawLowDiskBlockBytes());
        assertEquals(RawIntegrityPolicy.LATEST, defaults.eventsRawIntegrityStartupScope());
        assertEquals(1000, defaults.eventsRawProjectorBatchSize());

        Path rawDir = dir.resolve("永久原始事件");
        Files.writeString(dir.resolve("config.toml"), """
                [events.raw]
                dir = '%s'
                [events.export]
                maxRangeDays = 7
                maxPageSize = 250
                [events.storage.lowDisk]
                warnBytes = 8589934592
                blockBytes = 536870912
                [events.raw.integrity]
                startupScope = "all"
                [events.raw.projector]
                batchSize = 128
                """.formatted(rawDir),
                StandardCharsets.UTF_8);

        Config configured = Config.load(dir);
        assertEquals(rawDir, configured.eventsRawDir());
        assertEquals(7, configured.eventsRawQueryMaxRangeDays());
        assertEquals(1000, configured.eventsRawQueryMaxPageSize());
        assertEquals(8_589_934_592L, configured.eventsRawLowDiskWarnBytes());
        assertEquals(536_870_912L, configured.eventsRawLowDiskBlockBytes());
        assertEquals(RawIntegrityPolicy.ALL, configured.eventsRawIntegrityStartupScope());
        assertEquals(1000, configured.eventsRawProjectorBatchSize());
    }

    @Test
    void rawIntegrityPolicyAcceptsOnlyLatestAndAll() {
        assertEquals(RawIntegrityPolicy.LATEST, RawIntegrityPolicy.parse("latest"));
        assertEquals(RawIntegrityPolicy.ALL, RawIntegrityPolicy.parse("ALL"));
        assertThrows(IllegalArgumentException.class, () -> RawIntegrityPolicy.parse("none"));
    }

    @Test
    void rawDirectoryDefaultsUnderConfiguredAwDataDirectory(@TempDir Path dir) throws Exception {
        Path awDir = dir.resolve("自定义-aw");
        Files.writeString(dir.resolve("config.toml"),
                "[events]\ndata-dir = '" + awDir + "'\n", StandardCharsets.UTF_8);

        Config configured = Config.load(dir);

        assertEquals(awDir.resolve("raw"), configured.eventsRawDir());
    }

    @Test
    void invalidRawRuntimeSettingsAreRejected(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.toml"), """
                [events.storage.lowDisk]
                warnBytes = 1024
                blockBytes = 1024
                """, StandardCharsets.UTF_8);

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, () -> Config.load(dir));
        assertTrue(error.getMessage().contains("配置无效"), error.getMessage());
    }

    @Test
    void externalAwModeKeepsConfiguredBaseUrl(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.toml"), """
                [events]
                mode = "external"
                port = 45731
                base-url = "http://example.test:5600/api/0"
                """, StandardCharsets.UTF_8);

        withConfigDir(dir, () ->
                assertEquals("http://example.test:5600/api/0", Config.load(dir).eventsBaseUrl()));
    }

    @Test
    void configTomlCanChooseMemoryDirectory(@TempDir Path dir) throws Exception {
        Path memoryDir = dir.resolve("自定义记忆");
        Files.writeString(dir.resolve("config.toml"),
                "memory.dir = '" + memoryDir + "'\n",
                StandardCharsets.UTF_8);

        withConfigDir(dir, () -> assertEquals(memoryDir, Config.load(dir).memoryDir()));
    }

    @Test
    void chineseTomlValueRoundTripsThroughOverlay(@TempDir Path dir) throws Exception {
        // SPEC-TOML-TST-011 load half: UTF-8 中文 value survives parse + overlay.
        Files.writeString(dir.resolve("config.toml"),
                "[events]\ndata-dir = 'D:\\数据\\中文'\n", StandardCharsets.UTF_8);

        Properties props = new Properties();
        Config.overlayUserConfig(props, dir);

        assertEquals("D:\\数据\\中文", props.getProperty("events.data-dir"));
    }

    @Test
    void brokenTomlIsSkippedWithoutOverlay(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.toml"), "llm.model = \n",
                StandardCharsets.UTF_8); // syntactically invalid

        Properties props = new Properties();
        props.setProperty("llm.model", "default");
        Config.overlayUserConfig(props, dir); // must not throw

        assertEquals("default", props.getProperty("llm.model"));
    }

    @Test
    void defaultConfigDirTargetsPortableDataDirectory() {
        assertEquals(Path.of("./data/config"), Config.resolveConfigDir());
    }

    private static void withConfigDir(Path dir, ThrowingRunnable action) throws Exception {
        Files.createDirectories(dir);
        action.run();
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
    @Test void chatGptProviderDefaultsAndEmbeddingRemainSeparate(@TempDir Path dir) throws Exception {
        Config legacy = Config.load(dir, java.util.Map.of());
        assertEquals("api-key", legacy.llmProvider());
        assertEquals("", legacy.llmChatgptAccount());
        assertEquals("", legacy.llmChatgptModel());
        Files.writeString(dir.resolve("config.toml"), "[llm]\nprovider='chatgpt'\nchatgpt-account='account-1'\nchatgpt-model='plan-model'\napi-key='existing-api-key'\n");
        Config config = Config.load(dir, java.util.Map.of());
        assertEquals("existing-api-key", config.embeddingApiKey());
        assertEquals("gpt-4o", config.llmModel());
        var selected = LlmSettings.from(config);
        assertEquals("plan-model", selected.requestModel());
        assertEquals("https://api.openai.com/v1", selected.requestBaseUrl());
        assertTrue(selected.available());
        assertFalse(config.embeddingEnabled());
        assertFalse(selected.toString().contains("existing-api-key"));
    }

    @Test
    void desktopKnowledgeUiDefaultsHiddenAndSupportsTomlAndEnvironment(@TempDir Path dir) throws Exception {
        assertEquals("false", Config.loadClasspathProps().getProperty("desktop.knowledge.enabled"));
        assertEquals("false", SupportedKeys.defaults().get("desktop.knowledge.enabled"));
        assertEquals(TomlSupport.KeyType.BOOLEAN, SupportedKeys.types().get("desktop.knowledge.enabled"));
        assertFalse(Config.testDefaults(dir).desktopKnowledgeEnabled());
        assertFalse(Config.load(dir, java.util.Map.of()).desktopKnowledgeEnabled());

        assertTrue(Config.load(dir, java.util.Map.of("DESKTOP_KNOWLEDGE_ENABLED", "true")).desktopKnowledgeEnabled());

        Path file = dir.resolve("config.toml");
        Files.writeString(file, "[desktop]\nknowledge.enabled = false\n", StandardCharsets.UTF_8);
        assertFalse(Config.load(dir, java.util.Map.of("DESKTOP_KNOWLEDGE_ENABLED", "true")).desktopKnowledgeEnabled());

        Files.writeString(file, "[desktop]\nknowledge.enabled = true\n", StandardCharsets.UTF_8);
        assertTrue(Config.load(dir, java.util.Map.of()).desktopKnowledgeEnabled());

        Files.writeString(file, "[desktop.knowledge]\nenabled = true\n", StandardCharsets.UTF_8);
        assertTrue(Config.load(dir, java.util.Map.of()).desktopKnowledgeEnabled());

        Properties invalid = new Properties();
        invalid.setProperty("desktop.knowledge.enabled", "yes");
        assertThrows(IllegalArgumentException.class, () -> ConfigResolver.resolve(invalid, java.util.Map.of()));
    }

}
