/* ============================================================
   SelfAnalyst Desktop - UI Helpers (Error, Status Bar, Tabs, Data Loading)
   ============================================================ */
"use strict";

// ---- Error Overlay ----

function showError(msg) {
  state.error = msg;
  state.dom.errorMessage.textContent = msg || t("error.notReady");
  state.dom.errorOverlay.classList.remove("hidden");
}

function hideError() {
  state.error = null;
  state.dom.errorOverlay.classList.add("hidden");
}

// ---- Status Bar ----

function updateStatusBar() {
  var st = state.status || {};
  var collectors = st.collectors || {};
  var contentPersistence = st.contentPersistence || {};
  var contentPersistenceFailed = contentPersistence.ready === false;

  setStatusDot(state.dom.backendDot, true, t("status.service"));
  state.dom.backendText.textContent = t("status.service");

  // Collectors
  var collectorsOk = !contentPersistenceFailed && (
    st.collectors === "running" || st.collectors_status === "running" ||
    collectors.window === "running" || collectors.afk === "running" ||
    collectors.contextTitle === "running" || collectors.content === "running");
  setStatusDot(state.dom.collectorsDot, collectorsOk, t("status.capture"));
  state.dom.collectorsText.textContent = t("status.capture");
  if (contentPersistenceFailed) {
    var persistenceTitle = t("status.contextTitleMigrationFailed");
    if (contentPersistence.error) persistenceTitle += ": " + contentPersistence.error;
    state.dom.collectorsDot.title = persistenceTitle;
    state.dom.collectorsText.title = persistenceTitle;
  } else {
    state.dom.collectorsText.title = state.dom.collectorsDot.title;
  }

  // File collector has its own persistent entry so it remains discoverable.
  var fileStatus = collectors.file || "disabled";
  setStatusDotByState(state.dom.fileDot, fileStatus, t("status.file"));
  state.dom.fileText.textContent = t("status.file");
  state.dom.fileStatusBtn.title = state.dom.fileDot.title;
  if (typeof syncFileUiVisibility === "function") {
    syncFileUiVisibility();
  }
  syncKnowledgeUiVisibility();

  // LLM
  var llmOk = st.llm && st.llm.configured;
  var llmTitle = t("status.llm") + " " + (llmOk ? t("status.ok") : t("status.notReady"));
  setStatusDot(state.dom.llmDot, llmOk, t("status.llm"));
  state.dom.llmDot.title = llmTitle;
  state.dom.llmText.textContent = t("status.llm");
  state.dom.llmText.title = llmTitle;
  renderTokenUsage();
}

function renderTokenUsage() {
  if (typeof document === "undefined" || typeof document.getElementById !== "function") return;
  var panel = document.getElementById("token-usage-detail");
  if (!panel) return;
  var usage = state.usage || {};
  var number = function (value) { return Number.isFinite(value) && value >= 0 ? value : 0; };
  var total = number(usage.totalTokens);
  var actual = number(usage.actualTokens);
  var estimated = number(usage.estimatedTokens);
  var reserved = number(usage.reservedTokens);
  var unknown = Math.max(0, total - actual - estimated - reserved);
  var rows = [["usage.accounted", total], ["usage.actual", actual], ["usage.estimated", estimated],
    ["usage.reserved", reserved], ["usage.unclassified", unknown]];
  panel.innerHTML = '<dl>' + rows.map(function (row) {
    return '<dt>' + escHtml(t(row[0])) + '</dt><dd>'
      + escHtml(row[1].toLocaleString(state.dateLocale || "en-US")) + '</dd>';
  }).join("") + '</dl><p>' + escHtml(t("usage.explanation")) + '</p>';
}

function setStatusDot(el, ok, label) {
  el.className = "status-dot " + (ok ? "green" : "orange");
  el.title = label + " " + (ok ? t("status.ok") : t("status.notReady"));
}

function setStatusDotByState(el, status, label) {
  var css = status === "running" ? "green" :
    (status === "degraded" || status === "blocked") ? "red" : "gray";
  var key = status === "running" ? "status.running" :
    status === "degraded" ? "status.degraded" :
    status === "blocked" ? "status.blocked" :
    status === "unavailable" ? "status.unavailable" : "status.disabled";
  el.className = "status-dot " + css;
  el.title = label + " " + t(key);
}

