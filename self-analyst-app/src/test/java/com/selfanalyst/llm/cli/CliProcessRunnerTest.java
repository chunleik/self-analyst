package com.selfanalyst.llm.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CliProcessRunnerTest {
    @TempDir Path tempDir;

    private static CliExecutableResolver.ResolvedCommand nodeScript(Path script) {
        String node = findNode();
        assertNotNull(node, "node executable is required for CLI runner tests");
        return new CliExecutableResolver.ResolvedCommand(List.of(node, script.toAbsolutePath().toString()), script, "override");
    }

    private static String findNode() {
        boolean win = System.getProperty("os.name", "").toLowerCase().startsWith("win");
        String name = win ? "node.exe" : "node";
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(java.io.File.pathSeparator)) {
                Path candidate = Path.of(dir.replace("\"", "").trim(), name);
                if (Files.isRegularFile(candidate)) return candidate.toAbsolutePath().toString();
            }
        }
        if (win) {
            Path fallback = Path.of("C:\\Program Files\\nodejs\\node.exe");
            if (Files.isRegularFile(fallback)) return fallback.toString();
        }
        return null;
    }

    @Test void runsInIsolatedEmptySandboxStreamsLargeStdinAndCleansUp() throws Exception {
        Path script = tempDir.resolve("echo-cli.js");
        Files.writeString(script, """
                const fs = require('fs');
                let data = '';
                process.stdin.setEncoding('utf8');
                process.stdin.on('data', chunk => { data += chunk; });
                process.stdin.on('end', () => {
                  const entries = fs.readdirSync(process.cwd());
                  console.log(JSON.stringify({
                    cwd: process.cwd(),
                    entries: entries.length,
                    stdinLen: data.length,
                    proxy: process.env.HTTPS_PROXY || '',
                    noProxy: process.env.NO_PROXY || '',
                    leakedKey: process.env.LLM_API_KEY || ''
                  }));
                });
                """, StandardCharsets.UTF_8);

        Path sandboxRoot = tempDir.resolve("sandboxes");
        var runner = new CliProcessRunner(sandboxRoot);
        String bigPrompt = "中".repeat(40_000); // > 120 KB UTF-8
        List<String> lines = new ArrayList<>();
        Path usedSandbox;
        try (var ctx = runner.createSandbox()) {
            usedSandbox = ctx.sandboxDir();
            assertTrue(Files.isDirectory(usedSandbox));
            var result = runner.run(nodeScript(script), List.of(), bigPrompt,
                    "http://127.0.0.1:7897", Duration.ofSeconds(15), ctx, lines::add);
            assertEquals(0, result.exitCode());
        }
        assertFalse(Files.exists(usedSandbox), "sandbox directory must be deleted after execution");
        assertEquals(1, lines.size());
        assertTrue(lines.getFirst().contains("\"entries\":0"));
        assertTrue(lines.getFirst().contains("\"stdinLen\":40000"));
        assertTrue(lines.getFirst().contains("\"proxy\":\"http://127.0.0.1:7897\""));
        assertTrue(lines.getFirst().contains("127.0.0.1"));
        assertTrue(lines.getFirst().contains("\"leakedKey\":\"\""));
    }

    @Test void stripsSensitiveAndDirectProxyEnvironmentVariables() {
        Map<String, String> env = new HashMap<>();
        env.put("LLM_API_KEY", "secret-llm");
        env.put("EMBEDDING_API_KEY", "secret-emb");
        env.put("SELFANALYST_DESKTOP_TOKEN", "secret-tok");
        env.put("HTTP_PROXY", "http://127.0.0.1:7897");
        env.put("HTTPS_PROXY", "http://127.0.0.1:7897");
        env.put("https_proxy", "http://127.0.0.1:7897");
        env.put("USERPROFILE", "C:\\Users\\demo");

        CliProcessRunner.applyEnvironment(env, "direct");
        assertFalse(env.containsKey("LLM_API_KEY"));
        assertFalse(env.containsKey("EMBEDDING_API_KEY"));
        assertFalse(env.containsKey("SELFANALYST_DESKTOP_TOKEN"));
        assertFalse(env.containsKey("HTTP_PROXY"));
        assertFalse(env.containsKey("HTTPS_PROXY"));
        assertFalse(env.containsKey("https_proxy"));
        assertEquals("C:\\Users\\demo", env.get("USERPROFILE"));
    }

    @Test void enforcesOutputLimitAndTerminatesTimedOutProcessTree() throws Exception {
        Path floodScript = tempDir.resolve("flood.js");
        Files.writeString(floodScript, "console.log('x'.repeat(2048));\n", StandardCharsets.UTF_8);

        var smallRunner = new CliProcessRunner(tempDir.resolve("sb-limit"), 512, 1024, 512);
        try (var ctx = smallRunner.createSandbox()) {
            CliException ex = assertThrows(CliException.class, () ->
                    smallRunner.run(nodeScript(floodScript), List.of(), "", "direct",
                            Duration.ofSeconds(10), ctx, line -> {}));
            assertEquals(CliException.Code.CLI_RESPONSE_LIMIT, ex.code());
        }

        Path slowScript = tempDir.resolve("slow-tree.js");
        Path pidFile = tempDir.resolve("grandchild.pid");
        Files.writeString(slowScript, """
                const { spawn } = require('child_process');
                const fs = require('fs');
                const child = spawn(process.execPath, ['-e', 'setInterval(() => {}, 1000)'], { stdio: 'ignore' });
                fs.writeFileSync(process.argv[2], String(child.pid));
                setInterval(() => {}, 1000);
                """, StandardCharsets.UTF_8);

        var runner = new CliProcessRunner(tempDir.resolve("sb-timeout"));
        try (var ctx = runner.createSandbox()) {
            CliException ex = assertThrows(CliException.class, () ->
                    runner.run(nodeScript(slowScript), List.of(pidFile.toString()), "", "direct",
                            Duration.ofMillis(700), ctx, line -> {}));
            assertEquals(CliException.Code.CLI_TIMEOUT, ex.code());
        }
        if (Files.exists(pidFile)) {
            long childPid = Long.parseLong(Files.readString(pidFile).trim());
            long deadline = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < deadline
                    && ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false)) {
                Thread.sleep(50);
            }
            assertFalse(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false),
                    "descendant process must be killed on timeout");
        }
    }
}
