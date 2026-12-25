package com.selfanalyst.desktop.controller;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.selfanalyst.agent.AgentIntegrationGateway.ScheduledToolGrant;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalAction;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTask;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskProposal;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskRun;
import com.selfanalyst.scheduler.ScheduledTaskModels.TaskStatus;
import com.selfanalyst.scheduler.ScheduledTaskService;
import com.selfanalyst.scheduler.ScheduledTaskStore;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Managed desktop REST API for chat scheduled tasks (SPEC-SCH-001..006).
 */
public final class DesktopScheduledTaskController {

    public static final int MAX_BODY_BYTES = 64 * 1024;
    private static final ObjectReader STRICT_JSON = DesktopChatJson.MAPPER.readerFor(JsonNode.class)
            .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final ScheduledTaskService service;

    public DesktopScheduledTaskController(ScheduledTaskService service) {
        this.service = service;
    }

    public void register(RoutesConfig app) {
        String base = "/desktop/scheduled-tasks";
        app.get(base, ctx -> run(ctx, false, this::list));
        app.post(base, ctx -> run(ctx, true, this::create));
        app.post(base + "/{id}/confirm", ctx -> run(ctx, true, this::confirm));
        app.put(base + "/{id}", ctx -> run(ctx, true, this::update));
        app.post(base + "/{id}/run", ctx -> run(ctx, true, this::triggerRun));
        app.post(base + "/{id}/cancel", ctx -> run(ctx, true, this::cancelRun));
        app.delete(base + "/{id}", ctx -> run(ctx, true, this::delete));
        app.get(base + "/{id}/runs", ctx -> run(ctx, false, this::listRuns));
        app.post(base + "/sessions/{sessionId}/read", ctx -> run(ctx, true, this::markRead));
        app.post(base + "/proposals/{id}/confirm", ctx -> run(ctx, true, this::confirmProposal));
        app.delete(base + "/proposals/{id}", ctx -> run(ctx, true, this::cancelProposal));
    }

