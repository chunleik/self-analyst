package com.selfanalyst.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import com.selfanalyst.agent.AgentIntegrationGateway;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Domain models and enums for chat-managed scheduled tasks (SPEC-SCH-*).
 */
public final class ScheduledTaskModels {

    private ScheduledTaskModels() {}

    public enum TaskStatus {
        DRAFT, ENABLED, PAUSED;

        public static TaskStatus parse(String value) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("status is required");
            }
            return TaskStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }
    }

    public enum ScheduleKind {
        ONCE, DAILY, WEEKDAYS, WEEKLY, MONTHLY, CRON;

        public static ScheduleKind parse(String value) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("scheduleKind is required");
            }
            return ScheduleKind.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }

        public String wireValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum MisfirePolicy {
        CATCH_UP_ONCE, SKIP;

        public static MisfirePolicy parse(String value) {
            if (value == null || value.isBlank()) {
                return CATCH_UP_ONCE;
            }
            return MisfirePolicy.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }

        public String wireValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum DeliveryMode {
        BOUND_SESSION, NEW_SESSION_PER_RUN;

        public static DeliveryMode parse(String value) {
            if (value == null || value.isBlank()) {
                return BOUND_SESSION;
            }
            return DeliveryMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }

        public String wireValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum TriggerType {
        SCHEDULED, CATCH_UP, MANUAL;

        public static TriggerType parse(String value) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("triggerType is required");
            }
            return TriggerType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }
    }

    public enum RunStatus {
        RUNNING,
        SUCCEEDED,
        FAILED,
        CANCELLED,
        SKIPPED_BUSY,
        SKIPPED_BUDGET,
        SKIPPED_QUOTA,
        SKIPPED_LLM_UNAVAILABLE,
        SKIPPED_AUTH_REVOKED;

        public static RunStatus parse(String value) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("runStatus is required");
            }
            return RunStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }
    }

    public record ScheduledTask(
            String id,
            String name,
            String prompt,
            TaskStatus status,
            ScheduleKind scheduleKind,
            JsonNode scheduleSpec,
            String timezone,
            MisfirePolicy misfirePolicy,
            int misfireWindowMinutes,
            DeliveryMode deliveryMode,
            String targetSessionId,
            String sourceSessionId,
            String sourceTurnId,
            List<AgentIntegrationGateway.ScheduledToolGrant> allowedMcpTools,
            Instant nextRunAt,
            Instant lastRunAt,
            RunStatus lastRunStatus,
            String lastErrorCode,
            Instant createdAt,
            Instant updatedAt
    ) {
        public ScheduledTask {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(prompt, "prompt");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(scheduleKind, "scheduleKind");
            Objects.requireNonNull(scheduleSpec, "scheduleSpec");
            Objects.requireNonNull(timezone, "timezone");
            Objects.requireNonNull(misfirePolicy, "misfirePolicy");
            Objects.requireNonNull(deliveryMode, "deliveryMode");
            allowedMcpTools = allowedMcpTools == null ? List.of() : List.copyOf(allowedMcpTools);
        }
    }

    public record ScheduledTaskRun(
            String id,
            String taskId,
            Instant scheduledFor,
            TriggerType triggerType,
            RunStatus status,
            String resultSessionId,
            String resultUserMsgId,
            String resultAssistantMsgId,
            String errorCode,
            String errorMessage,
            Instant startedAt,
            Instant finishedAt
    ) {
        public ScheduledTaskRun {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(triggerType, "triggerType");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(startedAt, "startedAt");
        }
    }

    public enum ProposalAction {
        UPDATE, DELETE;

        public static ProposalAction parse(String value) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("action is required");
            }
            return ProposalAction.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }

        public String wireValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum ProposalStatus {
        PENDING, APPLIED, CANCELLED;

        public static ProposalStatus parse(String value) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("proposal status is required");
            }
            return ProposalStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }
    }

    public record ScheduledTaskProposal(
            String id,
            ProposalAction action,
            String taskId,
            ProposalStatus status,
            String sourceSessionId,
            String sourceTurnId,
            JsonNode payload,
            Instant createdAt,
            Instant updatedAt
    ) {
        public ScheduledTaskProposal {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(sourceSessionId, "sourceSessionId");
            Objects.requireNonNull(sourceTurnId, "sourceTurnId");
            Objects.requireNonNull(payload, "payload");
            Objects.requireNonNull(createdAt, "createdAt");
            Objects.requireNonNull(updatedAt, "updatedAt");
        }
    }
}
