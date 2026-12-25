import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const ui = new URL('../../main/resources/desktop-ui/', import.meta.url);

function setup() {
  const revoked = [], uploads = [], fileUploads = [], fileDeletes = [], listeners = {};
  const session = { id: 'a'.repeat(32), messagesLoaded: true, messages: [] };
  const elements = {};
  let barHtml = '', previewsHtml = '';
  const control = (name) => ({ focus() { box.document.activeElement = this; }, click() { this.clicked = true; }, name });
  const input = control('input');
  const add = control('add');
  elements.input = input;
  elements['[data-add-image]'] = add;
  const bar = {
    get innerHTML() { return barHtml; },
    set innerHTML(value) { barHtml = value; },
    querySelector(selector) { return elements[selector] || null; },
    querySelectorAll() { return []; },
  };
  const previews = {
    hidden: true,
    get innerHTML() { return previewsHtml; },
    set innerHTML(value) { previewsHtml = value; },
    querySelectorAll() { return []; },
  };
  const composer = control('composer');

  const box = vm.createContext({
    console, Promise, Date,
    state: { tab: 'chat', activeChatSessionId: session.id, chatSending: false, dom: { chatTabInput: { value: '' } } },
    api: {}, API_BASE: '',
    document: {
      getElementById(id) {
        if (id === 'chat-image-composer') return bar;
        if (id === 'chat-image-previews') return previews;
        if (id === 'chat-composer') return bar;
        if (id === 'chat-tab-input') return composer;
        return null;
      },
      addEventListener(name, handler) { (listeners[name] ||= []).push(handler); },
    },
    updateChatComposerState() {},
    URL: { createObjectURL(f) { return 'blob:' + f.name; }, revokeObjectURL(url) { revoked.push(url); } },
    Image: class { naturalWidth = 10; naturalHeight = 10; set src(v) { queueMicrotask(() => this.onload()); } },
    t(key) { return key; },
    escHtml: (value) => String(value).replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;'),
  });
  vm.runInContext(fs.readFileSync(new URL('chat-files.js', ui), 'utf8'), box);
  vm.runInContext(fs.readFileSync(new URL('chat-images.js', ui), 'utf8'), box);
  box.api.uploadChatImage = async (id, file) => { uploads.push([id, file.name]); return { id: 'img-' + file.name }; };
  box.api.deleteChatImage = async () => {};
  box.api.uploadChatFile = async (id, file) => { fileUploads.push([id, file.name]); return { id: 'file-' + file.name }; };
  box.api.deleteChatFile = async (id, fid) => { fileDeletes.push([id, fid]); };
  return { box, bar, previews, session, uploads, fileUploads, fileDeletes, listeners, revoked };
}

test('mixed image and file attachments render thumbnails and file chips together', async () => {
  const { box, bar, previews } = setup();
  await box.addChatAttachments([
    { name: 'shot.png', type: 'image/png', size: 2048 },
    { name: 'Q4_Report.pdf', type: 'application/pdf', size: 12000 },
    { name: 'notes.md', type: 'text/markdown', size: 512 },
  ]);
  assert.equal(box.chatImageDraft().length, 1);
  assert.equal(box.chatFileDraft().length, 2);
  assert.equal(box.chatHasAttachments(), true);
  assert.equal(previews.hidden, false);
  assert.match(bar.innerHTML, /aria-label="chat.addAttachment"/);
  assert.match(bar.innerHTML, /chat\.attachmentCount/);
  assert.match(previews.innerHTML, /class="chat-image-preview chat-attachment-image"/);
  assert.match(previews.innerHTML, /class="chat-image-preview chat-attachment-file"/);
  assert.match(previews.innerHTML, /class="chat-file-badge chat-file-badge-pdf">PDF<\/span>/);
  assert.match(previews.innerHTML, /class="chat-file-name">Q4_Report\.pdf<\/span>/);
  assert.match(previews.innerHTML, /data-remove-file="0"/);
});

test('file validation rejects unsupported extensions and size limits while preserving valid drafts', async () => {
  const { box } = setup();
  await box.addChatFiles([
    { name: 'ok.txt', type: 'text/plain', size: 100 },
    { name: 'bad.exe', type: 'application/octet-stream', size: 100 },
    { name: 'huge.pdf', type: 'application/pdf', size: 11 * 1024 * 1024 },
  ]);
  assert.equal(box.chatFileDraft().length, 1);
  assert.equal(box.chatFileDraft()[0].name, 'ok.txt');
  assert.match(box.chatFileErrors[box.chatFileKey()], /chat\.fileRejected/);
});

test('file-only sends upload files, bind fileIds, isolate sessions, and render sent chips', async () => {
  const { box, session, fileUploads } = setup();
  vm.runInContext(fs.readFileSync(new URL('chat.js', ui), 'utf8'), box);
  Object.assign(box, {
    renderChatTab() {}, invalidateChatSessionLoads() {}, noteChatSessionMutation() {}, resortChatSessions() {},
    ensureActiveChatSession: async () => session, ensureSessionMessagesLoaded: async () => session,
    buildChatContext: () => null, syncSessionMessageCache() {}, backfillSessionTitle() {},
    refreshCanonicalSession: async () => session, refreshChatSessionListIfNeeded: async () => {},
    findSessionMessage: () => null,
  });
  await box.addChatFiles([{ name: 'spec.docx', type: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', size: 4096 }]);
  let appended;
  box.api.appendMessages = async (id, payload) => {
    appended = payload.messages;
    return payload.messages.map((m, i) => ({ ...m, id: 'm-' + i }));
  };
  box.api.postChat = async () => ({ response: 'analyzed' });
  box.api.updateMessage = async (id, mid, m) => ({ ...m, id: mid });
  box.requireChatExecutionResponse = async () => ({ payload: {}, content: 'analyzed' });

  const outcome = await box.sendChatTabMessage();
  assert.equal(outcome.inputPersisted, true);
  assert.equal(fileUploads.length, 1);
  assert.deepEqual(Array.from(appended[0].fileIds), ['file-spec.docx']);
  assert.equal(box.chatFileDraft().length, 0);

  const rendered = box.chatImageHtml({
    images: [],
    files: [{ id: '1'.repeat(32), filename: 'spec.docx', ext: 'docx', size: 4096 }],
  });
  assert.match(rendered, /chat-message-file/);
  assert.match(rendered, /DOCX/);
  assert.match(rendered, /spec\.docx/);
});

test('pasting markdown files and rendering markdown/mdx badges works cleanly', async () => {
  const { box, previews, listeners } = setup();
  box.renderChatImages();
  const pasteEvent = {
    target: { id: 'chat-tab-input' },
    composedPath() { return [this.target]; },
    clipboardData: {
      files: [
        { name: 'README.markdown', type: 'text/markdown', size: 320 },
        { name: 'component.mdx', type: '', size: 480 },
      ],
    },
    prevented: false,
    preventDefault() { this.prevented = true; },
    stopImmediatePropagation() {},
  };
  listeners.paste[0](pasteEvent);
  await Promise.resolve();
  assert.equal(pasteEvent.prevented, true);
  assert.equal(box.chatFileDraft().length, 2);
  assert.equal(box.chatImageErrors[box.chatImageKey()] || '', '');
  assert.match(previews.innerHTML, /class="chat-file-badge chat-file-badge-md">MD<\/span>/);
  assert.match(previews.innerHTML, /class="chat-file-badge chat-file-badge-md">MDX<\/span>/);
});
