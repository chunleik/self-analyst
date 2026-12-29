package com.selfanalyst.wiki.semantic;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class OpenAiCompatibleEmbeddingClientTest {

    @Test
    void shouldConstructCorrectly() {
        var client = new OpenAiCompatibleEmbeddingClient(
                "https://api.openai.com/v1", "sk-test", "text-embedding-3-small",
                1536, Duration.ofSeconds(10), true);
        assertNotNull(client);
    }

    @Test
    void shouldFailOnNonExistentServer() {
        var client = new OpenAiCompatibleEmbeddingClient(
                "http://127.0.0.1:19999", "sk-test", "text-embedding-3-small",
                1536, Duration.ofSeconds(2), true);

        assertThrows(RuntimeException.class, () -> client.embed(List.of("test")));
    }

    @Test
    void shouldEmbedSingleViaInterface() {
        // EmbeddingClient interface method should delegate
        EmbeddingClient client = texts -> List.of(new float[]{0.1f, 0.2f, 0.3f});
        float[] result = client.embedSingle("hello");
        assertEquals(3, result.length);
        assertEquals(0.1f, result[0], 0.001f);
    }

    @Test
    void shouldFailOnEmptyResultFromInterface() {
        EmbeddingClient client = texts -> List.of();
        assertThrows(RuntimeException.class, () -> client.embedSingle("test"));
    }

    @Test
    void shouldRouteRemoteEmbeddingThroughDynamicProxyAndBypassLoopback() throws Exception {
        AtomicInteger proxy1Hits = new AtomicInteger();
        AtomicInteger proxy2Hits = new AtomicInteger();
        AtomicInteger directHits = new AtomicInteger();
        byte[] okBody = "{\"data\":[{\"embedding\":[0.25,0.5]}],\"usage\":{\"prompt_tokens\":3}}"
                .getBytes(StandardCharsets.UTF_8);

        HttpServer proxy1 = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy1.createContext("/", ex -> {
            proxy1Hits.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, okBody.length);
            ex.getResponseBody().write(okBody);
            ex.close();
        });
        HttpServer proxy2 = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy2.createContext("/", ex -> {
            proxy2Hits.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, okBody.length);
            ex.getResponseBody().write(okBody);
            ex.close();
        });
        HttpServer direct = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        direct.createContext("/v1/embeddings", ex -> {
            directHits.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, okBody.length);
            ex.getResponseBody().write(okBody);
            ex.close();
        });
        proxy1.start();
        proxy2.start();
        direct.start();

        AtomicReference<String> activeProxy = new AtomicReference<>("127.0.0.1:" + proxy1.getAddress().getPort());
        java.util.function.Function<String, ProxySelector> selectorFactory = key -> new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                if ("127.0.0.1".equals(uri.getHost()) || "localhost".equalsIgnoreCase(uri.getHost())) {
                    return List.of(Proxy.NO_PROXY);
                }
                String[] hp = key.split(":", 2);
                return List.of(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(hp[0], Integer.parseInt(hp[1]))));
            }
            @Override
            public void connectFailed(URI uri, SocketAddress sa, java.io.IOException ioe) {}
        };

        try (var remoteClient = new OpenAiCompatibleEmbeddingClient(
                "http://embed.mock.invalid/v1", "sk-test", "text-embedding-3-small",
                2, Duration.ofSeconds(5), true, null, activeProxy::get, selectorFactory);
             var loopbackClient = new OpenAiCompatibleEmbeddingClient(
                "http://127.0.0.1:" + direct.getAddress().getPort() + "/v1", "sk-test", "text-embedding-3-small",
                2, Duration.ofSeconds(5), true, null, activeProxy::get, selectorFactory)) {

            assertArrayEquals(new float[]{0.25f, 0.5f}, remoteClient.embedSingle("first"), 0.001f);
            assertEquals(1, proxy1Hits.get());
            assertEquals(0, proxy2Hits.get());

            activeProxy.set("127.0.0.1:" + proxy2.getAddress().getPort());
            assertArrayEquals(new float[]{0.25f, 0.5f}, remoteClient.embedSingle("second"), 0.001f);
            assertEquals(1, proxy1Hits.get());
            assertEquals(1, proxy2Hits.get());

            assertArrayEquals(new float[]{0.25f, 0.5f}, loopbackClient.embedSingle("local"), 0.001f);
            assertEquals(1, directHits.get());
            assertEquals(1, proxy2Hits.get());
        } finally {
            proxy1.stop(0);
            proxy2.stop(0);
            direct.stop(0);
        }
    }
}
