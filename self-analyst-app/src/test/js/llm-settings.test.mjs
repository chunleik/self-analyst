import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const source = fs.readFileSync(new URL('../../main/resources/desktop-ui/llm-settings.js', import.meta.url), 'utf8');
const ui = fs.readFileSync(new URL('../../main/resources/desktop-ui/ui.js', import.meta.url), 'utf8');
function snapshot() {
  return { fields: Object.fromEntries(Object.entries({ baseUrl: 'https://example.org/v1', model: 'old', temperature: .7 })
    .map(([key, value]) => [key, { effectiveValue: value, savedValue: null, source: 'environment' }])),
    credential: { configured: true, source: 'environment', hasUserOverride: false },
    runtime: { application: { llm: { status: 'applied' } } } };
}
function setup(handler) {
  const calls = [], timers = new Map(); let next = 0;
  const context = vm.createContext({ AbortController, t: key => key,
    setTimeout: fn => { timers.set(++next, fn); return next; }, clearTimeout: key => timers.delete(key) });
  vm.runInContext(source, context);
  const request = (...args) => {
    calls.push(args);
    if (handler) { const result = handler(...args); if (result !== undefined) return result; }
    return Promise.resolve(args[0] === '/presets' ? { presets: [] } : snapshot());
  };
  const model = context.createLlmSettingsModel(request, () => {});
  return { model, calls, timers, context };
}
const plain = value => JSON.parse(JSON.stringify(value));

test('model view has no output-limit control and explains server-controlled limits', () => {
  assert.doesNotMatch(source, /maxTokens|llm\.tokensHint/);
  assert.match(source, /llm\.outputPolicy/);
  for (const lang of ['zh', 'en']) {
    const catalog = JSON.parse(fs.readFileSync(new URL(`../../main/resources/desktop-ui/locales/${lang}.json`, import.meta.url), 'utf8'));
    assert.equal(catalog['llm.maxTokens'], undefined);
    assert.equal(typeof catalog['llm.outputPolicy'], 'string');
  }
});

test('opening only queries local settings, presets and account status; saving sends changed fields and keep', async () => {
  const h = setup((path, method) => method === 'PUT' ? Promise.resolve({ settings: snapshot() }) : undefined);
  await h.model.load();
  assert.deepEqual(h.calls.map(c => c[0]), ['', '/presets', '/chatgpt/status']);
  assert.equal(h.model.dirty(), false);
  h.model.change('model', 'new');
  await h.model.save();
  assert.deepEqual(plain(h.calls.at(-1)[2]), { updates: { model: 'new' }, reset: [], credential: { action: 'keep' } });
  assert.equal(h.model.dirty(), false);
  assert.equal(h.model.notice, 'saved');
  assert.deepEqual(plain(h.model.probe), {});
});

test('blank password preserves key; clear and reset are distinct; success clears password', async () => {
  const h = setup((path, method) => method === 'PUT' ? Promise.resolve({ settings: snapshot() }) : undefined);
  await h.model.load();
  h.model.setCredential('replace', ''); assert.equal(h.model.dirty(), false);
  h.model.setCredential('clear'); await h.model.save();
  assert.equal(h.calls.at(-1)[2].credential.action, 'clear');
  h.model.setCredential('reset'); await h.model.save();
  assert.equal(h.calls.at(-1)[2].credential.action, 'reset');
  h.model.setCredential('replace', 'new-key'); await h.model.save();
  assert.deepEqual(plain(h.model.credential), { action: 'keep' });
});

test('save error retains draft; saving locks edits and prevents duplicate requests', async () => {
  let fail;
  const h = setup((path, method) => method === 'PUT' ? new Promise((resolve, reject) => { fail = reject; }) : undefined);
  await h.model.load(); h.model.change('temperature', '3'); h.model.setCredential('replace', 'key');
  const pending = h.model.save();
  h.model.change('model', 'should-not-change'); await h.model.save();
  assert.equal(h.calls.filter(c => c[1] === 'PUT').length, 1);
  fail(new Error('invalid temperature')); await pending;
  assert.equal(h.model.value('temperature'), '3'); assert.equal(h.model.value('model'), 'old');
  assert.equal(h.model.credential.value, 'key'); assert.equal(h.model.dirty(), true);
  assert.equal(h.model.error, 'invalid temperature'); assert.equal(h.model.saving, false);
});

test('changed connection and close discard stale probe results and abort signals', async () => {
  for (const change of ['baseUrl', 'model', 'credential', 'close']) {
    let finish;
    const h = setup(path => path === '/test' ? new Promise(resolve => { finish = resolve; }) : undefined);
    await h.model.load(); const pending = h.model.run('test');
    const signal = h.calls.at(-1)[3];
    if (change === 'close') h.model.destroy();
    else if (change === 'credential') h.model.setCredential('replace', 'new');
    else h.model.change(change, 'new');
    assert.equal(signal.aborted, true);
    finish({ ok: true, code: 'success' }); await pending;
    assert.deepEqual(plain(h.model.probe), {});
  }
});

