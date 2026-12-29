package com.selfanalyst.llm.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.ChatUsage;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Driver for Claude Code CLI ({@code claude -p --output-format stream-json --tools "" ...}).
 */
public final class ClaudeCliDriver implements CliDriver {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public CliBackend backend() {
        return CliBackend.CLAUDE;
    }

    @Override
    public List<String> versionArgs() {
        return List.of("--version");
    }

    @Override
    public String parseVersion(String stdout, String stderr) {
        return CodexCliDriver.extractVersion(stdout, stderr);
    }

    @Override
    public boolean supportsModelDiscovery() {
        return false;
    }

    @Override
    public boolean supportsHeadlessImages() {
        return false;
    }

    @Override
    public List<String> buildInferenceArgs(String model, List<Path> imageFiles) {
        List<String> args = new ArrayList<>();
        args.add("-p");
        args.add("--output-format");
        args.add("stream-json");
        args.add("--include-partial-messages");
        args.add("--verbose");
        args.add("--no-session-persistence");
        args.add("--tools");
        args.add("");
        args.add("--strict-mcp-config");
        args.add("--disable-slash-commands");
        args.add("--permission-mode");
        args.add("dontAsk");
        args.add("--permission-prompts");
        args.add("none");
        if (model != null && !model.isBlank()) {
            args.add("--model");
            args.add(CliBackend.normalizeModel(model));
        }
        return List.copyOf(args);
    }

    @Override
    public ParsedEvent parseOutputLine(String line) {
        if (line == null || line.isBlank()) return new ParsedEvent.Ignored();
        String trimmed = line.trim();
        if (!trimmed.startsWith("{")) {
            throw new CliException(CliException.Code.CLI_PROTOCOL);
        }
        JsonNode event;
        try {
            event = JSON.readTree(trimmed);
        } catch (Exception invalid) {
            throw new CliException(CliException.Code.CLI_PROTOCOL);
        }
        String type = event.path("type").asText("");
        return switch (type) {
            case "stream_event" -> {
                JsonNode inner = event.path("event");
                String innerType = inner.path("type").asText("");
                if ("content_block_delta".equals(innerType)) {
                    JsonNode delta = inner.path("delta");
                    if ("text_delta".equals(delta.path("type").asText("")) && delta.path("text").isTextual()) {
                        String text = delta.path("text").asText();
                        yield text.isEmpty() ? new ParsedEvent.Ignored() : new ParsedEvent.TextDelta(text);
                    }
                }
                yield new ParsedEvent.Ignored();
            }
            case "assistant" -> {
                JsonNode message = event.path("message");
                StringBuilder sb = new StringBuilder();
                if (message.path("content").isArray()) {
                    for (JsonNode part : message.path("content")) {
                        if ("text".equals(part.path("type").asText("")) && part.path("text").isTextual()) {
                            sb.append(part.path("text").asText());
                        }
                    }
                }
                ChatUsage usage = CodexCliDriver.parseUsage(message.path("usage"));
                yield sb.isEmpty() ? new ParsedEvent.Ignored() : new ParsedEvent.FinalText(sb.toString(), usage, false);
            }
            case "result" -> {
                boolean isError = event.path("is_error").asBoolean(false)
                        || event.path("subtype").asText("").startsWith("error");
                if (isError) {
                    String err = event.path("result").asText(event.path("error").asText(""));
                    yield new ParsedEvent.ErrorEvent(CodexCliDriver.classifyMessage(err));
                }
                String text = event.path("result").isTextual() ? event.path("result").asText() : "";
                ChatUsage usage = CodexCliDriver.parseUsage(event.path("usage"));
                yield text.isEmpty()
                        ? new ParsedEvent.Completed(usage)
                        : new ParsedEvent.FinalText(text, usage, true);
            }
            case "error" -> new ParsedEvent.ErrorEvent(CodexCliDriver.classifyMessage(
                    event.path("error").path("message").asText(event.path("message").asText(""))));
            default -> new ParsedEvent.Ignored();
        };
    }

    @Override
    public CliException.Code classifyFailure(int exitCode, String boundedStderr) {
        return CodexCliDriver.classifyMessage(boundedStderr);
    }
}
