import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";

const uiDir = path.resolve("src/main/resources/desktop-ui");
const zhCatalog = JSON.parse(fs.readFileSync(path.join(uiDir, "locales/zh.json"), "utf8"));
const enCatalog = JSON.parse(fs.readFileSync(path.join(uiDir, "locales/en.json"), "utf8"));

class FakeElement {
  constructor(tag) {
    this.tagName = String(tag || "div").toUpperCase();
    this.children = [];
    this.attributes = {};
    this.dataset = {};
    this.style = {};
    this.className = "";
    this.hidden = false;
    this.disabled = false;
    this.checked = false;
    this.value = "";
    this.type = "";
    this.rows = 3;
    this.selectionStart = 0;
    this.selectionEnd = 0;
    this._text = "";
    this.listeners = {};
    this.classList = {
      _set: new Set(),
      add: (...cls) => cls.forEach(c => this.classList._set.add(c)),
      remove: (...cls) => cls.forEach(c => this.classList._set.delete(c)),
      toggle: (c, force) => {
        if (force === undefined) {
          if (this.classList._set.has(c)) this.classList._set.delete(c);
          else this.classList._set.add(c);
        } else if (force) this.classList._set.add(c);
        else this.classList._set.delete(c);
      },
      contains: (c) => this.classList._set.has(c),
    };
  }
  set textContent(v) { this._text = String(v == null ? "" : v); this.children = []; }
  get textContent() {
    return this._text + this.children.map(c => c.textContent).join("");
  }
  appendChild(child) { this.children.push(child); return child; }
  replaceChildren(...nodes) { this.children = []; this._text = ""; nodes.forEach(n => this.appendChild(n)); }
  setAttribute(k, v) { this.attributes[k] = String(v); }
  getAttribute(k) { return this.attributes[k] ?? null; }
  addEventListener(type, fn) { (this.listeners[type] ||= []).push(fn); }
  dispatchEvent(evt) { (this.listeners[evt.type] || []).forEach(fn => fn(evt)); }
  getClientRects() { return [{}]; }
  focus() { if (this._doc) this._doc.activeElement = this; }
  setSelectionRange(s, e) { this.selectionStart = s; this.selectionEnd = e; }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
  querySelectorAll(sel) {
    const out = [];
    const visit = (node) => {
      for (const ch of node.children) {
        if (matches(ch, sel)) out.push(ch);
        visit(ch);
      }
    };
    visit(this);
    return out;
  }
}

function matches(el, sel) {
  return sel.split(",").map(s => s.trim()).some(part => {
    if (part === "[data-scheduled-turn]") return "data-scheduled-turn" in el.attributes;
    if (part.startsWith(".")) {
      const classes = el.className.split(/\s+/);
      return part.slice(1).split(".").every(c => classes.includes(c));
    }
    if (part.startsWith("button")) return el.tagName === "BUTTON" && !el.disabled;
    if (part.startsWith("input")) return el.tagName === "INPUT" && !el.disabled;
    if (part.startsWith("select")) return el.tagName === "SELECT" && !el.disabled;
    if (part.startsWith("textarea")) return el.tagName === "TEXTAREA" && !el.disabled;
    return el.tagName.toLowerCase() === part.toLowerCase();
  });
}