test('discovery failure permits manual entry and reset draft reaches probe without old value', async () => {
  const h = setup(path => path === '/discover-models' ? Promise.resolve({ ok: false, code: 'unsupported_discovery' }) : undefined);
  await h.model.load(); await h.model.run('discover');
  h.model.change('model', 'manual'); assert.equal(h.model.value('model'), 'manual');
  h.model.inherit('baseUrl'); await h.model.run('discover');
  assert.equal('baseUrl' in h.calls.at(-1)[2], false);
  assert.deepEqual(plain(h.calls.at(-1)[2].reset), ['baseUrl']);
  assert.equal(h.calls.some(c => c[1] === 'PUT'), false);
});

test('runtime refresh preserves draft and load failures disable edits and save', async () => {
  let count = 0;
  const h = setup(path => {
    if (path) return;
    const value = snapshot();
    if (!count++) value.runtime.application.llm = { status: 'draining', activeWorkCount: 1 };
    return Promise.resolve(value);
  });
  await h.model.load(); h.model.change('model', 'draft');
  [...h.timers.values()][0](); await new Promise(setImmediate);
  assert.equal(h.model.value('model'), 'draft');
  assert.equal(h.model.snapshot.runtime.application.llm.status, 'applied');
  const bad = setup(path => !path ? Promise.reject(new Error('read failure')) : undefined);
  await bad.model.load(); bad.model.change('model', 'bad'); await bad.model.save();
  assert.equal(bad.model.snapshot, null); assert.equal(bad.model.error, 'read failure');
  assert.equal(bad.calls.some(c => c[1] === 'PUT'), false);
});

test('window tabs protect both drafts, reload after discard and route key navigation to raw', async () => {
  let confirm = false, mounted = 0, destroyed = 0, rawLoads = 0, focused;
  const state = { configOpen: false, configSaving: false, configDirty: false, configLoadGeneration: 0,
    dom: { configModal: { dataset: {}, classList: { add() {}, remove() {} } }, configGrid: { classList: { toggle() {} } } } };
  const context = vm.createContext({ state, document: { getElementById: () => null }, window: { confirm: () => confirm },
    t: key => key, escHtml: value => value, mountLlmSettings: () => { mounted++; return { dirty: () => true, destroy: () => { destroyed++; } }; },
    stopConfigRuntimeRefresh() {}, focusConfigEditorKey: key => { focused = key; } });
  vm.runInContext(ui, context);
  context.loadConfig = () => { rawLoads++; return Promise.resolve(); };
  await context.openConfigModal(); assert.equal(mounted, 1); assert.equal(rawLoads, 0);
  await context.switchConfigView('raw'); assert.equal(rawLoads, 0); assert.equal(destroyed, 0);
  confirm = true; await context.switchConfigView('raw'); assert.equal(rawLoads, 1); assert.equal(destroyed, 1);
  state.configDirty = true; confirm = false;
  await context.switchConfigView('llm'); assert.equal(mounted, 1);
  context.closeConfigModal(); assert.equal(state.configOpen, true);
  confirm = true; await context.switchConfigView('llm'); assert.equal(mounted, 2);
  state.configSaving = true; context.closeConfigModal(); await context.switchConfigView('raw'); assert.equal(rawLoads, 1);
  state.configSaving = false; await context.openConfigModal('file.watch.paths');
  assert.equal(focused, 'file.watch.paths'); assert.equal(state.configView, 'raw');
});

test('runtime data is lazy, guards unsaved drafts and clears raw content when closed', async () => {
  let approved = false, storageLoads = 0, mounted = 0, confirmations = 0;
  const storage = { classList: { toggle() {} } };
  const state = { configOpen: false, configSaving: false, configDirty: false,
    dom: { configModal: { dataset: {}, classList: { add() {}, remove() {} } },
      configGrid: { innerHTML: '', classList: { toggle() {} } } } };
  const context = vm.createContext({ state,
    document: { getElementById: id => id === 'runtime-storage' ? storage : null },
    window: { confirm: () => { confirmations++; return approved; } }, t: key => key, escHtml: v => v,
    mountLlmSettings: () => { mounted++; return { dirty: () => true, destroy() {} }; },
    loadRuntimeStorage: () => { storageLoads++; return Promise.resolve(); }, stopRuntimeStorage() {} });
  vm.runInContext(ui, context);
  context.loadConfig = async () => {};
  await context.openConfigModal(); assert.equal(mounted, 1); assert.equal(storageLoads, 0);
  await context.switchConfigView('llm'); assert.equal(confirmations, 0, 'active tab does not discard a draft');
  await context.switchConfigView('storage'); assert.equal(storageLoads, 0); assert.equal(state.configView, 'llm');
  approved = true; await context.switchConfigView('storage');
  assert.equal(storageLoads, 1); assert.equal(state.configView, 'storage');
  assert.equal(state.llmSettingsView, null); assert.equal(state.dom.configGrid.innerHTML, '');
  state.configRawText = 'sensitive'; state.configRawBaseline = 'sensitive';
  context.closeConfigModal(); assert.equal(state.configRawText, ''); assert.equal(state.configRawBaseline, '');
  await context.openConfigModal(); assert.equal(mounted, 2); assert.equal(state.configView, 'llm');
});

