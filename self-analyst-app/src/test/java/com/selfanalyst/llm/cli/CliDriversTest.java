package com.selfanalyst.llm.cli;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CliDriversTest {
    @Test void codexDriverBuildsIsolatedArgsAndParsesJsonlEvents() {
        CliDriver driver = CliDrivers.forBackend(CliBackend.CODEX);
        assertEquals("0.179.0", driver.parseVersion("WARNING: stale dir\ncodex-cli 0.179.0\n", ""));
        assertFalse(driver.supportsModelDiscovery());
        assertTrue(driver.supportsHeadlessImages());

        List<String> args = driver.buildInferenceArgs("gpt-5.4", List.of(Path.of("img.png")));
        assertTrue(args.contains("exec"));
        assertTrue(args.contains("--ephemeral"));
        assertTrue(args.contains("--json"));
        assertTrue(args.contains("--sandbox"));
        assertTrue(args.contains("read-only"));
        assertTrue(args.contains("-m"));
        assertTrue(args.contains("gpt-5.4"));
        assertTrue(args.contains("-i"));
        assertEquals("-", args.getLast());

        assertInstanceOf(CliDriver.ParsedEvent.Ignored.class, driver.parseOutputLine("WARNING: temp dir"));
        var delta = assertInstanceOf(CliDriver.ParsedEvent.TextDelta.class,
                driver.parseOutputLine("{\"type\":\"item.delta\",\"delta\":\"Hel\"}"));
        assertEquals("Hel", delta.text());

        var completedItem = assertInstanceOf(CliDriver.ParsedEvent.FinalText.class,
                driver.parseOutputLine("{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":\"Hello\"}}"));
        assertEquals("Hello", completedItem.text());

        var done = assertInstanceOf(CliDriver.ParsedEvent.Completed.class,
                driver.parseOutputLine("{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":12,\"output_tokens\":5,\"cached_input_tokens\":3}}"));
        assertNotNull(done.usage());
        assertEquals(12, done.usage().getInputTokens());
        assertEquals(5, done.usage().getOutputTokens());

        assertEquals(CliException.Code.CLI_AUTH_REQUIRED, driver.classifyFailure(1, "Error: not logged in; run codex login"));
        assertEquals(CliException.Code.CLI_RATE_LIMIT, driver.classifyFailure(1, "HTTP 429 rate limit exceeded"));
        assertEquals(CliException.Code.CLI_MODEL_NOT_FOUND, driver.classifyFailure(1, "unknown model: bad-id"));
    }

    @Test void antigravityDriverParsesModelsAndStreamJson() {
        CliDriver driver = CliDrivers.forBackend(CliBackend.ANTIGRAVITY);
        assertEquals("1.6.1", driver.parseVersion("1.6.1\n", ""));
        assertTrue(driver.supportsModelDiscovery());
        assertFalse(driver.supportsHeadlessImages());

        String modelsOutput = """
                Fetching available models...
                gemini-4-neon-high\tGemini Neon (High)
                gemini-4-neon-high\tGemini Neon (High)
                gemini-4-carbon-medium\tGemini Carbon (Medium)
                --bad-flag\tIgnored
                """;
        assertEquals(List.of("gemini-4-neon-high", "gemini-4-carbon-medium"),
                driver.parseDiscoveredModels(modelsOutput));

        List<String> args = driver.buildInferenceArgs("gemini-4-neon-high", List.of());
        assertTrue(args.contains("--print"));
        assertTrue(args.contains("--output-format"));
        assertTrue(args.contains("stream-json"));
        assertTrue(args.contains("--disable-slash-commands"));
        assertTrue(args.contains("--sandbox"));
        assertTrue(args.contains("--model"));
        assertTrue(args.contains("gemini-4-neon-high"));

        var delta = assertInstanceOf(CliDriver.ParsedEvent.TextDelta.class,
                driver.parseOutputLine("{\"type\":\"content_block_delta\",\"delta\":{\"text\":\"Hi\"}}"));
        assertEquals("Hi", delta.text());

        var result = assertInstanceOf(CliDriver.ParsedEvent.FinalText.class,
                driver.parseOutputLine("{\"type\":\"result\",\"result\":\"Hi there\",\"is_error\":false,\"usage\":{\"input_tokens\":20,\"output_tokens\":8}}"));
        assertTrue(result.completed());
        assertEquals("Hi there", result.text());
        assertEquals(20, result.usage().getInputTokens());
    }

    @Test void claudeDriverDisablesBuiltInToolsAndParsesStreamJson() {
        CliDriver driver = CliDrivers.forBackend(CliBackend.CLAUDE);
        assertEquals("2.1.348", driver.parseVersion("2.1.348 (Claude Code)\n", ""));
        assertFalse(driver.supportsModelDiscovery());
        assertFalse(driver.supportsHeadlessImages());

        List<String> args = driver.buildInferenceArgs("", List.of());
        assertTrue(args.contains("-p"));
        assertTrue(args.contains("--tools"));
        assertTrue(args.contains(""));
        assertTrue(args.contains("--strict-mcp-config"));
        assertTrue(args.contains("--no-session-persistence"));
        assertFalse(args.contains("--model"));

        var delta = assertInstanceOf(CliDriver.ParsedEvent.TextDelta.class,
                driver.parseOutputLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"OK\"}}}"));
        assertEquals("OK", delta.text());

        var err = assertInstanceOf(CliDriver.ParsedEvent.ErrorEvent.class,
                driver.parseOutputLine("{\"type\":\"result\",\"is_error\":true,\"result\":\"Authentication failed: please login\"}"));
        assertEquals(CliException.Code.CLI_AUTH_REQUIRED, err.code());
    }
}
