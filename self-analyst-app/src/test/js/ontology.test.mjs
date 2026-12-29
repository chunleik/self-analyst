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

  // Apply proposal -> returns to completed overview and shows merged undo bar without duplicate message
  button(h.root, 'ontology.clarify.apply').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.organizer.active, false);
  assert.equal(h.ctx.knowledge.undoToken, 'undo:1');
  assert.equal(h.ctx.knowledge.undoBar.hidden, false);
  assert.match(h.ctx.knowledge.undoBar.textContent, /ontology\.clarify\.appliedSummary/);
  assert.match(h.ctx.knowledge.undoBar.textContent, /ontology\.clarify\.undo/);
  assert.equal(h.document.getElementById('knowledge-message').textContent, '');
  assert.match(h.root.textContent, /ontology.banner.done/);
  assert.match(h.root.textContent, /ontology.organizer.dismissedSummary/);

  // Undo batch -> restores pending overview and hides undo bar
  button(h.root, 'ontology.clarify.undo').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.undoToken, null);
  assert.equal(h.ctx.knowledge.undoSummary, '');
  assert.equal(h.ctx.knowledge.undoBar.hidden, true);
  assert.equal(h.document.getElementById('knowledge-message').textContent, 'ontology.clarify.undone');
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

test('offline high-confidence inferred preview renders concrete activities, match basis, selective confirm, and undo', async () => {
  let hcCount = 15;
  let confirmBodies = [];
  const h = setup(async (url, opts) => {
    if (url.endsWith('/workspace')) return sampleWorkspace({ llmAvailable: false, highConfidenceInferredCount: hcCount, pendingCount: hcCount });
    if (url.endsWith('/inferred/preview')) {
      return {
        totalActivities: 15,
        groups: [
          {
            projectId: 'p1',
            projectName: '<img src=x>',
            totalCount: 11,
            matchedTerms: ['SelfAnalyst', '<b>self-analyst</b>'],
            matchedTermByActivityId: { a1: '<b>self-analyst</b>' },
            sampleActivities: [
              {
                id: 'a1',
                title: 'Refactor <script>x()</script> preview',
                description: 'Matched via self-analyst alias in summary',
                start: '2026-12-25T02:00:00Z',
                apps: ['VS Code', 'Chrome']
              }
            ]
          },
          {
            projectId: 'p2',
            projectName: '知识工程',
            totalCount: 4,
            matchedTerms: ['知识工程'],
            matchedTermByActivityId: { a2: '知识工程' },
            sampleActivities: [
              {
                id: 'a2',
                title: '整理知识工程文档',
                description: '整理知识工程文档',
                start: '2026-12-26T02:00:00Z',
                apps: ['Obsidian']
              }
            ]
          }
        ]
      };
    }
    if (url.endsWith('/inferred/confirm')) {
      assert.equal(opts.method, 'POST');
      const body = JSON.parse(opts.body);
      confirmBodies.push(body);
      const confirmedCount = (body.projectIds || []).includes('p2') ? 15 : 11;
      hcCount -= confirmedCount;
      return { undoToken: 'undo:hc', assignedCount: confirmedCount };
    }
    if (url.endsWith('/clarify/undo')) {
      hcCount = 15;
      return { ok: true };
    }
    return {};
  });

  await h.ctx.openKnowledge();
  const introCard = all(h.root).find(e => e.classes.has('knowledge-organizer-intro'));
  assert.ok(introCard, 'pending hero card should render');
  const embeddedStrip = all(introCard).find(e => e.classes.has('knowledge-inferred-strip'));
  assert.ok(embeddedStrip, 'high-confidence shortcut should be embedded inside pending hero card');
  assert.match(embeddedStrip.textContent, /ontology\.inferred\.subsetTitle:\{"count":15\}/);
  assert.match(embeddedStrip.textContent, /ontology\.inferred\.subsetDesc/);
  button(h.root, 'ontology.inferred.previewBtn').events.click();
  await flush();

  // Groups are expanded by default and show concrete activity details, descriptions, apps, match basis, and overflow hint safely
  const detailsEls = all(h.root).filter(e => e.classes.has('knowledge-group-details'));
  assert.equal(detailsEls.length, 2);
  assert.equal(detailsEls.every(d => d.open === true), true);
  assert.match(h.root.textContent, /<img src=x>/);
  assert.match(h.root.textContent, /Refactor <script>x\(\)<\/script> preview/);
  assert.match(h.root.textContent, /Matched via self-analyst alias in summary/);
  assert.match(h.root.textContent, /VS Code, Chrome/);
  assert.match(h.root.textContent, /ontology\.inferred\.matchedBasis/);
  assert.match(h.root.textContent, /ontology\.inferred\.matchedTerm/);
  assert.match(h.root.textContent, /ontology\.preview\.moreCount:\{"count":10\}/);
  assert.match(h.root.textContent, /整理知识工程文档/);
  assert.equal(all(h.root).some(n => n.tag === 'img' || n.tag === 'script' || n.tag === 'b'), false);

  // Unchecking second project updates confirm label and sends only selected projectIds
  const checkboxes = all(h.root).filter(e => e.classes.has('knowledge-group-checkbox'));
  assert.equal(checkboxes.length, 2);
  checkboxes[1].checked = false;
  checkboxes[1].events.change();
  const selectedBtn = button(h.root, 'ontology.inferred.confirmSelected:{"count":11}');
  assert.ok(selectedBtn, 'confirm button should reflect selected record count');

  // Unchecking all groups disables confirm button
  const updatedBoxes = all(h.root).filter(e => e.classes.has('knowledge-group-checkbox'));
  updatedBoxes[0].checked = false;
  updatedBoxes[0].events.change();
  assert.equal(button(h.root, 'ontology.inferred.confirmAll').disabled, true);

  // Re-check first project and confirm only p1
  const reBoxes = all(h.root).filter(e => e.classes.has('knowledge-group-checkbox'));
  reBoxes[0].checked = true;
  reBoxes[0].events.change();
  button(h.root, 'ontology.inferred.confirmSelected:{"count":11}').events.click();
  await flush();
  assert.deepEqual(confirmBodies, [{ projectIds: ['p1'] }]);
  assert.equal(h.ctx.knowledge.undoToken, 'undo:hc');
  assert.equal(h.ctx.knowledge.undoBar.hidden, false);
  assert.match(h.ctx.knowledge.undoBar.textContent, /ontology\.inferred\.confirmedSummary:\{"count":11\}/);
  assert.match(h.ctx.knowledge.undoBar.textContent, /ontology\.clarify\.undo/);
  assert.equal(h.document.getElementById('knowledge-message').textContent, '');

  button(h.root, 'ontology.clarify.undo').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.undoToken, null);
  assert.equal(h.ctx.knowledge.undoSummary, '');
  assert.equal(h.ctx.knowledge.undoBar.hidden, true);
  assert.equal(h.document.getElementById('knowledge-message').textContent, 'ontology.clarify.undone');
  assert.match(h.root.textContent, /ontology\.inferred\.subsetTitle/);
});