function createHarness(lang = "zh") {
  const catalog = lang === "zh" ? zhCatalog : enCatalog;
  const elements = {};
  const doc = {
    hidden: false,
    activeElement: null,
    createElement(tag) { const el = new FakeElement(tag); el._doc = doc; return el; },
    getElementById(id) { return elements[id] || null; },
  };
  for (const id of [
    "scheduled-tasks-view-btn", "chat-scheduled-tasks-list", "scheduled-task-running-banner",
    "scheduled-tasks-modal", "scheduled-tasks-close-btn", "scheduled-tasks-modal-body", "chat-tab-input"
  ]) {
    elements[id] = doc.createElement(id === "chat-tab-input" ? "textarea" : id === "scheduled-tasks-view-btn" ? "button" : "div");
    elements[id].id = id;
  }
  const overlay = doc.createElement("div");
  overlay.className = "config-modal-overlay";
  elements["scheduled-tasks-modal"].appendChild(overlay);
  elements["scheduled-tasks-modal"].classList.add("hidden");

  const thread = doc.createElement("div");
  const slot = doc.createElement("div");
  slot.className = "chat-scheduled-slot";
  slot.setAttribute("data-scheduled-turn", "bbbbbbbbbbbb");
  thread.appendChild(slot);

  const calls = [];
  const state = {
    lang,
    dateLocale: lang === "zh" ? "zh-CN" : "en-US",
    activeChatSessionId: "a".repeat(32),
    chatSending: false,
    chatSessions: [{
      id: "a".repeat(32),
      title: "A股讨论",
      messagesLoaded: true,
      messages: [
        { id: "bbbbbbbbbbbb", role: "user", content: "每天A股结束总结", status: "sent" },
        { id: "cccccccccccc", role: "assistant", content: "已为你生成草稿", status: "sent" }
      ]
    }],
    scheduledTasks: [],
    scheduledProposals: [],
    scheduledActiveRun: null,
    scheduledAvailableMcpTools: [{
      sourceId: "search-mcp", toolName: "web_search", description: "Search web",
      definitionDigest: "digest-123", configRevision: 4
    }],
    scheduledUnreadSessions: [],
    scheduledChatGeneration: 1,
    scheduledTasksOpen: false,
    scheduledTasksError: "",
    dom: { chatThread: thread },
  };

  let sessionListRendered = 0;
  let chatTabRendered = 0;
  const ctx = vm.createContext({
    document: doc,
    state,
    escHtml: (s) => String(s || "").replace(/[&<>"']/g, m => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;" }[m])),
    t: (key, params = {}) => {
      let val = catalog[key] || key;
      for (const [k, v] of Object.entries(params)) val = val.replaceAll(`{${k}}`, String(v));
      return val;
    },
    getActiveChatSession: () => state.chatSessions[0],
    renderChatSessionList: () => { sessionListRendered++; },
    renderChatTab: () => { chatTabRendered++; },
    loadChatSessions: () => Promise.resolve(true),
    api: {
      scheduledTasks: (p, m, b) => {
        calls.push({ path: p, method: m, body: b });
        if (m === "GET" && p === "") {
          return Promise.resolve({
            tasks: state.scheduledTasks,
            proposals: state.scheduledProposals,
            activeRun: state.scheduledActiveRun,
            availableMcpTools: state.scheduledAvailableMcpTools,
            unreadSessionIds: state.scheduledUnreadSessions,
            chatGeneration: state.scheduledChatGeneration,
          });
        }
        return Promise.resolve({ ok: true, runs: [] });
      },
      getSession: (id) => Promise.resolve({
        id,
        title: "A股讨论",
        updatedAt: "2026-12-24T07:05:00Z",
        messages: [
          ...state.chatSessions[0].messages,
          { id: "dddddddddddd", role: "user", content: "[定时任务]", status: "sent" },
          { id: "eeeeeeeeeeee", role: "assistant", content: "今日沪指+0.8%", status: "sent" }
        ]
      })
    },
    setInterval: () => 1,
    clearInterval: () => {},
  });

  const script = fs.readFileSync(path.join(uiDir, "scheduled-tasks.js"), "utf8");
  vm.runInContext(script, ctx, { filename: "scheduled-tasks.js" });
  return { ctx, doc, elements, state, slot, calls, stats: () => ({ sessionListRendered, chatTabRendered }) };
}

