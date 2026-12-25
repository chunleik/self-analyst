"use strict";

var chatImageDrafts = Object.create(null);
var chatImageGenerations = Object.create(null);
var chatImageQueues = Object.create(null);
var chatImageErrors = Object.create(null);
var chatImagePasteBound = false;
var chatImageLoading = 0;
var chatImageBlobCache = Object.create(null);
var chatImageBlobPending = Object.create(null);
var CHAT_IMAGE_URL_RE = /^\/desktop\/chat\/sessions\/([a-f0-9]{32})\/images\/[a-f0-9]{32}$/;
function chatImageKey() { return state.activeChatSessionId || "new"; }
function chatImageDraft(key) { return chatImageDrafts[key || chatImageKey()] || []; }
function chatHasImages() { return chatImageDraft().length > 0; }

function addChatImages(files) {
  if (state.chatSending) return Promise.resolve();
  var key = chatImageKey();
  var generation = chatImageGenerations[key] || 0;
  var selected = Array.from(files || []);
  if (!selected.length) return Promise.resolve();
  chatImageLoading++;
  renderChatImages();
  var queued = (chatImageQueues[key] || Promise.resolve()).then(async function () {
    if ((chatImageGenerations[key] || 0) !== generation) return;
    var draft = chatImageDrafts[key] || (chatImageDrafts[key] = []);
    var rejected = 0;
    var reason = "";
    for (var file of selected) {
      if ((chatImageGenerations[key] || 0) !== generation || chatImageDrafts[key] !== draft) break;
      var url = null;
      try {
        var bytes = draft.reduce(function (sum, item) { return sum + item.file.size; }, 0);
        if (!file || !["image/png", "image/jpeg"].includes(file.type)) throw new Error(t("chat.imageDropInvalid"));
        if (draft.length >= 4 || !Number.isFinite(file.size) || file.size <= 0 ||
            file.size > 5 * 1024 * 1024 || bytes + file.size > 20 * 1024 * 1024) throw new Error(t("chat.imageLimits"));
        url = URL.createObjectURL(file);
        var size = await new Promise(function (resolve, reject) {
          var image = new Image();
          image.onload = function () { resolve(image.naturalWidth * image.naturalHeight); };
          image.onerror = function () { reject(new Error(t("chat.imageInvalid"))); };
          image.src = url;
        });
        if ((chatImageGenerations[key] || 0) !== generation || chatImageDrafts[key] !== draft) {
          URL.revokeObjectURL(url);
          break;
        }
        if (!Number.isFinite(size) || size <= 0 || size > 20000000) throw new Error(t("chat.imageLimits"));
        draft.push({ file: file, url: url });
      } catch (error) {
        if (url) URL.revokeObjectURL(url);
        rejected++;
        reason = error.message || t("chat.imageInvalid");
      }
    }
    if ((chatImageGenerations[key] || 0) === generation && chatImageDrafts[key] === draft) {
      chatImageErrors[key] = rejected ? t("chat.imageRejected").replace("{count}", rejected) + " · " + reason : "";
    }
  }).finally(function () {
    chatImageLoading--;
    if (chatImageQueues[key] === queued) delete chatImageQueues[key];
    renderChatImages();
  });
  chatImageQueues[key] = queued;
  return queued;
}

function releaseChatImage(item, sent) {
  URL.revokeObjectURL(item.url);
  if (!sent && item.uploaded) api.deleteChatImage(item.session, item.uploaded.id).catch(function () {});
}

function clearChatImages(key, sent) {
  key = key || chatImageKey();
  chatImageGenerations[key] = (chatImageGenerations[key] || 0) + 1;
  chatImageDraft(key).forEach(function (item) { releaseChatImage(item, sent); });
  delete chatImageDrafts[key];
  delete chatImageErrors[key];
}

function removeChatImage(key, index) {
  if (state.chatSending) return;
  var draft = chatImageDraft(key);
  if (!draft[index]) return;
  chatImageGenerations[key] = (chatImageGenerations[key] || 0) + 1;
  releaseChatImage(draft.splice(index, 1)[0], false);
  delete chatImageErrors[key];
  renderChatImages();
  var bar = document.getElementById("chat-composer");
  if (key === chatImageKey() && bar) {
    var next = bar.querySelector('[data-remove-image="' + Math.min(index, draft.length - 1) + '"]') ||
      bar.querySelector("[data-add-image]");
    if (next) next.focus();
  }
}

