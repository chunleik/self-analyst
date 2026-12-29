"use strict";

var knowledge = {
  mounted: false,
  generation: 0,
  showRules: false,
  workspace: null,
  undoToken: null,
  inferredPreview: null,
  inferredSelected: null,
  inferredExpanded: null,
  inferredBusy: false,
  organizer: { active: false, session: null, revisitIndex: -1, busy: false, error: "", requestId: 0, mode: "clarify" }
};

function ontologyRequest(path, method, body) {
  return fetch(API_BASE + "/desktop/ontology" + path, {
    method: method || "GET",
    credentials: "same-origin",
    headers: { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body)
  }).then(function (response) {
    return chatJsonResponse(response, t("ontology.error.unavailable"));
  });
}

function knowledgeNode(tag, text, className) {
  var node = document.createElement(tag);
  if (text != null) node.textContent = text;
  if (className) node.className = className;
  return node;
}

function knowledgeButton(label, action, className) {
  var btn = knowledgeNode("button", label, className || "btn btn-outline");
  btn.type = "button";
  btn.addEventListener("click", action);
  return btn;
}

function knowledgeMessage(text, isError) {
  var node = document.getElementById("knowledge-message");
  if (!node) return;
  node.textContent = text || "";
  node.classList.toggle("knowledge-error", !!isError);
}

function openKnowledge() {
  if (!knowledge.mounted) mountKnowledge();
  return loadKnowledge();
}

function mountKnowledge() {
  var root = document.getElementById("knowledge-root");
  if (!root) return;
  knowledge.mounted = true;
  root.replaceChildren();

  var header = knowledgeNode("div", null, "knowledge-header");
  var titleWrap = knowledgeNode("div", null, "knowledge-title-wrap");
  titleWrap.append(
    knowledgeNode("h2", t("ontology.title")),
    knowledgeNode("p", t("ontology.subtitle"), "knowledge-muted")
  );

  var controls = knowledgeNode("div", null, "knowledge-controls");
  knowledge.rulesBtn = knowledgeButton(t("ontology.rulesButton", { count: 0 }), function () {
    knowledge.showRules = !knowledge.showRules;
    renderKnowledge();
  }, "btn btn-outline knowledge-rules-toggle");
  controls.append(knowledge.rulesBtn);
  header.append(titleWrap, controls);
  root.append(header);

  var message = knowledgeNode("p", "", "knowledge-status");
  message.id = "knowledge-message";
  message.setAttribute("role", "status");
  message.setAttribute("aria-live", "polite");
  root.append(message);

  knowledge.undoBar = knowledgeNode("div", null, "knowledge-undo-bar");
  knowledge.undoBar.hidden = true;
  root.append(knowledge.undoBar);

  knowledge.coverage = knowledgeNode("p", "", "knowledge-warning");
  knowledge.coverage.hidden = true;
  knowledge.coverage.setAttribute("role", "status");
  root.append(knowledge.coverage);

  var periodHelp = knowledgeNode("details", null, "knowledge-period-help");
  periodHelp.append(knowledgeNode("summary", t("ontology.periodHelp")), knowledgeNode("p", t("ontology.periodNote")));
  knowledge.omitted = knowledgeNode("p", "");
  knowledge.omitted.hidden = true;
  periodHelp.append(knowledge.omitted);
  root.append(periodHelp);

  knowledge.rulesPanel = knowledgeNode("section", null, "knowledge-rules-panel");
  knowledge.rulesPanel.hidden = true;
  root.append(knowledge.rulesPanel);

  knowledge.body = knowledgeNode("section", null, "knowledge-workspace");
  knowledge.body.setAttribute("aria-label", t("ontology.clarify.title"));
  root.append(knowledge.body);

  document.addEventListener("keydown", function (event) {
    if (event.key === "Escape" && knowledge.organizer.active) {
      closeOrganizer();
    }
  });
}

async function loadKnowledge() {
  var gen = ++knowledge.generation;
  knowledgeMessage(t("common.loading"));
  try {
    var ws = await ontologyRequest("/workspace");
    if (gen !== knowledge.generation) return;
    knowledge.workspace = ws;
    knowledge.inferredPreview = null;
    knowledge.inferredSelected = null;
    knowledge.inferredExpanded = null;
    knowledgeMessage("");
    renderKnowledge();
  } catch (error) {
    if (gen !== knowledge.generation) return;
    knowledge.workspace = null;
    knowledge.inferredPreview = null;
    knowledge.inferredSelected = null;
    knowledge.inferredExpanded = null;
    knowledge.organizer.active = false;
    knowledge.organizer.busy = false;
    knowledge.body.replaceChildren();
    knowledge.rulesPanel.hidden = true;
    knowledge.coverage.hidden = true;
    knowledge.undoBar.hidden = true;
    knowledgeMessage(error.message || t("ontology.error.unavailable"), true);
  }
}

