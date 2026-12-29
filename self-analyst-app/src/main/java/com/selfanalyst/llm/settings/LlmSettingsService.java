package com.selfanalyst.llm.settings;

import com.selfanalyst.config.LlmSettings;
import com.selfanalyst.config.ModelProxy;
import com.selfanalyst.llm.cli.CliBackend;
import java.io.IOException;
import java.net.URI;
import java.util.*;

public final class LlmSettingsService {
    private static final Map<String, String> FIELDS = Map.ofEntries(
            Map.entry("baseUrl", "llm.base-url"),
            Map.entry("model", "llm.model"),
            Map.entry("temperature", "llm.temperature"),
            Map.entry("provider", "llm.provider"),
            Map.entry("chatgptAccount", "llm.chatgpt-account"),
            Map.entry("chatgptModel", "llm.chatgpt-model"),
            Map.entry("cliBackend", "llm.cli-backend"),
            Map.entry("cliCommand", "llm.cli-command"),
            Map.entry("cliModel", "llm.cli-model"),
            Map.entry("proxy", "llm.proxy"));
    private final LlmSettingsRepository repository;
    public LlmSettingsService(LlmSettingsRepository repository) { this.repository = repository; }

    public record FieldState(Object effectiveValue, String savedValue, String source) {}
    public record CredentialState(boolean configured, String source, boolean hasUserOverride) {}
    public record Snapshot(String protocol, Map<String, FieldState> fields,
                           CredentialState credential, Map<String, Object> runtime) {}
    public record Credential(String action, String value) {
        @Override public String toString() { return "Credential[redacted]"; }
        void apply(Properties user) {
            switch (action) {
                case "replace" -> user.setProperty("llm.api-key", value);
                case "clear" -> user.setProperty("llm.api-key", "");
                case "reset" -> user.remove("llm.api-key");
                default -> { }
            }
        }
    }

    public Snapshot read() throws IOException {
        synchronized (repository.commitLock()) {
            Properties user = repository.read();
            var resolved = repository.resolve(user);
            var settings = LlmSettings.from(resolved.config());
            var fields = new LinkedHashMap<String, FieldState>();
            FIELDS.forEach((name, key) -> {
                Object value = switch (name) {
                    case "temperature" -> settings.temperature();
                    default -> resolved.values().get(key).value();
                };
                fields.put(name, new FieldState(value, user.getProperty(key), resolved.values().get(key).source()));
            });
            String protocol = settings.usesChatGpt() ? "openai-responses"
                    : settings.usesCli() ? "cli" : "openai-completions";
            return new Snapshot(protocol, fields,
                    new CredentialState(settings.apiKeyConfigured(), resolved.values().get("llm.api-key").source(),
                            user.containsKey("llm.api-key")), repository.runtime());
        }
    }

    public Map<String, Object> save(Map<String, Object> request) throws IOException {
        only(request, Set.of("updates", "reset", "credential"));
        Map<String, Object> updates = request.containsKey("updates") ? object(request.get("updates")) : Map.of();
        only(updates, FIELDS.keySet());
        var changes = new LinkedHashMap<String, String>();
        updates.forEach((name, value) -> changes.put(FIELDS.get(name), normalize(name, value)));
        if (request.containsKey("reset")) {
            if (!(request.get("reset") instanceof List<?> reset)) throw invalid("invalid_request");
            for (Object name : reset) {
                if (!(name instanceof String field) || !FIELDS.containsKey(field)
                        || changes.containsKey(FIELDS.get(field))) throw invalid("invalid_request");
                changes.put(FIELDS.get(field), null);
            }
        }
        Credential credential = credential(request);
        if (!credential.action().equals("keep")) changes.put("llm.api-key", switch (credential.action()) {
            case "replace" -> credential.value(); case "clear" -> ""; default -> null;
        });
        synchronized (repository.commitLock()) {
            Properties proposed = repository.read();
            changes.forEach((key, value) -> { if (value == null) proposed.remove(key); else proposed.setProperty(key, value); });
            validate(LlmSettings.from(repository.resolve(proposed).config()));
            var result = new LinkedHashMap<String, Object>(repository.save(changes).payload());
            result.put("settings", read());
            return result;
        }
    }

    public LlmSettings connection(Map<String, Object> request, boolean discovery) throws IOException {
        only(request, discovery ? Set.of("baseUrl", "proxy", "credential", "reset")
                : Set.of("baseUrl", "model", "proxy", "credential", "reset"));
        synchronized (repository.commitLock()) {
            Properties user = repository.read();
            var saved = LlmSettings.from(repository.resolve(user).config());
            if (request.containsKey("reset")) {
                if (!(request.get("reset") instanceof List<?> reset)) throw invalid("invalid_request");
                for (var field : reset) {
                    if (!(field instanceof String name) || !FIELDS.containsKey(name) || request.containsKey(name))
                        throw invalid("invalid_request");
                    user.remove(FIELDS.get(name));
                }
            }
            var draft = LlmSettings.from(repository.resolve(user).config());
            String base = request.containsKey("baseUrl") ? baseUrl(request.get("baseUrl")) : baseUrl(draft.baseUrl());
            String model = discovery ? draft.model() : request.containsKey("model")
                    ? string(request.get("model"), "model") : draft.model();
            String proxy = request.containsKey("proxy") ? proxy(request.get("proxy")) : ModelProxy.normalize(draft.proxy());
            Credential credential = credential(request);
            boolean baseChanged = !base.equals(baseUrl(saved.baseUrl()));
            boolean plaintextProxyChanged = "http".equalsIgnoreCase(URI.create(base).getScheme())
                    && !proxy.equals(ModelProxy.normalize(saved.proxy()));
            if (!credential.action().equals("replace") && (baseChanged || plaintextProxyChanged))
                throw invalid("credential_required");
            credential.apply(user);
            return new LlmSettings(repository.resolve(user).config().llmApiKey(), base, model, 0,
                    "api-key", "", "", proxy);
        }
    }

