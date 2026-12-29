package com.selfanalyst.llm.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.ChatUsage;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Driver for OpenAI Codex CLI ({@code codex exec --ephemeral --json ...}).
 */
public final class CodexCliDriver implements CliDriver {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern VERSION = Pattern.compile("\\b(\\d+\\.\\d+\\.\\d+(?:[-+][A-Za-z0-9._-]+)?)\\b");

    @Override
    public CliBackend backend() {
        return CliBackend.CODEX;
    }

    @Override
    public List<String> versionArgs() {
        return List.of("--version");
    }

    @Override
    public String parseVersion(String stdout, String stderr) {
        return extractVersion(stdout, stderr);
    }

    @Override
    public boolean supportsModelDiscovery() {
        return false;
    }

    @Override
    public boolean supportsHeadlessImages() {
        return true;
    }

    @Override
    public List<String> buildInferenceArgs(String model, List<Path> imageFiles) {
        List<String> args = new ArrayList<>();
        args.add("exec");
        args.add("--ephemeral");
        args.add("--json");
        args.add("--skip-git-repo-check");
        args.add("--sandbox");
        args.add("read-only");
        args.add("--no-subagents");
        args.add("--ignore-rules");
        args.add("--color");
        args.add("never");
        if (model != null && !model.isBlank()) {
            args.add("-m");
            args.add(CliBackend.normalizeModel(model));
        }
        if (imageFiles != null) {
            for (Path image : imageFiles) {
                args.add("-i");
                args.add(image.toAbsolutePath().toString());
            }
        }
        args.add("-");
        return List.copyOf(args);
    }

    @Override
    public ParsedEvent parseOutputLine(String line) {
        if (line == null || line.isBlank()) return new ParsedEvent.Ignored();
        String trimmed = line.trim();
        if (!trimmed.startsWith("{")) {
            // Codex occasionally prints local startup WARNING lines before JSONL.
            if (trimmed.startsWith("WARNING:")) return new ParsedEvent.Ignored();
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
            case "item.delta", "agent_message_delta", "response.output_text.delta" -> {
                String delta = firstText(event, "delta", "text");
                if (delta.isEmpty()) delta = event.path("item").path("delta").asText("");
                yield delta.isEmpty() ? new ParsedEvent.Ignored() : new ParsedEvent.TextDelta(delta);
            }
            case "item.completed", "item.updated" -> {
                JsonNode item = event.path("item");
                String itemType = item.path("type").asText("");
                if ("agent_message".equals(itemType) || "message".equals(itemType)) {
                    String text = extractItemText(item);
                    if (!text.isEmpty() && "item.completed".equals(type)) {
                        yield new ParsedEvent.FinalText(text, parseUsage(event.path("usage")), false);
                    }
                }
                yield new ParsedEvent.Ignored();
            }
            case "turn.completed" -> new ParsedEvent.Completed(parseUsage(event.path("usage")));
            case "turn.failed", "error" -> {
                String raw = event.path("error").path("message").asText(event.path("message").asText(""));
                yield new ParsedEvent.ErrorEvent(classifyMessage(raw));
            }
            default -> new ParsedEvent.Ignored();
        };
    }

    @Override
    public CliException.Code classifyFailure(int exitCode, String boundedStderr) {
        return classifyMessage(boundedStderr);
    }

    static CliException.Code classifyMessage(String text) {
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (containsAny(lower, "not logged in", "login required", "please login", "codex login",
                "unauthorized", "authentication", "unauthenticated", "invalid api key", "token expired", "401")) {
            return CliException.Code.CLI_AUTH_REQUIRED;
        }
        if (containsAny(lower, "rate limit", "rate_limit", "too many requests", "usage limit",
                "quota", "429", "overloaded", "capacity")) {
            return CliException.Code.CLI_RATE_LIMIT;
        }
        if (containsAny(lower, "model not found", "model_not_found", "unknown model",
                "unsupported model", "invalid model", "does not exist", "404")) {
            return CliException.Code.CLI_MODEL_NOT_FOUND;
        }
        return CliException.Code.CLI_EXEC_FAILED;
    }

    static String extractVersion(String stdout, String stderr) {
        for (String source : new String[]{stdout, stderr}) {
            if (source == null || source.isBlank()) continue;
            for (String line : source.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("WARNING:")) continue;
                Matcher m = VERSION.matcher(trimmed);
                if (m.find()) return m.group(1);
            }
        }
        return "";
    }

    static ChatUsage parseUsage(JsonNode usageNode) {
        if (usageNode == null || !usageNode.isObject()) return null;
        int input = usageNode.path("input_tokens").asInt(-1);
        int output = usageNode.path("output_tokens").asInt(-1);
        if (input < 0 && output < 0) return null;
        int cached = usageNode.path("cached_input_tokens").asInt(
                usageNode.path("cache_read_input_tokens").asInt(0));
        return new ChatUsage(Math.max(0, input), Math.max(0, output), Math.max(0, cached), 0);
    }

    private static String extractItemText(JsonNode item) {
        if (item.path("text").isTextual()) return item.path("text").asText();
        JsonNode content = item.path("content");
        if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : content) {
                if (part.path("text").isTextual()) sb.append(part.path("text").asText());
            }
            return sb.toString();
        }
        return "";
    }

    private static String firstText(JsonNode node, String... keys) {
        for (String key : keys) {
            if (node.path(key).isTextual()) return node.path(key).asText();
        }
        return "";
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) return true;
        }
        return false;
    }
}
