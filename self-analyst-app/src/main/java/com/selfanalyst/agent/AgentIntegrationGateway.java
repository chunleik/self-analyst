package com.selfanalyst.agent;

import io.agentscope.core.tool.AgentTool;
import java.util.List;
import java.util.Map;

/** Server-owned per-turn integration surface. No model-supplied field grants permission. */
public interface AgentIntegrationGateway {
    record TurnContext(String sessionId, String turnId, boolean managedDesktop, String modelTarget) {}
    record ScheduledToolGrant(String sourceId, String toolName, String definitionDigest,
                              long approvedConfigRevision, int maxCallsPerRun) {}
    record PreAuthorizableTool(String sourceId, String toolName, String description,
                               String definitionDigest, long configRevision) {}
    List<AgentTool> snapshot(TurnContext turn);
    default List<AgentTool> snapshotScheduled(TurnContext turn, List<ScheduledToolGrant> grants) { return List.of(); }
    default boolean validateScheduledGrants(List<ScheduledToolGrant> grants) { return grants == null || grants.isEmpty(); }
    default List<PreAuthorizableTool> preAuthorizableMcpTools() { return List.of(); }
    default void requestModelConsent(TurnContext turn) {
        throw new com.selfanalyst.integrations.policy.MailSessionPolicy.ModelConsentRequiredException();
    }
    void approveNative(TurnContext turn, String toolName, Map<String, Object> arguments);
    default void endTurn(TurnContext turn) {}
}
