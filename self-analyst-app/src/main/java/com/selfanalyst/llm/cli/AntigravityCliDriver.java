package com.selfanalyst.llm.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.ChatUsage;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Driver for Google Antigravity CLI ({@code agy -p --output-format stream-json ...}).
 */
public final class AntigravityCliDriver implements CliDriver {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public CliBackend backend() {
        return CliBackend.ANTIGRAVITY;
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
        return true;
    }

    @Override
    public List<String> discoverModelsArgs() {
        return List.of("models");
    }

    @Override
    public List<String> parseDiscoveredModels(String stdout) {
        if (stdout == null || stdout.isBlank()) return List.of();
        LinkedHashSet<String> models = new LinkedHashSet<>();
        for (String line : stdout.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String candidate;
            int tab = trimmed.indexOf('\t');
            if (tab > 0) {
                candidate = trimmed.substring(0, tab).trim();
            } else if (!trimmed.contains(" ")) {
                candidate = trimmed;
            } else {
                continue;
            }
            try {
                String valid = CliBackend.normalizeModel(candidate);
                if (!valid.isEmpty()) models.add(valid);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return List.copyOf(models);
    }

    @Override
    public boolean supportsHeadlessImages() {
        return false;
    }

    @Override
    public List<String> buildInferenceArgs(String model, List<Path> imageFiles) {
        List<String> args = new ArrayList<>();
        args.add("--print");
        args.add("--input-format");
        args.add("text");
        args.add("--output-format");
        args.add("stream-json");
        args.add("--disable-slash-commands");
        args.add("--sandbox");
        args.add("--mode");
        args.add("plan");
        args.add("--no-server");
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
            case "stream_event" -> parseNestedDelta(event.path("event"));
            case "content_block_delta", "text_delta", "delta", "message_delta" -> parseNestedDelta(event);
            case "assistant", "message" -> {
                String text = extractContentText(event.path("message").isObject() ? event.path("message") : event);
                ChatUsage usage = CodexCliDriver.parseUsage(
                        event.path("usage").isObject() ? event.path("usage") : event.path("message").path("usage"));
                yield text.isEmpty() ? new ParsedEvent.Ignored() : new ParsedEvent.FinalText(text, usage, false);
            }
            case "result" -> {
                if (event.path("is_error").asBoolean(false)
                        || event.path("subtype").asText("").startsWith("error")) {
                    yield new ParsedEvent.ErrorEvent(CodexCliDriver.classifyMessage(
                            event.path("error").asText(event.path("result").asText(""))));
                }
                String text = event.path("result").isTextual() ? event.path("result").asText()
                        : event.path("text").asText("");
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

    private static ParsedEvent parseNestedDelta(JsonNode node) {
        if (node == null || !node.isObject()) return new ParsedEvent.Ignored();
        JsonNode delta = node.path("delta");
        if (delta.isTextual() && !delta.asText().isEmpty()) {
            return new ParsedEvent.TextDelta(delta.asText());
        }
        if (delta.isObject() && delta.path("text").isTextual() && !delta.path("text").asText().isEmpty()) {
            return new ParsedEvent.TextDelta(delta.path("text").asText());
        }
        if (node.path("text").isTextual() && !node.path("text").asText().isEmpty()) {
            return new ParsedEvent.TextDelta(node.path("text").asText());
        }
        return new ParsedEvent.Ignored();
    }

    private static String extractContentText(JsonNode container) {
        if (container.path("text").isTextual()) return container.path("text").asText();
        JsonNode content = container.path("content");
        if (content.isTextual()) return content.asText();
        if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : content) {
                String partType = part.path("type").asText("text");
                if (("text".equals(partType) || "output_text".equals(partType)) && part.path("text").isTextual()) {
                    sb.append(part.path("text").asText());
                }
            }
            return sb.toString();
        }
        return "";
    }
}
