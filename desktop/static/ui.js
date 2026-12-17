// Small helpers shared by every page: escaping, icons, server calls, messages, dialogs.
"use strict";

const $ = (id) => document.getElementById(id);

function esc(value) {
  return String(value ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

const ICON_PATHS = {
  inbox: '<path d="M22 12h-6l-2 3h-4l-2-3H2"/><path d="M5.5 5h13l3.5 7v6a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-6z"/>',
  pipeline: '<rect x="3" y="4" width="5" height="16" rx="1.5"/><rect x="10" y="4" width="5" height="11" rx="1.5"/><rect x="17" y="4" width="4" height="7" rx="1.5"/>',
  you: '<circle cx="12" cy="8" r="4"/><path d="M4 21a8 8 0 0 1 16 0"/>',
  search: '<circle cx="11" cy="11" r="7"/><path d="m21 21-4.3-4.3"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  open: '<path d="M14 4h6v6"/><path d="M20 4 10 14"/><path d="M19 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1h5"/>',
  more: '<circle cx="12" cy="5" r="1.4"/><circle cx="12" cy="12" r="1.4"/><circle cx="12" cy="19" r="1.4"/>',
  back: '<path d="M19 12H5"/><path d="m11 6-6 6 6 6"/>',
  chevDown: '<path d="m6 9 6 6 6-6"/>',
  chevUp: '<path d="m6 15 6-6 6 6"/>',
  chevRight: '<path d="m9 6 6 6-6 6"/>',
  sparkle: '<path d="M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9z"/><path d="M19 15l.8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8z"/>',
  send: '<path d="M4 12 20 4l-6 16-3-7z"/><path d="m11 13 9-9"/>',
  close: '<path d="M6 6l12 12M18 6 6 18"/>',
  check: '<path d="m5 12 5 5 9-10"/>',
  doc: '<path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z"/><path d="M14 3v5h5"/><path d="M9 13h6M9 17h6"/>',
  person: '<rect x="3" y="4" width="18" height="16" rx="2"/><circle cx="9" cy="11" r="2.5"/><path d="M5 17a4 4 0 0 1 8 0M15 9h3M15 13h3"/>',
  note: '<path d="M5 4h14v11l-5 5H5z"/><path d="M14 20v-5h5"/><path d="M8 9h8M8 13h4"/>',
  answers: '<path d="M4 5h16v11H9l-5 4z"/><path d="M8 9h8M8 12h5"/>',
  block: '<circle cx="12" cy="12" r="9"/><path d="m5.6 5.6 12.8 12.8"/>',
  phone: '<rect x="7" y="2" width="10" height="20" rx="2"/><path d="M11 18h2"/>',
  sliders: '<path d="M4 7h10M18 7h2M4 17h4M12 17h8"/><circle cx="16" cy="7" r="2"/><circle cx="10" cy="17" r="2"/>',
  key: '<circle cx="8" cy="15" r="4"/><path d="m11 12 9-9M17 6l3 3M14 9l2 2"/>',
  copy: '<rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15V5a1 1 0 0 1 1-1h10"/>',
  edit: '<path d="M4 20h4L19 9l-4-4L4 16z"/><path d="m13 7 4 4"/>',
  trash: '<path d="M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3"/>',
  stop: '<rect x="6" y="6" width="12" height="12" rx="2"/>',
  refresh: '<path d="M20 11a8 8 0 0 0-14.9-3M4 5v4h4"/><path d="M4 13a8 8 0 0 0 14.9 3M20 19v-4h-4"/>',
  up: '<path d="M12 19V5"/><path d="m6 11 6-6 6 6"/>',
  down: '<path d="M12 5v14"/><path d="m6 13 6 6 6-6"/>',
  eye: '<path d="M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12z"/><circle cx="12" cy="12" r="3"/>',
  eyeOff: '<path d="M3 3l18 18"/><path d="M10.6 5.1A9.9 9.9 0 0 1 12 5c6.4 0 10 7 10 7a17 17 0 0 1-3.2 4M6.3 6.3A17 17 0 0 0 2 12s3.6 7 10 7a9.7 9.7 0 0 0 4-.9"/><path d="M9.9 9.9a3 3 0 0 0 4.2 4.2"/>',
  seek: '<circle cx="11" cy="11" r="7"/><path d="m21 21-4.3-4.3"/><path d="M8 11h6M11 8v6"/>',
};

function icon(name, cls = "") {
  return `<svg class="icon ${cls}" viewBox="0 0 24 24" aria-hidden="true">${ICON_PATHS[name] || ""}</svg>`;
}

class ApiError extends Error {
  constructor(message, status) {
    super(message);
    this.status = status;
  }
}

async function api(path, options = {}) {
  const opts = { method: options.method || "GET", headers: {} };
  if (options.body !== undefined) {
    opts.headers["Content-Type"] = "application/json";
    opts.body = JSON.stringify(options.body);
  }
  let res;
  try {
    res = await fetch(path, opts);
  } catch (err) {
    throw new ApiError("Job Scout isn't answering. Check that its window is still open, then try again.", 0);
  }
  let data = null;
  const text = await res.text();
  if (text) {
    try {
      data = JSON.parse(text);
    } catch (err) {
      data = null;
    }
  }
  if (!res.ok) {
    let detail = data && data.detail;
    if (Array.isArray(detail)) {
      detail = detail.map((d) => `${(d.loc || []).slice(1).join(" > ")}: ${d.msg}`).join("; ");
    }
    throw new ApiError(detail || `Something went wrong (${res.status}).`, res.status);
  }
  return data;
}

// ---------- Toasts (with optional Undo) ----------

function toast(message, opts = {}) {
  const box = $("toasts");
  const el = document.createElement("div");
  el.className = "toast" + (opts.error ? " error" : "");
  el.setAttribute("role", opts.error ? "alert" : "status");
  const span = document.createElement("span");
  span.textContent = message;
  el.appendChild(span);
  let timer = null;
  const close = () => {
    clearTimeout(timer);
    el.remove();
  };
  if (opts.action) {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.textContent = opts.action;
    btn.addEventListener("click", () => {
      close();
      opts.onAction && opts.onAction();
    });
    el.appendChild(btn);
  } else if (opts.error) {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.textContent = "Close";
    btn.addEventListener("click", close);
    el.appendChild(btn);
  }
  // Only the newest few stay on screen.
  while (box.children.length >= 3) box.firstChild.remove();
  box.appendChild(el);
  timer = setTimeout(close, opts.duration || (opts.error ? 12000 : opts.action ? 8000 : 4000));
  return close;
}

function toastError(err) {
  toast(err && err.message ? err.message : String(err), { error: true });
}

// ---------- Dialogs ----------

let _dialogClose = null;

function closeDialog() {
  if (_dialogClose) _dialogClose();
}

/** Show a dialog. `onOpen(root, close)` wires up its buttons; `onClose` runs however it is closed. */
function openDialog({ title, body, foot, narrow = false, onOpen, onClose }) {
  closeDialog();
  const previous = document.activeElement;
  const backdrop = document.createElement("div");
  backdrop.className = "backdrop";
  backdrop.innerHTML = `
    <div class="dialog ${narrow ? "narrow" : ""}" role="dialog" aria-modal="true" aria-label="${esc(title)}">
      <div class="dialog-head">${esc(title)}</div>
      <div class="dialog-body">${body}</div>
      <div class="dialog-foot">${foot}</div>
    </div>`;
  let open = true;
  const close = () => {
    if (!open) return;
    open = false;
    backdrop.remove();
    document.removeEventListener("keydown", onKey);
    if (_dialogClose === close) _dialogClose = null;
    if (previous && previous.focus && document.contains(previous)) previous.focus();
    if (onClose) onClose();
  };
  const onKey = (e) => {
    if (e.key === "Escape") close();
  };
  backdrop.addEventListener("mousedown", (e) => {
    if (e.target === backdrop) close();
  });
  backdrop.addEventListener("click", (e) => {
    if (e.target.closest("[data-close]")) close();
  });
  document.addEventListener("keydown", onKey);
  document.body.appendChild(backdrop);
  _dialogClose = close;
  const first = backdrop.querySelector("[data-autofocus], textarea, input, select, .dialog-foot .btn.primary");
  if (first) first.focus();
  if (onOpen) onOpen(backdrop.querySelector(".dialog"), close);
  return close;
}

/** Ask before something that can't be undone. Resolves true if the person agrees. */
function confirmDialog({ title, message, confirmLabel = "OK", danger = false }) {
  return new Promise((resolve) => {
    let agreed = false;
    openDialog({
      title,
      narrow: true,
      body: `<p>${esc(message)}</p>`,
      foot: `<button class="btn" type="button" data-close>Cancel</button>
             <button class="btn ${danger ? "danger" : "primary"}" type="button" id="dlg-confirm">${esc(confirmLabel)}</button>`,
      onOpen: (root, close) => {
        root.querySelector("#dlg-confirm").addEventListener("click", () => {
          agreed = true;
          close();
        });
      },
      onClose: () => resolve(agreed),
    });
  });
}

// ---------- Text + time ----------

function plural(n, one, many) {
  return `${n} ${n === 1 ? one : many || one + "s"}`;
}

function parseTime(value) {
  if (!value) return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d;
}

function daysAgo(value) {
  const d = parseTime(value);
  if (!d) return null;
  return Math.max(0, Math.floor((Date.now() - d.getTime()) / 86400000));
}

function agoLabel(value) {
  const d = parseTime(value);
  if (!d) return "";
  const mins = Math.floor((Date.now() - d.getTime()) / 60000);
  if (mins < 1) return "just now";
  if (mins < 60) return `${mins} min ago`;
  const hours = Math.floor(mins / 60);
  if (hours < 24) return `${hours} h ago`;
  const days = Math.floor(hours / 24);
  if (days === 1) return "yesterday";
  if (days < 30) return `${days} days ago`;
  return d.toLocaleDateString(undefined, { day: "numeric", month: "short", year: "numeric" });
}

function dateLabel(value) {
  const d = parseTime(value);
  return d ? d.toLocaleDateString(undefined, { day: "numeric", month: "short" }) : "";
}

function dateTimeLabel(value) {
  const d = parseTime(value);
  return d ? d.toLocaleString(undefined, { day: "numeric", month: "short", hour: "numeric", minute: "2-digit" }) : "";
}

function elapsedLabel(startedAt) {
  const d = parseTime(startedAt);
  if (!d) return "";
  const secs = Math.max(0, Math.floor((Date.now() - d.getTime()) / 1000));
  return `${Math.floor(secs / 60)}:${String(secs % 60).padStart(2, "0")}`;
}

async function copyText(text, what = "Copied") {
  try {
    await navigator.clipboard.writeText(text);
    toast(what);
  } catch (err) {
    toast("Couldn't copy. Select the text and copy it yourself.", { error: true });
  }
}

// ---------- Job ad HTML ----------
// Job ads come from other websites, so only plain formatting is kept: no scripts, styles,
// images, forms or event handlers, and links open in a new tab.

const _AD_TAGS = new Set([
  "P", "BR", "UL", "OL", "LI", "STRONG", "B", "EM", "I", "U", "H1", "H2", "H3", "H4", "H5", "H6",
  "DIV", "SPAN", "A", "TABLE", "THEAD", "TBODY", "TR", "TD", "TH", "HR", "BLOCKQUOTE",
]);
const _AD_DROP = new Set(["SCRIPT", "STYLE", "IFRAME", "OBJECT", "EMBED", "FORM", "INPUT", "BUTTON", "SELECT", "TEXTAREA", "LINK", "META", "SVG", "IMG", "VIDEO", "AUDIO", "NOSCRIPT", "TEMPLATE"]);

function safeJobAdHtml(html) {
  const doc = new DOMParser().parseFromString(`<div>${html || ""}</div>`, "text/html");
  const clean = (node) => {
    for (const child of Array.from(node.childNodes)) {
      if (child.nodeType === Node.TEXT_NODE) continue;
      if (child.nodeType !== Node.ELEMENT_NODE || _AD_DROP.has(child.tagName.toUpperCase())) {
        child.remove();
        continue;
      }
      clean(child);
      const tag = child.tagName.toUpperCase();
      if (!_AD_TAGS.has(tag)) {
        // Keep the words, drop the unknown wrapper.
        child.replaceWith(...Array.from(child.childNodes));
        continue;
      }
      const href = tag === "A" ? child.getAttribute("href") || "" : "";
      for (const attr of Array.from(child.attributes)) child.removeAttribute(attr.name);
      if (tag === "A") {
        if (/^https?:\/\//i.test(href)) {
          child.setAttribute("href", href);
          child.setAttribute("target", "_blank");
          child.setAttribute("rel", "noopener noreferrer");
        } else {
          child.replaceWith(...Array.from(child.childNodes));
        }
      }
    }
  };
  const root = doc.body.firstElementChild;
  if (!root) return "";
  clean(root);
  return root.innerHTML;
}

function safeLink(url) {
  return /^https?:\/\//i.test(url || "") ? url : "";
}

const _shown = new WeakMap();

/** True when `html` differs from what was last drawn in `el`; remembers it either way. */
function changed(el, html) {
  if (_shown.get(el) === html) return false;
  _shown.set(el, html);
  return true;
}

/** Replace a container's HTML but keep what the person has typed, the focus and the scroll position.
 *  Inputs to keep are marked with data-keep="some-key". */
function rerender(container, html) {
  if (!container) return;
  const kept = {};
  container.querySelectorAll("[data-keep]").forEach((el) => {
    kept[el.dataset.keep] = { value: el.value, start: el.selectionStart, end: el.selectionEnd };
  });
  const active = document.activeElement;
  const activeKey = active && container.contains(active) ? active.dataset.keep : null;
  const scrollers = {};
  container.querySelectorAll("[data-scroll]").forEach((el) => {
    scrollers[el.dataset.scroll] = el.scrollTop;
  });
  const ownScroll = container.scrollTop;
  container.innerHTML = html;
  container.querySelectorAll("[data-keep]").forEach((el) => {
    const old = kept[el.dataset.keep];
    if (old !== undefined) el.value = old.value;
  });
  container.querySelectorAll("[data-scroll]").forEach((el) => {
    if (scrollers[el.dataset.scroll] !== undefined) el.scrollTop = scrollers[el.dataset.scroll];
  });
  container.scrollTop = ownScroll;
  if (activeKey) {
    const el = container.querySelector(`[data-keep="${CSS.escape(activeKey)}"]`);
    if (el) {
      el.focus();
      const old = kept[activeKey];
      try {
        if (old.start != null) el.setSelectionRange(old.start, old.end);
      } catch (err) {
        /* not a text field */
      }
    }
  }
}
