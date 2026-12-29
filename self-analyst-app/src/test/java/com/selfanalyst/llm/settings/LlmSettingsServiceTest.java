package com.selfanalyst.llm.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.config.*;
import com.selfanalyst.desktop.store.UserConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LlmSettingsServiceTest {
    @TempDir Path dir;
    private LlmSettingsService service(UserConfigStore store) {
        Map<String, String> env = Map.of("OPENAI_API_KEY", "private-environment-key", "LLM_MODEL", "environment-model");
        var configuration = new ConfigApplicationService(store, ConfigResolver.resolve(store.loadUser(), env).config(), env);
        return new LlmSettingsService(new TomlLlmSettingsRepository(configuration));
    }
    @Test void readsWithoutWritingAndKeepsCredentialsPrivate() throws Exception {
        var store = new UserConfigStore(dir); var service = service(store);
        var snapshot = service.read();
        assertFalse(snapshot.fields().containsKey("maxTokens"));
        assertEquals("environment-model", snapshot.fields().get("model").effectiveValue());
        assertEquals("environment", snapshot.credential().source());
        assertTrue(snapshot.credential().configured());
        assertFalse(Files.exists(store.filePath()));
        String json = new ObjectMapper().writeValueAsString(snapshot);
        assertFalse(json.contains("private-environment-key")); assertFalse(json.contains("****"));
    }
    @Test void partialUpdatesClearAndResetPreserveOverrides() throws Exception {
        var store = new UserConfigStore(dir); var service = service(store);
        store.saveRaw("# 注释\n[other]\nunknown='keep'\n");
        service.save(Map.of("updates", Map.of("model", "custom")));
        assertTrue(service.read().credential().configured());
        assertTrue(store.readRaw().endsWith("# 注释\n[other]\nunknown='keep'\n"));
        service.save(Map.of("credential", Map.of("action", "replace", "value", "local-key")));
        service.save(Map.of("credential", Map.of("action", "clear")));
        assertEquals("", store.loadUser().getProperty("llm.api-key"));
        assertFalse(service.read().credential().configured());
        service.save(Map.of("credential", Map.of("action", "reset"), "reset", List.of("model")));
        assertTrue(service.read().credential().configured());
        assertEquals("environment-model", service.read().fields().get("model").effectiveValue());
        assertFalse(store.loadUser().containsKey("llm.api-key"));
    }
    @Test void invalidFieldsCannotPersistAndProbeDoesNotSave() throws Exception {
        var store = new UserConfigStore(dir); var service = service(store);
        for (var request : List.of(Map.of("protocol", "anthropic"), Map.of("updates", Map.of("maxTokens", 0.5)),
                Map.of("updates", Map.of("maxTokens", 32)), Map.of("updates", Map.of("maxTokens", 0)),
                Map.of("reset", List.of("maxTokens")),
                Map.of("updates", Map.of("temperature", 3)), Map.of("updates", Map.of("model", "")),
                Map.of("updates", Map.of("model", "x"), "reset", List.of("model")),
                Map.of("credential", Map.of("action", "keep", "value", "oops")),
                Map.of("credential", Map.of("action", "replace", "value", "")))) {
            assertThrows(IllegalArgumentException.class, () -> service.save(new LinkedHashMap<>(request)));
        }
        assertThrows(IllegalArgumentException.class, () -> service.connection(Map.of("baseUrl", "http://127.0.0.1:1234/v1"), false));
        var connection = service.connection(Map.of("baseUrl", "http://127.0.0.1:1234/v1", "model", "test",
                "credential", Map.of("action", "replace", "value", "probe-key")), false);
        assertEquals("probe-key", connection.apiKey());
        assertFalse(Files.exists(store.filePath()));
        assertThrows(IllegalArgumentException.class, () -> LlmSettingsService.baseUrl("https://example.org/v1?key=secret"));
    }
    @Test void invalidFileIsNotTreatedAsEmpty() throws Exception {
        var store = new UserConfigStore(dir); var service = service(store);
        store.saveRaw("[invalid");
        assertThrows(RuntimeException.class, service::read);
        assertThrows(RuntimeException.class, () -> service.save(Map.of("updates", Map.of("model", "x"))));
        assertEquals("[invalid", store.readRaw());
    }
    @Test void chatGptSelectionPreservesApiConfigurationAndNeverStoresTokens() throws Exception {
        var store = new UserConfigStore(dir); var service = service(store);
        store.saveRaw("# keep comment\n[llm]\napi-key='private-api-key'\nmodel='api-model'\nbase-url='https://api.example.test/v1'\ntemperature=0.3\n");
        service.save(Map.of("updates", Map.of("provider", "chatgpt", "chatgptAccount", "account-1", "chatgptModel", "subscription-model")));
        var snapshot = service.read();
        assertEquals("openai-responses", snapshot.protocol());
        assertEquals("chatgpt", snapshot.fields().get("provider").effectiveValue());
        assertEquals("api-model", snapshot.fields().get("model").effectiveValue());
        assertEquals("account-1", snapshot.fields().get("chatgptAccount").effectiveValue());
        assertEquals("private-api-key", store.loadUser().getProperty("llm.api-key"));
        assertTrue(store.readRaw().startsWith("# keep comment"));
        assertFalse(store.readRaw().contains("access_token"));
        service.save(Map.of("updates", Map.of("provider", "api-key")));
        assertEquals("openai-completions", service.read().protocol());
        assertEquals("subscription-model", service.read().fields().get("chatgptModel").effectiveValue());
    }
    @Test void rejectsInvalidProviderAndIncompleteChatGptSelection() throws Exception {
        var store = new UserConfigStore(dir); var service = service(store);
        assertThrows(IllegalArgumentException.class, () -> service.save(Map.of("updates", Map.of("provider", "unknown"))));
        assertThrows(IllegalArgumentException.class, () -> service.save(Map.of("updates", Map.of("provider", "chatgpt"))));
        assertThrows(IllegalArgumentException.class, () -> service.save(Map.of("updates", Map.of("chatgptAccount", "a\nb"))));
        assertFalse(Files.exists(store.filePath()));
    }

    @Test void presetsIncludeGoogleAiStudioAndProxySupportsValidationAndCredentialGuard() throws Exception {
        assertTrue(LlmSettingsService.presets().stream().anyMatch(p ->
                "google-ai-studio".equals(p.get("id"))
                        && "Google AI Studio".equals(p.get("name"))
                        && "https://generativelanguage.googleapis.com/v1beta/openai".equals(p.get("baseUrl"))));

        var store = new UserConfigStore(dir); var service = service(store);
        assertEquals("system", service.read().fields().get("proxy").effectiveValue());

        service.save(Map.of("updates", Map.of("proxy", "HTTP://127.0.0.1:7897/")));
        assertEquals("http://127.0.0.1:7897", service.read().fields().get("proxy").effectiveValue());
        assertEquals("http://127.0.0.1:7897", store.loadUser().getProperty("llm.proxy"));

        for (String bad : List.of("", "socks5://127.0.0.1:7897", "http://user:pass@127.0.0.1:7897", "http://127.0.0.1")) {
            IllegalArgumentException err = assertThrows(IllegalArgumentException.class,
                    () -> service.save(Map.of("updates", Map.of("proxy", bad))));
            assertEquals("proxy", err.getMessage());
        }

        // Changing proxy with keep credential is allowed for HTTPS same-baseUrl targets.
        var httpsDraft = service.connection(Map.of("proxy", "direct"), false);
        assertEquals("direct", httpsDraft.proxy());
        assertEquals("private-environment-key", httpsDraft.apiKey());

        // Plaintext HTTP target rejects changing proxy with keep credential.
        service.save(Map.of("updates", Map.of("baseUrl", "http://example.invalid/v1", "proxy", "direct")));
        IllegalArgumentException guard = assertThrows(IllegalArgumentException.class,
                () -> service.connection(Map.of("proxy", "http://127.0.0.1:7897"), false));
        assertEquals("credential_required", guard.getMessage());
        var replaced = service.connection(Map.of("proxy", "http://127.0.0.1:7897",
                "credential", Map.of("action", "replace", "value", "new-key")), false);
        assertEquals("http://127.0.0.1:7897", replaced.proxy());
        assertEquals("new-key", replaced.apiKey());

        service.save(Map.of("reset", List.of("proxy")));
        assertEquals("system", service.read().fields().get("proxy").effectiveValue());
        assertFalse(store.loadUser().containsKey("llm.proxy"));
    }

    @Test void cliProviderSavesIndependentlyAllowsBlankModelAndValidatesInputs() throws Exception {
        var store = new UserConfigStore(dir);
        var service = service(store);
        store.saveRaw("# keep\n[llm]\napi-key='private-api-key'\nmodel='api-model'\ntemperature=0.4\n");

        service.save(Map.of("updates", Map.of(
                "provider", "cli",
                "cliBackend", "antigravity",
                "cliModel", "")));
        var snap = service.read();
        assertEquals("cli", snap.protocol());
        assertEquals("cli", snap.fields().get("provider").effectiveValue());
        assertEquals("antigravity", snap.fields().get("cliBackend").effectiveValue());
        assertEquals("", snap.fields().get("cliModel").effectiveValue());
        assertEquals("api-model", snap.fields().get("model").effectiveValue());
        assertEquals(0.4, snap.fields().get("temperature").effectiveValue());
        assertEquals("private-api-key", store.loadUser().getProperty("llm.api-key"));
        assertTrue(store.readRaw().startsWith("# keep"));

        assertEquals("cliBackend", assertThrows(IllegalArgumentException.class,
                () -> service.save(Map.of("updates", Map.of("cliBackend", "invalid")))).getMessage());
        assertEquals("cliCommand", assertThrows(IllegalArgumentException.class,
                () -> service.save(Map.of("updates", Map.of("cliCommand", "relative/cli.exe")))).getMessage());
        assertEquals("cliModel", assertThrows(IllegalArgumentException.class,
                () -> service.save(Map.of("updates", Map.of("cliModel", "--bad-flag")))).getMessage());

        service.save(Map.of("reset", List.of("cliBackend", "cliModel")));
        assertEquals("codex", service.read().fields().get("cliBackend").effectiveValue());
    }

}
