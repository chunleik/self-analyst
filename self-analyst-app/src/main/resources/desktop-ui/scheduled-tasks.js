/* ============================================================
   SelfAnalyst Desktop - Scheduled Tasks UI & Proposal Cards
   ============================================================ */
"use strict";

var scheduledTaskCardStyles = [
  ".message-bubble:has(.chat-scheduled-slot:not(:empty)),.html-message:has(.chat-scheduled-slot:not(:empty)){width:min(85%,640px)!important;max-width:min(100%,640px)!important;flex:0 1 min(85%,640px)!important}",
  ".chat-scheduled-slot{display:flex;flex-direction:column;gap:10px;width:100%;min-width:0;max-width:640px;box-sizing:border-box;margin-top:8px}",
  ".chat-scheduled-slot:empty{display:none}",
  ".scheduled-card{display:flex;flex-direction:column;width:100%;box-sizing:border-box;padding:0;border:1px solid var(--border-light);border-radius:var(--radius-lg);background:var(--bg-card);color:var(--text-primary);box-shadow:var(--shadow-sm);font-size:12px;min-width:0;overflow:hidden;overflow-wrap:anywhere}",
  ".scheduled-card.is-danger-card{border-color:var(--red)}",
  ".scheduled-card-header{display:flex;align-items:flex-start;justify-content:space-between;gap:10px;padding:10px 14px;background:var(--bg-surface);border-bottom:1px solid var(--border-color)}",
  ".scheduled-card.is-danger-card .scheduled-card-header{background:var(--red-dim)}",
  ".scheduled-card-title-group{display:flex;align-items:flex-start;gap:8px;min-width:0;flex:1 1 auto}",
  ".scheduled-card-icon{display:inline-flex;align-items:center;justify-content:center;width:18px;height:18px;margin-top:1px;flex-shrink:0;color:var(--accent)}",
  ".scheduled-card.is-danger-card .scheduled-card-icon{color:var(--red)}",
  ".scheduled-card-title-stack{display:flex;flex-direction:column;gap:2px;min-width:0}",
  ".scheduled-card-title{font-size:13px;font-weight:600;line-height:1.35;color:var(--text-primary)}",
  ".scheduled-card-subtitle{font-size:11px;line-height:1.4;color:var(--text-secondary)}",
  ".scheduled-card-body{display:flex;flex-direction:column;gap:10px;padding:12px 14px;min-width:0}",
  ".scheduled-card-footer{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:10px;padding:10px 14px;border-top:1px solid var(--border-color);background:var(--bg-surface)}",
  ".scheduled-card-footer-hint{font-size:11px;line-height:1.4;color:var(--text-muted)}",
  ".scheduled-status-pill{display:inline-flex;align-items:center;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:600;line-height:1.4;white-space:nowrap;flex-shrink:0;background:var(--gray-dim);color:var(--gray)}",
  ".scheduled-status-pill.is-enabled{background:var(--green-dim);color:var(--green)}",
  ".scheduled-status-pill.is-draft{background:var(--orange-dim);color:var(--orange)}",
  ".scheduled-status-pill.is-paused{background:var(--gray-dim);color:var(--gray)}",
  ".scheduled-status-pill.is-deleted{background:var(--red-dim);color:var(--red)}",
  ".scheduled-status-pill.is-running{background:var(--accent-dim);color:var(--accent)}",
  ".scheduled-detail-meta{font-size:12px;line-height:1.45;color:var(--text-secondary)}",
  ".scheduled-danger-callout{padding:8px 10px;border-radius:var(--radius-sm);border:1px solid var(--red);background:var(--red-dim);color:var(--red);line-height:1.5;font-weight:500}",
  ".scheduled-field{display:flex;flex-direction:column;gap:4px;min-width:0}",
  ".scheduled-field label{font-size:11px;font-weight:500;color:var(--text-secondary)}",
  ".scheduled-field input,.scheduled-field select,.scheduled-field textarea{width:100%;box-sizing:border-box;font:inherit;font-size:12px;padding:7px 9px;border:1px solid var(--border-light);border-radius:var(--radius-sm);background:var(--bg-input);color:var(--text-primary)}",
  ".scheduled-field input:focus,.scheduled-field select:focus,.scheduled-field textarea:focus{border-color:var(--accent);background:var(--bg-card);box-shadow:0 0 0 2px var(--accent-dim);outline:none}",
  ".scheduled-field textarea{min-height:96px;max-height:240px;resize:vertical;line-height:1.55}",
  ".scheduled-row{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:10px;min-width:0}",
  ".scheduled-row.is-three-col{grid-template-columns:repeat(3,minmax(0,1fr))}",
  ".scheduled-row.is-four-col{grid-template-columns:repeat(2,minmax(0,1fr))}",
  ".scheduled-row.is-two-col{grid-template-columns:repeat(2,minmax(0,1fr))}",
  ".scheduled-mcp-box{display:flex;flex-direction:column;gap:6px;padding:10px 12px;border-radius:var(--radius-md);border:1px solid var(--border-color);background:var(--bg-surface)}",
  ".scheduled-mcp-header{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}",
  ".scheduled-mcp-cap{font-size:11px;padding:1px 7px;border-radius:999px;background:var(--accent-dim);color:var(--accent);font-weight:500}",
  ".scheduled-mcp-disclosure{font-size:11px;line-height:1.45;color:var(--text-muted)}",
  ".scheduled-mcp-option{display:flex;align-items:flex-start;gap:8px;font-size:12px;line-height:1.45;color:var(--text-primary);cursor:pointer}",
  ".scheduled-mcp-option input[type=checkbox]{margin-top:2px;accent-color:var(--accent)}",
  ".scheduled-mcp-option input[type=checkbox]:focus-visible{outline:2px solid var(--accent);outline-offset:2px}",
  ".scheduled-mcp-empty{display:flex;align-items:flex-start;justify-content:space-between;gap:10px;flex-wrap:wrap;padding:10px 12px;border-radius:var(--radius-md);border:1px dashed var(--border-light);background:var(--bg-surface)}",
  ".scheduled-mcp-empty-text{display:flex;flex-direction:column;gap:2px;flex:1 1 220px;min-width:0}",
  ".scheduled-mcp-empty-title{font-size:12px;font-weight:600;color:var(--text-primary)}",
  ".scheduled-mcp-empty-hint{font-size:11px;line-height:1.45;color:var(--text-muted)}",
  ".scheduled-card-actions{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin-left:auto}",
  ".scheduled-card button{font:inherit;font-size:12px;font-weight:500;padding:6px 12px;border-radius:var(--radius-sm);border:1px solid var(--border-light);background:var(--control-bg);color:var(--text-primary);cursor:pointer}",
  ".scheduled-card button:hover:not(:disabled){background:var(--bg-hover);border-color:var(--accent)}",
  ".scheduled-card button:focus-visible{outline:2px solid var(--accent);outline-offset:2px}",
  ".scheduled-card button.primary{background:var(--accent);border-color:var(--accent);color:var(--control-on-accent)}",
  ".scheduled-card button.primary:hover:not(:disabled){background:var(--accent-hover);border-color:var(--accent-hover)}",
  ".scheduled-card button.danger{background:var(--red);border-color:var(--red);color:var(--text-inverse)}",
  ".scheduled-card button.danger:hover:not(:disabled){opacity:.92}",
  ".scheduled-card button.scheduled-mcp-refresh-btn{padding:4px 10px;font-size:11px;align-self:center}",
  ".scheduled-card button:disabled{opacity:.55;cursor:default}",
  ".scheduled-error-text{color:var(--red);font-size:12px;line-height:1.45}",
  "@media (min-width:900px){.chat-scheduled-slot{min-width:min(100%,440px)}}",
  "@media (max-width:640px){.message-bubble:has(.chat-scheduled-slot:not(:empty)),.html-message:has(.chat-scheduled-slot:not(:empty)){width:100%!important;max-width:100%!important;flex:1 1 100%!important}.chat-scheduled-slot{min-width:0;max-width:100%}}",
  "@media (max-width:520px){.scheduled-row.is-three-col,.scheduled-row.is-four-col,.scheduled-row.is-two-col{grid-template-columns:minmax(0,1fr)}.scheduled-card-footer{flex-direction:column;align-items:stretch}.scheduled-card-actions{margin-left:0;justify-content:flex-end}}"
].join("");

