// Inbox, Pipeline and the job page.
"use strict";

const PIPELINE_GROUPS = [
  { id: "to_tailor", title: "To tailor", statuses: ["shortlisted"], dot: "shortlisted" },
  { id: "ready", title: "Ready to apply", statuses: ["tailored"], dot: "tailored" },
  { id: "waiting", title: "Waiting to hear back", statuses: ["applied"], dot: "applied" },
  { id: "interviewing", title: "Interviewing", statuses: ["interview"], dot: "interview" },
  { id: "closed", title: "Closed", statuses: ["no_reply", "rejected"], dot: "" },
  { id: "skipped", title: "Skipped", statuses: ["skipped"], dot: "" },
];
const TRACKER_STEPS = ["shortlisted", "tailored", "applied", "interview"];
const MOVE_TO = ["discovered", "shortlisted", "tailored", "applied", "interview", null, "no_reply", "rejected", "skipped"];

const applySessions = new Map(); // job id -> what the SEEK helper last reported
let _notesTimer = null;

function scoreClass(n) {
  return n >= 70 ? "strong" : n >= 50 ? "mid" : "weak";
}

function salaryText(job) {
  if (job.salary_label) return job.salary_label;
  const k = (v) => `$${Math.round(v / 1000)}k`;
  const lo = job.salary_est_min;
  const hi = job.salary_est_max;
  if (lo && hi && lo !== hi) return `${k(lo)} to ${k(hi)} (estimate)`;
  if (lo || hi) return `About ${k(lo || hi)} (estimate)`;
  return "";
}

function postedText(job) {
  const days = daysAgo(job.posted_at);
  if (days === null) return "";
  if (days === 0) return "posted today";
  if (days === 1) return "posted yesterday";
  if (days < 60) return `posted ${days} days ago`;
  return `posted ${dateLabel(job.posted_at)}`;
}

function matchesSearch(job) {
  const q = S.search.trim().toLowerCase();
  if (!q) return true;
  return [job.title, job.company, job.location].some((v) => (v || "").toLowerCase().includes(q));
}

// ---------- List column ----------

function renderJobsShell() {
  const inbox = S.view === "inbox";
  $("view").innerHTML = `
    <section class="list-col" aria-label="${inbox ? "Inbox" : "Pipeline"}">
      <div class="list-head">
        <h1>${inbox ? "Inbox" : "Pipeline"}</h1>
        <div class="row">
          <label class="search">${icon("search")}
            <input id="search" type="search" placeholder="Search title, company or place" aria-label="Search jobs" value="${esc(S.search)}" />
          </label>
          ${inbox ? `<button class="btn primary" type="button" data-action="add-job">${icon("plus")}Add job</button>` : ""}
        </div>
      </div>
      <div class="list-scroll" id="list-scroll"></div>
    </section>
    <section class="detail-col" id="detail" aria-label="Job"></section>`;
  $("search").addEventListener("input", (e) => {
    S.search = e.target.value;
    renderList();
  });
}

