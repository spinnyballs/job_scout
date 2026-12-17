// The You tab: CV profile, About me, Answer bank, searches, filters, AI provider, phone sync.
"use strict";

const YOU_MENU = [
  {
    title: "For applications",
    rows: [
      { id: "cv-profile", icon: "person", title: "CV profile" },
      { id: "about-me", icon: "note", title: "About me" },
      { id: "answers", icon: "answers", title: "Answer bank" },
    ],
  },
  {
    title: "Finding jobs",
    rows: [
      { id: "searches", icon: "search", title: "Job searches" },
      { id: "blocked", icon: "block", title: "Blocked employers" },
      { id: "match-rules", icon: "sliders", title: "Match rules" },
    ],
  },
  {
    title: "App",
    rows: [
      { id: "ai-provider", icon: "sparkle", title: "AI provider" },
      { id: "phone-sync", icon: "phone", title: "Phone sync" },
      { id: "seek-sign-in", icon: "key", title: "SEEK sign-in" },
    ],
  },
];

// The open page: its data, whether it has unsaved changes, and small bits of view state.
const Y = { page: null, model: null, dirty: false, tab: "details", extra: {} };
const PAGES = {};

function getPath(obj, path) {
  return path.split(".").reduce((o, k) => (o == null ? o : o[k]), obj);
}
function setPath(obj, path, value) {
  const keys = path.split(".");
  const last = keys.pop();
  keys.reduce((o, k) => o[k], obj)[last] = value;
}
const lines = (text) => String(text || "").split("\n").map((s) => s.trim()).filter(Boolean);
const csv = (text) => String(text || "").split(",").map((s) => s.trim()).filter(Boolean);

// ---------- Shell + menu ----------

function renderYouShell() {
  $("view").innerHTML = `
    <section class="list-col" aria-label="You">
      <div class="list-head"><h1>You</h1></div>
      <div class="list-scroll" id="you-menu"></div>
    </section>
    <section class="detail-col" id="detail"><div class="page" id="you-page"></div></section>`;
  loadYouSummary();
}

async function loadYouSummary() {
  try {
    S.you = await api("/api/you");
  } catch (err) {
    S.you = S.you || null;
  }
  renderYouMenu();
}

function youRowSub(id) {
  const y = S.you;
  if (!y) return "";
  switch (id) {
    case "cv-profile":
      return `${plural(y.roles, "role")} · ${plural(y.projects, "project")} · ${plural(y.skills, "skill")}`;
    case "about-me":
      return y.about_me_notes ? `${plural(y.about_me_notes, "note")} the AI uses for every job` : "Tell the AI what matters to you";
    case "answers":
      return y.answers ? `${plural(y.answers, "saved answer")}` : "Answers for application questions";
    case "searches":
      return y.searches ? `${y.searches_on} of ${y.searches} turned on` : "None yet";
    case "blocked":
      return y.blocked_employers ? plural(y.blocked_employers, "employer") : "None";
    case "match-rules":
      return "How jobs are scored";
    case "ai-provider":
      return y.provider_ready ? `${y.provider_name}${y.provider_model ? " · " + y.provider_model : ""}` : "Needs a key";
    case "phone-sync":
      return y.sync_enabled ? `On · ${plural(y.paired_phones, "phone")} paired` : "Off";
    case "seek-sign-in":
      return "For filling in applications";
    default:
      return "";
  }
}

function renderYouMenu() {
  const box = $("you-menu");
  if (!box) return;
  const y = S.you;
  const head = y
    ? `<div style="padding:0 4px 6px">
         <div class="you-name">${esc(y.has_name ? y.full_name : "Add your name")}</div>
         <div class="muted">${esc(y.headline || "")}</div>
       </div>
       ${
         y.sample_leftovers && y.sample_leftovers.length
           ? `<div class="panel warn small">Your CV profile still has sample details (${esc(y.sample_leftovers.join(", "))}).
              They are left off your CVs until you replace them.</div>`
           : ""
       }`
    : "";
  box.innerHTML =
    head +
    YOU_MENU.map(
      (g) => `
      <div class="you-section">${g.title}</div>
      <div class="menu-group">${g.rows
        .map(
          (r) => `
        <button class="menu-row ${S.youPage === r.id ? "active" : ""}" type="button" data-action="you-open" data-page="${r.id}">
          ${icon(r.icon)}
          <span class="grow"><span class="menu-row-title">${r.title}</span><br /><span class="menu-row-sub">${esc(youRowSub(r.id))}</span></span>
          ${icon("chevRight", "chev")}
        </button>`
        )
        .join("")}</div>`
    ).join("");
}

ACTIONS["you-open"] = (el) => go(`#you/${el.dataset.page}`);
ACTIONS["you-back"] = () => go("#you");

/** Before leaving a page with unsaved changes, ask. Resolves true when it is fine to leave. */
async function leaveYouPage() {
  if (S.view !== "you" || !Y.dirty) return true;
  const ok = await confirmDialog({
    title: "Leave without saving?",
    message: "You have changes on this page that are not saved yet.",
    confirmLabel: "Leave",
    danger: true,
  });
  if (ok) Y.dirty = false;
  return ok;
}

window.addEventListener("beforeunload", (e) => {
  if (Y.dirty) e.preventDefault();
});

async function openYouPage() {
  const box = $("you-page");
  if (!box) return;
  const id = S.youPage;
  Y.page = id;
  Y.model = null;
  Y.dirty = false;
  Y.extra = {};
  Y.tab = "details";
  if (!id) {
    box.innerHTML = `<div class="empty" style="margin-top:20vh"><h3>Your details and settings</h3>Pick something on the left.</div>`;
    return;
  }
  const page = PAGES[id];
  if (!page) {
    box.innerHTML = `<div class="empty">That page doesn't exist.</div>`;
    return;
  }
  box.innerHTML = `<div class="page-inner"><h1>${esc(page.title)}</h1><div class="muted">Loading</div></div>`;
  try {
    await page.load();
  } catch (err) {
    if (Y.page === id) box.innerHTML = `<div class="page-inner"><h1>${esc(page.title)}</h1><div class="panel error">${esc(err.message)}</div></div>`;
    return;
  }
  if (Y.page === id) refreshYouPage();
}

function refreshYouPage() {
  const box = $("you-page");
  const page = PAGES[Y.page];
  if (!box || !page || !Y.model) return;
  const foot = page.save
    ? `<div class="page-foot">
         <span class="muted small" id="save-state">${Y.dirty ? "You have unsaved changes" : ""}</span>
         <button class="btn primary" type="button" data-action="you-save" ${pendingAttr("you-save")}>${S.pending.has("you-save") ? "Saving" : "Save"}</button>
       </div>`
    : "";
  rerender(
    box,
    `<div class="page-inner">
       <div class="row"><button class="icon-btn back-btn" type="button" data-action="you-back" aria-label="Back">${icon("back")}</button>
       <h1 style="font-size:24px;font-weight:500">${esc(page.title)}</h1></div>
       ${page.render()}
     </div>${foot}`
  );
}

