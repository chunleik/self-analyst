package com.selfanalyst.llm.settings;

import com.selfanalyst.config.LlmSettings;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class LlmConnectionProbeTest {
    @Test void discoveryAndGenerationAreSeparateAndBounded() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var response = new AtomicReference<>("{\"data\":[{\"id\":\"a\"},{\"id\":\"a\"},{\"id\":null},{\"id\":\"<model>\"}]}");
        var request = new AtomicReference<String>();
        server.createContext("/", e -> {
            request.set(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
        });
        server.start();
        try {
            var connection = new LlmSettings("private-key", "http://127.0.0.1:" + server.getAddress().getPort(), "test", .7);
            var probe = new LlmConnectionProbe();
            assertEquals(java.util.List.of("a", "<model>"), probe.run(connection, true).models());
            assertEquals("protocol", probe.run(connection, false).code());
            assertTrue(request.get().contains("Reply OK.")); var sent = new com.fasterxml.jackson.databind.ObjectMapper().readTree(request.get());
            assertFalse(sent.has("max_tokens"));
            assertFalse(sent.has("max_completion_tokens"));
            assertFalse(sent.has("max_output_tokens"));
            response.set("{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}");
            assertTrue(probe.run(connection, false).ok());
            response.set("not json private-key");
            assertEquals("protocol", probe.run(connection, false).code());
            response.set("x".repeat(1024 * 1024 + 1));
            assertEquals("response_limit", probe.run(connection, true).code());
            response.set("{\"data\":[" + String.join(",", java.util.stream.IntStream.range(0, 501)
                    .mapToObj(i -> "{\"id\":\"m" + i + "\"}").toList()) + "]}");
            var result = probe.run(connection, true);
            assertEquals(500, result.models().size()); assertTrue(result.truncated());
        } finally { server.stop(0); }
    }
    @Test void statusErrorsRedirectsAndSlowBodies() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var mode = new AtomicReference<>(401);
        var pool = Executors.newVirtualThreadPerTaskExecutor(); server.setExecutor(pool);
        server.createContext("/", e -> {
            try {
                e.getResponseHeaders().set("Location", "/redirected");
                e.sendResponseHeaders(mode.get(), 0);
                if (mode.get() == 200) {
                    e.getResponseBody().write('{'); e.getResponseBody().flush();
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                }
            } finally { e.close(); }
        });
        server.start();
        try {
            var connection = new LlmSettings("key", "http://127.0.0.1:" + server.getAddress().getPort(), "m", 0);
            var probe = new LlmConnectionProbe(Duration.ofMillis(300));
            assertEquals("authentication", probe.run(connection, false).code());
            mode.set(403); assertEquals("permission", probe.run(connection, false).code());
            mode.set(429); assertEquals("rate_limit", probe.run(connection, false).code());
            mode.set(400); assertEquals("parameters", probe.run(connection, false).code());
            mode.set(302); assertEquals("http", probe.run(connection, false).code());
            mode.set(404); assertEquals("unsupported_discovery", probe.run(connection, true).code());
            mode.set(200); assertEquals("timeout", probe.run(connection, false).code());
        } finally { server.stop(0); pool.shutdownNow(); }
    }

    @Test void routesRemoteProbeThroughConfiguredProxyAndKeepsLoopbackDirect() throws Exception {
        var proxyHits = new java.util.concurrent.atomic.AtomicInteger();
        var seenUri = new AtomicReference<String>();
        var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext("/", e -> {
            proxyHits.incrementAndGet();
            seenUri.set(e.getRequestURI().toString());
            e.getRequestBody().readAllBytes();
            byte[] bytes = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}".getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
        });
        proxy.start();

        var directHits = new java.util.concurrent.atomic.AtomicInteger();
        var direct = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        direct.createContext("/", e -> {
            directHits.incrementAndGet();
            e.getRequestBody().readAllBytes();
            byte[] bytes = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}".getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
        });
        direct.start();

        try {
            String proxyUrl = "http://127.0.0.1:" + proxy.getAddress().getPort();
            var probe = new LlmConnectionProbe();
            var remoteConn = new LlmSettings("key", "http://mock-gemini.invalid/v1beta/openai", "gemini-4-hydrogen", 0.7,
                    "api-key", "", "", proxyUrl);
            assertTrue(probe.run(remoteConn, false).ok());
            assertEquals(1, proxyHits.get());
            assertTrue(seenUri.get().endsWith("/v1beta/openai/chat/completions"), seenUri.get());

            var localConn = new LlmSettings("key", "http://127.0.0.1:" + direct.getAddress().getPort() + "/v1beta/openai",
                    "gemini-4-hydrogen", 0.7, "api-key", "", "", proxyUrl);
            assertTrue(probe.run(localConn, false).ok());
            assertEquals(1, directHits.get());
            assertEquals(1, proxyHits.get());
        } finally {
            proxy.stop(0);
            direct.stop(0);
        }
    }
}
