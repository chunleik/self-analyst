"use strict";

var CHAT_FILE_MAX_COUNT = 4;
var CHAT_FILE_MAX_BYTES = 10 * 1024 * 1024;
var CHAT_FILE_MAX_TOTAL_BYTES = 25 * 1024 * 1024;
var CHAT_FILE_EXTENSIONS = [
  "txt", "md", "markdown", "mdx", "mkd", "mdown", "csv", "tsv", "json", "jsonl", "xml",
  "yaml", "yml", "toml", "ini", "conf", "log", "html", "htm",
  "css", "js", "mjs", "ts", "tsx", "jsx", "java", "py", "rs",
  "go", "sql", "sh", "ps1", "c", "cpp", "h", "hpp", "cs", "kt",
  "rb", "php", "pdf", "docx", "xlsx", "pptx",
];
var CHAT_FILE_ACCEPT = "image/png,image/jpeg," + CHAT_FILE_EXTENSIONS.map(function (ext) { return "." + ext; }).join(",");

var chatFileDrafts = Object.create(null);
var chatFileErrors = Object.create(null);
var chatFileLoading = 0;

function chatFileKey() {
  return typeof chatImageKey === "function" ? chatImageKey() : (state.activeChatSessionId || "new");
}
function chatFileDraft(key) { return chatFileDrafts[key || chatFileKey()] || []; }
function chatHasFiles() { return chatFileDraft().length > 0; }
function chatHasAttachments() {
  return (typeof chatHasImages === "function" && chatHasImages()) || chatHasFiles();
}

function isChatImageFile(file) {
  if (!file) return false;
  if (file.type === "image/png" || file.type === "image/jpeg") return true;
  var ext = chatFileExt(file.name);
  return !file.type && (ext === "png" || ext === "jpg" || ext === "jpeg");
}

function chatFileExt(name) {
  var value = String(name || "").trim();
  var dot = value.lastIndexOf(".");
  if (dot <= 0 || dot === value.length - 1) return "";
  return value.slice(dot + 1).toLowerCase();
}

function formatChatFileSize(bytes) {
  var value = Number(bytes || 0);
  if (!Number.isFinite(value) || value < 0) return "";
  if (value < 1024) return value + " B";
  if (value < 1024 * 1024) return (value / 1024).toFixed(1).replace(/\.0$/, "") + " KB";
  return (value / (1024 * 1024)).toFixed(1).replace(/\.0$/, "") + " MB";
}

function chatFileBadgeTone(ext) {
  var lower = String(ext || "").toLowerCase();
  if (lower === "pdf") return "pdf";
  if (lower === "docx") return "doc";
  if (lower === "xlsx" || lower === "csv" || lower === "tsv") return "sheet";
  if (lower === "pptx") return "slide";
  if (lower === "md" || lower === "markdown" || lower === "mdx" || lower === "mkd" || lower === "mdown") return "md";
  return "code";
}

function chatFileBadgeLabel(ext) {
  var lower = String(ext || "").toLowerCase();
  if (lower === "md" || lower === "markdown" || lower === "mkd" || lower === "mdown") return "MD";
  if (lower === "mdx") return "MDX";
  return String(ext || "FILE").toUpperCase().slice(0, 6);
}

function addChatFiles(files) {
  if (state.chatSending) return Promise.resolve();
  var selected = Array.from(files || []);
  if (!selected.length) return Promise.resolve();
  var key = chatFileKey();
  var draft = chatFileDrafts[key] || (chatFileDrafts[key] = []);
  var rejected = 0;
  var reason = "";
  for (var i = 0; i < selected.length; i++) {
    var file = selected[i];
    var ext = chatFileExt(file && file.name);
    var totalBytes = draft.reduce(function (sum, item) { return sum + (item.file && item.file.size || 0); }, 0);
    if (!file || !ext || !CHAT_FILE_EXTENSIONS.includes(ext)) {
      rejected++;
      reason = t("chat.fileUnsupported");
      continue;
    }
    if (draft.length >= CHAT_FILE_MAX_COUNT || !Number.isFinite(file.size) || file.size <= 0 ||
        file.size > CHAT_FILE_MAX_BYTES || totalBytes + file.size > CHAT_FILE_MAX_TOTAL_BYTES) {
      rejected++;
      reason = t("chat.fileLimits");
      continue;
    }
    draft.push({ file: file, name: String(file.name), ext: ext, size: file.size });
  }
  chatFileErrors[key] = rejected ? t("chat.fileRejected").replace("{count}", rejected) + " · " + reason : "";
  if (!rejected && typeof chatImageErrors !== "undefined") chatImageErrors[key] = "";
  if (typeof renderChatImages === "function") renderChatImages();
  return Promise.resolve();
}

function addChatAttachments(files) {
  if (state.chatSending) return Promise.resolve();
  var selected = Array.from(files || []);
  if (!selected.length) return Promise.resolve();
  var images = [];
  var docs = [];
  for (var i = 0; i < selected.length; i++) {
    var item = selected[i];
    if (isChatImageFile(item)) images.push(item);
    else docs.push(item);
  }
  var tasks = [];
  if (images.length && typeof addChatImages === "function") tasks.push(addChatImages(images));
  if (docs.length) tasks.push(addChatFiles(docs));
  return Promise.all(tasks);
}