function renderKnowledge() {
  var ws = knowledge.workspace;
  if (!ws) return;

  var prefs = ws.preferences || [];
  knowledge.rulesBtn.textContent = t("ontology.rulesButton", { count: prefs.length });

  knowledge.undoBar.replaceChildren();
  if (knowledge.undoToken) {
    knowledge.undoBar.hidden = false;
    knowledge.undoBar.append(
      knowledgeNode("span", t("ontology.clarify.appliedNotice")),
      knowledgeButton(t("ontology.clarify.undo"), undoClarification, "btn btn-outline")
    );
  } else {
    knowledge.undoBar.hidden = true;
  }

  var coverage = ws.coverage || {};
  var warnings = ["wiki", "memory"].filter(function (src) {
    return ["unavailable", "truncated"].includes(coverage[src] || "unavailable");
  });
  knowledge.coverage.hidden = !warnings.length;
  knowledge.coverage.textContent = warnings.length ? "⚠ " + t("ontology.coverage", {
    wiki: t("ontology.status." + (coverage.wiki || "unavailable")),
    memory: t("ontology.status." + (coverage.memory || "unavailable"))
  }) : "";
  var omitted = Number(coverage.coarseEntriesOmitted || 0);
  knowledge.omitted.textContent = omitted ? t("ontology.coarseOmitted", { count: omitted }) : "";
  knowledge.omitted.hidden = !omitted;

  renderRulesPanel(prefs);
  renderOrganizerWorkspace(ws);
}

function renderRulesPanel(prefs) {
  knowledge.rulesPanel.replaceChildren();
  knowledge.rulesPanel.hidden = !knowledge.showRules;
  if (!knowledge.showRules) return;

  var top = knowledgeNode("div", null, "knowledge-rules-head");
  top.append(knowledgeNode("h3", t("ontology.rulesTitle")), knowledgeNode("p", t("ontology.rulesSubtitle"), "knowledge-muted"));
  knowledge.rulesPanel.append(top);

  if (!prefs.length) {
    knowledge.rulesPanel.append(knowledgeNode("p", t("ontology.rulesEmpty"), "knowledge-muted"));
    return;
  }
  var list = knowledgeNode("div", null, "knowledge-rules-list");
  prefs.forEach(function (pref) {
    var chip = knowledgeNode("div", null, "knowledge-rule-chip");
    chip.append(knowledgeNode("span", pref.rule));
    var del = knowledgeButton("×", function () { deletePreferenceRule(pref.id); }, "knowledge-rule-delete");
    del.setAttribute("aria-label", t("ontology.rulesDelete"));
    chip.append(del);
    list.append(chip);
  });
  knowledge.rulesPanel.append(list);
}

async function deletePreferenceRule(prefId) {
  try {
    await ontologyRequest("/preferences/" + encodeURIComponent(prefId), "DELETE");
    await loadKnowledge();
    knowledgeMessage(t("ontology.rulesDeleted"));
  } catch (error) {
    knowledgeMessage(error.message || t("ontology.error.unavailable"), true);
  }
}

// ----- Offline High-Confidence Inferred Batch Confirmation -----

function formatKnowledgeDate(iso) {
  if (!iso) return "";
  var d = new Date(iso);
  if (isNaN(d.getTime())) return "";
  var y = d.getFullYear();
  var m = String(d.getMonth() + 1).padStart(2, "0");
  var day = String(d.getDate()).padStart(2, "0");
  return y + "-" + m + "-" + day;
}

function clipKnowledgeText(text, max) {
  var s = String(text || "").replace(/\s+/g, " ").trim();
  if (!s || s.length <= max) return s;
  return s.slice(0, max - 1) + "…";
}

function renderActivityDetailList(items, totalCount, matchedById) {
  var wrap = knowledgeNode("div", null, "knowledge-detail-wrap");
  var list = knowledgeNode("ul", null, "knowledge-detail-list");
  (items || []).forEach(function (item) {
    var li = knowledgeNode("li", null, "knowledge-detail-item");
    var top = knowledgeNode("div", null, "knowledge-detail-top");
    top.append(knowledgeNode("span", item.title || "", "knowledge-detail-title"));
    var metaParts = [];
    var dateText = formatKnowledgeDate(item.start);
    if (dateText) metaParts.push(dateText);
    if (item.apps && item.apps.length) metaParts.push(item.apps.slice(0, 3).join(", "));
    var matchedTerm = matchedById && item.id ? matchedById[item.id] : "";
    if (metaParts.length || matchedTerm) {
      var meta = knowledgeNode("div", null, "knowledge-detail-meta");
      if (metaParts.length) {
        meta.append(knowledgeNode("span", metaParts.join(" · "), "knowledge-detail-sub"));
      }
      if (matchedTerm) {
        meta.append(knowledgeNode("span", t("ontology.inferred.matchedTerm", { term: matchedTerm }), "knowledge-match-tag"));
      }
      top.append(meta);
    }
    li.append(top);
    var desc = clipKnowledgeText(item.description, 140);
    var titleNorm = clipKnowledgeText(item.title, 300);
    if (desc && desc !== titleNorm) {
      li.append(knowledgeNode("p", desc, "knowledge-detail-desc"));
    }
    list.append(li);
  });
  wrap.append(list);
  var shown = (items || []).length;
  var remaining = Math.max(0, (totalCount || shown) - shown);
  if (remaining > 0) {
    wrap.append(knowledgeNode("p", t("ontology.preview.moreCount", { count: remaining }), "knowledge-detail-more"));
  }
  return wrap;
}