function jobCard(job) {
  const t = tailorState(job.id);
  const sal = salaryText(job);
  const sub = [job.company, job.location].filter(Boolean).join(" · ");
  const tags = [];
  if (job.is_expired) tags.push('<span class="chip">Ad closed</span>');
  if (job.is_agency) tags.push('<span class="chip">Agency</span>');
  if (job.synced_from_phone) tags.push('<span class="chip">From phone</span>');
  if (S.search && S.view === "pipeline") {
    tags.push(`<span class="chip ${STATUS_TINT[job.status] || ""}">${esc(STATUS_LABEL[job.status])}</span>`);
  }

  let foot = "";
  const btn = (action, label, cls = "") =>
    `<button class="btn sm ${cls}" type="button" data-action="${action}" data-id="${job.id}">${label}</button>`;
  if (t && t.running) {
    foot = `<div class="job-wait">${icon("sparkle", "sm")}Step ${t.step} of ${t.step_total} · ${esc(t.step_label)}
      <span data-since="${esc(t.started_at)}">${esc(elapsedLabel(t.started_at))}</span></div>`;
  } else if (t && t.waiting) {
    foot = `<div class="job-wait">${icon("sparkle", "sm")}Waiting for its turn to be written</div>`;
  } else if (job.status === "discovered") {
    foot = `<div class="job-actions">${btn("skip", "Skip")}${btn("shortlist", "Shortlist", "tonal")}</div>`;
  } else if (job.status === "shortlisted") {
    const failed = (S.queue.last_errors || {})[job.id];
    foot = `${failed ? `<div class="job-wait" style="color:var(--error)">Couldn't write the CV. Open the job to see why.</div>` : ""}
      <div class="job-actions">${btn("tailor", job.has_tailored_cv ? "Write again" : "Write CV and cover letter", "tonal")}</div>`;
  } else if (job.status === "tailored") {
    foot = `<div class="job-actions">${btn("mark-applied", "Mark as applied", "tonal")}</div>`;
  } else if (job.status === "applied") {
    const days = daysAgo(job.applied_at);
    const wait =
      days === null ? "Applied" : days >= FOLLOW_UP_DAYS ? `Applied ${days} days ago. Worth a follow-up?` : `Applied ${agoLabel(job.applied_at)}`;
    foot = `<div class="job-wait">${esc(wait)}</div>
      <div class="job-actions">${btn("mark-no-reply", "No reply")}${btn("mark-interview", "Got an interview", "tonal")}</div>`;
  } else if (job.status === "skipped") {
    foot = `<div class="job-actions">${btn("restore", "Put back in Inbox")}</div>`;
  } else if (job.status === "blocked") {
    foot = `<div class="job-wait">${esc(job.blocked_reason || "Hidden by your filters")}</div>`;
  } else if (job.status === "no_reply" || job.status === "rejected") {
    foot = `<div class="job-wait">${esc(STATUS_LABEL[job.status])}</div>`;
  }

  return `
    <article class="card job-card ${job.id === S.selectedId ? "selected" : ""} ${job.status === "blocked" || job.status === "skipped" ? "dim" : ""}"
      tabindex="0" data-action="open-job" data-id="${job.id}" aria-label="${esc(job.title)} at ${esc(job.company)}">
      <div class="job-card-top">
        <div class="job-title">${esc(job.title)}</div>
        <div class="score ${scoreClass(job.score)}" title="Rule match out of 100">${job.score}</div>
      </div>
      <div class="job-sub">${esc(sub)}</div>
      ${sal || tags.length ? `<div class="job-line row wrap">${sal ? `<span class="job-salary">${esc(sal)}</span>` : ""}${tags.join("")}</div>` : ""}
      ${foot}
    </article>`;
}

function scanCard() {
  const last = S.stats.last_run;
  const searches = ((S.searches && S.searches.searches) || []).filter((s) => s.enabled && safeLink(s.seek_url));
  // What happened last time: this session's result, or the one saved from an earlier session.
  let stage = "";
  let message = "";
  let when = "";
  if (!S.scan.is_running && (S.scan.stage === "error" || S.scan.stage === "done")) {
    stage = S.scan.stage;
    message = S.scan.message;
  } else if (last && last.outcome_message) {
    stage = last.outcome_stage;
    message = last.outcome_message;
    when = agoLabel(last.finished_at || last.started_at);
  } else if (last) {
    message = `Last scan found ${plural(last.new_jobs, "new job")}.`;
    when = agoLabel(last.finished_at || last.started_at);
  }
  const failed = stage === "error";
  const boardName = (S.searches && S.searches.board_name) || "SEEK";
  return `
    <div class="scan-card ${failed ? "error" : ""}">
      <div class="row between">
        <strong>Find new jobs</strong>
        <button class="btn sm ${failed ? "outline" : "tonal"}" type="button" data-action="run-scan" ${S.scan.is_running ? "disabled" : ""}>
          ${icon("refresh", "sm")}${S.scan.is_running ? "Scanning" : "Run scan"}
        </button>
      </div>
      ${message ? `<div class="${failed ? "" : "muted"} small">${esc(message)}${when ? ` (${esc(when)})` : ""}</div>` : `<div class="muted small">No scan has run yet.</div>`}
      ${
        searches.length
          ? `<div class="small ${failed ? "" : "muted"}">Open one of your searches on ${esc(boardName)}, then bring back the jobs you like with Add job:</div>
             <div class="search-links">${searches
               .map(
                 (s) =>
                   `<a class="btn sm outline" href="${esc(s.seek_url)}" target="_blank" rel="noopener noreferrer">${icon("open", "sm")}${esc(s.name)}</a>`
               )
               .join("")}</div>`
          : `<div class="small muted">You have no searches turned on. <a href="#you/searches">Set up job searches</a></div>`
      }
    </div>`;
}

function renderInboxList() {
  const fresh = S.jobs.filter((j) => j.status === "discovered" && matchesSearch(j));
  const shown = fresh.filter((j) => j.score >= S.minScore);
  const hiddenByScore = fresh.length - shown.length;
  const blocked = S.jobs.filter((j) => j.status === "blocked" && matchesSearch(j));
  const parts = [scanCard()];

  parts.push(`
    <div class="row between small muted" style="padding:4px 4px 0">
      <span>${plural(shown.length, "new job")}${S.search ? " match your search" : ""}</span>
      <label class="row" style="gap:6px">Rule match at least
        <select id="min-score" style="width:auto;padding:4px 8px" aria-label="Lowest rule match to show">
          ${[0, 20, 40, 50, 60, 70].map((v) => `<option value="${v}" ${v === S.minScore ? "selected" : ""}>${v === 0 ? "Any" : v}</option>`).join("")}
        </select>
      </label>
    </div>`);
  if (hiddenByScore > 0) {
    parts.push(`<div class="small muted" style="padding:0 4px">${plural(hiddenByScore, "job")} below ${S.minScore} not shown.
      <a href="#" data-action="clear-min-score">Show all</a></div>`);
  }

  if (!S.loaded) {
    parts.push(`<div class="empty">Loading your jobs</div>`);
  } else if (!shown.length) {
    parts.push(`<div class="empty"><h3>${S.search ? "Nothing matches" : "No new jobs"}</h3>
      ${S.search ? "Try a shorter search." : "Run a scan, or use Add job with a link from SEEK."}</div>`);
  } else {
    parts.push(shown.map(jobCard).join(""));
  }

  if (blocked.length) {
    parts.push(`
      <button class="group-head" type="button" data-action="toggle-hidden" aria-expanded="${S.showHidden}">
        <span class="dot"></span>Hidden by your filters <span class="muted">${blocked.length}</span>
        ${icon(S.showHidden ? "chevUp" : "chevDown")}
      </button>`);
    if (S.showHidden) parts.push(blocked.map(jobCard).join(""));
  }
  return parts.join("");
}

function renderPipelineList() {
  const parts = [];
  let any = false;
  for (const g of PIPELINE_GROUPS) {
    const jobs = S.jobs.filter((j) => g.statuses.includes(j.status) && matchesSearch(j));
    if (!jobs.length) continue;
    any = true;
    if (g.id === "waiting") jobs.sort((a, b) => String(a.applied_at || "").localeCompare(String(b.applied_at || "")));
    const open = S.search ? true : !S.collapsed[g.id];
    const idle = jobs.filter((j) => !tailorState(j.id));
    parts.push(`
      <div class="row">
        <button class="group-head" type="button" data-action="toggle-group" data-group="${g.id}" aria-expanded="${open}">
          <span class="dot ${g.dot}"></span>${esc(g.title)} <span class="muted">${jobs.length}</span>
          ${icon(open ? "chevUp" : "chevDown")}
        </button>
        ${
          g.id === "to_tailor" && open && idle.length > 1
            ? `<button class="btn sm" type="button" data-action="tailor-all" title="Write a CV and cover letter for each of these">Write all ${idle.length}</button>`
            : ""
        }
      </div>`);
    if (open) parts.push(jobs.map(jobCard).join(""));
  }
  if (!S.loaded) return `<div class="empty">Loading your jobs</div>`;
  if (!any) {
    return `<div class="empty"><h3>${S.search ? "Nothing matches" : "Nothing in your pipeline yet"}</h3>
      ${S.search ? "Try a shorter search." : "Shortlist a job from the Inbox and it shows up here."}</div>`;
  }
  return parts.join("");
}

function renderList() {
  const box = $("list-scroll");
  if (!box || S.view === "you") return;
  const html = S.view === "inbox" ? renderInboxList() : renderPipelineList();
  if (!changed(box, html)) return;
  const top = box.scrollTop;
  box.innerHTML = html;
  box.scrollTop = top;
  const min = $("min-score");
  if (min) {
    min.addEventListener("change", () => {
      S.minScore = Number(min.value);
      localStorage.setItem("js.minScore", String(S.minScore));
      renderList();
    });
  }
}

ACTIONS["open-job"] = (el) => go(jobHash(Number(el.dataset.id), S.jobTab === "ad" ? "overview" : S.jobTab));
ACTIONS["skip"] = (el) => moveJob(Number(el.dataset.id), "skipped", { verb: "Moved to" });
ACTIONS["shortlist"] = (el) => moveJob(Number(el.dataset.id), "shortlisted");
ACTIONS["restore"] = (el) => moveJob(Number(el.dataset.id), "discovered");
ACTIONS["mark-applied"] = (el) => moveJob(Number(el.dataset.id), "applied");
ACTIONS["mark-interview"] = (el) => moveJob(Number(el.dataset.id), "interview");
ACTIONS["mark-no-reply"] = (el) => moveJob(Number(el.dataset.id), "no_reply");
ACTIONS["tailor"] = (el) => enqueueTailor([Number(el.dataset.id)]);
ACTIONS["tailor-all"] = () => {
  const ids = S.jobs.filter((j) => j.status === "shortlisted" && matchesSearch(j) && !tailorState(j.id)).map((j) => j.id);
  enqueueTailor(ids);
};
ACTIONS["toggle-group"] = (el) => {
  S.collapsed[el.dataset.group] = !S.collapsed[el.dataset.group];
  localStorage.setItem("js.collapsed", JSON.stringify(S.collapsed));
  renderList();
};
ACTIONS["toggle-hidden"] = () => {
  S.showHidden = !S.showHidden;
  renderList();
};
ACTIONS["clear-min-score"] = () => {
  S.minScore = 0;
  localStorage.setItem("js.minScore", "0");
  renderList();
};
ACTIONS["run-scan"] = async () => {
  try {
    const res = await api("/api/scan/start", { method: "POST", body: {} });
    S.scan = res.state;
    renderStrip();
    renderList();
    poll();
  } catch (err) {
    toastError(err);
  }
};

// ---------- Add job ----------

ACTIONS["add-job"] = () => {
  let mode = "links";
  openDialog({
    title: "Add a job",
    body: `
      <div class="subtabs" role="tablist">
        <button class="subtab active" type="button" data-mode="links">From a link</button>
        <button class="subtab" type="button" data-mode="paste">Paste the ad text</button>
      </div>
      <div id="add-links" class="stack">
        <label class="field">SEEK links, one per line
          <textarea id="add-urls" rows="5" placeholder="https://nz.seek.com/job/12345678" data-autofocus></textarea>
        </label>
      </div>
      <div id="add-paste" class="stack hidden">
        <div class="field-grid">
          <label class="field">Job title<input id="add-title" type="text" /></label>
          <label class="field">Company<input id="add-company" type="text" /></label>
          <label class="field">Location<input id="add-location" type="text" /></label>
          <label class="field">Link to the ad (optional)<input id="add-url" type="url" /></label>
        </div>
        <label class="field">The job ad text
          <textarea id="add-text" rows="9" placeholder="Paste the whole ad here"></textarea>
        </label>
        <p class="muted small">Anything you leave blank above is read from the ad with AI.</p>
      </div>
      <label class="check"><input id="add-write" type="checkbox" /> Write the CV and cover letter straight away</label>
      <div id="add-result" class="small"></div>`,
    foot: `<button class="btn" type="button" data-close>Close</button>
           <button class="btn primary" type="button" id="add-go">Add</button>`,
    onOpen: (root, close) => {
      root.querySelectorAll("[data-mode]").forEach((b) =>
        b.addEventListener("click", () => {
          mode = b.dataset.mode;
          root.querySelectorAll("[data-mode]").forEach((x) => x.classList.toggle("active", x === b));
          root.querySelector("#add-links").classList.toggle("hidden", mode !== "links");
          root.querySelector("#add-paste").classList.toggle("hidden", mode !== "paste");
        })
      );
      const goBtn = root.querySelector("#add-go");
      const result = root.querySelector("#add-result");
      goBtn.addEventListener("click", async () => {
        const write = root.querySelector("#add-write").checked;
        const added = [];
        const problems = [];
        goBtn.disabled = true;
        try {
          if (mode === "links") {
            const urls = root.querySelector("#add-urls").value.split(/\s+/).map((u) => u.trim()).filter(Boolean);
            if (!urls.length) {
              result.textContent = "Paste at least one link.";
              return;
            }
            for (const [i, url] of urls.entries()) {
              result.textContent = `Adding ${i + 1} of ${urls.length}`;
              try {
                const res = await api("/api/jobs/import-url", { method: "POST", body: { url, probe_salary: false } });
                takeJob(res.job);
                added.push(res.job);
              } catch (err) {
                problems.push(`${url}: ${err.message}`);
              }
            }
          } else {
            const text = root.querySelector("#add-text").value.trim();
            if (text.length < 40) {
              result.textContent = "Paste the job ad text first.";
              return;
            }
            result.textContent = "Reading the ad";
            try {
              const res = await api("/api/jobs/import-paste", {
                method: "POST",
                body: {
                  description_text: text,
                  title: root.querySelector("#add-title").value,
                  company: root.querySelector("#add-company").value,
                  location: root.querySelector("#add-location").value,
                  url: root.querySelector("#add-url").value,
                },
              });
              takeJob(res.job);
              added.push(res.job);
            } catch (err) {
              problems.push(err.message);
            }
          }
          renderList();
          const usable = added.filter((j) => j.status !== "blocked");
          if (write && usable.length) await enqueueTailor(usable.map((j) => j.id));
          const hidden = added.length - usable.length;
          if (!problems.length) {
            close();
            if (added.length === 1 && usable.length === 1) {
              go(`#pipeline/job/${added[0].id}${write ? "/application" : ""}`);
            }
            toast(
              `${plural(added.length, "job")} added to Pipeline, under To tailor.` +
                (hidden ? ` ${plural(hidden, "job")} hidden by your filters.` : "")
            );
          } else {
            result.innerHTML =
              (added.length ? `<p>${plural(added.length, "job")} added.</p>` : "") +
              `<div class="panel error"><strong>Couldn't add:</strong><ul class="plain">${problems.map((p) => `<li>${esc(p)}</li>`).join("")}</ul></div>`;
          }
        } finally {
          goBtn.disabled = false;
        }
      });
    },
  });
};