// ---- Tab Switching ----

function isKnowledgeUiEnabled(status) {
  var ui = status && status.ui;
  return !!(ui && ui.knowledgeEnabled === true);
}

function syncKnowledgeUiVisibility() {
  var visible = isKnowledgeUiEnabled(state.status);
  var nav = (state.dom && state.dom.knowledgeNavTab)
    || (typeof document !== "undefined" && typeof document.querySelector === "function"
      ? document.querySelector('[data-tab="knowledge"]') : null);
  if (nav && nav.classList) {
    nav.classList.toggle("hidden", !visible);
  }
  if (!visible && state.tab === "knowledge") {
    switchTab("agent");
  }
}

function switchTab(tab) {
  if (tab === "knowledge" && !isKnowledgeUiEnabled(state.status)) {
    return;
  }
  if (tab === "files"
      && typeof isFileCollectionEnabled === "function"
      && !isFileCollectionEnabled(state.filesOverview, state.status)) {
    if (typeof openFileSettingsModal === "function") {
      openFileSettingsModal();
    }
    return;
  }
  if (tab === "mcp") return;
  state.tab = tab;
  state.dom.tabs.forEach(function (t) {
    t.classList.toggle("active", t.dataset.tab === tab);
  });
  state.dom.tabAgent.classList.toggle("active", tab === "agent");
  state.dom.tabChat.classList.toggle("active", tab === "chat");
  state.dom.tabFiles.classList.toggle("active", tab === "files");
  var knowledgeTab = document.getElementById("tab-knowledge");
  if (knowledgeTab) knowledgeTab.classList.toggle("active", tab === "knowledge");
  if (tab === "knowledge" && typeof openKnowledge === "function") openKnowledge();

  if (tab !== "chat" && typeof closeChatPanelDrawer === "function") {
    closeChatPanelDrawer({ restoreFocus: false });
  }
  if (typeof syncChatIntegrationApprovals === "function") syncChatIntegrationApprovals();
  if (tab === "chat") {
    // ensureActiveChatSession may create a session asynchronously; re-render
    // once it resolves so a freshly created session shows up (SPEC-CSP-FE-002).
    ensureActiveChatSession().then(renderChatTab).catch(function () {});
    if (typeof refreshScheduledTasks === "function") refreshScheduledTasks();
    renderChatTab();
    setTimeout(function () {
      focusChatComposer();
    }, 100);
  } else if (tab === "files") {
    renderFilesTab();
    loadFiles();
  }
}

// ---- Config Modal ----

function openConfigModal(focusKey) {
  if (typeof focusKey !== "string") focusKey = null;
  if (state.configOpen) return switchConfigView(focusKey ? "raw" : "llm", focusKey);
  state.configReturnFocus = document.activeElement;
  state.configOpen = true;
  state.dom.configModal.classList.remove("hidden");
  if (state.dom.configCloseBtn && state.dom.configCloseBtn.focus) state.dom.configCloseBtn.focus();
  return switchConfigView(focusKey ? "raw" : "llm", focusKey);
}

