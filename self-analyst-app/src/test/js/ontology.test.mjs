import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const source = fs.readFileSync(new URL('../../main/resources/desktop-ui/ontology.js', import.meta.url), 'utf8');

class Element {
  constructor(tag = 'div') {
    this.tag = tag; this.children = []; this.value = ''; this.events = {};
    this.style = {}; this.hidden = false; this.disabled = false;
    this.classes = new Set();
    this.classList = {
      add: (...names) => names.forEach(n => this.classes.add(n)),
      remove: (...names) => names.forEach(n => this.classes.delete(n)),
      toggle: (name, force) => {
        if (force === undefined) { if (this.classes.has(name)) this.classes.delete(name); else this.classes.add(name); }
        else if (force) this.classes.add(name); else this.classes.delete(name);
      },
      contains: name => this.classes.has(name)
    };
  }
  set className(val) { this._className = val; this.classes = new Set(String(val || '').split(/\s+/).filter(Boolean)); }
  get className() { return this._className || [...this.classes].join(' '); }
  set textContent(value) { this.text = String(value); this.children = []; }
  get textContent() { return (this.text || '') + this.children.map(c => c.textContent).join(' '); }
  append(...items) { for (const item of items) { this.children.push(item); item.parent = this; } }
  replaceChildren(...items) { this.children = []; this.append(...items); }
  setAttribute(key, value) { this[key] = String(value); }
  getAttribute(key) { return this[key]; }
  contains(node) { return all(this).includes(node); }
  addEventListener(name, fn) { this.events[name] = fn; }
  remove() { if (this.parent) this.parent.children = this.parent.children.filter(c => c !== this); }
}

const all = node => [node, ...node.children.flatMap(all)];
const button = (node, label) => all(node).find(e => e.tag === 'button' && e.textContent === label);
const flush = () => new Promise(resolve => setImmediate(resolve));

function sampleWorkspace(overrides = {}) {
  return {
    projects: [{ id: 'p1', name: 'SelfAnalyst', description: '', aliases: ['self-analyst'], source: 'manual', activityCount: 1, dayCount: 1, goal: 'Ship 0.6' }],
    activities: [
      {
        id: 'a1', title: 'FOAF ontology design', description: '', start: '2026-12-25T02:00:00Z', end: '2026-12-25T03:00:00Z',
        periodMeaning: 'summary-period-not-task-duration', apps: ['VS Code'],
        evidence: [{ ref: 'wiki:1/f1', text: 'Reviewed ontology', available: true }],
        status: 'unclassified', projectId: null, projectName: null, candidateProjectIds: [], dismissed: false
      },
      {
        id: 'a2', title: 'Refactor knowledge UI', description: '', start: '2026-12-25T04:00:00Z', end: '2026-12-25T05:00:00Z',
        periodMeaning: 'summary-period-not-task-duration', apps: ['VS Code'],
        evidence: [{ ref: 'wiki:2/f1', text: '', available: false }],
        status: 'confirmed', projectId: 'p1', projectName: 'SelfAnalyst', candidateProjectIds: [], dismissed: false
      }
    ],
    pendingCount: 1,
    dismissedCount: 0,
    preferences: [{ id: 'pref:1', rule: 'FOAF belongs to SelfAnalyst', createdAt: '2026-12-25T01:00:00Z' }],
    coverage: { wiki: 'current', memory: 'current' },
    periodMeaning: 'summary-period-not-task-duration',
    llmAvailable: true,
    ...overrides
  };
}

function setup(handler = async () => sampleWorkspace()) {
  const root = new Element(), body = new Element('body');
  body.append(root); root.id = 'knowledge-root';
  const calls = [];
  const document = {
    body, events: {},
    createElement: tag => new Element(tag),
    getElementById: id => all(body).find(e => e.id === id),
    addEventListener(name, fn) { this.events[name] = fn; }
  };
  const ctx = vm.createContext({
    Date, state: { dateLocale: 'en-US' }, API_BASE: '',
    t: (key, params) => params ? `${key}:${JSON.stringify(params)}` : key,
    document,
    chatJsonResponse: async r => { if (!r.ok) throw new Error(r.error || 'failed'); return r.json(); },
    fetch: async (url, options) => {
      calls.push({ url, options });
      const data = await handler(url, options);
      return { ok: true, json: async () => data };
    }
  });
  vm.runInContext(source, ctx);
  return { ctx, root, body, calls, document };
}