// ---------- Job page ----------

function renderDetail() {
  const box = $("detail");
  if (!box || S.view === "you") return;
  let html;
  if (!S.selectedId) {
    html = `<div class="empty" style="margin:auto"><h3>${S.view === "inbox" ? "Pick a job to read it" : "Pick a job to work on it"}</h3>
      Its score, your documents and the ad show up here.</div>`;
  } else if (!S.job) {
    html = `<div class="empty" style="margin:auto">Opening the job</div>`;
  } else if (S.job.missing) {
    html = `<div class="empty" style="margin:auto"><h3>This job is no longer here</h3>${esc(S.job.error || "")}
      <p style="margin-top:12px"><button class="btn tonal" type="button" data-action="close-job">Back to the list</button></p></div>`;
  } else {
    html = jobPage(S.job);
  }
  if (!changed(box, html)) return;
  rerender(box, html);
}

function tiles(job) {
  const fit = job.llm_fit_score;
  const sal = salaryText(job);
  const canProbe = job.source !== "manual";
  return `
    <div class="tiles">
      <div class="tile">
        <div class="tile-label">Rule match</div>
        <div class="tile-value ${scoreClass(job.score)}">${job.score}<small>/100</small></div>
      </div>
      <div class="tile">
        <div class="tile-label">AI fit</div>
        ${
          fit != null
            ? `<div class="tile-value ${scoreClass(fit)}">${fit}<small>/100</small></div>`
            : `<button class="link" type="button" data-action="analyze-fit" ${pendingAttr("fit")}>${S.pending.has("fit") ? "Checking" : "Check"}</button>`
        }
      </div>
      <div class="tile">
        <div class="tile-label">Salary</div>
        ${
          sal
            ? `<div class="tile-value text" title="${esc(sal)}">${esc(sal)}</div>`
            : canProbe
            ? `<button class="link" type="button" data-action="probe-salary" ${pendingAttr("salary")}>${S.pending.has("salary") ? "Estimating" : "Estimate"}</button>`
            : `<div class="tile-value text muted">Not listed</div>`
        }
      </div>
    </div>`;
}

