package com.selfanalyst.agent;

import com.selfanalyst.config.Config;
import com.selfanalyst.config.ConfigResolver;
import com.selfanalyst.config.LlmSettings;
import com.selfanalyst.desktop.store.UserConfigStore;
import com.selfanalyst.usage.UsageMeter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class CliRuntimeIntegrationTest {
    @TempDir Path tempDir;

    private static Path createFakeCodexShim(Path root, String jsBody) throws Exception {
        Path npmDir = root.resolve("fake-npm");
        Path js = npmDir.resolve("node_modules/@openai/codex/bin/codex.js");
        Files.createDirectories(js.getParent());
        Files.writeString(js, jsBody, StandardCharsets.UTF_8);
        Path shim = npmDir.resolve("codex.cmd");
        Files.writeString(shim,
                "@ECHO off\r\n\"%_prog%\" \"%dp0%\\node_modules\\@openai\\codex\\bin\\codex.js\" %*\r\n",
                StandardCharsets.UTF_8);
        return shim;
    }

    @Test void cliProviderDrivesPlainChatUsageMeteringCacheIdentityAndHotReload() throws Exception {
        Path shim = createFakeCodexShim(tempDir, """
                let prompt = '';
                process.stdin.setEncoding('utf8');
                process.stdin.on('data', d => prompt += d);
                process.stdin.on('end', () => {
                  const text = prompt.includes('SUMMARY_MARKER') ? 'CLI summary OK' : 'CLI chat answer';
                  console.log(JSON.stringify({ type: 'item.delta', delta: text }));
                  console.log(JSON.stringify({ type: 'item.completed', item: { type: 'agent_message', text } }));
                  console.log(JSON.stringify({ type: 'turn.completed', usage: { input_tokens: 30, output_tokens: 9 } }));
                });
                """);

        Path configDir = tempDir.resolve("config");
        Path memoryDir = tempDir.resolve("memory");
        UserConfigStore store = new UserConfigStore(configDir);
        store.saveRaw("[llm]\nprovider = 'cli'\ncli-backend = 'codex'\ncli-command = '" + shim + "'\ncli-model = 'gpt-5.4'\n");

        Properties user = store.loadUser();
        user.setProperty("memory.dir", memoryDir.toString());
        Config config = ConfigResolver.resolve(user, Map.of()).config();
        UsageMeter meter = new UsageMeter(config, memoryDir);

        try (SelfAnalystAgent agent = new SelfAnalystAgent(config, null, null, store, null, meter)) {
            assertTrue(agent.isLlmAvailable());
            assertEquals("cli://codex", agent.currentModelTarget());

            // PlainTask (Wiki summary / compaction path)
            try (var plain = agent.plainTask()) {
                assertTrue(plain.available());
                String cacheId = plain.cacheIdentity();
                assertTrue(cacheId.startsWith("plain-sha256-"));
                assertFalse(cacheId.contains(shim.toString()));
                String summary = plain.complete("SUMMARY_MARKER test", Duration.ofSeconds(15));
                assertEquals("CLI summary OK", summary);
            }

            // Interactive chat path
            String reply = agent.chat("0123456789abcdef0123456789abcdef", "abcdef012345", "Hello CLI").block(Duration.ofSeconds(20));
            assertEquals("CLI chat answer", reply);

            Map<String, Object> usage = agent.usageSnapshot();
            assertEquals(78L, ((Number) usage.get("totalTokens")).longValue());

            // Hot-reload to missing CLI binary degrades gracefully without crashing
            Path missing = tempDir.resolve("does-not-exist.exe");
            agent.configuration().updateLlm(Map.of("llm.cli-command", missing.toString()));
            assertFalse(agent.isLlmAvailable());

            // Hot-reload back to valid CLI recovers without restart
            agent.configuration().updateLlm(Map.of("llm.cli-command", shim.toString()));
            assertTrue(agent.isLlmAvailable());
        }
    }

    @Test void plainCacheIdentityDistinguishesBackendAndModelButNotLocalPath() {
        var a = new LlmSettings("", "https://api.openai.com/v1", "gpt-4o", 0.7,
                "cli", "", "", "system", "codex", "C:\\a\\codex.exe", "gpt-5.4");
        var b = new LlmSettings("", "https://api.openai.com/v1", "gpt-4o", 0.7,
                "cli", "", "", "system", "codex", "D:\\b\\codex.exe", "gpt-5.4");
        var c = new LlmSettings("", "https://api.openai.com/v1", "gpt-4o", 0.7,
                "cli", "", "", "system", "antigravity", "", "gpt-5.4");
        var d = new LlmSettings("", "https://api.openai.com/v1", "gpt-4o", 0.7,
                "cli", "", "", "system", "codex", "", "");

        assertEquals(
                SelfAnalystAgent.plainCacheIdentity(a, "zh", "sys"),
                SelfAnalystAgent.plainCacheIdentity(b, "zh", "sys"));
        assertNotEquals(
                SelfAnalystAgent.plainCacheIdentity(a, "zh", "sys"),
                SelfAnalystAgent.plainCacheIdentity(c, "zh", "sys"));
        assertNotEquals(
                SelfAnalystAgent.plainCacheIdentity(a, "zh", "sys"),
                SelfAnalystAgent.plainCacheIdentity(d, "zh", "sys"));
    }
}
