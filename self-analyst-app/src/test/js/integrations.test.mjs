import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import { webcrypto } from 'node:crypto';

const base = new URL('../../main/resources/desktop-ui/', import.meta.url);
const source = fs.readFileSync(new URL('integrations.js', base), 'utf8');
const ui = fs.readFileSync(new URL('ui.js', base), 'utf8');
const plain = v => JSON.parse(JSON.stringify(v));
const deferred = () => { let resolve, reject; const promise = new Promise((ok, fail) => { resolve = ok; reject = fail; }); return { promise, resolve, reject }; };
function snapshot() {
  return { config: { schemaVersion: 1, revision: 4, mcpServers: [], toolApprovals: [], mailAccounts: [
    { id: 'mail-one', provider: 'qq', email: 'test@qq.com', displayName: 'Test', folderScope: 'all', allowedFolders: [], bodyAccess: false,
      enabled: false, credentialRef: 'session:00000000-0000-0000-0000-000000000000', storageMode: 'session', disclosureVersion: 0 }
  ] }, statuses: { 'mail-one': { state: 'disabled', credentialConfigured: false } }, persistentCredentialsSupported: false, modelTarget: 'https://model.example/v1' };
}
function setup(handler) {
  const calls = [];
  const context = vm.createContext({ AbortController, crypto: webcrypto, t: key => key });
  vm.runInContext(source, context);
  const request = (...args) => { calls.push(args); return handler?.(...args) ?? Promise.resolve(snapshot()); };
  return { model: context.createIntegrationsModel(request, () => {}), context, calls, request };
}

test('local load is side-effect free; new mail and MCP metadata starts disabled with strict fields', async () => {
  const h = setup(); await h.model.load();
  assert.deepEqual(h.calls.map(c => [c[0], c[1]]), [['', 'GET']]);
  h.model.add('mcp'); const mcp = plain(h.model.entry());
  assert.equal(mcp.transport, 'streamable-http'); assert.equal(mcp.authType, 'anonymous'); assert.equal(mcp.enabled, false);
  assert.equal(mcp.credentialRef, null); assert.equal(mcp.budget.maxTools, 64);
  h.model.add('mail'); assert.equal(h.model.entry().disclosureVersion, 0); assert.equal(h.model.entry().enabled, false);
  assert.equal(h.model.entry().folderScope, 'all'); assert.equal(h.model.entry().bodyAccess, false);
  assert.deepEqual(plain(h.model.entry().allowedFolders), []);
  assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1);
});

test('Parallel Search preset prefills only disabled connection metadata and performs no network action', async () => {
  const h = setup(); await h.model.load();
  assert.equal(h.model.snapshot.legacyWebsearch, undefined);
  h.model.add('mcp', 'parallel');
  const draft = h.model.entry();
  assert.equal(draft.name, 'Parallel Search');
  assert.equal(draft.endpoint, 'https://search.parallel.ai/mcp');
  assert.equal(draft.authType, 'bearer');
  assert.equal(draft.enabled, false);
  assert.equal(draft.credentialRef, null);
  assert.deepEqual(h.calls.map(call => [call[0], call[1]]), [['', 'GET']]);
});

test('saving sends revision and metadata only; duplicate save and edits are locked', async () => {
  const pending = deferred(); const h = setup((path, method) => method === 'PUT' ? pending.promise : undefined);
  await h.model.load(); h.model.select('mail', 'mail-one'); h.model.change('displayName', 'Changed'); h.model.setSecret('SYNTHETIC-CODE');
  const saved = h.model.save(); await h.model.save(); h.model.change('displayName', 'Too late');
  assert.equal(h.calls.filter(c => c[1] === 'PUT').length, 1);
  const body = h.calls.at(-1)[2]; assert.equal(body.expectedRevision, 4); assert.equal(body.config.mailAccounts[0].displayName, 'Changed');
  assert.equal(body.config.mailAccounts[0].folderScope, 'all');
  assert.doesNotMatch(JSON.stringify(body), /SYNTHETIC-CODE|statuses|persistentCredentialsSupported/);
  const result = snapshot(); result.config = plain(body.config); result.config.revision = 5; pending.resolve(result); await saved;
  assert.equal(h.model.snapshot.config.revision, 5); assert.equal(h.model.metadataDirty(), false);
});

test('revision conflicts preserve draft and suppress raw error/secret content', async () => {
  const h = setup((path, method) => method === 'PUT' ? Promise.reject({ code: 'revision_conflict', message: '<img> SYNTHETIC-CODE' }) : undefined);
  await h.model.load(); h.model.select('mail', 'mail-one'); h.model.change('displayName', 'Draft'); await h.model.save();
  assert.equal(h.model.entry().displayName, 'Draft'); assert.equal(h.model.dirty(), true);
  assert.equal(h.model.error, 'integrations.error.conflict'); assert.equal(h.model.busy, '');
});

test('mail hidden authorization and storage fields cannot be edited; body remains independently opt-in', async () => {
  const h = setup(); await h.model.load(); h.model.select('mail', 'mail-one');
  h.model.change('enabled', true); h.model.change('disclosureVersion', 1); h.model.change('persist', true); h.model.setPersist(true);
  await h.model.save(); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); assert.equal(h.model.metadataDirty(), false);
  assert.equal(h.model.entry().enabled, false); assert.equal(h.model.entry().disclosureVersion, 0); assert.equal(h.model.persist, false);
  assert.equal(h.model.entry().bodyAccess, false); h.model.change('bodyAccess', true); await h.model.save();
  assert.equal(h.calls.at(-1)[1], 'PUT'); assert.equal(h.calls.at(-1)[2].config.mailAccounts[0].disclosureVersion, 0);
});

test('MCP credential remains write-only, session-only on unsupported vault, and cleared even on failure', async () => {
  const pending = deferred(); const h = setup(path => path === '/credential' ? pending.promise : Promise.resolve(mcpSnapshot()));
  await h.model.load(); h.model.select('mcp', 'mcp-one'); h.model.setSecret('SYNTHETIC-CODE'); h.model.setPersist(true);
  const saved = h.model.action('credential'); assert.equal(h.model.secret, ''); assert.equal(h.model.persist, false);
  assert.equal(h.calls.at(-1)[2].persist, false); assert.equal(h.calls.at(-1)[2].secret, 'SYNTHETIC-CODE');
  await h.model.action('credential'); assert.equal(h.calls.filter(c => c[0] === '/credential').length, 1);
  pending.reject({ code: 'authentication_failed' }); await saved;
  assert.equal(h.model.secret, ''); assert.equal(h.calls.at(-1)[2].secret, undefined);
  assert.equal(h.model.error, 'integrations.error.authentication');
});

test('account edits clear secret input but leave metadata-owned refs for server validation; cancel, selection and destroy clear secrets', async () => {
  const h = setup(); await h.model.load(); h.model.select('mail', 'mail-one'); h.model.setSecret('synthetic');
  h.model.change('email', 'other@qq.com'); assert.equal(h.model.secret, '');
  assert.equal(h.model.entry().credentialRef, snapshot().config.mailAccounts[0].credentialRef);
  h.model.setSecret('synthetic'); h.model.cancel(); assert.equal(h.model.secret, '');
  h.model.setSecret('synthetic'); h.model.select('mail', 'mail-one'); assert.equal(h.model.secret, '');
  h.model.setSecret('synthetic'); h.model.destroy(); assert.equal(h.model.secret, ''); assert.equal(h.model.draft, null);
});

test('cancel and close abort tests; late results never update a newer selection', async () => {
  for (const action of ['cancel', 'destroy']) {
    const pending = deferred(); const h = setup(path => path === '/test' ? pending.promise : undefined);
    await h.model.load(); h.model.select('mail', 'mail-one'); const tested = h.model.action('test');
    const signal = h.calls.at(-1)[3]; h.model[action](); assert.equal(signal.aborted, true);
    pending.resolve({ ok: true }); await tested; assert.equal(h.model.diagnostic, null); assert.equal(h.model.notice, '');
  }
});

test('late loads cannot restore a closed draft; runtime refresh does not overwrite unsaved fields', async () => {
  const pending = deferred(); let delayed = false;
  const h = setup(() => delayed ? pending.promise : undefined); await h.model.load(); h.model.select('mail', 'mail-one');
  h.model.change('displayName', 'Keep this'); delayed = true; const refresh = h.model.refresh();
  const live = snapshot(); live.config.revision = 7; live.statuses = { 'mail-one': { state: 'ready', credentialConfigured: true } };
  pending.resolve(live); await refresh;
  assert.equal(h.model.entry().displayName, 'Keep this'); assert.equal(h.model.snapshot.config.revision, 4);
  assert.equal(h.model.snapshot.statuses['mail-one'].state, 'ready');
  const closed = deferred(); const other = setup(() => closed.promise); const loading = other.model.load(); other.model.destroy();
  closed.resolve(snapshot()); await loading; assert.equal(other.model.snapshot, null);
});

test('metadata edits invalidate old status replies and require save before network diagnostics', async () => {
  const pending = deferred(); let delayed = false; const h = setup(() => delayed ? pending.promise : undefined);
  await h.model.load(); h.model.select('mail', 'mail-one'); delayed = true; const refresh = h.model.refresh();
  h.model.change('displayName', 'Draft'); await h.model.action('test'); await h.model.action('discover');
  assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2); pending.resolve(snapshot()); await refresh; assert.equal(h.model.entry().displayName, 'Draft');
});