test('proposal card renders expandable sample activities for project groups, dismissed, and deferred entries', async () => {
  const h = setup(async (url) => {
    if (url.endsWith('/workspace')) return sampleWorkspace({ pendingCount: 4 });
    if (url.endsWith('/clarify/apply-rules')) {
      return {
        sessionId: 'rules:2', stepIndex: 0, totalQuestions: 0, pendingCount: 4, questions: [], answers: [],
        proposal: {
          newProjects: [],
          projectGroups: [{
            projectId: 'p1', projectName: 'SelfAnalyst', isNew: false, totalCount: 3, aliasMatchedCount: 1,
            activities: [{ id: 'a1', title: 'Fix ontology preview', start: '2026-12-25T02:00:00Z', apps: ['VS Code'] }]
          }],
          dismissedActivities: [{ id: 'a2', title: 'Casual chat', start: '2026-12-25T03:00:00Z', apps: ['WeChat'] }],
          dismissedCount: 1,
          deferredActivities: [{ id: 'a3', title: 'Unknown benchmark note', start: '2026-12-25T04:00:00Z', apps: ['Chrome'] }],
          deferredCount: 1,
          aliasAdditions: [], newPreferences: [], matchedRules: ['Chat -> misc'], totalActivities: 5
        }
      };
    }
    return {};
  });

  await h.ctx.openKnowledge();
  button(h.root, 'ontology.rulesBatch.start').events.click();
  await flush();
  const proposalDetails = all(h.root).filter(e => e.classes.has('knowledge-proposal-details'));
  assert.equal(proposalDetails.length, 3);
  assert.match(h.root.textContent, /Fix ontology preview/);
  assert.match(h.root.textContent, /ontology\.preview\.moreCount:\{"count":2\}/);
  assert.match(h.root.textContent, /Casual chat/);
  assert.match(h.root.textContent, /Unknown benchmark note/);
});