var scheduledUiState = {
  pollTimer: null,
  polling: false,
  initialized: false,
  lastTrigger: null,
  focusedTaskId: null,
  expandedRuns: Object.create(null),
  runsCache: Object.create(null),
  cardBusy: Object.create(null),
  cardErrors: Object.create(null),
};

function scheduledTurnId(session, index) {
  if (!session || !session.messages || !session.messages[index]) return null;
  if (session.messages[index].role !== "assistant") return null;
  for (var i = index - 1; i >= 0; i--) {
    if (session.messages[i].role === "assistant") return null;
    if (session.messages[i].role === "user") return session.messages[i].id;
  }
  return null;
}

function scheduledTaskSlotHtml(session, index) {
  var turn = scheduledTurnId(session, index);
  return turn ? '<div class="chat-scheduled-slot" data-scheduled-turn="' + escHtml(turn) + '"></div>' : "";
}

function formatScheduledTimeText(iso) {
  if (!iso) return t("common.none");
  var date = new Date(iso);
  if (!Number.isFinite(date.getTime())) return String(iso);
  try {
    return date.toLocaleString(state.dateLocale || "zh-CN", {
      month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hour12: false
    });
  } catch (ignored) {
    return String(iso);
  }
}

function formatScheduleSummary(task) {
  var spec = (task && task.scheduleSpec) || {};
  var pad = function (n) { return String(n == null ? 0 : n).padStart(2, "0"); };
  var hm = pad(spec.hour) + ":" + pad(spec.minute);
  switch (task && task.scheduleKind) {
    case "daily": return t("scheduled.kind.daily") + " " + hm;
    case "weekdays": return t("scheduled.kind.weekdays") + " " + hm;
    case "weekly": return t("scheduled.kind.weekly") + " (" + (spec.daysOfWeek || []).join(",") + ") " + hm;
    case "monthly": return t("scheduled.kind.monthly") + " " + (spec.dayOfMonth || 1) + " " + hm;
    case "once": return t("scheduled.kind.once") + " " + String(spec.runAt || "");
    case "cron": return "Cron: " + String(spec.expression || "");
    default: return String((task && task.scheduleKind) || "");
  }
}

function buildScheduleSpecFromInputs(kind, timeStr, dayOfMonth, daysStr, runAt, cronExpr) {
  var parts = String(timeStr || "15:05").split(":");
  var hour = Math.max(0, Math.min(23, parseInt(parts[0], 10) || 0));
  var minute = Math.max(0, Math.min(59, parseInt(parts[1], 10) || 0));
  if (kind === "once") return { runAt: String(runAt || "").trim() };
  if (kind === "cron") return { expression: String(cronExpr || "").trim() };
  if (kind === "monthly") return { dayOfMonth: Math.max(1, Math.min(31, parseInt(dayOfMonth, 10) || 1)), hour: hour, minute: minute };
  if (kind === "weekly") {
    var days = String(daysStr || "1,2,3,4,5").split(/[^0-9]+/).map(function (v) { return parseInt(v, 10); })
      .filter(function (v) { return v >= 1 && v <= 7; });
    return { daysOfWeek: days.length ? days : [1, 2, 3, 4, 5], hour: hour, minute: minute };
  }
  return { hour: hour, minute: minute };
}

function scheduledEl(tag, text, cls) {
  var node = document.createElement(tag);
  if (cls) node.className = cls;
  if (text != null) node.textContent = String(text);
  return node;
}

function createScheduledClockIcon() {
  var wrap = scheduledEl("span", null, "scheduled-card-icon");
  wrap.setAttribute("aria-hidden", "true");
  if (typeof document !== "undefined" && typeof document.createElementNS === "function") {
    var ns = "http://www.w3.org/2000/svg";
    var svg = document.createElementNS(ns, "svg");
    svg.setAttribute("width", "15");
    svg.setAttribute("height", "15");
    svg.setAttribute("viewBox", "0 0 24 24");
    svg.setAttribute("fill", "none");
    svg.setAttribute("stroke", "currentColor");
    svg.setAttribute("stroke-width", "2");
    svg.setAttribute("stroke-linecap", "round");
    svg.setAttribute("stroke-linejoin", "round");
    var circle = document.createElementNS(ns, "circle");
    circle.setAttribute("cx", "12");
    circle.setAttribute("cy", "12");
    circle.setAttribute("r", "9");
    var poly = document.createElementNS(ns, "polyline");
    poly.setAttribute("points", "12 7 12 12 15.5 14");
    svg.appendChild(circle);
    svg.appendChild(poly);
    wrap.appendChild(svg);
  }
  return wrap;
}

function scheduledStatusPillClass(status, isRunning) {
  if (isRunning) return "is-running";
  if (status === "ENABLED") return "is-enabled";
  if (status === "DRAFT") return "is-draft";
  if (status === "PAUSED") return "is-paused";
  if (status === "DELETED") return "is-deleted";
  return "";
}

function scheduledRunStatusClass(status) {
  var upper = String(status || "").toUpperCase();
  if (upper === "SUCCEEDED") return "is-succeeded";
  if (upper === "FAILED") return "is-failed";
  if (upper === "RUNNING") return "is-running";
  if (upper === "CANCELLED") return "is-cancelled";
  if (upper.indexOf("SKIPPED") === 0) return "is-skipped";
  return "";
}

function buildScheduledCardHeader(title, subtitleText, pillText, pillClass) {
  var header = scheduledEl("div", null, "scheduled-card-header");
  var titleGroup = scheduledEl("div", null, "scheduled-card-title-group");
  titleGroup.appendChild(createScheduledClockIcon());
  var stack = scheduledEl("div", null, "scheduled-card-title-stack");
  stack.appendChild(scheduledEl("strong", title, "scheduled-card-title"));
  var subtitleEl = scheduledEl("div", subtitleText || "", "scheduled-card-subtitle");
  if (!subtitleText) subtitleEl.style.display = "none";
  stack.appendChild(subtitleEl);
  titleGroup.appendChild(stack);
  header.appendChild(titleGroup);
  header.appendChild(scheduledEl("span", pillText, "scheduled-status-pill" + (pillClass ? " " + pillClass : "")));
  return { header: header, subtitleEl: subtitleEl };
}

function buildMisfireField(initialPolicy) {
  var wrap = scheduledEl("div", null, "scheduled-field");
  wrap.appendChild(scheduledEl("label", t("scheduled.field.misfire")));
  var select = document.createElement("select");
  var selected = initialPolicy || "catch_up_once";
  ["catch_up_once", "skip"].forEach(function (policy) {
    var opt = document.createElement("option");
    opt.value = policy;
    opt.textContent = t("scheduled.misfire." + policy);
    if (policy === selected) opt.selected = true;
    select.appendChild(opt);
  });
  select.value = selected;
  wrap.appendChild(select);
  return { wrap: wrap, select: select };
}

