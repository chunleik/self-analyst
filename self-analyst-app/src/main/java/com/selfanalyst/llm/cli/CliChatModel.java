package com.selfanalyst.llm.cli;

import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolChoice;
import io.agentscope.core.model.ToolSchema;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * AgentScope {@link Model} backed by a strongly-typed local AI CLI subprocess.
 * Serves both interactive ReAct chats (with structured tool calling) and plain/summary/compaction runs.
 */
public final class CliChatModel implements Model, AutoCloseable {
    public static final Duration CHAT_TIMEOUT = Duration.ofSeconds(120);
    public static final Duration PLAIN_TIMEOUT = Duration.ofMinutes(5);

    private final CliBackend backend;
    private final CliDriver driver;
    private final String commandOverride;
    private final String model;
    private final String proxySetting;
    private final Duration timeout;
    private final CliExecutableResolver resolver;
    private final CliProcessRunner runner;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<CliProcessRunner.ExecutionContext> active = ConcurrentHashMap.newKeySet();

    public CliChatModel(CliBackend backend,
                        String commandOverride,
                        String model,
                        String proxySetting,
                        Duration timeout,
                        Path sandboxRoot) {
        this(backend, commandOverride, model, proxySetting, timeout,
                new CliExecutableResolver(), new CliProcessRunner(sandboxRoot));
    }

