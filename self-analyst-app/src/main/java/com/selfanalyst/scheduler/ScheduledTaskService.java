package com.selfanalyst.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.selfanalyst.agent.AgentIntegrationGateway;
import com.selfanalyst.agent.AgentIntegrationGateway.PreAuthorizableTool;
import com.selfanalyst.agent.AgentIntegrationGateway.ScheduledToolGrant;
import com.selfanalyst.agent.SelfAnalystAgent;
import com.selfanalyst.desktop.store.ChatSessionStore;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalAction;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTask;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskProposal;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskRun;
import com.selfanalyst.scheduler.ScheduledTaskModels.TaskStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.TriggerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Coordinates scheduled task lifecycle, background polling, manual execution,
 * cancellation, unread notifications, and graceful shutdown (SPEC-SCH-*).
 */
public final class ScheduledTaskService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ScheduledTaskService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(15);
    private static final Duration DEFAULT_BUSY_POLL_INTERVAL = Duration.ofSeconds(10);
    private static final Duration DEFAULT_BUSY_GRACE_WINDOW = Duration.ofMinutes(10);
    private static final Duration DEFAULT_RUN_TIMEOUT = Duration.ofSeconds(180);

    public record ActiveRunView(String taskId, String runId, String taskName,
                                String targetSessionId, Instant startedAt) {}

    private final ScheduledTaskStore store;
    private final ChatSessionStore chatSessionStore;
    private final AgentIntegrationGateway integrationGateway;
    private final Clock clock;
    private final Duration pollInterval;
    private final ScheduledTaskRunner runner;
    private final AtomicReference<ScheduledTaskRunner.ActiveRun> activeRun = new AtomicReference<>();
    private final Set<String> unreadSessionIds = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();

    private ScheduledExecutorService poller;
    private ExecutorService worker;

    public ScheduledTaskService(
            ScheduledTaskStore store,
            ChatSessionStore chatSessionStore,
            SelfAnalystAgent agent,
            AgentIntegrationGateway integrationGateway) {
        this(store, chatSessionStore,
                agent == null
                        ? (req, cb) -> SelfAnalystAgent.ScheduledRunOutcome.skipped(
                                SelfAnalystAgent.ScheduledOutcomeKind.SKIPPED_LLM_UNAVAILABLE,
                                "llm_unavailable", "Agent unavailable")
                        : agent::executeScheduledRun,
                integrationGateway, Clock.systemDefaultZone(),
                DEFAULT_POLL_INTERVAL, DEFAULT_BUSY_POLL_INTERVAL,
                DEFAULT_BUSY_GRACE_WINDOW, DEFAULT_RUN_TIMEOUT);
    }

    ScheduledTaskService(
            ScheduledTaskStore store,
            ChatSessionStore chatSessionStore,
            ScheduledTaskRunner.AgentExecutor executor,
            AgentIntegrationGateway integrationGateway,
            Clock clock,
            Duration pollInterval,
            Duration busyPollInterval,
            Duration busyGraceWindow,
            Duration runTimeout) {
        this.store = Objects.requireNonNull(store, "store");
        this.chatSessionStore = Objects.requireNonNull(chatSessionStore, "chatSessionStore");
        this.integrationGateway = integrationGateway;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.pollInterval = pollInterval == null ? DEFAULT_POLL_INTERVAL : pollInterval;
        this.runner = new ScheduledTaskRunner(
                store, chatSessionStore, executor, clock,
                busyPollInterval, busyGraceWindow, runTimeout,
                unreadSessionIds::add);
    }

    public void start() {
        if (closed.get() || !started.compareAndSet(false, true)) return;
        store.recoverInterruptedRuns(clock.instant());
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "scheduled-task-worker");
            t.setDaemon(true);
            return t;
        });
        poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "scheduled-task-poller");
            t.setDaemon(true);
            return t;
        });
        long periodMs = Math.max(50L, pollInterval.toMillis());
        poller.scheduleWithFixedDelay(this::pollOnceSafe, 0L, periodMs, TimeUnit.MILLISECONDS);
        log.info("ScheduledTaskService started (pollInterval={}ms)", periodMs);
    }

    public ScheduledTaskStore store() { return store; }

    public List<ScheduledTask> listTasks() { return store.listTasks(); }

    public Optional<ScheduledTask> getTask(String id) { return store.getTask(id); }

    public List<ScheduledTaskProposal> listProposals() { return store.listProposals(); }

    public Optional<ScheduledTaskProposal> getProposal(String id) { return store.getProposal(id); }

    public List<ScheduledTaskRun> listRuns(String taskId, int limit, int offset) {
        return store.listRuns(taskId, limit, offset);
    }

    public List<PreAuthorizableTool> availableMcpTools() {
        return integrationGateway == null ? List.of() : integrationGateway.preAuthorizableMcpTools();
    }

    public ActiveRunView activeRun() {
        var current = activeRun.get();
        if (current == null) return null;
        return new ActiveRunView(current.taskId(), current.runId(), current.taskName(),
                current.targetSessionId(), current.startedAt());
    }

    public Set<String> unreadSessionIds() {
        return Set.copyOf(unreadSessionIds);
    }

    public void markSessionRead(String sessionId) {
        if (sessionId != null) unreadSessionIds.remove(sessionId);
    }

    public long currentChatGeneration() {
        return chatSessionStore.currentGeneration();
    }

    public ScheduledTask createFromUi(
            String name, String prompt, boolean enabled,
            ScheduleKind scheduleKind, JsonNode scheduleSpec, String timezone,
            MisfirePolicy misfirePolicy, int misfireWindowMinutes,
            DeliveryMode deliveryMode, String targetSessionId,
            List<ScheduledToolGrant> allowedMcpTools) {
        ensureOpen();
        validateGrantsOrThrow(allowedMcpTools);
        validateBoundTarget(deliveryMode, targetSessionId, enabled);
        ZoneId zone = ScheduleCalculator.parseZone(timezone);
        ScheduleCalculator.validate(scheduleKind, scheduleSpec, zone);
        Instant now = clock.instant();
        Instant nextRunAt = enabled
                ? ScheduleCalculator.nextRunAfter(scheduleKind, scheduleSpec, zone, now).orElse(null)
                : null;
        return store.createTask(
                name, prompt, enabled ? TaskStatus.ENABLED : TaskStatus.PAUSED,
                scheduleKind, scheduleSpec, zone.getId(),
                misfirePolicy == null ? MisfirePolicy.CATCH_UP_ONCE : misfirePolicy,
                misfireWindowMinutes > 0 ? misfireWindowMinutes : ScheduledTaskStore.DEFAULT_MISFIRE_WINDOW_MINUTES,
                deliveryMode == null ? DeliveryMode.BOUND_SESSION : deliveryMode,
                deliveryMode == DeliveryMode.NEW_SESSION_PER_RUN ? null : targetSessionId,
                null, null, allowedMcpTools, nextRunAt, now);
    }

    public ScheduledTask confirmDraft(
            String id, String name, String prompt,
            ScheduleKind scheduleKind, JsonNode scheduleSpec, String timezone,
            MisfirePolicy misfirePolicy, Integer misfireWindowMinutes,
            DeliveryMode deliveryMode, String targetSessionId,
            List<ScheduledToolGrant> allowedMcpTools) {
        ensureOpen();
        ScheduledTask existing = store.getTask(id)
                .orElseThrow(() -> new IllegalArgumentException("scheduled_task_not_found"));
        if (existing.status() != TaskStatus.DRAFT) {
            throw new IllegalStateException("scheduled_task_not_draft");
        }
        String finalName = name != null ? name : existing.name();
        String finalPrompt = prompt != null ? prompt : existing.prompt();
        ScheduleKind finalKind = scheduleKind != null ? scheduleKind : existing.scheduleKind();
        JsonNode finalSpec = scheduleSpec != null ? scheduleSpec : existing.scheduleSpec();
        String finalTz = timezone != null ? timezone : existing.timezone();
        MisfirePolicy finalMisfire = misfirePolicy != null ? misfirePolicy : existing.misfirePolicy();
        int finalWindow = misfireWindowMinutes != null ? misfireWindowMinutes : existing.misfireWindowMinutes();
        DeliveryMode finalDelivery = deliveryMode != null ? deliveryMode : existing.deliveryMode();
        String finalTarget = finalDelivery == DeliveryMode.NEW_SESSION_PER_RUN
                ? null
                : (targetSessionId != null ? targetSessionId : existing.targetSessionId());
        List<ScheduledToolGrant> finalGrants = allowedMcpTools != null ? allowedMcpTools : List.of();

        validateGrantsOrThrow(finalGrants);
        validateBoundTarget(finalDelivery, finalTarget, true);
        ZoneId zone = ScheduleCalculator.parseZone(finalTz);
        ScheduleCalculator.validate(finalKind, finalSpec, zone);
        Instant now = clock.instant();
        Instant nextRunAt = ScheduleCalculator.nextRunAfter(finalKind, finalSpec, zone, now).orElse(null);

        ScheduledTask updated = new ScheduledTask(
                existing.id(), finalName, finalPrompt, TaskStatus.ENABLED,
                finalKind, finalSpec, zone.getId(), finalMisfire, finalWindow,
                finalDelivery, finalTarget, existing.sourceSessionId(), existing.sourceTurnId(),
                finalGrants, nextRunAt, existing.lastRunAt(), existing.lastRunStatus(), null,
                existing.createdAt(), now);
        return store.updateTask(updated).orElseThrow(() -> new IllegalArgumentException("scheduled_task_not_found"));
    }

    public ScheduledTask updateTask(
            String id, String name, String prompt, TaskStatus status,
            ScheduleKind scheduleKind, JsonNode scheduleSpec, String timezone,
            MisfirePolicy misfirePolicy, Integer misfireWindowMinutes,
            DeliveryMode deliveryMode, String targetSessionId,
            List<ScheduledToolGrant> allowedMcpTools) {
        ensureOpen();
        ScheduledTask existing = store.getTask(id)
                .orElseThrow(() -> new IllegalArgumentException("scheduled_task_not_found"));
        String finalName = name != null ? name : existing.name();
        String finalPrompt = prompt != null ? prompt : existing.prompt();
        TaskStatus finalStatus = status != null ? status : existing.status();
        if (existing.status() != TaskStatus.DRAFT && finalStatus == TaskStatus.DRAFT) {
            throw new IllegalArgumentException("Cannot revert task to DRAFT");
        }
        ScheduleKind finalKind = scheduleKind != null ? scheduleKind : existing.scheduleKind();
        JsonNode finalSpec = scheduleSpec != null ? scheduleSpec : existing.scheduleSpec();
        String finalTz = timezone != null ? timezone : existing.timezone();
        MisfirePolicy finalMisfire = misfirePolicy != null ? misfirePolicy : existing.misfirePolicy();
        int finalWindow = misfireWindowMinutes != null ? misfireWindowMinutes : existing.misfireWindowMinutes();
        DeliveryMode finalDelivery = deliveryMode != null ? deliveryMode : existing.deliveryMode();
        String finalTarget = finalDelivery == DeliveryMode.NEW_SESSION_PER_RUN
                ? null
                : (targetSessionId != null ? targetSessionId : existing.targetSessionId());
        List<ScheduledToolGrant> finalGrants = allowedMcpTools != null ? allowedMcpTools : existing.allowedMcpTools();

        if (allowedMcpTools != null) {
            validateGrantsOrThrow(finalGrants);
        }
        validateBoundTarget(finalDelivery, finalTarget, finalStatus == TaskStatus.ENABLED);
        ZoneId zone = ScheduleCalculator.parseZone(finalTz);
        ScheduleCalculator.validate(finalKind, finalSpec, zone);
        Instant now = clock.instant();
        Instant nextRunAt = finalStatus == TaskStatus.ENABLED
                ? ScheduleCalculator.nextRunAfter(finalKind, finalSpec, zone, now).orElse(null)
                : null;

        ScheduledTask updated = new ScheduledTask(
                existing.id(), finalName, finalPrompt, finalStatus,
                finalKind, finalSpec, zone.getId(), finalMisfire, finalWindow,
                finalDelivery, finalTarget, existing.sourceSessionId(), existing.sourceTurnId(),
                finalGrants, nextRunAt, existing.lastRunAt(), existing.lastRunStatus(),
                finalStatus == TaskStatus.ENABLED ? null : existing.lastErrorCode(),
                existing.createdAt(), now);
        return store.updateTask(updated).orElseThrow(() -> new IllegalArgumentException("scheduled_task_not_found"));
    }

    public boolean deleteTask(String id) {
        ensureOpen();
        var current = activeRun.get();
        if (current != null && current.taskId().equals(id)) {
            throw new IllegalStateException("scheduled_task_running");
        }
        return store.deleteTask(id);
    }

    public ScheduledTask confirmUpdateProposal(
            String proposalId,
            String name, String prompt, TaskStatus status,
            ScheduleKind scheduleKind, JsonNode scheduleSpec, String timezone,
            MisfirePolicy misfirePolicy, Integer misfireWindowMinutes,
            DeliveryMode deliveryMode, String targetSessionId,
            List<ScheduledToolGrant> allowedMcpTools) {
        ensureOpen();
        ScheduledTaskProposal proposal = store.getProposal(proposalId)
                .orElseThrow(() -> new IllegalArgumentException("scheduled_proposal_not_found"));
        if (proposal.status() != ProposalStatus.PENDING) {
            throw new IllegalStateException("scheduled_proposal_not_pending");
        }
        if (proposal.action() != ProposalAction.UPDATE) {
            throw new IllegalStateException("scheduled_proposal_not_pending");
        }
        JsonNode p = proposal.payload();
        String mergedName = name != null ? name : textOrNull(p, "name");
        String mergedPrompt = prompt != null ? prompt : textOrNull(p, "prompt");
        TaskStatus mergedStatus = status != null ? status
                : (textOrNull(p, "status") != null ? TaskStatus.parse(textOrNull(p, "status")) : null);
        ScheduleKind mergedKind = scheduleKind != null ? scheduleKind
                : (textOrNull(p, "scheduleKind") != null ? ScheduleKind.parse(textOrNull(p, "scheduleKind")) : null);
        JsonNode mergedSpec = scheduleSpec != null ? scheduleSpec
                : (p != null && p.hasNonNull("scheduleSpec") && p.get("scheduleSpec").isObject() ? p.get("scheduleSpec") : null);
        String mergedTz = timezone != null ? timezone : textOrNull(p, "timezone");
        MisfirePolicy mergedMisfire = misfirePolicy != null ? misfirePolicy
                : (textOrNull(p, "misfirePolicy") != null ? MisfirePolicy.parse(textOrNull(p, "misfirePolicy")) : null);
        DeliveryMode mergedDelivery = deliveryMode != null ? deliveryMode
                : (textOrNull(p, "deliveryMode") != null ? DeliveryMode.parse(textOrNull(p, "deliveryMode")) : null);
        String mergedTarget = targetSessionId != null ? targetSessionId : textOrNull(p, "targetSessionId");

        ScheduledTask updated = updateTask(
                proposal.taskId(), mergedName, mergedPrompt, mergedStatus,
                mergedKind, mergedSpec, mergedTz, mergedMisfire, misfireWindowMinutes,
                mergedDelivery, mergedTarget, allowedMcpTools);

        ObjectNode appliedPayload = MAPPER.createObjectNode();
        appliedPayload.put("name", updated.name());
        appliedPayload.put("status", updated.status().name());
        appliedPayload.put("scheduleKind", updated.scheduleKind().wireValue());
        appliedPayload.set("scheduleSpec", updated.scheduleSpec());
        appliedPayload.put("timezone", updated.timezone());
        appliedPayload.put("deliveryMode", updated.deliveryMode().wireValue());
        if (updated.nextRunAt() != null) {
            appliedPayload.put("nextRunAt", updated.nextRunAt().toString());
        }
        store.updateProposalStatus(proposalId, ProposalStatus.APPLIED, appliedPayload, clock.instant());
        return updated;
    }

    public boolean confirmDeleteProposal(String proposalId) {
        ensureOpen();
        ScheduledTaskProposal proposal = store.getProposal(proposalId)
                .orElseThrow(() -> new IllegalArgumentException("scheduled_proposal_not_found"));
        if (proposal.status() != ProposalStatus.PENDING || proposal.action() != ProposalAction.DELETE) {
            throw new IllegalStateException("scheduled_proposal_not_pending");
        }
        boolean deleted = deleteTask(proposal.taskId());
        if (!deleted) {
            throw new IllegalArgumentException("scheduled_task_not_found");
        }
        Instant now = clock.instant();
        store.updateProposalStatus(proposalId, ProposalStatus.APPLIED, null, now);
        store.cancelPendingProposalsForTask(proposal.taskId(), proposalId, now);
        return true;
    }

    public boolean cancelProposal(String proposalId) {
        ensureOpen();
        Optional<ScheduledTaskProposal> opt = store.getProposal(proposalId);
        if (opt.isEmpty()) return false;
        if (opt.get().status() != ProposalStatus.PENDING) {
            throw new IllegalStateException("scheduled_proposal_not_pending");
        }
        return store.deleteProposal(proposalId);
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field) || !node.get(field).isTextual()) return null;
        String val = node.get(field).textValue();
        return val.isBlank() ? null : val;
    }

    public ScheduledTaskRun triggerManualRun(String id) {
        ensureOpen();
        ScheduledTask task = store.getTask(id)
                .orElseThrow(() -> new IllegalArgumentException("scheduled_task_not_found"));
        if (task.status() == TaskStatus.DRAFT) {
            throw new IllegalStateException("scheduled_task_draft_unconfirmed");
        }
        if (activeRun.get() != null) {
            throw new IllegalStateException("scheduled_task_busy");
        }
        ScheduledTaskRun run = store.tryBeginRun(task.id(), null, TriggerType.MANUAL, null, clock.instant())
                .orElseThrow(() -> new IllegalStateException("scheduled_task_busy"));
        dispatchRun(task, run);
        return run;
    }

    public boolean cancelActiveRun(String taskId) {
        var current = activeRun.get();
        if (current == null) return false;
        if (taskId != null && !taskId.equals(current.taskId())) return false;
        current.cancel();
        runner.notifyChatGateReleased();
        return true;
    }

    /** Wakes any busy-yielding scheduled run immediately after interactive chat releases the gate. */
    public void onChatGateReleased() {
        runner.notifyChatGateReleased();
    }

    /** Hook called by ChatSessionDeletionCoordinator when a session is deleted. */
    public void onSessionDeleted(String sessionId) {
        if (sessionId == null) return;
        unreadSessionIds.remove(sessionId);
        if (!closed.get()) {
            store.pauseAndUnbindSession(sessionId, clock.instant());
        }
    }

    /** Package-visible for deterministic test polling. */
    void pollOnce() {
        if (closed.get() || activeRun.get() != null) return;
        Instant now = clock.instant();
        List<ScheduledTask> dueTasks = store.listEnabledDueTasks(now);
        for (ScheduledTask task : dueTasks) {
            if (closed.get() || activeRun.get() != null) return;
            ScheduleCalculator.DueEvaluation eval = ScheduleCalculator.evaluateDue(task, now);
            if (!eval.shouldRun()) {
                store.advanceNextRunAt(task.id(), eval.nextFutureRunAt(), now);
                continue;
            }
            Optional<ScheduledTaskRun> begun = store.tryBeginRun(
                    task.id(), eval.slotToRun(), eval.triggerType(), eval.nextFutureRunAt(), now);
            if (begun.isPresent()) {
                dispatchRun(task, begun.get());
                return; // Execute one scheduled run at a time
            }
        }
    }

    private void pollOnceSafe() {
        try {
            pollOnce();
        } catch (RuntimeException failure) {
            log.warn("Scheduled task poll failed: {}", failure.getMessage());
        }
    }

    private void dispatchRun(ScheduledTask task, ScheduledTaskRun run) {
        var active = new ScheduledTaskRunner.ActiveRun(
                task.id(), run.id(), task.name(), task.targetSessionId(), run.startedAt());
        if (!activeRun.compareAndSet(null, active)) {
            store.finishRun(run.id(), task.id(), ScheduledTaskModels.RunStatus.SKIPPED_BUSY,
                    null, null, null, "scheduled_task_busy", "Another scheduled task is running",
                    clock.instant(), false);
            return;
        }
        Runnable job = () -> {
            try {
                runner.executeRun(task, run, active);
            } finally {
                activeRun.compareAndSet(active, null);
            }
        };
        if (worker != null && !worker.isShutdown()) {
            worker.submit(job);
        } else {
            job.run();
        }
    }

    private void validateGrantsOrThrow(List<ScheduledToolGrant> grants) {
        if (grants == null || grants.isEmpty()) return;
        if (integrationGateway == null || !integrationGateway.validateScheduledGrants(grants)) {
            throw new IllegalArgumentException("scheduled_mcp_grant_invalid");
        }
    }

    private void validateBoundTarget(DeliveryMode mode, String targetSessionId, boolean enabled) {
        if (enabled && mode == DeliveryMode.BOUND_SESSION) {
            if (targetSessionId == null || targetSessionId.isBlank()
                    || chatSessionStore.getSession(targetSessionId) == null) {
                throw new IllegalArgumentException("target_session_required");
            }
        }
    }

    private void ensureOpen() {
        if (closed.get()) throw new IllegalStateException("ScheduledTaskService is closed");
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (poller != null) {
            poller.shutdownNow();
        }
        var current = activeRun.get();
        if (current != null) {
            current.cancel();
        }
        if (worker != null) {
            worker.shutdown();
            try {
                if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
                    worker.shutdownNow();
                }
            } catch (InterruptedException e) {
                worker.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        store.close();
    }
}