function buildScheduledMcpSection(existingKeys, busy) {
  var availMcp = Array.isArray(state.scheduledAvailableMcpTools) ? state.scheduledAvailableMcpTools : [];
  var checkboxes = [];
  if (availMcp.length > 0) {
    var mcpBox = scheduledEl("div", null, "scheduled-mcp-box");
    var mcpHeader = scheduledEl("div", null, "scheduled-mcp-header");
    mcpHeader.appendChild(scheduledEl("strong", t("scheduled.mcp.title")));
    mcpHeader.appendChild(scheduledEl("span", t("scheduled.mcp.callLimit"), "scheduled-mcp-cap"));
    mcpBox.appendChild(mcpHeader);
    mcpBox.appendChild(scheduledEl("div", t("scheduled.mcp.disclosure"), "scheduled-mcp-disclosure"));
    availMcp.forEach(function (tool) {
      var lbl = scheduledEl("label", null, "scheduled-mcp-option");
      var cb = document.createElement("input");
      cb.type = "checkbox";
      cb.checked = !!(existingKeys && existingKeys[tool.sourceId + ":" + tool.toolName]);
      cb.value = tool.sourceId + ":" + tool.toolName;
      checkboxes.push({ cb: cb, tool: tool });
      lbl.appendChild(cb);
      lbl.appendChild(scheduledEl("span", tool.sourceId + " / " + tool.toolName
        + (tool.description ? " — " + tool.description : "")));
      mcpBox.appendChild(lbl);
    });
    return { el: mcpBox, checkboxes: checkboxes, hasTools: true };
  }

  var emptyBox = scheduledEl("div", null, "scheduled-mcp-empty");
  var textCol = scheduledEl("div", null, "scheduled-mcp-empty-text");
  textCol.appendChild(scheduledEl("div", t("scheduled.mcp.emptyTitle"), "scheduled-mcp-empty-title"));
  textCol.appendChild(scheduledEl("div", t("scheduled.mcp.emptyHint"), "scheduled-mcp-empty-hint"));
  emptyBox.appendChild(textCol);

  var refreshBtn = scheduledEl("button", t("scheduled.mcp.refresh"), "scheduled-mcp-refresh-btn");
  refreshBtn.type = "button";
  refreshBtn.disabled = !!busy;
  refreshBtn.onclick = function () {
    refreshBtn.disabled = true;
    Promise.resolve(refreshScheduledTasks({ force: true })).finally(function () {
      refreshBtn.disabled = false;
    });
  };
  emptyBox.appendChild(refreshBtn);
  return { el: emptyBox, checkboxes: [], hasTools: false };
}

function renderDraftConfirmationCard(container, task) {
  var card = scheduledEl("article", null, "scheduled-card");
  var tzSuffix = task.timezone ? " · " + String(task.timezone) : "";

  if (task.status !== "DRAFT") {
    var doneHeader = buildScheduledCardHeader(
      task.name,
      formatScheduleSummary(task) + tzSuffix,
      t("scheduled.status." + task.status),
      scheduledStatusPillClass(task.status, false)
    );
    card.appendChild(doneHeader.header);
    var doneBody = scheduledEl("div", null, "scheduled-card-body");
    if (task.nextRunAt) {
      doneBody.appendChild(scheduledEl("div", t("scheduled.nextRun") + ": " + formatScheduledTimeText(task.nextRunAt), "scheduled-detail-meta"));
    }
    card.appendChild(doneBody);
    var doneFooter = scheduledEl("div", null, "scheduled-card-footer");
    doneFooter.appendChild(scheduledEl("span", t("scheduled.localOnlyHint"), "scheduled-card-footer-hint"));
    var viewRow = scheduledEl("div", null, "scheduled-card-actions");
    var openBtn = scheduledEl("button", t("scheduled.view"), "");
    openBtn.type = "button";
    openBtn.onclick = function () { openScheduledTasksModal(openBtn, task.id); };
    viewRow.appendChild(openBtn);
    doneFooter.appendChild(viewRow);
    card.appendChild(doneFooter);
    container.appendChild(card);
    return;
  }

  var head = buildScheduledCardHeader(
    task.name,
    formatScheduleSummary(task) + tzSuffix,
    t("scheduled.status." + task.status),
    scheduledStatusPillClass(task.status, false)
  );
  card.appendChild(head.header);

  var body = scheduledEl("div", null, "scheduled-card-body");

  var nameWrap = scheduledEl("div", null, "scheduled-field");
  nameWrap.appendChild(scheduledEl("label", t("scheduled.field.name")));
  var nameInput = document.createElement("input");
  nameInput.type = "text";
  nameInput.value = task.name || "";
  nameWrap.appendChild(nameInput);
  body.appendChild(nameWrap);

  var spec = task.scheduleSpec || {};
  var pad = function (n) { return String(n == null ? 0 : n).padStart(2, "0"); };
  var row = scheduledEl("div", null, "scheduled-row is-three-col");

  var kindWrap = scheduledEl("div", null, "scheduled-field");
  kindWrap.appendChild(scheduledEl("label", t("scheduled.field.scheduleKind")));
  var kindSelect = document.createElement("select");
  ["weekdays", "daily", "weekly", "monthly", "once", "cron"].forEach(function (k) {
    var opt = document.createElement("option");
    opt.value = k;
    opt.textContent = t("scheduled.kind." + k);
    if (k === task.scheduleKind) opt.selected = true;
    kindSelect.appendChild(opt);
  });
  kindSelect.value = task.scheduleKind || "weekdays";
  kindWrap.appendChild(kindSelect);
  row.appendChild(kindWrap);

  var timeWrap = scheduledEl("div", null, "scheduled-field");
  timeWrap.appendChild(scheduledEl("label", t("scheduled.field.time")));
  var timeInput = document.createElement("input");
  timeInput.type = "time";
  timeInput.value = pad(spec.hour != null ? spec.hour : 15) + ":" + pad(spec.minute != null ? spec.minute : 5);
  timeWrap.appendChild(timeInput);
  row.appendChild(timeWrap);

  var deliveryWrap = scheduledEl("div", null, "scheduled-field");
  deliveryWrap.appendChild(scheduledEl("label", t("scheduled.field.delivery")));
  var deliverySelect = document.createElement("select");
  ["bound_session", "new_session_per_run"].forEach(function (d) {
    var opt = document.createElement("option");
    opt.value = d;
    opt.textContent = t("scheduled.delivery." + d);
    if (d === task.deliveryMode) opt.selected = true;
    deliverySelect.appendChild(opt);
  });
  deliverySelect.value = task.deliveryMode || "bound_session";
  deliveryWrap.appendChild(deliverySelect);
  row.appendChild(deliveryWrap);
  body.appendChild(row);

  var secondaryRow = scheduledEl("div", null, "scheduled-row is-two-col");
  var extraWrap = scheduledEl("div", null, "scheduled-field");
  var extraLabel = scheduledEl("label", t("scheduled.field.extra"));
  var extraInput = document.createElement("input");
  extraInput.type = "text";
  extraWrap.appendChild(extraLabel);
  extraWrap.appendChild(extraInput);
  secondaryRow.appendChild(extraWrap);

  var misfireField = buildMisfireField(task.misfirePolicy);
  secondaryRow.appendChild(misfireField.wrap);
  body.appendChild(secondaryRow);

  function updateSchedulePreview() {
    var k = kindSelect.value;
    var previewSpec = buildScheduleSpecFromInputs(k, timeInput.value, extraInput.value, extraInput.value, extraInput.value, extraInput.value);
    var previewText = formatScheduleSummary({ scheduleKind: k, scheduleSpec: previewSpec }) + tzSuffix;
    head.subtitleEl.textContent = previewText;
    head.subtitleEl.style.display = previewText ? "" : "none";
  }

  function syncExtraVisibility() {
    var k = kindSelect.value;
    timeWrap.style.display = (k === "once" || k === "cron") ? "none" : "";
    if (k === "once") {
      extraWrap.style.display = "";
      extraLabel.textContent = t("scheduled.field.runAt");
      extraInput.value = spec.runAt || "";
    } else if (k === "cron") {
      extraWrap.style.display = "";
      extraLabel.textContent = t("scheduled.field.cron");
      extraInput.value = spec.expression || "5 15 * * 1-5";
    } else if (k === "monthly") {
      extraWrap.style.display = "";
      extraLabel.textContent = t("scheduled.field.dayOfMonth");
      extraInput.value = String(spec.dayOfMonth || 1);
    } else if (k === "weekly") {
      extraWrap.style.display = "";
      extraLabel.textContent = t("scheduled.field.daysOfWeek");
      extraInput.value = (spec.daysOfWeek || [1, 2, 3, 4, 5]).join(",");
    } else {
      extraWrap.style.display = "none";
    }
    updateSchedulePreview();
  }
  syncExtraVisibility();
  kindSelect.addEventListener("change", syncExtraVisibility);
  timeInput.addEventListener("input", updateSchedulePreview);
  timeInput.addEventListener("change", updateSchedulePreview);
  extraInput.addEventListener("input", updateSchedulePreview);
  extraInput.addEventListener("change", updateSchedulePreview);

  var promptWrap = scheduledEl("div", null, "scheduled-field");
  promptWrap.appendChild(scheduledEl("label", t("scheduled.field.prompt")));
  var promptInput = document.createElement("textarea");
  promptInput.rows = 4;
  promptInput.value = task.prompt || "";
  promptWrap.appendChild(promptInput);
  body.appendChild(promptWrap);

  var mcpSection = buildScheduledMcpSection(null, !!scheduledUiState.cardBusy[task.id]);
  body.appendChild(mcpSection.el);

  if (scheduledUiState.cardErrors[task.id]) {
    var err = scheduledEl("div", scheduledUiState.cardErrors[task.id], "scheduled-error-text");
    err.setAttribute("role", "alert");
    body.appendChild(err);
  }
  card.appendChild(body);

  var footer = scheduledEl("div", null, "scheduled-card-footer");
  footer.appendChild(scheduledEl("span", t("scheduled.localOnlyHint"), "scheduled-card-footer-hint"));
  var actions = scheduledEl("div", null, "scheduled-card-actions");

  var cancelBtn = scheduledEl("button", t("action.cancel"), "");
  cancelBtn.type = "button";
  cancelBtn.disabled = !!scheduledUiState.cardBusy[task.id];
  cancelBtn.onclick = function () {
    scheduledUiState.cardBusy[task.id] = true;
    api.scheduledTasks("/" + encodeURIComponent(task.id), "DELETE").then(function () {
      delete scheduledUiState.cardBusy[task.id];
      return refreshScheduledTasks({ force: true });
    }).catch(function (error) {
      delete scheduledUiState.cardBusy[task.id];
      scheduledUiState.cardErrors[task.id] = error && error.message ? error.message : t("common.unknownError");
      mountScheduledTaskCards();
    });
  };

  var confirmBtn = scheduledEl("button", t("scheduled.confirmEnable"), "primary");
  confirmBtn.type = "button";
  confirmBtn.disabled = !!scheduledUiState.cardBusy[task.id];
  confirmBtn.onclick = function () {
    scheduledUiState.cardBusy[task.id] = true;
    scheduledUiState.cardErrors[task.id] = "";
    mountScheduledTaskCards();
    var k = kindSelect.value;
    var builtSpec = buildScheduleSpecFromInputs(k, timeInput.value, extraInput.value, extraInput.value, extraInput.value, extraInput.value);
    var selectedGrants = mcpSection.checkboxes.filter(function (entry) { return entry.cb.checked; }).map(function (entry) {
      return {
        sourceId: entry.tool.sourceId,
        toolName: entry.tool.toolName,
        definitionDigest: entry.tool.definitionDigest,
        approvedConfigRevision: entry.tool.configRevision,
        maxCallsPerRun: 8
      };
    });
    api.scheduledTasks("/" + encodeURIComponent(task.id) + "/confirm", "POST", {
      name: nameInput.value.trim(),
      prompt: promptInput.value.trim(),
      scheduleKind: k,
      scheduleSpec: builtSpec,
      misfirePolicy: misfireField.select.value,
      deliveryMode: deliverySelect.value,
      targetSessionId: deliverySelect.value === "bound_session" ? (task.targetSessionId || state.activeChatSessionId) : null,
      allowedMcpTools: selectedGrants
    }).then(function () {
      delete scheduledUiState.cardBusy[task.id];
      return refreshScheduledTasks({ force: true });
    }).catch(function (error) {
      delete scheduledUiState.cardBusy[task.id];
      scheduledUiState.cardErrors[task.id] = error && error.message ? error.message : t("common.unknownError");
      mountScheduledTaskCards();
    });
  };

  actions.appendChild(cancelBtn);
  actions.appendChild(confirmBtn);
  footer.appendChild(actions);
  card.appendChild(footer);
  container.appendChild(card);
}

