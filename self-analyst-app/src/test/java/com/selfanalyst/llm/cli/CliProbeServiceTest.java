package com.selfanalyst.llm.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CliProbeServiceTest {
    @TempDir Path tempDir;

    private static Path createShim(Path root, String name, String jsBody) throws Exception {
        Path npmDir = root.resolve("npm-" + name);
        Path js = npmDir.resolve("node_modules/@fake/pkg/bin/cli.js");
        Files.createDirectories(js.getParent());
        Files.writeString(js, jsBody, StandardCharsets.UTF_8);
        Path shim = npmDir.resolve(name + ".cmd");
        Files.writeString(shim,
                "@ECHO off\r\n\"%_prog%\" \"%dp0%\\node_modules\\@fake\\pkg\\bin\\cli.js\" %*\r\n",
                StandardCharsets.UTF_8);
        return shim;
    }

    @Test void statusDetectsVersionWithoutRunningInferenceAndTestValidatesGeneration() throws Exception {
        Path codexShim = createShim(tempDir, "codex", """
                if (process.argv.includes('--version')) {
                  console.log('codex-cli 0.179.0');
                  process.exit(0);
                }
                process.stdin.resume();
                process.stdin.on('end', () => {
                  if (process.argv.includes('auth-fail')) {
                    console.error('Error: not logged in; run codex login');
                    process.exit(1);
                  }
                  console.log(JSON.stringify({ type: 'item.delta', delta: 'OK' }));
                  console.log(JSON.stringify({ type: 'item.completed', item: { type: 'agent_message', text: 'OK' } }));
                  console.log(JSON.stringify({ type: 'turn.completed', usage: { input_tokens: 5, output_tokens: 1 } }));
                });
                """);

        var resolver = new CliExecutableResolver(true, System.getenv());
        var probe = new CliProbeService(resolver, new CliProcessRunner(tempDir.resolve("sandbox")));

        Map<String, Object> status = probe.status(CliBackend.CODEX, codexShim.toString());
        @SuppressWarnings("unchecked")
        Map<String, Object> active = (Map<String, Object>) status.get("active");
        assertEquals("codex", active.get("id"));
        assertEquals(true, active.get("installed"));
        assertEquals("0.179.0", active.get("version"));
        assertEquals("override", active.get("source"));

        // Codex discovery explicitly reports unsupported_discovery
        Map<String, Object> discover = probe.discoverModels(CliBackend.CODEX, codexShim.toString(), "direct");
        assertEquals(false, discover.get("ok"));
        assertEquals("unsupported_discovery", discover.get("code"));

        // Generation test succeeds
        Map<String, Object> ok = probe.test(CliBackend.CODEX, codexShim.toString(), "", "direct");
        assertEquals(true, ok.get("ok"));
        assertEquals("success", ok.get("code"));

        // Auth failure maps to cli_auth_required without exposing stderr
        Map<String, Object> authFail = probe.test(CliBackend.CODEX, codexShim.toString(), "auth-fail", "direct");
        assertEquals(false, authFail.get("ok"));
        assertEquals("cli_auth_required", authFail.get("code"));
        assertFalse(authFail.toString().contains("codex login"));
    }

    @Test void missingExecutableReturnsCliNotFound() {
        var resolver = new CliExecutableResolver(true, Map.of());
        var probe = new CliProbeService(resolver, new CliProcessRunner(tempDir.resolve("sb")));
        Map<String, Object> res = probe.test(CliBackend.ANTIGRAVITY, tempDir.resolve("missing.exe").toString(), "", "direct");
        assertEquals(false, res.get("ok"));
        assertEquals("cli_not_found", res.get("code"));
    }
}