function markDirty() {
  if (Y.dirty) return;
  Y.dirty = true;
  const el = $("save-state");
  if (el) el.textContent = "You have unsaved changes";
}

// Typing in a field marked data-bind updates the page's data straight away.
document.addEventListener("input", (e) => {
  const el = e.target.closest ? e.target.closest("[data-bind]") : null;
  if (!el || !Y.model || S.view !== "you") return;
  let value;
  if (el.type === "checkbox") value = el.checked;
  else if (el.dataset.kind === "lines") value = lines(el.value);
  else if (el.dataset.kind === "csv") value = csv(el.value);
  else if (el.dataset.kind === "int") value = el.value.trim() === "" ? null : Math.round(Number(el.value));
  else if (el.dataset.kind === "float") value = Number(el.value);
  else if (el.dataset.kind === "nullable") value = el.value || null;
  else value = el.value;
  setPath(Y.model, el.dataset.bind, value);
  markDirty();
});

ACTIONS["you-save"] = () =>
  withPending("you-save", async () => {
    await PAGES[Y.page].save();
    Y.dirty = false;
    loadYouSummary();
  });

ACTIONS["you-tab"] = (el) => {
  Y.tab = el.dataset.tab;
  refreshYouPage();
};

// Field builders. `keep` lets a field hold its text and cursor when the page is redrawn.
function fText(label, path, opts = {}) {
  const v = getPath(Y.model, path);
  return `<label class="field ${opts.wide ? "wide" : ""}">${esc(label)}
    <input type="${opts.type || "text"}" data-bind="${path}" data-keep="${path}" ${opts.kind ? `data-kind="${opts.kind}"` : ""}
      value="${esc(opts.kind === "csv" ? (v || []).join(", ") : v ?? "")}" placeholder="${esc(opts.placeholder || "")}" ${opts.min != null ? `min="${opts.min}"` : ""} ${opts.step ? `step="${opts.step}"` : ""} />
  </label>`;
}
function fArea(label, path, opts = {}) {
  const v = getPath(Y.model, path);
  return `<label class="field ${opts.wide === false ? "" : "wide"}">${esc(label)}
    <textarea data-bind="${path}" data-keep="${path}" rows="${opts.rows || 4}" ${opts.kind ? `data-kind="${opts.kind}"` : ""}
      placeholder="${esc(opts.placeholder || "")}">${esc(opts.kind === "lines" ? (v || []).join("\n") : v ?? "")}</textarea>
  </label>`;
}
function fCheck(label, path) {
  return `<label class="check"><input type="checkbox" data-bind="${path}" ${getPath(Y.model, path) ? "checked" : ""} /> ${esc(label)}</label>`;
}

/** Remove an item from a list on the page, with Undo. */
function removeFromList(list, index, what) {
  const [gone] = list.splice(index, 1);
  markDirty();
  refreshYouPage();
  toast(`${what} removed. Save to keep the change.`, {
    action: "Undo",
    onAction: () => {
      list.splice(Math.min(index, list.length), 0, gone);
      refreshYouPage();
    },
  });
}
function moveInList(list, index, delta) {
  const j = index + delta;
  if (j < 0 || j >= list.length) return;
  [list[index], list[j]] = [list[j], list[index]];
  markDirty();
  refreshYouPage();
}
function itemButtons(listPath, i, n, what) {
  return `
    <button class="icon-btn" type="button" data-action="list-move" data-list="${listPath}" data-index="${i}" data-delta="-1" aria-label="Move up" title="Move up" ${i === 0 ? "disabled" : ""}>${icon("up", "sm")}</button>
    <button class="icon-btn" type="button" data-action="list-move" data-list="${listPath}" data-index="${i}" data-delta="1" aria-label="Move down" title="Move down" ${i === n - 1 ? "disabled" : ""}>${icon("down", "sm")}</button>
    <button class="icon-btn" type="button" data-action="list-remove" data-list="${listPath}" data-index="${i}" data-what="${esc(what)}" aria-label="Remove" title="Remove">${icon("trash", "sm")}</button>`;
}
ACTIONS["list-move"] = (el) => moveInList(getPath(Y.model, el.dataset.list), Number(el.dataset.index), Number(el.dataset.delta));
ACTIONS["list-remove"] = (el) => removeFromList(getPath(Y.model, el.dataset.list), Number(el.dataset.index), el.dataset.what);

// ---------- CV profile ----------