test("draft confirmation card renders safely without executing HTML and submits MCP pre-authorization", async () => {
  const h = createHarness("zh");
  h.state.scheduledTasks = [{
    id: "task001",
    name: '<img src=x onerror="alert(1)">每日A股收盘总结',
    prompt: "总结今日A股",
    status: "DRAFT",
    scheduleKind: "weekdays",
    scheduleSpec: { hour: 15, minute: 5 },
    timezone: "Asia/Shanghai",
    misfirePolicy: "catch_up_once",
    deliveryMode: "bound_session",
    targetSessionId: "a".repeat(32),
    sourceSessionId: "a".repeat(32),
    sourceTurnId: "bbbbbbbbbbbb",
    allowedMcpTools: []
  }];

  h.ctx.mountScheduledTaskCards();
  assert.equal(h.slot.children.length, 1);
  const card = h.slot.children[0];
  // Name is rendered as textContent, never parsed as raw HTML elements
  assert.ok(card.textContent.includes('<img src=x onerror="alert(1)">每日A股收盘总结'));
  assert.equal(card.querySelectorAll("img").length, 0);

  // Check MCP pre-auth checkbox and click confirm
  const checkboxes = card.querySelectorAll("input").filter(i => i.type === "checkbox");
  assert.equal(checkboxes.length, 1);
  checkboxes[0].checked = true;
  const confirmBtn = card.querySelectorAll("button").find(b => b.textContent === zhCatalog["scheduled.confirmEnable"]);
  assert.ok(confirmBtn);
  confirmBtn.onclick();
  await new Promise(r => setTimeout(r, 10));

  const confirmCall = h.calls.find(c => c.path === "/task001/confirm" && c.method === "POST");
  assert.ok(confirmCall);
  assert.equal(confirmCall.body.allowedMcpTools.length, 1);
  assert.equal(confirmCall.body.allowedMcpTools[0].toolName, "web_search");
  assert.equal(confirmCall.body.allowedMcpTools[0].definitionDigest, "digest-123");
  assert.equal(confirmCall.body.allowedMcpTools[0].approvedConfigRevision, 4);
});

test("background refresh updates thread when chatGeneration advances without losing composer draft or focus", async () => {
  const h = createHarness("zh");
  const input = h.elements["chat-tab-input"];
  input.value = "正在输入追问草稿...";
  input.selectionStart = 4;
  input.selectionEnd = 7;
  input.focus();
  assert.equal(h.doc.activeElement, input);

  // Advance server generation in mocked response
  const origApi = h.ctx.api.scheduledTasks;
  h.ctx.api.scheduledTasks = (p, m, b) => {
    if (m === "GET" && p === "") {
      return Promise.resolve({
        tasks: [],
        activeRun: { taskId: "t1", runId: "r1", taskName: "A股收盘总结" },
        availableMcpTools: [],
        unreadSessionIds: ["a".repeat(32)],
        chatGeneration: 2,
      });
    }
    return origApi(p, m, b);
  };

  await h.ctx.refreshScheduledTasks({ force: true });
  assert.equal(h.elements["scheduled-task-running-banner"].hidden, false);
  assert.ok(h.elements["scheduled-task-running-banner"].textContent.includes("A股收盘总结"));
  assert.equal(h.state.chatSessions[0].messages.length, 4);
  // Composer text, selection, and active focus must be preserved
  assert.equal(input.value, "正在输入追问草稿...");
  assert.equal(input.selectionStart, 4);
  assert.equal(input.selectionEnd, 7);
  assert.equal(h.doc.activeElement, input);
});

test("right sidebar renders all task summaries safely and viewer modal omits create/edit/delete buttons", async () => {
  const h = createHarness("zh");
  h.state.scheduledTasks = [{
    id: "task001",
    name: '<script>alert(1)</script>每日A股收盘总结',
    prompt: "搜索并总结今日A股收盘信息",
    status: "ENABLED",
    scheduleKind: "weekdays",
    scheduleSpec: { hour: 15, minute: 10 },
    timezone: "Asia/Shanghai",
    misfirePolicy: "catch_up_once",
    deliveryMode: "bound_session",
    targetSessionId: "a".repeat(32),
    nextRunAt: "2026-12-25T07:10:00Z",
    allowedMcpTools: [{ sourceId: "search-mcp", toolName: "web_search" }]
  }];

  h.ctx.initScheduledTasksUi();
  await new Promise(r => setTimeout(r, 10));

  const sidebar = h.elements["chat-scheduled-tasks-list"];
  assert.ok(sidebar.textContent.includes("<script>alert(1)</script>每日A股收盘总结"));
  assert.ok(sidebar.textContent.includes(zhCatalog["scheduled.status.ENABLED"]));
  assert.ok(sidebar.textContent.includes("15:10"));
  assert.equal(sidebar.querySelectorAll("script").length, 0);

  const trigger = h.elements["scheduled-tasks-view-btn"];
  h.ctx.openScheduledTasksModal(trigger, "task001");
  assert.equal(h.state.scheduledTasksOpen, true);
  assert.equal(h.elements["scheduled-tasks-modal"].classList.contains("hidden"), false);

  const modalBody = h.elements["scheduled-tasks-modal-body"];
  const btnTexts = modalBody.querySelectorAll("button").map(b => b.textContent);
  assert.ok(modalBody.textContent.includes(zhCatalog["scheduled.chatManagedHint"]));
  assert.ok(modalBody.textContent.includes("搜索并总结今日A股收盘信息"));
  assert.equal(btnTexts.length, 0);
  assert.equal(btnTexts.includes(zhCatalog["scheduled.history"]), false);
  assert.equal(btnTexts.includes(zhCatalog["scheduled.jumpSession"]), false);
  assert.equal(btnTexts.includes(zhCatalog["scheduled.runNow"]), false);
  assert.equal(btnTexts.includes(zhCatalog["scheduled.cancelRun"]), false);
  assert.equal(btnTexts.includes(zhCatalog["scheduled.newBtn"]), false);
  assert.equal(btnTexts.includes(zhCatalog["scheduled.edit"]), false);
  assert.equal(btnTexts.includes(zhCatalog["chat.deleteConfirm"]), false);
  assert.equal(btnTexts.includes(zhCatalog["scheduled.pause"]), false);

  h.elements["scheduled-tasks-modal"].dispatchEvent({ type: "keydown", key: "Escape", preventDefault() {} });
  assert.equal(h.state.scheduledTasksOpen, false);
  assert.equal(h.elements["scheduled-tasks-modal"].classList.contains("hidden"), true);
  assert.equal(h.doc.activeElement, trigger);
});