async function loadInferredPreview() {
  if (knowledge.inferredBusy) return;
  knowledge.inferredBusy = true;
  renderKnowledge();
  try {
    var preview = await ontologyRequest("/inferred/preview");
    knowledge.inferredPreview = preview;
    knowledge.inferredSelected = {};
    knowledge.inferredExpanded = {};
    ((preview && preview.groups) || []).forEach(function (g) {
      knowledge.inferredSelected[g.projectId] = true;
      knowledge.inferredExpanded[g.projectId] = true;
    });
    knowledge.inferredBusy = false;
    renderKnowledge();
  } catch (error) {
    knowledge.inferredBusy = false;
    knowledgeMessage(error.message || t("ontology.error.unavailable"), true);
    renderKnowledge();
  }
}

async function confirmInferredBatch() {
  if (knowledge.inferredBusy) return;
  var groups = (knowledge.inferredPreview && knowledge.inferredPreview.groups) || [];
  var selectedIds = groups
    .filter(function (g) { return !knowledge.inferredSelected || knowledge.inferredSelected[g.projectId] !== false; })
    .map(function (g) { return g.projectId; });
  if (groups.length > 0 && !selectedIds.length) return;
  var payload = selectedIds.length ? { projectIds: selectedIds } : {};
  knowledge.inferredBusy = true;
  renderKnowledge();
  try {
    var result = await ontologyRequest("/inferred/confirm", "POST", payload);
    knowledge.inferredBusy = false;
    knowledge.inferredPreview = null;
    knowledge.inferredSelected = null;
    knowledge.inferredExpanded = null;
    knowledge.undoToken = result.undoToken || null;
    await loadKnowledge();
    knowledgeMessage(t("ontology.inferred.confirmedSummary", { count: result.assignedCount || 0 }));
  } catch (error) {
    knowledge.inferredBusy = false;
    knowledgeMessage(error.message || t("ontology.error.unavailable"), true);
    renderKnowledge();
  }
}

// ----- Deferred Activities Restore -----

async function restoreDeferredActivities() {
  try {
    var result = await ontologyRequest("/deferred/restore", "POST", {});
    await loadKnowledge();
    knowledgeMessage(t("ontology.deferred.restoredSummary", { count: result.restoredCount || 0 }));
  } catch (error) {
    knowledgeMessage(error.message || t("ontology.error.unavailable"), true);
  }
}

// ----- Inline AI Organizer Main Workspace -----

function closeOrganizer() {
  knowledge.organizer.requestId++;
  knowledge.organizer.active = false;
  knowledge.organizer.busy = false;
  knowledge.organizer.error = "";
  knowledge.organizer.revisitIndex = -1;
  knowledge.organizer.mode = "clarify";
  renderKnowledge();
}

async function startClarification() {
  var reqId = ++knowledge.organizer.requestId;
  knowledge.organizer.active = true;
  knowledge.organizer.busy = true;
  knowledge.organizer.error = "";
  knowledge.organizer.session = null;
  knowledge.organizer.revisitIndex = -1;
  knowledge.organizer.mode = "clarify";
  renderKnowledge();
  try {
    var session = await ontologyRequest("/clarify/start", "POST", {});
    if (reqId !== knowledge.organizer.requestId || !knowledge.organizer.active) return;
    knowledge.organizer.session = session;
    knowledge.organizer.busy = false;
    renderKnowledge();
  } catch (error) {
    if (reqId !== knowledge.organizer.requestId || !knowledge.organizer.active) return;
    knowledge.organizer.busy = false;
    knowledge.organizer.error = error.message || t("ontology.clarify.llmUnavailable");
    renderKnowledge();
  }
}

async function startApplyRulesPreview() {
  var reqId = ++knowledge.organizer.requestId;
  knowledge.organizer.active = true;
  knowledge.organizer.busy = true;
  knowledge.organizer.error = "";
  knowledge.organizer.session = null;
  knowledge.organizer.revisitIndex = -1;
  knowledge.organizer.mode = "rules";
  renderKnowledge();
  try {
    var session = await ontologyRequest("/clarify/apply-rules", "POST", {});
    if (reqId !== knowledge.organizer.requestId || !knowledge.organizer.active) return;
    if (!session || !session.proposal || !(session.proposal.totalActivities > 0)) {
      knowledge.organizer.active = false;
      knowledge.organizer.busy = false;
      knowledge.organizer.session = null;
      knowledge.organizer.mode = "clarify";
      renderKnowledge();
      knowledgeMessage(t("ontology.rulesBatch.noMatch"));
      return;
    }
    knowledge.organizer.session = session;
    knowledge.organizer.busy = false;
    renderKnowledge();
  } catch (error) {
    if (reqId !== knowledge.organizer.requestId || !knowledge.organizer.active) return;
    knowledge.organizer.busy = false;
    knowledge.organizer.error = error.message || t("ontology.clarify.llmUnavailable");
    renderKnowledge();
  }
}