    private void list(Context ctx) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tasks", service.listTasks().stream().map(DesktopScheduledTaskController::taskJson).toList());
        payload.put("proposals", service.listProposals().stream().map(DesktopScheduledTaskController::proposalJson).toList());
        var active = service.activeRun();
        payload.put("activeRun", active == null ? null : Map.of(
                "taskId", active.taskId(),
                "runId", active.runId(),
                "taskName", active.taskName(),
                "targetSessionId", Objects.toString(active.targetSessionId(), ""),
                "startedAt", active.startedAt().toString()));
        payload.put("availableMcpTools", service.availableMcpTools());
        payload.put("unreadSessionIds", service.unreadSessionIds().stream().sorted().toList());
        payload.put("chatGeneration", service.currentChatGeneration());
        ctx.json(payload);
    }

    private void create(Context ctx) throws IOException {
        JsonNode body = readBody(ctx, Set.of(
                "name", "prompt", "enabled", "scheduleKind", "scheduleSpec", "timezone",
                "misfirePolicy", "misfireWindowMinutes", "deliveryMode", "targetSessionId",
                "allowedMcpTools"));
        String name = requiredText(body, "name");
        String prompt = requiredText(body, "prompt");
        boolean enabled = !body.has("enabled") || body.get("enabled").asBoolean(true);
        ScheduleKind kind = ScheduleKind.parse(requiredText(body, "scheduleKind"));
        JsonNode spec = requiredObject(body, "scheduleSpec");
        String timezone = optionalText(body, "timezone");
        MisfirePolicy misfire = MisfirePolicy.parse(optionalText(body, "misfirePolicy"));
        int misfireWindow = body.hasNonNull("misfireWindowMinutes")
                ? requireInt(body, "misfireWindowMinutes")
                : ScheduledTaskStore.DEFAULT_MISFIRE_WINDOW_MINUTES;
        DeliveryMode delivery = DeliveryMode.parse(optionalText(body, "deliveryMode"));
        String targetSessionId = optionalText(body, "targetSessionId");
        List<ScheduledToolGrant> grants = parseGrants(body.get("allowedMcpTools"));

        ScheduledTask created = service.createFromUi(
                name, prompt, enabled, kind, spec, timezone, misfire, misfireWindow,
                delivery, targetSessionId, grants);
        ctx.status(201).json(Map.of("task", taskJson(created)));
    }

    private void confirm(Context ctx) throws IOException {
        String id = ctx.pathParam("id");
        JsonNode body = readOptionalBody(ctx, Set.of(
                "name", "prompt", "scheduleKind", "scheduleSpec", "timezone",
                "misfirePolicy", "misfireWindowMinutes", "deliveryMode", "targetSessionId",
                "allowedMcpTools"));
        String name = optionalText(body, "name");
        String prompt = optionalText(body, "prompt");
        ScheduleKind kind = body.hasNonNull("scheduleKind") ? ScheduleKind.parse(requiredText(body, "scheduleKind")) : null;
        JsonNode spec = body.hasNonNull("scheduleSpec") ? requiredObject(body, "scheduleSpec") : null;
        String timezone = optionalText(body, "timezone");
        MisfirePolicy misfire = body.hasNonNull("misfirePolicy") ? MisfirePolicy.parse(requiredText(body, "misfirePolicy")) : null;
        Integer misfireWindow = body.hasNonNull("misfireWindowMinutes") ? requireInt(body, "misfireWindowMinutes") : null;
        DeliveryMode delivery = body.hasNonNull("deliveryMode") ? DeliveryMode.parse(requiredText(body, "deliveryMode")) : null;
        String targetSessionId = optionalText(body, "targetSessionId");
        List<ScheduledToolGrant> grants = body.has("allowedMcpTools") ? parseGrants(body.get("allowedMcpTools")) : List.of();

        ScheduledTask confirmed = service.confirmDraft(
                id, name, prompt, kind, spec, timezone, misfire, misfireWindow,
                delivery, targetSessionId, grants);
        ctx.json(Map.of("task", taskJson(confirmed)));
    }

    private void update(Context ctx) throws IOException {
        String id = ctx.pathParam("id");
        JsonNode body = readBody(ctx, Set.of(
                "name", "prompt", "status", "scheduleKind", "scheduleSpec", "timezone",
                "misfirePolicy", "misfireWindowMinutes", "deliveryMode", "targetSessionId",
                "allowedMcpTools"));
        String name = optionalText(body, "name");
        String prompt = optionalText(body, "prompt");
        TaskStatus status = body.hasNonNull("status") ? TaskStatus.parse(requiredText(body, "status")) : null;
        ScheduleKind kind = body.hasNonNull("scheduleKind") ? ScheduleKind.parse(requiredText(body, "scheduleKind")) : null;
        JsonNode spec = body.hasNonNull("scheduleSpec") ? requiredObject(body, "scheduleSpec") : null;
        String timezone = optionalText(body, "timezone");
        MisfirePolicy misfire = body.hasNonNull("misfirePolicy") ? MisfirePolicy.parse(requiredText(body, "misfirePolicy")) : null;
        Integer misfireWindow = body.hasNonNull("misfireWindowMinutes") ? requireInt(body, "misfireWindowMinutes") : null;
        DeliveryMode delivery = body.hasNonNull("deliveryMode") ? DeliveryMode.parse(requiredText(body, "deliveryMode")) : null;
        String targetSessionId = optionalText(body, "targetSessionId");
        List<ScheduledToolGrant> grants = body.has("allowedMcpTools") ? parseGrants(body.get("allowedMcpTools")) : null;

        ScheduledTask updated = service.updateTask(
                id, name, prompt, status, kind, spec, timezone, misfire, misfireWindow,
                delivery, targetSessionId, grants);
        ctx.json(Map.of("task", taskJson(updated)));
    }

    private void triggerRun(Context ctx) {
        String id = ctx.pathParam("id");
        ScheduledTaskRun run = service.triggerManualRun(id);
        ctx.status(202).json(Map.of("run", runJson(run)));
    }

    private void cancelRun(Context ctx) {
        String id = ctx.pathParam("id");
        boolean cancelled = service.cancelActiveRun(id);
        ctx.json(Map.of("cancelled", cancelled));
    }

    private void delete(Context ctx) {
        String id = ctx.pathParam("id");
        boolean deleted = service.deleteTask(id);
        if (!deleted) {
            ctx.status(404).json(DesktopErrors.payload(ctx, "error.scheduled.notFound", Map.of()));
            return;
        }
        ctx.json(Map.of("deleted", true));
    }

    private void listRuns(Context ctx) {
        String id = ctx.pathParam("id");
        if (service.getTask(id).isEmpty()) {
            ctx.status(404).json(DesktopErrors.payload(ctx, "error.scheduled.notFound", Map.of()));
            return;
        }
        int limit = parseQueryInt(ctx.queryParam("limit"), 20, 1, ScheduledTaskStore.MAX_RUNS_PER_TASK);
        int offset = parseQueryInt(ctx.queryParam("offset"), 0, 0, 10_000);
        List<ScheduledTaskRun> runs = service.listRuns(id, limit, offset);
        ctx.json(Map.of(
                "runs", runs.stream().map(DesktopScheduledTaskController::runJson).toList(),
                "limit", limit,
                "offset", offset,
                "hasMore", runs.size() == limit));
    }

    private void markRead(Context ctx) {
        String sessionId = ctx.pathParam("sessionId");
        service.markSessionRead(sessionId);
        ctx.json(Map.of("read", true));
    }

    private void confirmProposal(Context ctx) throws IOException {
        String id = ctx.pathParam("id");
        ScheduledTaskProposal proposal = service.getProposal(id)
                .orElseThrow(() -> new IllegalArgumentException("scheduled_proposal_not_found"));
        if (proposal.action() == ProposalAction.DELETE) {
            readOptionalBody(ctx, Set.of());
            service.confirmDeleteProposal(id);
            ctx.json(Map.of("deleted", true, "taskId", proposal.taskId()));
            return;
        }
        JsonNode body = readOptionalBody(ctx, Set.of(
                "name", "prompt", "status", "scheduleKind", "scheduleSpec", "timezone",
                "misfirePolicy", "misfireWindowMinutes", "deliveryMode", "targetSessionId",
                "allowedMcpTools"));
        String name = optionalText(body, "name");
        String prompt = optionalText(body, "prompt");
        TaskStatus status = body.hasNonNull("status") ? TaskStatus.parse(requiredText(body, "status")) : null;
        ScheduleKind kind = body.hasNonNull("scheduleKind") ? ScheduleKind.parse(requiredText(body, "scheduleKind")) : null;
        JsonNode spec = body.hasNonNull("scheduleSpec") ? requiredObject(body, "scheduleSpec") : null;
        String timezone = optionalText(body, "timezone");
        MisfirePolicy misfire = body.hasNonNull("misfirePolicy") ? MisfirePolicy.parse(requiredText(body, "misfirePolicy")) : null;
        Integer misfireWindow = body.hasNonNull("misfireWindowMinutes") ? requireInt(body, "misfireWindowMinutes") : null;
        DeliveryMode delivery = body.hasNonNull("deliveryMode") ? DeliveryMode.parse(requiredText(body, "deliveryMode")) : null;
        String targetSessionId = optionalText(body, "targetSessionId");
        List<ScheduledToolGrant> grants = body.has("allowedMcpTools") ? parseGrants(body.get("allowedMcpTools")) : null;

        ScheduledTask updated = service.confirmUpdateProposal(
                id, name, prompt, status, kind, spec, timezone, misfire, misfireWindow,
                delivery, targetSessionId, grants);
        ctx.json(Map.of("task", taskJson(updated)));
    }

    private void cancelProposal(Context ctx) {
        String id = ctx.pathParam("id");
        boolean cancelled = service.cancelProposal(id);
        if (!cancelled) {
            ctx.status(404).json(DesktopErrors.payload(ctx, "error.scheduled.notFound", Map.of()));
            return;
        }
        ctx.json(Map.of("cancelled", true));
    }

    @FunctionalInterface
    private interface Action {
        void run(Context ctx) throws IOException;
    }

    private void run(Context ctx, boolean mutation, Action action) {
        ctx.header("Cache-Control", "no-store");
        if (!Boolean.TRUE.equals(ctx.attribute("selfanalyst.managedDesktop"))) {
            ctx.status(403).json(Map.of("error", "managed_desktop_required"));
            return;
        }
        if (mutation && !sameOriginLoopback(ctx)) {
            ctx.status(403).json(Map.of("error", "cross_origin_rejected"));
            return;
        }
        if (service == null) {
            ctx.status(503).json(DesktopErrors.payload(ctx, "error.scheduled.unavailable", Map.of()));
            return;
        }
        try {
            action.run(ctx);
        } catch (IllegalArgumentException bad) {
            String msg = Objects.toString(bad.getMessage(), "");
            if ("scheduled_task_not_found".equals(msg) || "scheduled_proposal_not_found".equals(msg)) {
                ctx.status(404).json(DesktopErrors.payload(ctx, "error.scheduled.notFound", Map.of()));
            } else if ("scheduled_mcp_grant_invalid".equals(msg)) {
                ctx.status(409).json(DesktopErrors.payload(ctx, "error.scheduled.mcpGrantInvalid", Map.of()));
            } else if ("target_session_required".equals(msg)) {
                ctx.status(400).json(DesktopErrors.payload(ctx, "error.scheduled.targetSessionRequired", Map.of()));
            } else {
                ctx.status(400).json(DesktopErrors.payload(ctx, "error.invalidRequest", Map.of("detail", msg)));
            }
        } catch (IllegalStateException conflict) {
            String msg = Objects.toString(conflict.getMessage(), "");
            if (Set.of("scheduled_task_running", "scheduled_task_busy", "scheduled_task_not_draft",
                    "scheduled_task_draft_unconfirmed", "scheduled_proposal_not_pending").contains(msg)) {
                ctx.status(409).json(DesktopErrors.payload(ctx, "error.scheduled.conflict", Map.of("detail", msg)));
            } else {
                ctx.status(500).json(DesktopErrors.payload(ctx, "error.generic", Map.of("detail", msg)));
            }
        } catch (IOException bodyError) {
            String msg = Objects.toString(bodyError.getMessage(), "Invalid JSON body");
            int status = "body_too_large".equals(msg) ? 413 : 400;
            ctx.status(status).json(DesktopErrors.payload(ctx, "error.invalidRequest", Map.of("detail", msg)));
        }
    }

    private static boolean sameOriginLoopback(Context ctx) {
        String origin = ctx.header("Origin");
        String host = ctx.header("Host");
        if (origin != null && !origin.isBlank() && host != null && !host.isBlank()) {
            if (!origin.equalsIgnoreCase("http://" + host) && !origin.equalsIgnoreCase("https://" + host)) {
                return false;
            }
        }
        String fetchSite = ctx.header("Sec-Fetch-Site");
        return fetchSite == null || fetchSite.isBlank() || Set.of("same-origin", "none").contains(fetchSite);
    }

    private static JsonNode readBody(Context ctx, Set<String> allowedFields) throws IOException {
        byte[] raw = ctx.bodyAsBytes();
        if (raw.length > MAX_BODY_BYTES) {
            throw new IOException("body_too_large");
        }
        JsonNode node = STRICT_JSON.readValue(new String(raw, StandardCharsets.UTF_8));
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Request body must be a JSON object");
        }
        node.fieldNames().forEachRemaining(field -> {
            if (!allowedFields.contains(field)) {
                throw new IllegalArgumentException("Unsupported field: " + field);
            }
        });
        return node;
    }

    private static JsonNode readOptionalBody(Context ctx, Set<String> allowedFields) throws IOException {
        byte[] raw = ctx.bodyAsBytes();
        if (raw.length == 0) {
            return DesktopChatJson.MAPPER.createObjectNode();
        }
        return readBody(ctx, allowedFields);
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || !v.isTextual() || v.textValue().isBlank()) {
            throw new IllegalArgumentException("Missing text field: " + field);
        }
        return v.textValue();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) return null;
        if (!v.isTextual()) throw new IllegalArgumentException("Field must be string: " + field);
        return v.textValue();
    }

    private static JsonNode requiredObject(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || !v.isObject()) {
            throw new IllegalArgumentException("Field must be object: " + field);
        }
        return v;
    }

    private static int requireInt(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || !v.isIntegralNumber() || !v.canConvertToInt()) {
            throw new IllegalArgumentException("Field must be integer: " + field);
        }
        return v.intValue();
    }

    private static List<ScheduledToolGrant> parseGrants(JsonNode node) {
        if (node == null || node.isNull()) return List.of();
        if (!node.isArray()) throw new IllegalArgumentException("allowedMcpTools must be an array");
        if (node.size() > ScheduledTaskStore.MAX_MCP_GRANTS) {
            throw new IllegalArgumentException("allowedMcpTools exceeds limit");
        }
        List<ScheduledToolGrant> grants = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isObject()) throw new IllegalArgumentException("Invalid MCP grant entry");
            String sourceId = requiredText(item, "sourceId");
            String toolName = requiredText(item, "toolName");
            String digest = requiredText(item, "definitionDigest");
            JsonNode revNode = item.get("approvedConfigRevision");
            if (revNode == null || !revNode.isIntegralNumber() || !revNode.canConvertToLong()) {
                throw new IllegalArgumentException("approvedConfigRevision is required");
            }
            int maxCalls = item.hasNonNull("maxCallsPerRun")
                    ? requireInt(item, "maxCallsPerRun")
                    : ScheduledTaskStore.DEFAULT_MAX_CALLS_PER_RUN;
            grants.add(new ScheduledToolGrant(sourceId, toolName, digest, revNode.longValue(), maxCalls));
        }
        return List.copyOf(grants);
    }

    private static int parseQueryInt(String raw, int defaultValue, int min, int max) {
        if (raw == null || raw.isBlank()) return defaultValue;
        try {
            int val = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, val));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static Map<String, Object> taskJson(ScheduledTask task) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", task.id());
        m.put("name", task.name());
        m.put("prompt", task.prompt());
        m.put("status", task.status().name());
        m.put("scheduleKind", task.scheduleKind().wireValue());
        m.put("scheduleSpec", task.scheduleSpec());
        m.put("timezone", task.timezone());
        m.put("misfirePolicy", task.misfirePolicy().wireValue());
        m.put("misfireWindowMinutes", task.misfireWindowMinutes());
        m.put("deliveryMode", task.deliveryMode().wireValue());
        m.put("targetSessionId", task.targetSessionId());
        m.put("sourceSessionId", task.sourceSessionId());
        m.put("sourceTurnId", task.sourceTurnId());
        m.put("allowedMcpTools", task.allowedMcpTools());
        m.put("nextRunAt", task.nextRunAt() == null ? null : task.nextRunAt().toString());
        m.put("lastRunAt", task.lastRunAt() == null ? null : task.lastRunAt().toString());
        m.put("lastRunStatus", task.lastRunStatus() == null ? null : task.lastRunStatus().name());
        m.put("lastErrorCode", task.lastErrorCode());
        m.put("createdAt", task.createdAt() == null ? null : task.createdAt().toString());
        m.put("updatedAt", task.updatedAt() == null ? null : task.updatedAt().toString());
        return m;
    }

    private static Map<String, Object> proposalJson(ScheduledTaskProposal proposal) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", proposal.id());
        m.put("action", proposal.action().wireValue());
        m.put("taskId", proposal.taskId());
        m.put("status", proposal.status().name());
        m.put("sourceSessionId", proposal.sourceSessionId());
        m.put("sourceTurnId", proposal.sourceTurnId());
        m.put("payload", proposal.payload());
        m.put("createdAt", proposal.createdAt().toString());
        m.put("updatedAt", proposal.updatedAt().toString());
        return m;
    }

    private static Map<String, Object> runJson(ScheduledTaskRun run) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", run.id());
        m.put("taskId", run.taskId());
        m.put("scheduledFor", run.scheduledFor() == null ? null : run.scheduledFor().toString());
        m.put("triggerType", run.triggerType().name());
        m.put("status", run.status().name());
        m.put("resultSessionId", run.resultSessionId());
        m.put("resultUserMsgId", run.resultUserMsgId());
        m.put("resultAssistantMsgId", run.resultAssistantMsgId());
        m.put("errorCode", run.errorCode());
        m.put("errorMessage", run.errorMessage());
        m.put("startedAt", run.startedAt().toString());
        m.put("finishedAt", run.finishedAt() == null ? null : run.finishedAt().toString());
        return m;
    }
}
