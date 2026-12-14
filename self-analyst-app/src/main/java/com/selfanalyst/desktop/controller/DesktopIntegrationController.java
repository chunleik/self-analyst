package com.selfanalyst.desktop.controller;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.selfanalyst.integrations.IntegrationStore;
import com.selfanalyst.mcp.McpManager;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.io.IOException;
import java.util.*;
import java.util.function.Supplier;

/** Sensitive setup is available only through the authenticated managed desktop, not legacy localhost. */
public final class DesktopIntegrationController {
    // Preserve duplicate/trailing checks before the nested configuration is converted to a tree.
    // Do not change the shared chat mapper's behavior for unrelated routes.
    private static final ObjectReader REQUEST_JSON = DesktopChatJson.MAPPER.readerFor(JsonNode.class)
            .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final McpManager manager;
    private final Supplier<String> modelTarget;
    public DesktopIntegrationController(McpManager manager, Supplier<String> modelTarget) {
        this.manager = manager; this.modelTarget = modelTarget;
    }
    public void register(RoutesConfig app) {
        String base = "/desktop/integrations";
        app.get(base, ctx -> run(ctx, () -> snapshot(ctx)));
        app.put(base, ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "expectedRevision", "config");
            manager.save(revision(body), IntegrationStore.parse(required(body,"config").toString())); snapshot(ctx);
        }));
        app.post(base + "/credential", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "kind", "id", "secret", "persist", "expectedRevision");
            String secret = string(body,"secret");
            if (secret.isEmpty() || secret.length() > 2048) throw new IllegalArgumentException();
            manager.credential(revision(body), string(body,"id"), secret.toCharArray(), bool(body,"persist")); snapshot(ctx);
        }));
        app.post(base + "/mail/folders", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "id", "expectedRevision", "requestId", "secret");
            String secret = body.has("secret") ? string(body, "secret") : null;
            if (secret != null && (secret.isEmpty() || secret.length() > 2048)) throw new IllegalArgumentException();
            ctx.json(manager.discoverMailFolders(revision(body), string(body, "id"), string(body, "requestId"),
                    secret == null ? null : secret.toCharArray()));
        }));
        app.post(base + "/mail/folders/cancel", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "id", "requestId");
            manager.cancelMailFolderDiscovery(string(body, "id"), string(body, "requestId"));
            ctx.json(Map.of("cancelled", true));
        }));
        app.post(base + "/mail/activate", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "id", "expectedRevision", "disclosureVersion", "modelTarget", "secret");
            JsonNode disclosure = body.get("disclosureVersion");
            if (disclosure == null || !disclosure.isIntegralNumber() || !disclosure.canConvertToInt()
                    || disclosure.intValue() != 1) throw new IOException("mail_activation_confirmation_required");
            String shownTarget = string(body, "modelTarget");
            String secret = body.has("secret") ? string(body, "secret") : null;
            manager.activateMail(revision(body), string(body, "id"), disclosure.intValue(), shownTarget,
                    secret == null ? null : secret.toCharArray(), modelTarget);
            snapshot(ctx);
        }));
        app.post(base + "/disconnect", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "kind", "id", "expectedRevision");
            manager.disconnect(revision(body), string(body,"id")); snapshot(ctx);
        }));
        app.post(base + "/delete", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "kind", "id", "expectedRevision");
            synchronized (manager) {
                manager.delete(revision(body), string(body, "kind"), string(body, "id"));
                snapshot(ctx);
            }
        }));
        app.post(base + "/test", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "kind", "id", "expectedRevision");
            String id = string(body, "id");
            manager.test(string(body, "kind"), id, diagnosticRevision(ctx, body, id));
            snapshot(ctx);
        }));
        app.post(base + "/discover", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "serverId", "expectedRevision");
            String id = string(body, "serverId");
            manager.discover(id, diagnosticRevision(ctx, body, id));
            snapshot(ctx);
        }));
        app.post(base + "/tools/approve", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "serverId", "toolName", "digest", "expectedRevision");
            manager.approveTool(revision(body),string(body,"serverId"),string(body,"toolName"),string(body,"digest")); snapshot(ctx);
        }));
        app.get(base + "/approvals", ctx -> run(ctx, () -> ctx.json(Map.of("approvals",manager.approvals().pending(ctx.queryParam("sessionId"))))));
        app.post(base + "/approvals/{id}", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "decision", "sessionId", "turnId");
            String decision = string(body,"decision");
            if (!Set.of("approve", "reject").contains(decision)) throw new IllegalArgumentException();
            if (!manager.approvals().decide(ctx.pathParam("id"),string(body,"sessionId"),string(body,"turnId"),decision.equals("approve"))) {
                ctx.status(409).json(Map.of("error","approval_expired_or_changed")); return;
            }
            ctx.json(Map.of("accepted",true));
        }));
        app.get(base + "/export", ctx -> run(ctx, () -> ctx.contentType("application/json").result(manager.exportMetadata())));
        app.post(base + "/import", ctx -> run(ctx, () -> {
            JsonNode body = body(ctx, "expectedRevision", "config");
            manager.importMetadata(revision(body),required(body,"config").toString()); snapshot(ctx);
        }));
    }
    private void snapshot(Context ctx) {
        Map<String, Object> snapshot;
        // Share the mutation monitor for the entire capture. Otherwise a GET can read old
        // metadata, wait for an activation's credential lock, then return that stale snapshot.
        synchronized (manager) {
            snapshot = Map.of("config", manager.config(), "statuses", manager.statuses(),
                    "persistentCredentialsSupported", com.sun.jna.Platform.isWindows(),
                    "credentialCleanupPending", manager.credentialCleanupPending(),
                    "modelTarget", Objects.toString(modelTarget.get(), ""));
        }
        ctx.json(snapshot);
    }
    @FunctionalInterface private interface Action { void run() throws IOException; }
    private void run(Context ctx, Action action) {
        ctx.header("Cache-Control", "no-store");
        if (!Boolean.TRUE.equals(ctx.attribute("selfanalyst.managedDesktop"))) {
            ctx.status(403).json(Map.of("error","managed_desktop_required")); return;
        }
        try { action.run(); }
        catch (IOException failure) {
            String code = Objects.toString(failure.getMessage(), "");
            Set<String> safe = Set.of("revision_conflict", "mail_activation_confirmation_required",
                    "mail_activation_required", "mail_metadata_authorization_immutable", "model_target_unavailable",
                    "model_target_changed", "mail_credential_required", "persistent_credentials_unavailable",
                    "mail_activation_outcome_uncertain", "mail_discovery_busy",
                    "credential_write_failed", "credential_read_failed", "credential_verification_failed",
                    "invalid_credential", "credential_limit", "stdio_review_required");
            ctx.status(Set.of("revision_conflict", "model_target_changed", "mail_discovery_busy").contains(code) ? 409 : 400)
                    .json(Map.of("error", safe.contains(code) ? code : "integration_operation_failed",
                            "credentialCleanupPending", manager.credentialCleanupPending()));
        } catch (com.selfanalyst.mail.MailException failure) {
            ctx.status(400).json(Map.of("error", failure.code().name().toLowerCase(java.util.Locale.ROOT)));
        } catch (SecurityException failure) { ctx.status(403).json(Map.of("error", "integration_authorization_required")); }
        catch (RuntimeException failure) { ctx.status(400).json(Map.of("error", "integration_operation_failed",
                "credentialCleanupPending", manager.credentialCleanupPending())); }
    }
    private Long diagnosticRevision(Context ctx, JsonNode body, String id) throws IOException {
        var snapshot = manager.config();
        Long expected = body.has("expectedRevision") ? revision(body) : null;
        if (expected != null && snapshot.revision() != expected) throw new IOException("revision_conflict");
        if (snapshot.mcpServers().stream().anyMatch(row -> row.id().equals(id) && row.transport().equals("stdio"))) {
            String origin = ctx.header("Origin");
            String fetchSite = ctx.header("Sec-Fetch-Site");
            if (expected == null || origin != null && !origin.equalsIgnoreCase("http://" + ctx.header("Host"))
                    || fetchSite != null && !Set.of("same-origin", "none").contains(fetchSite))
                throw new IOException("stdio_review_required");
        }
        return expected;
    }

    private static JsonNode body(Context ctx, String... allowed) throws IOException {
        JsonNode node = REQUEST_JSON.readValue(DesktopChatJson.readBoundedBody(ctx));
        if (node == null || !node.isObject()) throw new IllegalArgumentException();
        Set<String> fields = Set.of(allowed);
        node.fieldNames().forEachRemaining(name -> { if (!fields.contains(name)) throw new IllegalArgumentException(); });
        return node;
    }
    private static JsonNode required(JsonNode node, String name) { if (!node.hasNonNull(name)) throw new IllegalArgumentException(); return node.get(name); }
    private static String string(JsonNode node, String name) { var value = required(node,name); if (!value.isTextual()) throw new IllegalArgumentException(); return value.textValue(); }
    private static boolean bool(JsonNode node, String name) { var value = required(node,name); if (!value.isBoolean()) throw new IllegalArgumentException(); return value.booleanValue(); }
    private static long revision(JsonNode node) { var value = required(node,"expectedRevision"); if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue()<0) throw new IllegalArgumentException(); return value.longValue(); }
}
