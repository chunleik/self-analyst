package com.selfanalyst.agent;

import com.selfanalyst.config.Config;
import com.selfanalyst.config.LlmSettings;
import com.selfanalyst.usage.UsageMeter;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.RecordComponent;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SelfAnalystAgentOpenAiCompatibilityTest {

    @Test
    void completesAgainstOpenAiCompatibleEndpointAndRecordsUsage(@TempDir Path tempDir)
            throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            byte[] response = """
                    {"id":"chatcmpl-test","object":"chat.completion","created":1,
                     "model":"test-model","choices":[{"index":0,
                     "message":{"role":"assistant","content":"pong"},
                     "finish_reason":"stop"}],
                     "usage":{"prompt_tokens":5,"completion_tokens":2,"total_tokens":7}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        Config config = withLlm(Config.testDefaults(tempDir),
                "test-key",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "test-model");
        UsageMeter meter = new UsageMeter(config, tempDir);
        try (SelfAnalystAgent agent =
                     new SelfAnalystAgent(config, null, null, null, null, meter)) {
            try (var task = agent.plainTask()) {
                var result = task.completeDetailed("ping", Duration.ofSeconds(5));
                assertEquals("pong", result.text());
                assertEquals(5L, result.inputTokens());
                assertEquals(2L, result.outputTokens());
            }
            assertEquals("Bearer test-key", authorization.get());
            assertTrue(requestBody.get().contains("\"model\":\"test-model\""));
            assertTrue(requestBody.get().contains("\"temperature\":0.2"));
            assertFalse(requestBody.get().contains("max_tokens"));
            assertFalse(requestBody.get().contains("max_completion_tokens"));
            assertFalse(requestBody.get().contains("max_output_tokens"));
            assertEquals(7L, meter.totalTokens());
        } finally {
            meter.flush();
            server.stop(0);
        }
    }

    @Test
    void plainIdentityIsStableAndSeparatesSemanticConfiguration() {
        var original = new LlmSettings("private-key", "https://EXAMPLE.test:443/v1/", "model-a", .7);
        var rotated = new LlmSettings("rotated-key", "https://example.test/v1", "model-a", 1.3);
        String fingerprint = SelfAnalystAgent.plainCacheIdentity(original, "zh", "摘要系统提示");
        assertEquals(fingerprint, SelfAnalystAgent.plainCacheIdentity(rotated, "zh", "摘要系统提示"));
        assertFalse(fingerprint.contains("private-key"));
        assertFalse(fingerprint.contains("example.test"));
        assertNotEquals(fingerprint, SelfAnalystAgent.plainCacheIdentity(
                new LlmSettings("private-key", "https://other.test/v1", "model-a", .7), "zh", "摘要系统提示"));
        assertNotEquals(fingerprint, SelfAnalystAgent.plainCacheIdentity(
                new LlmSettings("private-key", "https://example.test/v1", "model-b", .7), "zh", "摘要系统提示"));
        assertNotEquals(fingerprint, SelfAnalystAgent.plainCacheIdentity(original, "en", "摘要系统提示"));
        assertNotEquals(fingerprint, SelfAnalystAgent.plainCacheIdentity(original, "zh", "修改后的系统提示"));
    }

    @Test
    void completesAgainstNonV1BaseUrlWithoutAppendingExtraV1(@TempDir Path tempDir) throws Exception {
        var seenPaths = java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            seenPaths.add(path);
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!"/v1beta/openai/chat/completions".equals(path)) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            if (body.contains("\"stream\":true")) {
                byte[] sse = ("data: {\"id\":\"chatcmpl-s\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                        + "\"model\":\"gemini-4-hydrogen\",\"choices\":[{\"index\":0,"
                        + "\"delta\":{\"role\":\"assistant\",\"content\":\"hi-gemini\"},\"finish_reason\":\"stop\"}]}\n\n"
                        + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, sse.length);
                exchange.getResponseBody().write(sse);
                exchange.close();
                return;
            }
            byte[] response = """
                    {"id":"chatcmpl-p","object":"chat.completion","created":1,
                     "model":"gemini-4-hydrogen","choices":[{"index":0,
                     "message":{"role":"assistant","content":"plain-gemini"},
                     "finish_reason":"stop"}],
                     "usage":{"prompt_tokens":4,"completion_tokens":3,"total_tokens":7}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        Config config = withLlm(Config.testDefaults(tempDir),
                "test-key",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta/openai/",
                "gemini-4-hydrogen",
                "direct");
        UsageMeter meter = new UsageMeter(config, tempDir);
        try (SelfAnalystAgent agent =
                     new SelfAnalystAgent(config, null, null, null, null, meter)) {
            try (var task = agent.plainTask()) {
                var result = task.completeDetailed("ping", Duration.ofSeconds(5));
                assertEquals("plain-gemini", result.text());
            }
            String chatReply = agent.chat("hello").block(Duration.ofSeconds(10));
            assertEquals("hi-gemini", chatReply);
            assertEquals(java.util.List.of("/v1beta/openai/chat/completions", "/v1beta/openai/chat/completions"),
                    seenPaths);
        } finally {
            meter.flush();
            server.stop(0);
        }
    }

    @Test
    void routesRemoteTargetThroughConfiguredProxyAndBypassesProxyForLoopback(@TempDir Path tempDir)
            throws Exception {
        var proxySeenUri = new AtomicReference<String>();
        var proxyHits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext("/", exchange -> {
            proxyHits.incrementAndGet();
            proxySeenUri.set(exchange.getRequestURI().toString());
            exchange.getRequestBody().readAllBytes();
            byte[] response = """
                    {"id":"chatcmpl-proxy","object":"chat.completion","created":1,
                     "model":"gemini-4-hydrogen","choices":[{"index":0,
                     "message":{"role":"assistant","content":"via-proxy"},
                     "finish_reason":"stop"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        proxy.start();

        var directHits = new java.util.concurrent.atomic.AtomicInteger();
        HttpServer direct = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        direct.createContext("/v1beta/openai/chat/completions", exchange -> {
            directHits.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] response = """
                    {"id":"chatcmpl-direct","object":"chat.completion","created":1,
                     "model":"gemini-4-hydrogen","choices":[{"index":0,
                     "message":{"role":"assistant","content":"via-loopback"},
                     "finish_reason":"stop"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        direct.start();

        String proxyUrl = "http://127.0.0.1:" + proxy.getAddress().getPort();
        try {
            Config remoteCfg = withLlm(Config.testDefaults(tempDir.resolve("remote")),
                    "test-key", "http://mock-gemini.invalid/v1beta/openai", "gemini-4-hydrogen", proxyUrl);
            UsageMeter remoteMeter = new UsageMeter(remoteCfg, tempDir.resolve("remote"));
            try (SelfAnalystAgent agent = new SelfAnalystAgent(remoteCfg, null, null, null, null, remoteMeter);
                 var task = agent.plainTask()) {
                assertEquals("via-proxy", task.completeDetailed("ping", Duration.ofSeconds(5)).text());
            } finally {
                remoteMeter.flush();
            }
            assertEquals(1, proxyHits.get());
            assertTrue(proxySeenUri.get().endsWith("/v1beta/openai/chat/completions"), proxySeenUri.get());

            Config localCfg = withLlm(Config.testDefaults(tempDir.resolve("local")),
                    "test-key", "http://127.0.0.1:" + direct.getAddress().getPort() + "/v1beta/openai",
                    "gemini-4-hydrogen", proxyUrl);
            UsageMeter localMeter = new UsageMeter(localCfg, tempDir.resolve("local"));
            try (SelfAnalystAgent agent = new SelfAnalystAgent(localCfg, null, null, null, null, localMeter);
                 var task = agent.plainTask()) {
                assertEquals("via-loopback", task.completeDetailed("ping", Duration.ofSeconds(5)).text());
            } finally {
                localMeter.flush();
            }
            assertEquals(1, directHits.get());
            assertEquals(1, proxyHits.get());
        } finally {
            proxy.stop(0);
            direct.stop(0);
        }
    }

    private static Config withLlm(Config base, String apiKey, String baseUrl, String model)
            throws Exception {
        return withLlm(base, apiKey, baseUrl, model, "system");
    }

    private static Config withLlm(Config base, String apiKey, String baseUrl, String model, String proxy)
            throws Exception {
        RecordComponent[] components = Config.class.getRecordComponents();
        Class<?>[] types = new Class<?>[components.length];
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            types[i] = component.getType();
            values[i] = switch (component.getName()) {
                case "llmApiKey" -> apiKey;
                case "llmBaseUrl" -> baseUrl;
                case "llmModel" -> model;
                case "llmProxy" -> proxy;
                default -> component.getAccessor().invoke(base);
            };
        }
        return Config.class.getDeclaredConstructor(types).newInstance(values);
    }
}
