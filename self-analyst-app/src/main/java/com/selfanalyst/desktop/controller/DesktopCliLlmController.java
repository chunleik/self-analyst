package com.selfanalyst.desktop.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.config.ConfigApplicationService;
import com.selfanalyst.config.LlmSettings;
import com.selfanalyst.config.ModelProxy;
import com.selfanalyst.llm.cli.CliBackend;
import com.selfanalyst.llm.cli.CliProbeService;
import com.selfanalyst.llm.settings.LlmSettingsService;
import io.javalin.http.Context;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Protected desktop diagnostic routes for CLI LLM mode:
 * {@code /desktop/llm-settings/cli/{status,models,test}}.
 */
public final class DesktopCliLlmController {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> VALIDATION_CODES = Set.of(
            "cliBackend", "cliCommand", "cliModel", "proxy", "invalid_request");

    private final ConfigApplicationService configuration;
    private final CliProbeService probe;

    public DesktopCliLlmController(ConfigApplicationService configuration, Path memoryDir) {
        this(configuration, new CliProbeService(memoryDir.resolve("cli-sandbox")));
    }

    public DesktopCliLlmController(ConfigApplicationService configuration, CliProbeService probe) {
        this.configuration = Objects.requireNonNull(configuration, "configuration");
        this.probe = Objects.requireNonNull(probe, "probe");
    }

    public void status(Context ctx) {
        respond(ctx, () -> {
            var request = body(ctx, Set.of("cliBackend", "cliCommand"));
            LlmSettings saved = LlmSettings.from(configuration.saved().config());
            CliBackend backend = resolveBackend(request, saved);
            String command = resolveCommand(request, saved);
            return probe.status(backend, command);
        });
    }

    public void models(Context ctx) {
        respond(ctx, () -> {
            var request = body(ctx, Set.of("cliBackend", "cliCommand", "proxy"));
            LlmSettings saved = LlmSettings.from(configuration.saved().config());
            CliBackend backend = resolveBackend(request, saved);
            String command = resolveCommand(request, saved);
            String proxy = resolveProxy(request, saved);
            return probe.discoverModels(backend, command, proxy);
        });
    }

    public void test(Context ctx) {
        respond(ctx, () -> {
            var request = body(ctx, Set.of("cliBackend", "cliCommand", "cliModel", "proxy"));
            LlmSettings saved = LlmSettings.from(configuration.saved().config());
            CliBackend backend = resolveBackend(request, saved);
            String command = resolveCommand(request, saved);
            String model = resolveModel(request, saved);
            String proxy = resolveProxy(request, saved);
            return probe.test(backend, command, model, proxy);
        });
    }

    private static CliBackend resolveBackend(Map<String, Object> request, LlmSettings saved) {
        if (!request.containsKey("cliBackend") || request.get("cliBackend") == null) {
            return CliBackend.parse(saved.cliBackend());
        }
        if (!(request.get("cliBackend") instanceof String s)) throw new IllegalArgumentException("cliBackend");
        try {
            return CliBackend.parse(s);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("cliBackend");
        }
    }

    private static String resolveCommand(Map<String, Object> request, LlmSettings saved) {
        if (!request.containsKey("cliCommand")) return saved.cliCommand();
        Object raw = request.get("cliCommand");
        if (raw == null) return "";
        if (!(raw instanceof String s)) throw new IllegalArgumentException("cliCommand");
        try {
            return CliBackend.normalizeCommandOverride(s);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("cliCommand");
        }
    }

    private static String resolveModel(Map<String, Object> request, LlmSettings saved) {
        if (!request.containsKey("cliModel")) return saved.cliModel();
        Object raw = request.get("cliModel");
        if (raw == null) return "";
        if (!(raw instanceof String s)) throw new IllegalArgumentException("cliModel");
        try {
            return CliBackend.normalizeModel(s);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("cliModel");
        }
    }

    private static String resolveProxy(Map<String, Object> request, LlmSettings saved) {
        if (!request.containsKey("proxy") || request.get("proxy") == null) {
            return ModelProxy.normalize(saved.proxy());
        }
        return LlmSettingsService.proxy(request.get("proxy"));
    }

    private static Map<String, Object> body(Context ctx, Set<String> allowed) {
        String raw = ctx.body();
        if (raw == null || raw.isBlank()) return Map.of();
        try {
            var value = LlmSettingsService.object(JSON.readValue(raw, Object.class));
            if (!allowed.containsAll(value.keySet())) throw new IllegalArgumentException("invalid_request");
            return value;
        } catch (Exception invalid) {
            throw new IllegalArgumentException("invalid_request");
        }
    }

    @FunctionalInterface
    private interface Action {
        Object run() throws Exception;
    }

    private static void respond(Context ctx, Action action) {
        ctx.header("Cache-Control", "no-store");
        try {
            ctx.json(action.run());
        } catch (IllegalArgumentException invalid) {
            String code = invalid.getMessage() != null && VALIDATION_CODES.contains(invalid.getMessage())
                    ? invalid.getMessage() : "invalid_request";
            ctx.status(400).json(Map.of("ok", false, "code", code));
        } catch (Exception unavailable) {
            ctx.status(500).json(Map.of("ok", false, "code", "cli_exec_failed"));
        }
    }
}
