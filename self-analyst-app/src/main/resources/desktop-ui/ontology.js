"use strict";

var knowledge = {
  mounted: false,
  generation: 0,
  mode: "project",
  selectedProjectId: "all",
  showRules: false,
  showDismissed: false,
  workspace: null,
  undoToken: null,
  popover: null,
  drawer: { open: false, session: null, revisitIndex: -1, busy: false, error: "" }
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

function knowledgePeriod(item) {
  if (!item.start || !item.end) return "";
  function fmt(val) {
    var d = new Date(typeof val === "number" ? val * 1000 : val);
    return d.toLocaleTimeString(state.dateLocale || undefined, { hour: "2-digit", minute: "2-digit" });
  }
  return fmt(item.start) + " – " + fmt(item.end);
}

function knowledgeDayKey(item) {
  if (!item.start) return "undated";
  var d = new Date(typeof item.start === "number" ? item.start * 1000 : item.start);
  var y = d.getFullYear();
  var m = String(d.getMonth() + 1).padStart(2, "0");
  var day = String(d.getDate()).padStart(2, "0");
  return y + "-" + m + "-" + day;
}

function knowledgeStatusBadge(status) {
  var icons = { confirmed: "✓", inferred: "~", candidate: "?", unclassified: "○", dismissed: "—" };
  var key = icons[status] ? status : "unclassified";
  var badge = knowledgeNode("span", icons[key] + " " + t("ontology.claim." + key), "knowledge-status-badge");
  badge.setAttribute("data-status", key);
  return badge;
}

function closeKnowledgePopover() {
  if (knowledge.popover) {
    knowledge.popover.remove();
    knowledge.popover = null;
  }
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
  titleWrap.append(knowledgeNode("h2", t("ontology.title")), knowledgeNode("p", t("ontology.subtitle"), "knowledge-muted"));

  var controls = knowledgeNode("div", null, "knowledge-controls");
  var modeGroup = knowledgeNode("div", null, "knowledge-segmented");
  modeGroup.setAttribute("role", "tablist");
  knowledge.modeProjectBtn = knowledgeButton(t("ontology.mode.project"), function () {
    knowledge.mode = "project";
    renderKnowledge();
  }, "knowledge-seg-btn");
  knowledge.modeProjectBtn.setAttribute("role", "tab");
  knowledge.modeDateBtn = knowledgeButton(t("ontology.mode.date"), function () {
    knowledge.mode = "date";
    renderKnowledge();
  }, "knowledge-seg-btn");
  knowledge.modeDateBtn.setAttribute("role", "tab");
  modeGroup.append(knowledge.modeProjectBtn, knowledge.modeDateBtn);

  knowledge.rulesBtn = knowledgeButton(t("ontology.rulesButton", { count: 0 }), function () {
    knowledge.showRules = !knowledge.showRules;
    renderKnowledge();
  }, "btn btn-outline knowledge-rules-toggle");
  controls.append(modeGroup, knowledge.rulesBtn);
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

  knowledge.banner = knowledgeNode("section", null, "knowledge-banner");
  root.append(knowledge.banner);

  knowledge.body = knowledgeNode("div", null, "knowledge-workspace");
  root.append(knowledge.body);

  knowledge.drawerBackdrop = knowledgeNode("div", null, "knowledge-drawer-backdrop");
  knowledge.drawerBackdrop.hidden = true;
  knowledge.drawerBackdrop.addEventListener("click", function (event) {
    if (event.target === knowledge.drawerBackdrop) closeClarifyDrawer();
  });
  knowledge.drawerEl = knowledgeNode("aside", null, "knowledge-drawer");
  knowledge.drawerEl.setAttribute("role", "dialog");
  knowledge.drawerEl.setAttribute("aria-modal", "true");
  knowledge.drawerEl.setAttribute("aria-label", t("ontology.clarify.title"));
  knowledge.drawerBackdrop.append(knowledge.drawerEl);
  document.body.append(knowledge.drawerBackdrop);

  document.addEventListener("click", function (event) {
    if (knowledge.popover && !knowledge.popover.contains(event.target)) {
      closeKnowledgePopover();
    }
  });
  document.addEventListener("keydown", function (event) {
    if (event.key === "Escape") {
      closeKnowledgePopover();
      if (knowledge.drawer.open) closeClarifyDrawer();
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
    knowledgeMessage("");
    renderKnowledge();
  } catch (error) {
    if (gen !== knowledge.generation) return;
    knowledge.workspace = null;
    knowledge.banner.replaceChildren();
    knowledge.body.replaceChildren();
    knowledge.rulesPanel.hidden = true;
    knowledge.coverage.hidden = true;
    knowledgeMessage(error.message || t("ontology.error.unavailable"), true);
  }
}

function renderKnowledge() {
  closeKnowledgePopover();
  var ws = knowledge.workspace;
  if (!ws) return;

  knowledge.modeProjectBtn.classList.toggle("active", knowledge.mode === "project");
  knowledge.modeProjectBtn.setAttribute("aria-selected", String(knowledge.mode === "project"));
  knowledge.modeDateBtn.classList.toggle("active", knowledge.mode === "date");
  knowledge.modeDateBtn.setAttribute("aria-selected", String(knowledge.mode === "date"));

  var prefs = ws.preferences || [];
  knowledge.rulesBtn.textContent = t("ontology.rulesButton", { count: prefs.length });

  // Undo bar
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

  // Coverage warnings (quiet when healthy)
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
  renderClarifyBanner(ws);
  renderWorkspaceBody(ws);
  if (knowledge.drawer.open) renderClarifyDrawer();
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

function renderClarifyBanner(ws) {
  knowledge.banner.replaceChildren();
  var pending = ws.pendingCount || 0;
  var dismissedCount = ws.dismissedCount || 0;

  if (pending > 0) {
    var card = knowledgeNode("div", null, "knowledge-banner-card");
    var row = knowledgeNode("div", null, "knowledge-banner-row");
    var info = knowledgeNode("div", null, "knowledge-banner-info");
    info.append(
      knowledgeNode("h3", t("ontology.banner.pendingTitle", { count: pending })),
      knowledgeNode("p", ws.llmAvailable ? t("ontology.banner.pendingDesc") : t("ontology.banner.noLlmDesc"), "knowledge-muted")
    );
    var startBtn = knowledgeButton(t("ontology.banner.start"), startClarification, "btn btn-primary");
    if (!ws.llmAvailable) startBtn.classList.add("knowledge-btn-muted");
    row.append(info, startBtn);
    card.append(row);

    var pendingItems = (ws.activities || []).filter(function (a) { return !a.dismissed && a.status !== "confirmed"; });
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
    knowledge.banner.append(card);
  } else {
    var done = knowledgeNode("div", null, "knowledge-banner-done");
    done.append(knowledgeNode("span", "✓ " + t("ontology.banner.done")));
    if (dismissedCount > 0) {
      done.append(knowledgeButton(
        knowledge.showDismissed ? t("ontology.dismissed.hide") : t("ontology.dismissed.show", { count: dismissedCount }),
        function () { knowledge.showDismissed = !knowledge.showDismissed; renderKnowledge(); },
        "btn btn-outline"
      ));
    }
    knowledge.banner.append(done);
  }
}

function renderWorkspaceBody(ws) {
  knowledge.body.replaceChildren();
  var projects = ws.projects || [];
  var allActivities = (ws.activities || []).filter(function (a) {
    return !a.dismissed || knowledge.showDismissed;
  });

  var visibleActivities = allActivities;
  if (knowledge.mode === "project" && knowledge.selectedProjectId !== "all") {
    visibleActivities = allActivities.filter(function (a) {
      return a.projectId === knowledge.selectedProjectId ||
        (a.candidateProjectIds && a.candidateProjectIds.includes(knowledge.selectedProjectId));
    });
  }

  if (knowledge.mode === "project") {
    var rail = knowledgeNode("aside", null, "knowledge-projects");
    rail.setAttribute("aria-label", t("ontology.projects"));

    var allBtn = knowledgeNode("button", null, "knowledge-project-item");
    allBtn.type = "button";
    allBtn.classList.toggle("selected", knowledge.selectedProjectId === "all");
    allBtn.setAttribute("aria-current", String(knowledge.selectedProjectId === "all"));
    allBtn.append(knowledgeNode("span", t("ontology.allProjects")), knowledgeNode("small", String(allActivities.length)));
    allBtn.addEventListener("click", function () { knowledge.selectedProjectId = "all"; renderKnowledge(); });
    rail.append(allBtn);

    projects.forEach(function (proj) {
      var item = knowledgeNode("button", null, "knowledge-project-item");
      item.type = "button";
      var selected = knowledge.selectedProjectId === proj.id;
      item.classList.toggle("selected", selected);
      item.setAttribute("aria-current", String(selected));
      var nameWrap = knowledgeNode("span", null, "knowledge-project-name");
      nameWrap.append(knowledgeNode("span", "", "knowledge-dot"), knowledgeNode("span", proj.name));
      item.append(nameWrap, knowledgeNode("small", String(proj.activityCount || 0)));
      item.addEventListener("click", function () { knowledge.selectedProjectId = proj.id; renderKnowledge(); });
      rail.append(item);
    });
    knowledge.body.append(rail);
  }

  var feed = knowledgeNode("section", null, "knowledge-feed");
  if (knowledge.mode === "project" && knowledge.selectedProjectId !== "all") {
    var selectedProj = projects.find(function (p) { return p.id === knowledge.selectedProjectId; });
    if (selectedProj) {
      var meta = knowledgeNode("div", null, "knowledge-project-meta");
      meta.append(
        knowledgeNode("h3", selectedProj.name),
        knowledgeNode("p", t("ontology.projectStats", { days: selectedProj.dayCount || 0, count: selectedProj.activityCount || 0 }), "knowledge-muted")
      );
      if (selectedProj.goal) {
        meta.append(knowledgeNode("span", t("ontology.projectGoal", { goal: selectedProj.goal }), "knowledge-goal-pill"));
      }
      feed.append(meta);
    }
  }

  if (!visibleActivities.length) {
    feed.append(knowledgeNode("p", t("ontology.empty"), "knowledge-empty"));
    knowledge.body.append(feed);
    return;
  }

  var grouped = {};
  var order = [];
  visibleActivities.forEach(function (act) {
    var key = knowledgeDayKey(act);
    if (!grouped[key]) { grouped[key] = []; order.push(key); }
    grouped[key].push(act);
  });

  order.forEach(function (dayKey) {
    var section = knowledgeNode("div", null, "knowledge-day-group");
    section.append(knowledgeNode("h4", dayKey === "undated" ? t("ontology.undated") : dayKey, "knowledge-day-heading"));
    var list = knowledgeNode("div", null, "knowledge-day-list");
    grouped[dayKey].forEach(function (act) {
      list.append(renderActivityCard(act, projects));
    });
    section.append(list);
    feed.append(section);
  });

  knowledge.body.append(feed);
}

function renderActivityCard(act, projects) {
  var card = knowledgeNode("article", null, "knowledge-card");
  card.setAttribute("data-status", act.status);

  var top = knowledgeNode("div", null, "knowledge-card-top");
  var meta = knowledgeNode("div", null, "knowledge-card-meta");
  meta.append(knowledgeStatusBadge(act.status));
  var period = knowledgePeriod(act);
  if (period) meta.append(knowledgeNode("small", period, "knowledge-time"));
  (act.apps || []).forEach(function (app) {
    meta.append(knowledgeNode("span", app, "knowledge-app"));
  });

  var capsuleLabel = act.dismissed
    ? t("ontology.claim.dismissed")
    : (act.projectName || t("ontology.capsule.assign"));
  var capsule = knowledgeButton(capsuleLabel, function (event) {
    event.stopPropagation();
    openProjectCapsulePopover(capsule, act, projects);
  }, "knowledge-capsule");
  if (!act.projectId || act.dismissed) capsule.classList.add("knowledge-capsule-dashed");

  top.append(meta, capsule);
  card.append(top);
  card.append(knowledgeNode("h4", act.title, "knowledge-card-title"));

  if (act.evidence && act.evidence.length) {
    var details = knowledgeNode("details", null, "knowledge-evidence");
    details.append(knowledgeNode("summary", t("ontology.evidence")));
    act.evidence.forEach(function (ev) {
      var evItem = knowledgeNode("div", null, "knowledge-evidence-item");
      evItem.append(knowledgeNode("code", ev.ref));
      evItem.append(knowledgeNode("p", ev.available ? (ev.text || t("ontology.userEvidence")) : t("ontology.evidenceMissing")));
      details.append(evItem);
    });
    card.append(details);
  }
  return card;
}

function openProjectCapsulePopover(trigger, act, projects) {
  closeKnowledgePopover();
  var pop = knowledgeNode("div", null, "knowledge-popover");
  pop.setAttribute("role", "menu");
  pop.append(knowledgeNode("div", t("ontology.capsule.choose"), "knowledge-popover-title"));

  projects.forEach(function (proj) {
    var btn = knowledgeButton(proj.name, function () {
      closeKnowledgePopover();
      assignActivityInline(act.id, proj.id);
    }, "knowledge-popover-item");
    btn.setAttribute("role", "menuitem");
    if (act.projectId === proj.id) btn.classList.add("selected");
    pop.append(btn);
  });

  var miscBtn = knowledgeButton(
    act.dismissed ? t("ontology.capsule.restore") : t("ontology.capsule.dismiss"),
    function () {
      closeKnowledgePopover();
      toggleActivityDismissed(act.id, !act.dismissed);
    },
    "knowledge-popover-item knowledge-popover-misc"
  );
  miscBtn.setAttribute("role", "menuitem");
  pop.append(miscBtn);

  trigger.parent.append ? trigger.parent.append(pop) : document.body.append(pop);
  knowledge.popover = pop;
}

async function assignActivityInline(activityId, projectId) {
  try {
    await ontologyRequest("/activities/" + encodeURIComponent(activityId) + "/assign", "POST", { projectId: projectId });
    knowledge.undoToken = null;
    await loadKnowledge();
    knowledgeMessage(t("ontology.saved"));
  } catch (error) {
    knowledgeMessage(error.message || t("ontology.error.unavailable"), true);
  }
}

async function toggleActivityDismissed(activityId, dismissed) {
  try {
    await ontologyRequest("/activities/" + encodeURIComponent(activityId) + "/dismiss", "POST", { dismissed: dismissed });
    knowledge.undoToken = null;
    await loadKnowledge();
    knowledgeMessage(t("ontology.saved"));
  } catch (error) {
    knowledgeMessage(error.message || t("ontology.error.unavailable"), true);
  }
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

// ----- Conversational Clarification Drawer -----

function openClarifyDrawer() {
  knowledge.drawer.open = true;
  knowledge.drawerBackdrop.hidden = false;
  renderClarifyDrawer();
}

function closeClarifyDrawer() {
  knowledge.drawer.open = false;
  knowledge.drawerBackdrop.hidden = true;
}

async function startClarification() {
  knowledge.drawer.busy = true;
  knowledge.drawer.error = "";
  knowledge.drawer.session = null;
  knowledge.drawer.revisitIndex = -1;
  openClarifyDrawer();
  try {
    var session = await ontologyRequest("/clarify/start", "POST", {});
    knowledge.drawer.session = session;
    knowledge.drawer.busy = false;
    renderClarifyDrawer();
  } catch (error) {
    knowledge.drawer.busy = false;
    knowledge.drawer.error = error.message || t("ontology.clarify.llmUnavailable");
    renderClarifyDrawer();
  }
}

async function submitClarificationAnswer(questionId, optionKey, freeText) {
  var session = knowledge.drawer.session;
  if (!session || knowledge.drawer.busy) return;
  knowledge.drawer.busy = true;
  knowledge.drawer.error = "";
  renderClarifyDrawer();
  try {
    var updated = await ontologyRequest("/clarify/" + encodeURIComponent(session.sessionId) + "/answer", "POST", {
      questionId: questionId,
      optionKey: optionKey || "",
      freeText: freeText || ""
    });
    knowledge.drawer.session = updated;
    knowledge.drawer.revisitIndex = -1;
    knowledge.drawer.busy = false;
    renderClarifyDrawer();
  } catch (error) {
    knowledge.drawer.busy = false;
    knowledge.drawer.error = error.message || t("ontology.error.unavailable");
    renderClarifyDrawer();
  }
}

async function applyClarification() {
  var session = knowledge.drawer.session;
  if (!session || !session.proposal || knowledge.drawer.busy) return;
  knowledge.drawer.busy = true;
  knowledge.drawer.error = "";
  renderClarifyDrawer();
  try {
    var result = await ontologyRequest("/clarify/" + encodeURIComponent(session.sessionId) + "/apply", "POST", {});
    knowledge.drawer.busy = false;
    knowledge.drawer.session = null;
    knowledge.undoToken = result.undoToken || null;
    closeClarifyDrawer();
    await loadKnowledge();
    knowledgeMessage(t("ontology.clarify.appliedSummary", {
      assigned: result.assignedCount || 0,
      dismissed: result.dismissedCount || 0
    }));
  } catch (error) {
    knowledge.drawer.busy = false;
    knowledge.drawer.error = error.message || t("ontology.error.unavailable");
    renderClarifyDrawer();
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

function renderClarifyDrawer() {
  var drawer = knowledge.drawerEl;
  drawer.replaceChildren();
  var session = knowledge.drawer.session;
  var total = session ? session.totalQuestions : 0;
  var activeIndex = knowledge.drawer.revisitIndex >= 0
    ? knowledge.drawer.revisitIndex
    : (session ? session.stepIndex : 0);

  var head = knowledgeNode("div", null, "knowledge-drawer-head");
  var headLeft = knowledgeNode("div");
  headLeft.append(knowledgeNode("h3", t("ontology.clarify.title")));
  if (session && total > 0) {
    var badgeText = activeIndex < total
      ? t("ontology.clarify.step", { current: activeIndex + 1, total: total })
      : t("ontology.clarify.review");
    headLeft.append(knowledgeNode("span", badgeText, "knowledge-step-badge"));
  }
  var closeBtn = knowledgeButton("×", closeClarifyDrawer, "btn btn-outline");
  closeBtn.setAttribute("aria-label", t("ontology.cancel"));
  head.append(headLeft, closeBtn);
  drawer.append(head);

  var progress = knowledgeNode("div", null, "knowledge-progress");
  var fill = knowledgeNode("div", "", "knowledge-progress-fill");
  var pct = total > 0 ? Math.min(100, Math.round(((Math.min(activeIndex, total) + (activeIndex >= total ? 1 : 0)) / (total + 1)) * 100)) : 0;
  if (fill.style) fill.style.width = pct + "%";
  progress.append(fill);
  drawer.append(progress);

  var stream = knowledgeNode("div", null, "knowledge-chat-stream");
  if (knowledge.drawer.error) {
    stream.append(knowledgeNode("p", knowledge.drawer.error, "knowledge-error"));
  }
  if (knowledge.drawer.busy && !session) {
    stream.append(knowledgeNode("p", t("ontology.clarify.loading"), "knowledge-muted"));
    drawer.append(stream);
    return;
  }
  if (!session || !session.questions || !session.questions.length) {
    stream.append(knowledgeNode("p", t("ontology.clarify.empty"), "knowledge-muted"));
    drawer.append(stream);
    return;
  }

  var maxShown = Math.min(activeIndex, total - 1);
  for (var i = 0; i <= maxShown; i++) {
    var q = session.questions[i];
    var ans = i < activeIndex && session.answers && session.answers[i] ? session.answers[i] : null;
    var qCard = knowledgeNode("div", null, "knowledge-q-card");
    if (q.category) qCard.append(knowledgeNode("small", q.category, "knowledge-muted"));
    qCard.append(knowledgeNode("p", q.prompt, "knowledge-q-prompt"));

    if (q.activities && q.activities.length) {
      var preview = knowledgeNode("details", null, "knowledge-q-preview");
      preview.append(knowledgeNode("summary", t("ontology.clarify.affected", { count: q.activities.length })));
      var ul = knowledgeNode("ul", null, "knowledge-preview-list");
      q.activities.forEach(function (a) { ul.append(knowledgeNode("li", a.title)); });
      preview.append(ul);
      qCard.append(preview);
    }

    if (!ans) {
      var opts = knowledgeNode("div", null, "knowledge-options");
      (q.options || []).forEach(function (opt) {
        var btn = knowledgeNode("button", null, "knowledge-option-btn");
        btn.type = "button";
        btn.disabled = knowledge.drawer.busy;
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
        return function () { knowledge.drawer.revisitIndex = idx; renderClarifyDrawer(); };
      })(i), "knowledge-revisit-btn"));
      stream.append(bubble);
    }
  }

  if (knowledge.drawer.busy) {
    stream.append(knowledgeNode("p", t("ontology.clarify.thinking"), "knowledge-muted"));
  }

  if (activeIndex >= total && session.proposal) {
    stream.append(renderProposalCard(session.proposal));
  }
  drawer.append(stream);

  if (activeIndex < total) {
    var currentQ = session.questions[activeIndex];
    var form = knowledgeNode("form", null, "knowledge-chat-form");
    var input = knowledgeNode("input", null, "knowledge-chat-input");
    input.type = "text";
    input.maxLength = 300;
    input.placeholder = t("ontology.clarify.freeTextPlaceholder");
    input.disabled = knowledge.drawer.busy;
    var send = knowledgeNode("button", t("ontology.clarify.send"), "btn btn-primary");
    send.type = "submit";
    send.disabled = knowledge.drawer.busy;
    form.append(input, send);
    form.addEventListener("submit", function (event) {
      event.preventDefault();
      var text = input.value.trim();
      if (!text) return;
      input.value = "";
      submitClarificationAnswer(currentQ.id, "", text);
    });
    drawer.append(form);
  }
}

function renderProposalCard(proposal) {
  var card = knowledgeNode("div", null, "knowledge-proposal-card");
  card.append(
    knowledgeNode("h4", t("ontology.clarify.proposalTitle", { count: proposal.totalActivities || 0 })),
    knowledgeNode("p", t("ontology.clarify.proposalDesc"), "knowledge-muted")
  );

  var groups = knowledgeNode("div", null, "knowledge-proposal-groups");
  (proposal.projectGroups || []).forEach(function (g) {
    var row = knowledgeNode("div", null, "knowledge-proposal-row");
    row.append(
      knowledgeNode("span", g.projectName + (g.isNew ? " (" + t("ontology.clarify.newTag") + ")" : "")),
      knowledgeNode("strong", "+" + (g.activities ? g.activities.length : 0))
    );
    groups.append(row);
  });
  if (proposal.dismissedActivities && proposal.dismissedActivities.length) {
    var dRow = knowledgeNode("div", null, "knowledge-proposal-row");
    dRow.append(
      knowledgeNode("span", t("ontology.clarify.proposalDismissed")),
      knowledgeNode("strong", String(proposal.dismissedActivities.length))
    );
    groups.append(dRow);
  }
  card.append(groups);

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
  applyBtn.disabled = knowledge.drawer.busy;
  var restartBtn = knowledgeButton(t("ontology.clarify.restart"), function () {
    knowledge.drawer.revisitIndex = 0;
    renderClarifyDrawer();
  }, "btn btn-outline");
  actions.append(applyBtn, restartBtn);
  card.append(actions);
  return card;
}