test('connections mounts MCP management in Settings modal once and blocks loss of dirty or busy edits', async () => {
  let approved = false, destroyed = 0, mounts = 0, llmMounts = 0, busy = false, dirty = true;
  const classList = { add() {}, remove() {}, toggle() {} };
  const tab = { classList };
  const state = { tab: 'agent', configOpen: false, configSaving: false, configDirty: false,
    dom: { tabs: [], tabAgent: tab, tabChat: tab, tabFiles: tab,
      configModal: { dataset: {}, classList }, configGrid: { classList, innerHTML: '' } } };
  const context = vm.createContext({ state, document: { getElementById: () => null },
    window: { confirm: () => approved }, t: key => key,
    mountLlmSettings: () => { llmMounts++; return { dirty: () => false, destroy() {} }; },
    mountMcpManagement: () => { mounts++; return { dirty: () => dirty, saving: () => busy, destroy: () => destroyed++ }; } });
  vm.runInContext(ui, context); await context.openConfigModal(); assert.equal(llmMounts, 1); assert.equal(mounts, 0);
  state.configDirty = true;
  await context.switchConfigView('integrations'); assert.equal(mounts, 0); assert.equal(state.configOpen, true); assert.equal(state.configView, 'llm');
  approved = true;
  await context.switchConfigView('integrations'); assert.equal(mounts, 1); assert.equal(state.configOpen, true); assert.equal(state.configView, 'integrations');
  await context.switchConfigView('integrations'); assert.equal(mounts, 1);
  context.switchTab('mcp'); assert.equal(state.tab, 'agent');
  approved = false; await context.switchConfigView('llm'); assert.equal(destroyed, 0); assert.equal(state.configView, 'integrations');
  approved = true; busy = true; await context.switchConfigView('llm'); assert.equal(destroyed, 0);
  context.closeConfigModal(); assert.equal(destroyed, 0); assert.equal(state.configOpen, true);
  busy = false; approved = false; context.closeConfigModal(); assert.equal(destroyed, 0); assert.equal(state.configOpen, true);
  approved = true; context.closeConfigModal(); assert.equal(destroyed, 1); assert.equal(state.configOpen, false);
  await context.openConfigModal(); assert.equal(state.configView, 'llm'); assert.equal(llmMounts, 2);
  dirty = false; await context.switchConfigView('integrations'); assert.equal(mounts, 2); assert.equal(state.configOpen, true);
  await context.switchConfigView('llm'); assert.equal(destroyed, 2); assert.equal(state.configView, 'llm');
});

test('new views never use HTML injection or browser persistence; catalogs cover literal keys and mobile layout', () => {
  const approvals = fs.readFileSync(new URL('integration-approvals.js', base), 'utf8');
  assert.doesNotMatch(source + approvals, /innerHTML|outerHTML|insertAdjacentHTML|localStorage|sessionStorage/);
  assert.match(source, /\.textContent\s*=/);
  const en = JSON.parse(fs.readFileSync(new URL('locales/en.json', base)));
  for (const m of (source + approvals).matchAll(/t\("(integrations\.[^"]+)"\)/g)) assert.ok(en[m[1]], m[1]);
  const html = fs.readFileSync(new URL('index.html', base), 'utf8');
  assert.ok(html.indexOf('id="integration-chat-approvals"') < html.indexOf('id="chat-thread"'));
  assert.match(html, /integrations\.css/); assert.match(fs.readFileSync(new URL('integrations.css', base), 'utf8'), /max-width: 600px/);
});

test('legacy source is read-only in metadata but supports discovery and version-bound tool approval', async () => {
  const h = setup(path => path === '/discover' ? Promise.resolve({ tools: [{ name: '<img>', digest: 'd'.repeat(64), inputSchema: {} }] }) : undefined);
  await h.model.load(); h.model.select('legacy', 'legacy-websearch'); h.model.change('endpoint', 'https://other.example/mcp');
  assert.equal(h.model.metadataDirty(), false); await h.model.action('disconnect'); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1);
  await h.model.action('discover'); assert.deepEqual(plain(h.calls.at(-1)[2]), { serverId: 'legacy-websearch' });
  assert.equal(h.model.tools[0].name, '<img>'); await h.model.action('tools/approve', h.model.tools[0]);
  const call = h.calls.find(c => c[0] === '/tools/approve');
  assert.deepEqual(plain(call[2]), { serverId: 'legacy-websearch', toolName: '<img>', digest: 'd'.repeat(64), expectedRevision: 4 });
});

test('revocation only removes the selected tool approval and needs an explicit metadata save', async () => {
  const data = snapshot(); data.config.toolApprovals = [
    { sourceId: 'legacy-websearch', toolName: 'one', definitionDigest: 'a'.repeat(64), approvedRevision: 4 },
    { sourceId: 'legacy-websearch', toolName: 'two', definitionDigest: 'b'.repeat(64), approvedRevision: 4 }
  ];
  const h = setup(() => Promise.resolve(data)); await h.model.load(); h.model.select('legacy', 'legacy-websearch');
  h.model.revoke({ name: 'one' }); assert.deepEqual(plain(h.model.draft.toolApprovals.map(v => v.toolName)), ['two']);
  assert.equal(h.model.metadataDirty(), true); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); await h.model.save();
  assert.equal(h.calls.at(-1)[1], 'PUT'); assert.deepEqual(plain(h.calls.at(-1)[2].config.toolApprovals.map(v => v.toolName)), ['two']);
});

test('optional mailbox display name defaults to email without adding a required onboarding field', async () => {
  const h = setup(); await h.model.load(); h.model.add('mail'); h.model.change('email', 'synthetic@qq.com'); await h.model.save();
  assert.equal(h.calls.at(-1)[2].config.mailAccounts.at(-1).displayName, 'synthetic@qq.com');
});

test('controller snapshot response means a successful test and serves the discovered status catalog', async () => {
  const data = snapshot(); data.statuses['mail-one'] = { state: 'tested', credentialConfigured: true, tools: [] };
  const h = setup(() => Promise.resolve(data)); await h.model.load(); h.model.select('mail', 'mail-one');
  await h.model.action('test'); assert.equal(h.model.diagnostic.ok, true); assert.equal(h.model.notice, 'tested');
  assert.equal(h.model.snapshot.statuses['mail-one'].state, 'tested');
});

test('integration API accepts categorized error codes without exposing raw response details', async () => {
  const apiSource = fs.readFileSync(new URL('api.js', base), 'utf8');
  const context = vm.createContext({ window: { location: { origin: 'http://localhost:5700' } },
    fetch: () => Promise.resolve({ ok: false, status: 403, json: () => Promise.resolve({ error: 'integration_authorization_required', detail: 'SYNTHETIC SECRET' }) }) });
  vm.runInContext(apiSource, context);
  await assert.rejects(context.api.integrations('/test', 'POST', { kind: 'mail', id: 'mail-one' }), error => {
    assert.equal(error.code, 'integration_authorization_required'); assert.equal(error.message, 'Integration request failed');
    assert.equal(error.body, undefined); return true;
  });
});

test('committed disconnect reports a pending operating-system credential cleanup instead of false success', async () => {
  const result = snapshot(); result.credentialCleanupPending = true;
  const h = setup(path => path === '/disconnect' ? Promise.resolve(result) : undefined);
  await h.model.load(); h.model.select('mail', 'mail-one'); await h.model.action('disconnect');
  assert.equal(h.model.notice, 'cleanupPending'); assert.equal(h.model.snapshot.credentialCleanupPending, true);
});


test('provider errors keep distinct safe localized diagnoses', () => {
  const { context } = setup();
  for (const [code, category] of Object.entries({ tls_failure: 'tls', provider_restricted: 'unsafeLogin', authentication_required: 'authentication' }))
    assert.equal(context.integrationErrorText({ code, message: 'SYNTHETIC-SECRET' }), `integrations.error.${category}`);
});

test('snapshots without explicit mailbox scope are rejected instead of migrated', async () => {
  const original = snapshot(); delete original.config.mailAccounts[0].folderScope;
  const h = setup(() => Promise.resolve(original)); await h.model.load();
  assert.equal(h.model.snapshot, null); assert.equal(h.model.draft, null);
  assert.equal(h.model.error, 'integrations.error.unavailable');
});

test('specified folder snapshots are rejected, not migrated or silently widened', async () => {
  const original = snapshot(); original.config.mailAccounts[0].folderScope = 'selected';
  const h = setup(() => Promise.resolve(original)); await h.model.load();
  assert.equal(h.model.snapshot, null); assert.equal(h.model.draft, null);
  assert.equal(h.calls.length, 1); assert.equal(h.model.error, 'integrations.error.mailScopeUnsupported');
});

test('mail scope is fixed all and cannot be edited through the settings model', async () => {
  const h = setup(); await h.model.load(); h.model.select('mail', 'mail-one');
  h.model.change('folderScope', 'selected'); h.model.change('allowedFolders', ['INBOX']);
  assert.equal(h.model.entry().folderScope, 'all');
  assert.deepEqual(plain(h.model.entry().allowedFolders), []);
  assert.equal(h.model.metadataDirty(), false);
});

test('busy save locks folder edits and duplicate actions; late saves cannot restore a destroyed view', async () => {
  const pending = deferred(); const h = setup((path, method) => method === 'PUT' ? pending.promise : undefined);
  await h.model.load(); h.model.select('mail', 'mail-one'); h.model.change('displayName', 'Changed');
  const saving = h.model.save(); h.model.change('folderScope', 'selected'); h.model.change('allowedFolders', []);
  h.model.cancel(); await h.model.load(); await h.model.save(); await h.model.action('test');
  assert.equal(h.model.busy, 'save'); assert.equal(h.model.entry().folderScope, 'all');
  assert.deepEqual(plain(h.model.entry().allowedFolders), []);
  assert.deepEqual(h.calls.map(call => call[1]), ['GET', 'PUT']);
  const saved = snapshot(); saved.config = plain(h.calls.at(-1)[2].config); h.model.destroy();
  pending.resolve(saved); await saving; assert.equal(h.model.draft, null); assert.equal(h.model.snapshot, null);
});

test('late refresh and cancelled diagnostic replies cannot undo a newer draft', async () => {
  const pending = deferred(); let delayed = false;
  const h = setup(() => delayed ? pending.promise : undefined);
  await h.model.load(); h.model.select('mail', 'mail-one'); delayed = true;
  const refresh = h.model.refresh(); h.model.change('displayName', 'Draft'); pending.resolve(snapshot()); await refresh;
  assert.equal(h.model.entry().folderScope, 'all'); assert.equal(h.model.dirty(), true);
  const tested = deferred(); const other = setup(path => path === '/test' ? tested.promise : undefined);
  await other.model.load(); other.model.select('mail', 'mail-one'); const testing = other.model.action('test');
  other.model.cancel(); other.model.change('folderScope', 'all'); tested.resolve(snapshot()); await testing;
  assert.equal(other.model.entry().folderScope, 'all'); assert.equal(other.model.diagnostic, null);
  assert.equal(other.model.notice, ''); assert.equal(other.model.busy, '');
});

