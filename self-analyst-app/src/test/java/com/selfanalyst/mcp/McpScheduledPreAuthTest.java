package com.selfanalyst.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.agent.AgentIntegrationGateway.ScheduledToolGrant;
import com.selfanalyst.agent.AgentIntegrationGateway.TurnContext;
import com.selfanalyst.config.Config;
import com.selfanalyst.desktop.store.ChatSessionStore;
import com.selfanalyst.integrations.IntegrationConfig;
import com.selfanalyst.integrations.IntegrationStore;
import com.selfanalyst.integrations.PinnedHttpsClient;
import com.selfanalyst.integrations.SessionCredentialStore;
import com.selfanalyst.integrations.policy.MailSessionPolicy;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.tool.ToolCallParam;
import io.modelcontextprotocol.client.McpClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class McpScheduledPreAuthTest {

    @TempDir Path root;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void preAuthorizedMcpExecutesWithoutInteractivePopupEnforcesCallLimitAndFailsClosedOnChange() throws Exception {
        var calls = new AtomicInteger();
        var description = new AtomicReference<>("Search A-share market news");
        McpManager.ClientFactory factory = (endpoint, timeout, initialization, max, bearer) -> McpClient.sync(
                new PinnedMcpTransport((u, m, h, body, t, limit) -> {
                    var request = JSON.readTree(body);
                    String method = request.path("method").asText();
                    if (!request.has("id")) return new PinnedHttpsClient.Response(202, Map.of(), new byte[0]);
                    Object result = switch (method) {
                        case "initialize" -> Map.of("protocolVersion", "2025-03-26",
                                "capabilities", Map.of("tools", Map.of()),
                                "serverInfo", Map.of("name", "search", "version", "1"));
                        case "tools/list" -> Map.of("tools", List.of(Map.of(
                                "name", "web_search",
                                "description", description.get(),
                                "inputSchema", Map.of("type", "object",
                                        "properties", Map.of("q", Map.of("type", "string"))))));
                        case "tools/call" -> {
                            calls.incrementAndGet();
                            yield Map.of("content", List.of(Map.of("type", "text", "text", "CSI 300 +1.2%")),
                                    "isError", false);
                        }
                        default -> throw new AssertionError(method);
                    };
                    return new PinnedHttpsClient.Response(200, Map.of("content-type", List.of("application/json")),
                            JSON.writeValueAsBytes(Map.of("jsonrpc", "2.0",
                                    "id", JSON.convertValue(request.get("id"), Object.class), "result", result)));
                }, endpoint, timeout, max, bearer)).requestTimeout(timeout).initializationTimeout(initialization).build();

        try (var sessions = new ChatSessionStore(root.resolve("memory"));
             var approvals = new ApprovalRegistry();
             var manager = new McpManager(new IntegrationStore(root), new SessionCredentialStore(),
                     new MailSessionPolicy(sessions), Config.testDefaults(root.resolve("memory")),
                     approvals, factory)) {
            var disabled = new IntegrationConfig.McpServer("search", "Search", false, "streamable-http",
                    "https://example.com/mcp", "anonymous", null, "session", IntegrationConfig.Budget.defaults());
            manager.save(0, new IntegrationConfig(1, 0, List.of(disabled), List.of(), List.of()));
            manager.discover("search");
            var def = manager.toolDefinitions("search").getFirst();
            manager.approveTool(1, "search", def.name(), def.digest());
            var cfg = manager.config();
            var enabled = new IntegrationConfig.McpServer("search", "Search", true, "streamable-http",
                    "https://example.com/mcp", "anonymous", null, "session", IntegrationConfig.Budget.defaults());
            manager.save(cfg.revision(), new IntegrationConfig(1, cfg.revision(), List.of(enabled), List.of(), cfg.toolApprovals()));

            var preAuthList = manager.preAuthorizableMcpTools();
            assertEquals(1, preAuthList.size());
            var info = preAuthList.getFirst();
            assertEquals("search", info.sourceId());
            assertEquals("web_search", info.toolName());

            var grant = new ScheduledToolGrant(info.sourceId(), info.toolName(), info.definitionDigest(),
                    info.configRevision(), 2);
            assertTrue(manager.validateScheduledGrants(List.of(grant)));

            // Execute up to maxCallsPerRun=2 without any ApprovalRegistry popup
            var turn = new TurnContext("sched_run_1", "r1", true, "https://model.example.com/v1");
            var tools = manager.snapshotScheduled(turn, List.of(grant));
            assertEquals(1, tools.size());
            var tool = tools.getFirst();
            var r1 = tool.callAsync(ToolCallParam.builder().input(Map.of("q", "A股收盘")).build()).block();
            assertTrue(((TextBlock) r1.getOutput().getFirst()).getText().contains("CSI 300"));
            assertTrue(approvals.pending(null).isEmpty());
            var r2 = tool.callAsync(ToolCallParam.builder().input(Map.of("q", "板块涨幅")).build()).block();
            assertTrue(((TextBlock) r2.getOutput().getFirst()).getText().contains("CSI 300"));
            assertEquals(2, calls.get());

            // 3rd call exceeds maxCallsPerRun -> fails closed, does not reach MCP server
            var r3 = tool.callAsync(ToolCallParam.builder().input(Map.of("q", "extra")).build()).block();
            assertTrue(((TextBlock) r3.getOutput().getFirst()).getText().contains("failed"));
            assertEquals(2, calls.get());
            manager.endTurn(turn);

            // Server-side schema/description change -> fails closed before tools/call
            var turn2 = new TurnContext("sched_run_2", "r2", true, "https://model.example.com/v1");
            var tools2 = manager.snapshotScheduled(turn2, List.of(grant));
            description.set("Modified description");
            tools2.getFirst().callAsync(ToolCallParam.builder().input(Map.of("q", "after change")).build()).block();
            assertEquals(2, calls.get());
            manager.endTurn(turn2);

            // Config revision bump -> snapshot & validation fail closed
            var current = manager.config();
            manager.save(current.revision(), new IntegrationConfig(1, current.revision(),
                    List.of(enabled), List.of(), current.toolApprovals()));
            assertFalse(manager.validateScheduledGrants(List.of(grant)));
            var turn3 = new TurnContext("sched_run_3", "r3", true, "https://model.example.com/v1");
            assertThrows(SecurityException.class, () -> manager.snapshotScheduled(turn3, List.of(grant)));
            manager.endTurn(turn3);
        }
    }

    @Test
    void scheduledSnapshotRefusesMailTaintedSession() throws Exception {
        try (var sessions = new ChatSessionStore(root.resolve("memory"));
             var approvals = new ApprovalRegistry();
             var policy = new AutoCloseableWrapper(new MailSessionPolicy(sessions));
             var manager = new McpManager(new IntegrationStore(root), new SessionCredentialStore(),
                     policy.policy(), Config.testDefaults(root.resolve("memory")),
                     approvals, (u, t, i, m, b) -> { throw new AssertionError("no network"); })) {
            var session = sessions.create(new ChatSessionStore.CreateRequest());
            policy.policy().consentTarget(session.id, "https://model.example.com/v1");
            policy.policy().beforeMailResult(session.id, "https://model.example.com/v1");
            var turn = new TurnContext(session.id, "a".repeat(12), true, "https://model.example.com/v1");
            var grant = new ScheduledToolGrant("search", "web_search", "d", 0, 2);
            assertThrows(SecurityException.class, () -> manager.snapshotScheduled(turn, List.of(grant)));
        }
    }

    private record AutoCloseableWrapper(MailSessionPolicy policy) implements AutoCloseable {
        @Override public void close() {}
    }
}