function findScheduledTaskById(taskId) {
  var tasks = Array.isArray(state.scheduledTasks) ? state.scheduledTasks : [];
  for (var i = 0; i < tasks.length; i++) {
    if (tasks[i].id === taskId) return tasks[i];
  }
  return null;
}

function renderUpdateProposalCard(container, proposal) {
  var payload = proposal.payload || {};
  var existing = findScheduledTaskById(proposal.taskId);
  var card = scheduledEl("article", null, "scheduled-card");
  var title = t("scheduled.proposal.updateTitle") + (payload.name ? " · " + payload.name : "");
  var tz = payload.timezone || (existing && existing.timezone) || "";
  var tzSuffix = tz ? " · " + String(tz) : "";
  var busyKey = "proposal:" + proposal.id;

  if (proposal.status !== "PENDING") {
    var statusKey = proposal.status === "APPLIED"
      ? "scheduled.proposal.status.APPLIED_UPDATE"
      : "scheduled.proposal.status.CANCELLED";
    var pillCls = proposal.status === "APPLIED" ? "is-enabled" : "is-paused";
    var doneSub = payload.scheduleKind ? formatScheduleSummary(payload) + tzSuffix : "";
    var doneHead = buildScheduledCardHeader(title, doneSub, t(statusKey), pillCls);
    card.appendChild(doneHead.header);
    if (payload.nextRunAt) {
      var doneBody = scheduledEl("div", null, "scheduled-card-body");
      doneBody.appendChild(scheduledEl("div", t("scheduled.nextRun") + ": " + formatScheduledTimeText(payload.nextRunAt), "scheduled-detail-meta"));
      card.appendChild(doneBody);
    }
    if (proposal.status === "APPLIED") {
      var doneFooter = scheduledEl("div", null, "scheduled-card-footer");
      doneFooter.appendChild(scheduledEl("span", t("scheduled.localOnlyHint"), "scheduled-card-footer-hint"));
      var viewRow = scheduledEl("div", null, "scheduled-card-actions");
      var viewBtn = scheduledEl("button", t("scheduled.view"), "");
      viewBtn.type = "button";
      viewBtn.onclick = function () { openScheduledTasksModal(viewBtn, proposal.taskId); };
      viewRow.appendChild(viewBtn);
      doneFooter.appendChild(viewRow);
      card.appendChild(doneFooter);
    }
    container.appendChild(card);
    return;
  }

  var initialKind = payload.scheduleKind || (existing && existing.scheduleKind) || "weekdays";
  var spec = payload.scheduleSpec || (existing && existing.scheduleSpec) || {};
  var head = buildScheduledCardHeader(
    title,
    formatScheduleSummary({ scheduleKind: initialKind, scheduleSpec: spec }) + tzSuffix,
    t("scheduled.proposal.status.PENDING"),
    "is-draft"
  );
  card.appendChild(head.header);

  var body = scheduledEl("div", null, "scheduled-card-body");

  var nameWrap = scheduledEl("div", null, "scheduled-field");
  nameWrap.appendChild(scheduledEl("label", t("scheduled.field.name")));
  var nameInput = document.createElement("input");
  nameInput.type = "text";
  nameInput.value = payload.name || (existing && existing.name) || "";
  nameWrap.appendChild(nameInput);
  body.appendChild(nameWrap);

  var pad = function (n) { return String(n == null ? 0 : n).padStart(2, "0"); };
  var row = scheduledEl("div", null, "scheduled-row is-four-col");

  var statusWrap = scheduledEl("div", null, "scheduled-field");
  statusWrap.appendChild(scheduledEl("label", t("scheduled.field.status")));
  var statusSelect = document.createElement("select");
  var currentStatus = payload.status || (existing && existing.status) || "ENABLED";
  ["ENABLED", "PAUSED"].forEach(function (st) {
    var opt = document.createElement("option");
    opt.value = st;
    opt.textContent = t("scheduled.status." + st);
    if (st === currentStatus) opt.selected = true;
    statusSelect.appendChild(opt);
  });
  statusSelect.value = currentStatus;
  statusWrap.appendChild(statusSelect);
  row.appendChild(statusWrap);

  var kindWrap = scheduledEl("div", null, "scheduled-field");
  kindWrap.appendChild(scheduledEl("label", t("scheduled.field.scheduleKind")));
  var kindSelect = document.createElement("select");
  ["weekdays", "daily", "weekly", "monthly", "once", "cron"].forEach(function (k) {
    var opt = document.createElement("option");
    opt.value = k;
    opt.textContent = t("scheduled.kind." + k);
    if (k === initialKind) opt.selected = true;
    kindSelect.appendChild(opt);
  });
  kindSelect.value = initialKind;
  kindWrap.appendChild(kindSelect);
  row.appendChild(kindWrap);

  var timeWrap = scheduledEl("div", null, "scheduled-field");
  timeWrap.appendChild(scheduledEl("label", t("scheduled.field.time")));
  var timeInput = document.createElement("input");
  timeInput.type = "time";
  timeInput.value = pad(spec.hour != null ? spec.hour : 15) + ":" + pad(spec.minute != null ? spec.minute : 5);
  timeWrap.appendChild(timeInput);
  row.appendChild(timeWrap);

  var deliveryWrap = scheduledEl("div", null, "scheduled-field");
  deliveryWrap.appendChild(scheduledEl("label", t("scheduled.field.delivery")));
  var deliverySelect = document.createElement("select");
  var currentDelivery = payload.deliveryMode || (existing && existing.deliveryMode) || "bound_session";
  ["bound_session", "new_session_per_run"].forEach(function (d) {
    var opt = document.createElement("option");
    opt.value = d;
    opt.textContent = t("scheduled.delivery." + d);
    if (d === currentDelivery) opt.selected = true;
    deliverySelect.appendChild(opt);
  });
  deliverySelect.value = currentDelivery;
  deliveryWrap.appendChild(deliverySelect);
  row.appendChild(deliveryWrap);
  body.appendChild(row);

  var secondaryRow = scheduledEl("div", null, "scheduled-row is-two-col");
  var extraWrap = scheduledEl("div", null, "scheduled-field");
  var extraLabel = scheduledEl("label", t("scheduled.field.extra"));
  var extraInput = document.createElement("input");
  extraInput.type = "text";
  extraWrap.appendChild(extraLabel);
  extraWrap.appendChild(extraInput);
  secondaryRow.appendChild(extraWrap);

  var misfireField = buildMisfireField(payload.misfirePolicy || (existing && existing.misfirePolicy) || "catch_up_once");
  secondaryRow.appendChild(misfireField.wrap);
  body.appendChild(secondaryRow);

  function updateSchedulePreview() {
    var k = kindSelect.value;
    var previewSpec = buildScheduleSpecFromInputs(k, timeInput.value, extraInput.value, extraInput.value, extraInput.value, extraInput.value);
    var previewText = formatScheduleSummary({ scheduleKind: k, scheduleSpec: previewSpec }) + tzSuffix;
    head.subtitleEl.textContent = previewText;
    head.subtitleEl.style.display = previewText ? "" : "none";
  }

  function syncExtraVisibility() {
    var k = kindSelect.value;
    timeWrap.style.display = (k === "once" || k === "cron") ? "none" : "";
    if (k === "once") {
      extraWrap.style.display = "";
      extraLabel.textContent = t("scheduled.field.runAt");
      extraInput.value = spec.runAt || "";
    } else if (k === "cron") {
      extraWrap.style.display = "";
      extraLabel.textContent = t("scheduled.field.cron");
      extraInput.value = spec.expression || "5 15 * * 1-5";
    } else if (k === "monthly") {
      extraWrap.style.display = "";
      extraLabel.textContent = t("scheduled.field.dayOfMonth");
      extraInput.value = String(spec.dayOfMonth || 1);
    } else if (k === "weekly") {
      extraWrap.style.display = "";
      extraLabel.textContent = t("scheduled.field.daysOfWeek");
      extraInput.value = (spec.daysOfWeek || [1, 2, 3, 4, 5]).join(",");
    } else {
      extraWrap.style.display = "none";
    }
    updateSchedulePreview();
  }
  syncExtraVisibility();
  kindSelect.addEventListener("change", syncExtraVisibility);
  timeInput.addEventListener("input", updateSchedulePreview);
  timeInput.addEventListener("change", updateSchedulePreview);
  extraInput.addEventListener("input", updateSchedulePreview);
  extraInput.addEventListener("change", updateSchedulePreview);

  var promptWrap = scheduledEl("div", null, "scheduled-field");
  promptWrap.appendChild(scheduledEl("label", t("scheduled.field.prompt")));
  var promptInput = document.createElement("textarea");
  promptInput.rows = 4;
  promptInput.value = payload.prompt || (existing && existing.prompt) || "";
  promptWrap.appendChild(promptInput);
  body.appendChild(promptWrap);

  var existingKeys = Object.create(null);
  ((existing && existing.allowedMcpTools) || []).forEach(function (g) {
    existingKeys[g.sourceId + ":" + g.toolName] = true;
  });
  var mcpSection = buildScheduledMcpSection(existingKeys, !!scheduledUiState.cardBusy[busyKey]);
  body.appendChild(mcpSection.el);

  if (scheduledUiState.cardErrors[busyKey]) {
    var err = scheduledEl("div", scheduledUiState.cardErrors[busyKey], "scheduled-error-text");
    err.setAttribute("role", "alert");
    body.appendChild(err);
  }
  card.appendChild(body);

  var footer = scheduledEl("div", null, "scheduled-card-footer");
  footer.appendChild(scheduledEl("span", t("scheduled.localOnlyHint"), "scheduled-card-footer-hint"));
  var actions = scheduledEl("div", null, "scheduled-card-actions");

  var cancelBtn = scheduledEl("button", t("action.cancel"), "");
  cancelBtn.type = "button";
  cancelBtn.disabled = !!scheduledUiState.cardBusy[busyKey];
  cancelBtn.onclick = function () {
    scheduledUiState.cardBusy[busyKey] = true;
    api.scheduledTasks("/proposals/" + encodeURIComponent(proposal.id), "DELETE").then(function () {
      delete scheduledUiState.cardBusy[busyKey];
      return refreshScheduledTasks({ force: true });
    }).catch(function (error) {
      delete scheduledUiState.cardBusy[busyKey];
      scheduledUiState.cardErrors[busyKey] = error && error.message ? error.message : t("common.unknownError");
      mountScheduledTaskCards();
    });
  };

  var confirmBtn = scheduledEl("button", t("scheduled.confirmUpdate"), "primary");
  confirmBtn.type = "button";
  confirmBtn.disabled = !!scheduledUiState.cardBusy[busyKey];
  confirmBtn.onclick = function () {
    scheduledUiState.cardBusy[busyKey] = true;
    scheduledUiState.cardErrors[busyKey] = "";
    mountScheduledTaskCards();
    var k = kindSelect.value;
    var builtSpec = buildScheduleSpecFromInputs(k, timeInput.value, extraInput.value, extraInput.value, extraInput.value, extraInput.value);
    var reqBody = {
      name: nameInput.value.trim(),
      prompt: promptInput.value.trim(),
      status: statusSelect.value,
      scheduleKind: k,
      scheduleSpec: builtSpec,
      misfirePolicy: misfireField.select.value,
      deliveryMode: deliverySelect.value,
      targetSessionId: deliverySelect.value === "bound_session"
        ? (payload.targetSessionId || (existing && existing.targetSessionId) || state.activeChatSessionId)
        : null
    };
    if (mcpSection.hasTools) {
      reqBody.allowedMcpTools = mcpSection.checkboxes.filter(function (entry) { return entry.cb.checked; }).map(function (entry) {
        return {
          sourceId: entry.tool.sourceId,
          toolName: entry.tool.toolName,
          definitionDigest: entry.tool.definitionDigest,
          approvedConfigRevision: entry.tool.configRevision,
          maxCallsPerRun: 8
        };
      });
    }
    api.scheduledTasks("/proposals/" + encodeURIComponent(proposal.id) + "/confirm", "POST", reqBody).then(function () {
      delete scheduledUiState.cardBusy[busyKey];
      return refreshScheduledTasks({ force: true });
    }).catch(function (error) {
      delete scheduledUiState.cardBusy[busyKey];
      scheduledUiState.cardErrors[busyKey] = error && error.message ? error.message : t("common.unknownError");
      mountScheduledTaskCards();
    });
  };

  actions.appendChild(cancelBtn);
  actions.appendChild(confirmBtn);
  footer.appendChild(actions);
  card.appendChild(footer);
  container.appendChild(card);
}

