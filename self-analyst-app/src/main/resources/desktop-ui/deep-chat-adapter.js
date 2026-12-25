/* ============================================================
   SelfAnalyst Desktop - Deep Chat presentation adapter
   ============================================================ */
"use strict";

// Deep Chat owns only the message surface. SelfAnalyst owns the composer and remains
// the source of truth for sessions, message ids, persistence and retries.
var deepChatAdapterState = {
  configuredElement: null,
  renderedElement: null,
  renderObserver: null,
  messagesElement: null,
  draftKey: null,
  deferredSyncElement: null,
  readyPromise: null,
  signature: null,
  renderedMeta: null,
  renderedMessages: null,
  inputStateKey: null,
  requestSessionId: null,
  transientErrors: Object.create(null),
  upgradeFailed: false,
  upgradeFallbackTimer: null,
};

function deepChatElement() {
  return state && state.dom ? state.dom.deepChat : null;
}

function deepChatWhenReady() {
  var element = deepChatElement();
  if (!element) return Promise.resolve(null);
  if (typeof element.addMessage === "function") {
    configureDeepChat(element);
    return Promise.resolve(element);
  }
  if (!window.customElements || typeof window.customElements.whenDefined !== "function") {
    activateDeepChatFallback(element);
    return Promise.resolve(null);
  }
  scheduleDeepChatUpgradeFallback(element);
  if (!deepChatAdapterState.readyPromise) {
    deepChatAdapterState.readyPromise = window.customElements.whenDefined("deep-chat")
      .then(function () {
        var upgraded = deepChatElement();
        if (!upgraded || typeof upgraded.addMessage !== "function") return null;
        configureDeepChat(upgraded);
        renderChatTab();
        return upgraded;
      }).catch(function () {
        activateDeepChatFallback(element);
        return null;
      });
  }
  return deepChatAdapterState.readyPromise;
}

function deepChatInputConfig(disabled, placeholder) {
  return {
    disabled: disabled,
    placeholder: {
      text: placeholder,
      style: { color: "var(--text-muted)" },
    },
    styles: {
      container: {
        borderTop: "1px solid var(--border-color)",
        backgroundColor: "var(--bg-primary)",
      },
      text: {
        color: "var(--text-primary)",
        fontFamily: "inherit",
        fontSize: "13px",
      },
    },
  };
}

// Deep Chat rebuilds its message container after reactive property changes,
// but its onComponentRender callback only runs for the first render. Watch the
// container identity, not every message/field mutation, to restore canonical
// messages and local action slots without disturbing edits or streaming text.
function observeDeepChatRenders(element) {
  if (deepChatAdapterState.renderObserver) deepChatAdapterState.renderObserver.disconnect();
  deepChatAdapterState.renderObserver = null;
  deepChatAdapterState.messagesElement = element.shadowRoot && element.shadowRoot.querySelector
    ? element.shadowRoot.querySelector("#messages") : null;
  if (typeof MutationObserver !== "function" || !element.shadowRoot) return;
  var syncQueued = false;
  var observer = new MutationObserver(function () {
    if (deepChatElement() !== element || deepChatAdapterState.upgradeFailed) return;
    var messages = element.shadowRoot.querySelector("#messages");
    if (!messages || messages === deepChatAdapterState.messagesElement) return;
    deepChatAdapterState.messagesElement = messages;
    deepChatAdapterState.signature = null;
    deepChatAdapterState.renderedMeta = null;
    deepChatAdapterState.renderedMessages = null;
    if (syncQueued) return;
    syncQueued = true;
    Promise.resolve().then(function () {
      syncQueued = false;
      if (deepChatElement() === element && !deepChatAdapterState.upgradeFailed) renderChatTab();
    });
  });
  observer.observe(element.shadowRoot, { childList: true, subtree: true });
  deepChatAdapterState.renderObserver = observer;
}