function dom() {
  const document = { activeElement: null };
  class Element {
    constructor(tag) {
      this.tagName = tag.toUpperCase(); this.children = []; this.attributes = {}; this.events = {};
      this.classList = {add: () => {}};
      this.type = this.tagName === 'INPUT' ? 'text' : ''; this.value = ''; this.disabled = false; this.checked = false; this.textContent = '';
    }
    appendChild(child) { this.children.push(child); child.parentElement = this; return child; }
    replaceChildren(...children) { this.children = children; }
    setAttribute(key, value) { this.attributes[key] = value; }
    getAttribute(key) { return this.attributes[key] ?? null; }
    addEventListener(key, handler) { this.events[key] = handler; }
    querySelectorAll(selector) {
      const matches = child => selector.startsWith('#') ? child.id === selector.slice(1) : child.tagName === selector.toUpperCase();
      return this.children.flatMap(child => [...(matches(child) ? [child] : []), ...child.querySelectorAll(selector)]);
    }
    querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
    focus() { document.activeElement = this; }
    fire(type) { if (!this.disabled) this.events[type]?.({ target: this }); }
  }
  document.createElement = tag => new Element(tag);
  return { document, Element };
}
const tick = async () => { for (let i = 0; i < 8; i++) await Promise.resolve(); };
const allText = node => node.textContent + node.children.map(allText).join('');
async function setupView(handler, locale) {
  const fake = dom(); const root = new fake.Element('section'); const h = setup(handler);
  h.context.createIntegrationToolsDialog = () => ({open(){},close(){},update(){},destroy(){}});
  h.context.document = fake.document; h.context.api = { integrations: h.request };
  h.approveDiscard = false; h.confirmations = 0; h.reviews = [];
  h.context.window = { confirm: review => { h.confirmations++; h.reviews.push(review); return h.approveDiscard; } };
  if (locale) h.context.t = key => locale[key] || key;
  const create = h.context.createIntegrationsModel;
  h.context.createIntegrationsModel = (...args) => { h.model = create(...args); return h.model; };
  h.view = h.context.mountIntegrations(root); await tick();
  h.root = root; h.document = fake.document;
  h.field = name => root.querySelector(`#integration-${name}`);
  h.button = label => root.querySelectorAll('button').find(button => button.textContent === label);
  h.change = (name, value) => {
    const control = h.field(name);
    if (control.type === 'checkbox') control.checked = value; else control.value = value;
    control.fire(control.type === 'checkbox' || control.tagName === 'SELECT' ? 'change' : 'input');
  };
  return h;
}

test('only fixed mailbox providers are selectable and Gmail/126 use official credential instructions', async () => {
  for (const language of ['en', 'zh']) {
    const locale = JSON.parse(fs.readFileSync(new URL(`locales/${language}.json`, base)));
    const icon = await setupView(() => Promise.resolve(snapshot()), locale);
    icon.button('Test').fire('click');
    assert.deepEqual(icon.field('provider').children.map(option => option.value), ['qq', '163', '126', 'gmail']);
    icon.change('secret', 'synthetic-only');
    icon.change('provider', 'gmail');
    assert.equal(icon.field('secret').value, '');
    assert.equal(icon.root.querySelector('#integration-provider-help').href, 'https://support.google.com/accounts/answer/185833');
    assert.equal(icon.root.querySelector('#integration-provider-hint').textContent, locale['integrations.gmailHint']);
    assert.equal(icon.field('secret').getAttribute('aria-describedby'), 'integration-provider-hint');
    icon.change('provider', '126');
    assert.match(icon.root.querySelector('#integration-provider-help').href, /^https:\/\/help\.mail\.126\.com\//);
    assert.equal(icon.root.querySelector('#integration-provider-hint').textContent, locale['integrations.netease126Hint']);
    icon.change('provider', 'workspace');
    assert.equal(icon.model.entry().provider, '126');
    assert.deepEqual(icon.calls.map(call => [call[0], call[1]]), [['', 'GET']]);
  }
});

test('Gmail and 126 snapshots are accepted without changing connection state or triggering provider calls', async () => {
  for (const provider of ['126', 'gmail']) {
    const result = snapshot();
    Object.assign(result.config.mailAccounts[0], { provider, email: `synthetic@${provider}.com` });
    const h = setup(() => Promise.resolve(result));
    await h.model.load();
    assert.equal(h.model.snapshot.config.mailAccounts[0].provider, provider);
    assert.equal(h.model.snapshot.config.mailAccounts[0].enabled, false);
    assert.deepEqual(h.calls.map(call => [call[0], call[1]]), [['', 'GET']]);
  }
});

test('localized all-folder settings preserve body, model and retention disclosures', async () => {
  for (const lang of ['zh', 'en']) {
    const locale = JSON.parse(fs.readFileSync(new URL(`locales/${lang}.json`, base)));
    const h = await setupView(() => Promise.resolve(snapshot()), locale); h.button('Test').fire('click');
    for (const key of ['integrations.mailAllFolders', 'integrations.bodyAccess', 'integrations.mailRetention', 'integrations.mailDisclosure'])
      assert.ok(allText(h.root).includes(locale[key]));
    assert.equal(h.field('bodyAccess').checked, false); assert.equal(h.field('folderScope'), null);
    h.change('bodyAccess', true); assert.equal(h.model.entry().bodyAccess, true);
    assert.equal(h.model.entry().folderScope, 'all'); h.view.destroy();
  }
});

function activationSnapshot({ stored = false, enabled = false, supported = true } = {}) {
  const data = snapshot(); data.persistentCredentialsSupported = supported;
  Object.assign(data.config.mailAccounts[0], { folderScope: 'all', enabled, disclosureVersion: enabled ? 1 : 0,
    credentialRef: stored ? 'windows:00000000-0000-0000-0000-000000000000' : null, storageMode: stored ? 'windows' : 'session' });
  data.statuses['mail-one'] = { state: 'not_connected', credentialConfigured: stored };
  return data;
}
function mcpSnapshot(supported = false) {
  const data = snapshot(); data.persistentCredentialsSupported = supported;
  data.config.mcpServers = [{ id: 'mcp-one', name: 'MCP', endpoint: 'https://mcp.example/api', authType: 'bearer', enabled: false,
    transport: 'streamable-http', credentialRef: null, storageMode: 'session', budget: {} }];
  data.statuses['mcp-one'] = { state: 'disabled', credentialConfigured: false };
  return data;
}

test('SSE shares network settings; transport and local argv changes reset active credentials', async () => {
  const before = mcpSnapshot(); before.config.mcpServers[0].enabled = true;
  before.config.mcpServers[0].credentialRef = 'session:00000000-0000-0000-0000-000000000000';
  const h = setup(() => Promise.resolve(before)); await h.model.load(); h.model.select('mcp', 'mcp-one');
  h.model.setSecret('UNSAVED_CODE'); h.model.change('transport', 'sse');
  assert.equal(h.model.entry().endpoint, 'https://mcp.example/api');
  assert.equal(h.model.entry().enabled, false); assert.equal(h.model.entry().credentialRef, null); assert.equal(h.model.secret, '');
  h.model.change('transport', 'arbitrary'); assert.equal(h.model.entry().transport, 'sse');
  h.model.change('transport', 'stdio');
  assert.equal(h.model.entry().endpoint, ''); assert.equal(h.model.entry().authType, 'anonymous');
  h.model.change('authType', 'bearer'); h.model.setSecret('MUST_NOT_STORE'); h.model.setPersist(true);
  assert.equal(h.model.entry().authType, 'anonymous'); assert.equal(h.model.secret, ''); assert.equal(h.model.persist, false);
  h.model.change('transport', 'streamable-http');
  assert.equal(h.model.entry().endpoint, ''); assert.equal(h.model.entry().enabled, false);
});

test('stdio must be saved disabled before enable, and exact managed review gates every new launch grant', async () => {
  let before = mcpSnapshot(), revision = before.config.revision;
  const command = JSON.stringify(['/synthetic/mcp', '--name', 'literal value', 'safe\u202edirection']);
  const h = setup((path, method, body) => {
    if (method === 'PUT') {
      before = structuredClone(before); before.config = plain(body.config); before.config.revision = ++revision;
    }
    return Promise.resolve(before);
  });
  h.context.t = (key, params) => params ? key + '\n' + params.command : key;
  await h.model.load(); h.model.select('mcp', 'mcp-one');
  h.model.change('transport', 'stdio'); h.model.change('endpoint', '["relative-command"]'); await h.model.save();
  assert.equal(h.model.error, 'integrations.error.stdioCommand'); assert.equal(h.calls.length, 1);
  h.model.change('endpoint', command); h.model.change('enabled', true); assert.equal(h.model.entry().enabled, false);
  await h.model.save(); assert.equal(h.calls.length, 2);
  assert.equal(h.calls[1][2].config.mcpServers[0].endpoint, command);
  assert.equal(h.calls[1][2].config.mcpServers[0].enabled, false);
  await h.model.action('test'); await h.model.action('discover'); assert.equal(h.calls.length, 2);
  h.model.change('enabled', true); await h.model.save(); assert.equal(h.calls.length, 2);
  let review;
  await h.model.save(value => { review = value; return false; }); assert.equal(h.calls.length, 2);
  assert.deepEqual(JSON.parse(review.slice(review.indexOf('['))), JSON.parse(command));
  assert.ok(review.includes('\\u202e'));
  await h.model.save(() => true); assert.equal(h.calls.length, 3);
  assert.equal(h.calls[2][2].config.mcpServers[0].enabled, true);
  h.model.change('endpoint', JSON.stringify(['/another/synthetic', 'safe']));
  assert.equal(h.model.entry().enabled, false); h.model.change('enabled', true);
  assert.equal(h.model.entry().enabled, false);
  await h.model.save(); assert.equal(h.calls.length, 4);
  assert.equal(h.calls[3][2].config.mcpServers[0].enabled, false);
});

test('enabled stdio never launches from loading or selection: testing and discovery require exact-command confirmation', async () => {
  const data = mcpSnapshot();
  const argv = ['/synthetic/mcp', '--project', 'literal argument'];
  Object.assign(data.config.mcpServers[0], { transport: 'stdio', endpoint: JSON.stringify(argv), authType: 'anonymous', enabled: true });
  const h = setup(path => Promise.resolve(path === '/test' ? { ok: true } : path === '/discover' ? { tools: [] } : data));
  h.context.t = (key, params) => params ? key + '\n' + params.command : key;
  await h.model.load(); h.model.select('mcp', 'mcp-one');
  await h.model.action('test'); await h.model.action('discover', undefined, () => false);
  assert.deepEqual(h.calls.map(call => [call[0], call[1]]), [['', 'GET']]);
  let review;
  await h.model.action('test', undefined, content => { review = content; return true; });
  assert.match(review, /^integrations.confirmStdioLaunch/);
  assert.deepEqual(JSON.parse(review.slice(review.indexOf('['))), argv);
  assert.equal(h.calls.at(-1)[0], '/test');
  await h.model.action('discover', undefined, () => true);
  assert.equal(h.calls.at(-1)[0], '/discover');
});

test('local executable editor hides network credential fields and gates enable in unmanaged browser', async () => {
  const data = mcpSnapshot();
  Object.assign(data.config.mcpServers[0], { transport: 'stdio', endpoint: JSON.stringify(['/synthetic/mcp']), authType: 'anonymous' });
  const h = await setupView(() => Promise.resolve(data)); h.button('MCP').fire('click');
  assert.equal(h.field('transport').value, 'stdio');
  assert.equal(h.field('stdioCommand').parentElement.hidden, false);
  assert.equal(h.field('endpoint').parentElement.hidden, true);
  assert.equal(h.field('secret').parentElement.hidden, true);
  assert.equal(h.field('enabled').disabled, true);
  assert.equal(h.button('integrations.action.test').disabled, true);
  assert.equal(h.button('integrations.action.discover').disabled, true);
  h.change('transport', 'sse');
  assert.equal(h.field('stdioCommand').parentElement.hidden, true);
  assert.equal(h.field('endpoint').parentElement.hidden, false);
  assert.equal(h.field('enabled').disabled, true);
  assert.match(allText(h.root), /integrations.sseSaveFirst/);
});

test('managed desktop test button shows runtime warning and does not launch after dismissal', async () => {
  const before = mcpSnapshot();
  Object.assign(before.config.mcpServers[0], { transport: 'stdio', endpoint: JSON.stringify(['/synthetic/mcp']), authType: 'anonymous', enabled: true });
  const h = await setupView(path => Promise.resolve(path === '/test' ? {ok: true} : before));
  h.context.window.__SELF_ANALYST_DESKTOP__ = true;
  h.button('MCP').fire('click');
  assert.match(allText(h.root), /integrations.stdioStartExplicitly/);
  h.button('integrations.action.test').fire('click');
  assert.equal(h.confirmations, 1); assert.equal(h.calls.filter(call => call[0] === '/test').length, 0);
  h.approveDiscard = true; h.button('integrations.action.test').fire('click'); await tick();
  assert.equal(h.confirmations, 2); assert.equal(h.calls.filter(call => call[0] === '/test').length, 1);
});

test('mail activation sends the confirmed revision and model target only to the dedicated endpoint and clears its code', async () => {
  const before = activationSnapshot(); const pending = deferred(); let submitted;
  const h = setup((path, method, body) => {
    if (path === '/mail/activate') { submitted = plain(body); return pending.promise; }
    return Promise.resolve(plain(before));
  });
  await h.model.load(); h.model.select('mail', 'mail-one'); h.model.setSecret('SYNTHETIC-AUTH-CODE');
  let review; const saving = h.model.activateMail(value => { review = value; return true; });
  assert.deepEqual(submitted, { id: 'mail-one', expectedRevision: 4, disclosureVersion: 1,
    modelTarget: before.modelTarget, secret: 'SYNTHETIC-AUTH-CODE' });
  assert.equal(h.model.secret, ''); assert.equal(h.model.persist, false); assert.equal(h.model.busy, 'mail/activate');
  assert.ok(review.includes(before.modelTarget)); assert.ok(review.includes('test@qq.com')); assert.doesNotMatch(review, /SYNTHETIC/);
  await h.model.activateMail(() => { assert.fail('second confirmation while busy'); });
  h.model.change('bodyAccess', true); h.model.select('legacy', 'legacy-websearch'); h.model.cancel(); await h.model.refresh();
  assert.equal(h.model.entry().bodyAccess, false); assert.equal(h.model.selected.id, 'mail-one'); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
  const after = activationSnapshot({ stored: true, enabled: true }); after.config.revision = 5;
  pending.resolve(after); await saving;
  assert.equal(h.model.notice, 'mailActivated'); assert.equal(h.model.entry().enabled, true); assert.equal(h.model.entry().storageMode, 'windows');
  assert.equal(h.model.diagnostic, null); assert.equal(h.model.busy, ''); assert.equal(h.calls[1][2].secret, undefined);
  assert.deepEqual(h.calls.map(call => [call[0], call[1]]), [['', 'GET'], ['/mail/activate', 'POST']]);
});

test('cancelled or missing activation confirmation sends nothing and clears secret input', async () => {
  for (const confirm of [undefined, () => false, () => { throw Error('dialog unavailable'); }]) {
    const h = setup(() => Promise.resolve(activationSnapshot())); await h.model.load(); h.model.select('mail', 'mail-one');
    h.model.setSecret('SYNTHETIC-AUTH-CODE'); await h.model.activateMail(confirm);
    assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); assert.equal(h.model.secret, ''); assert.equal(h.model.busy, '');
    assert.equal(h.model.entry().enabled, false); assert.equal(h.model.dirty(), false);
  }
});

