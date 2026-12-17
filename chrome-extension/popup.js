// Opens when you click the Job Scout button. Reads the SEEK ad in the current tab and sends it
// straight away, so one click saves the job. Then offers to open it in Job Scout or start writing the CV and cover letter.
"use strict";

const STAGES = {
  discovered: "In your Inbox",
  shortlisted: "In Pipeline, under To tailor",
  tailored: "In Pipeline, under Ready to apply",
  applied: "In Pipeline, under Waiting to hear back",
  interview: "In Pipeline, under Interviewing",
  no_reply: "In Pipeline, under Closed",
  rejected: "In Pipeline, under Closed",
  skipped: "In Pipeline, under Skipped",
  blocked: "In your Inbox, under Blocked",
};

const view = document.getElementById("view");
let tab = null;
let job = null; // what was read from the page, kept for the Tailor button

function esc(value) {
  return String(value ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
}

function show(html) {
  view.innerHTML = html;
}

// The same pages Job Scout accepts (parse_seek_job_page in desktop/app/sources/seek.py).
function isSeekJobPage(url) {
  let u;
  try {
    u = new URL(url);
  } catch (e) {
    return false;
  }
  const host = u.hostname.replace(/^www\./, "");
  const seek = ["seek.co.nz", "nz.seek.com", "seek.com.au", "au.seek.com"].includes(host);
  return u.protocol === "https:" && seek && (/\/job\/\d{6,12}(\/|$)/.test(u.pathname) || /^\d{6,12}$/.test(u.searchParams.get("jobId") || ""));
}

async function start() {
  [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  if (!tab || !isSeekJobPage(tab.url || "")) {
    show(`
      <h1>Open a SEEK job ad first</h1>
      <p class="muted">Go to the ad on SEEK (nz.seek.com or seek.com.au), then click Job Scout again. It sends the ad on screen to the dashboard on this computer.</p>`);
    return;
  }

  let result;
  try {
    [{ result }] = await chrome.scripting.executeScript({ target: { tabId: tab.id }, files: ["read-seek-job.js"] });
  } catch (e) {
    showProblem("Couldn't read this tab", "Reload the SEEK page and try again.");
    return;
  }
  if (!result || !result.title || !(result.description_html || result.description_text).trim()) {
    showProblem(
      "Couldn't find the job ad on this page",
      "Wait for the ad to finish loading and try again. If it still fails, SEEK may have changed its page: copy the ad text and use Add job, then Paste in Job Scout.",
    );
    return;
  }
  job = result;
  await send(false);
}

async function send(tailor) {
  show(`<p class="muted">${tailor ? "Starting the CV and cover letter…" : "Sending to Job Scout…"}</p>`);
  const answer = await chrome.runtime.sendMessage({ type: "send-job", tabId: tab.id, job: { ...job, tailor } });
  if (!answer || !answer.ok) {
    showSendProblem(answer || {});
    return;
  }
  showSaved(answer, tailor);
}

function showSaved(answer, askedToTailor) {
  const saved = answer.job || {};
  const score = Number(saved.score);
  const scoreClass = score >= 70 ? "strong" : score >= 50 ? "mid" : "weak";
  let note = answer.created ? `<div class="note ok">Saved to Job Scout.</div>` : `<div class="note ok">Already in Job Scout. Updated it with this ad.</div>`;
  if (askedToTailor && answer.tailor_queued) {
    note = `<div class="note ok">Writing the CV and cover letter now. Job Scout moves the job to Ready to apply when they're done.</div>`;
  } else if (askedToTailor && answer.tailor_error) {
    note = `<div class="note warn">Saved, but the CV and cover letter didn't start: ${esc(answer.tailor_error)}</div>`;
  }
  const stage = saved.status === "blocked" && saved.blocked_reason ? `Blocked: ${saved.blocked_reason}` : STAGES[saved.status] || "";
  const canTailor = saved.status === "shortlisted" && !(askedToTailor && answer.tailor_queued);

  show(`
    ${note}
    <div class="card">
      <div class="job-title">${esc(saved.title)}</div>
      <div class="muted small">${esc([saved.company, saved.location].filter(Boolean).join(" · "))}</div>
      <div class="row">
        ${Number.isFinite(score) ? `<span class="chip ${scoreClass}">Fit ${score}</span>` : ""}
        <span class="muted small">${esc(stage)}</span>
      </div>
    </div>
    <div class="actions">
      <button class="primary" type="button" id="open">Open in Job Scout</button>
      ${canTailor ? `<button type="button" id="tailor">Write CV and cover letter</button>` : ""}
    </div>`);
  document.getElementById("open").addEventListener("click", () => openDashboard(answer.base, answer.open_path));
  const tailorBtn = document.getElementById("tailor");
  if (tailorBtn) tailorBtn.addEventListener("click", () => send(true));
}

function showSendProblem(answer) {
  if (answer.problem === "offline") {
    showProblem(
      "Job Scout isn't running",
      "Start it with Start Job Scout.bat, wait for the dashboard to open, then click Job Scout again.",
    );
  } else if (answer.problem === "refused" || answer.problem === "too-old") {
    showProblem(
      "Job Scout turned this away",
      "Your Job Scout may be older than this extension. Update it to the latest version from GitHub and restart it.",
    );
  } else {
    showProblem("Couldn't save this job", answer.detail || `Job Scout answered with an error (${answer.status || "unknown"}).`);
  }
}

function showProblem(title, text) {
  show(`
    <div class="note bad"><strong>${esc(title)}</strong></div>
    <p class="muted">${esc(text)}</p>
    <div class="actions"><button type="button" id="again">Try again</button></div>`);
  document.getElementById("again").addEventListener("click", () => {
    show(`<p class="muted">Reading the job ad…</p>`);
    start();
  });
}

// Use the Job Scout tab if one is open, so the job doesn't open in a second copy of the dashboard.
async function openDashboard(base, path) {
  const url = `${base}${path || "/"}`;
  const open = await chrome.tabs.query({ url: ["http://127.0.0.1:8765/*", "http://localhost:8765/*"] });
  if (open.length) {
    await chrome.tabs.update(open[0].id, { url, active: true });
    await chrome.windows.update(open[0].windowId, { focused: true });
  } else {
    await chrome.tabs.create({ url });
  }
  window.close();
}

start();