function configureDeepChat(element) {
  if (!element || deepChatAdapterState.configuredElement === element) return;
  scheduleDeepChatUpgradeFallback(element);
  deepChatAdapterState.configuredElement = element;
  deepChatAdapterState.renderedElement = null;
  deepChatAdapterState.signature = null;
  deepChatAdapterState.renderedMeta = null;
  deepChatAdapterState.renderedMessages = null;
  deepChatAdapterState.inputStateKey = null;
  deepChatAdapterState.draftKey = null;
  observeDeepChatRenders(element);

  element.onComponentRender = function () {
    if (deepChatAdapterState.renderedElement === element) return;
    deepChatAdapterState.renderedElement = element;
    markDeepChatUpgradeReady(element);
    deepChatAdapterState.signature = null;
    deepChatAdapterState.renderedMeta = null;
    deepChatAdapterState.renderedMessages = null;
    Promise.resolve().then(function () {
      if (deepChatElement() === element) renderChatTab();
    });
  };
  // Deep Chat 2.5.0 upgrades the custom element before its public message
  // methods are wired to the rendered view. Its own fallback render runs on a
  // short timer, so perform one deferred canonical sync as well. The lifecycle
  // callback above remains the primary path; this closes the upgrade race when
  // that callback was assigned after the initial render started.
  if (window.setTimeout && deepChatAdapterState.deferredSyncElement !== element) {
    deepChatAdapterState.deferredSyncElement = element;
    window.setTimeout(function () {
      if (deepChatElement() !== element) return;
      var rendered = element.shadowRoot && element.shadowRoot.querySelector &&
        element.shadowRoot.querySelector("#chat-view");
      if (rendered && typeof element.addMessage === "function") {
        markDeepChatUpgradeReady(element);
      }
      deepChatAdapterState.signature = null;
      deepChatAdapterState.renderedMeta = null;
      deepChatAdapterState.renderedMessages = null;
      renderChatTab();
    }, 50);
  }

  Object.assign(element.style, {
    display: "block",
    width: "100%",
    height: "100%",
    border: "0",
    borderRadius: "0",
    background: "transparent",
  });
  element.chatStyle = {
    width: "100%",
    height: "100%",
    border: "0",
    borderRadius: "0",
    backgroundColor: "var(--bg-primary)",
    fontFamily: "inherit",
  };
  element.inputAreaStyle = { display: "none" };
  element.requestBodyLimits = { maxMessages: 1, totalMessagesMaxCharLength: 20000 };
  element.maxVisibleMessages = 200;
  element.scrollButton = true;
  element.hiddenMessages = true;
  // Keep raw HTML disabled for model text. The only HTML passed to Deep Chat
  // is generated below from escaped, server-owned ids and normalized tasks.
  element.remarkable = { html: false, breaks: true, linkTarget: "_blank" };
  element.errorMessages = {
    displayServiceErrorMessages: false,
    overrides: { default: t("common.unknownError"), service: t("common.unknownError") },
  };
  element.messageStyles = {
    default: {
      shared: {
        bubble: {
          maxWidth: "85%",
          boxShadow: "none",
          fontFamily: "inherit",
          fontSize: "13px",
          lineHeight: "1.55",
        },
      },
      user: {
        bubble: { backgroundColor: "var(--accent)", color: "#fff" },
      },
      ai: {
        bubble: {
          backgroundColor: "var(--bg-card)",
          color: "var(--text-primary)",
          border: "1px solid var(--border-color)",
        },
      },
    },
    html: {
      shared: {
        bubble: {
          maxWidth: "85%",
          width: "auto",
          padding: "0",
          backgroundColor: "transparent",
          boxShadow: "none",
        },
      },
    },
  };
  element.auxiliaryStyle = [
    typeof documentCardStyles === "string" ? documentCardStyles : "",
    typeof scheduledTaskCardStyles === "string" ? scheduledTaskCardStyles : "",
    ".sa-chat-actions{display:flex;flex-wrap:wrap;gap:6px;margin:4px 0 2px}",
    ".sa-chat-action{border:1px solid var(--border-color);border-radius:6px;padding:5px 9px;background:var(--bg-card);color:var(--accent);font:inherit;font-size:11px;cursor:pointer}",
    ".sa-chat-action:hover{border-color:var(--accent);background:var(--accent-dim)}",
    ".sa-chat-action:disabled{opacity:.55;cursor:default}",
    ".chat-structured-response{display:flex;flex-direction:column;gap:8px;max-width:100%}",
    ".structured-response-item{padding:10px 12px;border:1px solid var(--border-color);border-radius:8px;background:var(--bg-card);color:var(--text-primary)}",
    ".structured-response-headline{font-weight:600;margin-bottom:6px}",
    ".structured-response-row{display:grid;grid-template-columns:auto 1fr;gap:8px;margin-top:4px}",
    ".structured-response-row span,.structured-response-meta,.structured-response-more{color:var(--text-muted);font-size:11px}",
    ".structured-response-row p{margin:0}",
    "pre{overflow:auto;border-radius:7px;padding:10px;background:#111827;color:#f9fafb}",
    "code{font-family:Consolas,'Courier New',monospace}",
    "a{color:var(--accent)}",
  ].join("");
  element.htmlClassUtilities = {
    "sa-chat-retry": {
      events: {
        click: function (event) {
          var target = event.currentTarget || event.target;
          retryChatMessage(
            target && target.getAttribute("data-message-id"),
            { streaming: true });
        },
      },
    },
    "sa-chat-create-task": {
      events: {
        click: function (event) {
          var target = event.currentTarget || event.target;
          createDeepChatSuggestedTask(target);
        },
      },
    },
  };
  element.connect = { stream: true, handler: handleDeepChatRequest };
}

