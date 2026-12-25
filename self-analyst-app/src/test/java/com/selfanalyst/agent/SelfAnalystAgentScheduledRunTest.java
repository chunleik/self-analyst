package com.selfanalyst.agent;

import com.selfanalyst.agent.AgentIntegrationGateway.ScheduledToolGrant;
import com.selfanalyst.config.Config;
import com.selfanalyst.usage.UsageMeter;
import io.agentscope.core.tool.AgentTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class SelfAnalystAgentScheduledRunTest {

    @TempDir Path root;

    @Test
    void returnsLlmUnavailableWhenUnconfiguredAndBusyWhenGateHeld() throws Exception {
        Config config = Config.testDefaults(root);
        try (SelfAnalystAgent agent = new SelfAnalystAgent(config)) {
            var req = new SelfAnalystAgent.ScheduledRunRequest(
                    "task1", "run1", "总结今日A股", List.of(),
                    Duration.ofSeconds(10), new AtomicBoolean(), null);
            var unconfigured = agent.executeScheduledRun(req, null);
            assertEquals(SelfAnalystAgent.ScheduledOutcomeKind.SKIPPED_LLM_UNAVAILABLE, unconfigured.kind());

            // Hold the exclusive chat gate and verify scheduled run yields immediately with BUSY
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Thread holder = new Thread(() -> agent.runExclusiveChat(() -> reactor.core.publisher.Mono.fromCallable(() -> {
                entered.countDown();
                release.await(5, TimeUnit.SECONDS);
                return "ok";
            })).block());
            holder.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            try {
                var busy = agent.executeScheduledRun(req, null);
                assertEquals(SelfAnalystAgent.ScheduledOutcomeKind.BUSY, busy.kind());
            } finally {
                release.countDown();
                holder.join(5000);
            }
        }
    }

    @Test
    void returnsSkippedAuthRevokedWhenMcpGrantIsRejected() throws Exception {
        Config config = configuredLlm(root.resolve("auth-revoked"), false);
        try (SelfAnalystAgent agent = new SelfAnalystAgent(config)) {
            agent.setIntegrationGateway(new AgentIntegrationGateway() {
                @Override public List<AgentTool> snapshot(TurnContext turn) { return List.of(); }
                @Override public List<AgentTool> snapshotScheduled(TurnContext turn, List<ScheduledToolGrant> grants) {
                    throw new SecurityException("scheduled_mcp_revoked");
                }
                @Override public void approveNative(TurnContext turn, String toolName, Map<String, Object> arguments) {}
            });
            var grant = new ScheduledToolGrant("search", "web_search", "stale-digest", 1L, 4);
            var req = new SelfAnalystAgent.ScheduledRunRequest(
                    "task1", "run2", "总结今日A股", List.of(grant),
                    Duration.ofSeconds(10), new AtomicBoolean(), null);
            var outcome = agent.executeScheduledRun(req, null);
            assertEquals(SelfAnalystAgent.ScheduledOutcomeKind.SKIPPED_AUTH_REVOKED, outcome.kind());
            assertEquals("scheduled_mcp_revoked", outcome.errorCode());
        }
    }

    @Test
    void returnsSkippedBudgetWhenDailyBudgetBlocked() throws Exception {
        Config config = configuredLlm(root.resolve("budget-blocked"), true);
        UsageMeter meter = new UsageMeter(config, config.memoryDir());
        meter.record(UsageMeter.Category.AGENT, 100, 100);
        try (SelfAnalystAgent agent = new SelfAnalystAgent(config, null, null, null, null, meter)) {
            var req = new SelfAnalystAgent.ScheduledRunRequest(
                    "task1", "run3", "总结今日A股", List.of(),
                    Duration.ofSeconds(10), new AtomicBoolean(), null);
            var outcome = agent.executeScheduledRun(req, null);
            assertEquals(SelfAnalystAgent.ScheduledOutcomeKind.SKIPPED_BUDGET, outcome.kind());
        }
    }

    private static Config configuredLlm(Path dir, boolean tightBudget) throws Exception {
        Path cfgDir = dir.resolve("config");
        Path memDir = dir.resolve("memory");
        java.nio.file.Files.createDirectories(cfgDir);
        java.nio.file.Files.createDirectories(memDir);
        String toml = """
                [llm]
                api-key = "sk-synthetic-test-key"
                base-url = "http://127.0.0.1:1/v1"
                model = "gpt-test"
                %s
                [memory]
                dir = "%s"
                """.formatted(
                tightBudget ? "[llm.budget]\ndailyTokens = 10\nmode = \"block\"\n" : "",
                memDir.toAbsolutePath().toString().replace("\\", "/"));
        java.nio.file.Files.writeString(cfgDir.resolve("config.toml"), toml);
        return Config.load(cfgDir);
    }
}