function tracker(job) {
  const idx = TRACKER_STEPS.indexOf(job.status);
  if (idx < 0) {
    const notes = {
      discovered: "Shortlist this job to start an application.",
      skipped: "You skipped this job.",
      blocked: `Hidden by your filters${job.blocked_reason ? ": " + job.blocked_reason : "."}`,
      no_reply: "Closed: no reply.",
      rejected: "Closed: not selected.",
    };
    return `<div class="tracker-note">${esc(notes[job.status] || "")}</div>`;
  }
  const labels = { shortlisted: "Shortlisted", tailored: "Tailored", applied: "Applied", interview: "Interview" };
  return `
    <div class="tracker" role="img" aria-label="Stage: ${labels[job.status]}">
      <span class="tracker-fill" style="width:${(idx / 3) * 75}%"></span>
      ${TRACKER_STEPS.map(
        (s, i) => `<div class="tracker-step ${i < idx ? "done" : i === idx ? "current " + s : ""}"><i></i>${labels[s]}</div>`
      ).join("")}
    </div>`;
}

function jobBar(job) {
  const t = tailorState(job.id);
  const id = job.id;
  let primary = "";
  const p = (action, label, extra = "") =>
    `<button class="btn primary big" type="button" data-action="${action}" data-id="${id}" ${extra}>${label}</button>`;
  if (t) {
    primary = p("show-application", t.running ? "Writing your CV and cover letter" : "Waiting for its turn", "disabled");
  } else if (job.status === "discovered") {
    primary = `<button class="btn tonal big" type="button" data-action="skip" data-id="${id}">Skip</button>${p("shortlist", "Shortlist")}`;
  } else if (job.status === "shortlisted") {
    primary = p("tailor-from-page", job.tailored_package ? "Write again with AI" : "Write CV and cover letter");
  } else if (job.status === "tailored") {
    primary = p("mark-applied", "Mark as applied");
  } else if (job.status === "applied") {
    primary = p("mark-interview", "Got an interview");
  } else if (job.status === "skipped") {
    primary = p("restore", "Put back in Inbox");
  } else if (job.status === "blocked") {
    primary = p("shortlist", "Shortlist anyway");
  } else if (job.status === "no_reply" || job.status === "rejected") {
    primary = p("shortlist", "Reopen as shortlisted");
  }
  const menu = MOVE_TO.map((s) =>
    s === null
      ? "<hr />"
      : `<button type="button" role="menuitem" class="${s === job.status ? "current" : ""}" data-action="move-to" data-status="${s}" data-id="${id}">
           ${s === job.status ? icon("check", "sm") : '<span class="icon sm"></span>'}${esc(STATUS_LABEL[s])}</button>`
  ).join("");
  return `
    <div class="job-bar"><div class="job-bar-inner">
      <div class="menu-anchor">
        <button class="btn outline big" type="button" data-action="toggle-menu" aria-controls="move-menu" aria-expanded="false" aria-haspopup="menu">
          Move to ${icon("chevUp", "sm")}
        </button>
        <div class="menu up hidden" id="move-menu" role="menu">${menu}</div>
      </div>
      ${primary}
    </div></div>`;
}

function jobPage(job) {
  const meta = [job.location, job.work_type, job.work_arrangement, postedText(job)].filter(Boolean).join(" · ");
  const url = safeLink(job.url);
  const siteName = job.source === "manual" ? "the ad" : "SEEK";
  const tab = S.jobTab;
  const tabBtn = (id, label) =>
    `<button class="tab ${tab === id ? "active" : ""}" type="button" role="tab" aria-selected="${tab === id}" data-action="job-tab" data-tab="${id}">${label}</button>`;
  const body = tab === "application" ? applicationTab(job) : tab === "ad" ? adTab(job) : overviewTab(job);
  const tags = [];
  if (job.is_expired) tags.push('<span class="chip neg">This ad has closed</span>');
  if (job.is_agency) tags.push('<span class="chip">Recruitment agency</span>');
  if (job.synced_from_phone) tags.push('<span class="chip">From your phone</span>');
  if (job.is_link_out) tags.push('<span class="chip">Apply on the company site</span>');

  return `
    <div class="job-page">
      <div class="job-scroll" data-scroll="job-${job.id}-${tab}">
        <div class="job-inner">
          <div class="job-topbar">
            <button class="icon-btn back-btn" type="button" data-action="close-job" aria-label="Back to the list">${icon("back")}</button>
            ${url ? `<a class="icon-btn" href="${esc(url)}" target="_blank" rel="noopener noreferrer" title="Open on ${siteName}" aria-label="Open on ${siteName}">${icon("open")}</a>` : ""}
            <div class="menu-anchor">
              <button class="icon-btn" type="button" data-action="toggle-menu" aria-controls="job-menu" aria-expanded="false" aria-haspopup="menu" aria-label="More">${icon("more")}</button>
              <div class="menu down hidden" id="job-menu" role="menu">
                ${job.source !== "manual" ? `<button type="button" role="menuitem" data-action="probe-salary">Estimate the salary</button>` : ""}
                ${job.source !== "manual" ? `<button type="button" role="menuitem" data-action="refresh-ad">Load the ad again</button>` : ""}
                <button type="button" role="menuitem" data-action="block-employer">Block this employer</button>
                ${job.tailored_package ? `<hr /><button type="button" role="menuitem" data-action="reset-docs">Delete the CV and cover letter</button>` : ""}
              </div>
            </div>
          </div>
          <div>
            <div class="job-company">${esc(job.company)}</div>
            <h2 class="job-h1">${esc(job.title)}</h2>
            <div class="job-meta">${esc(meta)}</div>
          </div>
          ${tags.length ? `<div class="chips">${tags.join("")}</div>` : ""}
          ${tiles(job)}
          ${tracker(job)}
          <div class="tabs" role="tablist">${tabBtn("overview", "Overview")}${tabBtn("application", "Application")}${tabBtn("ad", "Job ad")}</div>
          <div class="tab-body" role="tabpanel">${body}</div>
        </div>
      </div>
      ${jobBar(job)}
    </div>`;
}

// ----- Overview -----

