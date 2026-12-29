package com.selfanalyst.llm.cli;

import io.agentscope.core.model.ChatUsage;

import java.nio.file.Path;
import java.util.List;

/**
 * SPI for strongly-typed local AI CLI backends. Implementations translate invocation flags,
 * parse NDJSON/JSONL streaming events, and classify bounded stderr failures without leaking raw output.
 *
 * <p>Reserved extension point: {@link #supportsPersistentSession()} allows future drivers to add
 * persistent bidirectional stream-json / app-server sessions without changing config or model contracts.
 */
public interface CliDriver {
    sealed interface ParsedEvent {
        record TextDelta(String text) implements ParsedEvent {}
        record FinalText(String text, ChatUsage usage, boolean completed) implements ParsedEvent {}
        record Completed(ChatUsage usage) implements ParsedEvent {}
        record ErrorEvent(CliException.Code code) implements ParsedEvent {}
        record Ignored() implements ParsedEvent {}
    }

    CliBackend backend();

    List<String> versionArgs();

    String parseVersion(String stdout, String stderr);

    boolean supportsModelDiscovery();

    default List<String> discoverModelsArgs() {
        return List.of();
    }

    default List<String> parseDiscoveredModels(String stdout) {
        return List.of();
    }

    boolean supportsHeadlessImages();

    List<String> buildInferenceArgs(String model, List<Path> imageFiles);

    ParsedEvent parseOutputLine(String line);

    CliException.Code classifyFailure(int exitCode, String boundedStderr);

    /** Reserved SPI hook for future persistent stream-json / app-server session reuse. */
    default boolean supportsPersistentSession() {
        return false;
    }
}
