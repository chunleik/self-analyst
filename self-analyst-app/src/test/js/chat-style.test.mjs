import assert from "node:assert/strict";
import fs from "node:fs";

const styles = fs.readFileSync(
  new URL("../../main/resources/desktop-ui/styles.css", import.meta.url),
  "utf8",
);

function cssRule(selector) {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const match = styles.match(new RegExp(escaped + "\\s*\\{([\\s\\S]*?)\\}"));
  assert.ok(match, `${selector} CSS rule should exist`);
  return match[1];
}

const chatTab = cssRule("#tab-chat");
assert.match(chatTab, /overflow:\s*hidden/, "chat tab must not become the scroll container");

const chatLayout = cssRule(".chat-tab-layout");
assert.match(
  chatLayout,
  /grid-template-rows:\s*minmax\(0,\s*1fr\)/,
  "chat grid row should stay within the available viewport height",
);
assert.match(chatLayout, /overflow:\s*hidden/, "chat grid must contain its independent scrollers");

const chatWorkspace = cssRule(".chat-workspace");
assert.match(chatWorkspace, /min-height:\s*0/, "chat workspace must be allowed to shrink");
assert.match(
  chatWorkspace,
  /overflow:\s*hidden/,
  "chat workspace should keep the composer inside the viewport",
);

const chatThread = cssRule(".chat-thread");
assert.match(chatThread, /overflow-y:\s*auto/, "fallback messages should scroll independently");

const composerTextarea = cssRule(".chat-composer textarea");

const minHeight = composerTextarea.match(/min-height:\s*(\d+)px/);
assert.ok(minHeight, "chat composer textarea should define min-height");
assert.ok(
  Number(minHeight[1]) >= 72,
  "chat composer textarea min-height should leave room for multi-line input",
);

const maxHeight = composerTextarea.match(/max-height:\s*(\d+)px/);
assert.ok(maxHeight, "chat composer textarea should define max-height");
assert.ok(
  Number(maxHeight[1]) >= 180,
  "chat composer textarea max-height should allow comfortable expansion",
);

const html = fs.readFileSync(new URL("../../main/resources/desktop-ui/index.html", import.meta.url), "utf8");
const adapter = fs.readFileSync(new URL("../../main/resources/desktop-ui/deep-chat-adapter.js", import.meta.url), "utf8");
const shell = fs.readFileSync(new URL("../../../../self-analyst-desktop/src-tauri/src/lib.rs", import.meta.url), "utf8");
assert.equal((html.match(/id="chat-tab-input"/g) || []).length, 1, "one shared textarea");
assert.match(html, /id="chat-composer" class="chat-composer"/);
assert.ok(html.indexOf('id="chat-composer"') > html.indexOf('id="chat-fallback-thread"'));
assert.match(adapter, /inputAreaStyle = \{ display: "none" \}/, "component composer hidden through supported API");
assert.match(cssRule(".chat-composer"), /flex-direction:\s*column/);
assert.match(cssRule(".chat-image-composer input[type=file][hidden]"), /display:\s*none/);
assert.match(styles, /:focus-visible/);
assert.match(shell, /disable_drag_drop_handler\(\)/, "Windows DOM file drop must not be intercepted");

assert.ok(html.indexOf('id="chat-image-previews"') < html.indexOf('id="chat-tab-input"'), 'previews precede text input');
assert.match(html, /id="chat-image-previews"[^>]*hidden/);
assert.match(cssRule('.chat-image-previews[hidden]'), /display:\s*none/);
assert.match(cssRule('.chat-image-previews'), /max-height:/);
assert.match(composerTextarea, /outline:\s*none/);
assert.doesNotMatch(styles, /\.chat-composer textarea:focus\s*\{[^}]*outline:\s*(?!none)[1-9]/);
assert.doesNotMatch(styles, /\.chat-composer:has\(textarea:focus-visible\)\s*\{[^}]*outline:\s*(?!none)/);
assert.doesNotMatch(styles, /\.chat-composer:focus-within\s*\{[^}]*border-color:/);
assert.match(cssRule('.chat-composer button:focus-visible'), /outline:\s*2px solid/);

// Progressive narrow-window layout and delete-button clearance (SPEC-CHAT-TAB-002).
assert.match(cssRule('.tab-content'), /height:\s*100%/, 'tab content must match #main-content height');
const sessionItem = cssRule('.chat-session-item');
const sessionPadding = sessionItem.match(/padding:\s*\d+px\s+(\d+)px\s+\d+px\s+\d+px/);
assert.ok(sessionPadding && Number(sessionPadding[1]) >= 32, 'session item must reserve right padding for delete button');
assert.match(chatLayout, /position:\s*relative/, 'chat layout must anchor slide-over drawers');
assert.doesNotMatch(styles, /grid-template-rows:\s*auto\s+1fr\s+auto/, 'narrow layout must not vertically stack three tiers');
assert.doesNotMatch(styles, /\.chat-session-sidebar\s*\{\s*max-height:\s*180px/, 'sidebar must not collapse into a 180px top strip');
assert.doesNotMatch(styles, /\.chat-context-panel\s*\{[^}]*max-height:\s*200px/, 'context panel must not collapse into a 200px bottom strip');
assert.match(html, /id="chat-sessions-toggle-btn"[^>]*aria-controls="chat-session-sidebar"/);
assert.match(html, /id="chat-context-toggle-btn"[^>]*aria-controls="chat-context-panel"/);
assert.match(html, /id="chat-drawer-backdrop"/);

// Polished composer toolbar layout and image attachment affordance (SPEC-CHAT-TAB-015).
const composerToolbar = cssRule('.chat-composer-toolbar');
assert.match(composerToolbar, /justify-content:\s*space-between/);
assert.match(composerToolbar, /flex-wrap:\s*wrap/);
assert.match(cssRule('.chat-composer-actions'), /margin-left:\s*auto/);
const toolbarStart = html.indexOf('class="chat-composer-toolbar"');
const actionsStart = html.indexOf('class="chat-composer-actions"');
const hintStart = html.indexOf('id="chat-composer-hint"');
const sendBtnStart = html.indexOf('id="chat-tab-send-btn"');
assert.ok(toolbarStart > 0 && actionsStart > toolbarStart && hintStart > actionsStart && sendBtnStart > hintStart,
  'shortcut hint should sit inside .chat-composer-actions before the send button');
assert.match(cssRule('.chat-image-error:empty'), /display:\s*none/);
assert.match(cssRule('.chat-image-add-btn'), /height:\s*32px/);
assert.match(cssRule('.chat-composer-send-btn'), /height:\s*32px/);
assert.match(cssRule('.chat-image-preview'), /position:\s*relative/);
assert.match(cssRule('.chat-image-remove-btn'), /position:\s*absolute/);
assert.match(cssRule('.chat-attachment-file'), /display:\s*inline-flex/);
assert.match(cssRule('.chat-file-badge'), /text-transform:\s*uppercase/);
assert.match(cssRule('.chat-file-name'), /text-overflow:\s*ellipsis/);
assert.match(html, /<script src="chat-files\.js"><\/script>/);