test("inline update and delete proposal cards submit confirm and cancel endpoints", async () => {
  const h = createHarness("zh");
  h.state.scheduledTasks = [{
    id: "task001",
    name: "每日A股收盘总结",
    prompt: "旧提示词",
    status: "ENABLED",
    scheduleKind: "weekdays",
    scheduleSpec: { hour: 15, minute: 10 },
    timezone: "Asia/Shanghai",
    deliveryMode: "bound_session",
    targetSessionId: "a".repeat(32),
    allowedMcpTools: []
  }];
  h.state.scheduledProposals = [
    {
      id: "prop-upd",
      action: "update",
      taskId: "task001",
      status: "PENDING",
      sourceSessionId: "a".repeat(32),
      sourceTurnId: "bbbbbbbbbbbb",
      payload: {
        name: "每日A股收盘总结",
        prompt: "新提示词",
        status: "PAUSED",
        scheduleKind: "weekdays",
        scheduleSpec: { hour: 15, minute: 30 },
        timezone: "Asia/Shanghai",
        deliveryMode: "bound_session"
      }
    },
    {
      id: "prop-del",
      action: "delete",
      taskId: "task001",
      status: "PENDING",
      sourceSessionId: "a".repeat(32),
      sourceTurnId: "bbbbbbbbbbbb",
      payload: {
        name: "每日A股收盘总结",
        status: "ENABLED",
        scheduleKind: "weekdays",
        scheduleSpec: { hour: 15, minute: 10 },
        timezone: "Asia/Shanghai"
      }
    }
  ];

  h.ctx.mountScheduledTaskCards();
  assert.equal(h.slot.children.length, 2);

  const updBtn = h.slot.children[0].querySelectorAll("button")
    .find(b => b.textContent === zhCatalog["scheduled.confirmUpdate"]);
  assert.ok(updBtn);
  updBtn.onclick();
  await new Promise(r => setTimeout(r, 10));
  const updCall = h.calls.find(c => c.path === "/proposals/prop-upd/confirm" && c.method === "POST");
  assert.ok(updCall);
  assert.equal(updCall.body.status, "PAUSED");
  assert.equal(updCall.body.prompt, "新提示词");

  const delBtn = h.slot.children[1].querySelectorAll("button")
    .find(b => b.textContent === zhCatalog["scheduled.confirmDelete"]);
  assert.ok(delBtn);
  delBtn.onclick();
  await new Promise(r => setTimeout(r, 10));
  assert.ok(h.calls.some(c => c.path === "/proposals/prop-del/confirm" && c.method === "POST"));
});

test("index.html places scheduled tasks in right context panel and removes chat header button", () => {
  const html = fs.readFileSync(path.join(uiDir, "index.html"), "utf8");
  assert.equal(html.includes('id="scheduled-tasks-open-btn"'), false);
  assert.equal(html.includes('id="chat-scheduled-tasks"'), true);
  assert.equal(html.includes('id="scheduled-tasks-view-btn"'), true);
  assert.equal(html.includes('id="chat-scheduled-tasks-list"'), true);
});