test('manual rule batch pre-organization handles hit proposal, zero-hit notice, alias/deferred counts, and deferred restore', async () => {
  let hitMode = true;
  let deferredCount = 2;
  const h = setup(async (url, opts) => {
    if (url.endsWith('/workspace')) {
      return sampleWorkspace({
        pendingCount: 2,
        deferredCount,
        activities: [
          {
            id: 'd1', title: '<script>defer()</script>', description: '', start: '2026-12-25T02:00:00Z',
            end: '2026-12-25T03:00:00Z', periodMeaning: 'summary-period-not-task-duration', apps: [],
            evidence: [], status: 'deferred', projectId: null, projectName: null, candidateProjectIds: [], dismissed: false, deferred: true
          }
        ]
      });
    }
    if (url.endsWith('/clarify/apply-rules')) {
      if (!hitMode) {
        return { sessionId: null, stepIndex: 0, totalQuestions: 0, pendingCount: 2, questions: [], answers: [], proposal: { totalActivities: 0, matchedRules: [] } };
      }
      return {
        sessionId: 'rules:1', stepIndex: 0, totalQuestions: 0, pendingCount: 2, questions: [], answers: [],
        proposal: {
          newProjects: [],
          projectGroups: [{ projectId: 'p1', projectName: 'SelfAnalyst', isNew: false, activities: [], totalCount: 5, aliasMatchedCount: 2 }],
          dismissedActivities: [], dismissedCount: 0,
          deferredActivities: [], deferredCount: 1,
          aliasAdditions: [], newPreferences: [],
          matchedRules: ['<b>FOAF -> SelfAnalyst</b>'],
          totalActivities: 6
        }
      };
    }
    if (url.endsWith('/clarify/rules%3A1/apply')) {
      return { undoToken: 'undo:rules', assignedCount: 5, dismissedCount: 0, deferredCount: 1 };
    }
    if (url.endsWith('/deferred/restore')) {
      assert.equal(opts.method, 'POST');
      deferredCount = 0;
      return { ok: true, restoredCount: 2 };
    }
    return {};
  });

  await h.ctx.openKnowledge();
  // Deferred card renders safely and restores all deferred items
  assert.match(h.root.textContent, /ontology\.deferred\.title/);
  assert.match(h.root.textContent, /<script>defer\(\)<\/script>/);
  assert.equal(all(h.root).some(n => n.tag === 'script'), false);
  button(h.root, 'ontology.deferred.restoreAll').events.click();
  await flush();
  assert.match(h.root.textContent, /ontology\.deferred\.restoredSummary/);

  // Zero-hit rules run closes organizer and shows notice
  hitMode = false;
  button(h.root, 'ontology.rulesBatch.start').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.organizer.active, false);
  assert.match(h.root.textContent, /ontology\.rulesBatch\.noMatch/);

  // Hit rules run goes straight to proposal showing aliasMatched, deferred, matchedRules safely
  hitMode = true;
  button(h.root, 'ontology.rulesBatch.start').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.organizer.active, true);
  assert.match(h.root.textContent, /ontology\.clarify\.aliasMatched/);
  assert.match(h.root.textContent, /ontology\.clarify\.proposalDeferred/);
  assert.match(h.root.textContent, /<b>FOAF -> SelfAnalyst<\/b>/);
  assert.equal(all(h.root).some(n => n.tag === 'b'), false);

  button(h.root, 'ontology.clarify.apply').events.click();
  await flush();
  assert.equal(h.ctx.knowledge.undoBar.hidden, false);
  assert.match(h.ctx.knowledge.undoBar.textContent, /ontology\.clarify\.appliedSummaryWithDeferred/);
  assert.equal(h.document.getElementById('knowledge-message').textContent, '');
});