test('opens inline organizer overview without old two-column workspace or auto-calling LLM, and renders hostile text safely', async () => {
  const ws = sampleWorkspace({
    activities: [{
      id: 'a1', title: '<img onerror=bad()>', description: '', start: '2026-12-25T02:00:00Z', end: '2026-12-25T03:00:00Z',
      periodMeaning: 'summary-period-not-task-duration', apps: ['VS Code'], evidence: [],
      status: 'unclassified', projectId: null, projectName: null, candidateProjectIds: [], dismissed: false
    }],
    preferences: [{ id: 'pref:1', rule: '<script>alert(1)</script>', createdAt: '2026-12-25T01:00:00Z' }]
  });
  const h = setup(async () => ws);
  await h.ctx.openKnowledge();

  // Only loads /workspace; does not auto-call /clarify/start
  assert.deepEqual(h.calls.map(c => c.url), ['/desktop/ontology/workspace']);

  // No old project rail, activity cards, mode toggle, or drawer backdrop
  for (const removed of ['knowledge-projects', 'knowledge-feed', 'knowledge-card', 'knowledge-segmented', 'knowledge-drawer-backdrop', 'knowledge-drawer']) {
    assert.equal(all(h.body).some(n => n.classes.has(removed)), false, `should not render ${removed}`);
  }

  // Hostile text rendered safely as plain text in pending preview and rules panel
  assert.match(h.root.textContent, /<img onerror=bad\(\)>/);
  assert.equal(all(h.root).some(n => n.tag === 'img'), false);
  all(h.root).find(e => e.classes.has('knowledge-rules-toggle')).events.click();
  assert.match(h.root.textContent, /<script>alert\(1\)<\/script>/);
  assert.equal(all(h.root).some(n => n.tag === 'script'), false);
});

test('inline organizer runs start, free-text, revisit, apply, undo, and exit directly in main workspace', async () => {
  let applied = false;
  const q1 = {
    id: 'q1', category: 'Cluster', prompt: 'Where does FOAF belong?',
    activities: [{ id: 'a1', title: 'FOAF ontology design' }],
    options: [
      { key: 'sa', title: 'SelfAnalyst', description: 'Assign', recommended: true },
      { key: 'misc', title: 'Misc', description: 'Fold', recommended: false }
    ]
  };
  const proposal = {
    newProjects: [],
    projectGroups: [{ projectId: 'p1', projectName: 'SelfAnalyst', isNew: false, activities: [{ id: 'a1', title: 'FOAF ontology design' }] }],
    dismissedActivities: [{ id: 'a3', title: 'Random chat' }],
    aliasAdditions: [],
    newPreferences: ['FOAF belongs to SelfAnalyst'],
    totalActivities: 2
  };

  const h = setup(async (url, opts) => {
    if (url.endsWith('/workspace')) return sampleWorkspace({ pendingCount: applied ? 0 : 1, dismissedCount: applied ? 1 : 0 });
    if (url.endsWith('/clarify/start')) return { sessionId: 's1', stepIndex: 0, totalQuestions: 1, pendingCount: 1, questions: [q1], answers: [], proposal: null };
    if (url.endsWith('/clarify/s1/answer')) {
      const body = JSON.parse(opts.body);
      return { sessionId: 's1', stepIndex: 1, totalQuestions: 1, pendingCount: 1, questions: [q1], answers: [{ questionId: 'q1', optionKey: body.optionKey, label: body.freeText || 'SelfAnalyst', freeText: body.freeText }], proposal };
    }
    if (url.endsWith('/clarify/s1/apply')) { applied = true; return { undoToken: 'undo:1', assignedCount: 1, dismissedCount: 1 }; }
    if (url.endsWith('/clarify/undo')) { applied = false; return { ok: true }; }
    return {};
  });

  await h.ctx.openKnowledge();
  assert.equal(h.ctx.knowledge.organizer.active, false);

  // Start opens inline organizer directly inside knowledge-root (no fixed drawer backdrop)
  button(h.root, 'ontology.banner.start').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.organizer.active, true);
  const organizerEl = all(h.root).find(e => e.classes.has('knowledge-organizer'));
  assert.ok(organizerEl, 'inline organizer should render inside knowledge-root');
  assert.equal(all(h.body).some(n => n.classes.has('knowledge-drawer-backdrop')), false);

  // Submit free text
  const form = all(organizerEl).find(e => e.classes.has('knowledge-chat-form'));
  const input = all(form).find(e => e.tag === 'input');
  input.value = 'Put into SelfAnalyst';
  form.events.submit({ preventDefault() {} });
  await flush();
  assert.match(h.root.textContent, /ontology.clarify.proposalTitle/);

  // Revisit q1 then pick preset option
  button(h.root, 'ontology.clarify.revisit').events.click();
  const optBtn = all(h.root).find(e => e.classes.has('knowledge-option-btn'));
  optBtn.events.click();
  await flush();

  // Apply proposal -> returns to completed overview and shows undo bar
  button(h.root, 'ontology.clarify.apply').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.organizer.active, false);
  assert.equal(h.ctx.knowledge.undoToken, 'undo:1');
  assert.match(h.root.textContent, /ontology.banner.done/);
  assert.match(h.root.textContent, /ontology.organizer.dismissedSummary/);

  // Undo batch -> restores pending overview
  button(h.root, 'ontology.clarify.undo').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.undoToken, null);
  assert.ok(h.calls.some(c => c.url.endsWith('/clarify/undo')));

  // Start again and exit via Escape returns cleanly to overview
  button(h.root, 'ontology.banner.start').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.organizer.active, true);
  h.document.events.keydown({ key: 'Escape' });
  assert.equal(h.ctx.knowledge.organizer.active, false);
  assert.ok(button(h.root, 'ontology.banner.start'));
});