async function uploadChatImages(session, draft) {
  var ids = [];
  for (var item of draft) {
    if (!item.uploaded || item.session !== session || Date.now() - item.uploadedAt > 23 * 3600000) {
      item.uploaded = await api.uploadChatImage(session, item.file);
      item.session = session;
      item.uploadedAt = Date.now();
    }
    ids.push(item.uploaded.id);
  }
  return ids;
}

function chatImageNeedsAuthFetch() {
  return typeof window !== "undefined" && !!window.__SELF_ANALYST_DESKTOP__ && typeof fetch === "function";
}

function revokeChatSessionImageBlobs(sessionId) {
  if (!sessionId) return;
  Object.keys(chatImageBlobCache).forEach(function (rawUrl) {
    var entry = chatImageBlobCache[rawUrl];
    if (entry && entry.session === sessionId) {
      if (typeof URL !== "undefined" && typeof URL.revokeObjectURL === "function") {
        URL.revokeObjectURL(entry.blobUrl);
      }
      delete chatImageBlobCache[rawUrl];
    }
  });
}

function chatImageHtml(message) {
  var needsAuth = chatImageNeedsAuthFetch();
  var imagesHtml = (message.images || []).filter(function (image) {
    return image && CHAT_IMAGE_URL_RE.test(image.url);
  }).map(function (image) {
    var cached = chatImageBlobCache[image.url];
    var srcAttr = cached
      ? ' src="' + escHtml(cached.blobUrl) + '"'
      : (needsAuth ? "" : ' src="' + escHtml(image.url) + '"');
    return '<img class="chat-message-image" style="max-width:240px;max-height:180px;object-fit:contain;border-radius:8px;display:block;margin:4px 0;color:#526071;"' +
      srcAttr + ' data-chat-image-src="' + escHtml(image.url) + '" alt="' + escHtml(t("chat.imagePreview")) + '" loading="lazy">';
  }).join("");
  var filesHtml = typeof chatFileHtml === "function" ? chatFileHtml(message) : "";
  return imagesHtml + filesHtml;
}

function hydrateChatMessageImages() {
  if (typeof fetch !== "function" || typeof URL === "undefined" || typeof URL.createObjectURL !== "function") return;
  var needsAuth = chatImageNeedsAuthFetch();
  var deepSurface = typeof deepChatElement === "function" && deepChatElement();
  var roots = [typeof document !== "undefined" ? document : null, deepSurface && deepSurface.shadowRoot].filter(Boolean);
  roots.forEach(function (root) {
    if (typeof root.querySelectorAll !== "function") return;
    root.querySelectorAll("img.chat-message-image[data-chat-image-src]").forEach(function (img) {
      var rawUrl = img.getAttribute("data-chat-image-src");
      if (!rawUrl || !CHAT_IMAGE_URL_RE.test(rawUrl)) return;
      var cached = chatImageBlobCache[rawUrl];
      if (cached) {
        if (img.getAttribute("src") !== cached.blobUrl) img.src = cached.blobUrl;
        return;
      }
      if (!needsAuth && img.getAttribute("src")) return;
      var pending = chatImageBlobPending[rawUrl];
      if (!pending) {
        var match = rawUrl.match(CHAT_IMAGE_URL_RE);
        var sessionId = match ? match[1] : "";
        pending = fetch(API_BASE + rawUrl, { cache: "no-store" })
          .then(function (resp) {
            if (!resp || !resp.ok) throw new Error("HTTP " + (resp && resp.status));
            return resp.blob();
          })
          .then(function (blob) {
            var blobUrl = URL.createObjectURL(blob);
            chatImageBlobCache[rawUrl] = { blobUrl: blobUrl, session: sessionId };
            return blobUrl;
          })
          .finally(function () {
            delete chatImageBlobPending[rawUrl];
          });
        chatImageBlobPending[rawUrl] = pending;
      }
      pending.then(function (blobUrl) {
        if (img.getAttribute("data-chat-image-src") === rawUrl) {
          img.alt = t("chat.imagePreview");
          img.src = blobUrl;
        }
      }).catch(function () {
        if (img.getAttribute("data-chat-image-src") === rawUrl) {
          img.alt = t("chat.imageUnavailable");
        }
      });
    });
  });
}

