// Job Scout desktop: state, navigation, the activity strip and the shared actions.
// Layout and wording follow the Android app: Inbox / Pipeline / You.
"use strict";

const STATUS_LABEL = {
  discovered: "New",
  shortlisted: "Shortlisted",
  tailored: "Tailored",
  applied: "Applied",
  interview: "Interview",
  no_reply: "No reply",
  rejected: "Not selected",
  skipped: "Skipped",
  blocked: "Hidden by your filters",
};
const STATUS_TINT = {
  discovered: "new",
  shortlisted: "shortlisted",
  tailored: "tailored",
  applied: "applied",
  interview: "interview",
};
const FOLLOW_UP_DAYS = 7;

const S = {
  view: "inbox",
  jobs: [],
  byId: new Map(),
  loaded: false,
  selectedId: null,
  jobTab: "overview",
  job: null, // the open job, with its full ad and documents
  chat: null,
  chatSending: false,
  search: "",
  minScore: Number(localStorage.getItem("js.minScore") || 0),
  collapsed: JSON.parse(localStorage.getItem("js.collapsed") || '{"closed":true,"skipped":true}'),
  showHidden: false,
  scan: { is_running: false },
  queue: { is_running: false, active: [], queued_ids: [], last_errors: {}, failed: [], completed_ids: [] },
  stats: {},
  searches: null,
  sources: [],
  you: null,
  youPage: null,
  pending: new Set(), // names of slow actions that are running, so their buttons show it
};

const ACTIONS = {};

// ---------- Navigation ----------

