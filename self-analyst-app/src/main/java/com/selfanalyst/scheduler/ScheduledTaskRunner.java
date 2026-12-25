package com.selfanalyst.scheduler;

import com.selfanalyst.agent.SelfAnalystAgent;
import com.selfanalyst.agent.SelfAnalystAgent.DeliveredScheduledTurn;
import com.selfanalyst.agent.SelfAnalystAgent.ScheduledOutcomeKind;
import com.selfanalyst.agent.SelfAnalystAgent.ScheduledRunOutcome;
import com.selfanalyst.agent.SelfAnalystAgent.ScheduledRunRequest;
import com.selfanalyst.desktop.store.ChatSessionStore;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.RunStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTask;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskRun;
import com.selfanalyst.scheduler.ScheduledTaskModels.TriggerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Executes a single scheduled task run with busy-gate yielding, cancellation,
 * and atomic delivery into {@link ChatSessionStore} (SPEC-SCH-003, SPEC-SCH-005).
 */
final class ScheduledTaskRunner {

    private static final Logger log = LoggerFactory.getLogger(ScheduledTaskRunner.class);
    private static final DateTimeFormatter DATE_SUFFIX = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    @FunctionalInterface
    interface AgentExecutor {
        ScheduledRunOutcome execute(
                ScheduledRunRequest request,
                java.util.function.Function<String, DeliveredScheduledTurn> onSuccessWhileHoldingGate);
    }

    static final class ActiveRun {
        private final String taskId;
        private final String runId;
        private final String taskName;
        private final String targetSessionId;
        private final Instant startedAt;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicReference<Runnable> interruptHandle = new AtomicReference<>();

        ActiveRun(String taskId, String runId, String taskName, String targetSessionId, Instant startedAt) {
            this.taskId = taskId;
            this.runId = runId;
            this.taskName = taskName;
            this.targetSessionId = targetSessionId;
            this.startedAt = startedAt;
        }

        String taskId() { return taskId; }
        String runId() { return runId; }
        String taskName() { return taskName; }
        String targetSessionId() { return targetSessionId; }
        Instant startedAt() { return startedAt; }
        AtomicBoolean cancelledFlag() { return cancelled; }

        void setInterruptHandle(Runnable handle) {
            interruptHandle.set(handle);
            if (cancelled.get() && handle != null) {
                try { handle.run(); } catch (RuntimeException ignored) {}
            }
        }

        void cancel() {
            cancelled.set(true);
            Runnable handle = interruptHandle.get();
            if (handle != null) {
                try { handle.run(); } catch (RuntimeException ignored) {}
            }
        }
    }

    private final ScheduledTaskStore store;
    private final ChatSessionStore chatSessionStore;
    private final AgentExecutor agentExecutor;
    private final Clock clock;
    private final Duration busyPollInterval;
    private final Duration busyGraceWindow;
    private final Duration runTimeout;
    private final Consumer<String> onSessionDelivered;
    private final Object busyWaitMonitor = new Object();
    private long gateReleaseEpoch = 0L;

