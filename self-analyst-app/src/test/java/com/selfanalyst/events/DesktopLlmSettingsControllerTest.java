package com.selfanalyst.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.config.Config;
import com.selfanalyst.desktop.DesktopServer;
import com.selfanalyst.desktop.store.UserConfigStore;
import com.selfanalyst.events.EventServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DesktopLlmSettingsControllerTest {
    @TempDir Path dir;
    @Test void realDesktopRoutesRespectAuthAndPersistOnlyTargetFields() throws Exception {
        int port; try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        var server = new EventServer(dir.resolve("events"), port, "test-desktop-token");
        var store = new UserConfigStore(dir.resolve("config"));
        store.saveRaw("# keep\n[llm]\nmodel='old'\napi-key='private-test-key'\n");
        var desktop = new DesktopServer(Config.testDefaults(dir), null, server.eventStore(), null,
                null, null, true, null, null, null, null, store);
        server.configureRoutes(desktop::registerRoutes); server.start();
        String base = "http://127.0.0.1:" + port;
        try (var client = HttpClient.newHttpClient()) {
            for (String path : List.of("/desktop/llm-settings", "/desktop/llm-settings/presets", "/desktop/llm-settings/test", "/desktop/llm-settings/discover-models",
                    "/desktop/llm-settings/chatgpt/status", "/desktop/llm-settings/chatgpt/login",
                    "/desktop/llm-settings/chatgpt/cancel", "/desktop/llm-settings/chatgpt/logout",
                    "/desktop/llm-settings/chatgpt/models", "/desktop/llm-settings/chatgpt/test",
                    "/desktop/llm-settings/cli/status", "/desktop/llm-settings/cli/models", "/desktop/llm-settings/cli/test")) {
                boolean probe = path.endsWith("/test") || path.endsWith("/discover-models")
                        || path.contains("/cli/")
                        || (path.contains("/chatgpt/") && !path.endsWith("/status"));
                var request = HttpRequest.newBuilder(URI.create(base + path))
                        .method(probe ? "POST" : "GET", probe ? HttpRequest.BodyPublishers.ofString("{}") : HttpRequest.BodyPublishers.noBody());
                assertEquals(401, client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode());
                request.header("X-SelfAnalyst-Token", "test-desktop-token").header("Origin", "https://evil.example");
                assertEquals(403, client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            }
            var signedOut = send(client, base, "/chatgpt/status", "GET", null);
            assertEquals(200, signedOut.statusCode());
            assertEquals("signed_out", new ObjectMapper().readTree(signedOut.body()).path("status").asText());
            assertFalse(Files.exists(dir.resolve("memory/chatgpt-auth")));
            assertFalse(signedOut.body().contains("private-test-key"));
            var blocked = send(client, base, "/chatgpt/models", "POST", "{\"accountId\":\"unknown\"}");
            assertEquals("authentication", new ObjectMapper().readTree(blocked.body()).path("code").asText());
            assertFalse(Files.exists(dir.resolve("memory/chatgpt-auth")));
            var response = send(client, base, "", "GET", null);
            assertEquals(200, response.statusCode());
            assertFalse(response.body().contains("private-test-key")); assertFalse(response.body().contains("****"));
            response = send(client, base, "", "PUT", "{\"updates\":{\"model\":\"new\"}}");
            assertEquals(200, response.statusCode(), response.body());
            var body = new ObjectMapper().readTree(response.body()); assertTrue(body.path("saved").asBoolean());
            assertEquals("new", body.path("settings").path("fields").path("model").path("effectiveValue").asText());
            assertTrue(store.readRaw().startsWith("# keep"));
            assertEquals("private-test-key", store.loadUser().getProperty("llm.api-key"));
            var presets = send(client, base, "/presets", "GET", null);
            assertEquals(200, presets.statusCode());
            assertTrue(presets.body().contains("https://generativelanguage.googleapis.com/v1beta/openai"));
            var proxySaved = send(client, base, "", "PUT", "{\"updates\":{\"proxy\":\"http://127.0.0.1:7897\"}}");
            assertEquals(200, proxySaved.statusCode(), proxySaved.body());
            assertEquals("http://127.0.0.1:7897", new ObjectMapper().readTree(proxySaved.body())
                    .path("settings").path("fields").path("proxy").path("effectiveValue").asText());
            assertEquals(400, send(client, base, "", "PUT", "{\"updates\":{\"proxy\":\"socks5://127.0.0.1:7897\"}}").statusCode());
            assertEquals(400, send(client, base, "", "PUT", "{\"protocol\":\"anthropic\"}").statusCode());
            var cliStatus = send(client, base, "/cli/status", "POST", "{\"cliBackend\":\"codex\",\"cliCommand\":\"\"}");
            assertEquals(200, cliStatus.statusCode(), cliStatus.body());
            assertTrue(new ObjectMapper().readTree(cliStatus.body()).path("backends").isArray());
            var cliModels = send(client, base, "/cli/models", "POST", "{\"cliBackend\":\"codex\",\"cliCommand\":\"\"}");
            assertEquals(200, cliModels.statusCode(), cliModels.body());
            assertEquals("unsupported_discovery", new ObjectMapper().readTree(cliModels.body()).path("code").asText());
            assertEquals(400, send(client, base, "/cli/test", "POST", "{\"cliBackend\":\"unknown\"}").statusCode());
            var cliSaved = send(client, base, "", "PUT", "{\"updates\":{\"provider\":\"cli\",\"cliBackend\":\"antigravity\",\"cliModel\":\"\"}}");
            assertEquals(200, cliSaved.statusCode(), cliSaved.body());
            assertEquals("cli", new ObjectMapper().readTree(cliSaved.body()).path("settings").path("protocol").asText());
            assertEquals("private-test-key", store.loadUser().getProperty("llm.api-key"));
            // Restore api-key for remaining API-key probe assertions below
            assertEquals(200, send(client, base, "", "PUT", "{\"updates\":{\"provider\":\"api-key\"}}").statusCode());
            String before = store.readRaw();
            response = send(client, base, "/test", "POST", "{\"baseUrl\":\"http://127.0.0.1:9\",\"model\":\"x\"}");
            assertEquals(400, response.statusCode()); assertFalse(response.body().contains("private-test-key"));
            response = send(client, base, "/test", "POST", "{\"credential\":{\"action\":\"clear\"}}");
            assertEquals("not_configured", new ObjectMapper().readTree(response.body()).path("code").asText());
            assertEquals(before, store.readRaw());
            var raw = HttpRequest.newBuilder(URI.create(base + "/desktop/config/raw"))
                    .header("X-SelfAnalyst-Token", "test-desktop-token").GET().build();
            assertTrue(client.send(raw, HttpResponse.BodyHandlers.ofString()).body().contains("private-test-key"));
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.getOutputStream().write(("GET /desktop/llm-settings HTTP/1.1\r\nHost: evil.example\r\nX-SelfAnalyst-Token: test-desktop-token\r\nConnection: close\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                assertTrue(new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine().contains("403"));
            }
        } finally { desktop.shutdown(); server.stop(); }
    }
    private HttpResponse<String> send(HttpClient client, String base, String suffix, String method, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + "/desktop/llm-settings" + suffix))
                .header("X-SelfAnalyst-Token", "test-desktop-token").header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