function renderDeleteProposalCard(container, proposal) {
  var payload = proposal.payload || {};
  var card = scheduledEl("article", null, "scheduled-card is-danger-card");
  var title = t("scheduled.proposal.deleteTitle") + (payload.name ? " · " + payload.name : "");
  var summarySub = payload.scheduleKind
    ? formatScheduleSummary(payload) + (payload.timezone ? " · " + String(payload.timezone) : "")
    : "";
  var busyKey = "proposal:" + proposal.id;

  if (proposal.status !== "PENDING") {
    var statusKey = proposal.status === "APPLIED"
      ? "scheduled.proposal.status.APPLIED_DELETE"
      : "scheduled.proposal.status.CANCELLED";
    var pillCls = proposal.status === "APPLIED" ? "is-deleted" : "is-paused";
    var doneHead = buildScheduledCardHeader(title, summarySub, t(statusKey), pillCls);
    card.appendChild(doneHead.header);
    container.appendChild(card);
    return;
  }

  var head = buildScheduledCardHeader(title, summarySub, t("scheduled.proposal.status.PENDING"), "is-deleted");
  card.appendChild(head.header);

  var body = scheduledEl("div", null, "scheduled-card-body");
  if (payload.status) {
    body.appendChild(scheduledEl("div", t("scheduled.field.status") + ": " + t("scheduled.status." + payload.status), "scheduled-detail-meta"));
  }
  body.appendChild(scheduledEl("div", t("scheduled.deleteWarning"), "scheduled-danger-callout"));

  if (scheduledUiState.cardErrors[busyKey]) {
    var err = scheduledEl("div", scheduledUiState.cardErrors[busyKey], "scheduled-error-text");
    err.setAttribute("role", "alert");
    body.appendChild(err);
  }
  card.appendChild(body);

  var footer = scheduledEl("div", null, "scheduled-card-footer");
  footer.appendChild(scheduledEl("span", t("scheduled.localOnlyHint"), "scheduled-card-footer-hint"));
  var actions = scheduledEl("div", null, "scheduled-card-actions");

  var cancelBtn = scheduledEl("button", t("action.cancel"), "");
  cancelBtn.type = "button";
  cancelBtn.disabled = !!scheduledUiState.cardBusy[busyKey];
  cancelBtn.onclick = function () {
    scheduledUiState.cardBusy[busyKey] = true;
    api.scheduledTasks("/proposals/" + encodeURIComponent(proposal.id), "DELETE").then(function () {
      delete scheduledUiState.cardBusy[busyKey];
      return refreshScheduledTasks({ force: true });
    }).catch(function (error) {
      delete scheduledUiState.cardBusy[busyKey];
      scheduledUiState.cardErrors[busyKey] = error && error.message ? error.message : t("common.unknownError");
      mountScheduledTaskCards();
    });
  };

  var confirmBtn = scheduledEl("button", t("scheduled.confirmDelete"), "danger");
  confirmBtn.type = "button";
  confirmBtn.disabled = !!scheduledUiState.cardBusy[busyKey];
  confirmBtn.onclick = function () {
    scheduledUiState.cardBusy[busyKey] = true;
    scheduledUiState.cardErrors[busyKey] = "";
    mountScheduledTaskCards();
    api.scheduledTasks("/proposals/" + encodeURIComponent(proposal.id) + "/confirm", "POST", {}).then(function () {
      delete scheduledUiState.cardBusy[busyKey];
      return refreshScheduledTasks({ force: true });
    }).catch(function (error) {
      delete scheduledUiState.cardBusy[busyKey];
      scheduledUiState.cardErrors[busyKey] = error && error.message ? error.message : t("common.unknownError");
      mountScheduledTaskCards();
    });
  };

  actions.appendChild(cancelBtn);
  actions.appendChild(confirmBtn);
  footer.appendChild(actions);
  card.appendChild(footer);
  container.appendChild(card);
}