function overviewTab(job) {
  const fit = job.llm_fit;
  const bd = job.score_breakdown || {};
  const pos = bd.matched_positive || [];
  const neg = [...(bd.matched_negative || []), ...(bd.hard_exclude_hits || [])];
  const list = (items) => `<ul class="plain">${items.map((i) => `<li>${esc(i)}</li>`).join("")}</ul>`;

  const fitCard = fit
    ? `<div class="fit-card">
         <div class="fit-head">${icon("sparkle")}${esc(fit.verdict || "AI fit")}
           <span class="grow"></span>
           <button class="btn sm" type="button" data-action="analyze-fit" ${pendingAttr("fit")}>${S.pending.has("fit") ? "Checking" : "Check again"}</button></div>
         ${fit.role_angle ? `<div><span class="muted">Best angle:</span> ${esc(fit.role_angle)}</div>` : ""}
         <p>${esc(fit.rationale || "")}</p>
         <div class="fit-cols">
           <div><h4>What you bring</h4>${list(fit.strengths || [])}</div>
           <div><h4>Gaps and risks</h4>${(fit.gaps_and_risks || []).length ? list(fit.gaps_and_risks) : '<span class="muted">None found.</span>'}</div>
         </div>
         ${(fit.recommended_projects || []).length ? `<div class="small muted">Projects to lead with: ${esc(fit.recommended_projects.join(", "))}</div>` : ""}
       </div>`
    : `<div class="fit-card">
         <div class="fit-head">${icon("sparkle")}How well do you fit?</div>
         <p class="muted">AI reads the ad against your CV profile and gives an honest score, your strengths and the gaps.</p>
         <div><button class="btn tonal" type="button" data-action="analyze-fit" ${pendingAttr("fit")}>${S.pending.has("fit") ? "Checking your fit" : "Check my fit with AI"}</button></div>
       </div>`;

  const rules =
    pos.length || neg.length || (bd.notes || []).length
      ? `<div class="panel">
           <h3>Why it scored ${job.score}</h3>
           <div class="chips">
             ${pos.map((k) => `<span class="chip pos">${esc(k)}</span>`).join("")}
             ${neg.map((k) => `<span class="chip neg">${esc(k)}</span>`).join("")}
           </div>
           ${(bd.notes || []).length ? `<div class="small muted" style="margin-top:8px">${esc(bd.notes.join(" · "))}</div>` : ""}
           <div class="small muted" style="margin-top:8px">Scores come from your <a href="#you/match-rules">match rules</a>.</div>
         </div>`
      : "";

  const glance =
    (job.bullet_points || []).length || job.teaser
      ? `<div class="panel"><h3>At a glance</h3>${job.teaser ? `<p>${esc(job.teaser)}</p>` : ""}${(job.bullet_points || []).length ? list(job.bullet_points) : ""}</div>`
      : "";

  const events = [];
  if (job.first_seen_at) events.push([job.first_seen_at, "Found"]);
  if (job.tailored_at) events.push([job.tailored_at, "CV and cover letter written"]);
  if (job.applied_at) events.push([job.applied_at, "Applied"]);
  for (const log of job.apply_log || []) {
    events.push([log.at, `${STATUS_LABEL[log.status] || log.status}${log.note ? ": " + log.note : ""}`]);
  }
  if (job.status_updated_at && !["discovered"].includes(job.status)) {
    events.push([job.status_updated_at, `Moved to ${STATUS_LABEL[job.status]}`]);
  }
  events.sort((a, b) => String(a[0]).localeCompare(String(b[0])));

  return `
    ${fitCard}
    ${rules}
    ${glance}
    <div class="panel">
      <h3>Your notes</h3>
      <textarea id="job-notes" data-keep="notes-${job.id}" rows="3" placeholder="Anything to remember about this job. Saved as you type.">${esc(job.user_notes || "")}</textarea>
    </div>
    <div class="panel">
      <h3>History</h3>
      <ul class="timeline">${events.map(([at, what]) => `<li><b>${esc(what)}</b> · ${esc(dateTimeLabel(at))}</li>`).join("")}</ul>
    </div>`;
}

// ----- Application -----

