package com.selfanalyst.scheduler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScheduledTaskToolsTest {

    @Test
    void proposeCreatesDraftOnlyAndListReturnsReadOnlySummary(@TempDir Path tempDir) {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-24T06:00:00Z"), ZoneId.of("Asia/Shanghai"));
        try (ScheduledTaskStore store = new ScheduledTaskStore(tempDir)) {
            ScheduledTaskTools tools = new ScheduledTaskTools(store, fixed);
            var execution = new ScheduledTaskExecution("a".repeat(32), "b".repeat(12), true);

            Map<String, Object> created = tools.proposeScheduledTask(
                    "每日A股收盘总结",
                    "请搜索并总结今日A股收盘信息；若今日休市，简短说明休市即可。",
                    "weekdays",
                    "{\"hour\":15,\"minute\":5}",
                    "Asia/Shanghai",
                    "bound_session",
                    "catch_up_once",
                    execution).block();

            assertNotNull(created);
            assertEquals("DRAFT", created.get("status"));
            assertEquals(true, created.get("requiresUserConfirmation"));

            var persisted = store.getTask((String) created.get("id")).orElseThrow();
            assertEquals(ScheduledTaskModels.TaskStatus.DRAFT, persisted.status());
            assertEquals("a".repeat(32), persisted.sourceSessionId());
            assertEquals("b".repeat(12), persisted.sourceTurnId());
            assertEquals("a".repeat(32), persisted.targetSessionId());
            assertTrue(persisted.allowedMcpTools().isEmpty());

            Map<String, Object> listed = tools.listScheduledTasks().block();
            assertNotNull(listed);
            assertEquals(1, listed.get("total"));
            assertEquals(1, ((List<?>) listed.get("tasks")).size());
        }
    }

    @Test
    void proposeRejectsMissingOrUnmanagedExecutionContext(@TempDir Path tempDir) {
        try (ScheduledTaskStore store = new ScheduledTaskStore(tempDir)) {
            ScheduledTaskTools tools = new ScheduledTaskTools(store);
            assertThrows(IllegalArgumentException.class, () -> tools.proposeScheduledTask(
                    "Test", "Prompt", "daily", "{\"hour\":9,\"minute\":0}",
                    "Asia/Shanghai", null, null, null).block());
            assertThrows(IllegalArgumentException.class, () -> tools.proposeScheduledTask(
                    "Test", "Prompt", "daily", "{\"hour\":9,\"minute\":0}",
                    "Asia/Shanghai", null, null,
                    new ScheduledTaskExecution("a".repeat(32), "b".repeat(12), false)).block());
            assertTrue(store.listTasks().isEmpty());
        }
    }

    @Test
    void proposeUpdateAndDeleteCreatePendingProposalsWithoutMutatingTask(@TempDir Path tempDir) {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-24T06:00:00Z"), ZoneId.of("Asia/Shanghai"));
        try (ScheduledTaskStore store = new ScheduledTaskStore(tempDir)) {
            var spec = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("hour", 15).put("minute", 5);
            var existing = store.createTask(
                    "每日A股收盘总结", "旧提示词", ScheduledTaskModels.TaskStatus.ENABLED,
                    ScheduledTaskModels.ScheduleKind.WEEKDAYS, spec, "Asia/Shanghai",
                    ScheduledTaskModels.MisfirePolicy.CATCH_UP_ONCE, 120,
                    ScheduledTaskModels.DeliveryMode.BOUND_SESSION, "a".repeat(32),
                    "a".repeat(32), "1".repeat(12), List.of(),
                    Instant.parse("2026-12-25T07:05:00Z"), fixed.instant());

            ScheduledTaskTools tools = new ScheduledTaskTools(store, fixed);
            var execution = new ScheduledTaskExecution("a".repeat(32), "2".repeat(12), true);

            Map<String, Object> upd = tools.proposeScheduledTaskUpdate(
                    existing.id(), null, "新提示词", "PAUSED", "daily", "{\"hour\":16,\"minute\":0}",
                    null, null, null, execution).block();
            assertNotNull(upd);
            assertEquals("update", upd.get("action"));
            assertEquals("PENDING", upd.get("status"));
            assertEquals(true, upd.get("requiresUserConfirmation"));

            // Original task MUST remain untouched until user confirms in UI
            var untouched = store.getTask(existing.id()).orElseThrow();
            assertEquals("旧提示词", untouched.prompt());
            assertEquals(ScheduledTaskModels.TaskStatus.ENABLED, untouched.status());

            Map<String, Object> del = tools.proposeScheduledTaskDelete(existing.id(), execution).block();
            assertNotNull(del);
            assertEquals("delete", del.get("action"));
            assertEquals("PENDING", del.get("status"));
            assertEquals(true, del.get("requiresUserConfirmation"));
            assertTrue(store.getTask(existing.id()).isPresent());
            assertEquals(2, store.listProposals().size());

            // Unmanaged context rejected
            assertThrows(IllegalArgumentException.class, () -> tools.proposeScheduledTaskDelete(
                    existing.id(), new ScheduledTaskExecution("a".repeat(32), "2".repeat(12), false)).block());
        }
    }
}