async function submitClarificationAnswer(questionId, optionKey, freeText) {
  var session = knowledge.organizer.session;
  if (!session || knowledge.organizer.busy) return;
  var reqId = ++knowledge.organizer.requestId;
  var prevRevisit = knowledge.organizer.revisitIndex;
  var prevStep = session.stepIndex;
  var prevAnswersLen = (session.answers || []).length;
  var prevQ = (session.questions || []).find(function (q) { return q.id === questionId; });
  var prevFollowUps = prevQ && prevQ.followUps ? prevQ.followUps : [];
  var prevLast = prevFollowUps.length ? prevFollowUps[prevFollowUps.length - 1] : null;
  knowledge.organizer.busy = true;
  knowledge.organizer.error = "";
  renderKnowledge();
  try {
    var updated = await ontologyRequest("/clarify/" + encodeURIComponent(session.sessionId) + "/answer", "POST", {
      questionId: questionId,
      optionKey: optionKey || "",
      freeText: freeText || ""
    });
    if (reqId !== knowledge.organizer.requestId || !knowledge.organizer.active) return;
    var nextQ = (updated.questions || []).find(function (q) { return q.id === questionId; });
    var nextFollowUps = nextQ && nextQ.followUps ? nextQ.followUps : [];
    var nextLast = nextFollowUps.length ? nextFollowUps[nextFollowUps.length - 1] : null;
    var followUpAdded = nextFollowUps.length > prevFollowUps.length || (!!nextLast && (!prevLast
      || nextLast.userText !== prevLast.userText
      || nextLast.assistantReply !== prevLast.assistantReply));
    var stayedForFollowUp = !!freeText && followUpAdded
      && updated.stepIndex === prevStep
      && (updated.answers || []).length === prevAnswersLen;
    knowledge.organizer.session = updated;
    knowledge.organizer.revisitIndex = stayedForFollowUp ? prevRevisit : -1;
    knowledge.organizer.busy = false;
    renderKnowledge();
  } catch (error) {
    if (reqId !== knowledge.organizer.requestId || !knowledge.organizer.active) return;
    knowledge.organizer.busy = false;
    knowledge.organizer.error = error.message || t("ontology.error.unavailable");
    renderKnowledge();
  }
}

async function applyClarification() {
  var session = knowledge.organizer.session;
  if (!session || !session.proposal || knowledge.organizer.busy) return;
  var reqId = ++knowledge.organizer.requestId;
  knowledge.organizer.busy = true;
  knowledge.organizer.error = "";
  renderKnowledge();
  try {
    var result = await ontologyRequest("/clarify/" + encodeURIComponent(session.sessionId) + "/apply", "POST", {});
    if (reqId !== knowledge.organizer.requestId) return;
    knowledge.organizer.busy = false;
    knowledge.organizer.active = false;
    knowledge.organizer.session = null;
    knowledge.organizer.revisitIndex = -1;
    knowledge.organizer.mode = "clarify";
    knowledge.undoToken = result.undoToken || null;
    await loadKnowledge();
    var deferred = result.deferredCount || 0;
    if (deferred > 0) {
      knowledgeMessage(t("ontology.clarify.appliedSummaryWithDeferred", {
        assigned: result.assignedCount || 0,
        dismissed: result.dismissedCount || 0,
        deferred: deferred
      }));
    } else {
      knowledgeMessage(t("ontology.clarify.appliedSummary", {
        assigned: result.assignedCount || 0,
        dismissed: result.dismissedCount || 0
      }));
    }
  } catch (error) {
    if (reqId !== knowledge.organizer.requestId || !knowledge.organizer.active) return;
    knowledge.organizer.busy = false;
    knowledge.organizer.error = error.message || t("ontology.error.unavailable");
    renderKnowledge();
  }
}

async function undoClarification() {
  if (!knowledge.undoToken) return;
  try {
    await ontologyRequest("/clarify/undo", "POST", { undoToken: knowledge.undoToken });
    knowledge.undoToken = null;
    await loadKnowledge();
    knowledgeMessage(t("ontology.clarify.undone"));
  } catch (error) {
    knowledgeMessage(error.message || t("ontology.clarify.conflict"), true);
  }
}