test('inline follow-up stays on current question (including while revisiting) and renders explanation safely', async () => {
  const q1 = {
    id: 'q1', category: 'AI', inferredProject: '<b>Ontology Research</b>', prompt: 'Group AI chats under test1?',
    activities: [{ id: 'a1', title: 'AI chat' }],
    options: [
      { key: 'yes', title: 'Assign to test1', description: 'Assign', recommended: true },
      { key: 'skip', title: 'Skip', description: 'Skip', recommended: false }
    ],
    followUps: []
  };
  const q2 = {
    id: 'q2', category: 'Docs', prompt: 'Group docs?',
    activities: [{ id: 'a2', title: 'Docs edit' }],
    options: [
      { key: 'yes', title: 'Assign to test1', description: 'Assign', recommended: true },
      { key: 'skip', title: 'Skip', description: 'Skip', recommended: false }
    ],
    followUps: []
  };
  let followUpsQ1 = [];
  let answers = [];

  const h = setup(async (url, opts) => {
    if (url.endsWith('/workspace')) return sampleWorkspace({ pendingCount: 2 });
    if (url.endsWith('/clarify/start')) {
      return { sessionId: 's1', stepIndex: 0, totalQuestions: 2, pendingCount: 2, questions: [q1, q2], answers: [], proposal: null };
    }
    if (url.endsWith('/clarify/s1/answer')) {
      const body = JSON.parse(opts.body);
      if (body.freeText && body.freeText.includes('?')) {
        followUpsQ1 = [...followUpsQ1, { userText: body.freeText, assistantReply: '<b>test1</b> is a manual project.' }];
        return {
          sessionId: 's1', stepIndex: answers.length, totalQuestions: 2, pendingCount: 2,
          questions: [{ ...q1, followUps: followUpsQ1 }, q2], answers, proposal: null
        };
      }
      answers = [{ questionId: body.questionId, optionKey: body.optionKey, label: body.freeText || 'Skip', freeText: body.freeText }];
      return {
        sessionId: 's1', stepIndex: answers.length, totalQuestions: 2, pendingCount: 2,
        questions: [{ ...q1, followUps: followUpsQ1 }, q2], answers, proposal: null
      };
    }
    return {};
  });

  await h.ctx.openKnowledge();
  button(h.root, 'ontology.banner.start').events.click();
  await flush();

  // Inferred project badge renders safely as text when present
  const inferredBadge = all(h.root).find(e => e.classes.has('knowledge-inferred-badge'));
  assert.ok(inferredBadge, 'inferred project badge should render when inferredProject is set');
  assert.match(inferredBadge.textContent, /ontology\.clarify\.inferredProject.*<b>Ontology Research<\/b>/);
  assert.equal(all(h.root).some(n => n.tag === 'b'), false);

  // Ask follow-up question on q1 -> stays on q1, keeps options, renders explanation safely as text
  const form = all(h.root).find(e => e.classes.has('knowledge-chat-form'));
  const input = all(form).find(e => e.tag === 'input');
  input.value = 'What is test1?';
  form.events.submit({ preventDefault() {} });
  await flush();
  assert.equal(h.ctx.knowledge.organizer.session.stepIndex, 0);
  assert.match(h.root.textContent, /What is test1\?/);
  assert.match(h.root.textContent, /<b>test1<\/b> is a manual project\./);
  assert.equal(all(h.root).some(n => n.tag === 'b'), false);
  assert.ok(all(h.root).find(e => e.classes.has('knowledge-option-btn')), 'options must stay clickable after follow-up');

  // Click preset option -> advances to q2
  all(h.root).find(e => e.classes.has('knowledge-option-btn')).events.click();
  await flush();
  assert.equal(h.ctx.knowledge.organizer.session.stepIndex, 1);

  // Revisit q1 and ask another follow-up -> stays on revisitIndex 0 instead of jumping back to q2
  button(h.root, 'ontology.clarify.revisit').events.click();
  assert.equal(h.ctx.knowledge.organizer.revisitIndex, 0);
  const revisitForm = all(h.root).find(e => e.classes.has('knowledge-chat-form'));
  const revisitInput = all(revisitForm).find(e => e.tag === 'input');
  revisitInput.value = 'Any records linked?';
  revisitForm.events.submit({ preventDefault() {} });
  await flush();
  assert.equal(h.ctx.knowledge.organizer.revisitIndex, 0);
  assert.match(h.root.textContent, /Any records linked\?/);
});