test('configuration modal no longer exposes Neo4j sync tab or script', async () => {
  const state = { configOpen: false, configSaving: false, configDirty: false,
    dom: { configModal: { dataset: {}, classList: { add() {}, remove() {} } },
      configGrid: { innerHTML: '', classList: { toggle() {} } } } };
  const context = vm.createContext({ state, document: { getElementById: () => null },
    window: { confirm: () => true }, t: key => key, escHtml: v => v,
    mountLlmSettings: () => ({ dirty: () => true, destroy() {} }),
    loadRuntimeStorage: async () => {} });
  vm.runInContext(ui, context);
  await context.openConfigModal();
  assert.equal(state.configView, 'llm');
  await context.switchConfigView('neo4j');
  assert.equal(state.configView, 'llm', 'removed neo4j view must be ignored without discarding draft');
  const html = fs.readFileSync(new URL('../../main/resources/desktop-ui/index.html', import.meta.url), 'utf8');
  assert.doesNotMatch(html, /data-config-view="neo4j"/);
  assert.doesNotMatch(html, /neo4j-sync\.js/);
});

test('cancelInherit removes a single pending field reset, preserves other drafts and aborts stale probes', async () => {
  let finish;
  const h = setup(path => path === '/test' ? new Promise(resolve => { finish = resolve; }) : undefined);
  await h.model.load();
  h.model.change('model', 'custom-draft');
  h.model.inherit('baseUrl');
  assert.deepEqual(plain(h.model.reset), ['baseUrl']);
  const pending = h.model.run('test');
  const signal = h.calls.at(-1)[3];
  h.model.cancelInherit('baseUrl');
  assert.equal(signal.aborted, true);
  assert.deepEqual(plain(h.model.reset), []);
  assert.equal(h.model.value('model'), 'custom-draft');
  assert.equal(h.model.dirty(), true);
  finish({ ok: true, code: 'success' }); await pending;
  assert.deepEqual(plain(h.model.probe), {});
  h.model.cancelInherit('temperature');
  assert.deepEqual(plain(h.model.reset), []);
});

test('compact card layout styles are scoped to llm-settings without duplicate config-layout overrides', () => {
  const llmCss = fs.readFileSync(new URL('../../main/resources/desktop-ui/llm-settings.css', import.meta.url), 'utf8');
  const layoutCss = fs.readFileSync(new URL('../../main/resources/desktop-ui/config-layout.css', import.meta.url), 'utf8');
  assert.match(llmCss, /@media\s*\(max-width:\s*740px\)/);
  assert.match(llmCss, /@media\s*\(max-width:\s*620px\)/);
  assert.match(llmCss, /\.llm-mode-grid/);
  assert.match(llmCss, /\.llm-preset-bar/);
  assert.match(llmCss, /\.llm-temp-range/);
  assert.match(llmCss, /\.llm-grid-proxy/);
  assert.doesNotMatch(layoutCss, /#llm-runtime\b/);
  assert.doesNotMatch(layoutCss, /\.llm-form-section\b/);
  assert.doesNotMatch(layoutCss, /\.llm-field-grid\b/);
});

test('proxy draft participates in save, probe, reset and stale-request invalidation', async () => {
  let finish;
  const h = setup((path, method) => {
    if (method === 'PUT') return Promise.resolve({ settings: snapshot() });
    if (path === '/test') return new Promise(resolve => { finish = resolve; });
    return undefined;
  });
  await h.model.load();
  assert.equal(h.model.value('proxy'), 'system');
  h.model.change('proxy', 'http://127.0.0.1:7897');
  assert.equal(h.model.dirty(), true);
  const pending = h.model.run('test');
  const sent = h.calls.at(-1)[2];
  const signal = h.calls.at(-1)[3];
  assert.equal(sent.proxy, 'http://127.0.0.1:7897');
  h.model.change('proxy', 'direct');
  assert.equal(signal.aborted, true);
  finish({ ok: true, code: 'success' }); await pending;
  assert.deepEqual(plain(h.model.probe), {});
  await h.model.save();
  assert.deepEqual(plain(h.calls.at(-1)[2]), { updates: { proxy: 'direct' }, reset: [], credential: { action: 'keep' } });
  h.model.inherit('proxy');
  await h.model.run('discover');
  assert.equal('proxy' in h.calls.at(-1)[2], false);
  assert.deepEqual(plain(h.calls.at(-1)[2].reset), ['proxy']);
});
