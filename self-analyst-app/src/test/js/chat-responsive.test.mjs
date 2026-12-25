import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";

const styles = fs.readFileSync(
  new URL("../../main/resources/desktop-ui/styles.css", import.meta.url),
  "utf8",
);
const chatSource = fs.readFileSync(
  new URL("../../main/resources/desktop-ui/chat.js", import.meta.url),
  "utf8",
);
const eventsSource = fs.readFileSync(
  new URL("../../main/resources/desktop-ui/events.js", import.meta.url),
  "utf8",
);

function makeClassList(initial = []) {
  const classes = new Set(initial);
  return {
    add: (...names) => names.forEach((n) => classes.add(n)),
    remove: (...names) => names.forEach((n) => classes.delete(n)),
    contains: (name) => classes.has(name),
    toggle: (name, force) => {
      const next = force === undefined ? !classes.has(name) : Boolean(force);
      if (next) classes.add(name);
      else classes.delete(name);
      return next;
    },
  };
}

function makeNode(initialClasses = []) {
  const listeners = {};
  return {
    classList: makeClassList(initialClasses),
    attributes: {},
    title: "",
    hidden: false,
    innerHTML: "",
    textContent: "",
    focusCount: 0,
    listeners,
    setAttribute(name, value) { this.attributes[name] = String(value); },
    getAttribute(name) { return this.attributes[name]; },
    addEventListener(name, fn) { (listeners[name] ||= []).push(fn); },
    click() {
      for (const fn of listeners.click || []) fn({ target: this, preventDefault() {}, stopPropagation() {} });
    },
    focus() { this.focusCount += 1; },
  };
}

function createHarness(width = 800) {
  let viewportWidth = width;
  const windowListeners = {};
  const documentListeners = {};
  const layout = makeNode();
  const sessionsToggle = makeNode();
  const contextToggle = makeNode();
  const sidebarClose = makeNode();
  const contextClose = makeNode();
  const backdrop = makeNode();
  const searchInput = makeNode();
  const newBtn = makeNode();
  const unreadDot = makeNode();
  const sessionList = makeNode();
  const sessionTitle = makeNode();
  const chatThread = makeNode();
  const chatTabInput = makeNode();
  const chatTabSendBtn = makeNode();
  const contextSummary = { querySelector: () => makeNode() };
  const recentActivity = { querySelector: () => makeNode() };
  const taskSuggestions = { querySelector: () => makeNode() };
  const dialogs = {
    "session-delete-dialog": { open: false },
    "help-dialog": { open: false },
  };

  const state = {
    tab: "chat",
    chatOpen: false,
    fileSettingsOpen: false,
    configOpen: false,
    scheduledTasksOpen: false,
    chatDrawerOpen: null,
    chatDrawerReturnFocus: null,
    chatSending: false,
    activeChatSessionId: "s1",
    chatSessionSearch: "",
    chatSessions: [
      { id: "s1", title: "Session 1", updatedAt: "2026-12-25T10:00:00Z", messagesLoaded: true, messages: [] },
      { id: "s2", title: "Session 2", updatedAt: "2026-12-25T11:00:00Z", messagesLoaded: true, messages: [] },
    ],
    scheduledUnreadSessions: [],
    status: { llm: { configured: true } },
    dom: {
      tabs: [],
      timelineBody: makeNode(),
      configOpenBtn: makeNode(),
      configCloseBtn: makeNode(),
      configModal: { ...makeNode(), querySelector: () => makeNode(), querySelectorAll: () => [] },
      configGrid: makeNode(),
      fileStatusBtn: makeNode(),
      fileSettingsBtn: makeNode(),
      fileContent: makeNode(),
      fileSettingsCloseBtn: makeNode(),
      fileSettingsCancelBtn: makeNode(),
      fileSettingsSaveBtn: makeNode(),
      fileSettingsModal: { ...makeNode(), querySelector: () => makeNode() },
      chatCloseBtn: makeNode(),
      chatDrawer: { ...makeNode(), querySelector: () => makeNode() },
      chatSendBtn: makeNode(),
      chatInput: makeNode(),
      chatSuggestions: makeNode(),
      chatContextToggles: { querySelectorAll: () => [] },
      errorRetryBtn: makeNode(),
      chatTabLayout: layout,
      chatSessionsToggleBtn: sessionsToggle,
      chatContextToggleBtn: contextToggle,
      chatSidebarCloseBtn: sidebarClose,
      chatContextCloseBtn: contextClose,
      chatDrawerBackdrop: backdrop,
      chatSessionSearchInput: searchInput,
      newChatSessionBtn: newBtn,
      chatSessionsUnreadDot: unreadDot,
      chatSessionList: sessionList,
      chatSessionTitle: sessionTitle,
      chatThread,
      chatTabInput,
      chatTabSendBtn,
      chatContextSummary: contextSummary,
      chatRecentActivity: recentActivity,
      chatTaskSuggestions: taskSuggestions,
    },
  };

  const context = vm.createContext({
    console,
    Promise,
    setTimeout,
    clearTimeout,
    state,
    window: {
      get innerWidth() { return viewportWidth; },
      matchMedia(query) {
        const match = query.match(/max-width:\s*(\d+)px/);
        return { matches: match ? viewportWidth <= Number(match[1]) : false };
      },
      addEventListener(name, fn) { (windowListeners[name] ||= []).push(fn); },
    },
    document: {
      querySelector: (selector) => (selector === ".chat-tab-layout" ? layout : null),
      getElementById: (id) => dialogs[id] || null,
      addEventListener(name, fn) { (documentListeners[name] ||= []).push(fn); },
    },
    t: (key) => key,
    escHtml: (value) => String(value ?? ""),
    formatRelativeTime: () => "1m",
    alert() {},
    api: {
      setActiveSession: async () => ({}),
      getSession: async (id) => state.chatSessions.find((s) => s.id === id),
      createSession: async () => ({ id: "s3", title: "New", updatedAt: "2026-12-25T12:00:00Z", messages: [] }),
    },
    switchTab() {},
    focusChatComposer() {},
    openConfigModal() {},
    closeConfigModal() {},
    openFileStatusEntry() {},
    openFileSettingsModal() {},
    closeFileSettingsModal() {},
    saveFileSettings() {},
    closeChat() {},
    sendChatMessage() {},
    loadAll() {},
    handleConfigFieldChange() {},
  });

  vm.runInContext(chatSource, context);
  vm.runInContext(eventsSource, context);
  context.setupEvents();

  return {
    context,
    state,
    layout,
    sessionsToggle,
    contextToggle,
    sidebarClose,
    contextClose,
    backdrop,
    searchInput,
    unreadDot,
    sessionList,
    dialogs,
    setWidth(next) {
      viewportWidth = next;
      for (const fn of windowListeners.resize || []) fn();
    },
    pressEscape() {
      for (const fn of documentListeners.keydown || []) fn({ key: "Escape", preventDefault() {} });
    },
  };
}