test('clarification question preview renders rich summary/clues, auto-expands small batches, collapses large batches, and preserves toggle across follow-ups', async () => {
  const longDesc = '详细任务说明：' + '开发本体预览细节与线索裁剪功能。'.repeat(12); // > 140 chars, < 500 chars
  let followUps = [];
  const qSmall = {
    id: 'q1', category: 'Work', prompt: '归入哪个项目？', totalActivityCount: 2,
    activities: [
      {
        id: 'a1',
        title: '企业平台与 AI 编程协作',
        description: longDesc + ' <b>safe</b>',
        start: '2026-12-25T02:00:00Z',
        apps: ['VS Code', 'Chrome', 'Terminal', 'Notion', 'Slack'],
        evidence: [
          'VS Code — OntologyClarificationService.java',
          'vs code — ontologyclarificationservice.java',
          'Chrome — <img src=x onerror=bad()>',
          'Terminal — mvn test',
          'Notion — 需求说明',
          'Fifth extra clue'
        ]
      }
    ],
    options: [
      { key: 'k1', title: 'SelfAnalyst', description: 'Assign', recommended: true },
      { key: 'k2', title: 'Skip', description: 'Skip', recommended: false }
    ],
    followUps: []
  };
  const qLarge = {
    id: 'q2', category: 'Batch', prompt: '大批量记录如何处理？', totalActivityCount: 15,
    activities: [
      { id: 'b1', title: '批量记录 1', description: '大批量摘要', start: '2026-12-26T02:00:00Z', apps: ['Chrome'], evidence: ['Chrome — 文档'] }
    ],
    options: [
      { key: 'k1', title: 'SelfAnalyst', description: 'Assign', recommended: true },
      { key: 'k2', title: 'Skip', description: 'Skip', recommended: false }
    ],
    followUps: []
  };
  let stepIndex = 0;
  let answers = [];

  const h = setup(async (url, opts) => {
    if (url.endsWith('/workspace')) return sampleWorkspace({ pendingCount: 17 });
    if (url.endsWith('/clarify/start')) {
      return { sessionId: 's-rich', stepIndex: 0, totalQuestions: 2, pendingCount: 17, questions: [qSmall, qLarge], answers: [], proposal: null };
    }
    if (url.endsWith('/clarify/s-rich/answer')) {
      const body = JSON.parse(opts.body);
      if (body.freeText && body.freeText.includes('?')) {
        followUps = [...followUps, { userText: body.freeText, assistantReply: '已补充说明。' }];
        return {
          sessionId: 's-rich', stepIndex, totalQuestions: 2, pendingCount: 17,
          questions: [{ ...qSmall, followUps }, qLarge], answers, proposal: null
        };
      }
      stepIndex = 1;
      answers = [{ questionId: 'q1', optionKey: body.optionKey, label: 'SelfAnalyst', freeText: '' }];
      return {
        sessionId: 's-rich', stepIndex, totalQuestions: 2, pendingCount: 17,
        questions: [{ ...qSmall, followUps }, qLarge], answers, proposal: null
      };
    }
    return {};
  });

  await h.ctx.openKnowledge();
  button(h.root, 'ontology.banner.start').events.click();
  await flush();

  // Small batch (<=3) defaults open, shows full >140 char description, up to 4 apps, deduplicated 4 clues + moreEvidence, XSS-safe
  const q1Preview = all(h.root).find(e => e.classes.has('knowledge-q-preview'));
  assert.ok(q1Preview, 'q1 preview should exist');
  assert.equal(q1Preview.open, true, 'small batch current unanswered question should default open');
  assert.match(q1Preview.textContent, /VS Code, Chrome, Terminal, Notion/);
  assert.doesNotMatch(q1Preview.textContent, /Slack/);
  assert.match(q1Preview.textContent, /<b>safe<\/b>/);
  assert.match(q1Preview.textContent, /VS Code — OntologyClarificationService\.java/);
  assert.match(q1Preview.textContent, /Chrome — <img src=x onerror=bad\(\)>/);
  assert.match(q1Preview.textContent, /ontology\.preview\.moreEvidence:\{"count":1\}/);
  assert.match(q1Preview.textContent, /ontology\.preview\.morePlain:\{"count":1\}/);
  assert.equal(all(h.root).some(n => n.tag === 'img' || n.tag === 'b'), false);

  // Manually collapse q1 preview -> follow-up rerender preserves collapsed state
  q1Preview.open = false;
  q1Preview.events.toggle();
  const form = all(h.root).find(e => e.classes.has('knowledge-chat-form'));
  const input = all(form).find(e => e.tag === 'input');
  input.value = '这条记录具体内容是什么?';
  form.events.submit({ preventDefault() {} });
  await flush();
  const q1PreviewAfterFollowUp = all(h.root).find(e => e.classes.has('knowledge-q-preview'));
  assert.equal(q1PreviewAfterFollowUp.open, false, 'manual collapse must persist across follow-up rerender');

  // Advance to q2 (totalActivityCount=15 > 3) -> defaults collapsed and shows morePlain(14)
  all(h.root).find(e => e.classes.has('knowledge-option-btn')).events.click();
  await flush();
  const previews = all(h.root).filter(e => e.classes.has('knowledge-q-preview'));
  assert.equal(previews.length, 2);
  assert.equal(previews[1].open, false, 'large batch (>3) question should default collapsed');
  assert.match(previews[1].textContent, /ontology\.preview\.morePlain:\{"count":14\}/);
});