    ScheduledTaskRunner(
            ScheduledTaskStore store,
            ChatSessionStore chatSessionStore,
            AgentExecutor agentExecutor,
            Clock clock,
            Duration busyPollInterval,
            Duration busyGraceWindow,
            Duration runTimeout,
            Consumer<String> onSessionDelivered) {
        this.store = Objects.requireNonNull(store, "store");
        this.chatSessionStore = Objects.requireNonNull(chatSessionStore, "chatSessionStore");
        this.agentExecutor = Objects.requireNonNull(agentExecutor, "agentExecutor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.busyPollInterval = busyPollInterval;
        this.busyGraceWindow = busyGraceWindow;
        this.runTimeout = runTimeout;
        this.onSessionDelivered = onSessionDelivered == null ? ignored -> {} : onSessionDelivered;
    }

    void executeRun(ScheduledTask task, ScheduledTaskRun run, ActiveRun activeRun) {
        Instant deadline = clock.instant().plus(busyGraceWindow);
        boolean pauseAfter = task.scheduleKind() == ScheduleKind.ONCE && run.triggerType() != TriggerType.MANUAL;

        try {
            // Re-verify bound target session before consuming model tokens.
            if (task.deliveryMode() == DeliveryMode.BOUND_SESSION) {
                if (task.targetSessionId() == null || chatSessionStore.getSession(task.targetSessionId()) == null) {
                    store.finishRun(run.id(), task.id(), RunStatus.FAILED,
                            null, null, null, "target_session_deleted",
                            "Bound target session is no longer available", clock.instant(), true);
                    return;
                }
            }

            ScheduledRunOutcome outcome = null;
            while (!activeRun.cancelledFlag().get()) {
                long epochBefore = currentGateReleaseEpoch();
                ScheduledRunRequest req = new ScheduledRunRequest(
                        task.id(), run.id(), task.prompt(), task.allowedMcpTools(),
                        runTimeout, activeRun.cancelledFlag(), activeRun::setInterruptHandle);
                outcome = agentExecutor.execute(req, reply -> deliverToChat(task, run, reply));
                if (outcome.kind() != ScheduledOutcomeKind.BUSY) {
                    break;
                }
                if (!clock.instant().isBefore(deadline)) {
                    store.finishRun(run.id(), task.id(), RunStatus.SKIPPED_BUSY,
                            null, null, null, "agent_busy",
                            "Skipped because interactive chat remained busy past grace window",
                            clock.instant(), pauseAfter);
                    return;
                }
                try {
                    awaitGateReleaseOrInterval(epochBefore, activeRun);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    activeRun.cancel();
                    break;
                }
            }

            if (activeRun.cancelledFlag().get() || outcome == null || outcome.kind() == ScheduledOutcomeKind.CANCELLED) {
                store.finishRun(run.id(), task.id(), RunStatus.CANCELLED,
                        null, null, null, "cancelled", "Scheduled run cancelled", clock.instant(), pauseAfter);
                return;
            }

            if (outcome.kind() == ScheduledOutcomeKind.SUCCEEDED) {
                DeliveredScheduledTurn delivered = outcome.delivered();
                String sessionId = delivered == null ? null : delivered.sessionId();
                String userMsgId = delivered == null ? null : delivered.userMessageId();
                String assistantMsgId = null;
                if (sessionId != null) {
                    var session = chatSessionStore.getSession(sessionId);
                    if (session != null && session.messages != null && !session.messages.isEmpty()) {
                        assistantMsgId = session.messages.get(session.messages.size() - 1).id;
                    }
                    onSessionDelivered.accept(sessionId);
                }
                store.finishRun(run.id(), task.id(), RunStatus.SUCCEEDED,
                        sessionId, userMsgId, assistantMsgId, null, null, clock.instant(), pauseAfter);
                return;
            }

            RunStatus mapped = switch (outcome.kind()) {
                case SKIPPED_BUDGET -> RunStatus.SKIPPED_BUDGET;
                case SKIPPED_QUOTA -> RunStatus.SKIPPED_QUOTA;
                case SKIPPED_LLM_UNAVAILABLE -> RunStatus.SKIPPED_LLM_UNAVAILABLE;
                case SKIPPED_AUTH_REVOKED -> RunStatus.SKIPPED_AUTH_REVOKED;
                case BUSY -> RunStatus.SKIPPED_BUSY;
                case CANCELLED -> RunStatus.CANCELLED;
                default -> RunStatus.FAILED;
            };
            store.finishRun(run.id(), task.id(), mapped,
                    null, null, null, outcome.errorCode(), outcome.errorMessage(),
                    clock.instant(), pauseAfter);
        } catch (RuntimeException failure) {
            log.warn("Scheduled task {} run {} failed: {}", task.id(), run.id(), failure.getMessage());
            store.finishRun(run.id(), task.id(), RunStatus.FAILED,
                    null, null, null, "scheduled_run_failed",
                    Objects.toString(failure.getMessage(), failure.getClass().getSimpleName()),
                    clock.instant(), pauseAfter);
        }
    }

    void notifyChatGateReleased() {
        synchronized (busyWaitMonitor) {
            gateReleaseEpoch++;
            busyWaitMonitor.notifyAll();
        }
    }

    private long currentGateReleaseEpoch() {
        synchronized (busyWaitMonitor) {
            return gateReleaseEpoch;
        }
    }

    private void awaitGateReleaseOrInterval(long epochBefore, ActiveRun activeRun) throws InterruptedException {
        long waitMs = Math.max(5L, busyPollInterval.toMillis());
        synchronized (busyWaitMonitor) {
            if (gateReleaseEpoch == epochBefore && !activeRun.cancelledFlag().get()) {
                busyWaitMonitor.wait(waitMs);
            }
        }
    }

    private DeliveredScheduledTurn deliverToChat(ScheduledTask task, ScheduledTaskRun run, String replyText) {
        String userText = "[定时任务 · " + task.name() + "]\n" + task.prompt();
        if (task.deliveryMode() == DeliveryMode.NEW_SESSION_PER_RUN) {
            ZoneId zone = ScheduleCalculator.parseZone(task.timezone());
            String dateLabel = DATE_SUFFIX.format(clock.instant().atZone(zone));
            String title = task.name() + " · " + dateLabel;
            ChatSessionStore.Session created = chatSessionStore.createBackgroundSession(
                    title, "scheduled", userText, replyText);
            String userId = created.messages != null && !created.messages.isEmpty() ? created.messages.get(0).id : null;
            return new DeliveredScheduledTurn(created.id, userId, userText, replyText);
        }
        String targetId = task.targetSessionId();
        if (targetId == null) {
            throw new IllegalStateException("target_session_deleted");
        }
        List<ChatSessionStore.Message> appended = chatSessionStore.appendScheduledTurn(
                targetId, userText, replyText);
        if (appended == null || appended.isEmpty()) {
            throw new IllegalStateException("target_session_deleted");
        }
        String userId = appended.get(0).id;
        return new DeliveredScheduledTurn(targetId, userId, userText, replyText);
    }
}
