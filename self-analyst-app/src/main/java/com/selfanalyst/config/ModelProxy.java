package com.selfanalyst.config;

import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.WinReg;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 模型相关远端 HTTP 客户端的统一网络代理校验与路由选择器。
 * 仅作用于显式注入该选择器的模型/授权/Embedding 客户端，不修改全局 JVM 代理状态。
 */
public final class ModelProxy {

    public static final String SYSTEM = "system";
    public static final String DIRECT = "direct";
    public static final String DEFAULT = SYSTEM;

    private static final Logger log = LoggerFactory.getLogger(ModelProxy.class);
    private static final String WINDOWS_INTERNET_SETTINGS =
            "Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings";
    private static final List<Proxy> NO_PROXY_LIST = List.of(Proxy.NO_PROXY);

    private ModelProxy() {}

    public record WindowsInternetSettings(boolean enabled, String proxyServer, String proxyOverride) {}

    /** 校验并归一化 llm.proxy 配置值：system、direct 或无凭据的 http://<host>:<port>。 */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 2048
                || raw.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("llm.proxy 无效：请使用 system、direct 或 http://host:port");
        }
        String trimmed = raw.trim();
        if (SYSTEM.equalsIgnoreCase(trimmed)) {
            return SYSTEM;
        }
        if (DIRECT.equalsIgnoreCase(trimmed)) {
            return DIRECT;
        }
        InetSocketAddress endpoint = parseStrictHttpProxyUrl(trimmed);
        if (endpoint == null) {
            throw new IllegalArgumentException("llm.proxy 无效：仅支持 system、direct 或不含凭据的 http://host:port");
        }
        return "http://" + formatHost(endpoint.getHostString()) + ":" + endpoint.getPort();
    }

    /** 为指定 llm.proxy 配置构造受控作用域的 ProxySelector。 */
    public static ProxySelector selector(String proxySetting) {
        return selector(proxySetting, System.getenv(), ModelProxy::readWindowsInternetSettings, null);
    }

    static ProxySelector selector(String proxySetting,
                                  Map<String, String> environment,
                                  Supplier<WindowsInternetSettings> windowsSettings,
                                  Properties systemProperties) {
        String normalized = normalize(proxySetting);
        if (DIRECT.equals(normalized)) {
            return new FixedSelector(null);
        }
        if (!SYSTEM.equals(normalized)) {
            InetSocketAddress endpoint = parseStrictHttpProxyUrl(normalized);
            return new FixedSelector(new Proxy(Proxy.Type.HTTP, endpoint));
        }
        Map<String, String> env = environment == null ? Map.of() : Map.copyOf(environment);
        Supplier<WindowsInternetSettings> win = windowsSettings == null ? () -> null : windowsSettings;
        return new SystemProxySelector(env, win, systemProperties);
    }

    static boolean isLoopbackHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String clean = stripBrackets(host.trim()).toLowerCase(Locale.ROOT);
        while (clean.endsWith(".")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.isEmpty()) {
            return false;
        }
        if (clean.equals("localhost") || clean.endsWith(".localhost")) {
            return true;
        }
        if (isIpv4LoopbackLiteral(clean)) {
            return true;
        }
        return isIpv6LoopbackLiteral(clean);
    }

    private static boolean isIpv4LoopbackLiteral(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            for (int j = 0; j < part.length(); j++) {
                if (!Character.isDigit(part.charAt(j))) {
                    return false;
                }
            }
            int octet = Integer.parseInt(part);
            if (octet < 0 || octet > 255) {
                return false;
            }
            if (i == 0 && octet != 127) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIpv6LoopbackLiteral(String value) {
        if (!value.contains(":")) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || c == ':' || c == '.';
            if (!hex) {
                return false;
            }
        }
        try {
            return InetAddress.getByName(value).isLoopbackAddress();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static InetSocketAddress parseStrictHttpProxyUrl(String input) {
        if (input == null || input.isBlank() || input.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        try {
            URI uri = URI.create(input.trim());
            if (uri.getScheme() == null || !"http".equalsIgnoreCase(uri.getScheme())) {
                return null;
            }
            String host = uri.getHost();
            int port = uri.getPort();
            String path = uri.getRawPath();
            if (host == null || host.isBlank() || port < 1 || port > 65535
                    || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || (path != null && !path.isEmpty() && !"/".equals(path))) {
                return null;
            }
            return InetSocketAddress.createUnresolved(stripBrackets(host).toLowerCase(Locale.ROOT), port);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static InetSocketAddress parseEnvOrRegistryProxy(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.contains("://")) {
            return parseStrictHttpProxyUrl(trimmed);
        }
        return parseStrictHttpProxyUrl("http://" + trimmed);
    }

    private static String formatHost(String host) {
        return host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
    }

    private static String stripBrackets(String host) {
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean isSupportedTarget(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return false;
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        return !isLoopbackHost(uri.getHost());
    }

    private static final class FixedSelector extends ProxySelector {
        private final List<Proxy> proxies;

        private FixedSelector(Proxy proxy) {
            this.proxies = proxy == null ? NO_PROXY_LIST : List.of(proxy);
        }

        @Override
        public List<Proxy> select(URI uri) {
            return isSupportedTarget(uri) ? proxies : NO_PROXY_LIST;
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            // 连接失败由上层调用方按既有限流/网络错误语义处理，不记录敏感信息。
        }
    }

    private static final class SystemProxySelector extends ProxySelector {
        private final Map<String, String> env;
        private final Supplier<WindowsInternetSettings> windowsSettings;
        private final Properties systemProperties;

        private SystemProxySelector(Map<String, String> env,
                                    Supplier<WindowsInternetSettings> windowsSettings,
                                    Properties systemProperties) {
            this.env = env;
            this.windowsSettings = windowsSettings;
            this.systemProperties = systemProperties;
        }

        @Override
        public List<Proxy> select(URI uri) {
            if (!isSupportedTarget(uri)) {
                return NO_PROXY_LIST;
            }
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            String host = stripBrackets(uri.getHost()).toLowerCase(Locale.ROOT);
            int port = effectivePort(uri, scheme);

            String noProxy = firstNonBlank(env.get("NO_PROXY"), env.get("no_proxy"));
            if (matchesNoProxy(noProxy, host, port)) {
                return NO_PROXY_LIST;
            }
            String envProxyValue = "https".equals(scheme)
                    ? firstNonBlank(env.get("HTTPS_PROXY"), env.get("https_proxy"))
                    : firstNonBlank(env.get("HTTP_PROXY"), env.get("http_proxy"));
            InetSocketAddress envProxy = parseEnvOrRegistryProxy(envProxyValue);
            if (envProxy != null) {
                return List.of(new Proxy(Proxy.Type.HTTP, envProxy));
            }

            WindowsInternetSettings win = safeWindowsSettings();
            if (win != null && win.enabled()) {
                if (matchesWindowsOverride(win.proxyOverride(), host, port)) {
                    return NO_PROXY_LIST;
                }
                InetSocketAddress winProxy = resolveWindowsProxyServer(win.proxyServer(), scheme);
                if (winProxy != null) {
                    return List.of(new Proxy(Proxy.Type.HTTP, winProxy));
                }
            }

            InetSocketAddress jvmProxy = resolveJvmPropertyProxy(scheme, host);
            if (jvmProxy != null) {
                return List.of(new Proxy(Proxy.Type.HTTP, jvmProxy));
            }
            return NO_PROXY_LIST;
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            // 连接失败由调用方处理。
        }

        private WindowsInternetSettings safeWindowsSettings() {
            try {
                return windowsSettings.get();
            } catch (Throwable ignored) {
                return null;
            }
        }

        private InetSocketAddress resolveJvmPropertyProxy(String scheme, String host) {
            String nonProxyHosts = sysProp("http.nonProxyHosts");
            if (matchesPipeWildcards(nonProxyHosts, host)) {
                return null;
            }
            String propHost = sysProp(scheme + ".proxyHost");
            if (propHost == null || propHost.isBlank()) {
                return null;
            }
            String propPort = sysProp(scheme + ".proxyPort");
            int port;
            if (propPort == null || propPort.isBlank()) {
                port = "https".equals(scheme) ? 443 : 80;
            } else {
                try {
                    port = Integer.parseInt(propPort.trim());
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
            if (port < 1 || port > 65535) {
                return null;
            }
            return InetSocketAddress.createUnresolved(stripBrackets(propHost.trim()).toLowerCase(Locale.ROOT), port);
        }

        private String sysProp(String key) {
            return systemProperties != null ? systemProperties.getProperty(key) : System.getProperty(key);
        }
    }

    private static int effectivePort(URI uri, String scheme) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        return "https".equals(scheme) ? 443 : 80;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return (b != null && !b.isBlank()) ? b : null;
    }

    static boolean matchesNoProxy(String noProxy, String host, int port) {
        if (noProxy == null || noProxy.isBlank()) {
            return false;
        }
        for (String raw : noProxy.split(",")) {
            String token = raw.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) {
                continue;
            }
            if ("*".equals(token)) {
                return true;
            }
            String ruleHost = token;
            int rulePort = -1;
            int colon = token.lastIndexOf(':');
            if (colon > 0 && !token.endsWith("]") && token.indexOf(':') == colon) {
                try {
                    rulePort = Integer.parseInt(token.substring(colon + 1));
                    ruleHost = token.substring(0, colon);
                } catch (NumberFormatException ignored) {
                    ruleHost = token;
                }
            }
            if (rulePort > 0 && rulePort != port) {
                continue;
            }
            ruleHost = stripBrackets(ruleHost);
            if (ruleHost.contains("*")) {
                if (wildcardMatch(ruleHost, host)) {
                    return true;
                }
                continue;
            }
            String domain = ruleHost.startsWith(".") ? ruleHost.substring(1) : ruleHost;
            if (host.equals(domain) || host.endsWith("." + domain)) {
                return true;
            }
        }
        return false;
    }

    static boolean matchesWindowsOverride(String override, String host, int port) {
        if (override == null || override.isBlank()) {
            return false;
        }
        for (String raw : override.split("[;,]")) {
            String token = raw.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) {
                continue;
            }
            if ("<local>".equals(token)) {
                if (!host.contains(".") && !host.contains(":")) {
                    return true;
                }
                continue;
            }
            if (token.startsWith("http://")) {
                token = token.substring(7);
            } else if (token.startsWith("https://")) {
                token = token.substring(8);
            }
            String ruleHost = token;
            int rulePort = -1;
            int colon = token.lastIndexOf(':');
            if (colon > 0 && !token.endsWith("]") && token.indexOf(':') == colon) {
                try {
                    rulePort = Integer.parseInt(token.substring(colon + 1));
                    ruleHost = token.substring(0, colon);
                } catch (NumberFormatException ignored) {
                    ruleHost = token;
                }
            }
            if (rulePort > 0 && rulePort != port) {
                continue;
            }
            ruleHost = stripBrackets(ruleHost);
            if (wildcardMatch(ruleHost, host)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesPipeWildcards(String nonProxyHosts, String host) {
        if (nonProxyHosts == null || nonProxyHosts.isBlank()) {
            return false;
        }
        for (String raw : nonProxyHosts.split("\\|")) {
            String token = stripBrackets(raw.trim().toLowerCase(Locale.ROOT));
            if (!token.isEmpty() && wildcardMatch(token, host)) {
                return true;
            }
        }
        return false;
    }

    private static boolean wildcardMatch(String pattern, String host) {
        if (pattern.equals(host)) {
            return true;
        }
        if (!pattern.contains("*")) {
            return false;
        }
        StringBuilder regex = new StringBuilder("^");
        int start = 0;
        for (int i = 0; i < pattern.length(); i++) {
            if (pattern.charAt(i) == '*') {
                if (i > start) {
                    regex.append(Pattern.quote(pattern.substring(start, i)));
                }
                regex.append(".*");
                start = i + 1;
            }
        }
        if (start < pattern.length()) {
            regex.append(Pattern.quote(pattern.substring(start)));
        }
        regex.append("$");
        return Pattern.matches(regex.toString(), host);
    }

    static InetSocketAddress resolveWindowsProxyServer(String proxyServer, String scheme) {
        if (proxyServer == null || proxyServer.isBlank()) {
            return null;
        }
        String trimmed = proxyServer.trim();
        if (!trimmed.contains("=")) {
            return parseEnvOrRegistryProxy(trimmed);
        }
        String httpEntry = null;
        String httpsEntry = null;
        for (String pair : trimmed.split(";")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String proto = pair.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String value = pair.substring(eq + 1).trim();
            if ("https".equals(proto) && !value.isBlank()) {
                httpsEntry = value;
            } else if ("http".equals(proto) && !value.isBlank()) {
                httpEntry = value;
            }
        }
        String selected = "https".equals(scheme)
                ? firstNonBlank(httpsEntry, httpEntry)
                : httpEntry;
        return parseEnvOrRegistryProxy(selected);
    }

    private static WindowsInternetSettings readWindowsInternetSettings() {
        String os = System.getProperty("os.name", "");
        if (!os.toLowerCase(Locale.ROOT).startsWith("windows")) {
            return null;
        }
        try {
            if (!Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, WINDOWS_INTERNET_SETTINGS)) {
                return null;
            }
            boolean enabled = Advapi32Util.registryValueExists(
                    WinReg.HKEY_CURRENT_USER, WINDOWS_INTERNET_SETTINGS, "ProxyEnable")
                    && Advapi32Util.registryGetIntValue(
                    WinReg.HKEY_CURRENT_USER, WINDOWS_INTERNET_SETTINGS, "ProxyEnable") != 0;
            if (!enabled) {
                return new WindowsInternetSettings(false, "", "");
            }
            String server = Advapi32Util.registryValueExists(
                    WinReg.HKEY_CURRENT_USER, WINDOWS_INTERNET_SETTINGS, "ProxyServer")
                    ? Advapi32Util.registryGetStringValue(
                    WinReg.HKEY_CURRENT_USER, WINDOWS_INTERNET_SETTINGS, "ProxyServer")
                    : "";
            String override = Advapi32Util.registryValueExists(
                    WinReg.HKEY_CURRENT_USER, WINDOWS_INTERNET_SETTINGS, "ProxyOverride")
                    ? Advapi32Util.registryGetStringValue(
                    WinReg.HKEY_CURRENT_USER, WINDOWS_INTERNET_SETTINGS, "ProxyOverride")
                    : "";
            return new WindowsInternetSettings(true, server, override);
        } catch (Throwable failure) {
            log.debug("读取 Windows 系统代理失败，已回退直连: {}", failure.getClass().getSimpleName());
            return null;
        }
    }
}