test('pending, deferred, and high-confidence previews render structured details with available clues only and XSS safety', async () => {
  const manyPending = Array.from({ length: 14 }, (_, i) => ({
    id: 'p-' + i,
    title: 'Pending item ' + i,
    description: i === 0 ? 'Pending detailed summary <script>p()</script>' : '',
    start: '2026-12-25T02:00:00Z',
    end: '2026-12-25T03:00:00Z',
    periodMeaning: 'summary-period-not-task-duration',
    apps: ['VS Code'],
    evidence: i === 0
      ? [
          { ref: 'wiki:p0/f1', text: 'VS Code — <img src=x>', available: true },
          { ref: 'wiki:p0/f2', text: 'Hidden unavailable clue', available: false }
        ]
      : [],
    status: 'unclassified', projectId: null, projectName: null, candidateProjectIds: [], dismissed: false, deferred: false
  }));
  const deferredItem = {
    id: 'def-1',
    title: 'Deferred item',
    description: 'Deferred detailed summary',
    start: '2026-12-26T02:00:00Z',
    end: '2026-12-26T03:00:00Z',
    periodMeaning: 'summary-period-not-task-duration',
    apps: ['Chrome'],
    evidence: [
      { ref: 'wiki:d1/f1', text: 'Chrome — Deferred clue', available: true },
      { ref: 'wiki:d1/f2', text: 'Secret unavailable', available: false }
    ],
    status: 'deferred', projectId: null, projectName: null, candidateProjectIds: [], dismissed: false, deferred: true
  };

  const h = setup(async () => sampleWorkspace({
    pendingCount: 14,
    deferredCount: 1,
    activities: [...manyPending, deferredItem]
  }));
  await h.ctx.openKnowledge();

  const introCard = all(h.root).find(e => e.classes.has('knowledge-organizer-intro'));
  const pendingPreview = all(introCard).find(e => e.classes.has('knowledge-pending-preview'));
  assert.ok(pendingPreview);
  assert.match(pendingPreview.textContent, /Pending detailed summary <script>p\(\)<\/script>/);
  assert.match(pendingPreview.textContent, /VS Code — <img src=x>/);
  assert.doesNotMatch(pendingPreview.textContent, /Hidden unavailable clue/);
  assert.match(pendingPreview.textContent, /ontology\.preview\.morePlain:\{"count":2\}/);

  const deferredCard = all(h.root).find(e => e.classes.has('knowledge-deferred-card'));
  assert.ok(deferredCard);
  assert.match(deferredCard.textContent, /Deferred detailed summary/);
  assert.match(deferredCard.textContent, /Chrome — Deferred clue/);
  assert.doesNotMatch(deferredCard.textContent, /Secret unavailable/);
  assert.equal(all(h.root).some(n => n.tag === 'script' || n.tag === 'img'), false);
});

