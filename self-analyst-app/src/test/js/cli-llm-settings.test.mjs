import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const uiRoot = new URL('../../main/resources/desktop-ui/', import.meta.url);
const source = fs.readFileSync(new URL('llm-settings.js', uiRoot), 'utf8');
const css = fs.readFileSync(new URL('llm-settings.css', uiRoot), 'utf8');
const plain = value => JSON.parse(JSON.stringify(value));

function snapshot(provider = 'api-key') {
  return {
    protocol: provider === 'cli' ? 'cli' : provider === 'chatgpt' ? 'openai-responses' : 'openai-completions',
    fields: Object.fromEntries(Object.entries({
      provider,
      baseUrl: 'https://api.example.test/v1',
      model: 'api-model',
      temperature: 0.6,
      chatgptAccount: '',
      chatgptModel: 'chatgpt-model',
      cliBackend: 'codex',
      cliCommand: '',
      cliModel: '',
      proxy: 'system',
    }).map(([key, value]) => [key, { effectiveValue: value, savedValue: null, source: 'default' }])),
    credential: { configured: true, source: 'environment', hasUserOverride: false },
    runtime: { application: { llm: { status: 'applied' } } },
  };
}

function setup(handler, initialProvider = 'api-key') {
  const calls = [];
  const timers = new Map();
  let next = 0;
  const context = vm.createContext({
    URL,
    AbortController,
    t: key => key,
    setTimeout: fn => { timers.set(++next, fn); return next; },
    clearTimeout: key => timers.delete(key),
  });
  vm.runInContext(source, context);
  const request = (...args) => {
    calls.push(args);
    if (handler) {
      const res = handler(...args);
      if (res !== undefined) return res;
    }
    if (args[0] === '/presets') return Promise.resolve({ presets: [], cliBackends: [] });
    if (args[0] === '/chatgpt/status') return Promise.resolve({ status: 'signed_out', accounts: [] });
    if (args[0] === '/cli/status') {
      return Promise.resolve({
        backends: [
          { id: 'codex', installed: true, version: '0.179.0', source: 'auto', detectedPath: 'C:\\npm\\codex.cmd' },
          { id: 'antigravity', installed: true, version: '1.6.1', source: 'auto', detectedPath: 'C:\\agy\\agy.exe' },
          { id: 'claude', installed: false, version: '', source: 'auto', detectedPath: '' },
        ],
        active: { id: 'codex', installed: true, version: '0.179.0', source: 'auto', detectedPath: 'C:\\npm\\codex.cmd' },
      });
    }
    return Promise.resolve(snapshot(initialProvider));
  };
  const model = context.createLlmSettingsModel(request, () => {});
  return { model, calls, context };
}

test('switching to CLI mode lazily detects local CLIs, preserves other drafts, and saves CLI fields cleanly', async () => {
  const h = setup((path, method) => method === 'PUT' ? Promise.resolve({ settings: snapshot('cli') }) : undefined);
  await h.model.load();
  // Default api-key mode does not spawn CLI detection on open.
  assert.equal(h.calls.some(c => c[0] === '/cli/status'), false);

  h.model.change('model', 'unsaved-api-model');
  h.model.change('provider', 'cli');
  await new Promise(setImmediate);
  assert.equal(h.calls.some(c => c[0] === '/cli/status'), true);
  assert.equal(h.model.cliStatus.active.version, '0.179.0');
  assert.equal(h.model.value('model'), 'unsaved-api-model');

  h.model.change('cliBackend', 'antigravity');
  h.model.change('cliModel', 'gemini-4-neon-high');
  await h.model.save();
  assert.deepEqual(plain(h.calls.at(-1)[2]), {
    updates: {
      model: 'unsaved-api-model',
      provider: 'cli',
      cliBackend: 'antigravity',
      cliModel: 'gemini-4-neon-high',
    },
    reset: [],
    credential: { action: 'keep' },
  });
});

test('CLI discovery and test forward draft backend/command/model/proxy and discard stale responses', async () => {
  let finishTest;
  const h = setup((path) => {
    if (path === '/cli/models') return Promise.resolve({ ok: true, code: 'success', models: ['gemini-4-neon-high', 'gemini-4-carbon-medium'], latencyMs: 120 });
    if (path === '/cli/test') return new Promise(resolve => { finishTest = resolve; });
  }, 'cli');
  await h.model.load();
  assert.equal(h.calls.some(c => c[0] === '/cli/status'), true);

  h.model.change('cliBackend', 'antigravity');
  h.model.change('proxy', 'http://127.0.0.1:7897');
  await h.model.run('discover');
  assert.deepEqual(plain(h.model.candidates), ['gemini-4-neon-high', 'gemini-4-carbon-medium']);
  assert.deepEqual(plain(h.calls.at(-1)[2]), {
    cliBackend: 'antigravity',
    cliCommand: '',
    proxy: 'http://127.0.0.1:7897',
  });

  const pending = h.model.run('test');
  const signal = h.calls.at(-1)[3];
  assert.deepEqual(plain(h.calls.at(-1)[2]), {
    cliBackend: 'antigravity',
    cliCommand: '',
    cliModel: '',
    proxy: 'http://127.0.0.1:7897',
  });

  // Changing cliBackend while test is in flight aborts and discards late response.
  h.model.change('cliBackend', 'claude');
  assert.equal(signal.aborted, true);
  finishTest({ ok: true, code: 'success', latencyMs: 500 });
  await pending;
  assert.deepEqual(plain(h.model.probe), {});
  assert.deepEqual(plain(h.model.candidates), []);
});

test('CLI probe errors map to localized keys and CSS defines responsive 3-column mode grid', () => {
  const h = setup();
  assert.equal(h.context.cliProbeText({ code: 'cli_auth_required' }), 'llm.cli.error.cli_auth_required');
  assert.equal(h.context.cliProbeText({ code: 'unsupported_discovery' }), 'llm.probe.unsupported_discovery');
  assert.equal(h.context.cliProbeText({ code: 'cliCommand' }), 'error.llmSettings.cliCommand');

  assert.match(css, /\.llm-mode-grid\s*\{[^}]*repeat\(3,\s*minmax\(0,\s*1fr\)\)/);
  assert.match(css, /@media\s*\(max-width:\s*740px\)\s*\{[^}]*\.llm-mode-grid/);

  for (const lang of ['zh', 'en']) {
    const catalog = JSON.parse(fs.readFileSync(new URL(`locales/${lang}.json`, uiRoot), 'utf8'));
    for (const key of [
      'llm.provider.cli', 'llm.provider.cliBadge', 'llm.provider.cliDesc',
      'llm.cliBackend', 'llm.cliCommand', 'llm.cliModel', 'llm.cli.title',
      'llm.cli.disclosure', 'llm.cli.detect', 'llm.cli.installed', 'llm.cli.notInstalled',
      'llm.cli.error.cli_not_found', 'llm.cli.error.cli_auth_required', 'llm.cli.error.cli_timeout',
      'error.llmSettings.cliBackend', 'error.llmSettings.cliCommand', 'error.llmSettings.cliModel',
      'llm.proxy.cliNote',
    ]) {
      assert.equal(typeof catalog[key], 'string', `missing ${key} in ${lang}.json`);
      assert.ok(catalog[key].length > 0, `empty ${key} in ${lang}.json`);
    }
  }
});
