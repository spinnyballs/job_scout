// Sends the job to the Job Scout dashboard on this computer. The popup hands the job over and this
// finishes the send, so closing the popup early doesn't lose it. Chrome marks these requests with
// this extension's id (Origin: chrome-extension://<id>), which is how Job Scout knows who sent them:
// see desktop/app/security.py.
"use strict";

const JOB_SCOUT = "http://127.0.0.1:8765";

chrome.runtime.onMessage.addListener((message, sender, reply) => {
  if (sender.id !== chrome.runtime.id || !message || message.type !== "send-job") return false;
  sendJob(message.job, message.tabId).then(reply);
  return true; // reply comes later
});

async function sendJob(job, tabId) {
  let response;
  try {
    response = await fetch(`${JOB_SCOUT}/api/jobs/from-browser`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(job),
    });
  } catch (e) {
    mark(tabId, false);
    return { ok: false, problem: "offline" };
  }
  let body = null;
  try {
    body = await response.json();
  } catch (e) {
    // Not JSON: an old Job Scout, or something else answering on this port.
  }
  if (!response.ok) {
    mark(tabId, false);
    const detail = body && typeof body.detail === "string" ? body.detail : "";
    const problem = response.status === 403 ? "refused" : response.status === 404 ? "too-old" : "failed";
    return { ok: false, problem, detail, status: response.status };
  }
  mark(tabId, true);
  return { ok: true, ...body, base: JOB_SCOUT };
}

// A tick or a cross on the button for a few seconds, for when the popup was closed before the answer came.
function mark(tabId, ok) {
  if (!tabId) return;
  const tab = { tabId };
  chrome.action.setBadgeBackgroundColor({ ...tab, color: ok ? "#4ade80" : "#f87171" }).catch(() => {});
  chrome.action.setBadgeText({ ...tab, text: ok ? "✓" : "!" }).catch(() => {});
  setTimeout(() => chrome.action.setBadgeText({ ...tab, text: "" }).catch(() => {}), 6000);
}