test('header period help defaults collapsed, toggles cleanly with omitted count, and standalone high-confidence fallback renders when pending is zero', async () => {
  const h = setup(async () => sampleWorkspace({
    pendingCount: 0,
    highConfidenceInferredCount: 2,
    coverage: { wiki: 'current', memory: 'current', coarseEntriesOmitted: 3 }
  }));
  await h.ctx.openKnowledge();

  // No blocking <details class="knowledge-period-help"> above workspace
  assert.equal(all(h.root).some(e => e.classes.has('knowledge-period-help')), false);

  // Period help button sits in header controls beside rules button
  const controls = all(h.root).find(e => e.classes.has('knowledge-controls'));
  const helpBtn = all(controls).find(e => e.classes.has('knowledge-help-toggle'));
  const rulesBtn = all(controls).find(e => e.classes.has('knowledge-rules-toggle'));
  assert.ok(helpBtn && rulesBtn, 'period help and rules buttons should sit together in header controls');

  const helpPanel = all(h.root).find(e => e.classes.has('knowledge-help-panel'));
  assert.equal(helpPanel.hidden, true);
  assert.equal(helpBtn.getAttribute('aria-expanded'), 'false');

  // Clicking expands period help with note and coarseOmitted count
  helpBtn.events.click();
  assert.equal(helpPanel.hidden, false);
  assert.equal(helpBtn.getAttribute('aria-expanded'), 'true');
  assert.match(helpPanel.textContent, /ontology\.periodNote/);
  assert.match(helpPanel.textContent, /ontology\.coarseOmitted:\{"count":3\}/);

  // Clicking again collapses
  helpBtn.events.click();
  assert.equal(helpPanel.hidden, true);
  assert.equal(helpBtn.getAttribute('aria-expanded'), 'false');

  // Standalone fallback card renders when pendingCount === 0 && highConfidenceInferredCount > 0
  const standaloneCard = all(h.root).find(e => e.classes.has('knowledge-inferred-card'));
  assert.ok(standaloneCard, 'standalone high-confidence fallback card should render');
  assert.match(standaloneCard.textContent, /ontology\.inferred\.title:\{"count":2\}/);
});

test('all knowledge i18n keys exist in both zh and en catalogs', () => {
  const dynamic = [
    'status.current', 'status.unavailable', 'status.truncated',
    'clarify.llmUnavailable', 'clarify.budgetExceeded', 'clarify.invalidModelOutput', 'clarify.conflict',
    'clarify.timeout', 'clarify.requestFailed', 'clarify.noPreferences'
  ];
  const keys = [...source.matchAll(/"(ontology\.[\w.]+)"/g)].map(m => m[1]).filter(k => !k.endsWith('.')).concat(dynamic.map(k => 'ontology.' + k));
  for (const lang of ['en', 'zh']) {
    const catalog = JSON.parse(fs.readFileSync(new URL(`../../main/resources/desktop-ui/locales/${lang}.json`, import.meta.url), 'utf8'));
    for (const key of keys) assert.equal(typeof catalog[key], 'string', `${lang}.json missing ${key}`);
  }
});
