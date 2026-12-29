package com.selfanalyst.llm.cli;

import com.selfanalyst.config.ModelProxy;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Bounded diagnostic probe service for local AI CLIs:
 * installation status check (local only, never calls models), explicit model discovery,
 * and minimal fixed-prompt generation test.
 */
public final class CliProbeService {
    private static final Duration VERSION_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration DISCOVER_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(60);
    private static final int MAX_DISCOVERED_MODELS = 200;

    private final CliExecutableResolver resolver;
    private final CliProcessRunner runner;

    public CliProbeService(Path sandboxRoot) {
        this(new CliExecutableResolver(), new CliProcessRunner(sandboxRoot));
    }

    public CliProbeService(CliExecutableResolver resolver, CliProcessRunner runner) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    /** Local-only installation and version check for all built-in CLI backends. Never runs inference. */
    public Map<String, Object> status(CliBackend selectedBackend, String commandOverride) {
        CliBackend active = selectedBackend == null ? CliBackend.CODEX : selectedBackend;
        String override = CliBackend.normalizeCommandOverride(commandOverride);
        List<Map<String, Object>> backends = new ArrayList<>();
        Map<String, Object> activeEntry = null;
        for (CliBackend backend : CliBackend.values()) {
            String cmd = backend == active ? override : "";
            Map<String, Object> entry = inspectOne(backend, cmd);
            backends.add(entry);
            if (backend == active) activeEntry = entry;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("backends", backends);
        result.put("active", activeEntry);
        return result;
    }

    private Map<String, Object> inspectOne(CliBackend backend, String commandOverride) {
        CliDriver driver = CliDrivers.forBackend(backend);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", backend.id());
        entry.put("displayName", backend.displayName());
        entry.put("supportsDiscovery", driver.supportsModelDiscovery());
        entry.put("supportsImages", driver.supportsHeadlessImages());
        try {
            var resolved = resolver.resolve(backend, commandOverride);
            entry.put("installed", true);
            entry.put("source", resolved.source());
            entry.put("detectedPath", resolved.displayPath().toString());
            entry.put("version", readVersion(driver, resolved));
            entry.put("code", "installed");
        } catch (CliException missing) {
            entry.put("installed", false);
            entry.put("source", commandOverride.isEmpty() ? "auto" : "override");
            entry.put("detectedPath", "");
            entry.put("version", "");
            entry.put("code", missing.wireCode());
        }
        return entry;
    }

    private String readVersion(CliDriver driver, CliExecutableResolver.ResolvedCommand resolved) {
        StringBuilder stdout = new StringBuilder();
        try (var ctx = runner.createSandbox()) {
            var result = runner.run(resolved, driver.versionArgs(), "", ModelProxy.DIRECT,
                    VERSION_TIMEOUT, ctx, line -> {
                        if (stdout.length() < 4096) {
                            if (!stdout.isEmpty()) stdout.append('\n');
                            stdout.append(line);
                        }
                    });
            return driver.parseVersion(stdout.toString(), result.boundedStderr());
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    public Map<String, Object> discoverModels(CliBackend backend, String commandOverride, String proxySetting) {
        long start = System.nanoTime();
        CliDriver driver = CliDrivers.forBackend(backend);
        if (!driver.supportsModelDiscovery()) {
            return Map.of("ok", false, "code", CliException.Code.UNSUPPORTED_DISCOVERY.wireCode(),
                    "models", List.of(), "truncated", false,
                    "latencyMs", elapsedMs(start));
        }
        try {
            var resolved = resolver.resolve(backend, commandOverride);
            StringBuilder stdout = new StringBuilder();
            try (var ctx = runner.createSandbox()) {
                var run = runner.run(resolved, driver.discoverModelsArgs(), "", proxySetting,
                        DISCOVER_TIMEOUT, ctx, line -> {
                            if (!stdout.isEmpty()) stdout.append('\n');
                            stdout.append(line);
                        });
                if (run.exitCode() != 0) {
                    var code = driver.classifyFailure(run.exitCode(), run.boundedStderr());
                    return Map.of("ok", false, "code", code.wireCode(),
                            "models", List.of(), "truncated", false,
                            "latencyMs", elapsedMs(start));
                }
            }
            List<String> discovered = driver.parseDiscoveredModels(stdout.toString());
            boolean truncated = discovered.size() > MAX_DISCOVERED_MODELS;
            List<String> bounded = truncated ? discovered.subList(0, MAX_DISCOVERED_MODELS) : discovered;
            return Map.of("ok", true, "code", "success",
                    "models", bounded, "truncated", truncated,
                    "latencyMs", elapsedMs(start));
        } catch (CliException failure) {
            return Map.of("ok", false, "code", failure.wireCode(),
                    "models", List.of(), "truncated", false,
                    "latencyMs", elapsedMs(start));
        } catch (RuntimeException failure) {
            return Map.of("ok", false, "code", CliException.Code.CLI_EXEC_FAILED.wireCode(),
                    "models", List.of(), "truncated", false,
                    "latencyMs", elapsedMs(start));
        }
    }

    public Map<String, Object> test(CliBackend backend, String commandOverride, String model, String proxySetting) {
        long start = System.nanoTime();
        try (var adapter = new CliChatModel(backend, commandOverride, model, proxySetting,
                TEST_TIMEOUT, resolver, runner)) {
            var future = adapter.stream(
                    List.of(Msg.builder().role(MsgRole.USER).textContent("Reply with OK only.").build()),
                    List.of(), null).collectList().toFuture();
            try {
                var responses = future.get(TEST_TIMEOUT.toMillis() + 1000L, TimeUnit.MILLISECONDS);
                boolean generated = responses != null && responses.stream()
                        .filter(Objects::nonNull)
                        .filter(r -> r.getContent() != null)
                        .flatMap(r -> r.getContent().stream())
                        .anyMatch(b -> b instanceof TextBlock t && t.getText() != null && !t.getText().isBlank());
                String code = generated ? "success" : CliException.Code.CLI_PROTOCOL.wireCode();
                return Map.of("ok", generated, "code", code, "latencyMs", elapsedMs(start));
            } catch (TimeoutException e) {
                future.cancel(true);
                return Map.of("ok", false, "code", CliException.Code.CLI_TIMEOUT.wireCode(), "latencyMs", elapsedMs(start));
            } catch (InterruptedException e) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                return Map.of("ok", false, "code", CliException.Code.CLI_CANCELLED.wireCode(), "latencyMs", elapsedMs(start));
            } catch (ExecutionException e) {
                return Map.of("ok", false, "code", classify(e.getCause()), "latencyMs", elapsedMs(start));
            }
        } catch (RuntimeException failure) {
            return Map.of("ok", false, "code", classify(failure), "latencyMs", elapsedMs(start));
        }
    }

    private static String classify(Throwable failure) {
        for (int i = 0; failure != null && i < 12; i++, failure = failure.getCause()) {
            if (failure instanceof CliException cli) return cli.wireCode();
        }
        return CliException.Code.CLI_EXEC_FAILED.wireCode();
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }
}