test("scheduled-tasks CSS and Shadow DOM styles expand bubble width and avoid hardcoded colors", () => {
  const css = fs.readFileSync(path.join(uiDir, "scheduled-tasks.css"), "utf8");
  const h = createHarness("zh");
  const shadowCss = h.ctx.scheduledTaskCardStyles;

  assert.ok(shadowCss.includes(".message-bubble:has(.chat-scheduled-slot:not(:empty))"));
  assert.ok(shadowCss.includes(".html-message:has(.chat-scheduled-slot:not(:empty))"));
  assert.ok(shadowCss.includes("@media (max-width:640px)"));
  assert.ok(shadowCss.includes(".scheduled-row.is-three-col"));
  assert.ok(shadowCss.includes(".scheduled-row.is-four-col"));

  assert.ok(css.includes("@media (max-width: 640px)"));
  assert.ok(css.includes(".scheduled-row.is-three-col"));
  assert.ok(css.includes(".scheduled-row.is-four-col"));
  assert.ok(css.includes(".scheduled-danger-callout"));
  assert.ok(css.includes(".scheduled-run-status.is-succeeded"));

  const hardcodedColorRe = /#[0-9a-fA-F]{3,8}\b|rgba?\(/;
  assert.equal(hardcodedColorRe.test(css), false, "scheduled-tasks.css must use theme CSS variables only");
  assert.equal(hardcodedColorRe.test(shadowCss), false, "scheduledTaskCardStyles must use theme CSS variables only");
});

test("draft confirmation card updates live schedule preview, uses 4-row prompt, and submits inline misfirePolicy", async () => {
  const h = createHarness("zh");
  h.state.scheduledTasks = [{
    id: "task001",
    name: "每日A股收盘总结",
    prompt: "总结今日A股行情",
    status: "DRAFT",
    scheduleKind: "weekdays",
    scheduleSpec: { hour: 15, minute: 5 },
    timezone: "Asia/Shanghai",
    misfirePolicy: "catch_up_once",
    deliveryMode: "bound_session",
    targetSessionId: "a".repeat(32),
    sourceSessionId: "a".repeat(32),
    sourceTurnId: "bbbbbbbbbbbb",
    allowedMcpTools: []
  }];

  h.ctx.mountScheduledTaskCards();
  const card = h.slot.children[0];
  const subtitle = card.querySelector(".scheduled-card-subtitle");
  assert.ok(subtitle);
  assert.ok(subtitle.textContent.includes("15:05"));
  assert.ok(subtitle.textContent.includes("Asia/Shanghai"));
  assert.ok(card.querySelector(".scheduled-row.is-three-col"));
  assert.ok(card.querySelector(".scheduled-card-footer"));

  const textarea = card.querySelector("textarea");
  assert.equal(textarea.rows, 4);

  const selects = card.querySelectorAll("select");
  const kindSelect = selects[0];
  const misfireSelect = selects[2];
  const timeInput = card.querySelectorAll("input").find(i => i.type === "time");
  assert.ok(kindSelect && misfireSelect && timeInput);

  kindSelect.value = "daily";
  kindSelect.dispatchEvent({ type: "change" });
  timeInput.value = "16:30";
  timeInput.dispatchEvent({ type: "input" });
  assert.ok(subtitle.textContent.includes(zhCatalog["scheduled.kind.daily"]));
  assert.ok(subtitle.textContent.includes("16:30"));

  misfireSelect.value = "skip";
  const confirmBtn = card.querySelectorAll("button").find(b => b.textContent === zhCatalog["scheduled.confirmEnable"]);
  confirmBtn.onclick();
  await new Promise(r => setTimeout(r, 10));

  const confirmCall = h.calls.find(c => c.path === "/task001/confirm" && c.method === "POST");
  assert.ok(confirmCall);
  assert.equal(confirmCall.body.scheduleKind, "daily");
  assert.equal(confirmCall.body.scheduleSpec.hour, 16);
  assert.equal(confirmCall.body.scheduleSpec.minute, 30);
  assert.equal(confirmCall.body.misfirePolicy, "skip");
});