function switchConfigView(view, focusKey) {
  if (state.configSaving || state.configRestarting || (state.integrationsView && state.integrationsView.saving()) || (state.observabilityView && state.observabilityView.saving())) return Promise.resolve();
  if (["llm", "raw", "storage", "privacy", "integrations", "developer"].indexOf(view) < 0) return Promise.resolve();
  if (state.configView === view && !focusKey && state.dom.configModal.dataset.view === view) return Promise.resolve();
  if ((state.configDirty || (state.llmSettingsView && state.llmSettingsView.dirty()) || (state.integrationsView && state.integrationsView.dirty()) || (state.observabilityView && state.observabilityView.dirty()))
      && !window.confirm(t("config.confirmDiscardClose"))) return Promise.resolve();
  if (state.llmSettingsView) { state.llmSettingsView.destroy(); state.llmSettingsView = null; }
  if (state.integrationsView) { state.integrationsView.destroy(); state.integrationsView = null; }
  if (state.observabilityView) { state.observabilityView.destroy(); state.observabilityView = null; }
  if (typeof stopConfigRuntimeRefresh === "function") stopConfigRuntimeRefresh();
  if (typeof stopRuntimeStorage === "function") stopRuntimeStorage();
  if (typeof stopPrivacySettings === "function") stopPrivacySettings();
  state.configLoadGeneration = (state.configLoadGeneration || 0) + 1;
  state.configDirty = false; state.configRawText = ""; state.configRawBaseline = "";
  state.configRuntime = null; state.configRuntimeError = false;
  state.configView = view;
  state.dom.configModal.dataset.view = view;
  state.dom.configGrid.classList.toggle("hidden", view === "storage");
  var storagePanel = document.getElementById("runtime-storage");
  if (storagePanel) storagePanel.classList.toggle("hidden", view !== "storage");
  var tabs = document.getElementById("config-view-tabs");
  if (tabs) tabs.querySelectorAll("button").forEach(function (button) {
    button.classList.toggle("is-active", button.dataset.configView === view);
    button.setAttribute("aria-pressed", String(button.dataset.configView === view));
  });
  if (view === "llm" && typeof mountLlmSettings === "function") {
    state.llmSettingsView = mountLlmSettings(state.dom.configGrid);
    return Promise.resolve();
  }
  if (view === "integrations" && typeof mountMcpManagement === "function") {
    state.integrationsView = mountMcpManagement(state.dom.configGrid);
    return Promise.resolve();
  }
  if (view === "developer") {
    state.observabilityView = mountObservability(state.dom.configGrid);
    return Promise.resolve();
  }
  if (view === "privacy") return mountPrivacySettings(state.dom.configGrid);
  if (view === "storage") {
    state.dom.configGrid.innerHTML = "";
    return loadRuntimeStorage();
  }
  state.dom.configGrid.innerHTML = '<div class="config-loading" role="status">' + escHtml(t("config.loading")) + '</div>';
  return loadConfig().then(function () { if (focusKey) focusConfigEditorKey(focusKey); });
}

function closeConfigModal() {
  if (state.configSaving || state.configRestarting || (state.integrationsView && state.integrationsView.saving()) || (state.observabilityView && state.observabilityView.saving())) return;
  // Guard against losing unsaved edits. SPEC-CFGUI-UI-004a.
  if ((state.configDirty || (state.llmSettingsView && state.llmSettingsView.dirty()) || (state.integrationsView && state.integrationsView.dirty()) || (state.observabilityView && state.observabilityView.dirty())) && !window.confirm(t("config.confirmDiscardClose"))) {
    return;
  }
  state.configOpen = false;
  delete state.dom.configModal.dataset.view;
  state.configLoadGeneration = (state.configLoadGeneration || 0) + 1;
  if (state.llmSettingsView) { state.llmSettingsView.destroy(); state.llmSettingsView = null; }
  if (state.integrationsView) { state.integrationsView.destroy(); state.integrationsView = null; }
  if (state.observabilityView) { state.observabilityView.destroy(); state.observabilityView = null; }
  if (typeof stopConfigRuntimeRefresh === "function") stopConfigRuntimeRefresh();
  if (typeof stopRuntimeStorage === "function") stopRuntimeStorage();
  if (typeof stopPrivacySettings === "function") stopPrivacySettings();
  state.configDirty = false;
  state.configRawText = ""; state.configRawBaseline = "";
  state.dom.configGrid.innerHTML = "";
  state.dom.configModal.classList.add("hidden");
  if (state.configReturnFocus && state.configReturnFocus.focus) state.configReturnFocus.focus();
  state.configReturnFocus = null;
}

// ---- Data Loading ----

function compatibleSummary(summary) {
  return summary && summary.statisticsVersion === "activity-afk-v2"
    && summary.calendarVersion === "day-0400-v1" && typeof summary.timezone === "string";
}