test('only readable persisted Windows credentials permit activation without a new code', async () => {
  for (const stored of [false, true]) {
    const data = activationSnapshot({ stored }); let confirmed = 0, submitted;
    const h = setup((path, method, body) => {
      if (path === '/mail/activate') {
        submitted = plain(body); const after = activationSnapshot({ stored: true, enabled: true }); after.config.revision = 5; return Promise.resolve(after);
      }
      return Promise.resolve(plain(data));
    });
    await h.model.load(); h.model.select('mail', 'mail-one');
    await h.model.activateMail(() => { confirmed++; return true; });
    if (stored) {
      assert.equal(confirmed, 1); assert.deepEqual(submitted, { id: 'mail-one', expectedRevision: 4, disclosureVersion: 1, modelTarget: data.modelTarget });
    } else { assert.equal(confirmed, 0); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); assert.equal(h.model.error, 'integrations.error.mailCredential'); }
  }
  for (const storageMode of ['session', 'windows']) {
    const data = activationSnapshot({ stored: true }); data.config.mailAccounts[0].storageMode = storageMode;
    if (storageMode === 'windows') data.statuses['mail-one'].credentialConfigured = false;
    else data.config.mailAccounts[0].credentialRef = 'session:00000000-0000-0000-0000-000000000000';
    const h = setup(() => Promise.resolve(plain(data))); await h.model.load(); h.model.select('mail', 'mail-one');
    await h.model.activateMail(() => assert.fail('non-reusable credential must not be confirmed'));
    assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); assert.equal(h.model.error, 'integrations.error.mailCredential');
  }
});

test('unsupported persistent storage, unset model target and unsaved metadata cannot activate or fall back', async () => {
  for (const failure of ['storage', 'target', 'draft']) {
    const data = activationSnapshot({ supported: failure !== 'storage' }); if (failure === 'target') data.modelTarget = '';
    const h = setup(() => Promise.resolve(plain(data))); await h.model.load(); h.model.select('mail', 'mail-one');
    h.model.setSecret('SYNTHETIC-AUTH-CODE'); if (failure === 'draft') h.model.change('displayName', 'Draft');
    await h.model.activateMail(() => assert.fail('not ready to confirm')); await h.model.action('credential');
    assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); assert.equal(h.model.entry().enabled, false);
    if (failure !== 'draft') assert.equal(h.model.error, failure === 'storage' ? 'integrations.error.mailStorage' : 'integrations.error.modelTarget');
  }
});

test('activation confirmation stays bound to the saved revision and displayed model target', async () => {
  for (const field of ['revision', 'target']) {
    const h = setup(() => Promise.resolve(activationSnapshot({ stored: true })));
    await h.model.load(); h.model.select('mail', 'mail-one'); h.model.setSecret('SYNTHETIC-AUTH-CODE');
    await h.model.activateMail(() => {
      assert.equal(h.model.busy, 'mail/review'); h.model.change('bodyAccess', true); assert.equal(h.model.entry().bodyAccess, false);
      if (field === 'revision') h.model.snapshot.config.revision++;
      else h.model.snapshot.modelTarget = 'https://different-model.example/v1';
      return true;
    });
    assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); assert.equal(h.model.error, 'integrations.error.reviewRequired'); assert.equal(h.model.secret, '');
  }
});

test('activation failures retain saved metadata, clear codes and show localized errors without false success', async () => {
  const errors = { persistent_credentials_unavailable: 'mailStorage', credential_write_failed: 'mailStorage',
    credential_verification_failed: 'mailStorage', credential_read_failed: 'mailStorage', mail_credential_required: 'mailCredential',
    mail_activation_confirmation_required: 'reviewRequired', model_target_changed: 'reviewRequired', model_target_unavailable: 'modelTarget', revision_conflict: 'conflict' };
  for (const [code, category] of Object.entries(errors)) {
    const before = activationSnapshot({ stored: true, enabled: true });
    const h = setup(path => path === '/mail/activate' ? Promise.reject({ code, message: '<script>SYNTHETIC-AUTH-CODE</script>' }) : Promise.resolve(plain(before)));
    await h.model.load(); h.model.select('mail', 'mail-one'); h.model.setSecret('SYNTHETIC-AUTH-CODE');
    await h.model.activateMail(() => true);
    assert.deepEqual(plain(h.model.draft), before.config); assert.equal(h.model.error, `integrations.error.${category}`);
    assert.equal(h.model.notice, ''); assert.equal(h.model.secret, ''); assert.equal(h.model.busy, '');
    assert.doesNotMatch(JSON.stringify(h.model), /SYNTHETIC-AUTH-CODE|<script>/);
  }
});

test('failed activation reports pending credential cleanup safely, including synchronous request errors', async () => {
  const h = setup(path => { if (path === '/mail/activate') throw { code: 'credential_write_failed', credentialCleanupPending: true }; return Promise.resolve(activationSnapshot()); });
  await h.model.load(); h.model.select('mail', 'mail-one'); h.model.setSecret('SYNTHETIC-AUTH-CODE'); await h.model.activateMail(() => true);
  assert.equal(h.model.notice, 'cleanupPending'); assert.equal(h.model.error, 'integrations.error.mailStorage');
  assert.equal(h.model.secret, ''); assert.equal(h.model.busy, ''); assert.equal(h.model.entry().enabled, false);
});