    public CliChatModel(CliBackend backend,
                        String commandOverride,
                        String model,
                        String proxySetting,
                        Duration timeout,
                        CliExecutableResolver resolver,
                        CliProcessRunner runner) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.driver = CliDrivers.forBackend(backend);
        this.commandOverride = CliBackend.normalizeCommandOverride(commandOverride);
        this.model = CliBackend.normalizeModel(model);
        this.proxySetting = Objects.requireNonNull(proxySetting, "proxySetting");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("CLI timeout must be positive");
        }
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    @Override
    public String getModelName() {
        return model.isBlank() ? backend.id() : model;
    }

    public Duration timeout() {
        return timeout;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        return Flux.create(sink -> {
            AtomicBoolean disposed = new AtomicBoolean();
            AtomicReference<CliProcessRunner.ExecutionContext> ctxRef = new AtomicReference<>();
            String responseId = UUID.randomUUID().toString();

            Thread worker = Thread.ofVirtual().unstarted(() -> {
                CliProcessRunner.ExecutionContext execution = null;
                try {
                    if (sink.isCancelled() || closed.get()) return;
                    var resolved = resolver.resolve(backend, commandOverride);
                    List<ImageBlock> images = collectImages(messages);
                    if (!images.isEmpty() && !driver.supportsHeadlessImages()) {
                        throw new CliException(CliException.Code.IMAGE_UNSUPPORTED);
                    }
                    ToolChoice choice = options == null ? null : options.getToolChoice();
                    var rendered = CliToolProtocol.render(messages, tools, choice);
                    var parser = new CliToolProtocol.StreamParser(rendered);

                    execution = runner.createSandbox();
                    ctxRef.set(execution);
                    active.add(execution);
                    if (sink.isCancelled() || closed.get()) {
                        execution.cancel();
                        return;
                    }

                    List<Path> imageFiles = stageImages(images, execution.sandboxDir());
                    List<String> args = driver.buildInferenceArgs(model, imageFiles);

                    StringBuilder rawAccumulated = new StringBuilder();
                    AtomicReference<ChatUsage> usageRef = new AtomicReference<>();
                    AtomicBoolean sawCompletion = new AtomicBoolean();
                    AtomicBoolean sawFinalText = new AtomicBoolean();

                    var runResult = runner.run(resolved, args, rendered.promptText(),
                            proxySetting, timeout, execution, line -> {
                                if (sink.isCancelled() || closed.get()) return;
                                CliDriver.ParsedEvent event = driver.parseOutputLine(line);
                                switch (event) {
                                    case CliDriver.ParsedEvent.TextDelta delta -> {
                                        rawAccumulated.append(delta.text());
                                        parser.feed(delta.text(), visible -> emitDelta(sink, responseId, visible));
                                    }
                                    case CliDriver.ParsedEvent.FinalText finalText -> {
                                        sawFinalText.set(true);
                                        if (finalText.usage() != null) usageRef.set(finalText.usage());
                                        if (finalText.completed()) sawCompletion.set(true);
                                        String full = finalText.text();
                                        String prior = rawAccumulated.toString();
                                        if (!full.isEmpty()) {
                                            if (full.startsWith(prior)) {
                                                String suffix = full.substring(prior.length());
                                                if (!suffix.isEmpty()) {
                                                    rawAccumulated.append(suffix);
                                                    parser.feed(suffix, visible -> emitDelta(sink, responseId, visible));
                                                }
                                            } else if (prior.isEmpty()) {
                                                rawAccumulated.append(full);
                                                parser.feed(full, visible -> emitDelta(sink, responseId, visible));
                                            }
                                        }
                                    }
                                    case CliDriver.ParsedEvent.Completed completed -> {
                                        if (completed.usage() != null) usageRef.set(completed.usage());
                                        sawCompletion.set(true);
                                    }
                                    case CliDriver.ParsedEvent.ErrorEvent err -> throw new CliException(err.code());
                                    case CliDriver.ParsedEvent.Ignored ignored -> {}
                                }
                            });

                    if (sink.isCancelled() || closed.get()) return;
                    if (runResult.exitCode() != 0) {
                        throw new CliException(driver.classifyFailure(runResult.exitCode(), runResult.boundedStderr()));
                    }
                    if (!sawCompletion.get()) {
                        throw new CliException(CliException.Code.CLI_PROTOCOL);
                    }

                    CliToolProtocol.FinishResult finished = parser.finish();
                    List<ContentBlock> terminalContent = new ArrayList<>();
                    if (!finished.trailingText().isEmpty()) {
                        terminalContent.add(TextBlock.builder().text(finished.trailingText()).build());
                    }
                    terminalContent.addAll(finished.toolCalls());

                    if (rawAccumulated.isEmpty() && terminalContent.isEmpty()) {
                        throw new CliException(CliException.Code.CLI_PROTOCOL);
                    }
                    if (!sink.isCancelled() && !disposed.get()) {
                        sink.next(ChatResponse.builder()
                                .id(responseId)
                                .content(terminalContent)
                                .usage(usageRef.get())
                                .finishReason(finished.toolCalls().isEmpty() ? "stop" : "tool_calls")
                                .build());
                        sink.complete();
                    }
                } catch (RuntimeException error) {
                    if (!disposed.get()) {
                        sink.error(error instanceof CliException ? error
                                : new CliException(CliException.Code.CLI_EXEC_FAILED));
                    }
                } finally {
                    if (execution != null) {
                        active.remove(execution);
                        execution.close();
                    }
                }
            });

            sink.onDispose(() -> {
                disposed.set(true);
                CliProcessRunner.ExecutionContext execution = ctxRef.get();
                if (execution != null) execution.cancel();
                if (Thread.currentThread() != worker) worker.interrupt();
            });

            if (closed.get()) {
                sink.error(new CliException(CliException.Code.CLI_CANCELLED));
                return;
            }
            worker.start();
        });
    }

    private static void emitDelta(reactor.core.publisher.FluxSink<ChatResponse> sink, String id, String visible) {
        if (visible == null || visible.isEmpty() || sink.isCancelled()) return;
        sink.next(ChatResponse.builder()
                .id(id)
                .content(List.of(TextBlock.builder().text(visible).build()))
                .build());
    }

    private static List<ImageBlock> collectImages(List<Msg> messages) {
        List<ImageBlock> images = new ArrayList<>();
        if (messages == null) return images;
        for (Msg msg : messages) {
            if (msg == null) continue;
            for (ContentBlock block : msg.getContent()) {
                if (block instanceof ImageBlock img) {
                    images.add(img);
                }
            }
        }
        return images;
    }

    private static List<Path> stageImages(List<ImageBlock> images, Path sandboxDir) {
        if (images.isEmpty()) return List.of();
        List<Path> paths = new ArrayList<>(images.size());
        int idx = 0;
        for (ImageBlock img : images) {
            if (!(img.getSource() instanceof Base64Source base64)) {
                throw new CliException(CliException.Code.CLI_PROTOCOL);
            }
            String ext = extensionForMime(base64.getMediaType());
            Path file = sandboxDir.resolve("img-" + (++idx) + ext);
            try {
                byte[] decoded = Base64.getDecoder().decode(base64.getData());
                Files.write(file, decoded);
            } catch (IllegalArgumentException | IOException failure) {
                throw new CliException(CliException.Code.CLI_EXEC_FAILED);
            }
            paths.add(file);
        }
        return List.copyOf(paths);
    }

    private static String extensionForMime(String mime) {
        String lower = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if (lower.contains("jpeg") || lower.contains("jpg")) return ".jpg";
        if (lower.contains("webp")) return ".webp";
        return ".png";
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (CliProcessRunner.ExecutionContext ctx : List.copyOf(active)) {
            ctx.cancel();
        }
    }
}
