"""Grounded AI workflows: candidate fit evaluation, tailored CV/cover letter drafting, and PDF rendering."""
from __future__ import annotations

import asyncio
from datetime import datetime
import html
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any, Callable

from . import cv_template
from .llm.providers import LLMProvider
from .models import (
    CandidateProfile,
    LLMFitAnalysis,
    ProfileAuditSuggestions,
    QABankEntry,
    TailoredApplicationPayload,
    TailoredExperienceBlock,
    TailoredProjectBlock,
)
from .profile import AboutMe, require_name, without_sample_details

ARTIFACTS_DIR = Path(__file__).resolve().parent.parent / "data" / "artifacts"
GENERAL_CV_DIRNAME = "general_cv"

# The steps the dashboard shows while a CV and cover letter are being made.
TAILOR_STEPS = ("Writing with AI", "Building the CV PDF", "Building the cover letter PDF")
StepCallback = Callable[[int, str], None]


def _slugify(text: str) -> str:
    s = re.sub(r"[^a-zA-Z0-9]+", "_", text).strip("_")
    return s[:48] or "role"


def _find_chromium_binary() -> str | None:
    """An installed Edge, Chrome or Chromium that can print a page to PDF, on Windows, macOS or Linux."""
    override = os.environ.get("JOB_SCOUT_BROWSER", "").strip()
    if override and Path(override).exists():
        return override

    candidates: list[str] = []
    if sys.platform == "win32":
        roots = [
            os.environ.get("PROGRAMFILES(X86)", r"C:\Program Files (x86)"),
            os.environ.get("PROGRAMFILES", r"C:\Program Files"),
            os.environ.get("LOCALAPPDATA", ""),
        ]
        for root in roots:
            if root:
                candidates.append(str(Path(root) / "Microsoft" / "Edge" / "Application" / "msedge.exe"))
        for root in roots:
            if root:
                candidates.append(str(Path(root) / "Google" / "Chrome" / "Application" / "chrome.exe"))
    elif sys.platform == "darwin":
        candidates += [
            "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
            "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
            "/Applications/Chromium.app/Contents/MacOS/Chromium",
        ]
    else:
        for name in ("google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "microsoft-edge"):
            found = shutil.which(name)
            if found:
                candidates.append(found)

    for path in candidates:
        if Path(path).exists():
            return path
    return None


def _bold_metrics(text: str) -> str:
    """Escape HTML safely while emphasizing key numbers or explicit phrases gently."""
    return html.escape(text)


_CLOSING_PREFIX_RE = re.compile(
    r"^(?:(?:kind|warm|best|many)\s+(?:regards|wishes)|regards|yours\s+(?:sincerely|faithfully|truly)|sincerely|respectfully|thanks(?:\s+again)?)[,!.]*",
    re.IGNORECASE,
)


def _clean_company_name(company: str) -> str:
    c = (company or "").strip()
    if len(c) > 4 and c.isupper():
        return c.title()
    return c


def _split_cover_letter_sections(body_text: str, full_name: str) -> tuple[str, list[str], str]:
    """Extract salutation, clean body paragraphs, and sign-off phrase without duplicating template elements."""
    raw = (body_text or "").replace("\r\n", "\n").strip()
    if not raw:
        return "Dear Hiring Manager,", [], "Kind regards,"

    paragraphs = [p.strip() for p in re.split(r"\n\s*\n", raw) if p.strip()]
    salutation = "Dear Hiring Manager,"
    closing = "Kind regards,"

    # 1. Extract leading salutation (handles both standalone paragraph and "Dear X,\nFirst paragraph...")
    if paragraphs:
        first_lines = [ln.strip() for ln in paragraphs[0].split("\n") if ln.strip()]
        if first_lines and re.match(r"^(?:dear|hi|hello|to\s+(?:whom|the))\b.{0,80}$", first_lines[0], re.IGNORECASE):
            cand = first_lines[0].rstrip(",:.") + ","
            salutation = cand
            if len(first_lines) > 1:
                paragraphs[0] = " ".join(first_lines[1:])
            else:
                paragraphs.pop(0)

    # 2. Strip trailing sign-off blocks ("Kind regards,\nCandidate Name", "Kind regards, Candidate Name", etc.)
    name_norm = re.sub(r"\s+", " ", (full_name or "").strip()).lower()
    while paragraphs:
        tail_lines = [ln.strip() for ln in paragraphs[-1].split("\n") if ln.strip()]
        if not tail_lines:
            paragraphs.pop()
            continue

        # Work backwards through lines of the trailing paragraph
        changed = False
        while tail_lines:
            last = tail_lines[-1]
            last_norm = re.sub(r"[^a-z0-9 ]+", "", last.lower()).strip()
            if (
                last_norm == name_norm
                or last.lower() in ("[your name]", "[name]")
                or re.match(r"^\+?\d[\d\s\-()]{6,}$", last)
                or ("@" in last and len(last) < 60 and " " not in last)
            ):
                tail_lines.pop()
                changed = True
                continue

            m_close = _CLOSING_PREFIX_RE.match(last)
            if m_close:
                after = last[m_close.end():].strip(" ,.!-\t")
                after_norm = re.sub(r"[^a-z0-9 ]+", "", after.lower()).strip()
                if not after or after_norm == name_norm:
                    phrase = m_close.group(0).strip(" ,.!").capitalize() + ","
                    closing = phrase
                    tail_lines.pop()
                    changed = True
                    continue
            break

        if not tail_lines:
            paragraphs.pop()
            continue
        if changed:
            paragraphs[-1] = " ".join(tail_lines)
        break

    cleaned_paragraphs = [re.sub(r"\s*\n\s*", " ", p).strip() for p in paragraphs if p.strip()]
    return salutation, cleaned_paragraphs, closing


_CV_LENGTH_RULES = (
    "- The CV may run to TWO A4 pages. Use the space for real detail from the profile, and never pad, repeat or invent to fill it: a shorter CV is right when the profile is short.\n"
    "- List EVERY project in the profile, most relevant to this job first. Give the relevant ones 3-5 full bullets and the others 1-2.\n"
    "- Include every role in the profile that helps, with 3-6 full bullets each. A full bullet says what the candidate did, how and with which tools, and the result if the profile gives one.\n"
)


def with_all_projects(
    picked: list[TailoredProjectBlock], profile: CandidateProfile
) -> list[TailoredProjectBlock]:
    """The AI's chosen projects, then any from the profile it left out, so every project is on the CV."""

    def key(name: str) -> str:
        return re.sub(r"[\W_]+", " ", name.lower()).strip()

    ids = {p.project_id for p in picked}
    names = {key(p.name) for p in picked}
    return picked + [
        TailoredProjectBlock(project_id=p.id, name=p.name, bullets=p.bullets)
        for p in profile.projects
        if p.id not in ids and key(p.name) not in names
    ]


_LABELLED_CONTACTS = (
    ("Phone", "phone"),
    ("Email", "email"),
    ("Location", "location"),
    ("LinkedIn", "linkedin"),
    ("Web", "website"),
)


def _page_start(profile: CandidateProfile, kind: str, css: str, headline: str) -> str:
    """The document head and the name-and-contact header shared by the CV and the cover letter."""
    esc = html.escape
    rows = [(label, getattr(profile, field).strip()) for label, field in _LABELLED_CONTACTS]
    contact = "\n".join(f"    <div><b>{label}:</b> {esc(value)}</div>" for label, value in rows if value)
    headline_html = f'    <div class="headline">{esc(headline.strip())}</div>\n' if headline.strip() else ""
    return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<title>{esc(profile.full_name)} - {kind}</title>
<style>
{css}
</style>
</head>
<body>
<header>
  <div>
    <h1>{esc(profile.full_name)}</h1>
{headline_html}  </div>
  <div class="contact">
{contact}
  </div>
</header>"""


def _bullet_list(items: list[str]) -> str:
    lis = "".join(f"<li>{_bold_metrics(b.strip())}</li>" for b in items if b.strip())
    return f"<ul>{lis}</ul>" if lis else ""


def render_cv_html(
    profile: CandidateProfile, tailored: TailoredApplicationPayload, *, inline_fonts: bool = True
) -> str:
    """Render the CV in the shared page design (shared/cv_template). It may run to two A4 pages.

    The markup and the section rules are the ones in that folder's README, the same as
    ``renderCvHtml`` on Android, so a draft looks the same from either app.
    """
    profile = without_sample_details(profile)
    esc = html.escape

    def experience_entry(exp: TailoredExperienceBlock) -> str:
        org = ", ".join(esc(x.strip()) for x in (exp.company, exp.location) if x.strip())
        org_html = f', <span class="org">{org}</span>' if org else ""
        return (
            '<div class="entry">\n'
            f'  <div class="head"><div><span class="role">{esc(exp.role.strip())}</span>{org_html}</div>'
            f'<div class="dates">{esc(exp.dates.strip())}</div></div>\n'
            f"  {_bullet_list(exp.bullets)}\n"
            "</div>"
        )

    def education_entry(ed: dict[str, str]) -> str:
        def line(key: str, cls: str) -> str:
            value = (ed.get(key) or "").strip()
            return f'\n  <div class="{cls}">{esc(value)}</div>' if value else ""

        return (
            '<div class="entry">\n'
            f'  <div class="head"><div class="role">{esc((ed.get("degree") or "").strip())}</div>'
            f'<div class="dates">{esc((ed.get("dates") or "").strip())}</div></div>'
            f'{line("institution", "org")}{line("details", "sub")}\n'
            "</div>"
        )

    project_entries = [
        f'<div class="entry">\n  <div class="role">{esc(proj.name.strip())}</div>\n  {_bullet_list(proj.bullets)}\n</div>'
        for proj in tailored.selected_projects
        if proj.name.strip() or proj.bullets
    ]
    other_projects = [p.strip() for p in profile.additional_projects if p.strip()]
    if other_projects:
        project_entries.append(
            f'<div class="entry sub"><b>Other projects:</b> {esc(", ".join(other_projects))}</div>'
        )

    skill_rows = "\n".join(
        f'  <tr><td class="k">{esc(cat.strip())}</td><td>{esc(val.strip())}</td></tr>'
        for cat, val in tailored.tailored_skills.items()
        if val.strip()
    )

    blocks = {
        "profile": f"<p>{esc(tailored.tailored_summary.strip())}</p>" if tailored.tailored_summary.strip() else "",
        "experience": "\n".join(
            experience_entry(e)
            for e in tailored.selected_experiences
            if e.role.strip() or e.company.strip() or e.bullets
        ),
        "education": "\n".join(
            education_entry(ed) for ed in profile.education if any((v or "").strip() for v in ed.values())
        ),
        "projects": "\n".join(project_entries),
        "skills": f"<table>\n{skill_rows}\n</table>" if skill_rows else "",
    }
    # A section with nothing in it is left out.
    sections = "\n\n".join(
        f'<section>\n<h2><span>{esc(cv_template.title(sid))}</span></h2>\n<div class="body">\n{blocks[sid]}\n</div>\n</section>'
        for sid in cv_template.order_for_page(tailored.section_order)
        if blocks.get(sid, "").strip()
    )

    strip = "".join(
        f"<span><b>{label}:</b> {esc(value.strip())}</span>"
        for label, value in (("Work rights", profile.work_rights), ("Languages", profile.languages))
        if value.strip()
    )
    headline = tailored.tailored_headline or profile.headline or ""
    return f"""{_page_start(profile, "CV", cv_template.cv_css(inline_fonts=inline_fonts), headline)}
{f'<div class="strip">{strip}</div>' if strip else ''}

{sections}
</body>
</html>
"""


def render_cover_letter_html(
    profile: CandidateProfile,
    tailored: TailoredApplicationPayload,
    *,
    job_title: str,
    company: str,
    inline_fonts: bool = True,
) -> str:
    profile = without_sample_details(profile)
    salutation, paragraphs, closing = _split_cover_letter_sections(
        tailored.cover_letter_body,
        profile.full_name,
    )
    body_html = "\n".join(f"<p>{html.escape(p)}</p>" for p in paragraphs)

    subj = (tailored.cover_letter_subject or "").strip()
    if not subj:
        subj = f"Application: {job_title} — {_clean_company_name(company)}"
    elif not re.match(r"^(?:application|re)\b", subj, re.IGNORECASE):
        subj = f"Re: {subj}"

    subtitle = (tailored.tailored_headline or profile.headline or "").strip()
    today = datetime.now()
    date_str = f"{today.day} {today.strftime('%B %Y')}"

    return f"""{_page_start(profile, "Cover Letter", cv_template.cover_letter_css(inline_fonts=inline_fonts), subtitle)}
<div class="date">{html.escape(date_str)}</div>
<div class="subject">{html.escape(subj)}</div>
<div class="salutation">{html.escape(salutation)}</div>
{body_html}
<div class="signoff">
  <div>{html.escape(closing)}</div>
  <div class="sig-name">{html.escape(profile.full_name)}</div>
</div>
</body>
</html>
"""


def general_cv_payload(profile: CandidateProfile) -> TailoredApplicationPayload:
    """A CV that isn't aimed at one job: everything in the profile, in the person's own words. No AI call."""
    return TailoredApplicationPayload(
        tailored_headline=profile.headline,
        tailored_summary=profile.base_summary,
        selected_experiences=[
            TailoredExperienceBlock(
                experience_id=e.id, role=e.role, company=e.company, location=e.location, dates=e.dates, bullets=e.bullets
            )
            for e in profile.experiences
        ],
        selected_projects=[
            TailoredProjectBlock(project_id=p.id, name=p.name, bullets=p.bullets) for p in profile.projects
        ],
        tailored_skills={cat: ", ".join(items) for cat, items in profile.skills.items() if items},
    )


NO_BROWSER_MESSAGE = (
    "No PDF was made because Job Scout couldn't find Microsoft Edge, Google Chrome or Chromium on this computer. "
    "Install one of them and make the documents again. The preview still works."
)


async def _print_with_playwright(html_path: Path, pdf_path: Path) -> str | None:
    """Last resort: the Chromium that Playwright downloads on first launch."""
    try:
        from playwright.async_api import async_playwright

        async with async_playwright() as pw:
            browser = await pw.chromium.launch()
            try:
                page = await browser.new_page()
                await page.goto(html_path.resolve().as_uri())
                await page.pdf(path=str(pdf_path), prefer_css_page_size=True, print_background=True)
            finally:
                await browser.close()
    except Exception as exc:
        return str(exc).strip().splitlines()[0] if str(exc).strip() else type(exc).__name__
    return None


async def render_html_to_pdf(html_path: Path, pdf_path: Path) -> str | None:
    """Print the page to an A4 PDF with an installed Edge, Chrome or Chromium.

    Returns None when the PDF was made, otherwise a sentence saying why it wasn't.
    """
    try:
        pdf_path.unlink(missing_ok=True)
    except OSError:
        pass

    def _ok() -> bool:
        return pdf_path.exists() and pdf_path.stat().st_size > 1000

    browser = _find_chromium_binary()
    cli_error = ""
    if browser:
        uri = html_path.resolve().as_uri()

        def _run() -> str:
            with tempfile.TemporaryDirectory(prefix="js_pdf_") as tmp_profile:
                cmd = [
                    browser,
                    "--headless",
                    "--disable-gpu",
                    "--no-sandbox",
                    "--no-first-run",
                    "--no-default-browser-check",
                    f"--user-data-dir={tmp_profile}",
                    "--no-pdf-header-footer",
                    f"--print-to-pdf={pdf_path.resolve()}",
                    uri,
                ]
                try:
                    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=60)
                except subprocess.TimeoutExpired:
                    return "the browser took longer than a minute"
                except OSError as exc:
                    return str(exc)
                return "" if proc.returncode == 0 else f"the browser exited with code {proc.returncode}"

        cli_error = await asyncio.to_thread(_run)
        if _ok():
            return None

    pw_error = await _print_with_playwright(html_path, pdf_path)
    if _ok():
        return None
    if not browser:
        return NO_BROWSER_MESSAGE
    return f"No PDF was made: {cli_error or pw_error or 'the browser wrote an empty file'}. The preview still works."


async def _write_page_and_pdf(html_path: Path, pdf_path: Path, render: Callable[[bool], str]) -> str | None:
    """Save the page as a preview and print it to PDF. Returns why the PDF wasn't made, or None.

    The saved preview loads its fonts from the folder beside the job folders, which keeps it
    small. The copy handed to the printer has the fonts inside it, because they must be
    there the moment the PDF is made.
    """
    html_path.write_text(render(False), encoding="utf-8")
    print_path = html_path.with_name(html_path.stem + ".print.html")
    print_path.write_text(render(True), encoding="utf-8")
    try:
        return await render_html_to_pdf(print_path, pdf_path)
    finally:
        try:
            print_path.unlink()
        except OSError:
            pass


class ApplicationTailorService:
    def __init__(self, artifacts_root: Path = ARTIFACTS_DIR) -> None:
        self.artifacts_root = artifacts_root
        self.artifacts_root.mkdir(parents=True, exist_ok=True)

    async def analyze_fit(
        self,
        provider: LLMProvider,
        profile: CandidateProfile,
        job: dict[str, Any],
        about_me: str = "",
    ) -> LLMFitAnalysis:
        profile = without_sample_details(profile)
        system_prompt = (
            "You are a candid, technically sharp Electrical & Electronics Engineering hiring advisor in New Zealand. "
            "Assess candidate fit strictly against the provided Verified Candidate Profile. "
            "Do NOT exaggerate or assume unstated experience. Note gaps honestly (e.g., if the job asks for 5+ yrs "
            "commercial experience, EWRB licence, or specialized tools not in the candidate's profile)."
        )
        if about_me.strip():
            system_prompt += (
                " The candidate's own notes say what they want from a job. Weigh the role against them, "
                "but they are not evidence of skills or experience."
            )
        user_prompt = (
            f"### VERIFIED CANDIDATE PROFILE (JSON)\n{profile.model_dump_json(indent=2)}\n\n"
            f"{AboutMe.prompt_section(about_me)}"
            f"### TARGET JOB\n"
            f"Title: {job.get('title')}\n"
            f"Company: {job.get('company')}\n"
            f"Location: {job.get('location')}\n"
            f"Work Type: {job.get('work_type')}\n"
            f"Salary Label: {job.get('salary_label') or 'Not disclosed'}\n"
            f"Estimated Band: {job.get('salary_est_min')} - {job.get('salary_est_max')}\n\n"
            f"Full Job Description:\n{job.get('description_text') or job.get('teaser')}\n"
        )
        return await provider.generate_structured(
            system_prompt=system_prompt,
            user_prompt=user_prompt,
            response_schema=LLMFitAnalysis,
            temperature=0.2,
        )

    async def generate_tailored_package(
        self,
        provider: LLMProvider,
        profile: CandidateProfile,
        job: dict[str, Any],
        qa_entries: list[QABankEntry],
        extra_angle: str = "",
        about_me: str = "",
        on_step: StepCallback | None = None,
    ) -> dict[str, Any]:
        require_name(profile)
        profile = without_sample_details(profile)
        if on_step:
            on_step(1, TAILOR_STEPS[0])
        system_prompt = (
            "You are crafting a precision-tailored engineering CV, cover letter, and screening-question draft "
            "for a New Zealand engineering role.\n"
            "STRICT ANTI-HALLUCINATION RULES:\n"
            + "\n".join(f"- {r}" for r in profile.strict_truth_rules)
            + "\n"
            + _CV_LENGTH_RULES
            + f"- {cv_template.section_order_rule()}\n"
            + "- Cover letter must be crisp, human, specific to the employer's actual product/domain, and 220–320 words."
            + (f"\n- {AboutMe.WRITING_RULE}" if about_me.strip() else "")
        )

        qa_summary = [
            {"key": q.canonical_key, "pattern": q.question_pattern, "answer": q.answer}
            for q in qa_entries
        ]
        questions = job.get("screening_questions") or []

        user_prompt = (
            f"### VERIFIED CANDIDATE PROFILE\n{profile.model_dump_json(indent=2)}\n\n"
            f"{AboutMe.prompt_section(about_me)}"
            f"### CANONICAL SCREENING Q&A MEMORY BANK\n{json.dumps(qa_summary, indent=2)}\n\n"
            f"### TARGET JOB\n"
            f"Title: {job.get('title')}\n"
            f"Company: {job.get('company')}\n"
            f"Location: {job.get('location')}\n"
            f"Screening Questions on Form: {json.dumps(questions)}\n"
            f"Candidate Guidance / Angle: {extra_angle or 'Emphasize best authentic overlap with this role.'}\n\n"
            f"Job Description:\n{job.get('description_text') or job.get('teaser')}\n"
        )

        payload = await provider.generate_structured(
            system_prompt=system_prompt,
            user_prompt=user_prompt,
            response_schema=TailoredApplicationPayload,
            temperature=0.25,
        )
        payload.selected_projects = with_all_projects(payload.selected_projects, profile)
        payload.section_order = cv_template.order_from_ai(payload.section_order)

        # Render HTML & PDF artifacts into data/artifacts/<job_id>_<company>_<title>/
        return await self.render_artifacts_from_payload(
            profile=profile,
            payload=payload,
            job=job,
            model_used=provider.current_model_name(),
            on_step=on_step,
        )

    async def render_artifacts_from_payload(
        self,
        *,
        profile: CandidateProfile,
        payload: TailoredApplicationPayload,
        job: dict[str, Any],
        model_used: str = "",
        on_step: StepCallback | None = None,
    ) -> dict[str, Any]:
        """Render CV and Cover Letter HTML/PDF from an already-generated TailoredApplicationPayload."""
        require_name(profile)
        profile = without_sample_details(profile)
        folder_name = f"job_{job['id']}_{_slugify(job.get('company', ''))}_{_slugify(job.get('title', ''))}"
        out_dir = self.artifacts_root / folder_name
        out_dir.mkdir(parents=True, exist_ok=True)

        base_name = f"{_slugify(profile.full_name)}_{_slugify(job.get('company', ''))}_{_slugify(job.get('title', ''))}"
        cv_html_path = out_dir / f"{base_name}_CV.html"
        cv_pdf_path = out_dir / f"{base_name}_CV.pdf"
        cl_html_path = out_dir / f"{base_name}_Cover_Letter.html"
        cl_pdf_path = out_dir / f"{base_name}_Cover_Letter.pdf"
        meta_path = out_dir / "tailored_package.json"

        # An earlier draft may have been saved under another name (e.g. before the name was filled in).
        keep = {cv_html_path.name, cl_html_path.name, meta_path.name}
        for old in out_dir.iterdir():
            if old.is_file() and old.name not in keep and old.suffix in (".html", ".pdf"):
                try:
                    old.unlink()
                except OSError:
                    pass

        meta_path.write_text(payload.model_dump_json(indent=2), encoding="utf-8")
        cv_template.install_linked_fonts(self.artifacts_root)

        def cover_letter(inline_fonts: bool) -> str:
            return render_cover_letter_html(
                profile,
                payload,
                job_title=job.get("title", ""),
                company=job.get("company", ""),
                inline_fonts=inline_fonts,
            )

        if on_step:
            on_step(2, TAILOR_STEPS[1])
        cv_pdf_error = await _write_page_and_pdf(
            cv_html_path, cv_pdf_path, lambda inline_fonts: render_cv_html(profile, payload, inline_fonts=inline_fonts)
        )
        if on_step:
            on_step(3, TAILOR_STEPS[2])
        cl_pdf_error = await _write_page_and_pdf(cl_html_path, cl_pdf_path, cover_letter)

        return {
            "payload": payload.model_dump(),
            "artifact_dir": str(out_dir),
            "cv_html_path": str(cv_html_path),
            "cv_pdf_path": None if cv_pdf_error else str(cv_pdf_path),
            "cover_letter_html_path": str(cl_html_path),
            "cover_letter_pdf_path": None if cl_pdf_error else str(cl_pdf_path),
            "pdf_error": cv_pdf_error or cl_pdf_error,
            "model_used": model_used,
        }

    def general_cv_paths(self, profile: CandidateProfile) -> tuple[Path, Path]:
        out_dir = self.artifacts_root / GENERAL_CV_DIRNAME
        base = _slugify(without_sample_details(profile).full_name or "General")
        return out_dir / f"{base}_CV.html", out_dir / f"{base}_CV.pdf"

    def find_general_cv_pdf(self) -> Path | None:
        """The newest general CV PDF, whatever name was on the profile when it was made."""
        out_dir = self.artifacts_root / GENERAL_CV_DIRNAME
        pdfs = sorted(out_dir.glob("*_CV.pdf"), key=lambda f: f.stat().st_mtime) if out_dir.exists() else []
        return pdfs[-1] if pdfs else None

    async def render_general_cv(self, profile: CandidateProfile) -> dict[str, Any]:
        """Build a CV that isn't aimed at one job, from the whole profile, on the same design as tailored CVs."""
        require_name(profile)
        html_path, pdf_path = self.general_cv_paths(profile)
        html_path.parent.mkdir(parents=True, exist_ok=True)
        for old in html_path.parent.iterdir():
            if old.is_file():
                try:
                    old.unlink()
                except OSError:
                    pass
        cv_template.install_linked_fonts(self.artifacts_root)
        payload = general_cv_payload(profile)
        pdf_error = await _write_page_and_pdf(
            html_path, pdf_path, lambda inline_fonts: render_cv_html(profile, payload, inline_fonts=inline_fonts)
        )
        return {
            "html_path": str(html_path),
            "pdf_path": None if pdf_error else str(pdf_path),
            "pdf_error": pdf_error,
        }

    async def audit_profile(
        self,
        provider: LLMProvider,
        profile: CandidateProfile,
        recent_jobs: list[dict[str, Any]],
    ) -> ProfileAuditSuggestions:
        profile = without_sample_details(profile)
        system_prompt = (
            "You are a candid technical career coach reviewing an Electrical/Electronics & Embedded Engineer's "
            "master profile against recent target job postings in New Zealand. "
            "Identify concrete skills, tools, keywords, or project details they likely already have or should "
            "highlight more clearly, without inventing fake experience."
        )
        jobs_snippet = "\n".join(
            f"- {j.get('title')} @ {j.get('company')}: {(j.get('teaser') or j.get('description_text') or '')[:250]}"
            for j in recent_jobs[:15]
        )
        user_prompt = (
            f"### CANDIDATE PROFILE\n{profile.model_dump_json(indent=2)}\n\n"
            f"### RECENT TARGET JOBS\n{jobs_snippet or '(No jobs scanned yet — review against general NZ EE/Embedded/Test roles)'}\n"
        )
        return await provider.generate_structured(
            system_prompt=system_prompt,
            user_prompt=user_prompt,
            response_schema=ProfileAuditSuggestions,
            temperature=0.3,
        )
