/* ============================================================
   SelfAnalyst Desktop - API Client
   ============================================================ */
"use strict";

var API_BASE = window.location && window.location.origin ? window.location.origin : "http://localhost:5700";

function chatJsonResponse(response, fallbackMessage) {
  if (response.ok) return response.json();
  return response.text().then(function (text) {
    var body = null;
    try { body = text ? JSON.parse(text) : null; } catch (ignored) {}
    var error = new Error(apiErrorMessage(body, fallbackMessage + ": " + response.status));
    error.status = response.status;
    error.body = body || text;
    throw error;
  });
}

function apiErrorMessage(body, fallback) {
  var detail = body && (body.error || body.title) || fallback;
  if (typeof t !== "function") return detail;
  if (body && typeof body.errorCode === "string") {
    var translated = t(body.errorCode, body.errorParams || {});
    if (translated !== body.errorCode) return translated;
  }
  var generic = t("error.generic", { detail: detail });
  return generic === "error.generic" ? detail : generic;
}

function parseChatSseFrame(frame) {
  var eventName = "message";
  var data = [];
  String(frame || "").split("\n").forEach(function (line) {
    if (line.indexOf("event:") === 0) eventName = line.substring(6).trim();
    else if (line.indexOf("data:") === 0) data.push(line.substring(5).trimStart());
  });
  if (data.length === 0) return null;
  return { event: eventName, payload: JSON.parse(data.join("\n")) };
}

function consumeChatSseResponse(response, onEvent) {
  if (!response.ok) return chatJsonResponse(response, "Chat stream failed");
  if (!response.body || typeof response.body.getReader !== "function") {
    return Promise.reject(new Error("Chat stream response body is unavailable"));
  }
  var reader = response.body.getReader();
  var decoder = new TextDecoder();
  var buffer = "";
  var finalResult = null;

  function handleFrame(frame) {
    var parsed = parseChatSseFrame(frame);
    if (!parsed) return;
    if (onEvent) onEvent(parsed.event, parsed.payload);
    if (parsed.event === "error") {
      var error = new Error(apiErrorMessage(parsed.payload, "Chat stream failed"));
      error.status = parsed.payload && parsed.payload.status;
      error.body = parsed.payload;
      throw error;
    }
    if (parsed.event === "result") finalResult = parsed.payload;
  }

  function drain(final) {
    var retainedCarriageReturn = !final && buffer.endsWith("\r");
    var parseable = retainedCarriageReturn ? buffer.slice(0, -1) : buffer;
    buffer = parseable.replace(/\r\n/g, "\n").replace(/\r/g, "\n") +
      (retainedCarriageReturn ? "\r" : "");
    var boundary;
    while ((boundary = buffer.indexOf("\n\n")) >= 0) {
      var frame = buffer.substring(0, boundary);
      buffer = buffer.substring(boundary + 2);
      if (frame.trim()) handleFrame(frame);
    }
    if (final && buffer.trim()) {
      handleFrame(buffer);
      buffer = "";
    }
  }

  function readNext() {
    return reader.read().then(function (part) {
      if (part.done) {
        buffer += decoder.decode();
        drain(true);
        if (!finalResult) throw new Error("Chat stream ended without a final result");
        return finalResult;
      }
      buffer += decoder.decode(part.value, { stream: true });
      drain(false);
      return readNext();
    });
  }
  return readNext().catch(function (error) {
    var cancellation;
    try {
      cancellation = typeof reader.cancel === "function" ? reader.cancel() : null;
    } catch (ignored) {}
    return Promise.resolve(cancellation).catch(function () {}).then(function () {
      throw error;
    });
  });
}

