package com.selfanalyst.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.desktop.controller.DesktopOntologyController;
import com.selfanalyst.i18n.Lang;
import com.selfanalyst.ontology.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.selfanalyst.ontology.Ontology.*;
import static org.junit.jupiter.api.Assertions.*;

class DesktopOntologyHttpTest {
    @TempDir Path root;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client = HttpClient.newHttpClient();
    private String base;

    private HttpResponse<String> request(String method, String path, String body, boolean auth) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json");
        if (auth) builder.header("X-SelfAnalyst-Token", "ontology-test-token");
        return client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test void productionDesktopSupportsOntologyWithoutModelAndIsolatesCorruptStore() throws Exception {
        for (boolean corrupt : new boolean[]{false, true}) {
            Path dir = root.resolve(corrupt ? "broken" : "healthy");
            var config = com.selfanalyst.config.Config.testDefaults(dir);
            if (corrupt) {
                java.nio.file.Files.createDirectories(config.memoryDir());
                java.nio.file.Files.writeString(config.memoryDir().resolve("ontology.db"), "broken synthetic database");
            }
            EventServer server = new EventServer(dir.resolve("events"), 0, "ontology-test-token");
            var userConfig = new com.selfanalyst.desktop.store.UserConfigStore(dir.resolve("config"));
            if (!corrupt) userConfig.saveRaw("[neo4j]\nenabled=true\nuri='invalid'\ntimeout-seconds='broken'\n");
            var desktop = new com.selfanalyst.desktop.DesktopServer(config, null, server.eventStore(),
                    null, null, null, true, null, null, null, null,
                    userConfig, null);
            try {
                server.configureRoutes(desktop::registerRoutes);
                server.start();
                base = "http://localhost:" + server.port() + "/desktop/ontology";
                assertEquals(corrupt ? 503 : 200, request("GET", "/status", null, true).statusCode());
                assertEquals(404, request("GET", "/neo4j/status", null, true).statusCode());
                var status = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + "/desktop/status"))
                        .header("X-SelfAnalyst-Token", "ontology-test-token").GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, status.statusCode());
                if (!corrupt) {
                    var ws = request("GET", "/workspace", null, true);
                    assertEquals(200, ws.statusCode());
                    assertFalse(json.readTree(ws.body()).path("llmAvailable").asBoolean());
                    assertEquals(503, request("POST", "/clarify/start", "{}", true).statusCode());
                } else {
                    assertEquals("broken synthetic database", java.nio.file.Files.readString(config.memoryDir().resolve("ontology.db")));
                }
            } finally {
                desktop.shutdown();
                server.stop();
            }
        }
    }

    @Test void workspaceClarificationAssignDismissUndoAndErrors() throws Exception {
        EventServer server = new EventServer(root.resolve("events"), 0, "ontology-test-token");
        Entity a1 = new Entity("a1", "activity", "FOAF research", "", List.of(), "wiki", "e1",
                Instant.parse("2026-12-25T02:00:00Z"), Instant.parse("2026-12-25T03:00:00Z"), List.of(), Map.of());
        Entity a2 = new Entity("a2", "activity", "Chat sync", "", List.of(), "wiki", "e2",
                Instant.parse("2026-12-25T04:00:00Z"), Instant.parse("2026-12-25T05:00:00Z"), List.of(), Map.of());

        try (var ontology = new OntologyService(new OntologyStore(root.resolve("ontology.db")),
                () -> new Snapshot(List.of(a1, a2), List.of(), Map.of("wiki", "current", "memory", "current")))) {
            Entity proj = ontology.saveEntity(null, "project", "SelfAnalyst", "", List.of());
            AtomicInteger llmCalls = new AtomicInteger();
            String startJson = """
                    {"questions":[{"id":"q1","category":"Cluster","prompt":"Classify?","activityIds":["a1","a2"],
                    "options":[{"key":"ok","title":"Accept","description":"d","recommended":true},{"key":"no","title":"Skip","description":"d","recommended":false}]}]}
                    """;
            String proposalJson = """
                    {"newProjects":[],"assignments":[{"activityId":"a1","projectId":"%s"}],
                    "dismissedActivityIds":["a2"],"aliasAdditions":[{"projectId":"%s","alias":"FOAF"}],
                    "newPreferences":["FOAF maps to SelfAnalyst"]}
                    """.formatted(proj.id(), proj.id());
            var clarification = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    return llmCalls.getAndIncrement() == 0 ? startJson : proposalJson;
                }
            }, Lang.chinese());

            server.configureRoutes(new DesktopOntologyController(ontology, clarification)::register);
            server.start();
            base = "http://localhost:" + server.port() + "/desktop/ontology";

            // Authentication required
            assertEquals(401, request("GET", "/workspace", null, false).statusCode());
            assertEquals(401, request("POST", "/clarify/start", "{}", false).statusCode());

            // Workspace returns pending items & llmAvailable=true
            var ws1 = request("GET", "/workspace", null, true);
            assertEquals(200, ws1.statusCode());
            var wsNode = json.readTree(ws1.body());
            assertTrue(wsNode.path("llmAvailable").asBoolean());
            assertEquals(2, wsNode.path("pendingCount").asInt());
            assertEquals(0, wsNode.path("deferredCount").asInt());
            assertEquals(0, wsNode.path("highConfidenceInferredCount").asInt());

            // No saved preferences yet -> apply-rules returns 400
            var noPrefs = request("POST", "/clarify/apply-rules", "{}", true);
            assertEquals(400, noPrefs.statusCode());
            assertEquals("ontology.clarify.noPreferences", json.readTree(noPrefs.body()).path("errorCode").asText());

            // Defer / restore single activity endpoints
            assertEquals(200, request("POST", "/activities/a2/defer", "{\"deferred\":true}", true).statusCode());
            var wsDef = json.readTree(request("GET", "/workspace", null, true).body());
            assertEquals(1, wsDef.path("pendingCount").asInt());
            assertEquals(1, wsDef.path("deferredCount").asInt());
            var restored = request("POST", "/deferred/restore", "{}", true);
            assertEquals(200, restored.statusCode());
            assertEquals(1, json.readTree(restored.body()).path("restoredCount").asInt());
            assertEquals(2, json.readTree(request("GET", "/workspace", null, true).body()).path("pendingCount").asInt());

            // Offline high-confidence inferred preview / confirm endpoints (0 matches when none inferred)
            var infPreview = request("GET", "/inferred/preview", null, true);
            assertEquals(200, infPreview.statusCode());
            assertEquals(0, json.readTree(infPreview.body()).path("totalActivities").asInt());

            // Full clarification flow: start -> answer -> apply
            var started = request("POST", "/clarify/start", "{}", true);
            assertEquals(200, started.statusCode());
            String sessionId = json.readTree(started.body()).path("sessionId").asText();

            var answered = request("POST", "/clarify/" + sessionId + "/answer",
                    json.writeValueAsString(Map.of("questionId", "q1", "optionKey", "ok", "freeText", "")), true);
            assertEquals(200, answered.statusCode());
            assertEquals(2, json.readTree(answered.body()).path("proposal").path("totalActivities").asInt());

            var applied = request("POST", "/clarify/" + sessionId + "/apply", "{}", true);
            assertEquals(200, applied.statusCode());
            String undoToken = json.readTree(applied.body()).path("undoToken").asText();
            String prefId = json.readTree(applied.body()).path("addedPreferences").get(0).path("id").asText();

            var ws2 = json.readTree(request("GET", "/workspace", null, true).body());
            assertEquals(0, ws2.path("pendingCount").asInt());
            assertEquals(1, ws2.path("dismissedCount").asInt());
            assertEquals(1, ws2.path("preferences").size());

            // Single-item restore & assign triggers 409 on stale undo
            assertEquals(200, request("POST", "/activities/a2/dismiss", "{\"dismissed\":false}", true).statusCode());
            assertEquals(409, request("POST", "/clarify/undo", json.writeValueAsString(Map.of("undoToken", undoToken)), true).statusCode());

            // Assign a2 to proj & test apply-rules with saved preference
            assertEquals(200, request("POST", "/activities/a2/assign", json.writeValueAsString(Map.of("projectId", proj.id())), true).statusCode());
            assertEquals(200, request("DELETE", "/preferences/" + prefId, null, true).statusCode());
            assertEquals(0, json.readTree(request("GET", "/workspace", null, true).body()).path("preferences").size());

            // Invalid payload -> 400
            assertEquals(400, request("POST", "/activities/a1/assign", "{bad", true).statusCode());

            // Closed ontology -> 503 without leaking filesystem path
            ontology.close();
            var unavailable = request("GET", "/workspace", null, true);
            assertEquals(503, unavailable.statusCode());
            assertFalse(unavailable.body().contains(root.toString()));
        } finally {
            server.stop();
        }
    }

    @Test void highConfidenceInferredAndApplyRulesEndpointsWorkEndToEnd() throws Exception {
        EventServer server = new EventServer(root.resolve("events-hc"), 0, "ontology-test-token");
        Entity a1 = new Entity("h1", "activity", "SelfAnalyst build fix", "", List.of(), "wiki", "e1",
                Instant.parse("2026-12-25T02:00:00Z"), Instant.parse("2026-12-25T03:00:00Z"), List.of(), Map.of());
        Entity a2 = new Entity("h2", "activity", "Docs cleanup", "", List.of(), "wiki", "e2",
                Instant.parse("2026-12-25T04:00:00Z"), Instant.parse("2026-12-25T05:00:00Z"), List.of(), Map.of());

        try (var ontology = new OntologyService(new OntologyStore(root.resolve("ontology-hc.db")),
                () -> new Snapshot(List.of(a1, a2), List.of(), Map.of("wiki", "current", "memory", "current")))) {
            Entity proj = ontology.saveEntity(null, "project", "SelfAnalyst", "", List.of());
            ontology.applyBatch(new BatchPlan(List.of(), List.of(), List.of(), List.of("Docs go to SelfAnalyst")));

            var clarification = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    return """
                            {"assignments":[{"activityId":"C1","projectId":"P1"}],
                            "dismissedActivityIds":[],"deferredActivityIds":[],
                            "aliasAdditions":[],"matchedRules":["Docs go to SelfAnalyst"]}
                            """;
                }
            }, Lang.chinese());

            server.configureRoutes(new DesktopOntologyController(ontology, clarification)::register);
            server.start();
            base = "http://localhost:" + server.port() + "/desktop/ontology";

            var ws = json.readTree(request("GET", "/workspace", null, true).body());
            assertEquals(1, ws.path("highConfidenceInferredCount").asInt());

            var preview = json.readTree(request("GET", "/inferred/preview", null, true).body());
            assertEquals(1, preview.path("totalActivities").asInt());
            var group0 = preview.path("groups").get(0);
            assertEquals("SelfAnalyst", group0.path("projectName").asText());
            assertEquals(1, group0.path("sampleActivities").size());
            assertEquals("SelfAnalyst build fix", group0.path("sampleActivities").get(0).path("title").asText());
            assertEquals("SelfAnalyst", group0.path("matchedTerms").get(0).asText());
            assertEquals("SelfAnalyst", group0.path("matchedTermByActivityId").path("h1").asText());

            var confirmed = request("POST", "/inferred/confirm", "{}", true);
            assertEquals(200, confirmed.statusCode());
            var confJson = json.readTree(confirmed.body());
            assertEquals(1, confJson.path("assignedCount").asInt());
            String undoHc = confJson.path("undoToken").asText();
            assertFalse(undoHc.isEmpty());

            // Undo restores h1 back to inferred
            assertEquals(200, request("POST", "/clarify/undo", json.writeValueAsString(Map.of("undoToken", undoHc)), true).statusCode());
            assertEquals(1, json.readTree(request("GET", "/workspace", null, true).body()).path("highConfidenceInferredCount").asInt());

            // Confirm permanently so h2 is the only remaining pending item for apply-rules
            assertEquals(200, request("POST", "/inferred/confirm", "{}", true).statusCode());
            var rulesRes = request("POST", "/clarify/apply-rules", "{}", true);
            assertEquals(200, rulesRes.statusCode());
            var rulesJson = json.readTree(rulesRes.body());
            String rulesSessionId = rulesJson.path("sessionId").asText();
            assertEquals(1, rulesJson.path("proposal").path("totalActivities").asInt());
            assertEquals("Docs go to SelfAnalyst", rulesJson.path("proposal").path("matchedRules").get(0).asText());

            var applied = request("POST", "/clarify/" + rulesSessionId + "/apply", "{}", true);
            assertEquals(200, applied.statusCode());
            assertEquals(1, json.readTree(applied.body()).path("assignedCount").asInt());
            assertEquals(0, json.readTree(request("GET", "/workspace", null, true).body()).path("pendingCount").asInt());
        } finally {
            server.stop();
        }
    }

    @Test void clarificationStartAndProposalSerializeDescriptionAndAvailableEvidence() throws Exception {
        EventServer server = new EventServer(root.resolve("events-preview"), 0, "ontology-test-token");
        Entity a1 = new Entity("p-act1", "activity", "泛化活动标题", "具体开发了本体预览接口与线索裁剪", List.of(), "wiki", "e1",
                Instant.parse("2026-12-25T02:00:00Z"), Instant.parse("2026-12-25T03:00:00Z"),
                List.of(
                        new Evidence("wiki:1/f1", "VS Code — OntologyClarificationService.java", true),
                        new Evidence("wiki:1/f2", "Hidden unavailable clue", false)
                ), Map.of());
        Entity a2 = new Entity("p-act2", "activity", "闲聊", "午休闲聊", List.of(), "wiki", "e2",
                Instant.parse("2026-12-25T04:00:00Z"), Instant.parse("2026-12-25T05:00:00Z"),
                List.of(new Evidence("wiki:2/f1", "WeChat — 群聊", true)), Map.of());
        Entity a3 = new Entity("p-act3", "activity", "调研", "新方案待定", List.of(), "wiki", "e3",
                Instant.parse("2026-12-25T06:00:00Z"), Instant.parse("2026-12-25T07:00:00Z"),
                List.of(new Evidence("wiki:3/f1", "Chrome — 架构对比", true)), Map.of());

        try (var ontology = new OntologyService(new OntologyStore(root.resolve("ontology-preview.db")),
                () -> new Snapshot(List.of(a1, a2, a3), List.of(), Map.of("wiki", "current", "memory", "current")))) {
            Entity proj = ontology.saveEntity(null, "project", "SelfAnalyst", "", List.of());
            AtomicInteger calls = new AtomicInteger();
            var clarification = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    if (calls.getAndIncrement() == 0) {
                        return """
                                {"questions":[{"id":"q1","category":"Work","prompt":"归类？","activityIds":["p-act1","p-act2","p-act3"],
                                "options":[{"key":"ok","title":"应用","description":"d","recommended":true},
                                {"key":"no","title":"跳过","description":"d","recommended":false}]}]}
                                """;
                    }
                    return """
                            {"newProjects":[],"assignments":[{"activityId":"p-act1","projectId":"%s"}],
                            "dismissedActivityIds":["p-act2"],"deferredActivityIds":["p-act3"],
                            "aliasAdditions":[],"newPreferences":[]}
                            """.formatted(proj.id());
                }
            }, Lang.chinese());

            server.configureRoutes(new DesktopOntologyController(ontology, clarification)::register);
            server.start();
            base = "http://localhost:" + server.port() + "/desktop/ontology";

            var started = request("POST", "/clarify/start", "{}", true);
            assertEquals(200, started.statusCode());
            var startJson = json.readTree(started.body());
            String sessionId = startJson.path("sessionId").asText();
            var qAct0 = startJson.path("questions").get(0).path("activities").get(0);
            assertEquals("具体开发了本体预览接口与线索裁剪", qAct0.path("description").asText());
            assertEquals(1, qAct0.path("evidence").size());
            assertEquals("VS Code — OntologyClarificationService.java", qAct0.path("evidence").get(0).asText());

            var answered = request("POST", "/clarify/" + sessionId + "/answer",
                    json.writeValueAsString(Map.of("questionId", "q1", "optionKey", "ok", "freeText", "")), true);
            assertEquals(200, answered.statusCode());
            var proposal = json.readTree(answered.body()).path("proposal");
            var groupAct = proposal.path("projectGroups").get(0).path("activities").get(0);
            assertEquals("具体开发了本体预览接口与线索裁剪", groupAct.path("description").asText());
            assertEquals(1, groupAct.path("evidence").size());
            assertEquals("VS Code — OntologyClarificationService.java", groupAct.path("evidence").get(0).asText());

            var dismissedAct = proposal.path("dismissedActivities").get(0);
            assertEquals("午休闲聊", dismissedAct.path("description").asText());
            assertEquals("WeChat — 群聊", dismissedAct.path("evidence").get(0).asText());

            var deferredAct = proposal.path("deferredActivities").get(0);
            assertEquals("新方案待定", deferredAct.path("description").asText());
            assertEquals("Chrome — 架构对比", deferredAct.path("evidence").get(0).asText());
        } finally {
            server.stop();
        }
    }
}