function mountScheduledTaskCards() {
  if (typeof getActiveChatSession !== "function") return;
  var session = getActiveChatSession();
  if (!session) return;
  var tasks = (state.scheduledTasks || []).filter(function (item) {
    return item.sourceSessionId === session.id && item.sourceTurnId;
  });
  var proposals = (state.scheduledProposals || []).filter(function (item) {
    return item.sourceSessionId === session.id && item.sourceTurnId;
  });
  var element = typeof deepChatElement === "function" && deepChatElement();
  var root = (element && element.shadowRoot) || (state.dom && state.dom.chatThread);
  if (!root || !root.querySelectorAll) return;

  root.querySelectorAll("[data-scheduled-turn]").forEach(function (slot) {
    var turn = slot.getAttribute("data-scheduled-turn");
    var matchingTasks = tasks.filter(function (item) { return item.sourceTurnId === turn; });
    var matchingProposals = proposals.filter(function (item) { return item.sourceTurnId === turn; });
    var sig = JSON.stringify([
      state.lang,
      matchingTasks,
      matchingProposals,
      state.scheduledAvailableMcpTools,
      matchingTasks.map(function (m) { return [!!scheduledUiState.cardBusy[m.id], scheduledUiState.cardErrors[m.id] || ""]; }),
      matchingProposals.map(function (p) {
        var k = "proposal:" + p.id;
        return [!!scheduledUiState.cardBusy[k], scheduledUiState.cardErrors[k] || ""];
      })
    ]);
    if (slot.scheduledSignature === sig) return;
    slot.scheduledSignature = sig;
    slot.replaceChildren();
    matchingTasks.forEach(function (task) { renderDraftConfirmationCard(slot, task); });
    matchingProposals.forEach(function (proposal) {
      if (proposal.action === "delete") renderDeleteProposalCard(slot, proposal);
      else renderUpdateProposalCard(slot, proposal);
    });
  });
}

