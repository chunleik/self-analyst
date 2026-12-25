package com.selfanalyst.agent;

/** Injected via RuntimeContext so the model can only inspect attachments belonging to the current session. */
public record ChatAttachmentExecution(String sessionId, boolean managed) {
}
