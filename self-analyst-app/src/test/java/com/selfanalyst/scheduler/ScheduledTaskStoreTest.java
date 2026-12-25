package com.selfanalyst.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.selfanalyst.agent.AgentIntegrationGateway.ScheduledToolGrant;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalAction;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.RunStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTask;
import com.selfanalyst.scheduler.ScheduledTaskModels.TaskStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.TriggerType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScheduledTaskStoreTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void crudPersistenceRestartRecoveryAndIdempotentSlots(@TempDir Path tempDir) {
        ObjectNode spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
        Instant t0 = Instant.parse("2026-12-24T06:00:00Z");
        Instant slot = Instant.parse("2026-12-24T07:05:00Z");
        Instant nextSlot = Instant.parse("2026-12-25T07:05:00Z");
        var grant = new ScheduledToolGrant("search-mcp", "web_search", "digest-1", 3L, 5);

        String taskId;
        String runId;
        try (ScheduledTaskStore store = new ScheduledTaskStore(tempDir)) {
            ScheduledTask created = store.createTask(
                    "每日A股收盘总结", "总结今日A股行情", TaskStatus.ENABLED,
                    ScheduleKind.WEEKDAYS, spec, "Asia/Shanghai",
                    MisfirePolicy.CATCH_UP_ONCE, 120,
                    DeliveryMode.BOUND_SESSION, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "bbbbbbbbbbbb",
                    List.of(grant), slot, t0);
            taskId = created.id();
            assertEquals(1, store.listTasks().size());
            assertEquals(1, store.listEnabledDueTasks(slot).size());
            assertEquals(List.of(grant), created.allowedMcpTools());

            // Begin run for slot -> succeeds once; duplicate slot is rejected idempotently
            var run = store.tryBeginRun(taskId, slot, TriggerType.SCHEDULED, nextSlot, slot.plusSeconds(2));
            assertTrue(run.isPresent());
            runId = run.get().id();
            assertTrue(store.tryBeginRun(taskId, slot, TriggerType.SCHEDULED, nextSlot, slot.plusSeconds(5)).isEmpty());

            // Manual run does not collide with scheduled slot
            var manual = store.tryBeginRun(taskId, null, TriggerType.MANUAL, null, slot.plusSeconds(10));
            assertTrue(manual.isPresent());
            store.finishRun(manual.get().id(), taskId, RunStatus.SUCCEEDED,
                    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "111111111111", "222222222222",
                    null, null, slot.plusSeconds(20), false);
        }

        // Reopen store and verify recovery of the still-RUNNING scheduled run
        try (ScheduledTaskStore reopened = new ScheduledTaskStore(tempDir)) {
            int recovered = reopened.recoverInterruptedRuns(slot.plusSeconds(60));
            assertEquals(1, recovered);
            var runs = reopened.listRuns(taskId, 10, 0);
            assertEquals(2, runs.size());
            var recoveredRun = runs.stream().filter(r -> r.id().equals(runId)).findFirst().orElseThrow();
            assertEquals(RunStatus.FAILED, recoveredRun.status());
            assertEquals("interrupted_by_restart", recoveredRun.errorCode());
        }
    }

    @Test
    void enforcesTaskCountBoundsAndRunHistoryPruning(@TempDir Path tempDir) {
        ObjectNode spec = MAPPER.createObjectNode().put("hour", 9).put("minute", 0);
        Instant now = Instant.parse("2026-12-24T01:00:00Z");
        try (ScheduledTaskStore store = new ScheduledTaskStore(tempDir)) {
            assertThrows(IllegalArgumentException.class, () -> store.createTask(
                    "x".repeat(ScheduledTaskStore.MAX_NAME_CODEPOINTS + 1), "prompt", TaskStatus.DRAFT,
                    ScheduleKind.DAILY, spec, "Asia/Shanghai", MisfirePolicy.CATCH_UP_ONCE, 120,
                    DeliveryMode.BOUND_SESSION, null, null, null, List.of(), null, now));

            ScheduledTask first = null;
            for (int i = 0; i < ScheduledTaskStore.MAX_TASKS; i++) {
                ScheduledTask t = store.createTask(
                        "Task " + i, "Prompt " + i, TaskStatus.PAUSED,
                        ScheduleKind.DAILY, spec, "Asia/Shanghai", MisfirePolicy.SKIP, 120,
                        DeliveryMode.NEW_SESSION_PER_RUN, null, null, null, List.of(), null, now.plusSeconds(i));
                if (first == null) first = t;
            }
            assertThrows(IllegalArgumentException.class, () -> store.createTask(
                    "Overflow", "Prompt", TaskStatus.PAUSED,
                    ScheduleKind.DAILY, spec, "Asia/Shanghai", MisfirePolicy.SKIP, 120,
                    DeliveryMode.NEW_SESSION_PER_RUN, null, null, null, List.of(), null, now));

            for (int i = 0; i < ScheduledTaskStore.MAX_RUNS_PER_TASK + 15; i++) {
                var run = store.tryBeginRun(first.id(), null, TriggerType.MANUAL, null, now.plusSeconds(i)).orElseThrow();
                store.finishRun(run.id(), first.id(), RunStatus.SUCCEEDED, null, null, null, null, null,
                        now.plusSeconds(i + 1), false);
            }
            assertEquals(ScheduledTaskStore.MAX_RUNS_PER_TASK, store.listRuns(first.id(), 200, 0).size());
        }
    }

    @Test
    void pauseAndUnbindSessionPausesBoundEnabledTasks(@TempDir Path tempDir) {
        ObjectNode spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
        Instant now = Instant.parse("2026-12-24T01:00:00Z");
        String sessionId = "1234567890abcdef1234567890abcdef";
        try (ScheduledTaskStore store = new ScheduledTaskStore(tempDir)) {
            ScheduledTask enabled = store.createTask(
                    "Bound Enabled", "p", TaskStatus.ENABLED, ScheduleKind.DAILY, spec, "Asia/Shanghai",
                    MisfirePolicy.CATCH_UP_ONCE, 120, DeliveryMode.BOUND_SESSION, sessionId, null, null,
                    List.of(), now.plusSeconds(3600), now);
            int affected = store.pauseAndUnbindSession(sessionId, now.plusSeconds(10));
            assertEquals(1, affected);
            ScheduledTask reloaded = store.getTask(enabled.id()).orElseThrow();
            assertEquals(TaskStatus.PAUSED, reloaded.status());
            assertNull(reloaded.targetSessionId());
            assertNull(reloaded.nextRunAt());
            assertEquals("target_session_deleted", reloaded.lastErrorCode());
        }
    }

    @Test
    void rejectsCorruptDatabaseWithoutOverwriting(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("scheduled-tasks.db");
        byte[] garbage = "not a sqlite database".getBytes(StandardCharsets.UTF_8);
        Files.write(db, garbage);
        assertThrows(IllegalStateException.class, () -> new ScheduledTaskStore(tempDir));
        assertArrayEquals(garbage, Files.readAllBytes(db));
    }

    @Test
    void migratesSchemaV1ToV2AndManagesBoundedProposals(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("scheduled-tasks.db");
        Instant now = Instant.parse("2026-12-24T06:00:00Z");
        // Seed a realistic schema v1 database
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE scheduled_tasks (
                        id TEXT PRIMARY KEY,
                        name TEXT NOT NULL,
                        prompt TEXT NOT NULL,
                        status TEXT NOT NULL,
                        schedule_kind TEXT NOT NULL,
                        schedule_spec_json TEXT NOT NULL,
                        timezone TEXT NOT NULL,
                        misfire_policy TEXT NOT NULL,
                        misfire_window_minutes INTEGER NOT NULL,
                        delivery_mode TEXT NOT NULL,
                        target_session_id TEXT,
                        source_session_id TEXT,
                        source_turn_id TEXT,
                        allowed_mcp_tools_json TEXT NOT NULL,
                        next_run_at TEXT,
                        last_run_at TEXT,
                        last_run_status TEXT,
                        last_error_code TEXT,
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE scheduled_task_runs (
                        id TEXT PRIMARY KEY,
                        task_id TEXT NOT NULL REFERENCES scheduled_tasks(id) ON DELETE CASCADE,
                        scheduled_for TEXT,
                        trigger_type TEXT NOT NULL,
                        status TEXT NOT NULL,
                        result_session_id TEXT,
                        result_user_msg_id TEXT,
                        result_assistant_msg_id TEXT,
                        error_code TEXT,
                        error_message TEXT,
                        started_at TEXT NOT NULL,
                        finished_at TEXT
                    )
                    """);
            stmt.execute("""
                    INSERT INTO scheduled_tasks VALUES (
                        '1111111111111111', '旧任务', '旧提示词', 'ENABLED', 'weekdays',
                        '{"hour":15,"minute":10}', 'Asia/Shanghai', 'catch_up_once', 120,
                        'bound_session', 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', null, null,
                        '[]', '2026-12-25T07:10:00Z', null, null, null,
                        '2026-12-24T06:00:00Z', '2026-12-24T06:00:00Z'
                    )
                    """);
            stmt.execute("PRAGMA user_version = 1");
        }

        try (ScheduledTaskStore store = new ScheduledTaskStore(tempDir)) {
            assertEquals(1, store.listTasks().size());
            assertEquals("旧任务", store.listTasks().get(0).name());

            var payload = MAPPER.createObjectNode().put("name", "新任务名称").put("status", "PAUSED");
            var created = store.createProposal(
                    ProposalAction.UPDATE, "1111111111111111",
                    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "bbbbbbbbbbbb", payload, now);
            assertEquals(ProposalStatus.PENDING, created.status());
            assertEquals(1, store.listProposals().size());

            var applied = store.updateProposalStatus(
                    created.id(), ProposalStatus.APPLIED,
                    MAPPER.createObjectNode().put("name", "新任务名称"), now.plusSeconds(10)).orElseThrow();
            assertEquals(ProposalStatus.APPLIED, applied.status());
            assertFalse(store.deleteProposal(created.id())); // only PENDING can be deleted

            var pending = store.createProposal(
                    ProposalAction.DELETE, "1111111111111111",
                    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "cccccccccccc", payload, now.plusSeconds(20));
            assertTrue(store.deleteProposal(pending.id()));
            assertTrue(store.getProposal(pending.id()).isEmpty());
        }
    }
}