var api = {
  observability: function (path, method, body, signal) {
    return fetch(API_BASE + "/desktop/observability" + (path || ""), {
      method: method || "GET", signal: signal,
      headers: { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    }).then(function (response) {
      return response.json().catch(function () { return {}; }).then(function (payload) {
        if (!response.ok) {
          var error = new Error("Observability request failed");
          error.code = response.status === 409 ? "revision_conflict" : payload.code || payload.error || "unavailable";
          error.status = response.status; throw error;
        }
        return payload;
      });
    });
  },
  scheduledTasks: function (path, method, body, signal) {
    return fetch(API_BASE + "/desktop/scheduled-tasks" + (path || ""), {
      method: method || "GET", signal: signal, cache: "no-store",
      headers: { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    }).then(function (response) {
      return response.json().catch(function () { return {}; }).then(function (payload) {
        if (!response.ok) {
          var error = new Error(apiErrorMessage(payload, "Scheduled task request failed: " + response.status));
          error.status = response.status;
          error.code = payload.errorCode || payload.error || "unavailable";
          error.body = payload;
          throw error;
        }
        return payload;
      });
    });
  },
  integrations: function (path, method, body, signal) {
    var mailActivation = path === "/mail/activate" && method === "POST";
    return fetch(API_BASE + "/desktop/integrations" + (path || ""), {
      method: method || "GET", signal: signal,
      headers: { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    }).then(function (response) {
      return response.json().catch(function () {
        if (mailActivation) throw { code: "mail_activation_outcome_uncertain" };
        return {};
      }).then(function (payload) {
        if (mailActivation && (!payload || typeof payload !== "object" || Array.isArray(payload))) {
          throw { code: "mail_activation_outcome_uncertain" };
        }
        if (!response.ok) {
          // Do not echo remote transport errors, response text, or credentials.
          var error = new Error("Integration request failed");
          error.code = payload.errorCode || payload.code || payload.error || (response.status === 409 ? "conflict" : "unavailable");
          error.credentialCleanupPending = payload.credentialCleanupPending === true;
          error.status = response.status; throw error;
        }
        return payload;
      });
    });
  },
  mcpManagement: function (path, method, body, signal) {
    return fetch(API_BASE + "/desktop/mcp-management" + (path || ""), {
      method: method || "GET", signal: signal, cache: "no-store",
      headers: { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    }).then(function (response) {
      if (!response.ok) throw { status: response.status };
      return response.json();
    });
  },
  summaryRepair: function (path, method, body) {
    return fetch(API_BASE + "/desktop/summary-repairs" + (path || ""), {
      method: method || "GET",
      headers: { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    }).then(function (response) { return chatJsonResponse(response, "Summary repair failed"); });
  },
  getStatus: function () {
    return fetch(API_BASE + "/desktop/status").then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Status fetch failed: ");
      return r.json();
    });
  },
  getFiles: function (limit) {
    var value = limit || 20;
    return fetch(API_BASE + "/desktop/files?limit=" + encodeURIComponent(value)).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "File overview fetch failed: ");
      return r.json();
    });
  },
  saveFileSettings: function (settings) {
    return fetch(API_BASE + "/desktop/files/settings", {
      method: "PUT",
      body: JSON.stringify(settings || {}),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) { return chatJsonResponse(r, "Save file settings failed"); });
  },
  getSummary: function () {
    return fetch(API_BASE + "/desktop/summary").then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Summary fetch failed: ");
      return r.json();
    });
  },
  getUsage: function () {
    return fetch(API_BASE + "/desktop/usage").then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Usage fetch failed: ");
      return r.json();
    });
  },
  getTasks: function () {
    return fetch(API_BASE + "/desktop/tasks").then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Tasks fetch failed: ");
      return r.json();
    });
  },
  createTask: function (t) {
    return fetch(API_BASE + "/desktop/tasks", {
      method: "POST",
      body: JSON.stringify(t),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Create task failed: ");
      return r.json();
    });
  },
  updateTask: function (id, t) {
    return fetch(API_BASE + "/desktop/tasks/" + id, {
      method: "PUT",
      body: JSON.stringify(t),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Update task failed: ");
      return r.json();
    });
  },
  completeTask: function (id) {
    return fetch(API_BASE + "/desktop/tasks/" + id + "/complete", {
      method: "POST",
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Complete task failed: ");
    });
  },
  archiveTask: function (id) {
    return fetch(API_BASE + "/desktop/tasks/" + id + "/archive", {
      method: "POST",
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Archive task failed: ");
    });
  },
  deleteTask: function (id) {
    return fetch(API_BASE + "/desktop/tasks/" + id, {
      method: "DELETE",
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Delete task failed: ");
    });
  },
  postChat: function (msg, ctx, sessionId, userMessageId) {
    return fetch(API_BASE + "/desktop/chat", {
      method: "POST",
      body: JSON.stringify({
        message: msg,
        context: ctx,
        sessionId: sessionId,
        userMessageId: userMessageId,
      }),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) { return chatJsonResponse(r, "Chat failed"); });
  },
  postChatStream: function (msg, ctx, sessionId, userMessageId, options) {
    var init = {
      method: "POST",
      body: JSON.stringify({
        message: msg,
        context: ctx,
        sessionId: sessionId,
        userMessageId: userMessageId,
      }),
      headers: { "Content-Type": "application/json", "Accept": "text/event-stream" },
    };
    if (options && options.signal) init.signal = options.signal;
    return fetch(API_BASE + "/desktop/chat/stream", init).then(function (response) {
      return consumeChatSseResponse(response, options && options.onEvent);
    });
  },
  cancelChat: function (sessionId, userMessageId) {
    return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(sessionId) + "/cancel", {
      method: "POST",
      body: JSON.stringify({ userMessageId: userMessageId }),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) { return chatJsonResponse(r, "Cancel chat failed"); });
  },
  // ---- Chat sessions (SPEC-CSP-FE-001) ----
  listSessions: function (options) {
    var params = new URLSearchParams();
    if (options && options.limit != null) params.set("limit", options.limit);
    if (options && options.cursor) params.set("cursor", options.cursor);
    if (options && options.q) params.set("q", options.q);
    var query = params.toString();
    return fetch(API_BASE + "/desktop/chat/sessions" + (query ? "?" + query : "")).then(function (r) {
      return chatJsonResponse(r, "List sessions failed");
    });
  },
  getSession: function (id) {
    return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(id)).then(function (r) {
      return chatJsonResponse(r, "Get session failed");
    });
  },
  createSession: function (body) {
    return fetch(API_BASE + "/desktop/chat/sessions", {
      method: "POST",
      body: JSON.stringify(body || {}),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) { return chatJsonResponse(r, "Create session failed"); });
  },
  updateSession: function (id, patch) {
    return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(id), {
      method: "PUT",
      body: JSON.stringify(patch || {}),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) { return chatJsonResponse(r, "Update session failed"); });
  },
  deleteSession: function (id) {
    return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(id), {
      method: "DELETE",
    }).then(function (r) { return chatJsonResponse(r, "Delete session failed"); });
  },
  appendMessages: function (id, payload) {
    return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(id) + "/messages", {
      method: "POST",
      body: JSON.stringify(payload || {}),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) { return chatJsonResponse(r, "Append messages failed"); });
  },
  updateMessage: function (id, msgId, patch) {
    return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(id) +
        "/messages/" + encodeURIComponent(msgId), {
      method: "PUT",
      body: JSON.stringify(patch || {}),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) { return chatJsonResponse(r, "Update message failed"); });
  },
  setActiveSession: function (id) {
    return fetch(API_BASE + "/desktop/chat/active-session", {
      method: "PUT",
      body: JSON.stringify({ activeSessionId: id }),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) { return chatJsonResponse(r, "Set active session failed"); });
  },
  listMemory: function (params) {
    var query = params ? new URLSearchParams(params).toString() : "";
    var qs = query ? "?" + query : "";
    return fetch(API_BASE + "/desktop/memory" + qs).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "List memory failed: ");
      return r.json();
    });
  },
  createMemory: function (payload) {
    return fetch(API_BASE + "/desktop/memory", {
      method: "POST",
      body: JSON.stringify(payload || {}),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Create memory failed: ");
      return r.json();
    });
  },
  updateMemory: function (id, patch) {
    return fetch(API_BASE + "/desktop/memory/" + encodeURIComponent(id), {
      method: "PUT",
      body: JSON.stringify(patch || {}),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Update memory failed: ");
      return r.json();
    });
  },
  deleteMemory: function (id) {
    return fetch(API_BASE + "/desktop/memory/" + encodeURIComponent(id), {
      method: "DELETE",
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Delete memory failed: ");
      return r.json();
    });
  },
  setSessionMemoryPolicy: function (id, policy) {
    return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(id) + "/memory-policy", {
      method: "PUT",
      body: JSON.stringify({ memoryPolicy: policy }),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Set memory policy failed: ");
      return r.json();
    });
  },
  createSessionMemory: function (id, payload) {
    return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(id) + "/memory", {
      method: "POST",
      body: JSON.stringify(payload || {}),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Create session memory failed: ");
      return r.json();
    });
  },
  getConfig: function () {
    return fetch(API_BASE + "/desktop/config").then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Config fetch failed: ");
      return r.json();
    });
  },
  llmSettings: function (path, method, body, signal) {
    return fetch(API_BASE + "/desktop/llm-settings" + (path || ""), {
      method: method || "GET", signal: signal,
      headers: { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    }).then(function (response) {
      return response.json().then(function (payload) {
        if (!response.ok) {
          var error = new Error(apiErrorMessage(payload, t("llm.error")));
          error.code = payload.errorCode || payload.code;
          throw error;
        }
        return payload;
      });
    });
  },
  saveConfig: function (c) {
    return fetch(API_BASE + "/desktop/config", {
      method: "PUT",
      body: JSON.stringify(c),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      return r.text().then(function (text) {
        var payload = {};
        if (text) {
          try {
            payload = JSON.parse(text);
          } catch (e) {
            payload = { error: text };
          }
        }
        if (!r.ok) {
          throw new Error(apiErrorMessage(payload, text || "Save config failed: " + r.status));
        }
        return payload;
      });
    });
  },
  getEffectiveConfig: function () {
    return fetch(API_BASE + "/desktop/config/effective").then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Effective config fetch failed: ");
      return r.json();
    });
  },

  getRawConfig: function () {
    return fetch(API_BASE + "/desktop/config/raw").then(function (r) {
      if (!r.ok) return chatJsonResponse(r, "Raw config fetch failed: ");
      return r.json();
    });
  },
  saveRawConfig: function (text) {
    return fetch(API_BASE + "/desktop/config/raw", {
      method: "PUT",
      body: JSON.stringify({ text: text }),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      return r.text().then(function (body) {
        var payload = {};
        if (body) {
          try {
            payload = JSON.parse(body);
          } catch (e) {
            payload = { error: body };
          }
        }
        if (!r.ok) {
          throw new Error(apiErrorMessage(payload, body || "Save raw config failed: " + r.status));
        }
        return payload;
      });
    });
  },
  testLlm: function (c) {
    return fetch(API_BASE + "/desktop/config/test-llm", {
      method: "POST",
      body: JSON.stringify(c),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      return r.json().then(function (payload) {
        if (!r.ok) throw new Error(apiErrorMessage(payload, "LLM test failed: " + r.status));
        return payload;
      });
    });
  },
  testEmbedding: function (c) {
    return fetch(API_BASE + "/desktop/config/test-embedding", {
      method: "POST",
      body: JSON.stringify(c),
      headers: { "Content-Type": "application/json" },
    }).then(function (r) {
      return r.json().then(function (payload) {
        if (!r.ok) throw new Error(apiErrorMessage(payload, "Embedding test failed: " + r.status));
        return payload;
      });
    });
  },
};