function scheduleDeepChatUpgradeFallback(element) {
  if (!window.setTimeout || deepChatAdapterState.upgradeFallbackTimer ||
      deepChatAdapterState.upgradeFailed) return;
  deepChatAdapterState.upgradeFallbackTimer = window.setTimeout(function () {
    deepChatAdapterState.upgradeFallbackTimer = null;
    if (deepChatElement() !== element) return;
    var rendered = element.shadowRoot && element.shadowRoot.querySelector &&
      element.shadowRoot.querySelector("#chat-view");
    if (typeof element.addMessage !== "function" || !rendered) {
      activateDeepChatFallback(element);
    }
  }, 2000);
}

function markDeepChatUpgradeReady(element) {
  if (deepChatElement() !== element) return;
  if (deepChatAdapterState.upgradeFallbackTimer && window.clearTimeout) {
    window.clearTimeout(deepChatAdapterState.upgradeFallbackTimer);
  }
  deepChatAdapterState.upgradeFallbackTimer = null;
}

function activateDeepChatFallback(element) {
  if (deepChatAdapterState.upgradeFailed) return;
  deepChatAdapterState.upgradeFailed = true;
  if (deepChatAdapterState.renderObserver) deepChatAdapterState.renderObserver.disconnect();
  deepChatAdapterState.renderObserver = null;
  if (element && element.parentElement) element.parentElement.classList.add("hidden");
  if (state.dom.chatFallback) state.dom.chatFallback.classList.remove("hidden");
  if (state.dom.chatFallbackThread) state.dom.chatThread = state.dom.chatFallbackThread;
  state.dom.deepChat = null;
  deepChatAdapterState.signature = null;
  renderChatTab();
}

function deepChatTransientError(sessionId) {
  return sessionId ? (deepChatAdapterState.transientErrors[sessionId] || null) : null;
}

function setDeepChatTransientError(sessionId, value) {
  if (!sessionId) return;
  if (value) deepChatAdapterState.transientErrors[sessionId] = value;
  else delete deepChatAdapterState.transientErrors[sessionId];
}

function deepChatRequestText(body) {
  var messages = body && Array.isArray(body.messages) ? body.messages : [];
  for (var i = messages.length - 1; i >= 0; i--) {
    if (messages[i] && messages[i].role === "user" && messages[i].text != null) {
      return String(messages[i].text).trim();
    }
  }
  return "";
}

