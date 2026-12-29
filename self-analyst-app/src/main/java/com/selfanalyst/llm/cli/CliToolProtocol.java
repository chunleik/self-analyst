package com.selfanalyst.llm.cli;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ToolChoice;
import io.agentscope.core.model.ToolSchema;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Renders SelfAnalyst conversation messages and optional local tool schemas into a single
 * UTF-8 stdin prompt, and parses streaming model output into visible text deltas plus
 * strictly validated {@link ToolUseBlock} calls using a per-call random nonce delimiter.
 */
public final class CliToolProtocol {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int MAX_TOOL_CALLS_PER_TURN = 16;

    public record RenderedPrompt(String promptText, String openTag, String closeTag, Set<String> allowedToolNames) {
        public boolean toolsEnabled() {
            return openTag != null && !allowedToolNames.isEmpty();
        }
    }

    public record FinishResult(String trailingText, List<ToolUseBlock> toolCalls) {}

    private CliToolProtocol() {}

    public static RenderedPrompt render(List<Msg> messages, List<ToolSchema> tools, ToolChoice choice) {
        return render(messages, tools, choice, randomNonce());
    }

    static RenderedPrompt render(List<Msg> messages, List<ToolSchema> tools, ToolChoice choice, String nonce) {
        List<ToolSchema> selected = selectTools(tools, choice);
        Set<String> allowed = new LinkedHashSet<>();
        for (ToolSchema tool : selected) {
            if (tool.getName() == null || tool.getName().isBlank() || !allowed.add(tool.getName())) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
        }
        if (selected.isEmpty()) {
            return new RenderedPrompt(renderPlain(messages), null, null, Set.of());
        }
        String openTag = "<sa_tool_call_" + nonce + ">";
        String closeTag = "</sa_tool_call_" + nonce + ">";
        StringBuilder sb = new StringBuilder(4096);
        sb.append("[Runtime Contract]\n")
                .append("You are acting strictly as the reasoning engine for SelfAnalyst.\n")
                .append("Do NOT invoke any CLI built-in shell, filesystem, editor, or web tools.\n")
                .append("To call a SelfAnalyst tool listed below, output one or more blocks using EXACT tags:\n")
                .append(openTag).append("{\"name\":\"<tool_name>\",\"arguments\":{...}}").append(closeTag).append("\n")
                .append("Rules:\n")
                .append("1. `name` MUST be one of the declared tool names below.\n")
                .append("2. `arguments` MUST be a valid JSON object matching the tool schema.\n")
                .append("3. When calling tools, do not fabricate tool results; stop after emitting the tool call block(s).\n")
                .append("4. When answering the user directly without calling a tool, write normal text and do NOT output ")
                .append(openTag).append(".\n");
        if (choice instanceof ToolChoice.Required || choice instanceof ToolChoice.Specific) {
            sb.append("5. You MUST invoke a declared tool in this turn.\n");
        }
        sb.append("\n[Declared SelfAnalyst Tools]\n");
        ArrayNode toolArray = JSON.createArrayNode();
        for (ToolSchema tool : selected) {
            ObjectNode node = toolArray.addObject();
            node.put("name", tool.getName());
            if (tool.getDescription() != null) node.put("description", tool.getDescription());
            if (tool.getParameters() != null) node.set("parameters", JSON.valueToTree(tool.getParameters()));
        }
        try {
            sb.append(JSON.writeValueAsString(toolArray)).append("\n\n");
        } catch (Exception e) {
            throw new CliException(CliException.Code.CLI_PROTOCOL);
        }
        appendMessages(sb, messages, true);
        return new RenderedPrompt(sb.toString(), openTag, closeTag, Set.copyOf(allowed));
    }

