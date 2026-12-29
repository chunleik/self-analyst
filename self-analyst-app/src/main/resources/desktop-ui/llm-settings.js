"use strict";

// The frontend and native opener both enforce the same narrow authorization target.
function validChatgptAuthorizationUrl(value) {
  if (typeof value !== "string" || value.length > 8192 || /[\x00-\x20\x7f\\]/.test(value)) return false;
  try {
    var url = new URL(value), params = url.searchParams;
    if (url.origin !== "https://auth.openai.com" || url.pathname !== "/api/accounts/authorize"
        || url.username || url.password || url.hash) return false;
    var allowed = ["client_id", "response_type", "redirect_uri", "scope", "state", "nonce", "code_challenge",
      "code_challenge_method", "login_hint", "prompt", "screen_hint", "resource", "ext_agent_host_id", "agent_name_hint"];
    if (Array.from(params.keys()).some(function (key) { return allowed.indexOf(key) < 0 || params.getAll(key).length !== 1; })) return false;
    var redirect = params.get("redirect_uri") || "", port = /^http:\/\/127\.0\.0\.1:(\d+)\/auth\/callback$/.exec(redirect);
    return params.get("resource") === "https://api.openai.com/v1"
      && (params.get("client_id") === "dynamic_agent_client" ? params.get("agent_name_hint") === "SelfAnalyst" : !params.has("agent_name_hint"))
      && /^urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(params.get("ext_agent_host_id") || "")
      && !!port && Number(port[1]) > 0 && Number(port[1]) <= 65535
      && params.get("response_type") === "code" && params.get("code_challenge_method") === "S256"
      && /^[A-Za-z0-9_-]{43}$/.test(params.get("code_challenge") || "")
      && /^[A-Za-z0-9_-]{16,256}$/.test(params.get("state") || "")
      && /^[A-Za-z0-9_-]{1,160}$/.test(params.get("client_id") || "");
  } catch (ignored) { return false; }
}

function chatgptErrorText(code) {
  var known = ["unsupported", "network", "timeout", "cancelled", "expired", "authentication", "permission",
    "storage", "identity", "protocol", "registration", "callback", "scope", "unavailable"];
  var suffix = String(code || "").replace(/^.*chatgpt[_.]/, "");
  var aliases = { plan_permission_required: "permission", sign_in_required: "authentication", storage_unavailable: "storage",
    invalid_identity: "identity", identity_unavailable: "network", identity_mismatch: "identity", client_mismatch: "identity", authorization_declined: "cancelled",
    login_expired: "expired", refresh_failed: "network", invalid_callback: "callback", login_start_failed: "unavailable",
    unknown_account: "authentication", network_error: "network", request_interrupted: "network", code_exchange_failed: "authentication",
    invalid_response: "protocol", login_cancelled: "cancelled", discovery_failed: "unsupported", service_closed: "unavailable",
    refresh_not_yet_allowed: "network", request_timeout: "timeout", response_too_large: "protocol" };
  suffix = aliases[suffix] || suffix;
  return t("llm.chatgpt.error." + (known.indexOf(suffix) >= 0 ? suffix : "unavailable"));
}

function chatgptProbeText(result) {
  if (result.message) return result.message; // Only locally sanitized request errors set this field.
  var standard = ["success", "rate_limit", "model_not_found", "unsupported_discovery", "parameters", "protocol", "response_limit", "timeout", "network", "http"];
  return standard.indexOf(result.code) >= 0 ? t("llm.probe." + result.code) : chatgptErrorText(result.code);
}

function cliProbeText(result) {
  if (result.message) return result.message;
  var code = String(result.code || "");
  if (code === "success" || code === "unsupported_discovery") return t("llm.probe." + code);
  var cliCodes = ["cli_not_found", "cli_invalid_command", "cli_auth_required", "cli_model_not_found",
    "cli_rate_limit", "cli_timeout", "cli_cancelled", "cli_protocol", "cli_response_limit", "cli_exec_failed"];
  if (cliCodes.indexOf(code) >= 0) return t("llm.cli.error." + code);
  var validationCodes = ["cliBackend", "cliCommand", "cliModel", "proxy", "invalid_request"];
  if (validationCodes.indexOf(code) >= 0) return t("error.llmSettings." + code);
  return t("llm.cli.error.cli_exec_failed");
}