test('late activation results cannot restore a closed or newly reopened view', async () => {
  const pending = deferred(); const h = await setupView(path => path === '/mail/activate' ? pending.promise : Promise.resolve(activationSnapshot()));
  h.button('Test').fire('click'); h.change('secret', 'SYNTHETIC-AUTH-CODE'); h.approveDiscard = true;
  h.button('integrations.action.activateMail').fire('click'); const old = h.model, signal = h.calls.at(-1)[3];
  assert.equal(h.view.saving(), true); h.view.destroy(); assert.equal(signal.aborted, true); assert.equal(h.root.children.length, 0);
  h.view = h.context.mountIntegrations(h.root); await tick(); h.button('Test').fire('click');
  pending.resolve(activationSnapshot({ stored: true, enabled: true })); await tick();
  assert.equal(old.snapshot, null); assert.equal(old.draft, null); assert.equal(h.model.entry().enabled, false);
  assert.equal(h.model.notice, ''); assert.equal(h.field('secret').value, ''); h.view.destroy();
});

test('mail metadata edits preserve hidden loaded state until the server resets permissions; display-name edits stay enabled', async () => {
  for (const [field, value] of Object.entries({ provider: '163', email: 'other@qq.com', bodyAccess: true, displayName: 'Renamed' })) {
    const before = activationSnapshot({ stored: true, enabled: true }); let submitted;
    const h = setup((path, method, body) => {
      if (method !== 'PUT') return Promise.resolve(plain(before));
      submitted = plain(body.config.mailAccounts[0]); const after = plain(before); after.config = plain(body.config); after.config.revision++;
      if (field !== 'displayName') { after.config.mailAccounts[0].enabled = false; after.config.mailAccounts[0].disclosureVersion = 0; }
      return Promise.resolve(after);
    });
    await h.model.load(); h.model.select('mail', 'mail-one'); h.model.change(field, value); await h.model.save();
    assert.equal(submitted.enabled, true); assert.equal(submitted.disclosureVersion, 1);
    assert.equal(submitted.credentialRef, before.config.mailAccounts[0].credentialRef); assert.equal(submitted.storageMode, 'windows');
    assert.equal(h.model.entry().enabled, field === 'displayName'); assert.equal(h.model.entry().disclosureVersion, field === 'displayName' ? 1 : 0);
  }
});

test('mail has no equivalent authorization/storage toggles; MCP retains enabled/persist and credential action', async () => {
  const h = await setupView(() => Promise.resolve(mcpSnapshot(true))); h.button('Test').fire('click');
  const checkboxes = () => h.root.querySelectorAll('input').filter(input => input.type === 'checkbox' && !input.id.startsWith('integration-folder-choice-'));
  assert.deepEqual(checkboxes().map(input => input.id), ['integration-bodyAccess']);
  assert.equal(h.button('integrations.action.credential'), undefined); assert.ok(h.button('integrations.action.activateMail'));
  for (const name of ['enabled', 'disclosureVersion', 'persist']) assert.equal(h.field(name), null);
  h.button('MCP').fire('click'); assert.ok(h.field('enabled')); assert.ok(h.field('persist'));
  assert.deepEqual(checkboxes().map(input => input.id), ['integration-enabled', 'integration-persist']);
  h.change('enabled', true); assert.equal(h.model.entry().enabled, true);
  h.change('persist', true); assert.equal(h.model.persist, true);
  assert.ok(h.button('integrations.action.credential')); assert.equal(h.button('integrations.action.activateMail'), undefined);
  assert.ok(allText(h.root).includes('integrations.sessionOnly')); h.view.destroy();
});

test('mail activation requires secure storage and an explicit authorization code', async () => {
  for (const supported of [false, true]) {
    const data = snapshot(); data.persistentCredentialsSupported = supported;
    data.statuses['mail-one'] = { state: 'not_connected', credentialConfigured: true };
    const h = await setupView(() => Promise.resolve(plain(data))); h.button('Test').fire('click');
    assert.ok(!allText(h.root).includes('integrations.mailLegacySession'));
    assert.ok(!allText(h.root).includes('integrations.mailStoredCredential'));
    assert.ok(!allText(h.root).includes('integrations.sessionOnly'));
    assert.equal(h.button('integrations.action.activateMail').disabled, true);
    h.change('secret', 'SYNTHETIC-AUTH-CODE'); assert.equal(h.button('integrations.action.activateMail').disabled, !supported);
    if (!supported) assert.ok(allText(h.root).includes('integrations.error.mailStorage'));
    h.button('action.cancel').fire('click'); assert.equal(h.field('secret').value, ''); h.view.destroy();
  }
});

test('stored-mail activation uses a distinct action label without exposing a persistence choice', async () => {
  const h = await setupView(() => Promise.resolve(activationSnapshot({ stored: true, enabled: true }))); h.button('Test').fire('click');
  assert.equal(h.button('integrations.action.activateStoredMail').disabled, false);
  assert.ok(allText(h.root).includes('integrations.mailEnabled')); assert.ok(allText(h.root).includes('integrations.mailNotTested'));
  h.change('secret', 'SYNTHETIC-AUTH-CODE'); assert.ok(h.button('integrations.action.activateMail'));
  h.change('secret', ''); assert.ok(h.button('integrations.action.activateStoredMail'));
  assert.ok(h.button('integrations.action.disconnect')); h.view.destroy();
});

test('localized activation confirmation fully discloses saved scope, body, target, retention and secure storage as plain text', async () => {
  for (const lang of ['zh', 'en']) for (const scope of ['all']) for (const bodyAccess of [false, true]) {
    const locale = JSON.parse(fs.readFileSync(new URL(`locales/${lang}.json`, base)));
    const data = activationSnapshot(); Object.assign(data.config.mailAccounts[0], { folderScope: scope, bodyAccess, allowedFolders: ['INBOX', 'Work/<script>alert(1)</script>', '*'] });
    data.modelTarget = 'https://model.example/<svg/onload=alert(1)>';
    const h = await setupView(() => Promise.resolve(plain(data)), locale); h.button('Test').fire('click'); h.change('secret', 'SYNTHETIC-AUTH-CODE');
    h.button(locale['integrations.action.activateMail']).fire('click'); await tick();
    assert.equal(h.confirmations, 1); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); assert.equal(h.field('secret').value, '');
    const review = h.reviews[0];
    for (const text of ['test@qq.com', data.modelTarget, locale['integrations.mailDisclosure'], locale['integrations.mailPersistence'], locale['integrations.mailRetention'],
      locale['integrations.activation.effects'], locale[bodyAccess ? 'integrations.activation.bodyYes' : 'integrations.activation.bodyNo'],
      locale[scope === 'all' ? 'integrations.activation.allFolders' : 'integrations.activation.selectedFolders']]) assert.ok(review.includes(text), `${lang}/${scope}: ${text}`);
    if (scope === 'selected') for (const folder of data.config.mailAccounts[0].allowedFolders) assert.ok(review.includes(folder));
    assert.doesNotMatch(review, /SYNTHETIC-AUTH-CODE/); assert.equal(h.root.querySelectorAll('svg').length, 0); assert.equal(h.root.querySelectorAll('script').length, 0);
    h.view.destroy();
  }
});

test('model target refresh updates displayed and reviewed recipient even with a pending secret', async () => {
  let data = activationSnapshot(); const h = await setupView(() => Promise.resolve(plain(data)));
  h.button('Test').fire('click'); h.change('secret', 'SYNTHETIC-AUTH-CODE'); data.modelTarget = 'https://new-model.example/v1';
  await h.model.refresh(); assert.ok(h.field('model-target').textContent.includes(data.modelTarget));
  h.button('integrations.action.activateMail').fire('click'); assert.ok(h.reviews[0].includes(data.modelTarget)); h.view.destroy();
});

test('integration API retains review-required error code and safe cleanup flag without exposing raw payload', async () => {
  const apiSource = fs.readFileSync(new URL('api.js', base), 'utf8');
  const context = vm.createContext({ window: { location: { origin: 'http://localhost:5700' } },
    fetch: () => Promise.resolve({ ok: false, status: 409, json: () => Promise.resolve({ errorCode: 'model_target_changed', credentialCleanupPending: true,
      secret: 'SYNTHETIC-AUTH-CODE', detail: 'RAW DETAIL' }) }) });
  vm.runInContext(apiSource, context);
  await assert.rejects(context.api.integrations('/mail/activate', 'POST', {}), error => {
    assert.equal(error.code, 'model_target_changed'); assert.equal(error.credentialCleanupPending, true);
    assert.equal(error.status, 409); assert.equal(error.message, 'Integration request failed');
    assert.doesNotMatch(JSON.stringify(error), /SYNTHETIC|RAW DETAIL/); return true;
  });
});

test('activation success with pending cleanup still distinguishes enabled from connection-tested', async () => {
  const after = activationSnapshot({ stored: true, enabled: true }); after.config.revision = 5; after.credentialCleanupPending = true;
  const h = await setupView(path => Promise.resolve(path === '/mail/activate' ? plain(after) : activationSnapshot()));
  h.button('Test').fire('click'); h.change('secret', 'SYNTHETIC-AUTH-CODE'); h.approveDiscard = true;
  h.button('integrations.action.activateMail').fire('click'); await tick();
  assert.equal(h.model.notice, 'mailActivated'); assert.ok(allText(h.root).includes('integrations.notice.mailActivated'));
  assert.ok(allText(h.root).includes('integrations.notice.cleanupPending')); assert.equal(h.model.diagnostic, null); h.view.destroy();
});

test('status-only MCP credential responses still refresh public configuration while request is locked', async () => {
  const data = mcpSnapshot(true); let get = 0, submitted;
  const h = setup((path, method, body) => {
    if (path === '/credential') { submitted = plain(body); return Promise.resolve({ ok: true }); }
    get++; return Promise.resolve(plain(data));
  });
  await h.model.load(); h.model.select('mcp', 'mcp-one'); h.model.setSecret('SYNTHETIC-MCP-CODE'); h.model.setPersist(true);
  await h.model.action('credential'); assert.equal(get, 2);
  assert.deepEqual(submitted, { kind: 'mcp', id: 'mcp-one', secret: 'SYNTHETIC-MCP-CODE', persist: true, expectedRevision: 4 });
  assert.equal(h.model.secret, ''); assert.equal(h.model.busy, '');
});

test('missing model target explains why mail activation is disabled before any request', async () => {
  const data = activationSnapshot({ stored: true }); data.modelTarget = '';
  const h = await setupView(() => Promise.resolve(plain(data))); h.button('Test').fire('click');
  assert.equal(h.button('integrations.action.activateStoredMail').disabled, true);
  assert.ok(allText(h.root).includes('integrations.error.modelTarget')); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); h.view.destroy();
});