function loadAll() {
  if (state.summary && !compatibleSummary(state.summary)) {
    state.summary = null;
    if (state.tab === "agent") renderTimeline();
  }
  hideError();
  if (state.summary && state.tab === "agent") {
    renderTimeline();
  }
  state.loading = !state.summary;

  var withTimeout = function (p, ms) {
    return new Promise(function (resolve, reject) {
      var timer = setTimeout(function () { reject(new Error("timeout")); }, ms);
      p.then(function (v) { clearTimeout(timer); resolve(v); })
       .catch(function (e) { clearTimeout(timer); reject(e); });
    });
  };

  // Phase 1: status + tasks are fast — render immediately
  Promise.all([
    withTimeout(api.getStatus(), 5000).catch(function () { return null; }),
    withTimeout(api.getTasks(), 5000).catch(function () { return []; }),
    withTimeout(api.getUsage(), 5000).catch(function () { return null; })
  ]).then(function (results) {
    state.status = results[0];
    state.tasks = results[1] || [];
    state.usage = results[2];

    if (!state.status) {
      showError(t("error.notReady"));
    } else {
      hideError();
    }
    updateStatusBar();
  });

  // Phase 2: summary may refresh the open window; keep any existing snapshot on screen.
  withTimeout(requestSummary(), 30000)
    .then(function (summary) {
      if (compatibleSummary(summary)) state.summary = summary;
      state.loading = false;
      if (state.tab === "agent" && state.summary) {
        renderTimeline();
      }
    })
    .catch(function () {
      state.loading = false;
    });
}

function loadConfig() {
  var generation = state.configLoadGeneration;
  return api.getRawConfig()
    .then(function (resp) {
      if (generation !== state.configLoadGeneration) return;
      state.configRawText = resp.text || "";
      state.configRawBaseline = resp.text || "";
      state.configPath = (resp && resp.path) || "config.toml";
      state.configLoadError = false;
      state.configDirty = false;
      state.configSaveResult = null;
      state.configSaving = false;
      renderConfigTab();
      if (typeof refreshConfigRuntime === "function") return refreshConfigRuntime();
    })
    .catch(function (err) {
      if (generation !== state.configLoadGeneration) return;
      // Load failed → read-only error state, no saving on unknown content.
      // SPEC-CFGUI-UI-002c.
      state.configRawText = "";
      state.configRawBaseline = "";
      state.configLoadError = true;
      state.configDirty = false;
      state.configSaveResult = { type: "error", msg: t("config.loadConfigFailed", { msg: err.message || t("common.unknownError") }) };
      state.configSaving = false;
      renderConfigTab();
    });
}

function loadTasks() {
  return api.getTasks()
    .then(function (tasks) {
      state.tasks = tasks || [];
    })
    .catch(function () {});
}

// ---- Auto-refresh ----

var refreshTimer = null;
var summaryRequest = null;
var visibilityListenerInstalled = false;

function requestSummary() {
  if (document.hidden) return Promise.resolve(state.summary);
  if (summaryRequest) return summaryRequest;
  summaryRequest = api.getSummary().then(function (summary) {
    summaryRequest = null;
    return summary;
  }, function (error) {
    summaryRequest = null;
    throw error;
  });
  return summaryRequest;
}

function startAutoRefresh() {
  stopAutoRefresh();
  if (!visibilityListenerInstalled && typeof document.addEventListener === "function") {
    document.addEventListener("visibilitychange", function () {
      if (!document.hidden) refreshVisiblePage();
    });
    visibilityListenerInstalled = true;
  }
  refreshTimer = setInterval(refreshVisiblePage, 30000);
}

function refreshVisiblePage() {
  if (document.hidden) return;
    if (state.tab === "chat") {
      if (typeof refreshScheduledTasks === "function") refreshScheduledTasks();
      return;
    }
    if (state.tab === "files") {
      api.getStatus().catch(function () { return state.status; }).then(function (status) {
        state.status = status || state.status;
        updateStatusBar();
      });
      loadFiles();
      return;
    }
    if (state.tab !== "agent") return;
    // Status + tasks refresh fast
    Promise.all([
      api.getStatus().catch(function () { return state.status; }),
      api.getTasks().catch(function () { return state.tasks; }),
      api.getUsage().catch(function () { return state.usage; }),
    ]).then(function (results) {
      state.status = results[0];
      state.tasks = results[1] || state.tasks;
      state.usage = results[2] || state.usage;
      updateStatusBar();
    });
    // Summary refresh separately; keep the last rendered snapshot if the request fails.
    requestSummary().then(function (summary) {
      if (!compatibleSummary(summary)) return;
      state.summary = summary;
      renderTimeline();
    }).catch(function () {});
}

function stopAutoRefresh() {
  if (refreshTimer) {
    clearInterval(refreshTimer);
    refreshTimer = null;
  }
}
