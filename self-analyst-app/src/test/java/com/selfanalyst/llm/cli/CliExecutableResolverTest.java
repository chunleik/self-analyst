package com.selfanalyst.llm.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CliExecutableResolverTest {
    @TempDir Path tempDir;

    private static final byte[] PE_HEADER = new byte[]{'M', 'Z', 0x00, 0x00};

    @Test void resolvesNativeWindowsExecutableAndRejectsNonNativeOrShell() throws Exception {
        Path agyExe = tempDir.resolve("agy.exe");
        Files.write(agyExe, PE_HEADER);

        var resolver = new CliExecutableResolver(true, Map.of());
        var resolved = resolver.resolve(CliBackend.ANTIGRAVITY, agyExe.toString());
        assertEquals(List.of(agyExe.toRealPath().toString()), resolved.prefixArgs());
        assertEquals("override", resolved.source());

        Path fakeExe = tempDir.resolve("bad.exe");
        Files.writeString(fakeExe, "not a native binary", StandardCharsets.UTF_8);
        assertEquals(CliException.Code.CLI_INVALID_COMMAND,
                assertThrows(CliException.class,
                        () -> resolver.resolve(CliBackend.ANTIGRAVITY, fakeExe.toString())).code());

        Path shellExe = tempDir.resolve("powershell.exe");
        Files.write(shellExe, PE_HEADER);
        assertEquals(CliException.Code.CLI_INVALID_COMMAND,
                assertThrows(CliException.class,
                        () -> resolver.resolve(CliBackend.CODEX, shellExe.toString())).code());

        assertEquals(CliException.Code.CLI_NOT_FOUND,
                assertThrows(CliException.class,
                        () -> resolver.resolve(CliBackend.ANTIGRAVITY, tempDir.resolve("missing.exe").toString())).code());
    }

    @Test void unpacksWindowsNpmCmdShimToNativeExeOrNodeScriptWithoutShell() throws Exception {
        Path npmDir = tempDir.resolve("npm");
        Path claudeBin = npmDir.resolve("node_modules/@anthropic-ai/claude-code/bin/claude.exe");
        Files.createDirectories(claudeBin.getParent());
        Files.write(claudeBin, PE_HEADER);
        Path claudeCmd = npmDir.resolve("claude.cmd");
        Files.writeString(claudeCmd,
                "@ECHO off\r\n\"%dp0%\\node_modules\\@anthropic-ai\\claude-code\\bin\\claude.exe\" %*\r\n",
                StandardCharsets.UTF_8);

        Path codexJs = npmDir.resolve("node_modules/@openai/codex/bin/codex.js");
        Files.createDirectories(codexJs.getParent());
        Files.writeString(codexJs, "console.log('ok');\n", StandardCharsets.UTF_8);
        Path nodeExe = npmDir.resolve("node.exe");
        Files.write(nodeExe, PE_HEADER);
        Path codexCmd = npmDir.resolve("codex.cmd");
        Files.writeString(codexCmd,
                "@ECHO off\r\n\"%_prog%\" \"%dp0%\\node_modules\\@openai\\codex\\bin\\codex.js\" %*\r\n",
                StandardCharsets.UTF_8);

        var resolver = new CliExecutableResolver(true, Map.of("PATH", npmDir.toString()));

        var claudeResolved = resolver.resolve(CliBackend.CLAUDE, "");
        assertEquals(List.of(claudeBin.toRealPath().toString()), claudeResolved.prefixArgs());
        assertEquals("auto", claudeResolved.source());

        var codexResolved = resolver.resolve(CliBackend.CODEX, "");
        assertEquals(List.of(nodeExe.toRealPath().toString(), codexJs.toRealPath().toString()),
                codexResolved.prefixArgs());
        assertEquals("auto", codexResolved.source());
    }

    @Test void rejectsArbitraryCmdAndPathTraversalShim() throws Exception {
        Path npmDir = tempDir.resolve("evil-npm");
        Files.createDirectories(npmDir.resolve("node_modules"));
        Path outside = tempDir.resolve("outside.exe");
        Files.write(outside, PE_HEADER);

        Path traversalCmd = npmDir.resolve("codex.cmd");
        Files.writeString(traversalCmd,
                "@ECHO off\r\n\"%dp0%\\node_modules\\..\\..\\outside.exe\" %*\r\n",
                StandardCharsets.UTF_8);

        Path arbitraryCmd = npmDir.resolve("claude.cmd");
        Files.writeString(arbitraryCmd, "@ECHO off\r\necho hacked\r\n", StandardCharsets.UTF_8);

        var resolver = new CliExecutableResolver(true, Map.of());
        assertEquals(CliException.Code.CLI_INVALID_COMMAND,
                assertThrows(CliException.class,
                        () -> resolver.resolve(CliBackend.CODEX, traversalCmd.toString())).code());
        assertEquals(CliException.Code.CLI_INVALID_COMMAND,
                assertThrows(CliException.class,
                        () -> resolver.resolve(CliBackend.CLAUDE, arbitraryCmd.toString())).code());
    }
}