function renderOrganizerWorkspace(ws) {
  knowledge.body.replaceChildren();
  if (knowledge.organizer.active) {
    knowledge.body.append(renderInlineOrganizer());
    return;
  }

  var pending = ws.pendingCount || 0;
  var dismissedCount = ws.dismissedCount || 0;
  var deferredCount = ws.deferredCount || 0;
  var highConfCount = ws.highConfidenceInferredCount || 0;
  var prefs = ws.preferences || [];

  if (highConfCount > 0) {
    knowledge.body.append(renderHighConfidenceSection(highConfCount));
  }

  if (pending > 0) {
    var card = knowledgeNode("div", null, "knowledge-organizer-intro");
    var row = knowledgeNode("div", null, "knowledge-intro-head");
    var info = knowledgeNode("div", null, "knowledge-intro-info");
    info.append(
      knowledgeNode("span", t("ontology.clarify.title"), "knowledge-step-badge"),
      knowledgeNode("h3", t("ontology.banner.pendingTitle", { count: pending })),
      knowledgeNode("p", ws.llmAvailable ? t("ontology.banner.pendingDesc") : t("ontology.banner.noLlmDesc"), "knowledge-muted")
    );
    var actions = knowledgeNode("div", null, "knowledge-intro-actions");
    if (prefs.length > 0) {
      var applyRulesBtn = knowledgeButton(t("ontology.rulesBatch.start"), startApplyRulesPreview, "btn btn-outline");
      if (!ws.llmAvailable) applyRulesBtn.classList.add("knowledge-btn-muted");
      actions.append(applyRulesBtn);
    }
    var startBtn = knowledgeButton(t("ontology.banner.start"), startClarification, "btn btn-primary");
    if (!ws.llmAvailable) startBtn.classList.add("knowledge-btn-muted");
    actions.append(startBtn);
    row.append(info, actions);
    card.append(row);

    var pendingItems = (ws.activities || []).filter(function (a) { return !a.dismissed && !a.deferred && a.status !== "confirmed"; });
    if (pendingItems.length) {
      var details = knowledgeNode("details", null, "knowledge-pending-preview");
      details.append(knowledgeNode("summary", t("ontology.banner.preview", { count: pendingItems.length })));
      var ul = knowledgeNode("ul", null, "knowledge-preview-list");
      pendingItems.slice(0, 12).forEach(function (item) {
        ul.append(knowledgeNode("li", item.title));
      });
      details.append(ul);
      card.append(details);
    }
    knowledge.body.append(card);
  } else {
    var done = knowledgeNode("div", null, "knowledge-organizer-done");
    done.append(knowledgeNode("span", "✓ " + t("ontology.banner.done")));
    if (dismissedCount > 0) {
      done.append(knowledgeNode("small", t("ontology.organizer.dismissedSummary", { count: dismissedCount }), "knowledge-muted"));
    }
    knowledge.body.append(done);
  }

  if (deferredCount > 0) {
    knowledge.body.append(renderDeferredSection(ws, deferredCount));
  }
}

function renderHighConfidenceSection(count) {
  var box = knowledgeNode("div", null, "knowledge-inferred-card");
  var head = knowledgeNode("div", null, "knowledge-intro-head");
  var info = knowledgeNode("div", null, "knowledge-intro-info");
  info.append(
    knowledgeNode("span", t("ontology.inferred.badge"), "knowledge-step-badge"),
    knowledgeNode("h3", t("ontology.inferred.title", { count: count })),
    knowledgeNode("p", t("ontology.inferred.desc"), "knowledge-muted")
  );

  var groups = (knowledge.inferredPreview && knowledge.inferredPreview.groups) || [];
  var hasPreview = groups.length > 0;
  var selectedGroups = groups.filter(function (g) {
    return !knowledge.inferredSelected || knowledge.inferredSelected[g.projectId] !== false;
  });
  var selectedCount = selectedGroups.reduce(function (sum, g) { return sum + (g.totalCount || 0); }, 0);
  var allSelected = hasPreview && selectedGroups.length === groups.length;
  var confirmLabel = !hasPreview
    ? t("ontology.inferred.previewBtn")
    : (allSelected || selectedCount === 0
      ? t("ontology.inferred.confirmAll")
      : t("ontology.inferred.confirmSelected", { count: selectedCount }));

  var btn = knowledgeButton(
    confirmLabel,
    hasPreview ? confirmInferredBatch : loadInferredPreview,
    hasPreview ? "btn btn-primary" : "btn btn-outline"
  );
  btn.disabled = knowledge.inferredBusy || (hasPreview && selectedCount === 0);
  head.append(info, btn);
  box.append(head);

  if (hasPreview) {
    var list = knowledgeNode("div", null, "knowledge-inferred-groups");
    groups.forEach(function (g) {
      var groupWrap = knowledgeNode("div", null, "knowledge-inferred-group");
      var headerRow = knowledgeNode("div", null, "knowledge-group-header");
      var checkbox = knowledgeNode("input", null, "knowledge-group-checkbox");
      checkbox.type = "checkbox";
      checkbox.checked = !knowledge.inferredSelected || knowledge.inferredSelected[g.projectId] !== false;
      checkbox.setAttribute("aria-label", t("ontology.inferred.selectProject", { name: g.projectName || "" }));
      checkbox.addEventListener("change", (function (pid, inputEl) {
        return function () {
          if (!knowledge.inferredSelected) knowledge.inferredSelected = {};
          knowledge.inferredSelected[pid] = !!inputEl.checked;
          renderKnowledge();
        };
      })(g.projectId, checkbox));

      var details = knowledgeNode("details", null, "knowledge-group-details");
      details.open = !knowledge.inferredExpanded || knowledge.inferredExpanded[g.projectId] !== false;
      details.addEventListener("toggle", (function (pid, detailsEl) {
        return function () {
          if (!knowledge.inferredExpanded) knowledge.inferredExpanded = {};
          knowledge.inferredExpanded[pid] = !!detailsEl.open;
        };
      })(g.projectId, details));

      var summary = knowledgeNode("summary", null, "knowledge-group-summary");
      var summaryMain = knowledgeNode("span", null, "knowledge-group-summary-main");
      summaryMain.append(knowledgeNode("span", g.projectName, "knowledge-group-name"));
      if (g.matchedTerms && g.matchedTerms.length) {
        summaryMain.append(knowledgeNode("span", t("ontology.inferred.matchedBasis", { terms: g.matchedTerms.join(" / ") }), "knowledge-match-basis"));
      }
      summary.append(summaryMain, knowledgeNode("strong", "+" + (g.totalCount || 0), "knowledge-group-count"));
      details.append(summary);

      var samples = g.sampleActivities || [];
      if (samples.length) {
        details.append(renderActivityDetailList(samples, g.totalCount || samples.length, g.matchedTermByActivityId || {}));
      }
      headerRow.append(checkbox, details);
      groupWrap.append(headerRow);
      list.append(groupWrap);
    });
    box.append(list);
    var cancelWrap = knowledgeNode("div", null, "knowledge-proposal-actions");
    cancelWrap.append(knowledgeButton(t("ontology.cancel"), function () {
      knowledge.inferredPreview = null;
      knowledge.inferredSelected = null;
      knowledge.inferredExpanded = null;
      renderKnowledge();
    }, "btn btn-outline"));
    box.append(cancelWrap);
  }
  return box;
}

