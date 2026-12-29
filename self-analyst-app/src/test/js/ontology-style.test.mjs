import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';

const read = name => fs.readFileSync(new URL(`../../main/resources/desktop-ui/${name}`, import.meta.url), 'utf8');
const styles = read('ontology.css');
const script = read('ontology.js');

test('knowledge styles only use design tokens defined by the shared theme', () => {
  const root = read('styles.css').match(/:root\s*\{([\s\S]*?)\}/)[1];
  const defined = new Set([...root.matchAll(/(--[\w-]+)\s*:/g)].map(m => m[1]));
  const used = new Set([...styles.matchAll(/var\((--[\w-]+)/g)].map(m => m[1]));
  for (const name of used) assert.ok(defined.has(name), `${name} is not defined in styles.css`);
  assert.doesNotMatch(styles, /#[0-9a-fA-F]{3,8}\b/, 'colors must come from theme variables');
});

test('every knowledge class set by the script has a style rule', () => {
  const ids = new Set(['knowledge-root', 'knowledge-message']);
  const classes = new Set([...script.matchAll(/"((?:btn [\w -]*)?knowledge-[\w -]+)"/g)]
    .flatMap(m => m[1].split(' ')).filter(name => name.startsWith('knowledge-') && !ids.has(name)));
  assert.ok(classes.size >= 15);
  for (const name of classes) assert.ok(styles.includes('.' + name), `.${name} has no style rule`);
});

test('inline organizer layout, hidden guards, focus outlines, and narrow breakpoint rules exist', () => {
  assert.match(styles, /\.knowledge-organizer\s*\{[^}]*display:\s*flex/);
  assert.doesNotMatch(styles, /\.knowledge-drawer-backdrop\b/);
  assert.doesNotMatch(styles, /\.knowledge-projects\b/);
  assert.doesNotMatch(styles, /\.knowledge-period-help\b/);
  assert.match(styles, /\.knowledge-inferred-strip\s*\{/);
  const undoRule = styles.match(/\.knowledge-undo-bar\s*\{([^}]*)\}/);
  assert.ok(undoRule, '.knowledge-undo-bar rule must exist');
  assert.doesNotMatch(undoRule[1], /--green\b|--green-dim\b/, 'undo bar should not clash with green offline badge');
  assert.match(styles, /\.knowledge-page button:focus-visible[^{]*\{[^}]*outline:\s*2px solid var\(--accent\)/);
  for (const selector of ['.knowledge-undo-bar[hidden]', '.knowledge-warning[hidden]', '.knowledge-rules-panel[hidden]', '.knowledge-help-panel[hidden]']) {
    const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    assert.match(styles, new RegExp(escaped + '[^{]*\\{[^}]*display:\\s*none'));
  }
  const narrow = styles.slice(styles.indexOf('@media (max-width: 650px)'));
  assert.match(narrow, /\.knowledge-page\s*\{/);
  assert.match(narrow, /\.knowledge-organizer\s*\{/);
});
