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
  return { ctx, root, body, calls };
}

test('renders hostile titles as text, shows evidence gaps, and switches project/date modes', async () => {
  const ws = sampleWorkspace({
    projects: [{ id: 'p1', name: '<img onerror=bad()>', description: '', aliases: [], source: 'manual', activityCount: 1, dayCount: 1, goal: '' }]
  });
  const h = setup(async () => ws);
  await h.ctx.openKnowledge();
  assert.match(h.root.textContent, /<img onerror=bad\(\)>/);
  assert.equal(all(h.root).some(n => n.tag === 'img'), false);
  assert.match(h.root.textContent, /ontology.evidenceMissing/);

  // Switch to date mode hides left project rail
  button(h.root, 'ontology.mode.date').events.click();
  assert.equal(all(h.root).some(n => n.className === 'knowledge-projects'), false);
  button(h.root, 'ontology.mode.project').events.click();
  assert.equal(all(h.root).some(n => n.className === 'knowledge-projects'), true);
});

test('inline project capsule assigns and dismisses activities and preference rules can be deleted', async () => {
  const h = setup(async (url, opts) => {
    if (opts?.method === 'POST' || opts?.method === 'DELETE') return { ok: true };
    return sampleWorkspace();
  });
  await h.ctx.openKnowledge();

  // Open capsule popover on unclassified activity and assign to p1
  const assignCapsule = button(h.root, 'ontology.capsule.assign');
  assignCapsule.events.click({ stopPropagation() {} });
  const pop = all(h.body).find(e => e.className === 'knowledge-popover');
  assert.ok(pop);
  button(pop, 'SelfAnalyst').events.click();
  await flush();
  assert.ok(h.calls.some(c => c.url.includes('/activities/a1/assign') && c.options.method === 'POST'));

  // Dismiss via popover
  const assignCapsule2 = button(h.root, 'ontology.capsule.assign');
  assignCapsule2.events.click({ stopPropagation() {} });
  const pop2 = all(h.body).find(e => e.className === 'knowledge-popover');
  button(pop2, 'ontology.capsule.dismiss').events.click();
  await flush();
  assert.ok(h.calls.some(c => c.url.includes('/activities/a1/dismiss') && JSON.parse(c.options.body).dismissed === true));

  // Open rules panel and delete rule
  const rulesToggle = all(h.root).find(e => e.classes.has('knowledge-rules-toggle'));
  rulesToggle.events.click();
  const delBtn = all(h.root).find(e => e.className === 'knowledge-rule-delete');
  delBtn.events.click();
  await flush();
  assert.ok(h.calls.some(c => c.url.includes('/preferences/pref%3A1') && c.options.method === 'DELETE'));
});

test('conversational clarification drawer runs start, answer, revisit, free-text, apply, and undo', async () => {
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
    dismissedActivities: [],
    aliasAdditions: [],
    newPreferences: ['FOAF belongs to SelfAnalyst'],
    totalActivities: 1
  };

  const h = setup(async (url, opts) => {
    if (url.endsWith('/workspace')) return sampleWorkspace({ pendingCount: applied ? 0 : 1 });
    if (url.endsWith('/clarify/start')) return { sessionId: 's1', stepIndex: 0, totalQuestions: 1, pendingCount: 1, questions: [q1], answers: [], proposal: null };
    if (url.endsWith('/clarify/s1/answer')) {
      const body = JSON.parse(opts.body);
      return { sessionId: 's1', stepIndex: 1, totalQuestions: 1, pendingCount: 1, questions: [q1], answers: [{ questionId: 'q1', optionKey: body.optionKey, label: body.freeText || 'SelfAnalyst', freeText: body.freeText }], proposal };
    }
    if (url.endsWith('/clarify/s1/apply')) { applied = true; return { undoToken: 'undo:1', assignedCount: 1, dismissedCount: 0 }; }
    if (url.endsWith('/clarify/undo')) { applied = false; return { ok: true }; }
    return {};
  });

  await h.ctx.openKnowledge();
  button(h.root, 'ontology.banner.start').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.drawer.open, true);

  // Submit free text
  const form = all(h.body).find(e => e.className === 'knowledge-chat-form');
  const input = all(form).find(e => e.tag === 'input');
  input.value = 'Put into SelfAnalyst';
  form.events.submit({ preventDefault() {} });
  await flush();
  assert.match(h.ctx.knowledge.drawerEl.textContent, /ontology.clarify.proposalTitle/);

  // Revisit q1 then pick preset option
  button(h.ctx.knowledge.drawerEl, 'ontology.clarify.revisit').events.click();
  const optBtn = all(h.ctx.knowledge.drawerEl).find(e => e.className === 'knowledge-option-btn');
  optBtn.events.click();
  await flush();

  // Apply proposal
  button(h.ctx.knowledge.drawerEl, 'ontology.clarify.apply').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.drawer.open, false);
  assert.equal(h.ctx.knowledge.undoToken, 'undo:1');

  // Undo batch
  button(h.root, 'ontology.clarify.undo').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.undoToken, null);
  assert.ok(h.calls.some(c => c.url.endsWith('/clarify/undo')));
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
    'claim.confirmed', 'claim.inferred', 'claim.candidate', 'claim.unclassified', 'claim.dismissed',
    'status.current', 'status.unavailable', 'status.truncated',
    'clarify.llmUnavailable', 'clarify.budgetExceeded', 'clarify.invalidModelOutput', 'clarify.conflict'
  ];
  const keys = [...source.matchAll(/"(ontology\.[\w.]+)"/g)].map(m => m[1]).filter(k => !k.endsWith('.')).concat(dynamic.map(k => 'ontology.' + k));
  for (const lang of ['en', 'zh']) {
    const catalog = JSON.parse(fs.readFileSync(new URL(`../../main/resources/desktop-ui/locales/${lang}.json`, import.meta.url), 'utf8'));
    for (const key of keys) assert.equal(typeof catalog[key], 'string', `${lang}.json missing ${key}`);
  }
});