function renderScheduledSidebarSection() {
  var listEl = typeof document !== "undefined" && document.getElementById("chat-scheduled-tasks-list");
  if (!listEl) return;
  listEl.replaceChildren();
  var tasks = Array.isArray(state.scheduledTasks) ? state.scheduledTasks : [];
  if (tasks.length === 0) {
    listEl.textContent = t("scheduled.sidebarEmpty");
    return;
  }
  var wrap = scheduledEl("div", null, "scheduled-sidebar-list");
  tasks.forEach(function (task) {
    var item = scheduledEl("button", null, "scheduled-sidebar-item");
    item.type = "button";
    var top = scheduledEl("div", null, "scheduled-sidebar-item-top");
    top.appendChild(scheduledEl("span", task.name, "scheduled-sidebar-name"));
    var isRunning = state.scheduledActiveRun && state.scheduledActiveRun.taskId === task.id;
    var pillCls = scheduledStatusPillClass(task.status, isRunning);
    top.appendChild(scheduledEl("span", t("scheduled.status." + task.status), "scheduled-status-pill" + (pillCls ? " " + pillCls : "")));
    item.appendChild(top);
    item.appendChild(scheduledEl("div", formatScheduleSummary(task), "scheduled-sidebar-meta"));
    if (task.nextRunAt) {
      item.appendChild(scheduledEl("div", t("scheduled.nextRun") + ": " + formatScheduledTimeText(task.nextRunAt), "scheduled-sidebar-meta"));
    }
    item.onclick = function () { openScheduledTasksModal(item, task.id); };
    wrap.appendChild(item);
  });
  listEl.appendChild(wrap);
}

function renderScheduledHeaderAndBanner() {
  var banner = typeof document !== "undefined" && document.getElementById("scheduled-task-running-banner");
  if (!banner) return;
  var active = state.scheduledActiveRun;
  banner.hidden = !active;
  banner.replaceChildren();
  if (!active) return;
  banner.appendChild(scheduledEl("span", t("scheduled.runningBanner", { name: active.taskName || active.taskId })));
  var cancelBtn = scheduledEl("button", t("scheduled.cancelRun"), "btn btn-sm btn-outline");
  cancelBtn.type = "button";
  cancelBtn.onclick = function () {
    cancelBtn.disabled = true;
    api.scheduledTasks("/" + encodeURIComponent(active.taskId) + "/cancel", "POST")
      .finally(function () { refreshScheduledTasks({ force: true }); });
  };
  banner.appendChild(cancelBtn);
}

function preserveComposerAndRefreshActiveSession(activeSessionId) {
  var input = typeof document !== "undefined" && document.getElementById("chat-tab-input");
  var hadFocus = input && document.activeElement === input;
  var savedValue = input ? input.value : null;
  var selStart = input ? input.selectionStart : null;
  var selEnd = input ? input.selectionEnd : null;

  return loadChatSessions(null, true).then(function () {
    var active = typeof getActiveChatSession === "function" ? getActiveChatSession() : null;
    if (active && active.id === activeSessionId && !state.chatSending) {
      return api.getSession(active.id).then(function (fresh) {
        if (!fresh || state.activeChatSessionId !== active.id || state.chatSending) return;
        active.messages = fresh.messages || [];
        active.messagesLoaded = true;
        active.updatedAt = fresh.updatedAt || active.updatedAt;
        active.title = fresh.title || active.title;
        if (typeof renderChatTab === "function") renderChatTab();
      }).catch(function () {});
    }
    if (typeof renderChatSessionList === "function") renderChatSessionList();
  }).finally(function () {
    if (input && savedValue != null && input.value !== savedValue) {
      input.value = savedValue;
    }
    if (hadFocus && input && typeof input.focus === "function") {
      input.focus();
      try {
        if (selStart != null && selEnd != null) input.setSelectionRange(selStart, selEnd);
      } catch (ignored) {}
    }
  });
}

function refreshScheduledTasks(options) {
  options = options || {};
  if (scheduledUiState.polling && !options.force) return Promise.resolve();
  scheduledUiState.polling = true;
  return api.scheduledTasks("", "GET").then(function (data) {
    var prevGen = state.scheduledChatGeneration;
    state.scheduledTasks = Array.isArray(data.tasks) ? data.tasks : [];
    state.scheduledProposals = Array.isArray(data.proposals) ? data.proposals : [];
    state.scheduledActiveRun = data.activeRun || null;
    state.scheduledAvailableMcpTools = Array.isArray(data.availableMcpTools) ? data.availableMcpTools : [];
    state.scheduledUnreadSessions = Array.isArray(data.unreadSessionIds) ? data.unreadSessionIds : [];
    state.scheduledChatGeneration = typeof data.chatGeneration === "number" ? data.chatGeneration : prevGen;
    state.scheduledTasksError = "";
    renderScheduledHeaderAndBanner();
    renderScheduledSidebarSection();
    mountScheduledTaskCards();
    if (state.scheduledTasksOpen) renderScheduledTasksModal();
    if (typeof renderChatSessionList === "function") renderChatSessionList();

    if (prevGen != null && state.scheduledChatGeneration != null && state.scheduledChatGeneration > prevGen && !state.chatSending) {
      return preserveComposerAndRefreshActiveSession(state.activeChatSessionId);
    }
  }).catch(function (error) {
    // Legacy unmanaged localhost returns 403; degrade silently.
    if (error && (error.status === 403 || error.status === 503)) return;
    state.scheduledTasksError = error && error.message ? error.message : "";
    if (state.scheduledTasksOpen) renderScheduledTasksModal();
  }).finally(function () {
    scheduledUiState.polling = false;
  });
}

function markScheduledSessionRead(sessionId) {
  if (!sessionId || !Array.isArray(state.scheduledUnreadSessions)) return;
  if (state.scheduledUnreadSessions.indexOf(sessionId) < 0) return;
  state.scheduledUnreadSessions = state.scheduledUnreadSessions.filter(function (id) { return id !== sessionId; });
  if (typeof renderChatSessionList === "function") renderChatSessionList();
  api.scheduledTasks("/sessions/" + encodeURIComponent(sessionId) + "/read", "POST").catch(function () {});
}

function loadScheduledTaskRuns(taskId) {
  return api.scheduledTasks("/" + encodeURIComponent(taskId) + "/runs?limit=10&offset=0", "GET")
    .then(function (resp) {
      scheduledUiState.runsCache[taskId] = resp.runs || [];
      if (state.scheduledTasksOpen) renderScheduledTasksModal();
    }).catch(function () {});
}

function openScheduledTasksModal(trigger, focusTaskId) {
  var modal = document.getElementById("scheduled-tasks-modal");
  if (!modal) return;
  scheduledUiState.lastTrigger = trigger || document.activeElement;
  scheduledUiState.focusedTaskId = focusTaskId || null;
  state.scheduledTasksOpen = true;
  if (focusTaskId) {
    scheduledUiState.expandedRuns[focusTaskId] = true;
  }
  modal.classList.remove("hidden");
  renderScheduledTasksModal();
  refreshScheduledTasks({ force: true });
  if (focusTaskId) {
    loadScheduledTaskRuns(focusTaskId);
  }
  var closeBtn = document.getElementById("scheduled-tasks-close-btn");
  if (closeBtn && typeof closeBtn.focus === "function") closeBtn.focus();
}

function closeScheduledTasksModal() {
  var modal = document.getElementById("scheduled-tasks-modal");
  if (!modal) return;
  state.scheduledTasksOpen = false;
  scheduledUiState.focusedTaskId = null;
  modal.classList.add("hidden");
  if (scheduledUiState.lastTrigger && typeof scheduledUiState.lastTrigger.focus === "function") {
    scheduledUiState.lastTrigger.focus();
  }
}

