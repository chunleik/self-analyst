package com.selfanalyst.llm.cli;

import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CliChatModelTest {
    @TempDir Path tempDir;

    private static Path createWindowsNpmFakeCli(Path root, String shimName, String jsBody) throws Exception {
        Path npmDir = root.resolve("npm-" + shimName);
        Path js = npmDir.resolve("node_modules/@fake/cli/bin/cli.js");
        Files.createDirectories(js.getParent());
        Files.writeString(js, jsBody, StandardCharsets.UTF_8);
        Path shim = npmDir.resolve(shimName + ".cmd");
        Files.writeString(shim,
                "@ECHO off\r\n\"%_prog%\" \"%dp0%\\node_modules\\@fake\\cli\\bin\\cli.js\" %*\r\n",
                StandardCharsets.UTF_8);
        return shim;
    }

    @Test void streamsCodexTextUsageAndStagesTemporaryImages() throws Exception {
        Path shim = createWindowsNpmFakeCli(tempDir, "codex", """
                const fs = require('fs');
                let prompt = '';
                process.stdin.setEncoding('utf8');
                process.stdin.on('data', d => prompt += d);
                process.stdin.on('end', () => {
                  const imgIdx = process.argv.indexOf('-i');
                  const imgExists = imgIdx > 0 && fs.existsSync(process.argv[imgIdx + 1]);
                  console.log(JSON.stringify({ type: 'item.delta', delta: 'Hel' }));
                  console.log(JSON.stringify({ type: 'item.delta', delta: 'lo img=' + imgExists }));
                  console.log(JSON.stringify({ type: 'item.completed', item: { type: 'agent_message', text: 'Hello img=' + imgExists } }));
                  console.log(JSON.stringify({ type: 'turn.completed', usage: { input_tokens: 42, output_tokens: 7 } }));
                });
                """);

        var resolver = new CliExecutableResolver(true, System.getenv());
        var runner = new CliProcessRunner(tempDir.resolve("sandbox"));
        try (var model = new CliChatModel(CliBackend.CODEX, shim.toString(), "gpt-5.4",
                "direct", Duration.ofSeconds(15), resolver, runner)) {
            Msg user = Msg.builder().role(MsgRole.USER).content(List.of(
                    TextBlock.builder().text("Describe image").build(),
                    new ImageBlock(new Base64Source("image/png", Base64.getEncoder().encodeToString(new byte[]{1, 2, 3})))
            )).build();
            List<ChatResponse> responses = model.stream(List.of(user), List.of(), null).collectList().block();
            assertNotNull(responses);
            String fullText = responses.stream()
                    .flatMap(r -> r.getContent().stream())
                    .filter(TextBlock.class::isInstance)
                    .map(b -> ((TextBlock) b).getText())
                    .reduce("", String::concat);
            assertEquals("Hello img=true", fullText);
            ChatResponse last = responses.getLast();
            assertNotNull(last.getUsage());
            assertEquals(42, last.getUsage().getInputTokens());
            assertEquals(7, last.getUsage().getOutputTokens());
        }
    }

    @Test void emitsToolUseBlockAndRejectsTruncatedStreamWithoutCompletion() throws Exception {
        Path toolShim = createWindowsNpmFakeCli(tempDir, "claude", """
                let prompt = '';
                process.stdin.setEncoding('utf8');
                process.stdin.on('data', d => prompt += d);
                process.stdin.on('end', () => {
                  const m = prompt.match(/<sa_tool_call_([0-9a-f]+)>/);
                  const nonce = m ? m[1] : 'missing';
                  const reply = '<sa_tool_call_' + nonce + '>{"name":"pingTool","arguments":{"x":1}}</sa_tool_call_' + nonce + '>';
                  console.log(JSON.stringify({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: reply } } }));
                  console.log(JSON.stringify({ type: 'result', result: reply, is_error: false, usage: { input_tokens: 10, output_tokens: 4 } }));
                });
                """);

        var resolver = new CliExecutableResolver(true, System.getenv());
        var runner = new CliProcessRunner(tempDir.resolve("sandbox-tools"));
        try (var model = new CliChatModel(CliBackend.CLAUDE, toolShim.toString(), "",
                "direct", Duration.ofSeconds(15), resolver, runner)) {
            var tool = ToolSchema.builder().name("pingTool").description("ping")
                    .parameters(Map.of("type", "object")).build();
            List<ChatResponse> responses = model.stream(
                    List.of(Msg.builder().role(MsgRole.USER).textContent("run ping").build()),
                    List.of(tool), null).collectList().block();
            assertNotNull(responses);
            ChatResponse terminal = responses.getLast();
            assertEquals("tool_calls", terminal.getFinishReason());
            List<ToolUseBlock> calls = terminal.getContent().stream()
                    .filter(ToolUseBlock.class::isInstance).map(ToolUseBlock.class::cast).toList();
            assertEquals(1, calls.size());
            assertEquals("pingTool", calls.getFirst().getName());
            assertEquals(1, calls.getFirst().getInput().get("x"));
        }

        // Unsupported image on Claude fails explicitly with IMAGE_UNSUPPORTED
        try (var model = new CliChatModel(CliBackend.CLAUDE, toolShim.toString(), "",
                "direct", Duration.ofSeconds(15), resolver, runner)) {
            Msg withImg = Msg.builder().role(MsgRole.USER).content(List.of(
                    new ImageBlock(new Base64Source("image/png", "AQID")))).build();
            CliException ex = assertThrows(CliException.class,
                    () -> model.stream(List.of(withImg), List.of(), null).collectList().block());
            assertEquals(CliException.Code.IMAGE_UNSUPPORTED, ex.code());
        }

        // Truncated stream (partial delta without turn.completed) must fail with CLI_PROTOCOL
        Path truncatedShim = createWindowsNpmFakeCli(tempDir, "codex-trunc", """
                process.stdin.resume();
                process.stdin.on('end', () => {
                  console.log(JSON.stringify({ type: 'item.delta', delta: 'partial...' }));
                });
                """);
        try (var model = new CliChatModel(CliBackend.CODEX, truncatedShim.toString(), "",
                "direct", Duration.ofSeconds(15), resolver, runner)) {
            CliException ex = assertThrows(CliException.class,
                    () -> model.stream(List.of(Msg.builder().role(MsgRole.USER).textContent("hi").build()),
                            List.of(), null).collectList().block());
            assertEquals(CliException.Code.CLI_PROTOCOL, ex.code());
        }
    }
}