function handleDeepChatRequest(body, signals) {
  var text = deepChatRequestText(body);
  var hasAttach = typeof chatHasAttachments === "function" ? chatHasAttachments() : (typeof chatHasImages === "function" && chatHasImages());
  if ((!text && !hasAttach) || state.chatSending) {
    signals.onResponse({ error: t("common.unknownError") });
    return;
  }

  deepChatAdapterState.requestSessionId = state.activeChatSessionId;
  var requestSessionId = deepChatAdapterState.requestSessionId;
  var executionSessionId = null;
  var executionUserMessageId = null;
  var stopped = false;
  setDeepChatTransientError(deepChatAdapterState.requestSessionId, null);
  var abortController = typeof AbortController === "function" ? new AbortController() : null;
  if (signals.stopClicked) {
    signals.stopClicked.listener = function () {
      stopped = true;
      function abortStream() {
        if (abortController) abortController.abort();
      }
      if (executionSessionId && executionUserMessageId && api.cancelChat) {
        var timeoutId;
        var timeout = new Promise(function (resolve) {
          timeoutId = setTimeout(resolve, 750);
        });
        var cancellation;
        try {
          cancellation = api.cancelChat(executionSessionId, executionUserMessageId);
        } catch (error) {
          cancellation = Promise.reject(error);
        }
        return Promise.race([Promise.resolve(cancellation).catch(function () {}), timeout])
          .then(function () {
            clearTimeout(timeoutId);
            abortStream();
          });
      }
      abortStream();
      return Promise.resolve();
    };
  }
  if (signals.onOpen) signals.onOpen();
  return sendChatTabMessage({
    source: "deep-chat",
    text: text,
    streaming: true,
    signal: abortController && abortController.signal,
    onExecutionStart: function (sessionId, userMessageId) {
      executionSessionId = sessionId;
      executionUserMessageId = userMessageId;
    },
    onDelta: function (delta) {
      if (!stopped && state.activeChatSessionId === requestSessionId && signals.onResponse) {
        signals.onResponse({ text: delta });
      }
    },
  }).then(function (outcome) {
    if (stopped) return null;
    var message = outcome && outcome.message;
    if (message && message.status === "sent") {
      if (state.activeChatSessionId === requestSessionId) {
        return signals.onResponse({
          text: message.content || t("chat.agentNoContent"),
          role: "ai",
          overwrite: true,
          custom: { id: message.id, status: message.status },
        });
      }
      return null;
    }
    var reason = outcome && outcome.error;
    var errorText = formatChatErrorMessage(reason || (message && (message.error || message.content)));
    if (outcome && !outcome.inputPersisted) {
      setDeepChatTransientError(
        outcome.sessionId || deepChatAdapterState.requestSessionId, {
        text: errorText,
        draft: text,
      });
    }
    return state.activeChatSessionId === requestSessionId
      ? signals.onResponse({ error: errorText }) : null;
  }).catch(function (error) {
    setDeepChatTransientError(deepChatAdapterState.requestSessionId, {
      text: formatChatErrorMessage(error),
      draft: text,
    });
    return state.activeChatSessionId === requestSessionId
      ? signals.onResponse({ error: formatChatErrorMessage(error) }) : null;
  }).then(function () {
    var activeRequestSession = deepChatAdapterState.requestSessionId;
    deepChatAdapterState.requestSessionId = null;
    deepChatAdapterState.signature = null;
    if (signals.onClose) signals.onClose();
    renderChatTab();
    if (deepChatTransientError(activeRequestSession) &&
        state.activeChatSessionId === activeRequestSession) {
      deepChatSetDraft(text);
    }
  });
}

function applyDeepChatDraft(element, text, sessionId) {
  // defaultInput is reactive and recreates #messages. Reapply it only for a
  // different intended draft/session, otherwise a restore would loop and erase
  // what the user typed after the original error.
  var value = String(text || "");
  var key = JSON.stringify([sessionId || "", value]);
  if (deepChatAdapterState.draftKey === key) return false;
  deepChatAdapterState.draftKey = key;
  element.defaultInput = { text: value };
  return true;
}

function deepChatSetDraft(text) {
  if (typeof setChatComposerDraft === "function") { setChatComposerDraft(text); return; }
  var element = deepChatElement();
  if (!element) return;
  applyDeepChatDraft(element, text, state.activeChatSessionId);
  if (typeof element.focusInput === "function") element.focusInput();
}

function deepChatActionHtml(message, retryable) {
  var html = "";
  var messageId = escHtml(String((message && message.id) || ""));
  if (retryable && messageId) {
    html += '<button type="button" class="sa-chat-action sa-chat-retry" data-message-id="' +
      messageId + '">' + escHtml(t("chat.retry")) + '</button>';
  }
  var tasks = normalizeSuggestedTasks(message && message.suggestedTasks);
  for (var i = 0; i < tasks.length; i++) {
    html += '<button type="button" class="sa-chat-action sa-chat-create-task" data-message-id="' +
      messageId + '" data-task-index="' + i + '">' +
      escHtml(t("chat.createTask") + ": " + tasks[i].title) + '</button>';
  }
  return html ? '<div class="sa-chat-actions">' + html + '</div>' : "";
}

