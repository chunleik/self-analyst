package com.selfanalyst.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.agent.SelfAnalystAgent;
import com.selfanalyst.agent.SelfAnalystAgent.ScheduledOutcomeKind;
import com.selfanalyst.agent.SelfAnalystAgent.ScheduledRunOutcome;
import com.selfanalyst.desktop.store.ChatSessionStore;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.RunStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.TaskStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ScheduledTaskServiceIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void deliversToBoundSessionAndNewSessionWithoutHijackingActiveSession(@TempDir Path root) {
        Clock clock = Clock.fixed(Instant.parse("2026-12-24T07:05:10Z"), SHANGHAI);
        try (var chatStore = new ChatSessionStore(root);
             var taskStore = new ScheduledTaskStore(root);
             var service = new ScheduledTaskService(
                     taskStore, chatStore,
                     (req, onSuccess) -> {
                         var delivered = onSuccess.apply("今日A股收盘：沪指涨 0.85%，成交额 1.2 万亿。");
                         return ScheduledRunOutcome.succeeded("今日A股收盘：沪指涨 0.85%，成交额 1.2 万亿。", delivered);
                     },
                     null, clock, Duration.ofSeconds(60), Duration.ofMillis(10),
                     Duration.ofMillis(50), Duration.ofSeconds(10))) {

            var activeSession = chatStore.create(new ChatSessionStore.CreateRequest());
            var spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
            var boundTask = taskStore.createTask(
                    "A股收盘总结", "总结今日A股信息", TaskStatus.ENABLED,
                    ScheduleKind.WEEKDAYS, spec, "Asia/Shanghai",
                    MisfirePolicy.CATCH_UP_ONCE, 120,
                    DeliveryMode.BOUND_SESSION, activeSession.id, activeSession.id, "a".repeat(12),
                    List.of(), Instant.parse("2026-12-24T07:05:00Z"), clock.instant());

            service.pollOnce();

            var reloadedSession = chatStore.getSession(activeSession.id);
            assertEquals(2, reloadedSession.messages.size());
            assertEquals("user", reloadedSession.messages.get(0).role);
            assertTrue(reloadedSession.messages.get(0).content.contains("A股收盘总结"));
            assertEquals("assistant", reloadedSession.messages.get(1).role);
            assertTrue(reloadedSession.messages.get(1).content.contains("沪指涨 0.85%"));
            assertTrue(service.unreadSessionIds().contains(activeSession.id));

            service.markSessionRead(activeSession.id);
            assertFalse(service.unreadSessionIds().contains(activeSession.id));

            // New session per run must NOT steal activeSessionId
            var perRunTask = taskStore.createTask(
                    "每日复盘", "生成复盘", TaskStatus.ENABLED,
                    ScheduleKind.DAILY, spec, "Asia/Shanghai",
                    MisfirePolicy.CATCH_UP_ONCE, 120,
                    DeliveryMode.NEW_SESSION_PER_RUN, null, null, null,
                    List.of(), Instant.parse("2026-12-24T07:05:00Z"), clock.instant());
            service.triggerManualRun(perRunTask.id());

            var index = chatStore.listIndex();
            assertEquals(activeSession.id, index.activeSessionId);
            assertEquals(2, index.sessions.size());
            var runs = service.listRuns(perRunTask.id(), 5, 0);
            assertEquals(1, runs.size());
            assertEquals(RunStatus.SUCCEEDED, runs.getFirst().status());
            assertNotEquals(activeSession.id, runs.getFirst().resultSessionId());
        }
    }

    @Test
    void yieldsWhileBusyThenSucceedsAndSkipsWhenGraceWindowExpires(@TempDir Path root) {
        Clock clock = Clock.systemUTC();
        var attempts = new AtomicInteger();
        try (var chatStore = new ChatSessionStore(root);
             var taskStore = new ScheduledTaskStore(root);
             var service = new ScheduledTaskService(
                     taskStore, chatStore,
                     (req, onSuccess) -> {
                         if (attempts.incrementAndGet() < 3) {
                             return ScheduledRunOutcome.busy();
                         }
                         return ScheduledRunOutcome.succeeded("done", onSuccess.apply("done"));
                     },
                     null, clock, Duration.ofSeconds(60), Duration.ofMillis(10),
                     Duration.ofSeconds(2), Duration.ofSeconds(10))) {

            var session = chatStore.create(new ChatSessionStore.CreateRequest());
            var spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
            var task = service.createFromUi("BusyRetry", "prompt", true,
                    ScheduleKind.DAILY, spec, "Asia/Shanghai",
                    MisfirePolicy.CATCH_UP_ONCE, 120, DeliveryMode.BOUND_SESSION, session.id, List.of());

            service.triggerManualRun(task.id());
            assertEquals(3, attempts.get());
            assertEquals(RunStatus.SUCCEEDED, service.listRuns(task.id(), 5, 0).getFirst().status());
        }

        // Always busy -> SKIPPED_BUSY after short grace window
        try (var chatStore = new ChatSessionStore(root.resolve("always-busy"));
             var taskStore = new ScheduledTaskStore(root.resolve("always-busy"));
             var service = new ScheduledTaskService(
                     taskStore, chatStore,
                     (req, onSuccess) -> ScheduledRunOutcome.busy(),
                     null, clock, Duration.ofSeconds(60), Duration.ofMillis(10),
                     Duration.ofMillis(40), Duration.ofSeconds(10))) {
            var session = chatStore.create(new ChatSessionStore.CreateRequest());
            var spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
            var task = service.createFromUi("AlwaysBusy", "prompt", true,
                    ScheduleKind.DAILY, spec, "Asia/Shanghai",
                    MisfirePolicy.CATCH_UP_ONCE, 120, DeliveryMode.BOUND_SESSION, session.id, List.of());
            service.triggerManualRun(task.id());
            assertEquals(RunStatus.SKIPPED_BUSY, service.listRuns(task.id(), 5, 0).getFirst().status());
        }
    }

    @Test
    void draftCannotRunManuallyUntilConfirmedAndSessionDeletionPausesTask(@TempDir Path root) {
        Clock clock = Clock.fixed(Instant.parse("2026-12-24T06:00:00Z"), SHANGHAI);
        try (var chatStore = new ChatSessionStore(root);
             var taskStore = new ScheduledTaskStore(root);
             var service = new ScheduledTaskService(
                     taskStore, chatStore,
                     (req, onSuccess) -> ScheduledRunOutcome.succeeded("ok", onSuccess.apply("ok")),
                     null, clock, Duration.ofSeconds(60), Duration.ofMillis(10),
                     Duration.ofMillis(50), Duration.ofSeconds(10))) {

            var session = chatStore.create(new ChatSessionStore.CreateRequest());
            var spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
            var draft = taskStore.createTask("DraftTask", "prompt", TaskStatus.DRAFT,
                    ScheduleKind.WEEKDAYS, spec, "Asia/Shanghai",
                    MisfirePolicy.CATCH_UP_ONCE, 120, DeliveryMode.BOUND_SESSION,
                    session.id, session.id, "a".repeat(12), List.of(), null, clock.instant());

            assertThrows(IllegalStateException.class, () -> service.triggerManualRun(draft.id()));
            var enabled = service.confirmDraft(draft.id(), null, null, null, null, null, null, null, null, null, List.of());
            assertEquals(TaskStatus.ENABLED, enabled.status());
            assertNotNull(enabled.nextRunAt());

            service.onSessionDeleted(session.id);
            var paused = service.getTask(draft.id()).orElseThrow();
            assertEquals(TaskStatus.PAUSED, paused.status());
            assertNull(paused.targetSessionId());
        }
    }

    @Test
    void onChatGateReleasedImmediatelyWakesBusyManualRun(@TempDir Path root) throws Exception {
        Clock clock = Clock.systemUTC();
        var gateBusy = new java.util.concurrent.atomic.AtomicBoolean(true);
        var firstBusyHit = new java.util.concurrent.CountDownLatch(1);
        var completed = new java.util.concurrent.CountDownLatch(1);
        try (var chatStore = new ChatSessionStore(root);
             var taskStore = new ScheduledTaskStore(root);
             var service = new ScheduledTaskService(
                     taskStore, chatStore,
                     (req, onSuccess) -> {
                         if (gateBusy.get()) {
                             firstBusyHit.countDown();
                             return ScheduledRunOutcome.busy();
                         }
                         var delivered = onSuccess.apply("woke-up");
                         completed.countDown();
                         return ScheduledRunOutcome.succeeded("woke-up", delivered);
                     },
                     null, clock, Duration.ofSeconds(60), Duration.ofSeconds(10),
                     Duration.ofSeconds(15), Duration.ofSeconds(10))) {

            service.start();
            var session = chatStore.create(new ChatSessionStore.CreateRequest());
            var spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
            var task = service.createFromUi("WakeTest", "prompt", true,
                    ScheduleKind.DAILY, spec, "Asia/Shanghai",
                    MisfirePolicy.CATCH_UP_ONCE, 120, DeliveryMode.BOUND_SESSION, session.id, List.of());

            long startNanos = System.nanoTime();
            service.triggerManualRun(task.id());
            assertTrue(firstBusyHit.await(2, java.util.concurrent.TimeUnit.SECONDS));

            // Simulate interactive chat releasing the gate well before the 10s busyPollInterval
            gateBusy.set(false);
            service.onChatGateReleased();

            assertTrue(completed.await(2, java.util.concurrent.TimeUnit.SECONDS));
            long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            assertTrue(elapsedMs < 3000, "Expected immediate wakeup well under 10s poll interval, took " + elapsedMs + "ms");
        }
    }
}
