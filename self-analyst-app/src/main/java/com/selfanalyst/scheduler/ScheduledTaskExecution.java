package com.selfanalyst.scheduler;

/**
 * Trusted server-injected execution context for scheduled task tools during a desktop chat turn.
 * Model parameters can never supply or override session/turn ownership (SPEC-AGT-SCH-001).
 */
public record ScheduledTaskExecution(String sessionId, String userMessageId, boolean managedDesktop) {
}
