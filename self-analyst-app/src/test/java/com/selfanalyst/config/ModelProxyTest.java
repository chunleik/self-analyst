package com.selfanalyst.config;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelProxyTest {

    @Test
    void normalizesValidValuesAndRejectsInvalidOnes() {
        assertEquals("system", ModelProxy.normalize("SYSTEM"));
        assertEquals("direct", ModelProxy.normalize(" Direct "));
        assertEquals("http://127.0.0.1:7897", ModelProxy.normalize("HTTP://127.0.0.1:7897/"));
        assertEquals("http://proxy.local:8080", ModelProxy.normalize("http://PROXY.LOCAL:8080"));
        assertEquals("http://[::1]:7897", ModelProxy.normalize("http://[::1]:7897/"));

        for (String invalid : List.of(
                "",
                "   ",
                "auto",
                "127.0.0.1:7897",
                "http://127.0.0.1",
                "http://127.0.0.1:0",
                "http://127.0.0.1:70000",
                "https://127.0.0.1:7897",
                "socks5://127.0.0.1:7897",
                "http://user:pass@127.0.0.1:7897",
                "http://127.0.0.1:7897/path",
                "http://127.0.0.1:7897?a=1",
                "http://127.0.0.1:7897#frag",
                "http://127.0.0.1:7897\n")) {
            assertThrows(IllegalArgumentException.class, () -> ModelProxy.normalize(invalid), invalid);
        }
    }

    @Test
    void loopbackTargetsAlwaysBypassProxy() {
        assertTrue(ModelProxy.isLoopbackHost("localhost"));
        assertTrue(ModelProxy.isLoopbackHost("sub.localhost."));
        assertTrue(ModelProxy.isLoopbackHost("127.0.0.1"));
        assertTrue(ModelProxy.isLoopbackHost("127.0.1.2"));
        assertTrue(ModelProxy.isLoopbackHost("[::1]"));
        assertTrue(ModelProxy.isLoopbackHost("0:0:0:0:0:0:0:1"));
        assertFalse(ModelProxy.isLoopbackHost("generativelanguage.googleapis.com"));
        assertFalse(ModelProxy.isLoopbackHost("192.168.1.1"));

        ProxySelector manual = ModelProxy.selector("http://127.0.0.1:7897", Map.of(), () -> null, new Properties());
        assertEquals(List.of(Proxy.NO_PROXY), manual.select(URI.create("http://localhost:5700/api/0")));
        assertEquals(List.of(Proxy.NO_PROXY), manual.select(URI.create("http://127.0.0.1:8080/v1")));
        assertEquals(List.of(Proxy.NO_PROXY), manual.select(URI.create("https://[::1]:8443/v1")));

        List<Proxy> remote = manual.select(URI.create("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"));
        assertEquals(1, remote.size());
        assertEquals(Proxy.Type.HTTP, remote.get(0).type());
        assertEquals(InetSocketAddress.createUnresolved("127.0.0.1", 7897), remote.get(0).address());
    }

    @Test
    void directModeIgnoresEnvironmentAndWindowsSystemProxy() {
        ProxySelector selector = ModelProxy.selector(
                "direct",
                Map.of("HTTPS_PROXY", "http://127.0.0.1:7897"),
                () -> new ModelProxy.WindowsInternetSettings(true, "127.0.0.1:7890", ""),
                jvmProps("127.0.0.1", "8888", ""));
        assertEquals(List.of(Proxy.NO_PROXY),
                selector.select(URI.create("https://generativelanguage.googleapis.com/v1beta/openai/models")));
    }

    @Test
    void systemModePrioritizesEnvironmentThenWindowsThenJvmAndHonorsNoProxy() {
        URI google = URI.create("https://generativelanguage.googleapis.com/v1beta/openai/models");
        URI deepseek = URI.create("https://api.deepseek.com/v1/chat/completions");

        // 1. Env HTTPS_PROXY wins over Windows proxy; NO_PROXY bypasses matching hosts.
        ProxySelector envFirst = ModelProxy.selector(
                "system",
                Map.of("HTTPS_PROXY", "http://127.0.0.1:7897", "NO_PROXY", "api.deepseek.com,.internal.test"),
                () -> new ModelProxy.WindowsInternetSettings(true, "127.0.0.1:7890", ""),
                new Properties());
        assertProxy(envFirst.select(google), "127.0.0.1", 7897);
        assertEquals(List.of(Proxy.NO_PROXY), envFirst.select(deepseek));

        // 2. Windows registry proxy applies when env is absent; supports per-protocol and ProxyOverride.
        ProxySelector winOnly = ModelProxy.selector(
                "system",
                Map.of(),
                () -> new ModelProxy.WindowsInternetSettings(
                        true,
                        "http=127.0.0.1:7890;https=127.0.0.1:7891;socks=127.0.0.1:7892",
                        "*.deepseek.com;<local>"),
                new Properties());
        assertProxy(winOnly.select(google), "127.0.0.1", 7891);
        assertProxy(winOnly.select(URI.create("http://example.invalid/v1")), "127.0.0.1", 7890);
        assertEquals(List.of(Proxy.NO_PROXY), winOnly.select(deepseek));
        assertEquals(List.of(Proxy.NO_PROXY), winOnly.select(URI.create("http://intranet/v1")));

        // 3. Windows socks-only proxy safely degrades to direct (not supported by JDK HttpClient).
        ProxySelector socksOnly = ModelProxy.selector(
                "system",
                Map.of(),
                () -> new ModelProxy.WindowsInternetSettings(true, "socks=127.0.0.1:1080", ""),
                new Properties());
        assertEquals(List.of(Proxy.NO_PROXY), socksOnly.select(google));

        // 4. JVM properties fallback applies when env and Windows proxy are off.
        ProxySelector jvmFallback = ModelProxy.selector(
                "system",
                Map.of(),
                () -> new ModelProxy.WindowsInternetSettings(false, "127.0.0.1:7890", ""),
                jvmProps("127.0.0.1", "8888", "*.deepseek.com"));
        assertProxy(jvmFallback.select(google), "127.0.0.1", 8888);
        assertEquals(List.of(Proxy.NO_PROXY), jvmFallback.select(deepseek));
    }

    private static void assertProxy(List<Proxy> proxies, String host, int port) {
        assertEquals(1, proxies.size());
        assertEquals(Proxy.Type.HTTP, proxies.get(0).type());
        assertEquals(InetSocketAddress.createUnresolved(host, port), proxies.get(0).address());
    }

    private static Properties jvmProps(String httpsHost, String httpsPort, String nonProxyHosts) {
        Properties props = new Properties();
        props.setProperty("https.proxyHost", httpsHost);
        props.setProperty("https.proxyPort", httpsPort);
        props.setProperty("http.nonProxyHosts", nonProxyHosts);
        return props;
    }
}