function deepChatMessage(message, retryable) {
  var visibleContent = message.content ||
    (message.status === "error" ? message.error : "") || "";
  var result = {
    role: message.role === "assistant" ? "ai" : message.role,
    custom: { id: message.id, status: message.status },
  };
  var structured = parseStructuredChatContent(visibleContent);
  var actions = deepChatActionHtml(message, retryable);
  if (typeof chatImageHtml === "function") actions = chatImageHtml(message) + actions;
  if (structured) {
    result.html = renderStructuredChatContent(structured) + actions;
  } else {
    result.text = visibleContent;
    if (actions) result.html = actions;
  }
  return result;
}

function deepChatDisplayMessages(session) {
  if (!session) {
    return [{ role: "ai", text: t("chat.selectOrCreateThread"), custom: { transient: true } }];
  }
  if (!session.messagesLoaded) {
    var loadingText = session.messagesLoadError
      ? t("chat.loadSessionFailed", { msg: session.messagesLoadError })
      : t("common.loadingEllipsis");
    return [{ role: "ai", text: loadingText, custom: { transient: true } }];
  }
  if (!session.messages || session.messages.length === 0) {
    return [{
      role: "ai",
      text: t("chat.welcomeTitle") + "\n\n" + t("chat.welcomeHint"),
      custom: { transient: true },
      html: typeof summaryRepairSlotHtml === "function" ? summaryRepairSlotHtml(session, -1) : undefined,
    }];
  }
  var retryableAssistantIdx = state.chatSending ? -1 : getLatestAssistantTurnIndex(session.messages);
  var result = [];
  for (var i = 0; i < session.messages.length; i++) {
    result.push(deepChatMessage(
      session.messages[i],
      i === retryableAssistantIdx &&
        (session.messages[i].status === "error" || session.messages[i].status === "pending")
    ));
    if (typeof documentSlotHtml === "function") {
      var slot = documentSlotHtml(session, i);
      if (slot) result[result.length - 1].html = (result[result.length - 1].html || "") + slot;
    }
    if (typeof scheduledTaskSlotHtml === "function") {
      var schedSlot = scheduledTaskSlotHtml(session, i);
      if (schedSlot) result[result.length - 1].html = (result[result.length - 1].html || "") + schedSlot;
    }
    if (typeof summaryRepairSlotHtml === "function") {
      var repairSlot = summaryRepairSlotHtml(session, i);
      if (repairSlot) result[result.length - 1].html = (result[result.length - 1].html || "") + repairSlot;
    }
  }
  var transientError = deepChatTransientError(session.id);
  if (transientError) {
    result.push({
      role: "ai",
      text: transientError.text,
      custom: { transient: true, status: "error" },
    });
  }
  return result;
}

function deepChatMessagesSignature(session, messages) {
  return JSON.stringify({
    sessionId: session ? session.id : null,
    loaded: !!(session && session.messagesLoaded),
    loadError: session && session.messagesLoadError,
    messages: messages,
  });
}

function isDeepChatNearBottom(element) {
  var scroller = element && element.shadowRoot && typeof element.shadowRoot.querySelector === "function"
    ? element.shadowRoot.querySelector("#messages") : null;
  if (!scroller) return true;
  return (scroller.scrollHeight - scroller.scrollTop - scroller.clientHeight) <= 80;
}

