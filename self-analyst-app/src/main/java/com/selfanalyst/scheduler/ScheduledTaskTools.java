package com.selfanalyst.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalAction;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTask;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskProposal;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskRun;
import com.selfanalyst.scheduler.ScheduledTaskModels.TaskStatus;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Native Agent tools for proposing and inspecting scheduled tasks (SPEC-SCH-001, SPEC-AGT-SCH-001).
 * Models can only create DRAFT proposals; activation requires explicit managed desktop confirmation.
 */
public final class ScheduledTaskTools {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ScheduledTaskStore store;
    private final Clock clock;
    private final Function<String, ScheduledTaskRun> manualRunTrigger;

    public ScheduledTaskTools(ScheduledTaskStore store) {
        this(store, Clock.systemDefaultZone(), null);
    }

    public ScheduledTaskTools(ScheduledTaskStore store, Clock clock) {
        this(store, clock, null);
    }

    public ScheduledTaskTools(
            ScheduledTaskStore store,
            Clock clock,
            Function<String, ScheduledTaskRun> manualRunTrigger) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.manualRunTrigger = manualRunTrigger;
    }

    @Tool(name = "propose_scheduled_task",
            description = "在当前受管桌面会话中创建一个待确认的定时任务草稿（DRAFT），绝不直接启用。"
                    + "创建后前端会在你的回复下方展示确认卡片，由用户核对时间、提示词、投放方式和外部 MCP 预授权后手动点击确认启用。"
                    + "scheduleKind 支持 once|daily|weekdays|weekly|monthly|cron；"
                    + "scheduleSpecJson 示例：daily/weekdays 为 {\"hour\":15,\"minute\":5}，"
                    + "weekly 为 {\"daysOfWeek\":[1,3,5],\"hour\":15,\"minute\":5}，"
                    + "monthly 为 {\"dayOfMonth\":1,\"hour\":9,\"minute\":0}，"
                    + "once 为 {\"runAt\":\"2026-12-25T20:00\"}，"
                    + "cron 为 {\"expression\":\"5 15 * * 1-5\"}。"
                    + "deliveryMode 可选 bound_session（默认，写入当前会话）或 new_session_per_run。"
                    + "misfirePolicy 可选 catch_up_once（默认，2小时内补跑1次）或 skip。"
                    + "若任务涉及股市等可能休市的场景，请在 prompt 中提醒休市日简短说明休市即可。")
    public Mono<Map<String, Object>> proposeScheduledTask(
            @ToolParam(name = "name", description = "简洁的任务名称，如：每日A股收盘总结") String name,
            @ToolParam(name = "prompt", description = "定时触发时发给助手执行的完整指令") String prompt,
            @ToolParam(name = "scheduleKind", description = "触发类型：once|daily|weekdays|weekly|monthly|cron") String scheduleKind,
            @ToolParam(name = "scheduleSpecJson", description = "触发规则 JSON 字符串") String scheduleSpecJson,
            @ToolParam(name = "timezone", description = "可选 IANA 时区，默认本机时区", required = false) String timezone,
            @ToolParam(name = "deliveryMode", description = "可选：bound_session 或 new_session_per_run", required = false) String deliveryMode,
            @ToolParam(name = "misfirePolicy", description = "可选：catch_up_once 或 skip", required = false) String misfirePolicy,
            ScheduledTaskExecution execution) {
        return Mono.fromCallable(() -> {
            if (execution == null || !execution.managedDesktop()
                    || execution.sessionId() == null || execution.sessionId().isBlank()) {
                throw new IllegalArgumentException("当前聊天没有受管桌面定时任务上下文");
            }
            ScheduleKind kind = ScheduleKind.parse(scheduleKind);
            JsonNode spec;
            try {
                spec = MAPPER.readTree(scheduleSpecJson == null ? "" : scheduleSpecJson);
            } catch (Exception e) {
                throw new IllegalArgumentException("scheduleSpecJson 不是合法 JSON");
            }
            ZoneId zone = ScheduleCalculator.parseZone(timezone);
            ScheduleCalculator.validate(kind, spec, zone);
            DeliveryMode delivery = DeliveryMode.parse(deliveryMode);
            MisfirePolicy misfire = MisfirePolicy.parse(misfirePolicy);
            Instant now = clock.instant();
            Instant previewNext = ScheduleCalculator.nextRunAfter(kind, spec, zone, now).orElse(null);
            String targetSession = delivery == DeliveryMode.BOUND_SESSION ? execution.sessionId() : null;

            // Always create DRAFT with empty allowedMcpTools; user confirms & grants MCP in managed UI.
            ScheduledTask draft = store.createTask(
                    name, prompt, TaskStatus.DRAFT, kind, spec, zone.getId(),
                    misfire, ScheduledTaskStore.DEFAULT_MISFIRE_WINDOW_MINUTES,
                    delivery, targetSession, execution.sessionId(), execution.userMessageId(),
                    List.of(), previewNext, now);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", draft.id());
            result.put("status", draft.status().name());
            result.put("name", draft.name());
            result.put("scheduleKind", draft.scheduleKind().wireValue());
            result.put("timezone", draft.timezone());
            result.put("deliveryMode", draft.deliveryMode().wireValue());
            result.put("misfirePolicy", draft.misfirePolicy().wireValue());
            result.put("nextPreviewRunAt", draft.nextRunAt() == null ? null : draft.nextRunAt().toString());
            result.put("requiresUserConfirmation", true);
            return result;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Tool(name = "propose_scheduled_task_update",
            description = "在当前受管桌面会话中创建一个待确认的定时任务修改提案（UPDATE），绝不直接改动原任务。"
                    + "可用于修改任务名称、提示词、触发规则、时区、投放方式、错过补跑策略，或暂停/恢复任务（status 传 PAUSED 或 ENABLED）。"
                    + "请先通过 list_scheduled_tasks 获取目标 taskId；未提供的可选参数将沿用原任务配置。"
                    + "创建后前端会在你的回复下方展示确认卡片，由用户核对后点击确认修改。")
    public Mono<Map<String, Object>> proposeScheduledTaskUpdate(
            @ToolParam(name = "taskId", description = "目标定时任务 ID（通过 list_scheduled_tasks 获取）") String taskId,
            @ToolParam(name = "name", description = "可选：新任务名称", required = false) String name,
            @ToolParam(name = "prompt", description = "可选：新执行提示词", required = false) String prompt,
            @ToolParam(name = "status", description = "可选：ENABLED 或 PAUSED", required = false) String status,
            @ToolParam(name = "scheduleKind", description = "可选：once|daily|weekdays|weekly|monthly|cron", required = false) String scheduleKind,
            @ToolParam(name = "scheduleSpecJson", description = "可选：新触发规则 JSON 字符串", required = false) String scheduleSpecJson,
            @ToolParam(name = "timezone", description = "可选：新 IANA 时区", required = false) String timezone,
            @ToolParam(name = "deliveryMode", description = "可选：bound_session 或 new_session_per_run", required = false) String deliveryMode,
            @ToolParam(name = "misfirePolicy", description = "可选：catch_up_once 或 skip", required = false) String misfirePolicy,
            ScheduledTaskExecution execution) {
        return Mono.fromCallable(() -> {
            requireManagedTurn(execution);
            ScheduledTask existing = store.getTask(taskId)
                    .orElseThrow(() -> new IllegalArgumentException("scheduled_task_not_found"));
            if (existing.status() == TaskStatus.DRAFT) {
                throw new IllegalArgumentException("该定时任务仍是未确认草稿，请直接在原草稿确认卡片上修改并确认启用，或取消草稿");
            }
            String finalName = (name != null && !name.isBlank()) ? name.trim() : existing.name();
            String finalPrompt = (prompt != null && !prompt.isBlank()) ? prompt.trim() : existing.prompt();
            TaskStatus finalStatus = (status != null && !status.isBlank()) ? TaskStatus.parse(status) : existing.status();
            if (finalStatus == TaskStatus.DRAFT) {
                throw new IllegalArgumentException("不能将已有定时任务修改为 DRAFT 状态");
            }
            ScheduleKind finalKind = (scheduleKind != null && !scheduleKind.isBlank())
                    ? ScheduleKind.parse(scheduleKind) : existing.scheduleKind();
            JsonNode finalSpec = existing.scheduleSpec();
            if (scheduleSpecJson != null && !scheduleSpecJson.isBlank()) {
                try {
                    finalSpec = MAPPER.readTree(scheduleSpecJson);
                } catch (Exception e) {
                    throw new IllegalArgumentException("scheduleSpecJson 不是合法 JSON");
                }
            }
            ZoneId zone = (timezone != null && !timezone.isBlank())
                    ? ScheduleCalculator.parseZone(timezone) : ScheduleCalculator.parseZone(existing.timezone());
            DeliveryMode finalDelivery = (deliveryMode != null && !deliveryMode.isBlank())
                    ? DeliveryMode.parse(deliveryMode) : existing.deliveryMode();
            MisfirePolicy finalMisfire = (misfirePolicy != null && !misfirePolicy.isBlank())
                    ? MisfirePolicy.parse(misfirePolicy) : existing.misfirePolicy();

            ScheduledTaskStore.validateTaskFields(
                    finalName, finalPrompt, finalKind, finalSpec, zone.getId(),
                    existing.misfireWindowMinutes(), existing.allowedMcpTools());

            String finalTarget = finalDelivery == DeliveryMode.NEW_SESSION_PER_RUN
                    ? null
                    : (existing.targetSessionId() != null && !existing.targetSessionId().isBlank()
                            ? existing.targetSessionId() : execution.sessionId());
            Instant now = clock.instant();
            Instant previewNext = finalStatus == TaskStatus.ENABLED
                    ? ScheduleCalculator.nextRunAfter(finalKind, finalSpec, zone, now).orElse(null)
                    : null;

            ObjectNode payload = MAPPER.createObjectNode();
            payload.put("name", finalName);
            payload.put("prompt", finalPrompt);
            payload.put("status", finalStatus.name());
            payload.put("scheduleKind", finalKind.wireValue());
            payload.set("scheduleSpec", finalSpec);
            payload.put("timezone", zone.getId());
            payload.put("misfirePolicy", finalMisfire.wireValue());
            payload.put("deliveryMode", finalDelivery.wireValue());
            if (finalTarget != null) {
                payload.put("targetSessionId", finalTarget);
            }
            payload.put("previousName", existing.name());
            payload.put("previousStatus", existing.status().name());

            ScheduledTaskProposal proposal = store.createProposal(
                    ProposalAction.UPDATE, existing.id(),
                    execution.sessionId(), execution.userMessageId(), payload, now);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("proposalId", proposal.id());
            result.put("action", proposal.action().wireValue());
            result.put("taskId", existing.id());
            result.put("status", proposal.status().name());
            result.put("name", finalName);
            result.put("targetStatus", finalStatus.name());
            result.put("scheduleKind", finalKind.wireValue());
            result.put("timezone", zone.getId());
            result.put("deliveryMode", finalDelivery.wireValue());
            result.put("nextPreviewRunAt", previewNext == null ? null : previewNext.toString());
            result.put("requiresUserConfirmation", true);
            return result;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Tool(name = "propose_scheduled_task_delete",
            description = "在当前受管桌面会话中创建一个待确认的定时任务删除提案（DELETE），绝不直接删除任务。"
                    + "请先通过 list_scheduled_tasks 获取目标 taskId。"
                    + "创建后前端会在你的回复下方展示确认卡片，由用户点击确认删除后才会执行删除。")
    public Mono<Map<String, Object>> proposeScheduledTaskDelete(
            @ToolParam(name = "taskId", description = "目标定时任务 ID（通过 list_scheduled_tasks 获取）") String taskId,
            ScheduledTaskExecution execution) {
        return Mono.fromCallable(() -> {
            requireManagedTurn(execution);
            ScheduledTask existing = store.getTask(taskId)
                    .orElseThrow(() -> new IllegalArgumentException("scheduled_task_not_found"));
            Instant now = clock.instant();

            ObjectNode payload = MAPPER.createObjectNode();
            payload.put("name", existing.name());
            payload.put("status", existing.status().name());
            payload.put("scheduleKind", existing.scheduleKind().wireValue());
            payload.set("scheduleSpec", existing.scheduleSpec());
            payload.put("timezone", existing.timezone());
            payload.put("deliveryMode", existing.deliveryMode().wireValue());

            ScheduledTaskProposal proposal = store.createProposal(
                    ProposalAction.DELETE, existing.id(),
                    execution.sessionId(), execution.userMessageId(), payload, now);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("proposalId", proposal.id());
            result.put("action", proposal.action().wireValue());
            result.put("taskId", existing.id());
            result.put("name", existing.name());
            result.put("status", proposal.status().name());
            result.put("requiresUserConfirmation", true);
            return result;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Tool(name = "run_scheduled_task",
            description = "在当前受管桌面会话中立即触发一次已有定时任务（MANUAL）。"
                    + "请先通过 list_scheduled_tasks 获取目标 taskId。"
                    + "仅支持触发已确认的非草稿定时任务，且同一时刻只能运行一个定时任务；"
                    + "触发后会在后台隔离上下文中执行，并按任务配置将结果交付到目标会话或新建会话。")
    public Mono<Map<String, Object>> runScheduledTask(
            @ToolParam(name = "taskId", description = "目标定时任务 ID（通过 list_scheduled_tasks 获取）") String taskId,
            ScheduledTaskExecution execution) {
        return Mono.fromCallable(() -> {
            requireManagedTurn(execution);
            if (manualRunTrigger == null) {
                throw new IllegalStateException("scheduled_task_service_unavailable");
            }
            ScheduledTask task = store.getTask(taskId)
                    .orElseThrow(() -> new IllegalArgumentException("scheduled_task_not_found"));
            ScheduledTaskRun run = manualRunTrigger.apply(task.id());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("runId", run.id());
            result.put("taskId", task.id());
            result.put("taskName", task.name());
            result.put("triggerType", run.triggerType().name());
            result.put("status", run.status().name());
            result.put("deliveryMode", task.deliveryMode().wireValue());
            result.put("targetSessionId", task.targetSessionId());
            result.put("deliveredToCurrentSession",
                    task.deliveryMode() == DeliveryMode.BOUND_SESSION
                            && execution.sessionId().equals(task.targetSessionId()));
            return result;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static void requireManagedTurn(ScheduledTaskExecution execution) {
        if (execution == null || !execution.managedDesktop()
                || execution.sessionId() == null || execution.sessionId().isBlank()
                || execution.userMessageId() == null || execution.userMessageId().isBlank()) {
            throw new IllegalArgumentException("当前聊天没有受管桌面定时任务上下文");
        }
    }

    @Tool(name = "list_scheduled_tasks", readOnly = true,
            description = "只读查看当前已保存的定时任务列表、状态、触发规则、提示词、下次运行时间和最近运行记录。")
    public Mono<Map<String, Object>> listScheduledTasks() {
        return Mono.fromCallable(() -> {
            List<Map<String, Object>> summaries = store.listTasks().stream().map(task -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", task.id());
                row.put("name", task.name());
                row.put("prompt", task.prompt());
                row.put("status", task.status().name());
                row.put("scheduleKind", task.scheduleKind().wireValue());
                row.put("scheduleSpec", task.scheduleSpec());
                row.put("timezone", task.timezone());
                row.put("misfirePolicy", task.misfirePolicy().wireValue());
                row.put("deliveryMode", task.deliveryMode().wireValue());
                row.put("targetSessionId", task.targetSessionId());
                row.put("nextRunAt", task.nextRunAt() == null ? null : task.nextRunAt().toString());
                row.put("lastRunAt", task.lastRunAt() == null ? null : task.lastRunAt().toString());
                row.put("lastRunStatus", task.lastRunStatus() == null ? null : task.lastRunStatus().name());
                row.put("lastErrorCode", task.lastErrorCode());
                List<Map<String, Object>> recentRuns = store.listRuns(task.id(), 5, 0).stream().map(run -> {
                    Map<String, Object> runRow = new LinkedHashMap<>();
                    runRow.put("id", run.id());
                    runRow.put("triggerType", run.triggerType().name());
                    runRow.put("status", run.status().name());
                    runRow.put("startedAt", run.startedAt() == null ? null : run.startedAt().toString());
                    runRow.put("finishedAt", run.finishedAt() == null ? null : run.finishedAt().toString());
                    runRow.put("errorCode", run.errorCode());
                    return runRow;
                }).toList();
                row.put("recentRuns", recentRuns);
                return row;
            }).toList();
            return Map.<String, Object>of("tasks", summaries, "total", summaries.size());
        }).subscribeOn(Schedulers.boundedElastic());
    }
}
