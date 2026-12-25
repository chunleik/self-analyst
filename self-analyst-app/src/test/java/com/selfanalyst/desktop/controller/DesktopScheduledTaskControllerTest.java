package com.selfanalyst.desktop.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.agent.AgentIntegrationGateway;
import com.selfanalyst.desktop.store.ChatSessionStore;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalAction;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.TaskStatus;
import com.selfanalyst.scheduler.ScheduledTaskService;
import com.selfanalyst.scheduler.ScheduledTaskStore;
import io.agentscope.core.tool.AgentTool;
import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DesktopScheduledTaskControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Test
    void enforcesManagedAuthBodyLimitCrudConfirmAndPagination(@TempDir Path root) throws Exception {
        AgentIntegrationGateway gateway = new AgentIntegrationGateway() {
            @Override public List<AgentTool> snapshot(TurnContext turn) { return List.of(); }
            @Override public void approveNative(TurnContext turn, String toolName, Map<String, Object> arguments) {}
            @Override public List<PreAuthorizableTool> preAuthorizableMcpTools() {
                return List.of(new PreAuthorizableTool("search", "web_search", "Web search", "digest-ok", 7L));
            }
            @Override public boolean validateScheduledGrants(List<ScheduledToolGrant> grants) {
                return grants.stream().allMatch(g ->
                        "search".equals(g.sourceId()) && "web_search".equals(g.toolName())
                                && "digest-ok".equals(g.definitionDigest()) && g.approvedConfigRevision() == 7L);
            }
        };

        try (var chatStore = new ChatSessionStore(root);
             var taskStore = new ScheduledTaskStore(root);
             var service = new ScheduledTaskService(taskStore, chatStore, null, gateway)) {
            var session = chatStore.create(new ChatSessionStore.CreateRequest());
            var controller = new DesktopScheduledTaskController(service);
            Javalin app = Javalin.create(cfg -> {
                cfg.routes.before("/desktop/*", ctx -> {
                    if ("ok-token".equals(ctx.header("X-Test-Managed"))) {
                        ctx.attribute("selfanalyst.managedDesktop", Boolean.TRUE);
                    }
                    ctx.attribute("selfanalyst.language", com.selfanalyst.i18n.Lang.chinese());
                });
                controller.register(cfg.routes);
            }).start(0);
            try {
                String base = "http://127.0.0.1:" + app.port() + "/desktop/scheduled-tasks";

                // 1. Unmanaged request -> 403
                var unauth = HTTP.send(HttpRequest.newBuilder(URI.create(base)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(403, unauth.statusCode());

                // 2. Managed GET returns availableMcpTools
                var listResp = send("GET", base, null);
                assertEquals(200, listResp.statusCode());
                JsonNode listJson = MAPPER.readTree(listResp.body());
                assertEquals(1, listJson.path("availableMcpTools").size());
                assertEquals("web_search", listJson.path("availableMcpTools").get(0).path("toolName").asText());

                // 3. Body > 64 KiB -> 413
                String huge = "{\"name\":\"x\",\"prompt\":\"" + "a".repeat(70_000) + "\"}";
                var tooBig = send("POST", base, huge);
                assertEquals(413, tooBig.statusCode());

                // 4. Create via UI POST -> 201
                String createBody = """
                        {
                          "name": "每日A股收盘总结",
                          "prompt": "总结今日A股信息",
                          "enabled": true,
                          "scheduleKind": "weekdays",
                          "scheduleSpec": {"hour": 15, "minute": 5},
                          "timezone": "Asia/Shanghai",
                          "misfirePolicy": "catch_up_once",
                          "deliveryMode": "bound_session",
                          "targetSessionId": "%s",
                          "allowedMcpTools": [{
                            "sourceId": "search",
                            "toolName": "web_search",
                            "definitionDigest": "digest-ok",
                            "approvedConfigRevision": 7,
                            "maxCallsPerRun": 6
                          }]
                        }
                        """.formatted(session.id);
                var createdResp = send("POST", base, createBody);
                assertEquals(201, createdResp.statusCode());
                String taskId = MAPPER.readTree(createdResp.body()).path("task").path("id").asText();
                assertFalse(taskId.isBlank());

                // 5. Draft confirm with stale MCP grant -> 409, valid grant -> 200
                var spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
                var draft = taskStore.createTask("Draft", "p", TaskStatus.DRAFT,
                        ScheduleKind.WEEKDAYS, spec, "Asia/Shanghai", MisfirePolicy.CATCH_UP_ONCE, 120,
                        DeliveryMode.BOUND_SESSION, session.id, session.id, "a".repeat(12), List.of(), null, Instant.now());
                var badConfirm = send("POST", base + "/" + draft.id() + "/confirm", """
                        {"allowedMcpTools":[{"sourceId":"search","toolName":"web_search","definitionDigest":"stale","approvedConfigRevision":7,"maxCallsPerRun":4}]}
                        """);
                assertEquals(409, badConfirm.statusCode());
                var goodConfirm = send("POST", base + "/" + draft.id() + "/confirm", """
                        {"allowedMcpTools":[{"sourceId":"search","toolName":"web_search","definitionDigest":"digest-ok","approvedConfigRevision":7,"maxCallsPerRun":4}]}
                        """);
                assertEquals(200, goodConfirm.statusCode());
                assertEquals("ENABLED", MAPPER.readTree(goodConfirm.body()).path("task").path("status").asText());

                // 6. Runs pagination & proposal confirm/cancel flow
                var runsResp = send("GET", base + "/" + taskId + "/runs?limit=10&offset=0", null);
                assertEquals(200, runsResp.statusCode());
                assertEquals(0, MAPPER.readTree(runsResp.body()).path("runs").size());

                // Create UPDATE proposal, confirm with edits -> task updated & proposal APPLIED
                var updPayload = MAPPER.createObjectNode()
                        .put("name", "每日A股收盘总结V2")
                        .put("status", "PAUSED")
                        .put("scheduleKind", "daily")
                        .put("timezone", "Asia/Shanghai");
                updPayload.set("scheduleSpec", MAPPER.createObjectNode().put("hour", 16).put("minute", 0));
                var updProposal = taskStore.createProposal(
                        ProposalAction.UPDATE, taskId, session.id, "b".repeat(12), updPayload, Instant.now());

                var listWithProp = MAPPER.readTree(send("GET", base, null).body());
                assertEquals(1, listWithProp.path("proposals").size());

                var confirmUpd = send("POST", base + "/proposals/" + updProposal.id() + "/confirm", """
                        {"name":"每日A股收盘总结最终版","status":"ENABLED"}
                        """);
                assertEquals(200, confirmUpd.statusCode());
                assertEquals("每日A股收盘总结最终版", MAPPER.readTree(confirmUpd.body()).path("task").path("name").asText());
                assertEquals("ENABLED", MAPPER.readTree(confirmUpd.body()).path("task").path("status").asText());
                // Re-confirming APPLIED proposal -> 409
                assertEquals(409, send("POST", base + "/proposals/" + updProposal.id() + "/confirm", "{}").statusCode());

                // Cancel a pending proposal -> 200
                var cancelTarget = taskStore.createProposal(
                        ProposalAction.DELETE, taskId, session.id, "c".repeat(12),
                        MAPPER.createObjectNode().put("name", "每日A股收盘总结最终版"), Instant.now());
                assertEquals(200, send("DELETE", base + "/proposals/" + cancelTarget.id(), null).statusCode());
                assertEquals(404, send("DELETE", base + "/proposals/" + cancelTarget.id(), null).statusCode());

                // Confirm a DELETE proposal -> deletes task & returns 200
                var delProposal = taskStore.createProposal(
                        ProposalAction.DELETE, taskId, session.id, "d".repeat(12),
                        MAPPER.createObjectNode().put("name", "每日A股收盘总结最终版"), Instant.now());
                var confirmDel = send("POST", base + "/proposals/" + delProposal.id() + "/confirm", "{}");
                assertEquals(200, confirmDel.statusCode());
                assertTrue(taskStore.getTask(taskId).isEmpty());
                assertEquals(404, send("DELETE", base + "/" + taskId, null).statusCode());
            } finally {
                app.stop();
            }
        }
    }

    private static HttpResponse<String> send(String method, String url, String jsonBody) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .header("X-Test-Managed", "ok-token");
        if (jsonBody != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