function renderDeferredSection(ws, count) {
  var box = knowledgeNode("div", null, "knowledge-deferred-card");
  var head = knowledgeNode("div", null, "knowledge-intro-head");
  var info = knowledgeNode("div", null, "knowledge-intro-info");
  info.append(
    knowledgeNode("strong", t("ontology.deferred.title", { count: count })),
    knowledgeNode("p", t("ontology.deferred.desc"), "knowledge-muted")
  );
  head.append(info, knowledgeButton(t("ontology.deferred.restoreAll"), restoreDeferredActivities, "btn btn-outline"));
  box.append(head);

  var deferredItems = (ws.activities || []).filter(function (a) { return a.deferred; });
  if (deferredItems.length) {
    var details = knowledgeNode("details", null, "knowledge-pending-preview");
    details.append(knowledgeNode("summary", t("ontology.deferred.preview", { count: deferredItems.length })));
    var ul = knowledgeNode("ul", null, "knowledge-preview-list");
    deferredItems.slice(0, 12).forEach(function (item) {
      ul.append(knowledgeNode("li", item.title));
    });
    details.append(ul);
    box.append(details);
  }
  return box;
}

function renderInlineOrganizer() {
  var panel = knowledgeNode("div", null, "knowledge-organizer");
  panel.setAttribute("role", "region");
  panel.setAttribute("aria-label", t("ontology.clarify.title"));

  var session = knowledge.organizer.session;
  var total = session ? session.totalQuestions : 0;
  var rulesMode = knowledge.organizer.mode === "rules" || (session && total === 0 && !!session.proposal);
  var activeIndex = knowledge.organizer.revisitIndex >= 0
    ? knowledge.organizer.revisitIndex
    : (session ? session.stepIndex : 0);

  var head = knowledgeNode("div", null, "knowledge-organizer-head");
  var headLeft = knowledgeNode("div", null, "knowledge-organizer-head-left");
  headLeft.append(knowledgeNode("h3", rulesMode ? t("ontology.rulesBatch.title") : t("ontology.clarify.title")));
  if (session && total > 0) {
    var badgeText = activeIndex < total
      ? t("ontology.clarify.step", { current: activeIndex + 1, total: total })
      : t("ontology.clarify.review");
    headLeft.append(knowledgeNode("span", badgeText, "knowledge-step-badge"));
  } else if (rulesMode && session && session.proposal) {
    headLeft.append(knowledgeNode("span", t("ontology.clarify.review"), "knowledge-step-badge"));
  }
  var closeBtn = knowledgeButton(t("ontology.cancel"), closeOrganizer, "btn btn-outline");
  closeBtn.setAttribute("aria-label", t("ontology.cancel"));
  head.append(headLeft, closeBtn);
  panel.append(head);

  var progress = knowledgeNode("div", null, "knowledge-progress");
  var fill = knowledgeNode("div", "", "knowledge-progress-fill");
  var pct = rulesMode && session && session.proposal
    ? 100
    : (total > 0 ? Math.min(100, Math.round(((Math.min(activeIndex, total) + (activeIndex >= total ? 1 : 0)) / (total + 1)) * 100)) : 0);
  if (fill.style) fill.style.width = pct + "%";
  progress.append(fill);
  panel.append(progress);

  var stream = knowledgeNode("div", null, "knowledge-chat-stream");
  if (knowledge.organizer.error) {
    var errBox = knowledgeNode("div", null, "knowledge-organizer-error");
    errBox.append(knowledgeNode("p", knowledge.organizer.error, "knowledge-error"));
    if (!session && !knowledge.organizer.busy) {
      var retryFn = knowledge.organizer.mode === "rules" ? startApplyRulesPreview : startClarification;
      errBox.append(knowledgeButton(t("ontology.clarify.retry"), retryFn, "btn btn-primary"));
    }
    stream.append(errBox);
  }
  if (knowledge.organizer.busy && !session) {
    stream.append(knowledgeNode("p", rulesMode ? t("ontology.rulesBatch.loading") : t("ontology.clarify.loading"), "knowledge-muted"));
    panel.append(stream);
    return panel;
  }
  if (rulesMode && session && session.proposal) {
    stream.append(renderProposalCard(session.proposal, true));
    panel.append(stream);
    return panel;
  }
  if (!session || !session.questions || !session.questions.length) {
    if (!knowledge.organizer.error) {
      stream.append(knowledgeNode("p", t("ontology.clarify.empty"), "knowledge-muted"));
    }
    panel.append(stream);
    return panel;
  }

  var maxShown = Math.min(activeIndex, total - 1);
  for (var i = 0; i <= maxShown; i++) {
    var q = session.questions[i];
    var ans = i < activeIndex && session.answers && session.answers[i] ? session.answers[i] : null;
    var qCard = knowledgeNode("div", null, "knowledge-q-card");
    if (q.category || q.inferredProject) {
      var qMeta = knowledgeNode("div", null, "knowledge-q-meta");
      if (q.category) qMeta.append(knowledgeNode("small", q.category, "knowledge-muted"));
      if (q.inferredProject) {
        qMeta.append(knowledgeNode("span", t("ontology.clarify.inferredProject", { name: q.inferredProject }), "knowledge-inferred-badge"));
      }
      qCard.append(qMeta);
    }
    qCard.append(knowledgeNode("p", q.prompt, "knowledge-q-prompt"));

    var affectedTotal = q.totalActivityCount || (q.activities ? q.activities.length : 0);
    if (affectedTotal > 0 && q.activities && q.activities.length) {
      var preview = knowledgeNode("details", null, "knowledge-q-preview");
      preview.append(knowledgeNode("summary", t("ontology.clarify.affected", { count: affectedTotal })));
      var ul = knowledgeNode("ul", null, "knowledge-preview-list");
      q.activities.forEach(function (a) { ul.append(knowledgeNode("li", a.title)); });
      preview.append(ul);
      qCard.append(preview);
    }

    if (q.followUps && q.followUps.length) {
      var thread = knowledgeNode("div", null, "knowledge-followup-thread");
      q.followUps.forEach(function (turn) {
        thread.append(knowledgeNode("div", turn.userText, "knowledge-followup-user"));
        thread.append(knowledgeNode("div", turn.assistantReply, "knowledge-followup-assistant"));
      });
      qCard.append(thread);
    }

    if (!ans) {
      var opts = knowledgeNode("div", null, "knowledge-options");
      (q.options || []).forEach(function (opt) {
        var btn = knowledgeNode("button", null, "knowledge-option-btn");
        btn.type = "button";
        btn.disabled = knowledge.organizer.busy;
        var row = knowledgeNode("div", null, "knowledge-option-head");
        row.append(knowledgeNode("strong", opt.title));
        if (opt.recommended) row.append(knowledgeNode("span", t("ontology.clarify.recommended"), "knowledge-rec-badge"));
        btn.append(row);
        if (opt.description) btn.append(knowledgeNode("small", opt.description, "knowledge-muted"));
        btn.addEventListener("click", (function (qid, key) {
          return function () { submitClarificationAnswer(qid, key, ""); };
        })(q.id, opt.key));
        opts.append(btn);
      });
      qCard.append(opts);
    }
    stream.append(qCard);

    if (ans) {
      var bubble = knowledgeNode("div", null, "knowledge-answer-bubble");
      bubble.append(knowledgeNode("span", ans.label || ans.freeText));
      bubble.append(knowledgeButton(t("ontology.clarify.revisit"), (function (idx) {
        return function () { knowledge.organizer.revisitIndex = idx; renderKnowledge(); };
      })(i), "knowledge-revisit-btn"));
      stream.append(bubble);
    }
  }

  if (knowledge.organizer.busy) {
    stream.append(knowledgeNode("p", t("ontology.clarify.thinking"), "knowledge-muted"));
  }

  if (activeIndex >= total && session.proposal) {
    stream.append(renderProposalCard(session.proposal, false));
  }
  panel.append(stream);

  if (activeIndex < total) {
    var currentQ = session.questions[activeIndex];
    var form = knowledgeNode("form", null, "knowledge-chat-form");
    var input = knowledgeNode("input", null, "knowledge-chat-input");
    input.type = "text";
    input.maxLength = 300;
    input.placeholder = t("ontology.clarify.freeTextPlaceholder");
    input.disabled = knowledge.organizer.busy;
    var send = knowledgeButton(t("ontology.clarify.send"), function () {}, "btn btn-primary");
    send.type = "submit";
    send.disabled = knowledge.organizer.busy;
    form.append(input, send);
    form.addEventListener("submit", function (event) {
      event.preventDefault();
      var text = input.value.trim();
      if (!text) return;
      input.value = "";
      submitClarificationAnswer(currentQ.id, "", text);
    });
    panel.append(form);
  }
  return panel;
}