function releaseChatFile(item, sent) {
  if (!sent && item && item.uploaded && api && typeof api.deleteChatFile === "function") {
    api.deleteChatFile(item.session, item.uploaded.id).catch(function () {});
  }
}

function clearChatFiles(key, sent) {
  key = key || chatFileKey();
  chatFileDraft(key).forEach(function (item) { releaseChatFile(item, sent); });
  delete chatFileDrafts[key];
  delete chatFileErrors[key];
}

function removeChatFile(key, index) {
  if (state.chatSending) return;
  var draft = chatFileDraft(key);
  if (!draft[index]) return;
  releaseChatFile(draft.splice(index, 1)[0], false);
  delete chatFileErrors[key];
  if (typeof renderChatImages === "function") renderChatImages();
  var bar = document.getElementById("chat-composer");
  if (key === chatFileKey() && bar) {
    var next = bar.querySelector('[data-remove-file="' + Math.min(index, draft.length - 1) + '"]') ||
      bar.querySelector("[data-add-image]");
    if (next) next.focus();
  }
}

async function uploadChatFiles(session, draft) {
  var ids = [];
  for (var i = 0; i < draft.length; i++) {
    var item = draft[i];
    if (!item.uploaded || item.session !== session || Date.now() - item.uploadedAt > 23 * 3600000) {
      item.uploaded = await api.uploadChatFile(session, item.file);
      item.session = session;
      item.uploadedAt = Date.now();
    }
    ids.push(item.uploaded.id);
  }
  return ids;
}

function chatFilePreviewHtml(draft, disabled, removeIcon) {
  return (draft || []).map(function (item, index) {
    var extLabel = chatFileBadgeLabel(item.ext);
    var tone = chatFileBadgeTone(item.ext);
    var sizeText = formatChatFileSize(item.size);
    var tooltip = item.name + (sizeText ? " (" + sizeText + ")" : "");
    var removeLabel = t("chat.removeFile") + " " + item.name;
    return '<div class="chat-image-preview chat-attachment-file" title="' + escHtml(tooltip) + '">' +
      '<span class="chat-file-badge chat-file-badge-' + escHtml(tone) + '">' + escHtml(extLabel) + '</span>' +
      '<span class="chat-file-name">' + escHtml(item.name) + '</span>' +
      '<button type="button" class="chat-image-remove-btn" data-remove-file="' + index + '"' + disabled +
      ' aria-label="' + escHtml(removeLabel) + '" title="' + escHtml(removeLabel) + '">' + removeIcon + '</button></div>';
  }).join("");
}

function chatFileHtml(message) {
  var list = message && Array.isArray(message.files) ? message.files : [];
  if (!list.length) return "";
  var badgeColors = {
    pdf: "#c83e37",
    doc: "#2f62bd",
    sheet: "#1d7a4c",
    slide: "#c26a1b",
    md: "#4f46e5",
    code: "#5f728f",
  };
  var chips = list.map(function (file) {
    var name = String(file && file.filename || "");
    var rawExt = String(file && file.ext || chatFileExt(name) || "FILE");
    var ext = chatFileBadgeLabel(rawExt);
    var color = badgeColors[chatFileBadgeTone(rawExt)] || badgeColors.code;
    var sizeText = formatChatFileSize(file && file.size);
    var title = name + (sizeText ? " (" + sizeText + ")" : "");
    return '<span class="chat-message-file" title="' + escHtml(title) + '"' +
      ' style="display:inline-flex;align-items:center;gap:6px;max-width:220px;padding:4px 8px;margin:4px 6px 2px 0;border-radius:8px;border:1px solid rgba(15,23,42,0.12);background:rgba(255,255,255,0.9);color:#172033;font-size:12px;line-height:1.2;vertical-align:middle;">' +
      '<span style="display:inline-block;padding:2px 5px;border-radius:4px;background:' + color + ';color:#fff;font-size:10px;font-weight:700;letter-spacing:0.02em;flex-shrink:0;">' + escHtml(ext) + '</span>' +
      '<span style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-weight:500;">' + escHtml(name) + '</span></span>';
  }).join("");
  return '<div class="chat-message-files" style="display:flex;flex-wrap:wrap;gap:4px;margin-top:4px;">' + chips + '</div>';
}

api.uploadChatFile = function (session, file) {
  return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(session) + "/files", {
    method: "POST",
    headers: {
      "Content-Type": (file && file.type) || "application/octet-stream",
      "X-File-Name": encodeURIComponent(String(file && file.name || "attachment.txt")),
    },
    body: file,
  }).then(function (response) { return chatJsonResponse(response, t("chat.fileInvalid")); });
};

api.deleteChatFile = function (session, id) {
  return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(session) + "/files/" + encodeURIComponent(id),
    { method: "DELETE" });
};