test("styles define progressive 1100px and 900px drawer breakpoints without vertical stacking", () => {
  const mediumIdx = styles.indexOf("@media (max-width: 1100px)");
  const narrowIdx = styles.indexOf("@media (max-width: 900px)");
  assert.ok(mediumIdx > 0, "1100px media query should exist");
  assert.ok(narrowIdx > mediumIdx, "900px media query should follow 1100px media query");

  const mediumBlock = styles.slice(mediumIdx, narrowIdx);
  assert.match(mediumBlock, /grid-template-columns:\s*240px\s+minmax\(0,\s*1fr\)/);
  assert.match(mediumBlock, /grid-template-rows:\s*minmax\(0,\s*1fr\)/);
  assert.match(mediumBlock, /\.chat-context-toggle-btn\s*\{\s*display:\s*inline-flex/);
  assert.match(mediumBlock, /\.chat-tab-layout\.has-summary-repair\s+\.chat-context-toggle-btn\s*\{\s*display:\s*none/);
  assert.match(mediumBlock, /\.chat-tab-layout\.context-drawer-open\s+\.chat-context-panel/);

  const narrowBlock = styles.slice(narrowIdx, styles.indexOf("@media (max-width: 800px)"));
  assert.match(narrowBlock, /grid-template-columns:\s*minmax\(0,\s*1fr\)/);
  assert.match(narrowBlock, /grid-template-rows:\s*minmax\(0,\s*1fr\)/);
  assert.match(narrowBlock, /\.chat-sessions-toggle-btn,\s*\.chat-sidebar-close-btn\s*\{\s*display:\s*inline-flex/);
  assert.match(narrowBlock, /\.chat-tab-layout\.sessions-drawer-open\s+\.chat-session-sidebar/);
});

test("narrow viewport toggles sessions and context drawers mutually exclusively with focus restoration", () => {
  const h = createHarness(800);

  h.sessionsToggle.click();
  assert.equal(h.state.chatDrawerOpen, "sessions");
  assert.equal(h.layout.classList.contains("sessions-drawer-open"), true);
  assert.equal(h.layout.classList.contains("context-drawer-open"), false);
  assert.equal(h.sessionsToggle.getAttribute("aria-expanded"), "true");
  assert.equal(h.sessionsToggle.getAttribute("aria-label"), "chat.closeSessionsDrawer");
  assert.equal(h.searchInput.focusCount, 1);

  h.contextToggle.click();
  assert.equal(h.state.chatDrawerOpen, "context");
  assert.equal(h.layout.classList.contains("sessions-drawer-open"), false);
  assert.equal(h.layout.classList.contains("context-drawer-open"), true);
  assert.equal(h.sessionsToggle.getAttribute("aria-expanded"), "false");
  assert.equal(h.contextToggle.getAttribute("aria-expanded"), "true");
  assert.equal(h.contextClose.focusCount, 1);

  h.backdrop.click();
  assert.equal(h.state.chatDrawerOpen, null);
  assert.equal(h.layout.classList.contains("context-drawer-open"), false);
  assert.equal(h.contextToggle.getAttribute("aria-expanded"), "false");
  assert.equal(h.contextToggle.focusCount, 1);
});

test("breakpoint gating: 1000px allows only context drawer; resizing to 1280px auto-resets drawer state", () => {
  const h = createHarness(1000);

  h.sessionsToggle.click();
  assert.equal(h.state.chatDrawerOpen, null);
  assert.equal(h.layout.classList.contains("sessions-drawer-open"), false);

  h.contextToggle.click();
  assert.equal(h.state.chatDrawerOpen, "context");
  assert.equal(h.layout.classList.contains("context-drawer-open"), true);

  h.setWidth(1280);
  assert.equal(h.state.chatDrawerOpen, null);
  assert.equal(h.layout.classList.contains("context-drawer-open"), false);
  assert.equal(h.contextToggle.getAttribute("aria-expanded"), "false");
});

test("selecting a session closes the sessions drawer and unread dot reflects scheduled unread sessions", () => {
  const h = createHarness(800);
  h.state.scheduledUnreadSessions = ["s2"];
  h.context.renderChatSessionList();
  assert.equal(h.unreadDot.hidden, false);

  h.sessionsToggle.click();
  assert.equal(h.state.chatDrawerOpen, "sessions");

  const fakeItem = { dataset: { sid: "s2" } };
  h.sessionList.onclick({
    target: {
      closest(selector) {
        return selector === ".chat-session-item" ? fakeItem : null;
      },
    },
  });
  assert.equal(h.state.activeChatSessionId, "s2");
  assert.equal(h.state.chatDrawerOpen, null);
  assert.equal(h.layout.classList.contains("sessions-drawer-open"), false);

  h.state.scheduledUnreadSessions = [];
  h.context.renderChatSessionList();
  assert.equal(h.unreadDot.hidden, true);
});

test("summary repair mode blocks and closes the context drawer", () => {
  const h = createHarness(800);
  h.contextToggle.click();
  assert.equal(h.state.chatDrawerOpen, "context");

  h.layout.classList.add("has-summary-repair");
  h.context.syncChatDrawerState();
  assert.equal(h.state.chatDrawerOpen, null);
  assert.equal(h.layout.classList.contains("context-drawer-open"), false);

  h.contextToggle.click();
  assert.equal(h.state.chatDrawerOpen, null);
});

test("Escape respects higher-priority modals and dialogs before closing chat drawer", () => {
  const h = createHarness(800);
  h.contextToggle.click();
  assert.equal(h.state.chatDrawerOpen, "context");

  h.state.scheduledTasksOpen = true;
  h.pressEscape();
  assert.equal(h.state.chatDrawerOpen, "context");

  h.state.scheduledTasksOpen = false;
  h.dialogs["session-delete-dialog"].open = true;
  h.pressEscape();
  assert.equal(h.state.chatDrawerOpen, "context");

  h.dialogs["session-delete-dialog"].open = false;
  h.pressEscape();
  assert.equal(h.state.chatDrawerOpen, null);
  assert.equal(h.contextToggle.focusCount, 1);
});