// 草稿状态独立于配置窗口、TOML 和任何浏览器持久存储。
function createLlmSettingsModel(request, changed) {
  var model = { snapshot: null, presets: [], cliBackends: [], updates: {}, reset: [], credential: { action: "keep" },
    loading: false, saving: false, error: "", notice: "", candidates: [], probe: {}, busy: {},
    chatgpt: { status: "signed_out", accounts: [] }, authBusy: false, authError: "", authNotice: "", login: null,
    cliStatus: null, cliStatusBusy: false, cliStatusError: "" };
  var alive = true, generation = 0, controllers = {}, timer = null, authGeneration = 0, authTimer = null, authRead = 0, cliStatusRead = 0;
  var defaults = { provider: "api-key", chatgptAccount: "", chatgptModel: "", cliBackend: "codex", cliCommand: "", cliModel: "", proxy: "system" };
  model.field = function (field) { return model.snapshot && model.snapshot.fields[field]
    || { effectiveValue: defaults[field] == null ? "" : defaults[field], source: "default" }; };
  function emit() { if (alive) changed(model); }
  function invalidate() {
    generation++;
    Object.keys(controllers).forEach(function (key) { controllers[key].abort(); });
    controllers = {}; model.probe = {}; model.busy = {}; model.candidates = [];
  }
  model.dirty = function () { return Object.keys(model.updates).length > 0 || model.reset.length > 0 || model.credential.action !== "keep"; };
  model.value = function (field) {
    return Object.prototype.hasOwnProperty.call(model.updates, field) ? model.updates[field]
      : model.snapshot ? model.field(field).effectiveValue : "";
  };
  model.change = function (field, value) {
    if (model.saving || model.authBusy === "logout" || !model.snapshot) return;
    model.reset = model.reset.filter(function (key) { return key !== field; });
    if (field === "provider" || field === "chatgptAccount") model.cancelLogin();
    if (String(value) === String(model.field(field).effectiveValue)) delete model.updates[field];
    else model.updates[field] = value;
    model.error = ""; model.notice = ""; invalidate();
    if (field === "provider" && value === "cli" && !model.cliStatus && !model.cliStatusBusy) {
      model.refreshCliStatus();
    }
    emit();
  };
  model.inherit = function (field) {
    if (model.saving || model.authBusy === "logout" || !model.snapshot) return;
    if (field === "provider" || field === "chatgptAccount") model.cancelLogin();
    delete model.updates[field];
    if (model.reset.indexOf(field) < 0) model.reset.push(field);
    model.notice = ""; invalidate(); emit();
  };
  model.cancelInherit = function (field) {
    if (model.saving || model.authBusy === "logout" || !model.snapshot) return;
    if (model.reset.indexOf(field) < 0) return;
    model.reset = model.reset.filter(function (key) { return key !== field; });
    model.error = ""; model.notice = ""; invalidate(); emit();
  };
  model.setCredential = function (action, value) {
    if (model.saving || model.authBusy === "logout" || !model.snapshot) return;
    model.credential = action === "replace" && value.trim() ? { action: action, value: value.trim() }
      : { action: action === "replace" ? "keep" : action };
    model.notice = ""; invalidate(); emit();
  };
  model.load = function () {
    if (model.authBusy === "logout") return Promise.resolve();
    model.cancelLogin(); authGeneration++; cliStatusRead++; invalidate(); clearTimeout(timer); var version = generation;
    model.loading = true; model.error = ""; model.snapshot = null; model.cliStatus = null; model.cliStatusBusy = false; model.cliStatusError = ""; emit();
    return Promise.all([request(""), request("/presets").catch(function () { return { presets: [], cliBackends: [] }; })])
      .then(function (values) {
        if (!alive || version !== generation) return;
        model.snapshot = values[0]; model.presets = values[1].presets || []; model.cliBackends = values[1].cliBackends || [];
        model.updates = {}; model.reset = []; model.credential = { action: "keep" }; model.notice = "";
        scheduleRuntime(); model.refreshAuth();
        if (model.value("provider") === "cli") model.refreshCliStatus();
      }).catch(function (error) { if (alive && version === generation) model.error = error.message; })
      .finally(function () { if (alive && version === generation) { model.loading = false; emit(); } });
  };
  model.save = function () {
    if (model.saving || model.authBusy || model.login || !model.snapshot || !model.dirty()) return Promise.resolve();
    var updates = Object.assign({}, model.updates);
    if ("temperature" in updates) updates.temperature = updates.temperature === "" ? null : Number(updates.temperature);
    model.saving = true; model.error = ""; invalidate(); emit();
    return request("", "PUT", { updates: updates, reset: model.reset.slice(), credential: model.credential })
      .then(function (result) {
        if (!alive) return;
        model.snapshot = result.settings; model.updates = {}; model.reset = [];
        model.credential = { action: "keep" }; model.notice = "saved"; scheduleRuntime();
      }).catch(function (error) { if (alive) model.error = error.message; })
      .finally(function () { if (alive) { model.saving = false; emit(); } });
  };
  model.refreshCliStatus = function () {
    if (!alive || !model.snapshot || model.saving) return Promise.resolve();
    var read = ++cliStatusRead;
    model.cliStatusBusy = true; model.cliStatusError = ""; emit();
    var draft = {};
    if (model.reset.indexOf("cliBackend") < 0) draft.cliBackend = model.value("cliBackend");
    if (model.reset.indexOf("cliCommand") < 0) draft.cliCommand = model.value("cliCommand");
    return request("/cli/status", "POST", draft).then(function (result) {
      if (!alive || read !== cliStatusRead) return;
      model.cliStatus = result;
    }).catch(function (error) {
      if (!alive || read !== cliStatusRead) return;
      model.cliStatusError = error.code ? cliProbeText({ code: error.code }) : (error.message || t("llm.cli.error.cli_exec_failed"));
    }).finally(function () {
      if (alive && read === cliStatusRead) { model.cliStatusBusy = false; emit(); }
    });
  };
  model.run = function (kind) {
    if (!model.snapshot || model.saving || model.busy[kind] || model.reset.indexOf("provider") >= 0) return Promise.resolve();
    var provider = model.value("provider");
    var chatgpt = provider === "chatgpt";
    var cli = provider === "cli";
    if (chatgpt && (model.authBusy || model.login || !model.selectedAccount() || model.reset.indexOf("chatgptAccount") >= 0
        || model.reset.indexOf("chatgptModel") >= 0)) return Promise.resolve();
    var controller = new AbortController(), version = generation;
    controllers[kind] = controller; model.busy[kind] = true; delete model.probe[kind]; emit();
    var draft = { baseUrl: model.value("baseUrl"), proxy: model.value("proxy"), credential: model.credential };
    if (kind === "test") draft.model = model.value("model");
    draft.reset = model.reset.slice();
    model.reset.forEach(function (key) { delete draft[key]; });
    var path = kind === "test" ? "/test" : "/discover-models";
    if (chatgpt) {
      draft = { accountId: model.value("chatgptAccount") };
      if (kind === "test") draft.model = model.value("chatgptModel");
      if (Object.prototype.hasOwnProperty.call(model.updates, "proxy")) draft.proxy = model.value("proxy");
      path = kind === "test" ? "/chatgpt/test" : "/chatgpt/models";
    } else if (cli) {
      draft = {};
      if (model.reset.indexOf("cliBackend") < 0) draft.cliBackend = model.value("cliBackend");
      if (model.reset.indexOf("cliCommand") < 0) draft.cliCommand = model.value("cliCommand");
      if (kind === "test" && model.reset.indexOf("cliModel") < 0) draft.cliModel = model.value("cliModel");
      if (Object.prototype.hasOwnProperty.call(model.updates, "proxy")) draft.proxy = model.value("proxy");
      path = kind === "test" ? "/cli/test" : "/cli/models";
    }
    return request(path, "POST", draft, controller.signal)
      .then(function (result) {
        if (!alive || version !== generation || controller.signal.aborted) return;
        model.probe[kind] = result;
        if (kind === "discover") model.candidates = result.ok ? (result.models || []).map(function (item) {
          return typeof item === "string" ? item : item && item.slug;
        }).filter(function (id) { return typeof id === "string" && id.length > 0; }) : [];
      }).catch(function (error) {
        if (alive && version === generation && !controller.signal.aborted) model.probe[kind] = {
          ok: false, message: chatgpt ? (error.code === "proxy" ? t("error.llmSettings.proxy") : chatgptErrorText(error.code))
            : cli ? cliProbeText({ code: error.code, message: error.code ? "" : error.message }) : error.message };
      }).finally(function () {
        if (alive && version === generation && !controller.signal.aborted) {
          model.busy[kind] = false; emit();
          if (chatgpt && kind === "test") return model.refreshAuth();
        }
      });
  };
  function scheduleRuntime() {
    clearTimeout(timer);
    var application = model.snapshot && model.snapshot.runtime.application || {};
    if (Object.keys(application).some(function (key) { return application[key].activeWorkCount > 0; })) {
      timer = setTimeout(function () {
        var observed = model.snapshot;
        request("").then(function (snapshot) {
          if (!alive || model.snapshot !== observed) return;
          model.snapshot.runtime = snapshot.runtime; emit(); scheduleRuntime();
        }).catch(function () { if (alive && model.snapshot === observed) { model.error = t("config.runtimeLoadFailed"); emit(); } });
      }, 2000);
    }
  }
  model.selectedAccount = function () {
    return (model.chatgpt.accounts || []).find(function (account) {
      return account.id === model.value("chatgptAccount") && account.connected;
    });
  };
  function localAuthState() {
    return (model.chatgpt.accounts || []).some(function (account) { return account.connected; }) ? "connected" : "signed_out";
  }
  function cancelAttempt(attemptId) {
    if (!attemptId) return Promise.resolve();
    return request("/chatgpt/cancel", "POST", { attemptId: attemptId });
  }
  function scheduleAuth(version) {
    clearTimeout(authTimer);
    if (alive && version === authGeneration && model.login) authTimer = setTimeout(function () {
      model.refreshAuth(version);
    }, 1500);
  }
  model.refreshAuth = function (version) {
    version = version == null ? authGeneration : version;
    if (!alive || model.authBusy) return Promise.resolve();
    var read = ++authRead;
    return request("/chatgpt/status").then(function (status) {
      if (!alive || version !== authGeneration || read !== authRead) return;
      var pending = model.login;
      model.chatgpt = status;
      model.authError = status.errorCode ? chatgptErrorText(status.errorCode)
        : pending && status.status === "pending" && model.authError === t("llm.chatgpt.browserFailed") ? model.authError : "";
      if (status.status === "pending" && status.loginAttemptId) {
        if (!pending || pending.attemptId !== status.loginAttemptId) model.login = { attemptId: status.loginAttemptId };
        scheduleAuth(version);
      } else {
        model.login = null; clearTimeout(authTimer);
        if (pending && status.activeAccountId && (status.status === "connected" || status.errorCode === "chatgpt_plan_permission_required")) {
          // Authentication selects a draft account only; model and API drafts are preserved.
          if (String(model.field("chatgptAccount").effectiveValue) === status.activeAccountId) delete model.updates.chatgptAccount;
          else model.updates.chatgptAccount = status.activeAccountId;
          model.reset = model.reset.filter(function (key) { return key !== "chatgptAccount"; });
          model.authNotice = status.status === "connected" ? "connected" : "authorizedLimited"; invalidate();
        }
      }
      emit();
    }).catch(function (error) {
      if (alive && version === authGeneration && read === authRead) {
        clearTimeout(authTimer); model.authError = chatgptErrorText(error.code); emit();
      }
    });
  };
  model.startLogin = function (accountId) {
    if (!alive || !model.snapshot || model.saving || model.authBusy || model.login) return Promise.resolve(null);
    var version = ++authGeneration;
    model.authBusy = "login"; model.authError = ""; model.authNotice = ""; invalidate(); emit();
    return request("/chatgpt/login", "POST", accountId ? { accountId: accountId } : {}).then(function (result) {
      if (!alive || version !== authGeneration) {
        return cancelAttempt(result.attemptId).catch(function () {}).then(function () { return null; });
      }
      if (!result.attemptId || !validChatgptAuthorizationUrl(result.authorizationUrl)) {
        cancelAttempt(result.attemptId).catch(function () {});
        throw new Error("Invalid authorization response");
      }
      model.login = result; model.chatgpt.status = "pending"; scheduleAuth(version);
      return result.authorizationUrl;
    }).catch(function (error) {
      if (alive && version === authGeneration) model.authError = chatgptErrorText(error.code);
      return null;
    }).finally(function () {
      if (alive && version === authGeneration) { model.authBusy = false; emit(); }
    });
  };
  model.cancelLogin = function () {
    if (alive && model.authBusy === "logout") return Promise.resolve();
    if (!model.login && model.authBusy !== "login") return Promise.resolve();
    var attemptId = model.login && model.login.attemptId, wasPending = !!model.login || model.authBusy;
    var version = ++authGeneration;
    clearTimeout(authTimer); model.login = null; model.authBusy = false; model.authError = "";
    model.chatgpt.status = localAuthState();
    if (wasPending) model.authNotice = "cancelled";
    emit();
    return cancelAttempt(attemptId).catch(function (error) {
      if (alive && version === authGeneration) { model.authError = chatgptErrorText(error.code); emit(); }
    });
  };
  model.logout = function () {
    var accountId = model.value("chatgptAccount");
    if (!alive || !accountId || model.saving || model.authBusy || model.login) return Promise.resolve();
    var version = ++authGeneration, logoutError = "";
    model.authBusy = "logout"; model.authError = ""; model.authNotice = ""; invalidate(); emit();
    return request("/chatgpt/logout", "POST", { accountId: accountId }).then(function (result) {
      if (!alive || version !== authGeneration) return;
      model.authNotice = result.remoteRevocationConfirmed ? "disconnected" : "disconnectedLocal";
    }).catch(function (error) {
      if (alive && version === authGeneration) model.authError = logoutError = chatgptErrorText(error.code);
    }).finally(function () {
      if (alive && version === authGeneration) {
        model.authBusy = false; emit();
        return model.refreshAuth(version).then(function () {
          if (alive && version === authGeneration && logoutError) { model.authError = logoutError; emit(); }
        });
      }
    });
  };
  model.retryBrowser = function () {
    if (alive && model.authError === t("llm.chatgpt.browserFailed")) { model.authError = ""; emit(); }
  };
  model.browserFailed = function () { if (alive && model.login) { model.authError = t("llm.chatgpt.browserFailed"); emit(); } };
  model.destroy = function () {
    alive = false; cliStatusRead++; model.cancelLogin(); invalidate(); clearTimeout(timer); model.credential = { action: "keep" };
  };
  return model;
}