function applicationTab(job) {
  const pkg = job.tailored_package;
  const t = tailorState(job.id);
  const lastError = (S.queue.last_errors || {})[job.id];
  const parts = [];

  if (t && t.running) {
    parts.push(`
      <div class="panel tonal" role="status">
        <div class="row between">
          <strong>Writing your CV and cover letter</strong>
          <span class="muted" data-since="${esc(t.started_at)}">${esc(elapsedLabel(t.started_at))}</span>
        </div>
        <div style="margin-top:4px">Step ${t.step} of ${t.step_total} · ${esc(t.step_label)}</div>
        <div class="progress"><i style="width:${Math.round(((t.step - 0.5) / t.step_total) * 100)}%"></i></div>
        <div class="small muted" style="margin-top:8px">This usually takes under a minute. You can keep using Job Scout while it runs.</div>
      </div>`);
  } else if (t && t.waiting) {
    parts.push(`<div class="panel tonal" role="status"><strong>Waiting for its turn</strong>
      <div class="small muted">A few are written at a time so the AI service doesn't slow down.</div></div>`);
  } else if (lastError) {
    parts.push(`<div class="panel error" role="alert"><strong>Couldn't write the CV and cover letter</strong>
      <div style="margin-top:4px">${esc(lastError)}</div></div>`);
  }

  const angle = `
    <label class="field">Anything to emphasise? (optional)
      <input id="angle" data-keep="angle-${job.id}" type="text" placeholder="e.g. lead with my test and validation work" />
    </label>`;

  if (!pkg) {
    if (!t) {
      parts.push(`
        <div class="panel stack">
          <div><h3>No CV or cover letter yet</h3>
          <p class="muted">AI writes both from your CV profile, aimed at this ad. It only uses facts from your profile.</p></div>
          ${angle}
          <div><button class="btn primary" type="button" data-action="tailor-from-page">${icon("sparkle")}Write CV and cover letter</button></div>
        </div>`);
    }
  } else {
    const link = (href, label, cls = "tonal") =>
      href ? `<a class="btn sm ${cls}" href="${esc(href)}" target="_blank" rel="noopener">${label}</a>` : "";
    const order = (pkg.section_order || []).length ? "Custom section order" : "Standard section order";
    parts.push(`
      <div class="panel stack">
        <div class="row between wrap">
          <h3 style="margin:0">Your documents</h3>
          <span class="small muted">${job.tailored_at ? `Written ${esc(agoLabel(job.tailored_at))}` : ""}${pkg.model_used && pkg.model_used !== "saved" ? ` with ${esc(pkg.model_used)}` : ""}</span>
        </div>
        ${pkg.pdf_error ? `<div class="panel warn" role="alert"><strong>The PDFs couldn't be made.</strong> ${esc(pkg.pdf_error)}</div>` : ""}
        <div>
          <div class="section-title">CV</div>
          <div class="doc-row">
            ${link(pkg.cv_pdf_url, `${icon("doc", "sm")}Open PDF`)}
            ${link(pkg.cv_html_url, "Preview in browser", "outline")}
            <button class="btn sm outline" type="button" data-action="section-order" title="${order}">Section order</button>
          </div>
          ${pkg.tailored_headline ? `<div class="small muted" style="margin-top:8px">Headline: ${esc(pkg.tailored_headline)}</div>` : ""}
        </div>
        <div>
          <div class="section-title">Cover letter</div>
          <div class="doc-row">
            ${link(pkg.cover_letter_pdf_url, `${icon("doc", "sm")}Open PDF`)}
            ${link(pkg.cover_letter_html_url, "Preview in browser", "outline")}
            <button class="btn sm outline" type="button" data-action="copy-cover">${icon("copy", "sm")}Copy text</button>
            <button class="btn sm outline" type="button" data-action="edit-draft">${icon("edit", "sm")}Edit text</button>
          </div>
          <div class="cover-text" style="margin-top:10px" data-scroll="cover-${job.id}" tabindex="0">${esc(pkg.cover_letter_body || "")}</div>
        </div>
        ${
          t
            ? ""
            : `${angle}
        <div class="doc-row">
          <button class="btn sm tonal" type="button" data-action="tailor-from-page">${icon("sparkle", "sm")}Write again with AI</button>
          <button class="btn sm outline" type="button" data-action="build-pdfs" ${pendingAttr("pdfs")}>${S.pending.has("pdfs") ? "Building the PDFs" : "Build PDFs again"}</button>
        </div>`
        }
      </div>`);

    const answers = Object.entries(pkg.suggested_screening_answers || {});
    if (answers.length) {
      parts.push(`
        <div class="panel"><h3>Answers for the application questions</h3>
          <div class="stack">${answers
            .map(
              ([q, a], i) => `<div><div class="muted small">${esc(q)}</div>
                <div class="row" style="align-items:flex-start"><div class="grow">${esc(a)}</div>
                <button class="icon-btn" type="button" data-action="copy-answer" data-index="${i}" aria-label="Copy this answer" title="Copy">${icon("copy", "sm")}</button></div></div>`
            )
            .join("")}</div>
        </div>`);
    }
    if ((pkg.truth_audit_notes || []).length) {
      parts.push(`
        <div class="panel"><h3>Left out on purpose</h3>
          <p class="muted small" style="margin-bottom:6px">The ad asks for these and your profile doesn't show them, so they were not claimed.</p>
          <ul class="plain">${pkg.truth_audit_notes.map((n) => `<li>${esc(n)}</li>`).join("")}</ul>
        </div>`);
    }
  }

  parts.push(chatCard(job));
  parts.push(applyCard(job));
  return parts.join("");
}

function chatCard(job) {
  const chat = S.chat;
  if (!chat) return `<div class="panel chat"><div class="chat-head">${icon("sparkle")}Talk it through with AI</div><div class="muted small">Loading the chat</div></div>`;
  const bubbles = chat.messages.map((m) => {
    if (m.from_user) return `<div class="bubble me">${esc(m.text)}</div>`;
    const meta = [];
    if (m.changed && m.changed.length) {
      meta.push(
        `<b>Changed:</b> ${esc(m.changed.join(", "))}` +
          (m.undone
            ? " (undone)"
            : m.can_undo
            ? ` <button class="btn sm" type="button" data-action="chat-undo" data-mid="${m.id}" ${pendingAttr("chat-undo")}>Undo this change</button>`
            : "")
      );
    }
    if (m.cost_label) meta.push(esc(m.cost_label));
    let offer = "";
    if (m.note_suggestion) {
      if (m.note_choice === "pending") {
        offer = `<div class="note-offer">Remember this for every job? <b>"${esc(m.note_suggestion)}"</b>
          <div class="row" style="margin-top:6px">
            <button class="btn sm tonal" type="button" data-action="chat-note" data-mid="${m.id}" data-save="1">Save to About me</button>
            <button class="btn sm" type="button" data-action="chat-note" data-mid="${m.id}" data-save="0">No thanks</button>
          </div></div>`;
      } else if (m.note_choice === "saved") {
        offer = `<div class="note-offer muted small">Saved to About me: "${esc(m.note_suggestion)}"</div>`;
      }
    }
    return `<div class="bubble ai ${m.failed ? "failed" : ""}">${esc(m.text)}${meta.length ? `<span class="meta">${meta.join(" · ")}</span>` : ""}${offer}</div>`;
  });
  if (S.chatSending) {
    if (S.chatSending.text) bubbles.push(`<div class="bubble me">${esc(S.chatSending.text)}</div>`);
    bubbles.push(`<div class="bubble ai muted" role="status">Thinking</div>`);
  }
  const noKey = /Add an AI key/.test(chat.cost_hint || "");
  return `
    <div class="panel chat">
      <div class="chat-head">${icon("sparkle")}Talk it through with AI<span class="grow"></span>
        ${chat.messages.length ? `<button class="btn sm" type="button" data-action="chat-clear">Clear</button>` : ""}
        ${chat.can_restore ? `<button class="btn sm" type="button" data-action="chat-restore">Bring the chat back</button>` : ""}
      </div>
      <div class="muted small">${
        chat.has_draft
          ? "Ask about the job, or ask for changes to your CV and cover letter. Changes can be undone."
          : "Ask about the job or what to emphasise. Once a CV is written, the AI can change it for you here."
      }</div>
      ${bubbles.length ? `<div class="chat-log">${bubbles.join("")}</div>` : ""}
      <div class="chat-input">
        <textarea id="chat-input" data-keep="chat-${job.id}" rows="1" placeholder="${chat.has_draft ? "e.g. Make the cover letter shorter" : "e.g. What should I lead with for this job?"}" aria-label="Message to the AI" ${noKey ? "disabled" : ""}></textarea>
        <button class="send-btn" type="button" data-action="chat-send" aria-label="Send" ${S.chatSending || noKey ? "disabled" : ""}>${icon("send")}</button>
      </div>
      <div class="muted small">${noKey ? `<a href="#you/ai-provider">${esc(chat.cost_hint)}</a>` : esc(chat.cost_hint || "")}</div>
    </div>`;
}

function applyCard(job) {
  const sess = applySessions.get(job.id);
  const url = safeLink(job.url);
  let result = "";
  if (sess) {
    const filled = sess.filled_fields || [];
    const unmatched = sess.unmatched_questions || [];
    result = `
      <div class="panel tonal">
        <div>${esc(sess.message || "")}</div>
        ${filled.length ? `<div class="small" style="margin-top:8px"><b>Filled in:</b><ul class="plain">${filled.map((f) => `<li>${esc(f)}</li>`).join("")}</ul></div>` : ""}
        ${unmatched.length ? `<div class="small" style="margin-top:8px"><b>Questions left for you:</b><ul class="plain">${unmatched.map((f) => `<li>${esc(f)}</li>`).join("")}</ul>
          <a href="#you/answers">Add answers to your Answer bank</a> so they are filled in next time.</div>` : ""}
      </div>`;
  }
  const applied = ["applied", "interview", "no_reply", "rejected"].includes(job.status);
  return `
    <div class="panel stack">
      <div><h3>Apply</h3>
      <p class="muted">Job Scout can open the application in its own browser window, attach your documents and fill in the answers it knows.
        It always stops before Submit, so you check and send it yourself.${
          !job.tailored_package ? " With no tailored CV for this job, your general CV is attached instead." : ""
        }</p></div>
      <div class="doc-row">
        ${url ? `<button class="btn tonal" type="button" data-action="prepare-apply" ${pendingAttr("apply")}>${S.pending.has("apply") ? "Opening the application" : "Fill in the application for me"}</button>` : ""}
        ${url ? `<a class="btn outline" href="${esc(url)}" target="_blank" rel="noopener noreferrer">${icon("open", "sm")}Open the ad myself</a>` : ""}
        ${applied ? "" : `<button class="btn outline" type="button" data-action="mark-applied" data-id="${job.id}">${icon("check", "sm")}Mark as applied</button>`}
      </div>
      ${url ? "" : `<div class="muted small">This job was pasted in without a link, so open the employer's page yourself and use the PDFs above.</div>`}
      ${result}
    </div>`;
}

// ----- Job ad -----

function adTab(job) {
  const questions = job.screening_questions || [];
  const qs = questions.length
    ? `<div class="panel"><h3>Questions on the application form</h3><ul class="plain">${questions.map((q) => `<li>${esc(q)}</li>`).join("")}</ul></div>`
    : "";
  if (job.description_html) return `${qs}<div class="job-ad">${safeJobAdHtml(job.description_html)}</div>`;
  if (job.description_text) return `${qs}<div class="job-ad" style="white-space:pre-wrap">${esc(job.description_text)}</div>`;
  return `<div class="empty"><h3>The full ad isn't saved yet</h3>
    ${job.teaser ? `<p>${esc(job.teaser)}</p>` : ""}
    <p style="margin-top:12px"><button class="btn tonal" type="button" data-action="refresh-ad" ${pendingAttr("ad")}>${S.pending.has("ad") ? "Loading the ad" : "Load the full ad"}</button></p></div>`;
}

// ---------- Job page actions ----------

ACTIONS["close-job"] = () => go(`#${S.view}`);
ACTIONS["job-tab"] = (el) => go(jobHash(S.selectedId, el.dataset.tab));
ACTIONS["show-application"] = () => go(jobHash(S.selectedId, "application"));
ACTIONS["move-to"] = (el) => moveJob(Number(el.dataset.id), el.dataset.status);

ACTIONS["tailor-from-page"] = async () => {
  const job = S.job;
  if (!job) return;
  const angleEl = $("angle");
  const angle = angleEl ? angleEl.value.trim() : "";
  if (job.status === "discovered") await moveJob(job.id, "shortlisted", { quiet: true });
  const ok = await enqueueTailor([job.id], angle);
  if (ok) {
    if (angleEl) angleEl.value = "";
    go(jobHash(job.id, "application"));
  }
};

ACTIONS["analyze-fit"] = () =>
  withPending("fit", async () => {
    const id = S.selectedId;
    const res = await api(`/api/jobs/${id}/analyze-fit`, { method: "POST" });
    takeJob(res.job);
  });

ACTIONS["probe-salary"] = () =>
  withPending("salary", async () => {
    const job = await api(`/api/jobs/${S.selectedId}/probe-salary`, { method: "POST" });
    takeJob(job);
    if (!salaryText(job)) toast("SEEK didn't give a salary range for this job.");
  });

ACTIONS["refresh-ad"] = () =>
  withPending("ad", async () => {
    const job = await api(`/api/jobs/${S.selectedId}/refresh-detail`, { method: "POST" });
    takeJob(job);
    toast("The ad was loaded again.");
  });

ACTIONS["build-pdfs"] = () =>
  withPending("pdfs", async () => {
    const res = await api(`/api/jobs/${S.selectedId}/build-pdfs`, { method: "POST" });
    takeJob(res.job);
    const err = res.job.tailored_package && res.job.tailored_package.pdf_error;
    toast(err ? "The PDFs still couldn't be made." : "PDFs rebuilt.", { error: !!err });
  });

ACTIONS["copy-cover"] = () => copyText(S.job.tailored_package.cover_letter_body || "", "Cover letter copied");
ACTIONS["copy-answer"] = (el) => {
  const entries = Object.values(S.job.tailored_package.suggested_screening_answers || {});
  copyText(entries[Number(el.dataset.index)] || "", "Answer copied");
};

ACTIONS["reset-docs"] = async () => {
  const job = S.job;
  const ok = await confirmDialog({
    title: "Delete the CV and cover letter?",
    message: `This removes the documents written for ${job.title}. It can't be undone, but you can write them again.`,
    confirmLabel: "Delete",
    danger: true,
  });
  if (!ok) return;
  try {
    const res = await api(`/api/jobs/${job.id}/reset-tailored`, { method: "POST" });
    takeJob(res.job);
    renderList();
    renderDetail();
    loadChat(job.id);
    toast("Documents deleted.");
  } catch (err) {
    toastError(err);
  }
};

ACTIONS["block-employer"] = async () => {
  const job = S.job;
  const company = (job.company || "").trim();
  if (!company) return;
  try {
    const cfg = await api("/api/config");
    if (cfg.blocked_companies.some((c) => c.toLowerCase() === company.toLowerCase())) {
      toast(`${company} is already blocked.`);
      return;
    }
    const before = [...cfg.blocked_companies];
    cfg.blocked_companies.push(company);
    await api("/api/config", { method: "PUT", body: cfg });
    await loadJobs();
    await loadJob(job.id);
    toast(`${company} is blocked. Its new jobs go under Hidden by your filters.`, {
      action: "Undo",
      onAction: async () => {
        try {
          const now = await api("/api/config");
          now.blocked_companies = before;
          await api("/api/config", { method: "PUT", body: now });
          await loadJobs();
          if (S.selectedId === job.id) await loadJob(job.id);
        } catch (err) {
          toastError(err);
        }
      },
    });
  } catch (err) {
    toastError(err);
  }
};

ACTIONS["prepare-apply"] = () =>
  withPending("apply", async () => {
    const id = S.selectedId;
    let res = await api(`/api/jobs/${id}/prepare-apply`, { method: "POST", body: { ignore_cooldown: false } });
    if (res.cooldown_warning) {
      const ok = await confirmDialog({
        title: "You applied here recently",
        message: res.message.replace(" Confirm override to proceed anyway.", "") + " Apply to this one as well?",
        confirmLabel: "Carry on",
      });
      if (!ok) return;
      res = await api(`/api/jobs/${id}/prepare-apply`, { method: "POST", body: { ignore_cooldown: true } });
    }
    if (res.session) applySessions.set(id, res.session);
  });

// Notes save themselves shortly after typing stops.
document.addEventListener("input", (e) => {
  if (e.target.id !== "job-notes") return;
  const id = S.selectedId;
  const value = e.target.value;
  clearTimeout(_notesTimer);
  _notesTimer = setTimeout(async () => {
    try {
      const updated = await api(`/api/jobs/${id}`, { method: "PATCH", body: { user_notes: value } });
      const slim = S.byId.get(id);
      if (slim) slim.user_notes = updated.user_notes;
      if (S.job && S.job.id === id) S.job.user_notes = updated.user_notes;
    } catch (err) {
      toastError(err);
    }
  }, 700);
});

// ----- Editing the draft by hand -----

ACTIONS["edit-draft"] = () => {
  const job = S.job;
  const pkg = job.tailored_package;
  openDialog({
    title: "Edit the text",
    body: `
      <label class="field">CV headline<input id="ed-headline" type="text" value="${esc(pkg.tailored_headline || "")}" /></label>
      <label class="field">CV profile summary<textarea id="ed-summary" rows="4">${esc(pkg.tailored_summary || "")}</textarea></label>
      <label class="field">Cover letter subject<input id="ed-subject" type="text" value="${esc(pkg.cover_letter_subject || "")}" /></label>
      <label class="field">Cover letter<textarea id="ed-body" rows="12">${esc(pkg.cover_letter_body || "")}</textarea></label>
      <p class="muted small">To change job history, projects or skills on this CV, ask in the chat or edit your CV profile and write it again.</p>`,
    foot: `<button class="btn" type="button" data-close>Cancel</button>
           <button class="btn primary" type="button" id="ed-save">Save and rebuild PDFs</button>`,
    onOpen: (root, close) => {
      const btn = root.querySelector("#ed-save");
      btn.addEventListener("click", async () => {
        btn.disabled = true;
        btn.textContent = "Saving and rebuilding";
        try {
          const res = await api(`/api/jobs/${job.id}/draft`, {
            method: "PUT",
            body: {
              tailored_headline: root.querySelector("#ed-headline").value,
              tailored_summary: root.querySelector("#ed-summary").value,
              cover_letter_subject: root.querySelector("#ed-subject").value,
              cover_letter_body: root.querySelector("#ed-body").value,
            },
          });
          takeJob(res.job);
          close();
          renderDetail();
          toast("Saved. The PDFs were rebuilt.");
        } catch (err) {
          toastError(err);
          btn.disabled = false;
          btn.textContent = "Save and rebuild PDFs";
        }
      });
    },
  });
};

ACTIONS["section-order"] = async () => {
  const job = S.job;
  let all;
  try {
    all = (await api("/api/cv-sections")).sections;
  } catch (err) {
    toastError(err);
    return;
  }
  const saved = job.tailored_package.section_order || [];
  const pinned = all.filter((s) => s.pinned);
  const movable = all.filter((s) => !s.pinned);
  // Rows in the order on the page, then any hidden ones at the end.
  let rows = saved.length
    ? [
        ...saved.filter((id) => movable.some((s) => s.id === id)).map((id) => ({ id, on: true })),
        ...movable.filter((s) => !saved.includes(s.id)).map((s) => ({ id: s.id, on: false })),
      ]
    : movable.map((s) => ({ id: s.id, on: true }));
  const titleOf = (id) => (all.find((s) => s.id === id) || {}).title || id;

  openDialog({
    title: "Order of the CV sections",
    narrow: true,
    body: `<p class="muted small">The AI picks an order to suit each job. Move sections up or down, or untick one to leave it off this CV.</p>
           <div id="so-rows" class="stack" style="gap:6px"></div>`,
    foot: `<button class="btn" type="button" id="so-reset" style="margin-right:auto">Standard order</button>
           <button class="btn" type="button" data-close>Cancel</button>
           <button class="btn primary" type="button" id="so-save">Save</button>`,
    onOpen: (root, close) => {
      const box = root.querySelector("#so-rows");
      const draw = () => {
        box.innerHTML =
          pinned.map((s) => `<div class="item" style="padding:8px 12px"><div class="item-head"><strong class="grow">${esc(s.title)}</strong><span class="muted small">Always first</span></div></div>`).join("") +
          rows
            .map(
              (r, i) => `<div class="item" style="padding:8px 12px"><div class="item-head">
                <label class="check grow"><input type="checkbox" data-i="${i}" ${r.on ? "checked" : ""} /> <strong>${esc(titleOf(r.id))}</strong></label>
                <button class="icon-btn" type="button" data-up="${i}" aria-label="Move ${esc(titleOf(r.id))} up" ${i === 0 ? "disabled" : ""}>${icon("up", "sm")}</button>
                <button class="icon-btn" type="button" data-down="${i}" aria-label="Move ${esc(titleOf(r.id))} down" ${i === rows.length - 1 ? "disabled" : ""}>${icon("down", "sm")}</button>
              </div></div>`
            )
            .join("");
      };
      draw();
      box.addEventListener("click", (e) => {
        const up = e.target.closest("[data-up]");
        const down = e.target.closest("[data-down]");
        const i = up ? Number(up.dataset.up) : down ? Number(down.dataset.down) : -1;
        if (i < 0) return;
        const j = up ? i - 1 : i + 1;
        if (j < 0 || j >= rows.length) return;
        [rows[i], rows[j]] = [rows[j], rows[i]];
        draw();
      });
      box.addEventListener("change", (e) => {
        if (e.target.dataset.i !== undefined) rows[Number(e.target.dataset.i)].on = e.target.checked;
      });
      const save = async (order) => {
        const btn = root.querySelector("#so-save");
        btn.disabled = true;
        btn.textContent = "Saving and rebuilding";
        try {
          const res = await api(`/api/jobs/${job.id}/draft`, { method: "PUT", body: { section_order: order } });
          takeJob(res.job);
          close();
          renderDetail();
          toast("Saved. The CV was rebuilt.");
        } catch (err) {
          toastError(err);
          btn.disabled = false;
          btn.textContent = "Save";
        }
      };
      root.querySelector("#so-save").addEventListener("click", () =>
        save([...pinned.map((s) => s.id), ...rows.filter((r) => r.on).map((r) => r.id)])
      );
      root.querySelector("#so-reset").addEventListener("click", () => save([]));
    },
  });
};

// ----- Chat -----

async function chatCall(path, method, body) {
  const id = S.selectedId;
  const res = await api(path, { method, body });
  if (res.job) takeJob(res.job);
  if (S.selectedId === id) {
    S.chat = { messages: res.messages, has_draft: res.has_draft, cost_hint: res.cost_hint, can_restore: res.can_restore };
  }
  return res;
}

ACTIONS["chat-send"] = async () => {
  const input = $("chat-input");
  const text = input ? input.value.trim() : "";
  if (!text || S.chatSending) return;
  const id = S.selectedId;
  input.value = "";
  S.chatSending = { text };
  renderDetail();
  scrollChatToEnd();
  try {
    await chatCall(`/api/jobs/${id}/chat`, "POST", { message: text });
  } catch (err) {
    toastError(err);
    const again = $("chat-input");
    if (again && !again.value) again.value = text;
  } finally {
    S.chatSending = false;
    renderList();
    renderDetail();
    scrollChatToEnd();
  }
};

function scrollChatToEnd() {
  const log = document.querySelector(".chat-log");
  if (log && log.lastElementChild) log.lastElementChild.scrollIntoView({ block: "nearest" });
}

document.addEventListener("keydown", (e) => {
  if (e.target.id === "chat-input" && e.key === "Enter" && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    ACTIONS["chat-send"]();
  }
});

ACTIONS["chat-undo"] = (el) =>
  withPending("chat-undo", async () => {
    await chatCall(`/api/jobs/${S.selectedId}/chat/${el.dataset.mid}/undo`, "POST");
    toast("Change undone. The PDFs were rebuilt.");
  });

ACTIONS["chat-note"] = async (el) => {
  try {
    const save = el.dataset.save === "1";
    await chatCall(`/api/jobs/${S.selectedId}/chat/${el.dataset.mid}/note`, "POST", { save });
    renderDetail();
    if (save) toast("Saved to About me. It is used for every job from now on.");
  } catch (err) {
    toastError(err);
  }
};

ACTIONS["chat-clear"] = async () => {
  try {
    await chatCall(`/api/jobs/${S.selectedId}/chat`, "DELETE");
    renderDetail();
    toast("Chat cleared. Your documents were not changed.", { action: "Undo", onAction: () => ACTIONS["chat-restore"]() });
  } catch (err) {
    toastError(err);
  }
};

ACTIONS["chat-restore"] = async () => {
  try {
    await chatCall(`/api/jobs/${S.selectedId}/chat/restore`, "POST");
    renderDetail();
  } catch (err) {
    toastError(err);
  }
};
