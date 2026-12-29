"use strict";

var knowledge = {
  mounted: false,
  generation: 0,
  showRules: false,
  workspace: null,
  undoToken: null,
  organizer: { active: false, session: null, revisitIndex: -1, busy: false, error: "", requestId: 0 }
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
    knowledgeMessage("");
    renderKnowledge();
  } catch (error) {
    if (gen !== knowledge.generation) return;
    knowledge.workspace = null;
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

// ----- Inline AI Organizer Main Workspace -----

function closeOrganizer() {
  knowledge.organizer.requestId++;
  knowledge.organizer.active = false;
  knowledge.organizer.busy = false;
  knowledge.organizer.error = "";
  knowledge.organizer.revisitIndex = -1;
  renderKnowledge();
}

async function startClarification() {
  var reqId = ++knowledge.organizer.requestId;
  knowledge.organizer.active = true;
  knowledge.organizer.busy = true;
  knowledge.organizer.error = "";
  knowledge.organizer.session = null;
  knowledge.organizer.revisitIndex = -1;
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
    knowledge.undoToken = result.undoToken || null;
    await loadKnowledge();
    knowledgeMessage(t("ontology.clarify.appliedSummary", {
      assigned: result.assignedCount || 0,
      dismissed: result.dismissedCount || 0
    }));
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

  if (pending > 0) {
    var card = knowledgeNode("div", null, "knowledge-organizer-intro");
    var row = knowledgeNode("div", null, "knowledge-intro-head");
    var info = knowledgeNode("div", null, "knowledge-intro-info");
    info.append(
      knowledgeNode("span", t("ontology.clarify.title"), "knowledge-step-badge"),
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
    knowledge.body.append(card);
    return;
  }

  var done = knowledgeNode("div", null, "knowledge-organizer-done");
  done.append(knowledgeNode("span", "✓ " + t("ontology.banner.done")));
  if (dismissedCount > 0) {
    done.append(knowledgeNode("small", t("ontology.organizer.dismissedSummary", { count: dismissedCount }), "knowledge-muted"));
  }
  knowledge.body.append(done);
}

function renderInlineOrganizer() {
  var panel = knowledgeNode("div", null, "knowledge-organizer");
  panel.setAttribute("role", "region");
  panel.setAttribute("aria-label", t("ontology.clarify.title"));

  var session = knowledge.organizer.session;
  var total = session ? session.totalQuestions : 0;
  var activeIndex = knowledge.organizer.revisitIndex >= 0
    ? knowledge.organizer.revisitIndex
    : (session ? session.stepIndex : 0);

  var head = knowledgeNode("div", null, "knowledge-organizer-head");
  var headLeft = knowledgeNode("div", null, "knowledge-organizer-head-left");
  headLeft.append(knowledgeNode("h3", t("ontology.clarify.title")));
  if (session && total > 0) {
    var badgeText = activeIndex < total
      ? t("ontology.clarify.step", { current: activeIndex + 1, total: total })
      : t("ontology.clarify.review");
    headLeft.append(knowledgeNode("span", badgeText, "knowledge-step-badge"));
  }
  var closeBtn = knowledgeButton(t("ontology.cancel"), closeOrganizer, "btn btn-outline");
  closeBtn.setAttribute("aria-label", t("ontology.cancel"));
  head.append(headLeft, closeBtn);
  panel.append(head);

  var progress = knowledgeNode("div", null, "knowledge-progress");
  var fill = knowledgeNode("div", "", "knowledge-progress-fill");
  var pct = total > 0 ? Math.min(100, Math.round(((Math.min(activeIndex, total) + (activeIndex >= total ? 1 : 0)) / (total + 1)) * 100)) : 0;
  if (fill.style) fill.style.width = pct + "%";
  progress.append(fill);
  panel.append(progress);

  var stream = knowledgeNode("div", null, "knowledge-chat-stream");
  if (knowledge.organizer.error) {
    var errBox = knowledgeNode("div", null, "knowledge-organizer-error");
    errBox.append(knowledgeNode("p", knowledge.organizer.error, "knowledge-error"));
    if (!session && !knowledge.organizer.busy) {
      errBox.append(knowledgeButton(t("ontology.clarify.retry"), startClarification, "btn btn-primary"));
    }
    stream.append(errBox);
  }
  if (knowledge.organizer.busy && !session) {
    stream.append(knowledgeNode("p", t("ontology.clarify.loading"), "knowledge-muted"));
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

    if (q.activities && q.activities.length) {
      var preview = knowledgeNode("details", null, "knowledge-q-preview");
      preview.append(knowledgeNode("summary", t("ontology.clarify.affected", { count: q.activities.length })));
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
    stream.append(renderProposalCard(session.proposal));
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
    var send = knowledgeNode("button", t("ontology.clarify.send"), "btn btn-primary");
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
  applyBtn.disabled = knowledge.organizer.busy;
  var restartBtn = knowledgeButton(t("ontology.clarify.restart"), function () {
    knowledge.organizer.revisitIndex = 0;
    renderKnowledge();
  }, "btn btn-outline");
  actions.append(applyBtn, restartBtn);
  card.append(actions);
  return card;
}