function runtimeStatusTone(status) {
  if (status === "applied") return "success";
  if (status === "draining" || status === "restart_required") return "amber";
  if (status === "unavailable") return "danger";
  return "neutral";
}

function clampTemperature(value) {
  var num = Number(value);
  if (value === "" || value == null || !Number.isFinite(num)) return 0.7;
  return Math.max(0, Math.min(2, num));
}

function proxyModeOf(value) {
  var normalized = String(value == null ? "" : value).trim().toLowerCase();
  if (normalized === "system") return "system";
  if (normalized === "direct") return "direct";
  return "manual";
}

function mountLlmSettings(root) {
  var built = false, lastSnapshot = null, lastLoading = null, openingAttempt = null, manualProxyDraft = "";
  var model = createLlmSettingsModel(api.llmSettings, render);
  var ICONS = {
    key: '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m21 2-2 2m-7.61 7.61a5.5 5.5 0 1 1-7.778 7.778 5.5 5.5 0 0 1 7.777-7.777zm0 0L15.5 7.5m0 0 3 3L22 7l-3-3m-3.5 3.5L19 4"/></svg>',
    user: '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2"/><circle cx="12" cy="7" r="4"/></svg>',
    terminal: '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="4 17 10 11 4 5"/><line x1="12" y1="19" x2="20" y2="19"/></svg>',
    info: '<svg class="llm-callout-icon" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="10"/><line x1="12" y1="16" x2="12" y2="12"/><line x1="12" y1="8" x2="12.01" y2="8"/></svg>',
    play: '<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polygon points="6 3 20 12 6 21 6 3"/></svg>',
    refresh: '<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 12a9 9 0 0 0-9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"/><path d="M3 3v5h5"/><path d="M3 12a9 9 0 0 0 9 9 9.75 9.75 0 0 0 6.74-2.74L21 16"/><path d="M16 16h5v5"/></svg>'
  };

  function button(action, label, extra, icon) {
    return '<button type="button" class="btn btn-sm ' + (extra || 'btn-outline') + '" data-llm-action="' + action + '">'
      + (icon || '') + escHtml(t(label)) + '</button>';
  }

  function setAttr(el, name, value) {
    if (!el) return;
    if (value == null || value === false) el.removeAttribute(name);
    else el.setAttribute(name, String(value));
  }

  function syncFieldMeta(data, key) {
    var pending = data.reset.indexOf(key) >= 0;
    var source = root.querySelector('[data-llm-source="' + key + '"]');
    if (source) {
      source.textContent = pending ? t("llm.inheritPending") : t("config.source." + data.field(key).source);
      setAttr(source, "data-pending", pending ? "true" : null);
    }
    var resetBtn = root.querySelector('[data-llm-reset="' + key + '"]');
    if (resetBtn) {
      resetBtn.textContent = t(pending ? "llm.inheritUndo" : "llm.inherit");
      setAttr(resetBtn, "data-llm-action", (pending ? "cancel-reset-" : "reset-") + key);
      resetBtn.dataset.llmAction = (pending ? "cancel-reset-" : "reset-") + key;
      setAttr(resetBtn, "data-pending", pending ? "true" : null);
    }
  }

  function render(data) {
    if (!built || lastSnapshot !== data.snapshot || (!data.snapshot && lastLoading !== data.loading)) {
      built = true; lastSnapshot = data.snapshot; lastLoading = data.loading;
      var initialProxy = data.snapshot ? data.value("proxy") : "";
      manualProxyDraft = proxyModeOf(initialProxy) === "manual" ? String(initialProxy) : "";
      root.innerHTML = '<section class="llm-settings" aria-label="' + escHtml(t("llm.title")) + '">'
        + '<div class="config-scroll-area"><header class="llm-header"><div class="llm-header-copy"><h3>' + escHtml(t("llm.title")) + '</h3><p>' + escHtml(t("llm.intro")) + '</p></div>'
        + '<span id="llm-runtime-pill" class="llm-pill" role="status" hidden><span class="llm-dot" aria-hidden="true"></span><span id="llm-runtime-pill-text"></span></span></header>'
        + (data.snapshot ? form(data) : '<div class="llm-load-box"><p role="status">' + escHtml(t(data.loading ? "config.loading" : "llm.loadFailed")) + '</p>' + button("retry", "llm.retry") + '</div>')
        + '</div><footer class="config-action-bar"><div class="config-action-meta"><span id="llm-draft-status" class="config-action-status" role="status"></span>'
        + '<div id="llm-error" role="alert" tabindex="-1"></div><div id="llm-notice" role="status" tabindex="-1"></div></div>'
        + '<div class="config-action-buttons">' + button("discard", "config.discard") + button("save", "llm.save", "btn-primary") + '</div></footer>'
        + '</section>';
    }
    root.querySelector("#llm-error").textContent = data.error;
    root.querySelector("#llm-notice").textContent = data.notice ? t("llm.saved") : "";
    state.configSaving = data.saving;
    var draftStatus = root.querySelector("#llm-draft-status");
    draftStatus.textContent = t(data.loading ? "config.loading" : data.saving ? "config.saving"
      : data.dirty() ? "config.unsavedChanges" : "config.noUnsavedChanges");
    setAttr(draftStatus, "data-dirty", data.dirty() ? "true" : "false");
    root.querySelector('[data-llm-action="save"]').disabled = data.saving || !data.snapshot || !data.dirty();
    root.querySelector('[data-llm-action="discard"]').disabled = data.saving || !data.snapshot || !data.dirty();
    if (!data.snapshot) {
      root.querySelector('[data-llm-action="retry"]').disabled = data.loading;
      return;
    }

    var locked = data.saving || data.authBusy === "logout";
    root.querySelectorAll("input,select,button").forEach(function (el) { el.disabled = locked; });

    var currentProvider = data.value("provider");
    var providerReset = data.reset.indexOf("provider") >= 0;
    var chatgpt = currentProvider === "chatgpt";
    var cli = currentProvider === "cli";
    root.querySelectorAll('[data-llm-field="provider"]').forEach(function (radio) {
      radio.checked = radio.value === currentProvider;
      radio.disabled = locked || providerReset;
    });
    root.querySelectorAll("[data-llm-mode-card]").forEach(function (card) {
      setAttr(card, "data-selected", card.dataset.llmModeCard === currentProvider ? "true" : "false");
      setAttr(card, "data-disabled", locked || providerReset ? "true" : null);
    });
    syncFieldMeta(data, "provider");

    root.querySelectorAll("[data-llm-provider-section]").forEach(function (el) {
      el.hidden = el.dataset.llmProviderSection !== currentProvider;
    });

    var normalizedBase = String(data.value("baseUrl")).replace(/\/+$/, "");
    var matchedPreset = data.presets.find(function (p) { return p.baseUrl && p.baseUrl.replace(/\/+$/, "") === normalizedBase; });
    var activePresetId = matchedPreset ? matchedPreset.id : "";
    root.querySelectorAll("[data-llm-preset-id]").forEach(function (pill) {
      var active = pill.dataset.llmPresetId === activePresetId;
      setAttr(pill, "aria-pressed", active ? "true" : "false");
      setAttr(pill, "data-active", active ? "true" : "false");
      pill.disabled = locked;
    });

    ["baseUrl", "model", "temperature", "chatgptModel", "cliBackend", "cliCommand", "cliModel"].forEach(function (key) {
      var input = root.querySelector('[data-llm-field="' + key + '"]');
      if (!input) return;
      var resetPending = data.reset.indexOf(key) >= 0;
      if (document.activeElement !== input) input.value = data.value(key);
      input.disabled = locked || resetPending;
      setAttr(input, "data-reset", resetPending ? "true" : null);
      syncFieldMeta(data, key);
    });

    var proxyCliNote = root.querySelector("#llm-proxy-cli-note");
    if (proxyCliNote) proxyCliNote.hidden = !cli;

    var proxyVal = String(data.value("proxy") == null ? "system" : data.value("proxy"));
    var proxyMode = proxyModeOf(proxyVal);
    var proxyReset = data.reset.indexOf("proxy") >= 0;
    if (proxyMode === "manual") manualProxyDraft = proxyVal;
    var proxyModeSelect = root.querySelector("[data-llm-proxy-mode]");
    if (proxyModeSelect) {
      proxyModeSelect.value = proxyMode;
      proxyModeSelect.disabled = locked || proxyReset;
      setAttr(proxyModeSelect, "data-reset", proxyReset ? "true" : null);
    }
    var proxyUrlWrap = root.querySelector("#llm-proxy-url-wrap");
    if (proxyUrlWrap) proxyUrlWrap.hidden = proxyMode !== "manual";
    var proxyInput = root.querySelector('[data-llm-field="proxy"]');
    if (proxyInput) {
      if (document.activeElement !== proxyInput) proxyInput.value = proxyMode === "manual" ? proxyVal : manualProxyDraft;
      proxyInput.disabled = locked || proxyReset || proxyMode !== "manual";
      setAttr(proxyInput, "data-reset", proxyReset ? "true" : null);
    }
    var proxyHint = root.querySelector("#llm-proxy-hint");
    if (proxyHint) proxyHint.textContent = t("llm.proxy.hint." + proxyMode);
    syncFieldMeta(data, "proxy");

    var tempRange = root.querySelector('[data-llm-range="temperature"]');
    if (tempRange) {
      var tempReset = data.reset.indexOf("temperature") >= 0;
      if (document.activeElement !== tempRange) tempRange.value = String(clampTemperature(data.value("temperature")));
      tempRange.disabled = locked || tempReset;
    }

    var keyInput = root.querySelector("[data-llm-key]");
    if (data.credential.action !== "replace") {
      keyInput.value = "";
      keyInput.type = "password";
      root.querySelector('[data-llm-action="reveal-key"]').textContent = t("llm.showKey");
      root.querySelector('[data-llm-action="reveal-key"]').setAttribute("aria-pressed", "false");
    }
    var credAction = data.credential.action;
    var credBadge = root.querySelector("#llm-key-badge");
    if (credBadge) {
      var configured = !!data.snapshot.credential.configured;
      var badgeTone = credAction === "clear" || credAction === "replace" ? "amber"
        : credAction === "reset" ? "neutral" : configured ? "success" : "neutral";
      var badgeText = credAction === "keep" ? t(configured ? "llm.configured" : "llm.notConfigured")
        : t("llm.credential." + credAction);
      credBadge.textContent = badgeText;
      setAttr(credBadge, "data-tone", badgeTone);
    }
    var credSource = root.querySelector("#llm-key-source");
    if (credSource) credSource.textContent = t("config.source." + data.snapshot.credential.source);
    root.querySelector("#llm-key-state").textContent = t("llm.credential." + credAction);

    root.querySelector('[data-llm-action="save"]').disabled = data.saving || data.authBusy || !!data.login || !data.dirty();
    root.querySelector('[data-llm-action="discard"]').disabled = data.saving || data.authBusy === "logout" || !data.dirty();

    ["test", "discover"].forEach(function (kind) {
      root.querySelectorAll('[data-llm-action="' + kind + '"]').forEach(function (el) {
        el.disabled = data.saving || !!data.busy[kind] || providerReset || (chatgpt && (!data.selectedAccount()
          || data.authBusy || !!data.login || data.reset.indexOf("chatgptAccount") >= 0 || data.reset.indexOf("chatgptModel") >= 0));
      });
      var result = data.probe[kind];
      var resultEl = root.querySelector("#llm-" + kind + "-result");
      resultEl.textContent = data.busy[kind] ? t("config.testing") : result
        ? (chatgpt ? chatgptProbeText(result) : cli ? cliProbeText(result) : result.message || t("llm.probe." + result.code)) + (result.latencyMs != null ? " (" + result.latencyMs + " ms)" : "")
          + (result.truncated ? " · " + t("llm.truncated") : "") : "";
      setAttr(resultEl, "data-tone", data.busy[kind] ? "neutral" : result ? (result.ok ? "success" : "danger") : null);
    });

    var activeModelId = data.value(chatgpt ? "chatgptModel" : cli ? "cliModel" : "model");
    root.querySelector("#llm-models").innerHTML = data.candidates.map(function (id) {
      var selected = id === activeModelId;
      return '<button type="button" class="btn btn-sm btn-outline llm-model-chip" data-llm-action="select-model" data-model-id="' + escHtml(id) + '"'
        + (selected ? ' data-selected="true" aria-pressed="true"' : ' aria-pressed="false"') + '>' + escHtml(id) + '</button>';
    }).join("");

    var application = data.snapshot.runtime && data.snapshot.runtime.application || {};
    var llmRuntime = application.llm;
    var headerPill = root.querySelector("#llm-runtime-pill");
    var headerPillText = root.querySelector("#llm-runtime-pill-text");
    if (headerPill && headerPillText) {
      headerPill.hidden = !llmRuntime;
      if (llmRuntime) {
        setAttr(headerPill, "data-tone", runtimeStatusTone(llmRuntime.status));
        headerPillText.textContent = "llm · " + t("config.runtime." + llmRuntime.status);
      }
    }
    root.querySelector("#llm-runtime").innerHTML = Object.keys(application).map(function (key) {
      var item = application[key];
      var tone = runtimeStatusTone(item.status);
      return '<li data-tone="' + tone + '"><span class="llm-runtime-name">' + escHtml(key) + '</span>'
        + '<span class="llm-runtime-state" data-tone="' + tone + '"><span class="llm-dot" aria-hidden="true"></span>'
        + escHtml(t("config.runtime." + item.status))
        + (item.changedKeys && item.changedKeys.length ? " (" + escHtml(item.changedKeys.join(", ")) + ")" : "") + '</span></li>';
    }).join("");

    renderAuth(data);
    renderCliStatus(data);
    state.configSaving = data.saving;
  }

  function renderCliStatus(data) {
    var pill = root.querySelector("#llm-cli-status-pill");
    var refreshBtn = root.querySelector('[data-llm-action="refresh-cli-status"]');
    if (refreshBtn) refreshBtn.disabled = data.saving || data.cliStatusBusy;
    var activeBackend = data.value("cliBackend");
    var backends = (data.cliStatus && data.cliStatus.backends) || [];
    var currentInfo = backends.find(function (b) { return b.id === activeBackend; }) || (data.cliStatus && data.cliStatus.active) || null;
    if (pill) {
      var text = data.cliStatusBusy ? t("llm.cli.detecting")
        : data.cliStatusError ? data.cliStatusError
        : !currentInfo ? t("llm.cli.notChecked")
        : currentInfo.installed
          ? t("llm.cli.installed") + (currentInfo.version ? " v" + currentInfo.version : "")
          : t("llm.cli.notInstalled");
      var tone = data.cliStatusBusy ? "amber"
        : data.cliStatusError ? "danger"
        : !currentInfo ? "neutral"
        : currentInfo.installed ? "success" : "danger";
      pill.textContent = text;
      setAttr(pill, "data-tone", tone);
    }
    var detectedHint = root.querySelector("#llm-cli-detected-path");
    if (detectedHint) {
      detectedHint.textContent = currentInfo && currentInfo.installed && currentInfo.detectedPath
        ? t("llm.cli.detectedPath") + currentInfo.detectedPath
        : t("llm.cli.commandHint");
    }
    var statusErr = root.querySelector("#llm-cli-status-error");
    if (statusErr) statusErr.textContent = data.cliStatusError || "";
  }

  function renderAuth(data) {
    var account = root.querySelector('[data-llm-field="chatgptAccount"]');
    var current = data.value("chatgptAccount"), accounts = data.chatgpt.accounts || [];
    var options = '<option value="">' + escHtml(t("llm.chatgpt.chooseAccount")) + '</option>';
    if (current && !accounts.some(function (item) { return item.id === current; })) {
      options += '<option value="' + escHtml(current) + '">' + escHtml(t("llm.chatgpt.missingAccount")) + '</option>';
    }
    options += accounts.map(function (item) {
      var label = item.label || item.email || t("llm.chatgpt.account");
      return '<option value="' + escHtml(item.id) + '">' + escHtml(label)
        + (item.connected ? "" : " · " + escHtml(t("llm.chatgpt.state.signed_out"))) + '</option>';
    }).join("");
    if (account.innerHTML !== options) account.innerHTML = options;
    var accountReset = data.reset.indexOf("chatgptAccount") >= 0;
    account.value = current;
    account.disabled = data.saving || data.authBusy || accountReset;
    setAttr(account, "data-reset", accountReset ? "true" : null);
    syncFieldMeta(data, "chatgptAccount");

    var authKind = data.authBusy ? "working" : data.login ? "pending" : data.selectedAccount() ? "connected" : "signed_out";
    var authStateEl = root.querySelector("#llm-auth-state");
    authStateEl.textContent = t("llm.chatgpt.state." + authKind);
    setAttr(authStateEl, "data-tone", authKind === "connected" ? "success" : authKind === "pending" || authKind === "working" ? "amber" : "neutral");

    var selected = data.selectedAccount();
    var paused = root.querySelector("#llm-auth-paused");
    paused.hidden = !selected || !selected.usagePaused;
    root.querySelector("#llm-auth-error").textContent = data.authError;
    root.querySelector("#llm-auth-notice").textContent = data.authNotice ? t("llm.chatgpt.notice." + data.authNotice) : "";

    ["login", "reconnect", "logout"].forEach(function (action) {
      root.querySelector('[data-llm-action="' + action + '"]').disabled = data.saving || data.authBusy || !!data.login
        || (action !== "login" && !current);
    });
    var cancel = root.querySelector('[data-llm-action="cancel-login"]');
    var showPendingControls = !!data.login || data.authBusy === "login";
    cancel.hidden = !showPendingControls;
    cancel.disabled = data.saving;
    root.querySelector('[data-llm-action="refresh-auth"]').disabled = data.saving || data.authBusy;

    var link = root.querySelector("#llm-auth-open");
    var url = data.login && data.login.authorizationUrl;
    link.hidden = !url;
    link.removeAttribute("href");
    if (url && validChatgptAuthorizationUrl(url)) link.href = url;
    root.querySelector("#llm-auth-pending").hidden = !data.login;

    var pendingBanner = root.querySelector("#llm-auth-pending-banner");
    if (pendingBanner) pendingBanner.hidden = !showPendingControls && !url;
  }

  function fieldHead(key, labelFor) {
    var labelTag = labelFor
      ? '<label class="llm-field-label" for="' + labelFor + '">' + escHtml(t("llm." + key)) + '</label>'
      : '<span id="llm-' + key + '-label" class="llm-field-label">' + escHtml(t("llm." + key)) + '</span>';
    return '<div class="llm-field-head">' + labelTag
      + '<div class="llm-field-meta-inline"><span class="llm-source-tag" data-llm-source="' + key + '"></span>'
      + '<button type="button" class="llm-link-button" data-llm-reset="' + key + '" data-llm-action="reset-' + key + '">' + escHtml(t("llm.inherit")) + '</button>'
      + '</div></div>';
  }

  function form(data) {
    function modelField(key, placeholder) {
      return '<div class="llm-field">' + fieldHead(key, "llm-" + key)
        + '<div class="llm-input-row"><input id="llm-' + key + '" class="llm-input-mono" type="text" data-llm-field="' + key + '" value="' + escHtml(data.value(key)) + '"'
        + (placeholder ? ' placeholder="' + escHtml(placeholder) + '"' : '') + '>'
        + button("discover", "llm.discover", "btn-outline llm-discover-btn", ICONS.refresh) + '</div></div>';
    }

    var presetButtons = data.presets.filter(function (p) { return p.id !== "custom"; }).map(function (p) {
      return '<button type="button" class="llm-preset-pill" data-llm-action="select-preset" data-llm-preset-id="' + escHtml(p.id) + '" aria-pressed="false">' + escHtml(p.name) + '</button>';
    }).join("")
      + '<button type="button" class="llm-preset-pill" data-llm-action="select-preset" data-llm-preset-id="" aria-pressed="false" title="' + escHtml(t("llm.custom")) + '">' + escHtml(t("llm.customShort")) + '</button>';

    return '<section class="llm-provider">' + fieldHead("provider")
      + '<div class="llm-mode-grid" role="radiogroup" aria-labelledby="llm-provider-label">'
      + '<label class="llm-mode-card" data-llm-mode-card="api-key">'
      + '<input class="llm-sr-radio" type="radio" name="llm-provider" value="api-key" data-llm-field="provider" data-llm-provider-option="api-key">'
      + '<span class="llm-mode-icon">' + ICONS.key + '</span>'
      + '<span class="llm-mode-copy"><span class="llm-mode-title-row"><span class="llm-mode-name">' + escHtml(t("llm.provider.apiKeyName")) + '</span>'
      + '<span class="llm-mode-badge">' + escHtml(t("llm.provider.apiKeyBadge")) + '</span></span>'
      + '<span class="llm-mode-desc">' + escHtml(t("llm.provider.apiKeyDesc")) + '</span></span>'
      + '<span class="llm-radio-dot" aria-hidden="true"></span></label>'
      + '<label class="llm-mode-card" data-llm-mode-card="chatgpt">'
      + '<input class="llm-sr-radio" type="radio" name="llm-provider" value="chatgpt" data-llm-field="provider" data-llm-provider-option="chatgpt">'
      + '<span class="llm-mode-icon">' + ICONS.user + '</span>'
      + '<span class="llm-mode-copy"><span class="llm-mode-title-row"><span class="llm-mode-name">' + escHtml(t("llm.provider.chatgpt")) + '</span>'
      + '<span class="llm-mode-badge llm-mode-badge-preview">' + escHtml(t("llm.provider.chatgptBadge")) + '</span></span>'
      + '<span class="llm-mode-desc">' + escHtml(t("llm.provider.chatgptDesc")) + '</span></span>'
      + '<span class="llm-radio-dot" aria-hidden="true"></span></label>'
      + '<label class="llm-mode-card" data-llm-mode-card="cli">'
      + '<input class="llm-sr-radio" type="radio" name="llm-provider" value="cli" data-llm-field="provider" data-llm-provider-option="cli">'
      + '<span class="llm-mode-icon">' + ICONS.terminal + '</span>'
      + '<span class="llm-mode-copy"><span class="llm-mode-title-row"><span class="llm-mode-name">' + escHtml(t("llm.provider.cli")) + '</span>'
      + '<span class="llm-mode-badge">' + escHtml(t("llm.provider.cliBadge")) + '</span></span>'
      + '<span class="llm-mode-desc">' + escHtml(t("llm.provider.cliDesc")) + '</span></span>'
      + '<span class="llm-radio-dot" aria-hidden="true"></span></label>'
      + '</div></section>'

      + '<section class="llm-card llm-form-section" data-llm-provider-section="api-key">'
      + '<div class="llm-card-head"><h4 class="llm-card-title"><span class="config-step">01</span><span>' + escHtml(t("llm.connectionSection")) + '</span></h4>'
      + '<div class="llm-preset-group"><span class="llm-preset-label">' + escHtml(t("llm.preset")) + '</span>'
      + '<div class="llm-preset-bar" role="group" aria-label="' + escHtml(t("llm.preset")) + '">' + presetButtons + '</div></div></div>'
      + '<div class="llm-card-body"><div class="llm-field-grid llm-grid-connection">'
      + '<div class="llm-field">' + fieldHead("baseUrl", "llm-baseUrl")
      + '<input id="llm-baseUrl" class="llm-input-mono" type="text" data-llm-field="baseUrl" value="' + escHtml(data.value("baseUrl")) + '" placeholder="https://api.example.com/v1"></div>'
      + '<div class="llm-field"><div class="llm-field-head"><label class="llm-field-label" for="llm-key">API Key</label>'
      + '<div class="llm-field-meta-inline"><span id="llm-key-badge" class="llm-pill llm-pill-xs"></span><span id="llm-key-source" class="llm-source-tag"></span></div></div>'
      + '<div class="llm-input-group"><input id="llm-key" data-llm-key type="password" autocomplete="new-password" placeholder="' + escHtml(t("llm.keyHint")) + '">'
      + '<button type="button" class="llm-inline-addon" data-llm-action="reveal-key" aria-pressed="false">' + escHtml(t("llm.showKey")) + '</button></div>'
      + '<div class="llm-key-footer"><p id="llm-key-state"></p><div class="llm-credential-actions">'
      + button("clear-key", "llm.clearKey", "llm-link-button llm-link-danger") + button("reset-key", "llm.resetKey", "llm-link-button") + '</div></div></div>'
      + '</div></div></section>'

      + '<section class="llm-card llm-form-section llm-chatgpt" data-llm-provider-section="chatgpt">'
      + '<div class="llm-card-head"><h4 class="llm-card-title"><span class="config-step">01</span><span>' + escHtml(t("llm.chatgpt.title")) + '</span></h4>'
      + '<span id="llm-auth-state" class="llm-pill" role="status"></span></div>'
      + '<div class="llm-card-body llm-chatgpt-body">'
      + '<div class="llm-callout-amber">' + ICONS.info + '<p class="llm-hint">' + escHtml(t("llm.chatgpt.disclosure")) + '</p></div>'
      + '<div class="llm-field-grid llm-grid-connection llm-chatgpt-controls">'
      + '<div class="llm-field">' + fieldHead("chatgptAccount", "llm-chatgpt-account")
      + '<select id="llm-chatgpt-account" data-llm-field="chatgptAccount"></select></div>'
      + '<div class="llm-auth-actions"><div class="llm-auth-actions-main">'
      + button("login", "llm.chatgpt.login", "btn-soft") + button("reconnect", "llm.chatgpt.reconnect") + button("refresh-auth", "llm.chatgpt.refresh")
      + '</div>' + button("logout", "llm.chatgpt.logout", "btn-danger-ghost") + '</div></div>'
      + '<p id="llm-auth-paused" role="status" class="llm-callout-amber llm-hint">' + escHtml(t("llm.chatgpt.usagePaused")) + '</p>'
      + '<div id="llm-auth-pending-banner" class="llm-pending-banner" hidden><div class="llm-pending-copy">'
      + '<p id="llm-auth-pending" class="llm-hint">' + escHtml(t("llm.chatgpt.pendingHelp")) + '</p>'
      + '<a id="llm-auth-open" target="_blank" rel="noopener noreferrer" data-llm-action="open-login">' + escHtml(t("llm.chatgpt.open")) + '</a>'
      + '</div>' + button("cancel-login", "llm.chatgpt.cancel") + '</div>'
      + '<p id="llm-auth-error" role="alert"></p><p id="llm-auth-notice" role="status"></p>'
      + '</div></section>'

      + '<section class="llm-card llm-form-section llm-cli" data-llm-provider-section="cli">'
      + '<div class="llm-card-head"><h4 class="llm-card-title"><span class="config-step">01</span><span>' + escHtml(t("llm.cli.title")) + '</span></h4>'
      + '<div class="llm-cli-head-actions"><span id="llm-cli-status-pill" class="llm-pill" role="status"></span>'
      + button("refresh-cli-status", "llm.cli.detect", "btn-outline", ICONS.refresh) + '</div></div>'
      + '<div class="llm-card-body llm-cli-body">'
      + '<div class="llm-callout-amber">' + ICONS.info + '<p class="llm-hint">' + escHtml(t("llm.cli.disclosure")) + '</p></div>'
      + '<div class="llm-field-grid llm-grid-connection">'
      + '<div class="llm-field">' + fieldHead("cliBackend", "llm-cliBackend")
      + '<select id="llm-cliBackend" data-llm-field="cliBackend">'
      + '<option value="codex">' + escHtml(t("llm.cli.backend.codex")) + '</option>'
      + '<option value="antigravity">' + escHtml(t("llm.cli.backend.antigravity")) + '</option>'
      + '<option value="claude">' + escHtml(t("llm.cli.backend.claude")) + '</option>'
      + '</select></div>'
      + '<div class="llm-field">' + fieldHead("cliCommand", "llm-cliCommand")
      + '<input id="llm-cliCommand" class="llm-input-mono" type="text" data-llm-field="cliCommand" value="' + escHtml(data.value("cliCommand")) + '" placeholder="' + escHtml(t("llm.cli.commandPlaceholder")) + '">'
      + '<p id="llm-cli-detected-path" class="llm-hint llm-cli-path-hint"></p></div>'
      + '</div><p id="llm-cli-status-error" role="alert"></p></div></section>'

      + '<section class="llm-card llm-form-section llm-proxy-card">'
      + '<div class="llm-card-head"><h4 class="llm-card-title"><span>' + escHtml(t("llm.proxy")) + '</span></h4>'
      + '<span class="llm-card-meta">' + escHtml(t("llm.proxy.scopeBadge")) + '</span></div>'
      + '<div class="llm-card-body"><div class="llm-field-grid llm-grid-proxy">'
      + '<div class="llm-field">' + fieldHead("proxy", "llm-proxy-mode")
      + '<select id="llm-proxy-mode" data-llm-proxy-mode>'
      + '<option value="system">' + escHtml(t("llm.proxy.mode.system")) + '</option>'
      + '<option value="direct">' + escHtml(t("llm.proxy.mode.direct")) + '</option>'
      + '<option value="manual">' + escHtml(t("llm.proxy.mode.manual")) + '</option>'
      + '</select></div>'
      + '<div id="llm-proxy-url-wrap" class="llm-field" hidden>'
      + '<div class="llm-field-head"><label class="llm-field-label" for="llm-proxy">HTTP Proxy</label></div>'
      + '<input id="llm-proxy" class="llm-input-mono" type="text" data-llm-field="proxy" value="" placeholder="' + escHtml(t("llm.proxy.urlPlaceholder")) + '"></div>'
      + '</div><p id="llm-proxy-hint" class="llm-hint llm-proxy-hint"></p>'
      + '<p id="llm-proxy-cli-note" class="llm-hint llm-proxy-hint" hidden>' + escHtml(t("llm.proxy.cliNote")) + '</p></div></section>'

      + '<section class="llm-card llm-form-section">'
      + '<div class="llm-card-head"><h4 class="llm-card-title"><span class="config-step">02</span><span>' + escHtml(t("llm.generationSection")) + '</span></h4>'
      + '<span class="llm-card-meta">' + escHtml(t("llm.outputLimitBadge")) + '</span></div>'
      + '<div class="llm-card-body"><div class="llm-field-grid llm-grid-model">'
      + '<div class="llm-model-col">'
      + '<div data-llm-provider-section="api-key">' + modelField("model") + '</div>'
      + '<div data-llm-provider-section="chatgpt">' + modelField("chatgptModel") + '</div>'
      + '<div data-llm-provider-section="cli">' + modelField("cliModel", t("llm.cli.modelPlaceholder")) + '</div>'
      + '<p id="llm-discover-result" class="llm-discover-status" role="status"></p>'
      + '<div id="llm-models" class="llm-model-candidates"></div></div>'
      + '<div class="llm-field" data-llm-provider-section="api-key">' + fieldHead("temperature", "llm-temperature")
      + '<div class="llm-temp-controls"><input id="llm-temperature" class="llm-input-mono llm-temp-number" type="number" min="0" max="2" step="0.1" data-llm-field="temperature" value="' + escHtml(data.value("temperature")) + '">'
      + '<div class="llm-temp-slider-wrap"><input id="llm-temperature-range" class="llm-temp-range" type="range" min="0" max="2" step="0.1" data-llm-range="temperature" value="' + escHtml(clampTemperature(data.value("temperature"))) + '" aria-label="' + escHtml(t("llm.temperature")) + '">'
      + '<div class="llm-temp-ticks" aria-hidden="true"><span>' + escHtml(t("llm.temperatureLow")) + '</span><span>' + escHtml(t("llm.temperatureMid")) + '</span><span>' + escHtml(t("llm.temperatureHigh")) + '</span></div></div></div></div>'
      + '<div class="llm-callout-wash" data-llm-provider-section="chatgpt"><div class="llm-callout-title">' + escHtml(t("llm.chatgpt.parametersTitle")) + '</div>'
      + '<p class="llm-hint">' + escHtml(t("llm.chatgpt.parameters")) + '</p></div>'
      + '<div class="llm-callout-wash" data-llm-provider-section="cli"><div class="llm-callout-title">' + escHtml(t("llm.cli.parametersTitle")) + '</div>'
      + '<p class="llm-hint">' + escHtml(t("llm.cli.parameters")) + '</p></div>'
      + '</div><p class="llm-hint llm-card-footnote">' + escHtml(t("llm.outputPolicy")) + '</p></div></section>'

      + '<div class="llm-grid-bottom">'
      + '<section class="llm-card llm-probes"><div class="llm-card-body llm-probes-body"><div class="llm-probes-head">'
      + '<div class="llm-probes-actions">' + button("test", "llm.test", "btn-soft", ICONS.play)
      + '<p id="llm-test-result" class="llm-test-result" role="status"></p></div>'
      + '<span class="llm-card-meta">' + escHtml(t("llm.testScopeNote")) + '</span></div>'
      + '<p class="llm-probes-note">' + escHtml(t("llm.billing")) + '</p></div></section>'
      + '<section class="llm-card llm-runtime-card"><div class="llm-card-body llm-runtime-body">'
      + '<div class="llm-runtime-head"><h4>' + escHtml(t("config.runtimeTitle")) + '</h4><span class="llm-card-meta">' + escHtml(t("llm.runtimeLive")) + '</span></div>'
      + '<ul id="llm-runtime" aria-live="polite"></ul></div></section>'
      + '</div>';
  }

  function input(event) {
    var el = event.target;
    if (el.dataset.llmRange === "temperature") {
      model.change("temperature", el.value);
      return;
    }
    if (el.dataset.llmField === "proxy") manualProxyDraft = el.value;
    if (el.dataset.llmField && el.tagName !== "SELECT" && el.type !== "radio") model.change(el.dataset.llmField, el.value);
    if (el.hasAttribute("data-llm-key")) model.setCredential("replace", el.value);
  }

  function change(event) {
    var el = event.target;
    if (el.dataset.llmRange === "temperature") {
      model.change("temperature", el.value);
      return;
    }
    if (el.hasAttribute("data-llm-proxy-mode")) {
      var nextMode = el.value;
      if (nextMode === "manual") {
        model.change("proxy", manualProxyDraft);
        var proxyInputEl = root.querySelector('[data-llm-field="proxy"]');
        if (proxyInputEl && !proxyInputEl.disabled && typeof proxyInputEl.focus === "function") proxyInputEl.focus();
      } else {
        model.change("proxy", nextMode === "direct" ? "direct" : "system");
      }
      return;
    }
    if (el.dataset.llmField) model.change(el.dataset.llmField, el.value);
  }

  function click(event) {
    var el = event.target.closest("[data-llm-action]"); if (!el || el.disabled) return;
    var action = el.dataset.llmAction;
    if (action === "save") model.save().then(function () {
      var target = root.querySelector(model.error ? "#llm-error" : "#llm-notice");
      if (target) target.focus();
    });
    else if (action === "select-preset") {
      var presetId = el.dataset.llmPresetId || "";
      var preset = model.presets.find(function (p) { return p.id === presetId; });
      if (preset && preset.baseUrl) model.change("baseUrl", preset.baseUrl);
      else {
        if (model.reset.indexOf("baseUrl") >= 0) model.cancelInherit("baseUrl");
        var baseUrlInput = root.querySelector('[data-llm-field="baseUrl"]');
        if (baseUrlInput && !baseUrlInput.disabled && typeof baseUrlInput.focus === "function") {
          baseUrlInput.focus();
          if (typeof baseUrlInput.select === "function") baseUrlInput.select();
        }
      }
    }
    else if (action === "reveal-key") {
      var keyInput = root.querySelector("[data-llm-key]");
      var show = keyInput.type === "password";
      keyInput.type = show ? "text" : "password";
      el.textContent = t(show ? "llm.hideKey" : "llm.showKey");
      el.setAttribute("aria-pressed", String(show));
    }
    else if (action === "select-model") {
      var prov = model.value("provider");
      var modelFieldKey = prov === "chatgpt" ? "chatgptModel" : prov === "cli" ? "cliModel" : "model";
      model.change(modelFieldKey, el.dataset.modelId);
      var targetModel = root.querySelector('[data-llm-field="' + modelFieldKey + '"]');
      if (targetModel && typeof targetModel.focus === "function") targetModel.focus();
    }
    else if (action === "refresh-cli-status") model.refreshCliStatus();
    else if (action === "login" || action === "reconnect") {
      model.startLogin(action === "reconnect" ? model.value("chatgptAccount") : null).then(function (url) {
        if (url && model.login && nativeBrowser()) openLogin(url);
      });
    }
    else if (action === "open-login") {
      if (nativeBrowser()) { event.preventDefault(); openLogin(model.login && model.login.authorizationUrl); }
      else if (!model.login || !validChatgptAuthorizationUrl(model.login.authorizationUrl)) event.preventDefault();
    }
    else if (action === "cancel-login") model.cancelLogin();
    else if (action === "refresh-auth") model.refreshAuth();
    else if (action === "logout") {
      if (window.confirm(t("llm.chatgpt.confirmLogout"))) model.logout();
    }
    else if (action === "discard" || action === "retry") model.load();
    else if (action === "test" || action === "discover") model.run(action);
    else if (action === "clear-key" || action === "reset-key") {
      if (window.confirm(t(action === "clear-key" ? "llm.confirmClear" : "llm.confirmReset"))) model.setCredential(action === "clear-key" ? "clear" : "reset");
    }
    else if (action.indexOf("cancel-reset-") === 0) model.cancelInherit(action.slice(13));
    else if (action.indexOf("reset-") === 0) model.inherit(action.slice(6));
  }

  function nativeBrowser() {
    return !!(window.__SELF_ANALYST_DESKTOP__ && window.__TAURI__ && window.__TAURI__.core);
  }

  function openLogin(url) {
    if (!validChatgptAuthorizationUrl(url)) { model.browserFailed(); return; }
    var attempt = model.login && model.login.attemptId;
    if (!attempt || openingAttempt === attempt) return;
    openingAttempt = attempt; model.retryBrowser();
    Promise.resolve().then(function () {
      if (model.login && model.login.attemptId === attempt) {
        return window.__TAURI__.core.invoke("help_action", { action: "chatgpt_login", authorizationUrl: url });
      }
    }).catch(function () {
      if (model.login && model.login.attemptId === attempt) model.browserFailed();
    }).finally(function () { if (openingAttempt === attempt) openingAttempt = null; });
  }

  root.addEventListener("input", input); root.addEventListener("change", change); root.addEventListener("click", click);
  model.load();
  return { dirty: model.dirty, saving: function () { return model.saving; }, destroy: function () {
    manualProxyDraft = "";
    model.destroy(); root.removeEventListener("input", input); root.removeEventListener("change", change); root.removeEventListener("click", click); root.innerHTML = "";
  } };
}