    private static String renderPlain(List<Msg> messages) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("[Runtime Contract]\n")
                .append("Act strictly as a text-only completion model. Do not run commands, read files, or use external tools.\n")
                .append("Follow the instructions below and output only the requested response.\n\n");
        appendMessages(sb, messages, false);
        return sb.toString();
    }

    private static void appendMessages(StringBuilder sb, List<Msg> messages, boolean includeToolHistory) {
        int imageCounter = 0;
        for (Msg msg : messages == null ? List.<Msg>of() : messages) {
            if (msg == null) continue;
            MsgRole role = msg.getRole();
            String header = switch (role) {
                case SYSTEM -> "[System]";
                case USER -> "[User]";
                case ASSISTANT -> "[Assistant]";
                case TOOL -> "[Tool Result]";
            };
            StringBuilder body = new StringBuilder();
            for (ContentBlock block : msg.getContent()) {
                if (block instanceof TextBlock text) {
                    if (text.getText() != null && !text.getText().isEmpty()) {
                        if (!body.isEmpty()) body.append('\n');
                        body.append(text.getText());
                    }
                } else if (block instanceof ImageBlock) {
                    imageCounter++;
                    if (!body.isEmpty()) body.append('\n');
                    body.append("[Attached image #").append(imageCounter).append("]");
                } else if (block instanceof ToolUseBlock use && includeToolHistory) {
                    if (!body.isEmpty()) body.append('\n');
                    body.append("[Called tool ").append(use.getName())
                            .append(" id=").append(use.getId())
                            .append(" arguments=").append(serializeInput(use)).append("]");
                } else if (block instanceof ToolResultBlock result && includeToolHistory) {
                    if (!body.isEmpty()) body.append('\n');
                    body.append("[Tool output for ").append(result.getName() == null ? "tool" : result.getName())
                            .append(" id=").append(result.getId()).append("]\n");
                    for (ContentBlock out : result.getOutput()) {
                        if (out instanceof TextBlock t && t.getText() != null) {
                            body.append(t.getText());
                        }
                    }
                } else if (!(block instanceof ThinkingBlock)) {
                    // Ignore unknown non-text blocks gracefully when plain.
                }
            }
            if (!body.isEmpty()) {
                sb.append(header).append('\n').append(body).append("\n\n");
            }
        }
    }

    private static String serializeInput(ToolUseBlock use) {
        if (use.getContent() != null && !use.getContent().isBlank()) return use.getContent();
        try {
            return JSON.writeValueAsString(use.getInput() == null ? Map.of() : use.getInput());
        } catch (Exception ignored) {
            return "{}";
        }
    }

    private static List<ToolSchema> selectTools(List<ToolSchema> tools, ToolChoice choice) {
        if (tools == null || tools.isEmpty() || choice instanceof ToolChoice.None) {
            return List.of();
        }
        if (choice instanceof ToolChoice.Specific specific) {
            List<ToolSchema> filtered = tools.stream()
                    .filter(t -> specific.toolName().equals(t.getName())).toList();
            if (filtered.size() != 1) throw new CliException(CliException.Code.CLI_PROTOCOL);
            return filtered;
        }
        return tools;
    }

    private static String randomNonce() {
        byte[] bytes = new byte[6];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * Incremental streaming parser: emits normal prose immediately while safely hiding and
     * extracting nonce-delimited tool-call JSON blocks.
     */
    public static final class StreamParser {
        private final String openTag;
        private final String closeTag;
        private final Set<String> allowedToolNames;
        private final StringBuilder buffer = new StringBuilder();
        private final List<String> rawToolPayloads = new ArrayList<>();
        private boolean inToolBlock;

        public StreamParser(RenderedPrompt rendered) {
            this.openTag = rendered.openTag();
            this.closeTag = rendered.closeTag();
            this.allowedToolNames = rendered.allowedToolNames();
        }

        public void feed(String chunk, Consumer<String> onVisibleText) {
            if (chunk == null || chunk.isEmpty()) return;
            if (openTag == null) {
                if (onVisibleText != null) onVisibleText.accept(chunk);
                return;
            }
            buffer.append(chunk);
            drain(onVisibleText);
        }

        private void drain(Consumer<String> onVisibleText) {
            while (true) {
                if (!inToolBlock) {
                    int openIdx = buffer.indexOf(openTag);
                    if (openIdx >= 0) {
                        if (openIdx > 0 && onVisibleText != null) {
                            onVisibleText.accept(buffer.substring(0, openIdx));
                        }
                        buffer.delete(0, openIdx + openTag.length());
                        inToolBlock = true;
                        continue;
                    }
                    int keep = longestPrefixSuffix(buffer, openTag);
                    int flushable = buffer.length() - keep;
                    if (flushable > 0) {
                        if (onVisibleText != null) {
                            onVisibleText.accept(buffer.substring(0, flushable));
                        }
                        buffer.delete(0, flushable);
                    }
                    return;
                } else {
                    int closeIdx = buffer.indexOf(closeTag);
                    if (closeIdx < 0) {
                        return;
                    }
                    if (rawToolPayloads.size() >= MAX_TOOL_CALLS_PER_TURN) {
                        throw new CliException(CliException.Code.CLI_PROTOCOL);
                    }
                    rawToolPayloads.add(buffer.substring(0, closeIdx));
                    buffer.delete(0, closeIdx + closeTag.length());
                    inToolBlock = false;
                }
            }
        }

        public FinishResult finish() {
            if (openTag == null) {
                return new FinishResult("", List.of());
            }
            if (inToolBlock) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
            String trailing = buffer.toString();
            buffer.setLength(0);

            List<ToolUseBlock> toolCalls = new ArrayList<>(rawToolPayloads.size());
            for (String rawJson : rawToolPayloads) {
                toolCalls.add(parseToolCall(rawJson, allowedToolNames));
            }
            return new FinishResult(trailing, List.copyOf(toolCalls));
        }

        private static int longestPrefixSuffix(StringBuilder text, String tag) {
            int max = Math.min(text.length(), tag.length() - 1);
            for (int len = max; len > 0; len--) {
                boolean match = true;
                int start = text.length() - len;
                for (int i = 0; i < len; i++) {
                    if (text.charAt(start + i) != tag.charAt(i)) {
                        match = false;
                        break;
                    }
                }
                if (match) return len;
            }
            return 0;
        }

        private static ToolUseBlock parseToolCall(String rawJson, Set<String> allowedToolNames) {
            if (rawJson == null || rawJson.isBlank()) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
            JsonNode root;
            try {
                root = JSON.readTree(rawJson.trim());
            } catch (Exception invalid) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
            if (root == null || !root.isObject()) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
            String name = root.path("name").asText("");
            if (name.isBlank() || !allowedToolNames.contains(name)) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
            JsonNode argsNode = root.has("arguments") ? root.get("arguments") : JSON.createObjectNode();
            if (argsNode == null || argsNode.isNull()) {
                argsNode = JSON.createObjectNode();
            }
            if (!argsNode.isObject()) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
            try {
                String canonicalArgs = JSON.writeValueAsString(argsNode);
                Map<String, Object> input = JSON.convertValue(argsNode, new TypeReference<>() {});
                String callId = "cli_call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                return ToolUseBlock.builder()
                        .id(callId)
                        .name(name)
                        .content(canonicalArgs)
                        .input(input)
                        .build();
            } catch (Exception invalid) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
        }
    }
}