function chatImageEventPath(event) {
  return typeof event.composedPath === "function" ? event.composedPath() : [event.target];
}

function bindChatImageInputs() {
  if (chatImagePasteBound || !document.addEventListener) return;
  chatImagePasteBound = true;
  document.addEventListener("paste", function (event) {
    if (state.tab !== "chat" || !chatImageEventPath(event).some(function (node) {
      return node && node.id === "chat-tab-input";
    })) return;
    var files = Array.from(event.clipboardData && event.clipboardData.files || []);
    if (!files.length) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    if (typeof addChatAttachments === "function") addChatAttachments(files);
    else addChatImages(files);
  }, true);
  document.addEventListener("dragover", function (event) {
    if (state.tab !== "chat" || !chatImageEventPath(event).some(function (node) {
      return node && node.id === "chat-composer";
    })) return;
    var types = Array.from(event.dataTransfer && event.dataTransfer.types || []);
    if (types.includes("Files") || types.includes("text/uri-list")) {
      event.preventDefault();
      if (event.dataTransfer) event.dataTransfer.dropEffect = state.chatSending ? "none" : "copy";
    }
  });
  document.addEventListener("drop", function (event) {
    if (state.tab !== "chat" || !chatImageEventPath(event).some(function (node) {
      return node && node.id === "chat-composer";
    })) return;
    var transfer = event.dataTransfer;
    var files = Array.from(transfer && transfer.files || []);
    var types = Array.from(transfer && transfer.types || []);
    var items = Array.from(transfer && transfer.items || []);
    if (!files.length && !types.includes("Files") && !types.includes("text/uri-list")) return;
    event.preventDefault();
    event.stopPropagation();
    if (state.chatSending) return;
    var directory = items.some(function (item) {
      var entry = typeof item.webkitGetAsEntry === "function" && item.webkitGetAsEntry();
      return entry && entry.isDirectory;
    });
    if (directory || !files.length) {
      chatImageErrors[chatImageKey()] = t("chat.imageDropInvalid");
      renderChatImages();
      return;
    }
    if (typeof addChatAttachments === "function") addChatAttachments(files);
    else addChatImages(files);
  });
}