test('shows offline/no-model guidance, supports inline retry on failure, and keeps preference rule management working', async () => {
  let startAttempts = 0;
  const q1 = {
    id: 'q1', category: 'Cluster', prompt: 'Retry succeeded?',
    activities: [{ id: 'a1', title: 'FOAF ontology design' }],
    options: [
      { key: 'sa', title: 'SelfAnalyst', description: 'Assign', recommended: true },
      { key: 'misc', title: 'Misc', description: 'Fold', recommended: false }
    ]
  };
  const h = setup(async (url, opts) => {
    if (url.endsWith('/clarify/start')) {
      startAttempts++;
      if (startAttempts === 1) throw new Error('ontology.clarify.timeout');
      return { sessionId: 's2', stepIndex: 0, totalQuestions: 1, pendingCount: 1, questions: [q1], answers: [], proposal: null };
    }
    if (opts?.method === 'DELETE') return { ok: true };
    return sampleWorkspace({ llmAvailable: false });
  });
  await h.ctx.openKnowledge();
  assert.match(h.root.textContent, /ontology.banner.noLlmDesc/);
  const startBtn = button(h.root, 'ontology.banner.start');
  assert.ok(startBtn.classes.has('knowledge-btn-muted'));

  // Clicking start displays explicit timeout error and inline retry button
  startBtn.events.click();
  await flush();
  assert.equal(h.ctx.knowledge.organizer.active, true);
  assert.match(h.root.textContent, /ontology.clarify.timeout/);
  const retryBtn = button(h.root, 'ontology.clarify.retry');
  assert.ok(retryBtn, 'retry button should appear when start fails');

  // Clicking retry re-runs /clarify/start in place and displays returned question
  retryBtn.events.click();
  await flush();
  assert.equal(startAttempts, 2);
  assert.match(h.root.textContent, /Retry succeeded\?/);
  assert.equal(button(h.root, 'ontology.clarify.retry'), undefined);

  button(h.root, 'ontology.cancel').events.click();
  assert.equal(h.ctx.knowledge.organizer.active, false);

  // Open rules panel and delete rule while offline
  all(h.root).find(e => e.classes.has('knowledge-rules-toggle')).events.click();
  all(h.root).find(e => e.classes.has('knowledge-rule-delete')).events.click();
  await flush();
  assert.ok(h.calls.some(c => c.url.includes('/preferences/pref%3A1') && c.options.method === 'DELETE'));
});

test('coverage stays quiet when healthy, warns when truncated, and stale loads do not overwrite newer ones', async () => {
  let resolveOld; let calls = 0;
  const h = setup(() => ++calls === 1
    ? new Promise(r => { resolveOld = r; })
    : Promise.resolve(sampleWorkspace({ coverage: { wiki: 'truncated', memory: 'current' } })));
  const pending = h.ctx.openKnowledge();
  await flush();
  await h.ctx.loadKnowledge();
  resolveOld(sampleWorkspace({ coverage: { wiki: 'current', memory: 'current' } }));
  await pending;
  assert.equal(h.ctx.knowledge.coverage.hidden, false);
  assert.match(h.ctx.knowledge.coverage.textContent, /ontology.status.truncated/);
});

test('all knowledge i18n keys exist in both zh and en catalogs', () => {
  const dynamic = [
    'status.current', 'status.unavailable', 'status.truncated',
    'clarify.llmUnavailable', 'clarify.budgetExceeded', 'clarify.invalidModelOutput', 'clarify.conflict',
    'clarify.timeout', 'clarify.requestFailed'
  ];
  const keys = [...source.matchAll(/"(ontology\.[\w.]+)"/g)].map(m => m[1]).filter(k => !k.endsWith('.')).concat(dynamic.map(k => 'ontology.' + k));
  for (const lang of ['en', 'zh']) {
    const catalog = JSON.parse(fs.readFileSync(new URL(`../../main/resources/desktop-ui/locales/${lang}.json`, import.meta.url), 'utf8'));
    for (const key of keys) assert.equal(typeof catalog[key], 'string', `${lang}.json missing ${key}`);
  }
});