PAGES["cv-profile"] = {
  title: "CV profile",
  async load() {
    const [profile, general] = await Promise.all([api("/api/profile"), api("/api/general-cv")]);
    profile.skill_groups = Object.entries(profile.skills || {}).map(([name, items]) => ({ name, items }));
    Y.model = profile;
    Y.extra = { general, audit: null };
  },
  render() {
    const p = Y.model;
    const tabs = [
      ["details", "Details"],
      ["experience", `Experience (${p.experiences.length})`],
      ["education", `Education (${p.education.length})`],
      ["projects", `Projects (${p.projects.length})`],
      ["skills", "Skills"],
      ["check", "AI check"],
      ["advanced", "Advanced"],
    ];
    const g = Y.extra.general || {};
    const left = (S.you && S.you.sample_leftovers) || [];
    let body = "";

    if (Y.tab === "details") {
      body = `
        <div class="field-grid">
          ${fText("Full name", "full_name")}
          ${fText("Headline", "headline", { placeholder: "e.g. Electronics Technician" })}
          ${fText("Phone", "phone")}
          ${fText("Email", "email", { type: "email" })}
          ${fText("Location", "location")}
          ${fText("Work rights", "work_rights", { placeholder: "e.g. NZ Citizen" })}
          ${fText("LinkedIn", "linkedin", { placeholder: "linkedin.com/in/your-name" })}
          ${fText("Website or portfolio", "website")}
          ${fText("Languages", "languages", { wide: true })}
          ${fArea("Profile summary", "base_summary", { rows: 5 })}
        </div>
        <p class="muted small">Anything left empty is simply left off your CV.</p>`;
    } else if (Y.tab === "experience") {
      body =
        p.experiences
          .map(
            (x, i) => `
          <div class="item">
            <div class="item-head"><strong class="grow">${esc(x.role || "New role")}${x.company ? " · " + esc(x.company) : ""}</strong>${itemButtons("experiences", i, p.experiences.length, "Role")}</div>
            <div class="field-grid">
              ${fText("Role", `experiences.${i}.role`)}
              ${fText("Company", `experiences.${i}.company`)}
              ${fText("Location", `experiences.${i}.location`)}
              ${fText("Dates", `experiences.${i}.dates`, { placeholder: "e.g. 2023 to present" })}
              ${fArea("What you did, one point per line", `experiences.${i}.bullets`, { kind: "lines", rows: 5 })}
              ${fText("Tags that help match jobs (comma separated)", `experiences.${i}.tags`, { kind: "csv", wide: true })}
            </div>
          </div>`
          )
          .join("") + `<div><button class="btn tonal" type="button" data-action="add-experience">${icon("plus", "sm")}Add a role</button></div>`;
    } else if (Y.tab === "education") {
      body =
        p.education
          .map(
            (x, i) => `
          <div class="item">
            <div class="item-head"><strong class="grow">${esc(x.degree || "New qualification")}</strong>${itemButtons("education", i, p.education.length, "Qualification")}</div>
            <div class="field-grid">
              ${fText("Qualification", `education.${i}.degree`)}
              ${fText("School or provider", `education.${i}.institution`)}
              ${fText("Dates", `education.${i}.dates`)}
              ${fText("Details (optional)", `education.${i}.details`)}
            </div>
          </div>`
          )
          .join("") + `<div><button class="btn tonal" type="button" data-action="add-education">${icon("plus", "sm")}Add a qualification</button></div>`;
    } else if (Y.tab === "projects") {
      body =
        p.projects
          .map(
            (x, i) => `
          <div class="item">
            <div class="item-head"><strong class="grow">${esc(x.name || "New project")}</strong>${itemButtons("projects", i, p.projects.length, "Project")}</div>
            <div class="field-grid">
              ${fText("Project name", `projects.${i}.name`, { wide: true })}
              ${fArea("What you built or did, one point per line", `projects.${i}.bullets`, { kind: "lines", rows: 4 })}
              ${fText("Tags that help match jobs (comma separated)", `projects.${i}.tags`, { kind: "csv", wide: true })}
            </div>
          </div>`
          )
          .join("") +
        `<div><button class="btn tonal" type="button" data-action="add-project">${icon("plus", "sm")}Add a project</button></div>
         <div class="item">
           <div class="item-head"><strong>Other projects</strong></div>
           ${fArea("One per line. These are listed by name at the end of the Projects section.", "additional_projects", { kind: "lines", rows: 4 })}
         </div>`;
    } else if (Y.tab === "skills") {
      body =
        p.skill_groups
          .map(
            (x, i) => `
          <div class="item">
            <div class="item-head"><strong class="grow">${esc(x.name || "New group")}</strong>${itemButtons("skill_groups", i, p.skill_groups.length, "Skill group")}</div>
            ${fText("Group name", `skill_groups.${i}.name`)}
            ${fArea("Skills, separated by commas", `skill_groups.${i}.items`, { kind: "csv", rows: 2 })}
          </div>`
          )
          .join("") + `<div><button class="btn tonal" type="button" data-action="add-skill-group">${icon("plus", "sm")}Add a skill group</button></div>`;
    } else if (Y.tab === "check") {
      const a = Y.extra.audit;
      const block = (title, items) =>
        items && items.length ? `<div class="item"><div class="item-head"><strong>${title}</strong></div><ul class="plain">${items.map((s) => `<li>${esc(s)}</li>`).join("")}</ul></div>` : "";
      body = `
        <div class="panel stack">
          <p class="muted">AI compares your saved profile with the jobs you have collected and suggests what to add or sharpen. Nothing is changed for you.</p>
          <div><button class="btn tonal" type="button" data-action="profile-audit" ${pendingAttr("audit")}>${icon("sparkle", "sm")}${S.pending.has("audit") ? "Checking your profile" : "Check my profile with AI"}</button></div>
          ${Y.dirty ? `<p class="small muted">Save first, so the check reads your latest changes.</p>` : ""}
        </div>
        ${
          a
            ? `${a.summary ? `<div class="panel">${esc(a.summary)}</div>` : ""}
               ${block("Skills the jobs ask for that your profile doesn't mention", a.missing_skills)}
               ${block("Ideas for project points", a.project_bullet_ideas)}
               ${block("Ideas for your summary", a.bio_suggestions)}
               ${block("Words worth adding, if they are true", a.keywords_to_add)}`
            : ""
        }`;
    } else {
      body = `
        <div class="item">
          <div class="item-head"><strong>Rules the AI must follow</strong></div>
          ${fArea("One rule per line. These stop the AI from inventing anything on your CV.", "strict_truth_rules", { kind: "lines", rows: 6 })}
        </div>
        <div class="item">
          <div class="item-head"><strong>The whole profile as text</strong></div>
          <p class="muted small">For pasting in a profile from somewhere else. Most people never need this.</p>
          <textarea id="raw-profile" rows="12" spellcheck="false" style="font-family:Consolas,monospace;font-size:12.5px"></textarea>
          <div class="row"><button class="btn sm outline" type="button" data-action="raw-profile-show">Show the current profile</button>
          <button class="btn sm tonal" type="button" data-action="raw-profile-apply">Use this text</button></div>
        </div>`;
    }

    return `
      ${left.length ? `<div class="panel warn">Still showing sample details: ${esc(left.join(", "))}. Replace them here. Until then they are left off your CVs.</div>` : ""}
      <div class="panel stack">
        <div class="row between wrap">
          <div><h3 style="margin:0">General CV</h3>
          <div class="muted small">Built from your whole profile, not aimed at one job. Used when you apply without a tailored CV.</div></div>
          <button class="btn sm tonal" type="button" data-action="build-general-cv" ${pendingAttr("general-cv")}>
            ${S.pending.has("general-cv") ? "Building" : g.exists ? "Build again" : "Build general CV"}</button>
        </div>
        ${
          g.exists
            ? `<div class="doc-row">
                 ${g.pdf_url ? `<a class="btn sm tonal" href="${esc(g.pdf_url)}" target="_blank" rel="noopener">${icon("doc", "sm")}Open PDF</a>` : ""}
                 ${g.html_url ? `<a class="btn sm outline" href="${esc(g.html_url)}" target="_blank" rel="noopener">Preview in browser</a>` : ""}
                 <span class="muted small" style="align-self:center">Built ${esc(agoLabel(g.built_at))}${g.profile_changed ? ". Your profile has changed since, so build it again." : ""}</span>
               </div>`
            : ""
        }
        ${g.pdf_error ? `<div class="panel warn"><strong>The PDF couldn't be made.</strong> ${esc(g.pdf_error)}</div>` : ""}
      </div>
      <div class="subtabs" role="tablist">${tabs
        .map(([id, label]) => `<button class="subtab ${Y.tab === id ? "active" : ""}" type="button" role="tab" aria-selected="${Y.tab === id}" data-action="you-tab" data-tab="${id}">${label}</button>`)
        .join("")}</div>
      ${body}`;
  },
  async save() {
    const p = { ...Y.model };
    p.skills = {};
    for (const g of p.skill_groups) {
      if (g.name.trim()) p.skills[g.name.trim()] = g.items;
    }
    delete p.skill_groups;
    p.education = p.education.map((e) => Object.fromEntries(Object.entries(e).map(([k, v]) => [k, String(v ?? "")])));
    const saved = await api("/api/profile", { method: "PUT", body: p });
    saved.skill_groups = Object.entries(saved.skills || {}).map(([name, items]) => ({ name, items }));
    Y.model = saved;
    Y.extra.general = await api("/api/general-cv");
    toast("CV profile saved.");
  },
};

const newId = (prefix) => `${prefix}_${Date.now().toString(36)}`;
ACTIONS["add-experience"] = () => {
  Y.model.experiences.push({ id: newId("exp"), role: "", company: "", location: "", dates: "", tags: [], bullets: [] });
  markDirty();
  refreshYouPage();
};
ACTIONS["add-education"] = () => {
  Y.model.education.push({ degree: "", institution: "", dates: "", details: "" });
  markDirty();
  refreshYouPage();
};
ACTIONS["add-project"] = () => {
  Y.model.projects.push({ id: newId("proj"), name: "", tags: [], bullets: [] });
  markDirty();
  refreshYouPage();
};
ACTIONS["add-skill-group"] = () => {
  Y.model.skill_groups.push({ name: "", items: [] });
  markDirty();
  refreshYouPage();
};
ACTIONS["raw-profile-show"] = () => {
  const copy = { ...Y.model };
  delete copy.skill_groups;
  copy.skills = Object.fromEntries(Y.model.skill_groups.filter((g) => g.name.trim()).map((g) => [g.name.trim(), g.items]));
  $("raw-profile").value = JSON.stringify(copy, null, 2);
};
ACTIONS["raw-profile-apply"] = () => {
  let parsed;
  try {
    parsed = JSON.parse($("raw-profile").value);
  } catch (err) {
    toast("That text isn't a valid profile: " + err.message, { error: true });
    return;
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    toast("That text isn't a valid profile.", { error: true });
    return;
  }
  const merged = { ...Y.model, ...parsed };
  for (const key of ["education", "experiences", "projects", "additional_projects", "strict_truth_rules"]) {
    if (!Array.isArray(merged[key])) merged[key] = [];
  }
  merged.skill_groups = Object.entries(merged.skills || {}).map(([name, items]) => ({ name, items: Array.isArray(items) ? items : csv(items) }));
  Y.model = merged;
  markDirty();
  refreshYouPage();
  toast("Loaded into the page. Check the other tabs, then Save.");
};
ACTIONS["profile-audit"] = () =>
  withPending("audit", async () => {
    Y.extra.audit = await api("/api/profile/audit", { method: "POST" });
  });
ACTIONS["build-general-cv"] = () =>
  withPending("general-cv", async () => {
    if (Y.dirty) {
      toast("Save your changes first, so the CV uses them.");
      return;
    }
    Y.extra.general = await api("/api/general-cv", { method: "POST" });
    toast(Y.extra.general.pdf_error ? "The page was built but the PDF couldn't be made." : "General CV built.", { error: !!Y.extra.general.pdf_error });
  });

// ---------- About me ----------

PAGES["about-me"] = {
  title: "About me",
  async load() {
    Y.model = await api("/api/about-me");
  },
  render() {
    const m = Y.model;
    return `
      <div class="panel stack">
        <p class="muted">Notes the AI reads every time it writes for you or answers in a chat: what you want from a job, what you won't do, how you like things worded. One note per line.</p>
        <textarea data-bind="text" data-keep="about" rows="12" maxlength="${m.max_chars}" id="about-text"
          placeholder="e.g. I prefer hands-on roles over desk work.&#10;I can't work night shifts.&#10;Keep my cover letters plain and direct.">${esc(m.text)}</textarea>
        <div class="muted small" id="about-count">${m.text.length} of ${m.max_chars} characters</div>
        <p class="muted small">The chat on a job page can offer to add a note here. It only saves one when you say so.</p>
      </div>`;
  },
  async save() {
    Y.model = await api("/api/about-me", { method: "PUT", body: { text: Y.model.text } });
    toast("About me saved.");
  },
};
document.addEventListener("input", (e) => {
  if (e.target.id === "about-text") $("about-count").textContent = `${e.target.value.length} of ${Y.model.max_chars} characters`;
});

// ---------- Answer bank ----------

const QA_CATEGORIES = [
  ["general", "General"],
  ["work_rights", "Work rights"],
  ["logistics", "Location, travel and hours"],
  ["salary", "Pay"],
  ["technical", "Skills and experience"],
];

PAGES["answers"] = {
  title: "Answer bank",
  async load() {
    const data = await api("/api/qa-bank");
    Y.model = { entries: data.entries || data.items || data || [] };
  },
  render() {
    const entries = Y.model.entries;
    return `
      <div class="panel row between wrap">
        <p class="muted grow">Answers to the questions application forms keep asking. Job Scout fills them in for you and gives them to the AI when it drafts new answers.</p>
        <button class="btn tonal" type="button" data-action="qa-edit" data-index="-1">${icon("plus", "sm")}Add an answer</button>
      </div>
      ${
        entries.length
          ? entries
              .map(
                (q, i) => `
          <div class="item">
            <div class="item-head">
              <strong class="grow">${esc(q.question_pattern)}</strong>
              <span class="chip">${esc((QA_CATEGORIES.find((c) => c[0] === q.category) || [null, q.category])[1])}</span>
              <button class="icon-btn" type="button" data-action="qa-edit" data-index="${i}" aria-label="Edit" title="Edit">${icon("edit", "sm")}</button>
              <button class="icon-btn" type="button" data-action="qa-delete" data-index="${i}" aria-label="Delete" title="Delete">${icon("trash", "sm")}</button>
            </div>
            <div style="white-space:pre-wrap">${esc(q.answer)}</div>
            ${q.notes ? `<div class="muted small">${esc(q.notes)}</div>` : ""}
          </div>`
              )
              .join("")
          : `<div class="empty"><h3>No saved answers yet</h3>Add one for a question you are often asked, like your notice period or work rights.</div>`
      }`;
  },
};

ACTIONS["qa-edit"] = (el) => {
  const index = Number(el.dataset.index);
  const q = index >= 0 ? Y.model.entries[index] : { question_pattern: "", answer: "", category: "general", notes: "", canonical_key: "" };
  openDialog({
    title: index >= 0 ? "Edit answer" : "Add an answer",
    body: `
      <label class="field">The question, or a few words from it
        <input id="qa-q" type="text" value="${esc(q.question_pattern)}" placeholder="e.g. notice period" data-autofocus /></label>
      <label class="field">Your answer<textarea id="qa-a" rows="4">${esc(q.answer)}</textarea></label>
      <label class="field">Kind of question
        <select id="qa-c">${QA_CATEGORIES.map(([v, l]) => `<option value="${v}" ${v === q.category ? "selected" : ""}>${l}</option>`).join("")}</select></label>
      <label class="field">Note to yourself (optional)<input id="qa-n" type="text" value="${esc(q.notes || "")}" /></label>`,
    foot: `<button class="btn" type="button" data-close>Cancel</button><button class="btn primary" type="button" id="qa-save">Save</button>`,
    onOpen: (root, close) => {
      root.querySelector("#qa-save").addEventListener("click", async () => {
        const question = root.querySelector("#qa-q").value.trim();
        const answer = root.querySelector("#qa-a").value.trim();
        if (!question || !answer) {
          toast("Fill in the question and your answer.", { error: true });
          return;
        }
        const key = q.canonical_key || question.toLowerCase().replace(/[^a-z0-9]+/g, "_").replace(/^_|_$/g, "").slice(0, 60);
        try {
          await api("/api/qa-bank", {
            method: "POST",
            body: { id: q.id || null, canonical_key: key, question_pattern: question, answer, category: root.querySelector("#qa-c").value, notes: root.querySelector("#qa-n").value.trim() },
          });
          close();
          await PAGES["answers"].load();
          refreshYouPage();
          loadYouSummary();
          toast("Answer saved.");
        } catch (err) {
          toastError(err);
        }
      });
    },
  });
};

ACTIONS["qa-delete"] = async (el) => {
  const q = Y.model.entries[Number(el.dataset.index)];
  try {
    await api(`/api/qa-bank/${q.id}`, { method: "DELETE" });
    await PAGES["answers"].load();
    refreshYouPage();
    loadYouSummary();
    toast("Answer deleted.", {
      action: "Undo",
      onAction: async () => {
        try {
          await api("/api/qa-bank", { method: "POST", body: { ...q, id: null, updated_at: null } });
          if (Y.page === "answers") {
            await PAGES["answers"].load();
            refreshYouPage();
          }
          loadYouSummary();
        } catch (err) {
          toastError(err);
        }
      },
    });
  } catch (err) {
    toastError(err);
  }
};

// ---------- Job searches, blocked employers, match rules (all part of one settings file) ----------

async function saveConfig(message, { rescore = false } = {}) {
  // Saving the settings also scores every job again on the server.
  const saved = await api("/api/config", { method: "PUT", body: Y.model });
  Y.model = saved.config;
  if (rescore) loadJobs().catch(() => {});
  await loadSearches();
  toast(message + (rescore ? ` ${plural(saved.rescored_jobs, "job")} scored again.` : ""));
}

const WORK_TYPES = [
  ["", "Any"],
  ["full-time", "Full time"],
  ["part-time", "Part time"],
  ["contract-temp", "Contract or temp"],
  ["casual-vacation", "Casual"],
];

PAGES["searches"] = {
  title: "Job searches",
  async load() {
    Y.model = await api("/api/config");
  },
  render() {
    const c = Y.model;
    const boards = S.sources.filter((s) => s.is_ready);
    return `
      <div class="panel">
        <p class="muted">Each search is run when you scan, and has a button in the Inbox that opens the same search on SEEK.</p>
      </div>
      ${c.queries
        .map(
          (q, i) => `
        <div class="item">
          <div class="item-head">
            <label class="check grow"><input type="checkbox" data-bind="queries.${i}.enabled" ${q.enabled ? "checked" : ""} /> <strong>${esc(q.name || "New search")}</strong></label>
            ${itemButtons("queries", i, c.queries.length, "Search")}
          </div>
          <div class="field-grid">
            ${fText("Name", `queries.${i}.name`)}
            ${fText("Where", `queries.${i}.where`, { placeholder: "e.g. All Auckland" })}
            ${fText("Keywords", `queries.${i}.keywords`, { wide: true, placeholder: "e.g. electronics technician OR test technician" })}
            ${fText("Lowest salary (optional)", `queries.${i}.salary_min`, { type: "number", kind: "int", min: 0, step: 5000 })}
            ${fText("Highest salary (optional)", `queries.${i}.salary_max`, { type: "number", kind: "int", min: 0, step: 5000 })}
            <label class="field">Work type
              <select data-bind="queries.${i}.work_type" data-kind="nullable">${WORK_TYPES.map(([v, l]) => `<option value="${v}" ${(q.work_type || "") === v ? "selected" : ""}>${l}</option>`).join("")}</select></label>
            ${fText("Posted in the last (days)", `queries.${i}.date_range_days`, { type: "number", kind: "int", min: 1 })}
            ${fText("Pages of results to read", `queries.${i}.max_pages`, { type: "number", kind: "int", min: 1 })}
          </div>
        </div>`
        )
        .join("")}
      <div><button class="btn tonal" type="button" data-action="add-search">${icon("plus", "sm")}Add a search</button></div>
      <div class="item">
        <div class="item-head"><strong>When scanning</strong></div>
        <div class="field-grid">
          ${
            boards.length > 1
              ? `<label class="field">Job board<select data-bind="default_board">${boards.map((b) => `<option value="${esc(b.source_id)}" ${b.source_id === c.default_board ? "selected" : ""}>${esc(b.display_name)}</option>`).join("")}</select></label>`
              : ""
          }
          ${fText("Estimate hidden salaries for jobs scoring at least", "probe_salary_above_score", { type: "number", kind: "int", min: 0 })}
          ${fText("Pause between requests (milliseconds)", "request_delay_ms", { type: "number", kind: "int", min: 0, step: 50 })}
        </div>
        ${fCheck("Read the full ad for every new job", "fetch_details_for_all_new")}
      </div>`;
  },
  async save() {
    for (const q of Y.model.queries) {
      if (!q.name.trim() || !q.keywords.trim()) throw new Error("Every search needs a name and keywords.");
      q.max_pages = q.max_pages || 1;
    }
    for (const key of ["probe_salary_above_score", "request_delay_ms"]) Y.model[key] = Y.model[key] ?? 0;
    await saveConfig("Searches saved.");
  },
};
ACTIONS["add-search"] = () => {
  Y.model.queries.push({ name: "", keywords: "", where: "All Auckland", site_key: "NZ-Main", salary_min: null, salary_max: null, work_type: null, date_range_days: 14, max_pages: 2, enabled: true, tags: [] });
  markDirty();
  refreshYouPage();
};

PAGES["blocked"] = {
  title: "Blocked employers",
  async load() {
    Y.model = await api("/api/config");
  },
  render() {
    return `
      <div class="panel"><p class="muted">Jobs from these employers go under "Hidden by your filters" in the Inbox and are never shortlisted for you. You can also block an employer from the menu on a job page.</p></div>
      <div class="item">
        ${fArea("Employers to block, one per line", "blocked_companies", { kind: "lines", rows: 8 })}
        ${fArea("Also block any employer whose name contains these words, one per line", "blocked_keywords_in_company", { kind: "lines", rows: 4 })}
      </div>
      <div class="item">
        <div class="field-grid">
          ${fText("Points taken off jobs posted by recruitment agencies", "recruitment_agency_penalty", { type: "number", kind: "int" })}
          ${fText("Warn before applying to the same employer again within (days)", "company_cooldown_days", { type: "number", kind: "int", min: 0 })}
        </div>
        <p class="muted small">Use a negative number to lower agency jobs, or 0 to treat them like any other.</p>
      </div>`;
  },
  async save() {
    Y.model.recruitment_agency_penalty = Y.model.recruitment_agency_penalty ?? 0;
    Y.model.company_cooldown_days = Y.model.company_cooldown_days ?? 0;
    await saveConfig("Saved.", { rescore: true });
  },
};

// Keyword lists are shown one per line as "word: points".
function pointsToText(map) {
  return Object.entries(map || {}).map(([k, v]) => `${k}: ${v}`).join("\n");
}
function textToPoints(text, label) {
  const out = {};
  for (const line of lines(text)) {
    const m = line.match(/^(.*?)[:=]\s*(-?\d+)$/);
    if (!m || !m[1].trim()) throw new Error(`${label}: "${line}" should look like "word: 5".`);
    out[m[1].trim().toLowerCase()] = Number(m[2]);
  }
  return out;
}

PAGES["match-rules"] = {
  title: "Match rules",
  async load() {
    const cfg = await api("/api/config");
    cfg._pos = pointsToText(cfg.scoring.positive_keywords);
    cfg._neg = pointsToText(cfg.scoring.negative_keywords);
    cfg._loc = pointsToText(cfg.scoring.preferred_locations);
    Y.model = cfg;
  },
  render() {
    return `
      <div class="panel"><p class="muted">Every job gets a rule match out of 100 from the words in its ad. These are the rules. Saving scores all your jobs again.</p></div>
      <div class="item">
        <div class="item-head"><strong>Words that add points</strong></div>
        ${fArea('One per line, as "word: points"', "_pos", { rows: 10, placeholder: "embedded: 8\npcb: 6" })}
      </div>
      <div class="item">
        <div class="item-head"><strong>Words that take points off</strong></div>
        ${fArea('One per line, as "word: points". Use negative numbers.', "_neg", { rows: 6, placeholder: "senior: -10" })}
      </div>
      <div class="item">
        <div class="item-head"><strong>Places you prefer</strong></div>
        ${fArea('One per line, as "place: points"', "_loc", { rows: 4, placeholder: "auckland: 8" })}
      </div>
      <div class="item">
        <div class="item-head"><strong>Never show</strong></div>
        ${fArea("Hide a job when its title contains any of these, one per line", "scoring.hard_exclude_title_terms", { kind: "lines", rows: 5 })}
        ${fArea("Hide a job when its ad contains any of these, one per line", "scoring.hard_exclude_body_terms", { kind: "lines", rows: 4 })}
      </div>
      <div class="item">
        <div class="item-head"><strong>Limits</strong></div>
        <div class="field-grid">
          ${fText("Lowest salary you would accept", "scoring.min_acceptable_salary", { type: "number", kind: "int", min: 0, step: 1000 })}
          ${fText("Most years of experience an ad can ask for", "scoring.max_experience_years", { type: "number", kind: "int", min: 0 })}
          ${fText("Lowest score worth keeping from a scan", "scoring.min_score_to_surface", { type: "number", kind: "int", min: 0 })}
        </div>
      </div>`;
  },
  async save() {
    const m = Y.model;
    m.scoring.positive_keywords = textToPoints(m._pos, "Words that add points");
    m.scoring.negative_keywords = textToPoints(m._neg, "Words that take points off");
    m.scoring.preferred_locations = textToPoints(m._loc, "Places you prefer");
    for (const key of ["min_acceptable_salary", "max_experience_years", "min_score_to_surface"]) m.scoring[key] = m.scoring[key] ?? 0;
    const keep = { _pos: m._pos, _neg: m._neg, _loc: m._loc };
    await saveConfig("Match rules saved.", { rescore: true });
    Object.assign(Y.model, keep);
  },
};

// ---------- AI provider ----------

const PROVIDER_FIELDS = {
  gemini: { model: "gemini_model", key: "gemini_api_key_env", keyHelp: "Get a key at aistudio.google.com" },
  deepseek: { model: "deepseek_model", url: "deepseek_base_url", key: "deepseek_api_key_env", keyHelp: "Get a key at platform.deepseek.com" },
  openai_compatible: { model: "openai_model", url: "openai_base_url", key: "openai_api_key_env", keyHelp: "A local model such as Ollama needs no key" },
  anthropic: { model: "anthropic_model", key: "anthropic_api_key_env", keyHelp: "Get a key at console.anthropic.com" },
};

PAGES["ai-provider"] = {
  title: "AI provider",
  async load() {
    const data = await api("/api/llm/settings");
    Y.model = { llm: data.llm, keys: {} };
    Y.extra = { providers: data.providers, key_status: data.key_status, show: {} };
  },
  render() {
    const llm = Y.model.llm;
    const active = llm.active_provider;
    const fields = PROVIDER_FIELDS[active];
    const presetIndex = llm.custom_presets.findIndex((p) => p.id === active);
    const keyBox = (envName, help) => {
      const st = Y.extra.key_status[envName] || {};
      const shown = !!Y.extra.show[envName];
      return `
        <label class="field wide">API key
          <span class="row">
            <input type="${shown ? "text" : "password"}" data-bind="keys.${envName}" data-keep="key-${envName}" autocomplete="off" spellcheck="false"
              value="${esc(Y.model.keys[envName] || "")}" placeholder="${st.configured ? `Saved (ends ${esc(st.masked)}). Type a new key to replace it.` : "Paste your key here"}" />
            <button class="icon-btn" type="button" data-action="key-show" data-env="${esc(envName)}" aria-label="${shown ? "Hide the key" : "Show the key"}" title="${shown ? "Hide" : "Show"}">${icon(shown ? "eyeOff" : "eye")}</button>
          </span>
          <span class="small">${st.source === "env" ? "A key set on this computer (environment variable) is in use. " : ""}${esc(help || "")}</span>
        </label>`;
    };
    let detail = "";
    if (fields) {
      detail = `
        <div class="field-grid">
          ${fText("Model", `llm.${fields.model}`)}
          ${fields.url ? fText("Server address", `llm.${fields.url}`) : ""}
          ${
            active === "gemini"
              ? `<label class="field">How hard it thinks
                   <select data-bind="llm.gemini_thinking_level">${["default", "minimal", "low", "medium", "high"].map((v) => `<option value="${v}" ${llm.gemini_thinking_level === v ? "selected" : ""}>${v[0].toUpperCase() + v.slice(1)}</option>`).join("")}</select></label>`
              : ""
          }
          ${keyBox(llm[fields.key], fields.keyHelp)}
        </div>`;
    } else if (presetIndex >= 0) {
      const p = llm.custom_presets[presetIndex];
      detail = `
        <div class="field-grid">
          ${fText("Name", `llm.custom_presets.${presetIndex}.label`)}
          ${fText("Model", `llm.custom_presets.${presetIndex}.model`)}
          ${fText("Server address", `llm.custom_presets.${presetIndex}.base_url`, { wide: true })}
          ${keyBox(p.api_key_env, "")}
        </div>
        <div><button class="btn sm danger" type="button" data-action="preset-remove" data-index="${presetIndex}">${icon("trash", "sm")}Remove this provider</button></div>`;
    }
    const encrypted = S.you && S.you.keys_encrypted;
    return `
      <div class="item">
        <label class="field">Provider
          <select data-bind="llm.active_provider" id="provider-select">
            ${Y.extra.providers.map((p) => `<option value="${esc(p.id)}" ${p.id === active ? "selected" : ""}>${esc(p.name)}</option>`).join("")}
            ${llm.custom_presets.filter((p) => !Y.extra.providers.some((x) => x.id === p.id)).map((p) => `<option value="${esc(p.id)}" ${p.id === active ? "selected" : ""}>${esc(p.label)} (${esc(p.model)})</option>`).join("")}
          </select></label>
        ${detail}
        ${fText("Creativity (0 is the most predictable, 1 the most varied)", "llm.temperature", { type: "number", kind: "float", min: 0, step: 0.05 })}
        <p class="muted small">${
          encrypted
            ? "Keys are stored encrypted on this computer and can only be read by your Windows account."
            : "Keys are kept in a file on this computer that only your account can read."
        } They are sent only to the provider you choose.</p>
      </div>
      <div class="item">
        <div class="item-head"><strong>Add another provider</strong></div>
        <p class="muted small">Any service that speaks the OpenAI format, such as OpenRouter or a model running on this computer.</p>
        <div class="field-grid">
          <label class="field">Name<input type="text" id="np-label" data-keep="np-label" /></label>
          <label class="field">Model<input type="text" id="np-model" data-keep="np-model" /></label>
          <label class="field wide">Server address<input type="url" id="np-url" data-keep="np-url" placeholder="https://openrouter.ai/api/v1" /></label>
        </div>
        <div><button class="btn sm tonal" type="button" data-action="preset-add">${icon("plus", "sm")}Add provider</button></div>
      </div>`;
  },
  async save() {
    const keys = Object.fromEntries(Object.entries(Y.model.keys).filter(([, v]) => v && v.trim()).map(([k, v]) => [k, v.trim()]));
    const data = await api("/api/llm/settings", { method: "PUT", body: { llm: Y.model.llm, api_keys: keys } });
    Y.model = { llm: data.llm, keys: {} };
    Y.extra = { providers: data.providers, key_status: data.key_status, show: {} };
    // Clear the typed keys from the page now they are stored.
    document.querySelectorAll('[data-bind^="keys."]').forEach((el) => {
      el.value = "";
    });
    toast("AI provider saved.");
  },
};
document.addEventListener("change", (e) => {
  if (e.target.id === "provider-select") refreshYouPage();
});
ACTIONS["key-show"] = (el) => {
  Y.extra.show[el.dataset.env] = !Y.extra.show[el.dataset.env];
  refreshYouPage();
};
ACTIONS["preset-add"] = () => {
  const label = $("np-label").value.trim();
  const model = $("np-model").value.trim();
  const base_url = $("np-url").value.trim();
  if (!label || !model || !base_url) {
    toast("Fill in the name, model and server address.", { error: true });
    return;
  }
  const id = "custom_" + label.toLowerCase().replace(/[^a-z0-9]+/g, "_").replace(/^_|_$/g, "");
  const llm = Y.model.llm;
  llm.custom_presets = llm.custom_presets.filter((p) => p.id !== id);
  llm.custom_presets.push({ id, label, base_url, model, api_key_env: id.toUpperCase() + "_API_KEY" });
  llm.active_provider = id;
  ["np-label", "np-model", "np-url"].forEach((x) => {
    $(x).value = "";
  });
  markDirty();
  refreshYouPage();
  toast("Added. Paste its key if it needs one, then Save.");
};
ACTIONS["preset-remove"] = (el) => {
  const llm = Y.model.llm;
  const [gone] = llm.custom_presets.splice(Number(el.dataset.index), 1);
  const was = llm.active_provider;
  llm.active_provider = "gemini";
  markDirty();
  refreshYouPage();
  toast(`${gone.label} removed. Save to keep the change.`, {
    action: "Undo",
    onAction: () => {
      llm.custom_presets.push(gone);
      llm.active_provider = was;
      refreshYouPage();
    },
  });
};

// ---------- Phone sync ----------

let _pairTimer = null;
// The QR code for the pairing code on screen, fetched once per code so re-drawing the page every
// few seconds doesn't flicker. { code, svg, error }
let _pairQr = { code: null, svg: "", error: "" };

async function loadSyncInfo() {
  Y.model = await api("/api/sync/info");
  const pairing = Y.model.pairing && Y.model.pairing.active ? Y.model.pairing : null;
  if (!pairing) {
    _pairQr = { code: null, svg: "", error: "" };
    return;
  }
  if (_pairQr.code === pairing.code) return;
  try {
    const qr = await api("/api/sync/pairing/qr");
    _pairQr = { code: pairing.code, svg: qr.svg || "", error: "" };
  } catch (err) {
    _pairQr = { code: pairing.code, svg: "", error: err.message || String(err) };
  }
}

PAGES["phone-sync"] = {
  title: "Phone sync",
  async load() {
    await loadSyncInfo();
    clearInterval(_pairTimer);
    _pairTimer = setInterval(async () => {
      if (Y.page !== "phone-sync" || S.view !== "you") {
        clearInterval(_pairTimer);
        return;
      }
      if (!Y.model.pairing || !Y.model.pairing.active) return;
      const before = new Set((Y.model.devices || []).map((d) => d.id));
      try {
        await loadSyncInfo();
        refreshYouPage();
        loadYouSummary();
        const added = (Y.model.devices || []).filter((d) => !before.has(d.id));
        if (added.length) toast(`${added[added.length - 1].name || "Your phone"} is paired. Tap Sync now on the phone to send your jobs.`);
      } catch (err) {
        /* try again next time */
      }
    }, 3000);
  },
  render() {
    const m = Y.model;
    const pairing = m.pairing && m.pairing.active;
    const urls = m.sync_urls || [];
    return `
      <div class="panel stack">
        <p class="muted">Sync sends the jobs you shortlisted, tailored or applied to on your phone to this computer, and keeps what you have applied to in step on both. Your phone's CV profile replaces the one here when it syncs.</p>
        <label class="check"><input type="checkbox" id="sync-on" ${m.enabled ? "checked" : ""} /> <strong>Let my phone sync with this computer</strong></label>
        ${
          m.enabled && m.listening_on_lan === false
            ? `<div class="panel warn">Job Scout was started for this computer only, so your phone can't reach it yet. Close Job Scout and start it again. It opens up to your Wi-Fi when phone sync is on.</div>`
            : ""
        }
        <p class="muted small">Sync travels over your Wi-Fi without encryption. Use it on your home network, not on public Wi-Fi.</p>
      </div>
      ${
        m.enabled
          ? `<div class="item">
               <div class="item-head"><strong class="grow">Pair a phone</strong>
                 ${pairing ? `<button class="btn sm" type="button" data-action="pair-cancel">Cancel</button>` : `<button class="btn sm tonal" type="button" data-action="pair-start">Show QR code</button>`}
               </div>
               ${
                 pairing
                   ? `<div class="pair-box">
                        ${
                          _pairQr.svg
                            ? `<div class="pair-qr" role="img" aria-label="QR code for pairing your phone">${_pairQr.svg}</div>`
                            : _pairQr.error && urls.length
                              ? `<div class="pair-qr empty muted small">${esc(_pairQr.error)}</div>`
                              : ""
                        }
                        <div class="stack grow">
                          <p><strong>Scan this with your phone.</strong> In Job Scout on the phone open You, then Desktop sync, and tap Scan QR code.</p>
                          <p class="muted small">Can't scan? Type this code and one of the addresses below on the phone instead.</p>
                          <div class="pair-code" aria-label="Pairing code">${esc(m.pairing.code)}</div>
                          ${urls.length ? urls.map((u) => `<div class="code">${esc(u)}</div>`).join("") : `<div class="panel warn">This computer doesn't seem to be on a network.</div>`}
                          <p class="muted small">Works once, for the next ${Math.ceil(m.pairing.expires_in / 60)} min. Both devices need to be on the same Wi-Fi.</p>
                        </div>
                      </div>`
                   : `<p class="muted small">Shows a QR code for your phone to scan. Both devices need to be on the same Wi-Fi.</p>`
               }
             </div>
             <div class="item">
               <div class="item-head"><strong>Paired phones</strong></div>
               ${
                 (m.devices || []).length
                   ? m.devices
                       .map(
                         (d) => `<div class="row"><span class="grow">${esc(d.name || "Phone")}
                           <span class="muted small">${d.last_seen_at ? " · last synced " + esc(agoLabel(d.last_seen_at)) : d.paired_at ? " · paired " + esc(agoLabel(d.paired_at)) : ""}</span></span>
                           <button class="btn sm danger" type="button" data-action="pair-revoke" data-id="${esc(d.id)}" data-name="${esc(d.name || "this phone")}">Remove</button></div>`
                       )
                       .join("")
                   : `<div class="muted">No phone is paired yet.</div>`
               }
             </div>
             <div class="muted small">${plural(m.synced_from_phone || 0, "job")} here came from your phone. ${plural(m.pipeline_count || 0, "job")} in your pipeline are sent back to it.</div>`
          : ""
      }`;
  },
};
document.addEventListener("change", async (e) => {
  if (e.target.id !== "sync-on") return;
  try {
    await api("/api/sync/enable", { method: "POST", body: { enabled: e.target.checked } });
    await loadSyncInfo();
    refreshYouPage();
    loadYouSummary();
    toast(e.target.checked ? "Phone sync is on." : "Phone sync is off. Paired phones can't connect until you turn it back on.");
  } catch (err) {
    toastError(err);
  }
});
ACTIONS["pair-start"] = async () => {
  try {
    await api("/api/sync/pairing/start", { method: "POST" });
    await loadSyncInfo();
    refreshYouPage();
  } catch (err) {
    toastError(err);
  }
};
ACTIONS["pair-cancel"] = async () => {
  try {
    await api("/api/sync/pairing/cancel", { method: "POST" });
    await loadSyncInfo();
    refreshYouPage();
  } catch (err) {
    toastError(err);
  }
};
ACTIONS["pair-revoke"] = async (el) => {
  const ok = await confirmDialog({
    title: "Remove this phone?",
    message: `${el.dataset.name} will stop syncing until you pair it again.`,
    confirmLabel: "Remove",
    danger: true,
  });
  if (!ok) return;
  try {
    await api(`/api/sync/devices/${encodeURIComponent(el.dataset.id)}`, { method: "DELETE" });
    await loadSyncInfo();
    refreshYouPage();
    loadYouSummary();
    toast("Phone removed.");
  } catch (err) {
    toastError(err);
  }
};

// ---------- SEEK sign-in ----------

PAGES["seek-sign-in"] = {
  title: "SEEK sign-in",
  async load() {
    Y.model = await api("/api/copilot/status");
  },
  render() {
    const m = Y.model;
    const state = m.signed_in === true ? "You are signed in to SEEK in Job Scout's browser window." : m.profile_initialized ? "Job Scout can't tell whether you are still signed in." : "You haven't signed in to SEEK from Job Scout yet.";
    return `
      <div class="panel stack">
        <p class="muted">To fill in applications for you, Job Scout uses its own browser window, separate from your normal browser. Sign in to SEEK there once and it stays signed in. You type your password into SEEK's own page. Job Scout never sees it.</p>
        <div><strong>${esc(state)}</strong></div>
        <div class="doc-row">
          <button class="btn tonal" type="button" data-action="seek-login" ${pendingAttr("seek")}>${S.pending.has("seek") ? "Opening the window" : "Open SEEK to sign in"}</button>
          <button class="btn outline" type="button" data-action="seek-check" ${pendingAttr("seek")}>Check again</button>
          <button class="btn danger" type="button" data-action="seek-logout" ${pendingAttr("seek")}>Sign out of SEEK</button>
        </div>
        ${Y.extra.message ? `<div class="panel tonal">${esc(Y.extra.message)}</div>` : ""}
      </div>`;
  },
};
ACTIONS["seek-login"] = () =>
  withPending("seek", async () => {
    const res = await api("/api/copilot/login", { method: "POST" });
    Y.extra.message = res.message || "A browser window opened. Sign in to SEEK there, then come back and press Check again.";
  });
ACTIONS["seek-check"] = () =>
  withPending("seek", async () => {
    Y.model = await api("/api/copilot/status?verify_live=true");
    Y.extra.message = "";
  });
ACTIONS["seek-logout"] = () =>
  withPending("seek", async () => {
    const res = await api("/api/copilot/logout", { method: "POST" });
    Y.extra.message = res.message || "Signed out.";
    Y.model = await api("/api/copilot/status");
  });