function renderChatImages() {
  if (typeof updateChatComposerState === "function") updateChatComposerState();
  bindChatImageInputs();
  var bar = document.getElementById("chat-image-composer");
  var previews = document.getElementById("chat-image-previews");
  if (!bar || !previews) return;
  var deepSurface = typeof deepChatElement === "function" && deepChatElement();
  [document, deepSurface && deepSurface.shadowRoot].filter(Boolean).forEach(function (root) {
    if (root.chatImageErrorsBound || !root.addEventListener) return;
    root.chatImageErrorsBound = true;
    root.addEventListener("error", function (event) {
      var image = event.target;
      if (image && image.classList && image.classList.contains("chat-message-image")) image.alt = t("chat.imageUnavailable");
    }, true);
  });
  var key = chatImageKey();
  var draft = chatImageDraft(key);
  var fileDraft = typeof chatFileDraft === "function" ? chatFileDraft(key) : [];
  var fileLoading = typeof chatFileLoading !== "undefined" && chatFileLoading > 0;
  var disabled = state.chatSending || chatImageLoading || fileLoading ? " disabled" : "";
  var hasFileSupport = typeof chatFileDraft === "function";
  var addKey = hasFileSupport ? "chat.addAttachment" : "chat.addImage";
  var acceptAttr = typeof CHAT_FILE_ACCEPT === "string" ? CHAT_FILE_ACCEPT : "image/png,image/jpeg";
  var totalCount = draft.length + fileDraft.length;
  var countText = totalCount
    ? (hasFileSupport ? t("chat.attachmentCount").replace("{count}", totalCount) : t("chat.imageCount").replace("{count}", draft.length))
    : "";
  var fileError = typeof chatFileErrors !== "undefined" ? (chatFileErrors[key] || "") : "";
  var combinedError = [chatImageErrors[key] || "", fileError].filter(Boolean).join(" · ");
  var addIcon = hasFileSupport
    ? '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21.44 11.05l-9.19 9.19a6 6 0 0 1-8.49-8.49l9.19-9.19a4 4 0 0 1 5.66 5.66l-9.2 9.19a2 2 0 0 1-2.83-2.83l8.49-8.48"/></svg>'
    : '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="3" width="18" height="18" rx="2" ry="2"/><circle cx="8.5" cy="8.5" r="1.5"/><polyline points="21 15 16 10 5 21"/></svg>';
  var html = '<div class="chat-image-tools"><button type="button" class="btn btn-outline chat-image-add-btn" data-add-image' + disabled +
    ' aria-label="' + escHtml(t(addKey)) + '" title="' + escHtml(t(addKey)) + '">' + addIcon +
    '<span class="chat-image-add-label">' + escHtml(t(addKey)) + '</span></button>' +
    '<input type="file" accept="' + escHtml(acceptAttr) + '" multiple hidden tabindex="-1"' + disabled + '>' +
    (countText ? '<span class="chat-image-count">' + escHtml(countText) + '</span>' : '') + '</div><div class="chat-image-error" role="status" aria-live="polite">' +
    escHtml(combinedError) + '</div>';
  var removeIcon = '<svg width="11" height="11" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>';
  var previewHtml = draft.map(function (item, index) {
    var removeLabel = t("chat.removeImage") + " " + (index + 1);
    return '<div class="chat-image-preview chat-attachment-image"><img src="' + escHtml(item.url) + '" alt="' + escHtml(t("chat.imagePreview")) + ' ' + (index + 1) +
        '"><button type="button" class="chat-image-remove-btn" data-remove-image="' + index + '"' + disabled + ' aria-label="' +
        escHtml(removeLabel) + '" title="' + escHtml(removeLabel) + '">' + removeIcon + '</button></div>';
  }).join("") + (typeof chatFilePreviewHtml === "function" ? chatFilePreviewHtml(fileDraft, disabled, removeIcon) : "");
  previews.hidden = totalCount === 0;
  if (previews.chatImageSignature !== key + previewHtml) {
    previews.chatImageSignature = key + previewHtml;
    previews.innerHTML = previewHtml;
    previews.querySelectorAll("[data-remove-image]").forEach(function (button) {
      button.onclick = function () { removeChatImage(key, Number(button.dataset.removeImage)); };
    });
    previews.querySelectorAll("[data-remove-file]").forEach(function (button) {
      button.onclick = function () { removeChatFile(key, Number(button.dataset.removeFile)); };
    });
  }
  // Streaming renders must not replace unchanged focused controls.
  if (bar.chatImageSignature === key + html) return;
  bar.chatImageSignature = key + html;
  var active = document.activeElement;
  var focusedAdd = active && active === bar.querySelector("[data-add-image]");
  bar.innerHTML = html;
  var input = bar.querySelector("input");
  var add = bar.querySelector("[data-add-image]");
  add.onclick = function () { input.click(); };
  function focusComposer() {
    if (key !== chatImageKey()) return;
    var composer = document.getElementById("chat-tab-input");
    if (composer && !composer.disabled) composer.focus();
  }
  input.onchange = function (event) {
    if (key !== chatImageKey()) return;
    var files = Array.from(event.target.files || []);
    event.target.value = "";
    if (typeof addChatAttachments === "function") addChatAttachments(files);
    else addChatImages(files);
    focusComposer();
  };
  input.oncancel = focusComposer;
  if (focusedAdd && !add.disabled) add.focus();
}

api.uploadChatImage = function (session, file) {
  return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(session) + "/images", {
    method: "POST", headers: { "Content-Type": file.type }, body: file,
  }).then(function (response) { return chatJsonResponse(response, t("chat.imageInvalid")); });
};
api.deleteChatImage = function (session, id) {
  return fetch(API_BASE + "/desktop/chat/sessions/" + encodeURIComponent(session) + "/images/" + encodeURIComponent(id),
    { method: "DELETE" });
};