test('uncertain activation never retries or claims failure and requires a fresh saved snapshot', async () => {
  for (const code of ['mail_activation_outcome_uncertain']) {
    let data = activationSnapshot({ stored: true }); let confirmed = 0;
    const h = setup(path => path === '/mail/activate' ? Promise.reject({ code }) : Promise.resolve(plain(data)));
    await h.model.load(); h.model.select('mail', 'mail-one'); h.model.setSecret('SYNTHETIC-AUTH-CODE');
    await h.model.activateMail(() => { confirmed++; return true; });
    assert.equal(h.model.error, 'integrations.error.mailOutcomeUncertain'); assert.equal(h.model.notice, '');
    assert.equal(h.model.activationNeedsRefresh, true); assert.equal(h.model.secret, ''); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
    await h.model.activateMail(() => { confirmed++; return true; }); assert.equal(confirmed, 1); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
    data = activationSnapshot({ stored: true, enabled: true }); data.config.revision = 5;
    await h.model.refresh(); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 3); assert.equal(h.model.activationNeedsRefresh, false);
    assert.equal(h.model.entry().enabled, true); assert.equal(h.model.snapshot.config.revision, 5); assert.equal(h.model.error, '');
  }
});

test('uncertain activation disables repeat UI action until the user explicitly reloads', async () => {
  const h = await setupView(path => path === '/mail/activate' ? Promise.reject({ code: 'mail_activation_outcome_uncertain' })
    : Promise.resolve(activationSnapshot({ stored: true })));
  h.button('Test').fire('click'); h.approveDiscard = true; h.button('integrations.action.activateStoredMail').fire('click'); await tick();
  assert.equal(h.button('integrations.action.activateStoredMail').disabled, true);
  assert.ok(allText(h.root).includes('integrations.error.mailOutcomeUncertain')); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
  h.button('integrations.action.activateStoredMail').fire('click'); await tick(); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
  assert.equal(h.button('integrations.action.refreshMail').disabled, false); assert.equal(h.field('secret').disabled, true);
  h.change('secret', 'SYNTHETIC-NOT-ACCEPTED'); h.change('bodyAccess', true); assert.equal(h.model.secret, ''); assert.equal(h.model.entry().bodyAccess, false);
  h.button('integrations.action.refreshMail').fire('click'); await tick();
  assert.equal(h.button('integrations.action.activateStoredMail').disabled, false); assert.equal(h.model.activationNeedsRefresh, false);
  assert.equal(h.field('secret').disabled, false); assert.equal(h.model.error, ''); assert.equal(h.calls.filter(call => call[0] === '/mail/activate').length, 1); h.view.destroy();
});

test('MCP storage errors keep generic session-capable guidance rather than mail activation messages', async () => {
  for (const code of ['storage_unavailable', 'persistent_credentials_unavailable', 'credential_write_failed', 'credential_verification_failed', 'credential_read_failed']) {
    const h = setup(path => path === '/credential' ? Promise.reject({ code }) : Promise.resolve(mcpSnapshot(true)));
    await h.model.load(); h.model.select('mcp', 'mcp-one'); h.model.setSecret('SYNTHETIC-MCP-CODE'); h.model.setPersist(true);
    await h.model.action('credential'); assert.equal(h.model.error, 'integrations.error.storage'); assert.equal(h.model.secret, '');
    assert.equal(h.context.integrationErrorText({ code }, true), 'integrations.error.mailStorage');
    assert.equal(h.context.integrationErrorText({ code }), 'integrations.error.storage');
  }
});

function committedActivationSnapshot() {
  const data = activationSnapshot({ stored: true, enabled: true }); data.config.revision = 5; return data;
}

test('committed activation with lost response is unknown and never retried until explicit validated GET', async () => {
  let persisted = activationSnapshot(), posts = 0;
  const h = setup(path => {
    if (path === '/mail/activate') { posts++; persisted = committedActivationSnapshot(); return Promise.reject(new TypeError('Failed to fetch SYNTHETIC-AUTH-CODE')); }
    return Promise.resolve(plain(persisted));
  });
  await h.model.load(); h.model.select('mail', 'mail-one'); const before = plain(h.model.snapshot);
  h.model.setSecret('SYNTHETIC-AUTH-CODE'); await h.model.activateMail(() => true);
  assert.equal(persisted.config.mailAccounts[0].enabled, true); assert.deepEqual(plain(h.model.snapshot), before);
  assert.deepEqual(plain(h.model.draft), before.config); assert.equal(h.model.activationNeedsRefresh, true);
  assert.equal(h.model.error, 'integrations.error.mailOutcomeUncertain'); assert.equal(h.model.notice, ''); assert.equal(h.model.secret, '');
  await h.model.activateMail(() => assert.fail('must not reconfirm before refresh')); await h.model.action('disconnect');
  h.model.change('email', 'other@qq.com'); assert.equal(h.model.entry().email, 'test@qq.com'); assert.equal(posts, 1); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
  await h.model.refresh(); assert.equal(h.model.entry().enabled, true); assert.equal(h.model.activationNeedsRefresh, false);
  assert.equal(h.model.snapshot.config.revision, 5); assert.equal(h.model.error, ''); assert.equal(posts, 1);
  assert.doesNotMatch(JSON.stringify(h.model), /SYNTHETIC-AUTH-CODE|Failed to fetch/);
});

test('timeouts, generic server errors and unrecognized activation errors require refresh rather than asserting failure', async () => {
  const failures = [new TypeError('Network lost'), Object.assign(new Error('timed out'), { name: 'TimeoutError' }),
    { name: 'AbortError' }, { code: 'timeout' }, { status: 408, code: 'timeout' }, { status: 500, code: 'credential_write_failed' },
    { status: 502, code: 'unavailable' }, { status: 400, code: 'integration_operation_failed' }, { status: 409, code: 'unknown_error' }, {}];
  for (const failure of failures) {
    const h = setup(path => path === '/mail/activate' ? Promise.reject(failure) : Promise.resolve(activationSnapshot()));
    await h.model.load(); h.model.select('mail', 'mail-one'); const before = plain(h.model.snapshot);
    h.model.setSecret('SYNTHETIC-AUTH-CODE'); await h.model.activateMail(() => true);
    assert.equal(h.model.activationNeedsRefresh, true); assert.equal(h.model.error, 'integrations.error.mailOutcomeUncertain');
    assert.deepEqual(plain(h.model.snapshot), before); assert.deepEqual(plain(h.model.draft), before.config);
    assert.equal(h.model.secret, ''); assert.equal(h.model.busy, ''); assert.equal(h.model.notice, ''); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
  }
});

test('unverifiable activation successes never replace any part of the last complete snapshot', async () => {
  const changes = [
    () => ({}), () => null, () => [], () => 'ok', data => { delete data.config; }, data => { data.config = {}; },
    data => { data.config.revision = 4; }, data => { data.config.revision = Number.MAX_SAFE_INTEGER + 1; },
    data => { data.config.schemaVersion = 2; }, data => { data.config.mailAccounts = []; },
    data => { data.config.mailAccounts.push(plain(data.config.mailAccounts[0])); }, data => { data.config.mcpServers = null; },
    data => { data.config.toolApprovals = [{}]; }, data => { data.statuses = []; }, data => { data.statuses['mail-one'] = null; },
    data => { data.statuses['mail-one'].credentialConfigured = false; }, data => { data.config.mailAccounts[0].enabled = false; },
    data => { data.config.mailAccounts[0].disclosureVersion = 0; }, data => { data.config.mailAccounts[0].storageMode = 'session'; },
    data => { data.config.mailAccounts[0].credentialRef = null; }, data => { data.config.mailAccounts[0].allowedFolders = 'INBOX'; },
    data => { data.config.mailAccounts[0].allowedFolders = ['Other']; }, data => { data.config.mailAccounts[0].folderScope = 'selected'; },
    data => { data.config.mailAccounts[0].bodyAccess = true; }, data => { data.config.mailAccounts[0].email = 'other@qq.com'; },
    data => { data.modelTarget = 'https://other.example/v1'; }, data => { data.persistentCredentialsSupported = false; },
    data => { data.credentialCleanupPending = 'true'; }
  ];
  for (const mutate of changes) {
    let result = committedActivationSnapshot(); const changed = mutate(result); if (changed !== undefined) result = changed;
    const h = setup(path => path === '/mail/activate' ? Promise.resolve(result) : Promise.resolve(activationSnapshot()));
    await h.model.load(); h.model.select('mail', 'mail-one'); const before = plain(h.model.snapshot);
    h.model.setSecret('SYNTHETIC-AUTH-CODE'); await h.model.activateMail(() => true);
    assert.equal(h.model.activationNeedsRefresh, true, String(mutate)); assert.equal(h.model.error, 'integrations.error.mailOutcomeUncertain');
    assert.deepEqual(plain(h.model.snapshot), before); assert.deepEqual(plain(h.model.draft), before.config);
    assert.equal(h.model.notice, ''); assert.equal(h.model.secret, ''); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
  }
});

test('failed or malformed recovery GET cannot replace the saved snapshot or unlock activation', async () => {
  for (const reload of ['refresh', 'load']) for (const response of [{}, { config: {} }, [], null, 'network']) {
    let refreshing = false;
    const h = setup(path => path === '/mail/activate' ? Promise.reject(new TypeError('Response lost'))
      : refreshing ? response === 'network' ? Promise.reject(new TypeError('Offline')) : Promise.resolve(response) : Promise.resolve(activationSnapshot()));
    await h.model.load(); h.model.select('mail', 'mail-one'); const before = plain(h.model.snapshot);
    h.model.setSecret('SYNTHETIC-AUTH-CODE'); await h.model.activateMail(() => true); refreshing = true;
    await h.model[reload](); assert.equal(h.model.activationNeedsRefresh, true); assert.equal(h.model.error, 'integrations.error.mailOutcomeUncertain');
    assert.deepEqual(plain(h.model.snapshot), before); assert.deepEqual(plain(h.model.draft), before.config);
    await h.model.activateMail(() => assert.fail('invalid GET must not unlock activation'));
    assert.equal(h.calls.filter(call => call[0] === '/mail/activate').length, 1);
  }
});

