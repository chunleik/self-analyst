package com.selfanalyst.desktop.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.ontology.Ontology;
import com.selfanalyst.ontology.OntologyClarificationService;
import com.selfanalyst.ontology.OntologyService;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import java.util.*;
import java.util.function.Supplier;

public final class DesktopOntologyController {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final OntologyService service;
    private final OntologyClarificationService clarification;

    public DesktopOntologyController(OntologyService service) {
        this(service, null);
    }

    public DesktopOntologyController(OntologyService service, OntologyClarificationService clarification) {
        this.service = service;
        this.clarification = clarification;
    }

    public void register(RoutesConfig app) {
        String base = "/desktop/ontology";
        app.get(base + "/status", ctx -> respond(ctx, () -> service.status()));
        app.get(base + "/workspace", ctx -> respond(ctx, () -> {
            Ontology.WorkspaceView ws = service.workspace();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("projects", ws.projects());
            body.put("activities", ws.activities());
            body.put("pendingCount", ws.pendingCount());
            body.put("dismissedCount", ws.dismissedCount());
            body.put("preferences", ws.preferences());
            body.put("coverage", ws.coverage());
            body.put("periodMeaning", ws.periodMeaning());
            body.put("llmAvailable", clarification != null && clarification.isLlmAvailable());
            return body;
        }));
        app.post(base + "/activities/{id}/assign", ctx -> respond(ctx, () -> {
            JsonNode body = body(ctx);
            service.assignActivity(ctx.pathParam("id"), text(body, "projectId"));
            return Map.of("ok", true);
        }));
        app.post(base + "/activities/{id}/dismiss", ctx -> respond(ctx, () -> {
            JsonNode body = body(ctx);
            boolean dismissed = boolField(body, "dismissed", true);
            service.setActivityDismissed(ctx.pathParam("id"), dismissed);
            return Map.of("ok", true);
        }));
        app.post(base + "/clarify/start", ctx -> respond(ctx, () -> requireClarification().start()));
        app.post(base + "/clarify/{sessionId}/answer", ctx -> respond(ctx, () -> {
            JsonNode body = body(ctx);
            return requireClarification().answer(
                    ctx.pathParam("sessionId"),
                    text(body, "questionId"),
                    text(body, "optionKey"),
                    text(body, "freeText"));
        }));
        app.post(base + "/clarify/{sessionId}/apply", ctx -> respond(ctx, () ->
                requireClarification().apply(ctx.pathParam("sessionId"))));
        app.post(base + "/clarify/undo", ctx -> respond(ctx, () -> {
            JsonNode body = body(ctx);
            requireClarification().undo(text(body, "undoToken"));
            return Map.of("ok", true);
        }));
        app.delete(base + "/preferences/{id}", ctx -> respond(ctx, () -> {
            service.deletePreference(ctx.pathParam("id"));
            return Map.of("ok", true);
        }));
    }

    private OntologyClarificationService requireClarification() {
        if (clarification == null) {
            throw new OntologyClarificationService.ClarificationException(
                    503, "ontology.clarify.llmUnavailable", "Clarification service unavailable");
        }
        return clarification;
    }

    private void respond(Context ctx, Supplier<Object> action) {
        ctx.header("Cache-Control", "no-store");
        if (service == null) {
            ctx.status(503).json(Map.of("errorCode", "ontology.error.unavailable", "error", "Ontology unavailable"));
            return;
        }
        try {
            ctx.json(action.get());
        } catch (OntologyClarificationService.ClarificationException e) {
            ctx.status(e.status()).json(Map.of("errorCode", e.errorCode(), "error", e.getMessage()));
        } catch (Ontology.UndoConflictException e) {
            ctx.status(409).json(Map.of("errorCode", "ontology.clarify.conflict", "error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            ctx.status(400).json(Map.of("errorCode", "ontology.error.invalid", "error", "Invalid ontology request"));
        } catch (RuntimeException e) {
            ctx.status(503).json(Map.of("errorCode", "ontology.error.unavailable", "error", "Ontology source or storage unavailable"));
        }
    }

    private static JsonNode body(Context ctx) {
        if (ctx.body().length() > 16000) throw new IllegalArgumentException("Request too large");
        try {
            JsonNode node = JSON.readTree(ctx.body());
            if (node == null || !node.isObject()) throw new IllegalArgumentException("Expected object");
            return node;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid JSON");
        }
    }

    private static String text(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || value.isNull()) return "";
        if (!value.isTextual()) throw new IllegalArgumentException("Expected text");
        return value.asText();
    }

    private static boolean boolField(JsonNode node, String name, boolean fallback) {
        JsonNode value = node.get(name);
        if (value == null || value.isNull()) return fallback;
        if (!value.isBoolean()) throw new IllegalArgumentException("Expected boolean");
        return value.asBoolean();
    }
}