test("update proposal card uses 4-field grid with live preview & misfirePolicy, and delete card renders danger callout", async () => {
  const h = createHarness("zh");
  h.state.scheduledTasks = [{
    id: "task001",
    name: "每日A股收盘总结",
    prompt: "旧提示词",
    status: "ENABLED",
    scheduleKind: "weekdays",
    scheduleSpec: { hour: 15, minute: 10 },
    timezone: "Asia/Shanghai",
    misfirePolicy: "catch_up_once",
    deliveryMode: "bound_session",
    targetSessionId: "a".repeat(32),
    allowedMcpTools: []
  }];
  h.state.scheduledProposals = [
    {
      id: "prop-upd",
      action: "update",
      taskId: "task001",
      status: "PENDING",
      sourceSessionId: "a".repeat(32),
      sourceTurnId: "bbbbbbbbbbbb",
      payload: {
        name: "每日A股收盘总结",
        prompt: "新提示词",
        status: "ENABLED",
        scheduleKind: "weekdays",
        scheduleSpec: { hour: 15, minute: 20 },
        misfirePolicy: "catch_up_once",
        timezone: "Asia/Shanghai",
        deliveryMode: "bound_session"
      }
    },
    {
      id: "prop-del",
      action: "delete",
      taskId: "task001",
      status: "PENDING",
      sourceSessionId: "a".repeat(32),
      sourceTurnId: "bbbbbbbbbbbb",
      payload: {
        name: "每日A股收盘总结",
        status: "ENABLED",
        scheduleKind: "weekdays",
        scheduleSpec: { hour: 15, minute: 10 },
        timezone: "Asia/Shanghai"
      }
    }
  ];

  h.ctx.mountScheduledTaskCards();
  const updCard = h.slot.children[0];
  const delCard = h.slot.children[1];

  assert.ok(updCard.querySelector(".scheduled-row.is-four-col"));
  const updSub = updCard.querySelector(".scheduled-card-subtitle");
  assert.ok(updSub && updSub.textContent.includes("15:20"));
  const updTime = updCard.querySelectorAll("input").find(i => i.type === "time");
  updTime.value = "15:45";
  updTime.dispatchEvent({ type: "input" });
  assert.ok(updSub.textContent.includes("15:45"));

  const updSelects = updCard.querySelectorAll("select");
  const updMisfire = updSelects[3];
  assert.ok(updMisfire);
  updMisfire.value = "skip";
  const updBtn = updCard.querySelectorAll("button").find(b => b.textContent === zhCatalog["scheduled.confirmUpdate"]);
  updBtn.onclick();
  await new Promise(r => setTimeout(r, 10));
  const updCall = h.calls.find(c => c.path === "/proposals/prop-upd/confirm" && c.method === "POST");
  assert.ok(updCall);
  assert.equal(updCall.body.misfirePolicy, "skip");
  assert.equal(updCall.body.scheduleSpec.minute, 45);

  assert.ok(delCard.className.includes("is-danger-card"));
  const callout = delCard.querySelector(".scheduled-danger-callout");
  assert.ok(callout && callout.textContent.includes(zhCatalog["scheduled.deleteWarning"]));
  const delFooter = delCard.querySelector(".scheduled-card-footer");
  assert.ok(delFooter);
  const dangerBtn = delFooter.querySelectorAll("button").find(b => b.className.includes("danger"));
  assert.ok(dangerBtn && dangerBtn.textContent === zhCatalog["scheduled.confirmDelete"]);
});