function renderScheduledTasksModal() {
  var body = document.getElementById("scheduled-tasks-modal-body");
  if (!body) return;
  body.replaceChildren();

  body.appendChild(scheduledEl("div", t("scheduled.chatManagedHint"), "scheduled-detail-meta"));

  if (state.scheduledTasksError) {
    var err = scheduledEl("div", state.scheduledTasksError, "scheduled-error-text");
    err.setAttribute("role", "alert");
    body.appendChild(err);
  }

  var list = scheduledEl("div", null, "scheduled-task-list");
  var tasks = state.scheduledTasks || [];
  if (tasks.length === 0) {
    list.appendChild(scheduledEl("p", t("scheduled.empty")));
  } else {
    tasks.forEach(function (task) {
      var focused = scheduledUiState.focusedTaskId && scheduledUiState.focusedTaskId === task.id;
      var card = scheduledEl("article", null, "scheduled-card" + (focused ? " is-focused" : ""));
      var isRunning = state.scheduledActiveRun && state.scheduledActiveRun.taskId === task.id;
      var subText = formatScheduleSummary(task) + (task.timezone ? " · " + String(task.timezone) : "");
      var head = buildScheduledCardHeader(
        task.name,
        subText,
        t("scheduled.status." + task.status),
        scheduledStatusPillClass(task.status, isRunning)
      );
      card.appendChild(head.header);

      var cardBody = scheduledEl("div", null, "scheduled-card-body");
      if (task.nextRunAt) {
        cardBody.appendChild(scheduledEl("div", t("scheduled.nextRun") + ": " + formatScheduledTimeText(task.nextRunAt), "scheduled-detail-meta"));
      }
      if (task.lastRunStatus) {
        cardBody.appendChild(scheduledEl("div", t("scheduled.lastRun") + ": " + task.lastRunStatus
          + (task.lastErrorCode ? " (" + task.lastErrorCode + ")" : ""), "scheduled-detail-meta"));
      }
      var metaParts = [];
      if (task.misfirePolicy) metaParts.push(t("scheduled.field.misfire") + ": " + t("scheduled.misfire." + task.misfirePolicy));
      if (task.deliveryMode) metaParts.push(t("scheduled.field.delivery") + ": " + t("scheduled.delivery." + task.deliveryMode));
      if (metaParts.length > 0) {
        cardBody.appendChild(scheduledEl("div", metaParts.join(" · "), "scheduled-detail-meta"));
      }
      if (task.prompt) {
        cardBody.appendChild(scheduledEl("div", task.prompt, "scheduled-detail-prompt"));
      }
      if (Array.isArray(task.allowedMcpTools) && task.allowedMcpTools.length > 0) {
        var grantsText = task.allowedMcpTools.map(function (g) {
          return g.sourceId + " / " + g.toolName;
        }).join(", ");
        cardBody.appendChild(scheduledEl("div", t("scheduled.field.mcpGrants") + ": " + grantsText, "scheduled-detail-meta"));
      }

      if (scheduledUiState.expandedRuns[task.id]) {
        var runsDiv = scheduledEl("div", null, "scheduled-runs-list");
        var runs = scheduledUiState.runsCache[task.id] || [];
        if (runs.length === 0) {
          runsDiv.appendChild(scheduledEl("div", t("scheduled.noRuns"), "scheduled-detail-meta"));
        } else {
          runs.forEach(function (r) {
            var runRow = scheduledEl("div", null, "scheduled-run-row");
            var runMeta = scheduledEl("span", null, "scheduled-run-meta");
            runMeta.appendChild(scheduledEl("span", formatScheduledTimeText(r.startedAt) + " · " + r.triggerType));
            if (r.errorCode) {
              runMeta.appendChild(scheduledEl("span", "(" + r.errorCode + ")"));
            }
            runRow.appendChild(runMeta);
            var statusCls = scheduledRunStatusClass(r.status);
            runRow.appendChild(scheduledEl("span", r.status, "scheduled-run-status" + (statusCls ? " " + statusCls : "")));
            runsDiv.appendChild(runRow);
          });
        }
        cardBody.appendChild(runsDiv);
      }
      card.appendChild(cardBody);

      var footer = scheduledEl("div", null, "scheduled-card-footer");
      var actions = scheduledEl("div", null, "scheduled-card-actions");

      if (isRunning) {
        var stopBtn = scheduledEl("button", t("scheduled.cancelRun"), "danger");
        stopBtn.type = "button";
        stopBtn.onclick = function () {
          api.scheduledTasks("/" + encodeURIComponent(task.id) + "/cancel", "POST")
            .then(function () { return refreshScheduledTasks({ force: true }); });
        };
        actions.appendChild(stopBtn);
      } else if (task.status === "ENABLED") {
        var runBtn = scheduledEl("button", t("scheduled.runNow"), "");
        runBtn.type = "button";
        runBtn.onclick = function () {
          api.scheduledTasks("/" + encodeURIComponent(task.id) + "/run", "POST")
            .then(function () { return refreshScheduledTasks({ force: true }); });
        };
        actions.appendChild(runBtn);
      }

      var jumpTarget = task.targetSessionId || task.sourceSessionId;
      if (jumpTarget) {
        var jumpBtn = scheduledEl("button", t("scheduled.jumpSession"), "");
        jumpBtn.type = "button";
        jumpBtn.onclick = function () {
          closeScheduledTasksModal();
          state.activeChatSessionId = jumpTarget;
          markScheduledSessionRead(jumpTarget);
          if (typeof renderChatTab === "function") renderChatTab();
        };
        actions.appendChild(jumpBtn);
      }

      var historyBtn = scheduledEl("button", t("scheduled.history"), "");
      historyBtn.type = "button";
      historyBtn.onclick = function () {
        var open = !scheduledUiState.expandedRuns[task.id];
        scheduledUiState.expandedRuns[task.id] = open;
        if (open) {
          loadScheduledTaskRuns(task.id);
        } else {
          renderScheduledTasksModal();
        }
      };
      actions.appendChild(historyBtn);

      footer.appendChild(actions);
      card.appendChild(footer);
      list.appendChild(card);
    });
  }
  body.appendChild(list);
}

function initScheduledTasksUi() {
  if (scheduledUiState.initialized) return;
  scheduledUiState.initialized = true;
  var viewBtn = document.getElementById("scheduled-tasks-view-btn");
  var closeBtn = document.getElementById("scheduled-tasks-close-btn");
  var modal = document.getElementById("scheduled-tasks-modal");
  if (viewBtn) viewBtn.addEventListener("click", function () { openScheduledTasksModal(viewBtn); });
  if (closeBtn) closeBtn.addEventListener("click", closeScheduledTasksModal);
  if (modal) {
    var overlay = modal.querySelector(".config-modal-overlay");
    if (overlay) overlay.addEventListener("click", closeScheduledTasksModal);
    modal.addEventListener("keydown", function (e) {
      if (e.key === "Escape") { e.preventDefault(); closeScheduledTasksModal(); return; }
      if (e.key !== "Tab") return;
      var focusable = Array.from(modal.querySelectorAll("button:not(:disabled),input:not(:disabled),select:not(:disabled),textarea:not(:disabled)"))
        .filter(function (el) { return el.getClientRects().length > 0; });
      if (!focusable.length) return;
      var first = focusable[0], last = focusable[focusable.length - 1];
      if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
      else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
    });
  }
  refreshScheduledTasks({ force: true });
  if (typeof setInterval === "function" && !scheduledUiState.pollTimer) {
    scheduledUiState.pollTimer = setInterval(function () {
      if (typeof document !== "undefined" && document.hidden) return;
      refreshScheduledTasks();
    }, 10000);
  }
}
