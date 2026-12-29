package com.selfanalyst.config;

import com.selfanalyst.llm.cli.CliBackend;
import java.net.URI;
import java.util.*;

/** 一次模型版本的全部可热更新参数；toString 永不包含凭证。 */
public record LlmSettings(String apiKey, String baseUrl, String model, double temperature,
                          String provider, String chatgptAccount, String chatgptModel, String proxy,
                          String cliBackend, String cliCommand, String cliModel) {
    public LlmSettings(String apiKey, String baseUrl, String model, double temperature) {
        this(apiKey, baseUrl, model, temperature, "api-key", "", "", ModelProxy.DEFAULT,
                CliBackend.DEFAULT_ID, "", "");
    }
    public LlmSettings(String apiKey, String baseUrl, String model, double temperature,
                       String provider, String chatgptAccount, String chatgptModel) {
        this(apiKey, baseUrl, model, temperature, provider, chatgptAccount, chatgptModel, ModelProxy.DEFAULT,
                CliBackend.DEFAULT_ID, "", "");
    }
    public LlmSettings(String apiKey, String baseUrl, String model, double temperature,
                       String provider, String chatgptAccount, String chatgptModel, String proxy) {
        this(apiKey, baseUrl, model, temperature, provider, chatgptAccount, chatgptModel, proxy,
                CliBackend.DEFAULT_ID, "", "");
    }
    public LlmSettings {
        provider = provider == null || provider.isBlank() ? "api-key" : provider.trim().toLowerCase(Locale.ROOT);
        proxy = proxy == null ? ModelProxy.DEFAULT : ModelProxy.normalize(proxy);
        cliBackend = cliBackend == null || cliBackend.isBlank()
                ? CliBackend.DEFAULT_ID : CliBackend.normalizeId(cliBackend);
        cliCommand = CliBackend.normalizeCommandOverride(cliCommand);
        cliModel = CliBackend.normalizeModel(cliModel);
    }
    public boolean usesChatGpt() { return "chatgpt".equals(provider); }
    public boolean usesCli() { return "cli".equals(provider); }
    public String requestModel() {
        if (usesChatGpt()) return chatgptModel;
        if (usesCli()) return cliModel;
        return model;
    }
    public String requestBaseUrl() {
        if (usesChatGpt()) return "https://api.openai.com/v1";
        if (usesCli()) return "cli://" + cliBackend;
        return baseUrl;
    }
    public boolean apiKeyConfigured() { return apiKey != null && !apiKey.isBlank() && !apiKey.contains("CHANGE_ME"); }
    public static LlmSettings from(Config config) {
        return new LlmSettings(config.llmApiKey(), config.llmBaseUrl(), config.llmModel(),
                config.llmTemperature(), config.llmProvider(), config.llmChatgptAccount(),
                config.llmChatgptModel(), config.llmProxy(),
                config.llmCliBackend(), config.llmCliCommand(), config.llmCliModel());
    }
    /** Configuration readiness only; runtime also checks the selected account session or CLI binary. */
    public boolean available() {
        if (usesChatGpt()) return !chatgptAccount.isBlank() && !chatgptModel.isBlank();
        if (usesCli()) return CliBackend.isSupported(cliBackend);
        return apiKeyConfigured();
    }
    public static void validate(Properties values) {
        try {
            String provider = values.getProperty("llm.provider", "api-key").trim().toLowerCase(Locale.ROOT);
            if (!Set.of("api-key", "chatgpt", "cli").contains(provider))
                throw new IllegalArgumentException("Unsupported LLM provider");
            for (String key : List.of("llm.chatgpt-account", "llm.chatgpt-model")) {
                String value = values.getProperty(key, "");
                if (value.length() > 256 || value.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("Invalid ChatGPT selection");
            }
            CliBackend.normalizeId(values.getProperty("llm.cli-backend", CliBackend.DEFAULT_ID));
            CliBackend.normalizeCommandOverride(values.getProperty("llm.cli-command", ""));
            CliBackend.normalizeModel(values.getProperty("llm.cli-model", ""));
            ModelProxy.normalize(values.getProperty("llm.proxy", ModelProxy.DEFAULT));
            double temperature = Double.parseDouble(values.getProperty("llm.temperature", "0.7"));
            if (!Double.isFinite(temperature) || temperature < 0 || temperature > 2)
                throw new IllegalArgumentException("llm.temperature 必须位于 0..2");
            URI url = URI.create(values.getProperty("llm.base-url", "https://api.openai.com/v1"));
            if (!Set.of("http", "https").contains(String.valueOf(url.getScheme()).toLowerCase(Locale.ROOT))
                    || url.getHost() == null || url.getUserInfo() != null)
                throw new IllegalArgumentException("llm.base-url 必须是带主机的 HTTP(S) 地址");
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("LLM 温度格式无效");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("LLM 参数无效：请检查连接方式、账户、CLI 设置、模型、温度、代理和地址");
        }
    }
    public Map<String, String> properties() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("llm.api-key", apiKey);
        map.put("llm.base-url", baseUrl);
        map.put("llm.model", model);
        map.put("llm.temperature", Double.toString(temperature));
        map.put("llm.provider", provider);
        map.put("llm.chatgpt-account", chatgptAccount);
        map.put("llm.chatgpt-model", chatgptModel);
        map.put("llm.cli-backend", cliBackend);
        map.put("llm.cli-command", cliCommand);
        map.put("llm.cli-model", cliModel);
        map.put("llm.proxy", proxy);
        return Collections.unmodifiableMap(map);
    }
    @Override public String toString() { return "LlmSettings[redacted]"; }
}