function parseHash() {
  const parts = location.hash.replace(/^#\/?/, "").split("/");
  const view = ["inbox", "pipeline", "you"].includes(parts[0]) ? parts[0] : "inbox";
  if (view === "you") return { view, youPage: parts[1] || null };
  const jobId = parts[1] === "job" ? Number(parts[2]) || null : null;
  const tab = ["overview", "application", "ad"].includes(parts[3]) ? parts[3] : "overview";
  return { view, jobId, tab };
}

function go(hash) {
  if (location.hash === hash) route();
  else location.hash = hash;
}

function jobHash(id, tab) {
  return `#${S.view === "pipeline" ? "pipeline" : "inbox"}/job/${id}${tab && tab !== "overview" ? "/" + tab : ""}`;
}

async function route() {
  const r = parseHash();
  const viewChanged = r.view !== S.view || !$("view").firstChild;
  if (viewChanged && !(await leaveYouPage())) {
    history.replaceState(null, "", `#you/${S.youPage}`);
    return;
  }
  S.view = r.view;
  document.querySelectorAll(".nav-btn").forEach((b) => {
    const on = b.dataset.nav === S.view;
    b.classList.toggle("active", on);
    if (on) b.setAttribute("aria-current", "page");
    else b.removeAttribute("aria-current");
  });

  if (S.view === "you") {
    if (S.youPage && S.youPage !== r.youPage && !(await leaveYouPage())) {
      history.replaceState(null, "", `#you/${S.youPage}`);
      return;
    }
    S.youPage = r.youPage;
    if (viewChanged) renderYouShell();
    $("view").classList.toggle("show-detail", !!S.youPage);
    renderYouMenu();
    openYouPage();
    return;
  }

  if (viewChanged) renderJobsShell();
  const jobChanged = r.jobId !== S.selectedId;
  S.selectedId = r.jobId;
  S.jobTab = r.tab;
  $("view").classList.toggle("show-detail", !!S.selectedId);
  renderList();
  if (jobChanged) {
    S.job = null;
    S.chat = null;
    renderDetail();
    if (S.selectedId) await loadJob(S.selectedId);
  } else {
    renderDetail();
  }
  if (S.selectedId && S.jobTab === "application" && !S.chat) loadChat(S.selectedId);
}

// ---------- Loading ----------

async function loadJobs() {
  const data = await api("/api/jobs?include_blocked=true&limit=5000");
  S.jobs = data.jobs;
  S.byId = new Map(data.jobs.map((j) => [j.id, j]));
  S.loaded = true;
  updateBadge();
  if (S.view !== "you") renderList();
}

async function loadJob(id) {
  try {
    const job = await api(`/api/jobs/${id}`);
    if (S.selectedId !== id) return;
    S.job = job;
  } catch (err) {
    if (S.selectedId !== id) return;
    S.job = { missing: true, error: err.message };
  }
  renderDetail();
}

async function loadChat(id) {
  try {
    const chat = await api(`/api/jobs/${id}/chat`);
    if (S.selectedId !== id) return;
    S.chat = chat;
    renderDetail();
  } catch (err) {
    /* the chat card says it couldn't load */
  }
}

async function loadStats() {
  S.stats = await api("/api/stats");
}

async function loadSearches() {
  try {
    S.searches = await api("/api/searches");
  } catch (err) {
    S.searches = { searches: [] };
  }
}

/** Put a job the server just returned into the list and, if it is open, the job page. */
function takeJob(job) {
  if (!job || !job.id) return;
  const old = S.byId.get(job.id);
  const slim = { ...(old || {}), ...job };
  slim.has_tailored_cv = job.cv_pdf_path ? 1 : 0;
  delete slim.description_html;
  delete slim.description_text;
  if (old) S.jobs[S.jobs.indexOf(old)] = slim;
  else S.jobs.unshift(slim);
  S.byId.set(job.id, slim);
  if (S.selectedId === job.id) S.job = job;
  updateBadge();
}

function updateBadge() {
  const n = S.jobs.filter((j) => j.status === "discovered").length;
  const badge = $("inbox-badge");
  badge.textContent = n > 99 ? "99+" : String(n);
  badge.classList.toggle("hidden", n === 0);
}

// ---------- Background activity ----------

let _pollTimer = null;
let _lastQueueDone = 0;
let _lastBatch = 0;

async function poll() {
  clearTimeout(_pollTimer);
  let busy = false;
  try {
    const [scan, queue] = await Promise.all([api("/api/scan/status"), api("/api/tailor-queue/status")]);
    const scanWasRunning = S.scan.is_running;
    const before = S.queue;
    S.scan = scan;
    S.queue = queue;
    busy = scan.is_running || queue.is_running;

    if (scanWasRunning && !scan.is_running) {
      await Promise.all([loadJobs(), loadStats()]);
      toast(scan.message || "Scan finished.", { error: scan.stage === "error" });
    }

    if (queue.batch_seq !== _lastBatch) {
      _lastBatch = queue.batch_seq;
      _lastQueueDone = 0;
    }
    if (queue.done_count !== _lastQueueDone) {
      const newlyDone = queue.completed_ids.filter((id) => !(before.completed_ids || []).includes(id));
      const newlyFailed = queue.failed.filter((f) => !(before.failed || []).some((b) => b.job_id === f.job_id));
      _lastQueueDone = queue.done_count;
      await loadJobs();
      if (S.selectedId && (newlyDone.includes(S.selectedId) || newlyFailed.some((f) => f.job_id === S.selectedId))) {
        await loadJob(S.selectedId);
      }
      for (const f of newlyFailed) {
        toast(`Couldn't write the CV for ${f.title}: ${f.error}`, { error: true });
      }
      if (newlyDone.length === 1) {
        const job = S.byId.get(newlyDone[0]);
        if (job && S.selectedId !== job.id) {
          toast(`CV and cover letter ready for ${job.title}`, {
            action: "Open",
            onAction: () => go(jobHash(job.id, "application")),
          });
        }
      } else if (newlyDone.length > 1) {
        toast(`${newlyDone.length} CVs and cover letters are ready.`);
      }
    }
    const activeChanged =
      JSON.stringify(before.active || []) !== JSON.stringify(queue.active) ||
      (before.queued_ids || []).length !== queue.queued_ids.length ||
      before.is_running !== queue.is_running;
    renderStrip();
    if (activeChanged && S.view !== "you") {
      renderList();
      renderDetail();
    } else if (scanWasRunning !== scan.is_running && S.view === "inbox") {
      renderList();
    }
  } catch (err) {
    /* the next tick tries again */
  }
  _pollTimer = setTimeout(poll, busy ? 1500 : 5000);
}

function tailorState(jobId) {
  const active = (S.queue.active || []).find((a) => a.job_id === jobId);
  if (active) return { running: true, ...active };
  if ((S.queue.queued_ids || []).includes(jobId)) return { waiting: true };
  return null;
}

function renderStrip() {
  const host = $("strip-host");
  const parts = [];
  if (S.scan.is_running) {
    const total = S.scan.queries_total || 0;
    const pct = total ? Math.round((S.scan.queries_done / total) * 100) : 0;
    parts.push(`
      <div class="strip">
        <div class="grow">
          <div class="strip-sub">
            <span class="strip-title">Scanning for jobs</span>
            <span>${esc(S.scan.message || "")}</span>
          </div>
          <div class="progress ${total ? "" : "indeterminate"}"><i style="width:${pct}%"></i></div>
        </div>
      </div>`);
  }
  const q = S.queue;
  if (q.is_running) {
    const a = (q.active || [])[0];
    const waiting = (q.queued_ids || []).length;
    const many = q.total > 1 ? `${q.done_count} of ${q.total} done` : "";
    let title = "Writing CV and cover letter";
    let sub = "Starting";
    let pct = 4;
    let since = "";
    if (a) {
      title = `Writing CV and cover letter for ${a.title}`;
      sub = `Step ${a.step} of ${a.step_total} · ${a.step_label}`;
      pct = Math.round(((a.step - 0.5) / a.step_total) * 100);
      since = a.started_at;
    }
    if (q.cancel_requested) sub = "Stopping after the one in progress";
    const others = (q.active || []).length - 1 + waiting;
    parts.push(`
      <div class="strip">
        <div class="grow">
          <div class="strip-sub">
            <span class="strip-title">${esc(title)}</span>
            <span>${esc(sub)}</span>
            ${others > 0 ? `<span class="muted">+ ${others} more</span>` : ""}
            ${many ? `<span class="muted">${esc(many)}</span>` : ""}
            <span class="strip-time" data-since="${esc(since)}">${esc(elapsedLabel(since))}</span>
          </div>
          <div class="progress"><i style="width:${pct}%"></i></div>
        </div>
        <button class="btn sm outline" type="button" data-action="stop-tailoring" ${q.cancel_requested ? "disabled" : ""}>Stop</button>
      </div>`);
  }
  const html = parts.join("");
  if (changed(host, html)) host.innerHTML = html;
}

setInterval(() => {
  document.querySelectorAll("[data-since]").forEach((el) => {
    if (el.dataset.since) el.textContent = elapsedLabel(el.dataset.since);
  });
}, 1000);

ACTIONS["stop-tailoring"] = async () => {
  try {
    S.queue = await api("/api/tailor-queue/cancel", { method: "POST" });
    renderStrip();
    toast("Stopping. The one in progress will finish first.");
  } catch (err) {
    toastError(err);
  }
};

// ---------- Shared job actions ----------

async function enqueueTailor(ids, angle = "") {
  try {
    const res = await api("/api/tailor-queue/enqueue", { method: "POST", body: { job_ids: ids, extra_angle: angle } });
    S.queue = res;
    renderStrip();
    renderList();
    renderDetail();
    poll();
    return true;
  } catch (err) {
    if (/full name/i.test(err.message)) {
      toast(err.message, { error: true, action: "Open CV profile", onAction: () => go("#you/cv-profile") });
    } else if (/key|provider/i.test(err.message)) {
      toast(err.message, { error: true, action: "Open AI provider", onAction: () => go("#you/ai-provider") });
    } else {
      toastError(err);
    }
    return false;
  }
}

/** Move a job to another stage, with Undo. */
async function moveJob(id, status, opts = {}) {
  const job = S.byId.get(id);
  if (!job || job.status === status) return;
  const previous = job.status;
  try {
    const updated = await api(`/api/jobs/${id}`, { method: "PATCH", body: { status } });
    takeJob(updated);
    renderList();
    renderDetail();
    if (!opts.quiet) {
      toast(`${opts.verb || "Moved to"} ${STATUS_LABEL[status]}`.replace("Moved to Hidden by your filters", "Hidden"), {
        action: "Undo",
        onAction: () => moveJob(id, previous, { quiet: true }),
      });
    }
  } catch (err) {
    toastError(err);
  }
}

function pendingAttr(name) {
  return S.pending.has(name) ? "disabled" : "";
}

/** Run a slow action once at a time, showing it on the buttons that started it. */
async function withPending(name, fn) {
  if (S.pending.has(name)) return;
  S.pending.add(name);
  rerenderCurrent();
  try {
    await fn();
  } catch (err) {
    toastError(err);
  } finally {
    S.pending.delete(name);
    rerenderCurrent();
  }
}

function rerenderCurrent() {
  if (S.view === "you") {
    refreshYouPage();
  } else {
    renderList();
    renderDetail();
  }
}

// ---------- Menus + clicks ----------

function closeMenus(except) {
  document.querySelectorAll(".menu").forEach((m) => {
    if (m !== except) m.classList.add("hidden");
  });
  document.querySelectorAll("[aria-expanded='true']").forEach((b) => {
    if (!except || b.getAttribute("aria-controls") !== except.id) b.setAttribute("aria-expanded", "false");
  });
}

ACTIONS["toggle-menu"] = (el) => {
  const menu = $(el.getAttribute("aria-controls"));
  if (!menu) return;
  const open = menu.classList.contains("hidden");
  closeMenus(open ? menu : null);
  menu.classList.toggle("hidden", !open);
  el.setAttribute("aria-expanded", String(open));
};

document.addEventListener("click", (e) => {
  const nav = e.target.closest("[data-nav]");
  if (nav) {
    go(`#${nav.dataset.nav}`);
    return;
  }
  const el = e.target.closest("[data-action]");
  if (!el || el.dataset.action !== "toggle-menu") closeMenus();
  if (!el || el.disabled) return;
  // A button inside a card acts on its own, without also opening the card.
  const handler = ACTIONS[el.dataset.action];
  if (handler) {
    if (el.tagName !== "A") e.preventDefault();
    handler(el, e);
  }
});

document.addEventListener("keydown", (e) => {
  if (e.key === "Escape") closeMenus();
  if ((e.key === "Enter" || e.key === " ") && e.target.matches("[data-action][tabindex]")) {
    e.preventDefault();
    e.target.click();
  }
});

window.addEventListener("hashchange", route);
window.addEventListener("focus", () => {
  if (S.loaded) loadJobs().catch(() => {});
});

async function startJobScout() {
  document.querySelectorAll("[data-icon]").forEach((el) => {
    el.innerHTML = icon(el.dataset.icon);
  });
  try {
    const [sources] = await Promise.all([api("/api/sources"), loadStats(), loadSearches()]);
    S.sources = sources.sources || [];
  } catch (err) {
    toastError(err);
  }
  await route();
  try {
    await loadJobs();
  } catch (err) {
    toastError(err);
  }
  poll();
}