function renderDeepChatThread() {
  if (deepChatAdapterState.upgradeFailed) return false;
  var element = deepChatElement();
  if (!element) return false;
  if (typeof element.addMessage !== "function") {
    deepChatWhenReady();
    return true;
  }
  configureDeepChat(element);
  var session = getActiveChatSession();
  if (deepChatAdapterState.requestSessionId && session &&
      session.id === deepChatAdapterState.requestSessionId) {
    return true;
  }
  var messages = deepChatDisplayMessages(session);
  var signature = deepChatMessagesSignature(session, messages);
  if (signature === deepChatAdapterState.signature) return true;
  deepChatAdapterState.signature = signature;

  var metaKey = JSON.stringify({
    sessionId: session ? session.id : null,
    loaded: !!(session && session.messagesLoaded),
    loadError: session && session.messagesLoadError,
  });
  var serialized = messages.map(function (m) { return JSON.stringify(m); });
  var prev = deepChatAdapterState.renderedMessages;
  var sameSession = deepChatAdapterState.renderedMeta === metaKey && Array.isArray(prev);
  var wasNearBottom = isDeepChatNearBottom(element);
  var shouldScroll = !sameSession || wasNearBottom;
  var updatedIncrementally = false;

  if (sameSession && messages.length > 0 && messages.length === prev.length &&
      typeof element.updateMessage === "function") {
    var prefixMatches = true;
    for (var p = 0; p < messages.length - 1; p++) {
      if (prev[p] !== serialized[p]) { prefixMatches = false; break; }
    }
    if (prefixMatches) {
      element.updateMessage(messages[messages.length - 1], messages.length - 1);
      updatedIncrementally = true;
    }
  } else if (sameSession && messages.length > prev.length) {
    var appendMatches = true;
    for (var q = 0; q < prev.length; q++) {
      if (prev[q] !== serialized[q]) { appendMatches = false; break; }
    }
    if (appendMatches) {
      for (var k = prev.length; k < messages.length; k++) {
        element.addMessage(messages[k], true);
      }
      updatedIncrementally = true;
    }
  }

  if (!updatedIncrementally) {
    element.clearMessages(false);
    for (var i = 0; i < messages.length; i++) {
      element.addMessage(messages[i], true);
    }
  }

  deepChatAdapterState.renderedMeta = metaKey;
  deepChatAdapterState.renderedMessages = serialized;
  if (typeof mountChatDocuments === "function") mountChatDocuments();
  if (typeof mountScheduledTaskCards === "function") mountScheduledTaskCards();
  if (typeof mountSummaryRepair === "function") mountSummaryRepair();
  if (typeof hydrateChatMessageImages === "function") hydrateChatMessageImages();
  var transientError = session ? deepChatTransientError(session.id) : null;
  if (transientError && transientError.draft && !transientError.draftApplied) {
    transientError.draftApplied = true;
    applyDeepChatDraft(element, transientError.draft, session.id);
  }
  if (shouldScroll && typeof element.scrollToBottom === "function") element.scrollToBottom();
  return true;
}

function updateDeepChatInputState(enabled, placeholder) {
  if (typeof updateChatComposerState === "function") {
    var sharedElement = deepChatElement();
    if (sharedElement) configureDeepChat(sharedElement);
    return !!sharedElement;
  }
  var element = deepChatElement();
  if (!element) return false;
  if (deepChatAdapterState.requestSessionId) return true;
  if (typeof element.addMessage !== "function") {
    deepChatWhenReady();
    return true;
  }
  configureDeepChat(element);
  var key = String(!!enabled) + "|" + String(placeholder || "");
  if (deepChatAdapterState.inputStateKey !== key) {
    deepChatAdapterState.inputStateKey = key;
    // Updating textInput also rebuilds the component. Seed that render with the
    // current composer rather than an older error/context defaultInput value.
    var currentInput = element.shadowRoot && element.shadowRoot.querySelector
      && element.shadowRoot.querySelector("#text-input");
    if (currentInput) applyDeepChatDraft(element, currentInput.innerText || currentInput.textContent || "", state.activeChatSessionId);
    element.textInput = deepChatInputConfig(!enabled, placeholder);
    if (typeof element.disableSubmitButton === "function") {
      element.disableSubmitButton(!enabled);
    }
  }
  return true;
}

function focusChatComposer() {
  if (typeof setChatComposerDraft === "function" && state.dom.chatTabInput) {
    state.dom.chatTabInput.focus();
    return;
  }
  var element = deepChatElement();
  if (element && typeof element.focusInput === "function") {
    element.focusInput();
    return;
  }
  if (state.dom.chatTabInput && typeof state.dom.chatTabInput.focus === "function") {
    state.dom.chatTabInput.focus();
  }
}

function createDeepChatSuggestedTask(button) {
  if (!button) return;
  var session = getActiveChatSession();
  if (!session) return;
  var messageId = button.getAttribute("data-message-id");
  var index = parseInt(button.getAttribute("data-task-index"), 10);
  var message = findSessionMessage(session, messageId);
  var tasks = normalizeSuggestedTasks(message && message.suggestedTasks);
  if (!Number.isInteger(index) || index < 0 || index >= tasks.length) return;
  createSuggestedTask(tasks[index].title, tasks[index].notes, tasks[index].priority, button);
}