test('switching accounts and reopening preserve unknown state until a fresh valid snapshot', async () => {
  let validRead = true, saved = activationSnapshot(); saved.config.mailAccounts.push({ ...plain(saved.config.mailAccounts[0]), id: 'mail-two', email: 'second@qq.com', displayName: 'Second' });
  saved.statuses['mail-two'] = { state: 'disabled', credentialConfigured: false };
  const h = await setupView(path => path === '/mail/activate' ? Promise.reject(new TypeError('Lost response'))
    : Promise.resolve(validRead ? plain(saved) : {}));
  h.button('Test').fire('click'); h.change('secret', 'SYNTHETIC-AUTH-CODE'); h.approveDiscard = true;
  h.button('integrations.action.activateMail').fire('click'); await tick();
  assert.ok(allText(h.root).includes('integrations.mailStateUncertain')); assert.ok(!allText(h.root).includes('integrations.mailDisabled'));
  h.button('Second').fire('click'); h.button('Test').fire('click'); assert.equal(h.model.activationNeedsRefresh, true);
  assert.equal(h.button('integrations.action.activateMail').disabled, true); validRead = false;
  h.view.destroy(); h.view = h.context.mountIntegrations(h.root); await tick(); h.button('Test').fire('click');
  assert.equal(h.model.activationNeedsRefresh, true); assert.deepEqual(plain(h.model.snapshot), saved);
  assert.ok(allText(h.root).includes('integrations.mailStateUncertain')); assert.ok(!allText(h.root).includes('integrations.mailDisabled'));
  assert.equal(h.field('secret').value, ''); assert.equal(h.button('integrations.action.refreshMail').disabled, false);
  saved.config.revision = 5; Object.assign(saved.config.mailAccounts[0], committedActivationSnapshot().config.mailAccounts[0]);
  saved.statuses['mail-one'] = committedActivationSnapshot().statuses['mail-one']; validRead = true;
  h.button('integrations.action.refreshMail').fire('click'); await tick();
  assert.equal(h.model.activationNeedsRefresh, false); assert.equal(h.model.entry().enabled, true);
  assert.equal(h.calls.filter(call => call[0] === '/mail/activate').length, 1); h.view.destroy();
});

test('a GET started before an abandoned activation settles does not count as its recovery check', async () => {
  const activation = deferred(); const h = await setupView(path => path === '/mail/activate' ? activation.promise : Promise.resolve(activationSnapshot()));
  h.button('Test').fire('click'); h.change('secret', 'SYNTHETIC-AUTH-CODE'); h.approveDiscard = true;
  h.button('integrations.action.activateMail').fire('click'); h.view.destroy(); h.view = h.context.mountIntegrations(h.root); await tick(); h.button('Test').fire('click');
  assert.equal(h.model.activationNeedsRefresh, true); assert.ok(allText(h.root).includes('integrations.mailStateUncertain'));
  activation.reject(new TypeError('Aborted response')); await tick();
  assert.equal(h.model.activationNeedsRefresh, true); assert.equal(h.button('integrations.action.activateMail').disabled, true);
  h.button('integrations.action.refreshMail').fire('click'); await tick(); assert.equal(h.model.activationNeedsRefresh, false);
  assert.equal(h.calls.filter(call => call[0] === '/mail/activate').length, 1); h.view.destroy();
});

test('activation API rejects truncated JSON instead of converting it to empty success; MCP parsing stays unchanged', async () => {
  const apiSource = fs.readFileSync(new URL('api.js', base), 'utf8');
  for (const ok of [true, false]) {
    const context = vm.createContext({ window: { location: { origin: 'http://localhost:5700' } },
      fetch: () => Promise.resolve({ ok, status: ok ? 200 : 502, json: () => Promise.reject(new SyntaxError('truncated SYNTHETIC')) }) });
    vm.runInContext(apiSource, context);
    await assert.rejects(context.api.integrations('/mail/activate', 'POST', {}), error => {
      assert.equal(error.code, 'mail_activation_outcome_uncertain'); assert.doesNotMatch(JSON.stringify(error), /SYNTHETIC|truncated/); return true;
    });
    if (ok) assert.deepEqual(plain(await context.api.integrations('/credential', 'POST', {})), {});
    else await assert.rejects(context.api.integrations('/credential', 'POST', {}), error => error.code === 'unavailable');
  }
});

test('truncated HTTP 200 activation response passes through API as unknown without corrupting model or retrying', async () => {
  const apiSource = fs.readFileSync(new URL('api.js', base), 'utf8'); let persisted = activationSnapshot(), posts = 0;
  const context = vm.createContext({ AbortController, crypto: webcrypto, t: key => key,
    window: { location: { origin: 'http://localhost:5700' } }, fetch: (url, options) => {
      if (options.method === 'POST') {
        posts++; persisted = committedActivationSnapshot();
        return Promise.resolve({ ok: true, status: 200, json: () => Promise.reject(new SyntaxError('Truncated response')) });
      }
      return Promise.resolve({ ok: true, status: 200, json: () => Promise.resolve(plain(persisted)) });
    } });
  vm.runInContext(apiSource, context); vm.runInContext(source, context);
  const model = context.createIntegrationsModel(context.api.integrations, () => {}); await model.load(); model.select('mail', 'mail-one');
  const before = plain(model.snapshot); model.setSecret('SYNTHETIC-AUTH-CODE'); await model.activateMail(() => true);
  assert.equal(persisted.config.mailAccounts[0].enabled, true); assert.deepEqual(plain(model.snapshot), before);
  assert.deepEqual(plain(model.draft), before.config); assert.equal(model.activationNeedsRefresh, true);
  assert.equal(model.secret, ''); assert.equal(model.error, 'integrations.error.mailOutcomeUncertain'); assert.equal(posts, 1);
  assert.doesNotMatch(JSON.stringify(context.integrationMailActivationRecovery), /SYNTHETIC-AUTH-CODE/);
  await model.activateMail(() => assert.fail('must refresh first')); assert.equal(posts, 1);
  await model.refresh(); assert.equal(model.activationNeedsRefresh, false); assert.equal(model.entry().enabled, true); assert.equal(posts, 1);
});

test('known explicit activation rejections remain actionable failures without an uncertainty lock', async () => {
  for (const [status, code, category] of [[409, 'revision_conflict', 'conflict'], [409, 'model_target_changed', 'reviewRequired'],
    [400, 'credential_verification_failed', 'mailStorage'], [403, 'managed_desktop_required', 'permission']]) {
    const h = setup(path => path === '/mail/activate' ? Promise.reject({ status, code }) : Promise.resolve(activationSnapshot()));
    await h.model.load(); h.model.select('mail', 'mail-one'); h.model.setSecret('SYNTHETIC-AUTH-CODE'); await h.model.activateMail(() => true);
    assert.equal(h.model.activationNeedsRefresh, false); assert.equal(h.model.error, `integrations.error.${category}`);
    assert.equal(h.context.integrationMailActivationRecovery, null); assert.equal(h.model.entry().enabled, false);
    assert.equal(h.model.notice, ''); assert.equal(h.model.secret, ''); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
  }
});

test('a recovery snapshot missing any configured mail or MCP status cannot unlock activation', async () => {
  for (const mutate of [data => { data.statuses = {}; }, data => { delete data.statuses['mail-one'].credentialConfigured; },
    data => { data.statuses['mail-one'].state = ''; }, data => { data.config.mcpServers = mcpSnapshot().config.mcpServers; }]) {
    let refreshing = false; const broken = committedActivationSnapshot(); mutate(broken);
    const h = setup(path => path === '/mail/activate' ? Promise.reject(new TypeError('Lost response'))
      : Promise.resolve(refreshing ? plain(broken) : activationSnapshot()));
    await h.model.load(); h.model.select('mail', 'mail-one'); const before = plain(h.model.snapshot);
    h.model.setSecret('SYNTHETIC-AUTH-CODE'); await h.model.activateMail(() => true); refreshing = true;
    await h.model.refresh(); assert.equal(h.model.activationNeedsRefresh, true); assert.deepEqual(plain(h.model.snapshot), before);
    assert.deepEqual(plain(h.model.draft), before.config); assert.equal(h.model.error, 'integrations.error.mailOutcomeUncertain');
    assert.equal(h.calls.filter(call => call[0] === '/mail/activate').length, 1);
  }
});

test('unknown activation blocks adding mail without changing the draft or obstructing refresh; MCP add remains available', async () => {
  const h = await setupView(path => path === '/mail/activate' ? Promise.reject(new TypeError('Lost activation response'))
    : Promise.resolve(activationSnapshot({ stored: true })));
  h.button('Test').fire('click'); h.approveDiscard = true; h.button('integrations.action.activateStoredMail').fire('click'); await tick();
  const before = plain(h.model.draft), selected = plain(h.model.selected);
  assert.equal(h.model.activationNeedsRefresh, true); assert.equal(h.button('integrations.add.mail').disabled, true);
  assert.equal(h.button('integrations.add.mcp').disabled, false);
  h.button('integrations.add.mail').fire('click'); h.model.add('mail');
  assert.deepEqual(plain(h.model.draft), before); assert.deepEqual(plain(h.model.selected), selected);
  assert.equal(h.model.metadataDirty(), false); assert.equal(h.button('integrations.action.refreshMail').disabled, false);
  h.button('integrations.action.refreshMail').fire('click'); await tick();
  assert.equal(h.model.activationNeedsRefresh, false); assert.equal(h.button('integrations.add.mail').disabled, false);
  h.approveDiscard = true; h.button('integrations.action.activateStoredMail').fire('click'); await tick();
  h.button('integrations.add.mcp').fire('click'); assert.equal(h.model.selected.kind, 'mcp');
  assert.equal(h.model.draft.mcpServers.length, before.mcpServers.length + 1); h.view.destroy();
});

function deletionSnapshot() {
  const data = snapshot();
  data.config.mcpServers = [
    { id: 'first', name: 'First', endpoint: 'https://first.example/mcp', enabled: false, authType: 'bearer', credentialRef: 'session:00000000-0000-0000-0000-000000000001', storageMode: 'session', transport: 'streamable-http', budget: {} },
    { id: 'second', name: 'Second', endpoint: 'https://second.example/mcp', enabled: false, authType: 'anonymous', credentialRef: null, storageMode: 'session', transport: 'streamable-http', budget: {} }
  ];
  data.statuses.first = {state: 'disabled', credentialConfigured: true}; data.statuses.second = {state: 'disabled', credentialConfigured: false};
  data.config.toolApprovals = [{ sourceId: 'first', toolName: 'one', definitionDigest: 'a'.repeat(64), approvedRevision: 4 },
    { sourceId: 'second', toolName: 'two', definitionDigest: 'b'.repeat(64), approvedRevision: 4 }];
  return data;
}
function deletedSnapshot(id = 'first') {
  const result = deletionSnapshot(); result.config.revision++;
  result.config.mcpServers = result.config.mcpServers.filter(item => item.id !== id);
  result.config.toolApprovals = result.config.toolApprovals.filter(item => item.sourceId !== id);
  return result;
}