    public static List<Map<String, String>> presets() {
        return List.of(Map.of("id", "openai", "name", "OpenAI", "baseUrl", "https://api.openai.com/v1"),
                Map.of("id", "deepseek", "name", "DeepSeek", "baseUrl", "https://api.deepseek.com/v1"),
                Map.of("id", "openrouter", "name", "OpenRouter", "baseUrl", "https://openrouter.ai/api/v1"),
                Map.of("id", "google-ai-studio", "name", "Google AI Studio", "baseUrl", "https://generativelanguage.googleapis.com/v1beta/openai"),
                Map.of("id", "custom", "name", "custom", "baseUrl", ""));
    }

    public static List<Map<String, String>> cliBackends() {
        return Arrays.stream(CliBackend.values())
                .map(b -> Map.of("id", b.id(), "name", b.displayName(), "binary", b.defaultBinary()))
                .toList();
    }

    private static String normalize(String name, Object value) {
        if (name.equals("provider")) {
            if (!(value instanceof String provider) || !Set.of("api-key", "chatgpt", "cli").contains(provider)) throw invalid("provider");
            return provider;
        }
        if (name.equals("chatgptAccount") || name.equals("chatgptModel")) {
            if (!(value instanceof String s) || s.length() > 256 || s.chars().anyMatch(Character::isISOControl)) throw invalid(name);
            return s.trim();
        }
        if (name.equals("cliBackend")) {
            if (!(value instanceof String s)) throw invalid("cliBackend");
            try { return CliBackend.normalizeId(s); }
            catch (IllegalArgumentException ignored) { throw invalid("cliBackend"); }
        }
        if (name.equals("cliCommand")) {
            if (value == null) return "";
            if (!(value instanceof String s)) throw invalid("cliCommand");
            try { return CliBackend.normalizeCommandOverride(s); }
            catch (IllegalArgumentException ignored) { throw invalid("cliCommand"); }
        }
        if (name.equals("cliModel")) {
            if (value == null) return "";
            if (!(value instanceof String s)) throw invalid("cliModel");
            try { return CliBackend.normalizeModel(s); }
            catch (IllegalArgumentException ignored) { throw invalid("cliModel"); }
        }
        if (name.equals("proxy")) return proxy(value);
        if (name.equals("baseUrl")) return baseUrl(value);
        if (name.equals("model")) return string(value, name);
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue())) throw invalid(name);
        double number = n.doubleValue();
        if (name.equals("temperature")) {
            if (number < 0 || number > 2) throw invalid(name);
            return Double.toString(number);
        }
        throw invalid("unsupported_field");
    }
    private static void validate(LlmSettings settings) {
        baseUrl(settings.baseUrl());
        string(settings.model(), "model");
        proxy(settings.proxy());
        try { CliBackend.normalizeId(settings.cliBackend()); }
        catch (IllegalArgumentException ignored) { throw invalid("cliBackend"); }
        try { CliBackend.normalizeCommandOverride(settings.cliCommand()); }
        catch (IllegalArgumentException ignored) { throw invalid("cliCommand"); }
        try { CliBackend.normalizeModel(settings.cliModel()); }
        catch (IllegalArgumentException ignored) { throw invalid("cliModel"); }
        if (settings.usesChatGpt()) {
            string(settings.chatgptAccount(), "chatgptAccount");
            string(settings.chatgptModel(), "chatgptModel");
        }
        Properties properties = new Properties(); properties.putAll(settings.properties());
        try { LlmSettings.validate(properties); } catch (IllegalArgumentException ignored) { throw invalid("invalid_request"); }
    }
    public static String proxy(Object value) {
        String input = string(value, "proxy");
        try { return ModelProxy.normalize(input); }
        catch (IllegalArgumentException ignored) { throw invalid("proxy"); }
    }
    public static String baseUrl(Object value) {
        String input = string(value, "baseUrl");
        try {
            URI uri = URI.create(input);
            if (uri.getHost() == null || !Set.of("http", "https").contains(uri.getScheme())
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
                throw invalid("baseUrl");
            return input.replaceAll("/+$", "");
        } catch (IllegalArgumentException ignored) { throw invalid("baseUrl"); }
    }
    private static String string(Object value, String field) {
        if (!(value instanceof String s) || s.isBlank() || s.length() > 2048) throw invalid(field);
        return s.trim();
    }
    static Credential credential(Map<String, Object> request) {
        if (!request.containsKey("credential")) return new Credential("keep", null);
        var input = object(request.get("credential"));
        only(input, Set.of("action", "value"));
        Object action = input.getOrDefault("action", "keep");
        if (!(action instanceof String a) || !Set.of("keep", "replace", "clear", "reset").contains(a))
            throw invalid("invalid_request");
        if (!a.equals("replace")) {
            if (input.containsKey("value")) throw invalid("invalid_request");
            return new Credential(a, null);
        }
        String value = string(input.get("value"), "credential");
        if (!value.chars().allMatch(c -> c >= 33 && c <= 126)) throw invalid("credential");
        return new Credential(a, value);
    }
    public static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> m) || m.keySet().stream().anyMatch(k -> !(k instanceof String)))
            throw invalid("invalid_request");
        var result = new LinkedHashMap<String, Object>(); m.forEach((k, v) -> result.put((String) k, v)); return result;
    }
    private static void only(Map<String, ?> input, Set<String> allowed) {
        if (!allowed.containsAll(input.keySet())) throw invalid("unsupported_field");
    }
    static IllegalArgumentException invalid(String code) { return new IllegalArgumentException(code); }
}