test("empty MCP tools renders guidance and refresh action in both draft and update cards (zh & en)", async () => {
  for (const lang of ["zh", "en"]) {
    const catalog = lang === "zh" ? zhCatalog : enCatalog;
    const h = createHarness(lang);
    h.state.scheduledAvailableMcpTools = [];
    h.state.scheduledTasks = [{
      id: "task001",
      name: "Market Close",
      prompt: "Summarize market",
      status: "DRAFT",
      scheduleKind: "weekdays",
      scheduleSpec: { hour: 15, minute: 10 },
      timezone: "Asia/Shanghai",
      deliveryMode: "bound_session",
      sourceSessionId: "a".repeat(32),
      sourceTurnId: "bbbbbbbbbbbb",
      allowedMcpTools: []
    }];
    h.state.scheduledProposals = [{
      id: "prop-upd",
      action: "update",
      taskId: "task001",
      status: "PENDING",
      sourceSessionId: "a".repeat(32),
      sourceTurnId: "bbbbbbbbbbbb",
      payload: {
        name: "Market Close",
        prompt: "Updated",
        status: "ENABLED",
        scheduleKind: "weekdays",
        scheduleSpec: { hour: 15, minute: 20 },
        timezone: "Asia/Shanghai",
        deliveryMode: "bound_session"
      }
    }];

    h.ctx.mountScheduledTaskCards();
    assert.equal(h.slot.children.length, 2);
    for (const card of h.slot.children) {
      const emptyBox = card.querySelector(".scheduled-mcp-empty");
      assert.ok(emptyBox, `expected .scheduled-mcp-empty in ${lang}`);
      assert.ok(emptyBox.textContent.includes(catalog["scheduled.mcp.emptyTitle"]));
      assert.ok(emptyBox.textContent.includes(catalog["scheduled.mcp.emptyHint"]));
    }

    const refreshBtn = h.slot.children[0].querySelector(".scheduled-mcp-refresh-btn");
    assert.ok(refreshBtn);
    assert.equal(refreshBtn.textContent, catalog["scheduled.mcp.refresh"]);
    const beforeCalls = h.calls.length;
    refreshBtn.onclick();
    await new Promise(r => setTimeout(r, 10));
    assert.ok(h.calls.slice(beforeCalls).some(c => c.path === "" && c.method === "GET"));
  }
});

test("viewer modal renders focused highlight, prompt block, and semantic run-history status pills", async () => {
  const h = createHarness("zh");
  h.state.scheduledTasks = [{
    id: "task001",
    name: "每日A股收盘总结",
    prompt: "请总结今日A股走势",
    status: "ENABLED",
    scheduleKind: "weekdays",
    scheduleSpec: { hour: 15, minute: 10 },
    timezone: "Asia/Shanghai",
    misfirePolicy: "catch_up_once",
    deliveryMode: "bound_session",
    targetSessionId: "a".repeat(32),
    allowedMcpTools: []
  }];
  const origApi = h.ctx.api.scheduledTasks;
  h.ctx.api.scheduledTasks = (p, m, b) => {
    if (m === "GET" && p.startsWith("/task001/runs")) {
      return Promise.resolve({
        runs: [
          { startedAt: "2026-12-24T07:10:00Z", triggerType: "scheduled", status: "SUCCEEDED" },
          { startedAt: "2026-12-23T07:10:00Z", triggerType: "scheduled", status: "FAILED", errorCode: "timeout" },
          { startedAt: "2026-12-22T07:10:00Z", triggerType: "scheduled", status: "SKIPPED_MISFIRE" },
          { startedAt: "2026-12-21T07:10:00Z", triggerType: "manual", status: "CANCELLED" },
          { startedAt: "2026-12-20T07:10:00Z", triggerType: "manual", status: "RUNNING" }
        ]
      });
    }
    return origApi(p, m, b);
  };

  h.ctx.openScheduledTasksModal(h.elements["scheduled-tasks-view-btn"], "task001");
  await new Promise(r => setTimeout(r, 15));

  const body = h.elements["scheduled-tasks-modal-body"];
  assert.ok(body.querySelector(".scheduled-card.is-focused"));
  assert.ok(body.querySelector(".scheduled-detail-prompt"));
  assert.equal(body.querySelectorAll("button").length, 0);
  const pills = body.querySelectorAll(".scheduled-run-status");
  assert.equal(pills.length, 5);
  assert.ok(pills[0].className.includes("is-succeeded"));
  assert.ok(pills[1].className.includes("is-failed"));
  assert.ok(pills[2].className.includes("is-skipped"));
  assert.ok(pills[3].className.includes("is-cancelled"));
  assert.ok(pills[4].className.includes("is-running"));

  // Opening via View button (no focusTaskId) also auto-loads runs without action buttons
  h.ctx.closeScheduledTasksModal();
  h.ctx.openScheduledTasksModal(h.elements["scheduled-tasks-view-btn"]);
  await new Promise(r => setTimeout(r, 15));
  assert.equal(body.querySelectorAll("button").length, 0);
  assert.equal(body.querySelectorAll(".scheduled-run-status").length, 5);
});