test('draft deletion requires confirmation, is local and preserves every other draft', async () => {
  const h = setup(); await h.model.load(); h.model.add('mcp'); const id = h.model.entry().id;
  h.model.add('mcp'); const other = h.model.entry().id; h.model.select('mcp', id);
  h.model.setSecret('synthetic-private'); await h.model.remove(() => false);
  assert.equal(h.model.draft.mcpServers.length, 2); assert.equal(h.model.secret, 'synthetic-private');
  await h.model.remove(value => { assert.equal(value.saved, false); assert.equal(value.entry.id, id); return true; });
  assert.deepEqual(plain(h.model.draft.mcpServers.map(item => item.id)), [other]);
  assert.equal(h.model.draft.mailAccounts.length, 1); assert.equal(h.model.secret, '');
  assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1); assert.equal(h.model.notice, 'draftDeleted'); assert.equal(h.model.selected, null);
});

test('saved deletion uses saved identity, only id/kind/revision and preserves unrelated unsaved edits', async () => {
  const pending = deferred(); const h = setup(path => path === '/delete' ? pending.promise : Promise.resolve(deletionSnapshot()));
  await h.model.load(); h.model.select('mcp', 'second'); h.model.change('name', 'Keep unsaved');
  h.model.add('mail'); const draftId = h.model.entry().id;
  h.model.select('mcp', 'first'); h.model.change('name', 'Changed identity'); h.model.setSecret('never-send');
  const deleting = h.model.remove(value => { assert.equal(value.saved, true); assert.equal(value.entry.name, 'First'); return true; });
  await h.model.remove(() => { throw new Error('must not confirm twice'); });
  h.model.add('mcp'); h.model.change('name', 'must not edit'); await h.model.refresh();
  assert.deepEqual(plain(h.calls.at(-1).slice(0, 3)), ['/delete', 'POST', { kind: 'mcp', id: 'first', expectedRevision: 4 }]);
  assert.equal(h.model.secret, ''); assert.equal(h.model.busy, 'delete');
  pending.resolve(deletedSnapshot()); await deleting;
  assert.equal(h.model.snapshot.config.revision, 5); assert.equal(h.model.draft.revision, 5);
  assert.equal(h.model.draft.mcpServers[0].name, 'Keep unsaved');
  assert.equal(h.model.draft.mailAccounts.at(-1).id, draftId); assert.equal(h.model.metadataDirty(), true);
  assert.equal(h.model.draft.toolApprovals.length, 1); assert.equal(h.model.draft.toolApprovals[0].sourceId, 'second');
  assert.equal(h.model.snapshot.config.mcpServers[0].name, 'Second');
  assert.equal(h.model.notice, 'deleted'); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2);
});

test('saved deletion cancellation and revision conflict preserve selected metadata and other entries', async () => {
  const h = setup(path => path === '/delete' ? Promise.reject({ code: 'conflict', status: 409 }) : Promise.resolve(deletionSnapshot()));
  await h.model.load(); h.model.select('mcp', 'first'); h.model.change('name', 'Draft');
  await h.model.remove(() => false); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1);
  await h.model.remove(() => true);
  assert.equal(h.model.entry().name, 'Draft'); assert.equal(h.model.draft.mcpServers.length, 2);
  assert.equal(h.model.snapshot.config.revision, 4); assert.equal(h.model.error, 'integrations.error.conflict');
  assert.equal(h.model.outcomeUnknown, false);
});

test('unknown deletion outcomes lock writes and keep drafts until successful explicit reload', async () => {
  for (const outcome of [() => Promise.reject(new TypeError('response lost')), () => Promise.reject({ status: 400, code: 'integration_operation_failed' }),
    () => Promise.resolve({}), () => { const r = deletedSnapshot(); r.config.mcpServers[0].name = 'unexpected'; return Promise.resolve(r); }]) {
    let reading = deletionSnapshot(); const h = setup(path => path === '/delete' ? outcome() : Promise.resolve(reading));
    await h.model.load(); h.model.select('mcp', 'first'); h.model.change('name', 'Keep draft');
    await h.model.remove(() => true); assert.equal(h.model.outcomeUnknown, true); assert.equal(h.model.entry().name, 'Keep draft');
    await h.model.remove(() => { throw new Error('do not repeat confirmation'); });
    await h.model.save(); await h.model.action('test'); h.model.add('mail'); h.model.change('name', 'Wrong'); h.model.setSecret('forbidden');
    assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 2); assert.equal(h.model.entry().name, 'Keep draft'); assert.equal(h.model.secret, '');
    reading = deletedSnapshot(); await h.model.load();
    assert.equal(h.model.outcomeUnknown, false); assert.equal(h.model.draft.mcpServers.length, 1); assert.equal(h.model.metadataDirty(), false);
  }
});

test('cleanup pending is not reported as complete secret deletion; closed late replies cannot resurrect drafts', async () => {
  const result = deletedSnapshot(); result.credentialCleanupPending = true;
  const h = setup(path => path === '/delete' ? Promise.resolve(result) : Promise.resolve(deletionSnapshot()));
  await h.model.load(); h.model.select('mcp', 'first'); await h.model.remove(() => true);
  assert.equal(h.model.notice, 'cleanupPending'); assert.equal(h.model.snapshot.credentialCleanupPending, true);
  const pending = deferred(); const closed = setup(path => path === '/delete' ? pending.promise : Promise.resolve(deletionSnapshot()));
  await closed.model.load(); closed.model.select('mcp', 'first'); const deleting = closed.model.remove(() => true);
  closed.model.destroy(); pending.resolve(deletedSnapshot()); await deleting;
  assert.equal(closed.model.draft, null); assert.equal(closed.model.snapshot, null);
});

test('legacy cannot be deleted and deleting a saved mailbox preserves MCP servers', async () => {
  const result = deletionSnapshot(); result.config.mailAccounts = []; result.config.revision++;
  const h = setup(path => path === '/delete' ? Promise.resolve(result) : Promise.resolve(deletionSnapshot()));
  await h.model.load(); h.model.select('legacy', 'legacy-websearch');
  await h.model.remove(() => { throw new Error('legacy not deletable'); }); assert.equal(h.calls.filter(call => !call[0].startsWith('/mail/folders')).length, 1);
  h.model.select('mail', 'mail-one'); await h.model.remove(() => true);
  assert.equal(h.model.draft.mailAccounts.length, 0); assert.equal(h.model.draft.mcpServers.length, 2);
});

test('opening and saving configured mail never automatically enumerates folders', async () => {
  let saved = activationSnapshot({stored: true});
  const h = setup((path, method, body) => {
    assert.notEqual(path, '/mail/folders');
    if (method === 'PUT') { saved.config = plain(body.config); saved.config.revision++; }
    return Promise.resolve(plain(saved));
  });
  await h.model.load(); await h.model.select('mail', 'mail-one');
  h.model.change('displayName', 'No folder picker'); await h.model.save();
  assert.equal(h.model.entry().folderScope, 'all');
  assert.deepEqual(h.calls.map(c => c[1]), ['GET', 'PUT']);
});

test('mail settings remove every folder picker control while preserving body permission', async () => {
  const h = await setupView(() => Promise.resolve(activationSnapshot({stored: true})));
  h.model.select('mail', 'mail-one');
  for (const id of ['integration-folder-load', 'integration-folder-search', 'integration-folder-scope-hint'])
    assert.equal(h.root.querySelector('#' + id), null);
  assert.doesNotMatch(source, /field\("folderScope"|integration-folder-choice-|integration-folder-picker/);
  assert.match(source, /field\("bodyAccess"/);
  assert.match(source, /integrations.mailAllFolders/);
  h.view.destroy();
});


test('disconnect and asynchronous action snapshots reject selected scope without replacing the all draft', async () => {
  for (const action of ['disconnect', 'test']) {
    const pending = deferred();
    const h = setup(path => path === '/' + action ? pending.promise : undefined);
    await h.model.load(); h.model.select('mail', 'mail-one');
    const before = plain(h.model.snapshot), draft = plain(h.model.draft);
    const operation = h.model.action(action);
    const result = snapshot(); result.config.revision++;
    result.config.mailAccounts[0].folderScope = 'selected'; result.config.mailAccounts[0].allowedFolders = ['INBOX'];
    pending.resolve(result); await operation;
    assert.deepEqual(plain(h.model.snapshot), before); assert.deepEqual(plain(h.model.draft), draft);
    assert.equal(h.model.error, 'integrations.error.mailScopeUnsupported');
    assert.equal(h.model.diagnostic, null); assert.notEqual(h.model.notice, 'disconnected');
  }
});

test('activation rejects unsupported scope before confirmation or secret transmission', async () => {
  const h = setup(() => Promise.resolve(activationSnapshot({stored: true})));
  await h.model.load(); h.model.select('mail', 'mail-one'); h.model.setSecret('SYNTHETIC-CODE');
  // Defense in depth for an unsupported in-memory snapshot, even when no metadata is dirty.
  for (const config of [h.model.snapshot.config, h.model.draft]) {
    config.mailAccounts[0].folderScope = 'selected'; config.mailAccounts[0].allowedFolders = ['INBOX'];
  }
  await h.model.activateMail(() => assert.fail('unsupported scope must not request confirmation'));
  assert.equal(h.model.error, 'integrations.error.mailScopeUnsupported');
  assert.deepEqual(h.calls.map(call => [call[0], call[1]]), [['', 'GET']]);
});


test('visible mail guidance describes fixed all-folder access without obsolete picker instructions', () => {
  for (const lang of ['zh', 'en']) {
    const locale = JSON.parse(fs.readFileSync(new URL('locales/' + lang + '.json', base), 'utf8'));
    const help = locale['integrations.mailSaveFirst'];
    assert.match(help, lang === 'zh' ? /全部文件夹.*以后新增目录/ : /all folders, including future folders/);
    assert.match(help, lang === 'zh' ? /不会自动加载目录或同步邮件/ : /does not automatically load directories or sync mail/);
    assert.match(help, lang === 'zh' ? /修改正文权限后须重新确认/ : /Body permission changes require activation confirmation/);
    assert.doesNotMatch(help, /选择范围|并连接加载|folders load automatically|after choosing its scope/);
    assert.doesNotMatch(locale['integrations.activation.bodyYes'], /所选|selected folder/);
  }
});