function renderProposalGroupEntry(label, countText, items, totalCount) {
  if (items && items.length) {
    var details = knowledgeNode("details", null, "knowledge-proposal-details");
    var summary = knowledgeNode("summary", null, "knowledge-proposal-summary");
    summary.append(
      knowledgeNode("span", label),
      knowledgeNode("strong", countText)
    );
    details.append(summary, renderActivityDetailList(items, totalCount, null));
    return details;
  }
  var row = knowledgeNode("div", null, "knowledge-proposal-row");
  row.append(
    knowledgeNode("span", label),
    knowledgeNode("strong", countText)
  );
  return row;
}

function renderProposalCard(proposal, rulesOnly) {
  var card = knowledgeNode("div", null, "knowledge-proposal-card");
  card.append(
    knowledgeNode("h4", t("ontology.clarify.proposalTitle", { count: proposal.totalActivities || 0 })),
    knowledgeNode("p", t("ontology.clarify.proposalDesc"), "knowledge-muted")
  );

  var groups = knowledgeNode("div", null, "knowledge-proposal-groups");
  (proposal.projectGroups || []).forEach(function (g) {
    var label = g.projectName + (g.isNew ? " (" + t("ontology.clarify.newTag") + ")" : "");
    if (g.aliasMatchedCount > 0) {
      label += " · " + t("ontology.clarify.aliasMatched", { count: g.aliasMatchedCount });
    }
    var count = g.totalCount != null ? g.totalCount : (g.activities ? g.activities.length : 0);
    groups.append(renderProposalGroupEntry(label, "+" + count, g.activities || [], count));
  });

  var dismissedCount = proposal.dismissedCount != null
    ? proposal.dismissedCount
    : (proposal.dismissedActivities ? proposal.dismissedActivities.length : 0);
  if (dismissedCount > 0) {
    groups.append(renderProposalGroupEntry(
      t("ontology.clarify.proposalDismissed"),
      String(dismissedCount),
      proposal.dismissedActivities || [],
      dismissedCount
    ));
  }

  var deferredCount = proposal.deferredCount != null
    ? proposal.deferredCount
    : (proposal.deferredActivities ? proposal.deferredActivities.length : 0);
  if (deferredCount > 0) {
    groups.append(renderProposalGroupEntry(
      t("ontology.clarify.proposalDeferred"),
      String(deferredCount),
      proposal.deferredActivities || [],
      deferredCount
    ));
  }
  card.append(groups);

  if (proposal.matchedRules && proposal.matchedRules.length) {
    var matchWrap = knowledgeNode("div", null, "knowledge-proposal-prefs");
    matchWrap.append(knowledgeNode("small", t("ontology.rulesBatch.matchedRules"), "knowledge-muted"));
    proposal.matchedRules.forEach(function (rule) {
      matchWrap.append(knowledgeNode("span", "• " + rule, "knowledge-rule-chip"));
    });
    card.append(matchWrap);
  }

  if (proposal.newPreferences && proposal.newPreferences.length) {
    var prefWrap = knowledgeNode("div", null, "knowledge-proposal-prefs");
    prefWrap.append(knowledgeNode("small", t("ontology.clarify.proposalPrefs"), "knowledge-muted"));
    proposal.newPreferences.forEach(function (rule) {
      prefWrap.append(knowledgeNode("span", "✓ " + rule, "knowledge-rule-chip"));
    });
    card.append(prefWrap);
  }

  var actions = knowledgeNode("div", null, "knowledge-proposal-actions");
  var applyBtn = knowledgeButton(t("ontology.clarify.apply"), applyClarification, "btn btn-primary");
  applyBtn.disabled = knowledge.organizer.busy;
  actions.append(applyBtn);
  if (rulesOnly) {
    actions.append(knowledgeButton(t("ontology.cancel"), closeOrganizer, "btn btn-outline"));
  } else {
    actions.append(knowledgeButton(t("ontology.clarify.restart"), function () {
      knowledge.organizer.revisitIndex = 0;
      renderKnowledge();
    }, "btn btn-outline"));
  }
  card.append(actions);
  return card;
}
