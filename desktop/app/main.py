"""FastAPI backend + dashboard entry point."""
from __future__ import annotations

import asyncio
from datetime import datetime, timezone
import logging
import os
import shutil
import socket
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any

from fastapi import BackgroundTasks, FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

import json

from . import cv_template, draft_chat
from .apply_copilot import ApplyCopilotManager
from .config import ConfigManager
from .draft_chat import DraftChatMessage, DraftChatReply, DraftChatStore
from .llm import get_llm_provider, list_llm_providers
from .models import (
    CandidateProfile,
    JobStatus,
    LLMProviderConfig,
    PhoneSyncRequest,
    QABankEntry,
    ScannerConfig,
    TailoredApplicationPayload,
)
from .pairing_qr import QrUnavailable, pairing_qr_payload, pairing_qr_svg
from .phone_sync import PairingError, PhoneSyncAuth, is_loopback_host
from .profile import AboutMe, ProfileManager, SecretsManager, require_name, sample_leftovers, without_sample_details
from .scanner import ScannerOrchestrator
from .security import may_use_dashboard
from .sources import list_adapters
from .sources.seek import search_page_url
from .storage import JobStore
from .tailor import ARTIFACTS_DIR, TAILOR_STEPS, ApplicationTailorService

BASE_DIR = Path(__file__).resolve().parent.parent
STATIC_DIR = BASE_DIR / "static"
COPILOT_LOG_PATH = BASE_DIR / "data" / "copilot.log"
COPILOT_LOG_PATH.parent.mkdir(parents=True, exist_ok=True)

logger = logging.getLogger("job_scout.copilot")
if not logger.handlers:
    logger.setLevel(logging.INFO)
    _fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(name)s: %(message)s")
    _fh = logging.FileHandler(COPILOT_LOG_PATH, encoding="utf-8")
    _fh.setFormatter(_fmt)
    logger.addHandler(_fh)

store = JobStore()
config_mgr = ConfigManager()
profile_mgr = ProfileManager()
secrets_mgr = SecretsManager()
about_me_store = AboutMe()
chat_store = DraftChatStore()
tailor_svc = ApplicationTailorService()
copilot = ApplyCopilotManager()
orchestrator = ScannerOrchestrator(store=store, config_mgr=config_mgr)
phone_sync = PhoneSyncAuth()

# Endpoints a phone on the LAN may call. Everything else (dashboard, profile, API keys,
# artifacts, copilot) answers only to this machine, even when the server listens on the LAN.
LAN_ALLOWED_PATHS = frozenset({"/api/sync/pair", "/api/sync/phone"})


async def _safe_open_dashboard(url: str) -> None:
    try:
        await copilot.open_dashboard_tab(url)
    except Exception:
        logger.exception("Failed to open dashboard inside copilot browser")


@asynccontextmanager
async def lifespan(_app: FastAPI):
    if os.environ.get("JOB_SCOUT_OPEN_COPILOT_BROWSER") == "1":
        url = os.environ.get("JOB_SCOUT_URL", "http://127.0.0.1:8765")
        asyncio.create_task(_safe_open_dashboard(url))
    yield
    await copilot.aclose()


app = FastAPI(title="Job Scout — Scan, Tailor & Triage", version="0.3.0", lifespan=lifespan)


@app.middleware("http")
async def restrict_lan_access(request: Request, call_next):
    client_host = request.client.host if request.client else None
    if request.url.path in LAN_ALLOWED_PATHS:
        # Paired phones call these two from the LAN; each checks its own pairing code or token.
        return await call_next(request)
    if not is_loopback_host(client_host):
        return JSONResponse(
            status_code=403,
            content={"detail": "Only Phone Sync is reachable from other devices. Open the dashboard on this computer."},
        )
    if not may_use_dashboard(request.headers.get("host"), request.headers.get("origin"), request.url.path):
        # Another website open in this browser, a domain pointed at this computer,
        # or the Job Scout extension asking for more than sending a job.
        return JSONResponse(
            status_code=403,
            content={"detail": "This request didn't come from the Job Scout page on this computer."},
        )
    return await call_next(request)


@app.middleware("http")
async def disable_static_cache(request: Request, call_next):
    response = await call_next(request)
    if request.url.path == "/" or request.url.path.startswith("/static/"):
        response.headers["Cache-Control"] = "no-store, no-cache, must-revalidate, max-age=0"
    return response


app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")
ARTIFACTS_DIR.mkdir(parents=True, exist_ok=True)
app.mount("/artifacts", StaticFiles(directory=str(ARTIFACTS_DIR)), name="artifacts")


class ScanRequest(BaseModel):
    source_id: str | None = None
    query_names: list[str] | None = None
    max_auto_salary_probes: int = 8


class JobPatchRequest(BaseModel):
    status: JobStatus | None = None
    user_notes: str | None = None


class TailorRequest(BaseModel):
    extra_angle: str = ""


class TailorQueueEnqueueRequest(BaseModel):
    job_ids: list[int]
    extra_angle: str = ""


class AboutMeRequest(BaseModel):
    text: str = ""


class ChatSendRequest(BaseModel):
    message: str


class ChatNoteRequest(BaseModel):
    save: bool


class DraftEditRequest(BaseModel):
    """Hand edits to a tailored draft. Parts left out stay as they are."""

    tailored_headline: str | None = None
    tailored_summary: str | None = None
    cover_letter_subject: str | None = None
    cover_letter_body: str | None = None
    # Section ids on the CV, top to bottom. A section left out is hidden; an empty list means the standard order.
    section_order: list[str] | None = None


class LLMSettingsPayload(BaseModel):
    llm: LLMProviderConfig
    api_keys: dict[str, str] = {}


class MarkAppliedRequest(BaseModel):
    apply_method: str = "seek_quick_apply"
    status: JobStatus = JobStatus.APPLIED
    note: str = ""


class PrepareApplyRequest(BaseModel):
    ignore_cooldown: bool = False


class ImportJobUrlRequest(BaseModel):
    url: str
    probe_salary: bool = True
    auto_tailor: bool = False
    extra_angle: str = ""


class ImportJobPasteRequest(BaseModel):
    description_text: str
    title: str = ""
    company: str = ""
    location: str = ""
    work_type: str = ""
    work_arrangement: str = ""
    salary_label: str = ""
    url: str = ""
    screening_questions: list[str] = []
    use_ai_extract: bool = True
    auto_tailor: bool = False
    extra_angle: str = ""


class BrowserJobRequest(BaseModel):
    """A SEEK job ad as the Chrome extension read it from the page open in Chrome."""

    url: str = Field(max_length=2000)
    title: str = Field("", max_length=500)
    company: str = Field("", max_length=500)
    location: str = Field("", max_length=500)
    work_type: str = Field("", max_length=200)
    salary_label: str = Field("", max_length=500)
    classifications: list[str] = Field(default_factory=list, max_length=10)
    description_html: str = Field("", max_length=500_000)
    description_text: str = Field("", max_length=200_000)
    tailor: bool = False  # also start tailoring the CV and cover letter


@app.get("/", include_in_schema=False)
async def index() -> FileResponse:
    return FileResponse(STATIC_DIR / "index.html")


@app.get("/api/sources")
async def api_sources() -> dict[str, Any]:
    return {"sources": list_adapters()}


@app.get("/api/stats")
async def api_stats() -> dict[str, Any]:
    return store.get_stats()


@app.get("/api/scan/status")
async def api_scan_status() -> dict[str, Any]:
    return orchestrator.state.to_dict()


@app.post("/api/scan/start")
async def api_scan_start(req: ScanRequest, background_tasks: BackgroundTasks) -> dict[str, Any]:
    if orchestrator.state.is_running:
        raise HTTPException(status_code=409, detail="Scan already running")

    async def _runner() -> None:
        try:
            await orchestrator.run_scan(
                source_id=req.source_id,
                query_names=req.query_names,
                max_auto_salary_probes=req.max_auto_salary_probes,
            )
        except Exception as exc:
            orchestrator.state.stage = "error"
            orchestrator.state.message = f"Scan failed: {exc}"
            orchestrator.state.errors.append(str(exc))

    background_tasks.add_task(_runner)
    await asyncio.sleep(0.05)
    return {"accepted": True, "state": orchestrator.state.to_dict()}


@app.get("/api/jobs")
async def api_list_jobs(
    status: str | None = None,
    min_score: int | None = None,
    search: str | None = None,
    query_tag: str | None = None,
    include_blocked: bool = False,
    synced_from_phone: bool = False,
    sort: str = "score",
    limit: int = 2000,
) -> dict[str, Any]:
    items = store.list_jobs(
        status=status,
        min_score=min_score,
        search=search,
        query_tag=query_tag,
        include_blocked=include_blocked,
        synced_from_phone=synced_from_phone,
        sort=sort,
        limit=limit,
    )
    return {"jobs": items, "count": len(items), "total": store.get_stats()["total"]}


@app.get("/api/jobs/{job_id}")
async def api_get_job(job_id: int) -> dict[str, Any]:
    job = store.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    return job


@app.post("/api/jobs/import-url")
async def api_import_job_url(req: ImportJobUrlRequest) -> dict[str, Any]:
    try:
        job = await orchestrator.import_job_from_url(req.url, probe_salary=req.probe_salary)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("Import job URL failed")
        raise HTTPException(status_code=500, detail=f"Failed to import SEEK job: {exc}") from exc

    tailor_error: str | None = None
    if req.auto_tailor and job and not job.get("blocked_reason"):
        try:
            tailor_res = await api_tailor_job(job["id"], TailorRequest(extra_angle=req.extra_angle))
            job = tailor_res["job"]
        except HTTPException as exc:
            tailor_error = str(exc.detail)
        except Exception as exc:
            tailor_error = str(exc)

    return {"job": job, "tailor_error": tailor_error}


@app.post("/api/jobs/import-paste")
async def api_import_job_paste(req: ImportJobPasteRequest) -> dict[str, Any]:
    cfg = config_mgr.load()
    provider = None
    needs_ai = not (
        req.title.strip() and req.company.strip() and req.location.strip() and req.salary_label.strip()
    )
    if req.use_ai_extract and needs_ai:
        try:
            provider = get_llm_provider(cfg.llm, secrets_mgr)
        except ValueError:
            provider = None

    try:
        job = await orchestrator.import_pasted_job(
            description_text=req.description_text,
            title=req.title,
            company=req.company,
            location=req.location,
            work_type=req.work_type,
            work_arrangement=req.work_arrangement,
            salary_label=req.salary_label,
            url=req.url,
            screening_questions=req.screening_questions,
            use_ai_extract=req.use_ai_extract,
            llm_provider=provider,
        )
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("Import pasted job failed")
        raise HTTPException(status_code=500, detail=f"Failed to import pasted JD: {exc}") from exc

    tailor_error: str | None = None
    if req.auto_tailor and job and not job.get("blocked_reason"):
        try:
            tailor_res = await api_tailor_job(job["id"], TailorRequest(extra_angle=req.extra_angle))
            job = tailor_res["job"]
        except HTTPException as exc:
            tailor_error = str(exc.detail)
        except Exception as exc:
            tailor_error = str(exc)

    return {"job": job, "tailor_error": tailor_error}


@app.post("/api/jobs/from-browser")
async def api_job_from_browser(req: BrowserJobRequest) -> dict[str, Any]:
    """The Chrome extension sends the SEEK ad open in Chrome. The only address the extension may call (security.py)."""
    try:
        job, is_new = orchestrator.import_job_from_page(
            url=req.url,
            title=req.title,
            company=req.company,
            location=req.location,
            work_type=req.work_type,
            salary_label=req.salary_label,
            classifications=req.classifications,
            description_html=req.description_html,
            description_text=req.description_text,
        )
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    tailor_queued = False
    tailor_error: str | None = None
    if req.tailor:
        if job.get("blocked_reason"):
            tailor_error = "This job is blocked by your rules, so it wasn't tailored."
        else:
            try:
                require_name(profile_mgr.load())
                get_llm_provider(config_mgr.load().llm, secrets_mgr)
            except ValueError as exc:
                tailor_error = str(exc)
            else:
                snap = tailor_queue.enqueue([job["id"]])
                tailor_queued = job["id"] in snap["active_ids"] or job["id"] in snap["queued_ids"]

    view = "inbox" if job.get("status") in (JobStatus.DISCOVERED.value, JobStatus.BLOCKED.value) else "pipeline"
    return {
        "created": is_new,
        "job": {
            key: job.get(key)
            for key in ("id", "title", "company", "location", "salary_label", "score", "status", "blocked_reason")
        },
        "open_path": f"/#{view}/job/{job['id']}",
        "tailor_queued": tailor_queued,
        "tailor_error": tailor_error,
    }


@app.patch("/api/jobs/{job_id}")
async def api_patch_job(job_id: int, req: JobPatchRequest) -> dict[str, Any]:
    updated = store.update_job_triage(
        job_id,
        status=req.status.value if req.status else None,
        user_notes=req.user_notes,
    )
    if not updated:
        raise HTTPException(status_code=404, detail="Job not found")
    return updated


@app.post("/api/jobs/{job_id}/probe-salary")
async def api_probe_salary(job_id: int) -> dict[str, Any]:
    try:
        return await orchestrator.probe_single_job_salary(job_id)
    except KeyError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Salary probe failed: {exc}") from exc


@app.post("/api/jobs/{job_id}/refresh-detail")
async def api_refresh_detail(job_id: int) -> dict[str, Any]:
    try:
        return await orchestrator.enrich_single_job_detail(job_id)
    except KeyError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Detail fetch failed: {exc}") from exc


@app.get("/api/config")
async def api_get_config() -> dict[str, Any]:
    return config_mgr.load().model_dump()


@app.put("/api/config")
async def api_save_config(cfg: ScannerConfig) -> dict[str, Any]:
    saved = config_mgr.save(cfg)
    rescored = orchestrator.rescore_all_jobs(saved)
    return {"config": saved.model_dump(), "rescored_jobs": rescored}


@app.post("/api/rescore")
async def api_rescore() -> dict[str, Any]:
    count = orchestrator.rescore_all_jobs()
    return {"rescored_jobs": count}


# --- Step 2 Endpoints: AI Fit Analysis, CV/Cover Letter Tailoring, Profile, Q&A Bank, AI Providers ---


def _artifact_url(abs_path: str | None) -> str | None:
    if not abs_path:
        return None
    try:
        rel = Path(abs_path).resolve().relative_to(ARTIFACTS_DIR.resolve())
        return "/artifacts/" + rel.as_posix()
    except ValueError:
        return None


@app.post("/api/jobs/{job_id}/analyze-fit")
async def api_analyze_fit(job_id: int) -> dict[str, Any]:
    job = store.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    cfg = config_mgr.load()
    profile = profile_mgr.load()
    try:
        provider = get_llm_provider(cfg.llm, secrets_mgr)
        fit = await tailor_svc.analyze_fit(provider, profile, job, about_me=about_me_store.load())
    except ValueError as exc:
        logger.warning("Fit analysis ValueError for job %s: %s", job_id, exc)
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("LLM fit analysis failed for job %s", job_id)
        raise HTTPException(status_code=500, detail=f"LLM fit analysis failed: {exc}") from exc

    updated = store.save_llm_fit(job_id, fit.model_dump(), fit.fit_score)
    return {"job": updated, "fit": fit.model_dump()}


def _package_with_urls(result: dict[str, Any]) -> dict[str, Any]:
    return {
        **result["payload"],
        "model_used": result["model_used"],
        "cv_pdf_url": _artifact_url(result["cv_pdf_path"]),
        "cv_html_url": _artifact_url(result["cv_html_path"]),
        "cover_letter_pdf_url": _artifact_url(result["cover_letter_pdf_path"]),
        "cover_letter_html_url": _artifact_url(result["cover_letter_html_path"]),
        "artifact_dir": result["artifact_dir"],
        # Why a PDF is missing, in plain words, so the page can say so instead of hiding the button.
        "pdf_error": result.get("pdf_error"),
    }


async def _tailor_and_save(job: dict[str, Any], *, extra_angle: str = "", on_step=None) -> dict[str, Any]:
    """One AI call for the CV and cover letter, then the PDFs. Returns the saved job."""
    cfg = config_mgr.load()
    provider = get_llm_provider(cfg.llm, secrets_mgr)
    result = await tailor_svc.generate_tailored_package(
        provider,
        profile_mgr.load(),
        job,
        store.list_qa_entries(),
        extra_angle=extra_angle,
        about_me=about_me_store.load(),
        on_step=on_step,
    )
    pkg = _package_with_urls(result)
    updated = store.save_tailored_package(job["id"], pkg, result["cv_pdf_path"], result["cover_letter_pdf_path"])
    return updated or job


async def _save_draft(job: dict[str, Any], payload: TailoredApplicationPayload, *, on_step=None) -> dict[str, Any]:
    """Save a changed draft and rebuild its preview and PDFs. No AI call."""
    old_pkg = job.get("tailored_package") or {}
    result = await tailor_svc.render_artifacts_from_payload(
        profile=profile_mgr.load(),
        payload=payload,
        job=job,
        model_used=old_pkg.get("model_used") or "saved",
        on_step=on_step,
    )
    pkg = _package_with_urls(result)
    updated = store.save_tailored_package(job["id"], pkg, result["cv_pdf_path"], result["cover_letter_pdf_path"])
    return updated or job


def _draft_of(job: dict[str, Any]) -> TailoredApplicationPayload | None:
    pkg = job.get("tailored_package")
    if not pkg:
        return None
    try:
        return TailoredApplicationPayload.model_validate(pkg)
    except ValueError:
        return None


@app.post("/api/jobs/{job_id}/tailor")
async def api_tailor_job(job_id: int, req: TailorRequest) -> dict[str, Any]:
    job = store.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    try:
        updated = await _tailor_and_save(job, extra_angle=req.extra_angle)
    except ValueError as exc:
        logger.warning("Tailoring ValueError for job %s: %s", job_id, exc)
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("Tailoring failed for job %s", job_id)
        raise HTTPException(status_code=500, detail=f"Tailoring failed: {exc}") from exc
    return {"job": updated, "package": updated.get("tailored_package")}


@app.post("/api/jobs/{job_id}/build-pdfs")
async def api_build_pdfs(job_id: int) -> dict[str, Any]:
    """Rebuild the preview and PDFs from the saved draft, e.g. to pick up a new CV design. No AI call."""
    job = store.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    draft = _draft_of(job)
    if draft is None:
        raise HTTPException(status_code=400, detail="There is no CV or cover letter for this job yet.")
    try:
        updated = await _save_draft(job, draft)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return {"job": updated}


@app.put("/api/jobs/{job_id}/draft")
async def api_edit_draft(job_id: int, req: DraftEditRequest) -> dict[str, Any]:
    """Save hand edits to the draft's text and rebuild the documents. No AI call."""
    job = store.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    draft = _draft_of(job)
    if draft is None:
        raise HTTPException(status_code=400, detail="There is no CV or cover letter for this job yet.")
    edits = {k: v for k, v in req.model_dump().items() if v is not None}
    if "section_order" in edits:
        # An empty list goes back to the standard order; otherwise a section left out stays hidden.
        edits["section_order"] = cv_template.order_for_page(edits["section_order"]) if edits["section_order"] else []
    try:
        updated = await _save_draft(job, draft.model_copy(update=edits))
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return {"job": updated}


class TailorQueueManager:
    """Parallel background queue for batch CV + Cover Letter tailoring."""

    # A few at a time: more than this trips the AI providers' rate limits and slows every job down.
    MAX_CONCURRENT = 3

    def __init__(self) -> None:
        self.is_running: bool = False
        self.cancel_requested: bool = False
        self.batch_seq: int = 0
        self.active_jobs: dict[int, dict[str, Any]] = {}
        # Why the last attempt for a job failed, kept until it is tried again, so the job page can say so.
        self.last_errors: dict[int, str] = {}
        self.queued_ids: list[int] = []
        self.angles: dict[int, str] = {}
        self.completed_ids: list[int] = []
        self.failed: list[dict[str, Any]] = []
        self.total: int = 0
        self.message: str = ""
        self.finished_at: str | None = None
        self._tasks: dict[int, asyncio.Task[None]] = {}
        self._sem: asyncio.Semaphore | None = None

    def snapshot(self) -> dict[str, Any]:
        active_ids = list(self.active_jobs.keys())
        first_active = self.active_jobs.get(active_ids[0]) if active_ids else None
        return {
            "is_running": self.is_running,
            "cancel_requested": self.cancel_requested,
            "batch_seq": self.batch_seq,
            "active_ids": active_ids,
            "active": [
                {"job_id": jid, "step_total": len(TAILOR_STEPS), **info} for jid, info in self.active_jobs.items()
            ],
            "last_errors": {str(jid): err for jid, err in self.last_errors.items()},
            "current_job_id": active_ids[0] if active_ids else None,
            "current_title": first_active["title"] if first_active else "",
            "current_company": first_active["company"] if first_active else "",
            "queued_ids": list(self.queued_ids),
            "completed_ids": list(self.completed_ids),
            "failed": list(self.failed),
            "total": self.total,
            "done_count": len(self.completed_ids) + len(self.failed),
            "message": self.message,
            "finished_at": self.finished_at,
        }

    def _update_running_message(self) -> None:
        done = len(self.completed_ids) + len(self.failed)
        running_n = len(self.active_jobs)
        waiting_n = len(self.queued_ids)
        if running_n == 1:
            info = next(iter(self.active_jobs.values()))
            self.message = f"Tailoring ({done}/{self.total}): {info['title']} @ {info['company']}"
        elif running_n > 1:
            wait_part = f", {waiting_n} waiting" if waiting_n else ""
            self.message = f"Tailoring {running_n} jobs in parallel ({done}/{self.total} done{wait_part})..."
        elif waiting_n:
            self.message = f"Starting {waiting_n} job(s)..."

    def enqueue(self, job_ids: list[int], extra_angle: str = "") -> dict[str, Any]:
        valid_new: list[int] = []
        for jid in job_ids:
            if jid in self.active_jobs or jid in self.queued_ids or jid in self._tasks or jid in valid_new:
                continue
            job = store.get_job(jid)
            if not job or job.get("status") == "blocked":
                continue
            valid_new.append(jid)
            self.last_errors.pop(jid, None)
            if extra_angle.strip():
                self.angles[jid] = extra_angle.strip()

        if not valid_new:
            return {**self.snapshot(), "added": 0}

        if not self.is_running:
            self.batch_seq += 1
            self.is_running = True
            self.cancel_requested = False
            self.active_jobs = {}
            self.queued_ids = list(valid_new)
            self.completed_ids = []
            self.failed = []
            self.total = len(valid_new)
            self.finished_at = None
            self._tasks = {}
            self._sem = asyncio.Semaphore(self.MAX_CONCURRENT)
        else:
            self.queued_ids.extend(valid_new)
            self.total += len(valid_new)

        for jid in valid_new:
            task = asyncio.create_task(self._run_job(jid))
            self._tasks[jid] = task

        self._update_running_message()
        return {**self.snapshot(), "added": len(valid_new)}

    def cancel(self) -> dict[str, Any]:
        if not self.is_running:
            return self.snapshot()
        self.cancel_requested = True
        cancelled_waiting = set(self.queued_ids)
        self.queued_ids.clear()
        for jid in cancelled_waiting:
            t = self._tasks.get(jid)
            if t and not t.done():
                t.cancel()
        self.message = "Stopping (finishing in-flight jobs)..."
        return self.snapshot()

    async def _run_job(self, jid: int) -> None:
        assert self._sem is not None
        title = f"Job #{jid}"
        company = ""
        try:
            async with self._sem:
                if self.cancel_requested:
                    return
                if jid in self.queued_ids:
                    self.queued_ids.remove(jid)
                job = store.get_job(jid)
                if not job:
                    return
                title = job.get("title") or title
                company = job.get("company") or ""
                self.active_jobs[jid] = {
                    "title": title,
                    "company": company,
                    "step": 1,
                    "step_label": TAILOR_STEPS[0],
                    "started_at": datetime.now(timezone.utc).isoformat(),
                }
                self._update_running_message()

                def on_step(step: int, label: str) -> None:
                    info = self.active_jobs.get(jid)
                    if info is not None:
                        info["step"], info["step_label"] = step, label

                angle = self.angles.pop(jid, "")
                try:
                    await _tailor_and_save(job, extra_angle=angle, on_step=on_step)
                except Exception as first_exc:
                    err_s = str(first_exc).lower()
                    if "429" in err_s or "resource_exhausted" in err_s or "rate limit" in err_s or "rate_limit" in err_s:
                        await asyncio.sleep(2.5)
                        on_step(1, TAILOR_STEPS[0])
                        await _tailor_and_save(job, extra_angle=angle, on_step=on_step)
                    else:
                        raise
                self.completed_ids.append(jid)
        except asyncio.CancelledError:
            pass
        except Exception as exc:
            logger.exception("Tailor queue failed for job %s", jid)
            self.last_errors[jid] = str(exc)
            self.failed.append({
                "job_id": jid,
                "title": title,
                "company": company,
                "error": str(exc),
            })
        finally:
            if jid in self.queued_ids:
                self.queued_ids.remove(jid)
            self.active_jobs.pop(jid, None)
            self._tasks.pop(jid, None)
            if not self._tasks and not self.active_jobs and not self.queued_ids:
                self.is_running = False
                self.finished_at = datetime.now(timezone.utc).isoformat()
                ok_n = len(self.completed_ids)
                fail_n = len(self.failed)
                if self.cancel_requested:
                    self.message = f"Queue stopped ({ok_n} tailored, {fail_n} failed)."
                elif fail_n:
                    self.message = f"Finished batch: {ok_n} tailored, {fail_n} failed."
                else:
                    self.message = f"All {ok_n} tailored CV & Cover Letter package(s) are ready!"
            else:
                self._update_running_message()


tailor_queue = TailorQueueManager()


@app.get("/api/tailor-queue/status")
async def api_tailor_queue_status() -> dict[str, Any]:
    return tailor_queue.snapshot()


@app.post("/api/tailor-queue/enqueue")
async def api_tailor_queue_enqueue(req: TailorQueueEnqueueRequest) -> dict[str, Any]:
    cfg = config_mgr.load()
    try:
        require_name(profile_mgr.load())
        get_llm_provider(cfg.llm, secrets_mgr)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return tailor_queue.enqueue(req.job_ids, extra_angle=req.extra_angle)


@app.post("/api/tailor-queue/cancel")
async def api_tailor_queue_cancel() -> dict[str, Any]:
    return tailor_queue.cancel()


@app.post("/api/jobs/{job_id}/reset-tailored")
async def api_reset_tailored(job_id: int) -> dict[str, Any]:
    job = store.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    for p in (job.get("cv_pdf_path"), job.get("cover_letter_pdf_path")):
        if p:
            try:
                Path(p).unlink(missing_ok=True)
            except OSError:
                pass
    pkg = job.get("tailored_package") or {}
    art_dir = pkg.get("artifact_dir")
    if art_dir:
        try:
            shutil.rmtree(art_dir, ignore_errors=True)
        except OSError:
            pass
    updated = store.clear_tailored_package(job_id)
    return {"job": updated}


@app.get("/api/profile")
async def api_get_profile() -> dict[str, Any]:
    return profile_mgr.load().model_dump()


@app.put("/api/profile")
async def api_save_profile(profile: CandidateProfile) -> dict[str, Any]:
    saved = profile_mgr.save(profile)
    return saved.model_dump()


@app.post("/api/profile/audit")
async def api_audit_profile() -> dict[str, Any]:
    cfg = config_mgr.load()
    profile = profile_mgr.load()
    recent = store.list_jobs(limit=15)
    try:
        provider = get_llm_provider(cfg.llm, secrets_mgr)
        suggestions = await tailor_svc.audit_profile(provider, profile, recent)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=f"Profile audit failed: {exc}") from exc
    return suggestions.model_dump()


# --- You: summary, About me notes, general CV, saved searches ---


def _general_cv_status() -> dict[str, Any]:
    pdf = tailor_svc.find_general_cv_pdf()
    html_path, _ = tailor_svc.general_cv_paths(profile_mgr.load())
    html_file = html_path if html_path.exists() else None
    if html_file is None:
        others = sorted(html_path.parent.glob("*_CV.html")) if html_path.parent.exists() else []
        html_file = others[-1] if others else None
    built_at = None
    newest = pdf or html_file
    if newest is not None:
        built_at = datetime.fromtimestamp(newest.stat().st_mtime, tz=timezone.utc).isoformat()
    profile_changed = False
    if newest is not None and profile_mgr.path.exists():
        profile_changed = profile_mgr.path.stat().st_mtime > newest.stat().st_mtime
    return {
        "exists": newest is not None,
        "pdf_url": _artifact_url(str(pdf)) if pdf else None,
        "html_url": _artifact_url(str(html_file)) if html_file else None,
        "built_at": built_at,
        # The profile was saved after this CV was made, so the CV may be out of date.
        "profile_changed": profile_changed,
    }


@app.get("/api/you")
async def api_you() -> dict[str, Any]:
    """Everything the You page shows at a glance."""
    cfg = config_mgr.load()
    profile = profile_mgr.load()
    clean = without_sample_details(profile)
    about = about_me_store.load()
    model = ""
    provider_ready = True
    try:
        model = get_llm_provider(cfg.llm, secrets_mgr).current_model_name()
    except (ValueError, KeyError):
        provider_ready = False
    provider_name = next(
        (p["name"] for p in list_llm_providers(cfg.llm) if p["id"] == cfg.llm.active_provider),
        cfg.llm.active_provider,
    )
    return {
        "full_name": clean.full_name,
        "headline": profile.headline,
        "has_name": bool(clean.full_name.strip()),
        "sample_leftovers": sample_leftovers(profile),
        "roles": len(profile.experiences),
        "projects": len(profile.projects),
        "skills": sum(len(v) for v in profile.skills.values()),
        "about_me_notes": AboutMe.note_count(about),
        "answers": len(store.list_qa_entries()),
        "searches": len(cfg.queries),
        "searches_on": sum(1 for q in cfg.queries if q.enabled),
        "blocked_employers": len(cfg.blocked_companies),
        "provider_name": provider_name,
        "provider_model": model,
        "provider_ready": provider_ready,
        "keys_encrypted": secrets_mgr.encrypts,
        "sync_enabled": phone_sync.enabled,
        "paired_phones": len(phone_sync.list_devices()),
        "general_cv": _general_cv_status(),
    }


@app.get("/api/about-me")
async def api_get_about_me() -> dict[str, Any]:
    text = about_me_store.load()
    return {"text": text, "max_chars": AboutMe.MAX_CHARS, "notes": AboutMe.note_count(text)}


@app.put("/api/about-me")
async def api_save_about_me(req: AboutMeRequest) -> dict[str, Any]:
    if len(req.text.strip()) > AboutMe.MAX_CHARS:
        raise HTTPException(
            status_code=400,
            detail=f"Keep your notes under {AboutMe.MAX_CHARS} characters. They are sent with every AI request.",
        )
    text = about_me_store.save(req.text)
    return {"text": text, "max_chars": AboutMe.MAX_CHARS, "notes": AboutMe.note_count(text)}


@app.get("/api/general-cv")
async def api_general_cv_status() -> dict[str, Any]:
    return _general_cv_status()


@app.post("/api/general-cv")
async def api_build_general_cv() -> dict[str, Any]:
    """Build a CV from the whole profile that isn't aimed at one job. No AI call."""
    try:
        result = await tailor_svc.render_general_cv(profile_mgr.load())
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return {**_general_cv_status(), "pdf_error": result["pdf_error"]}


@app.get("/api/cv-sections")
async def api_cv_sections() -> dict[str, Any]:
    """The sections a CV can have, in the standard order, for the section-order editor."""
    return {"sections": cv_template.sections_for_client()}


@app.get("/api/searches")
async def api_searches() -> dict[str, Any]:
    """Saved searches with the address of each one's normal results page on SEEK."""
    cfg = config_mgr.load()
    board = next((a for a in list_adapters() if a["source_id"] == cfg.default_board), None)
    return {
        "board_id": cfg.default_board,
        "board_name": board["display_name"] if board else cfg.default_board,
        "searches": [
            {
                "name": q.name,
                "keywords": q.keywords,
                "where": q.where,
                "enabled": q.enabled,
                "seek_url": search_page_url(cfg.default_board, q),
            }
            for q in cfg.queries
        ],
    }


# --- Per-job chat about the CV and cover letter ---

_chat_busy: set[int] = set()
# The last chat cleared for each job, so Clear can be undone until the next restart.
_cleared_chats: dict[int, list[DraftChatMessage]] = {}
_CHAT_SCHEMA_CHARS = len(json.dumps(DraftChatReply.model_json_schema(), indent=2))


def _chat_view(job: dict[str, Any], messages: list[DraftChatMessage]) -> dict[str, Any]:
    latest_change = next((m.id for m in reversed(messages) if m.changed and not m.undone), None)
    out = []
    for m in messages:
        view = m.for_client()
        # Only the latest change can be undone: an older one would wipe the changes made after it.
        view["can_undo"] = view["can_undo"] and m.id == latest_change
        cost = draft_chat.format_usd(m.est_cost_usd)
        view["cost_label"] = f"Cost: {cost}" if cost else (f"About {m.est_tokens} tokens" if m.est_tokens else "")
        out.append(view)

    hint = ""
    try:
        cfg = config_mgr.load()
        model = get_llm_provider(cfg.llm, secrets_mgr).current_model_name()
        system, user = draft_chat.build_prompt(
            without_sample_details(profile_mgr.load()), job, _draft_of(job), messages, "", about_me_store.load()
        )
        hint = draft_chat.cost_hint(model, system, user, _CHAT_SCHEMA_CHARS)
    except (ValueError, KeyError):
        hint = "Add an AI key in You > AI provider to use the chat."
    return {
        "messages": out,
        "has_draft": job.get("tailored_package") is not None,
        "cost_hint": hint,
        "sending": job["id"] in _chat_busy,
        "can_restore": job["id"] in _cleared_chats and not messages,
    }


def _job_or_404(job_id: int) -> dict[str, Any]:
    job = store.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    return job


@app.get("/api/jobs/{job_id}/chat")
async def api_get_chat(job_id: int) -> dict[str, Any]:
    job = _job_or_404(job_id)
    return _chat_view(job, chat_store.load(job_id))


@app.post("/api/jobs/{job_id}/chat")
async def api_send_chat(job_id: int, req: ChatSendRequest) -> dict[str, Any]:
    job = _job_or_404(job_id)
    message = req.message.strip()
    if not message:
        raise HTTPException(status_code=400, detail="Type a message first.")
    if job_id in _chat_busy:
        raise HTTPException(status_code=409, detail="Still answering your last message.")
    cfg = config_mgr.load()
    try:
        provider = get_llm_provider(cfg.llm, secrets_mgr)
    except (ValueError, KeyError) as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    _chat_busy.add(job_id)
    try:
        history = chat_store.load(job_id)
        messages = history + [DraftChatMessage(id=draft_chat.new_message_id(history), from_user=True, text=message)]
        chat_store.save(job_id, messages)
        _cleared_chats.pop(job_id, None)

        model = provider.current_model_name()
        about = about_me_store.load()
        draft = _draft_of(job)
        system, user = draft_chat.build_prompt(
            without_sample_details(profile_mgr.load()), job, draft, history, message, about
        )
        try:
            reply = await provider.generate_structured(
                system_prompt=system, user_prompt=user, response_schema=DraftChatReply, temperature=0.4
            )
        except Exception as exc:
            logger.warning("Draft chat failed for job %s: %s", job_id, exc)
            messages.append(
                DraftChatMessage(
                    id=draft_chat.new_message_id(messages),
                    from_user=False,
                    text=f"That didn't go through: {exc}",
                    failed=True,
                )
            )
            chat_store.save(job_id, messages)
            return {"job": job, **_chat_view(job, messages)}

        in_tokens = draft_chat.estimate_tokens(len(system) + len(user) + _CHAT_SCHEMA_CHARS)
        out_tokens = draft_chat.estimate_tokens(len(reply.model_dump_json()))

        changed: list[str] = []
        rebuild_note = ""
        if draft is not None:
            new_draft, changed = reply.apply_to(draft)
            if changed:
                try:
                    job = await _save_draft(job, new_draft)
                except ValueError as exc:
                    changed = []
                    rebuild_note = f" I couldn't save the change: {exc}"

        declined = [m.note_suggestion for m in history if m.note_choice == "declined" and m.note_suggestion]
        messages.append(
            DraftChatMessage(
                id=draft_chat.new_message_id(messages),
                from_user=False,
                text=(reply.reply.strip() or ("Done." if changed else "(no reply)")) + rebuild_note,
                changed=changed,
                previous_draft=draft.model_dump() if (changed and draft is not None) else None,
                note_suggestion=AboutMe.suggestion_to_show(reply.remember_note, about, declined),
                est_cost_usd=draft_chat.estimate_usd(model, in_tokens, out_tokens),
                est_tokens=in_tokens + out_tokens,
                model=model,
            )
        )
        chat_store.save(job_id, messages)
        return {"job": job, **_chat_view(job, messages)}
    finally:
        _chat_busy.discard(job_id)


@app.post("/api/jobs/{job_id}/chat/{message_id}/undo")
async def api_undo_chat_change(job_id: int, message_id: int) -> dict[str, Any]:
    """Put the draft back to how it was before this reply changed it. Only the latest change can be undone."""
    job = _job_or_404(job_id)
    messages = chat_store.load(job_id)
    latest = next((m for m in reversed(messages) if m.changed and not m.undone), None)
    if latest is None or latest.id != message_id or latest.previous_draft is None:
        raise HTTPException(status_code=409, detail="Only the latest change can be undone.")
    try:
        job = await _save_draft(job, TailoredApplicationPayload.model_validate(latest.previous_draft))
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    latest.undone = True
    chat_store.save(job_id, messages)
    return {"job": job, **_chat_view(job, messages)}


@app.post("/api/jobs/{job_id}/chat/{message_id}/note")
async def api_answer_chat_note(job_id: int, message_id: int, req: ChatNoteRequest) -> dict[str, Any]:
    """Save or turn down a note the AI offered for About me. Nothing is saved unless the person says so."""
    job = _job_or_404(job_id)
    messages = chat_store.load(job_id)
    msg = next((m for m in messages if m.id == message_id and m.note_suggestion), None)
    if msg is None:
        raise HTTPException(status_code=404, detail="That note is no longer on offer.")
    if req.save:
        before = about_me_store.load()
        after = AboutMe.add(before, msg.note_suggestion or "")
        if after == before and not AboutMe._contains(before, msg.note_suggestion or ""):
            raise HTTPException(
                status_code=400, detail="Your About me notes are full. Shorten them in You > About me first."
            )
        about_me_store.save(after)
        msg.note_choice = "saved"
    else:
        msg.note_choice = "declined"
    chat_store.save(job_id, messages)
    return {"job": job, **_chat_view(job, messages)}


@app.delete("/api/jobs/{job_id}/chat")
async def api_clear_chat(job_id: int) -> dict[str, Any]:
    job = _job_or_404(job_id)
    messages = chat_store.load(job_id)
    if messages:
        _cleared_chats[job_id] = messages
        chat_store.save(job_id, [])
    return {"job": job, **_chat_view(job, [])}


@app.post("/api/jobs/{job_id}/chat/restore")
async def api_restore_chat(job_id: int) -> dict[str, Any]:
    """Undo for Clear."""
    job = _job_or_404(job_id)
    messages = _cleared_chats.pop(job_id, None)
    if messages is None:
        raise HTTPException(status_code=409, detail="That chat can't be brought back any more.")
    chat_store.save(job_id, messages)
    return {"job": job, **_chat_view(job, messages)}


@app.get("/api/qa-bank")
async def api_list_qa() -> dict[str, Any]:
    return {"entries": [e.model_dump() for e in store.list_qa_entries()]}


@app.post("/api/qa-bank")
async def api_upsert_qa(entry: QABankEntry) -> dict[str, Any]:
    saved = store.upsert_qa_entry(entry)
    return saved.model_dump()


@app.delete("/api/qa-bank/{entry_id}")
async def api_delete_qa(entry_id: int) -> dict[str, Any]:
    store.delete_qa_entry(entry_id)
    return {"deleted": entry_id}


@app.get("/api/llm/settings")
async def api_get_llm_settings() -> dict[str, Any]:
    cfg = config_mgr.load()
    key_names = [
        cfg.llm.gemini_api_key_env,
        cfg.llm.deepseek_api_key_env,
        cfg.llm.openai_api_key_env,
        cfg.llm.anthropic_api_key_env,
        *[p.api_key_env for p in cfg.llm.custom_presets],
    ]
    return {
        "llm": cfg.llm.model_dump(),
        "providers": list_llm_providers(cfg.llm),
        "key_status": secrets_mgr.status(list(dict.fromkeys(key_names))),
    }


@app.put("/api/llm/settings")
async def api_save_llm_settings(payload: LLMSettingsPayload) -> dict[str, Any]:
    cfg = config_mgr.load()
    cfg.llm = payload.llm
    config_mgr.save(cfg)
    if payload.api_keys:
        secrets_mgr.set_keys(payload.api_keys)
    return await api_get_llm_settings()


def _detect_lan_ips() -> list[str]:
    ips: list[str] = []
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            ip = s.getsockname()[0]
            if ip and not ip.startswith("127."):
                ips.append(ip)
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip and not ip.startswith("127.") and ip not in ips:
                ips.append(ip)
    except OSError:
        pass
    return ips


def _bind_host() -> str | None:
    return os.environ.get("JOB_SCOUT_BIND_HOST") or None


@app.get("/api/sync/info")
async def api_sync_info(request: Request) -> dict[str, Any]:
    port = request.url.port or 8765
    ips = _detect_lan_ips()
    stats = store.get_stats()
    bind_host = _bind_host()
    return {
        "enabled": phone_sync.enabled,
        # None when the server wasn't started through cli.py and we can't tell.
        "listening_on_lan": None if bind_host is None else not is_loopback_host(bind_host),
        "devices": phone_sync.list_devices(),
        "pairing": phone_sync.pairing_status(),
        "lan_ips": ips,
        "sync_urls": [f"http://{ip}:{port}" for ip in ips],
        "port": port,
        "synced_from_phone": stats.get("synced_from_phone", 0),
        "pipeline_count": len(store.list_desktop_pipeline_jobs_for_phone()),
        "applied_count": len(store.get_applied_keys()),
    }


class SyncEnableRequest(BaseModel):
    enabled: bool


class PhonePairRequest(BaseModel):
    code: str
    device_name: str = ""


@app.post("/api/sync/enable")
async def api_sync_enable(req: SyncEnableRequest) -> dict[str, Any]:
    phone_sync.set_enabled(req.enabled)
    return {"ok": True, "enabled": phone_sync.enabled}


@app.post("/api/sync/pairing/start")
async def api_sync_pairing_start() -> dict[str, Any]:
    try:
        return phone_sync.start_pairing()
    except PairingError as e:
        raise HTTPException(status_code=409, detail=str(e))


@app.get("/api/sync/pairing/qr")
async def api_sync_pairing_qr(request: Request) -> dict[str, Any]:
    """The QR code for the active pairing code, for the phone to scan instead of typing."""
    pairing = phone_sync.pairing_status()
    if not pairing.get("active"):
        raise HTTPException(status_code=404, detail="No pairing code is active. Choose Show QR code first.")
    ips = _detect_lan_ips()
    if not ips:
        raise HTTPException(status_code=409, detail="This computer doesn't seem to be on a network.")
    payload = pairing_qr_payload(pairing["code"], ips, request.url.port or 8765)
    try:
        svg = pairing_qr_svg(payload)
    except QrUnavailable as e:
        raise HTTPException(status_code=503, detail=str(e))
    return {"code": pairing["code"], "payload": payload, "svg": svg}


@app.post("/api/sync/pairing/cancel")
async def api_sync_pairing_cancel() -> dict[str, Any]:
    phone_sync.cancel_pairing()
    return {"ok": True}


@app.delete("/api/sync/devices/{device_id}")
async def api_sync_revoke_device(device_id: str) -> dict[str, Any]:
    if not phone_sync.revoke_device(device_id):
        raise HTTPException(status_code=404, detail="Device not found")
    return {"ok": True, "devices": phone_sync.list_devices()}


@app.post("/api/sync/pair")
async def api_sync_pair(req: PhonePairRequest) -> dict[str, Any]:
    if not phone_sync.enabled:
        raise HTTPException(status_code=403, detail="Phone sync is turned off on Desktop.")
    try:
        return {"ok": True, **phone_sync.complete_pairing(req.code, req.device_name)}
    except PairingError as e:
        raise HTTPException(status_code=401, detail=str(e))


def _require_phone_token(request: Request) -> dict[str, Any]:
    if not phone_sync.enabled:
        raise HTTPException(status_code=403, detail="Phone sync is turned off on Desktop.")
    auth = request.headers.get("authorization", "")
    scheme, _, token = auth.partition(" ")
    device = phone_sync.verify_token(token.strip()) if scheme.lower() == "bearer" else None
    if device is None:
        raise HTTPException(
            status_code=401,
            detail="This phone isn't paired. On your PC open You > Phone sync, choose Show QR code, and scan it with the phone.",
            headers={"WWW-Authenticate": "Bearer"},
        )
    return device


@app.post("/api/sync/phone")
async def api_sync_phone(req: PhoneSyncRequest, request: Request) -> dict[str, Any]:
    _require_phone_token(request)
    if req.profile is not None and req.overwrite_profile:
        profile_mgr.save(req.profile)
    # 1. Merge incoming phone jobs & resolve status priority first so new phone jobs are also checked for availability
    sync_res = store.sync_phone_jobs(req.jobs)
    # 2. Check availability / expiry on active pipeline jobs and recent non-pipeline SEEK jobs
    expiry_res = await orchestrator.check_and_prune_expired_jobs(max_non_pipeline_seek=30)
    # 3. Re-read authoritative status_updates and desktop_jobs after expiry pass
    touched_keys = [
        ((item.get("source") or "seek_nz").strip(), str(item.get("external_id") or "").strip())
        for item in req.jobs
        if item.get("external_id")
    ]
    status_updates = store.list_status_updates_for_phone(touched_keys)
    applied_updates = [
        u for u in status_updates if u["status"] in ("applied", "interview", "no_reply", "rejected")
    ]
    return {
        "ok": True,
        "profile_overwritten": bool(req.profile is not None and req.overwrite_profile),
        "server_profile": profile_mgr.load().model_dump(),
        "upserted": sync_res["upserted"],
        "marked_applied_on_desktop": sync_res["marked_applied_on_desktop"],
        "applied_updates": applied_updates,
        "all_applied_keys": store.get_applied_keys(),
        "status_updates": status_updates,
        "desktop_jobs": store.list_desktop_pipeline_jobs_for_phone(),
        **expiry_res,
    }


# --- Step 3A Endpoints: Playwright Assisted-Apply Copilot & Application Ledger ---


@app.get("/api/copilot/status")
async def api_copilot_status(verify_live: bool = False) -> dict[str, Any]:
    try:
        return await copilot.check_seek_session(verify_live=verify_live)
    except Exception as exc:
        logger.exception("Copilot status check failed")
        raise HTTPException(status_code=500, detail=f"{type(exc).__name__}: {exc}") from exc


@app.post("/api/copilot/login")
async def api_copilot_login() -> dict[str, Any]:
    try:
        return await copilot.open_seek_login_page()
    except Exception as exc:
        logger.exception("Copilot SEEK login failed")
        raise HTTPException(status_code=500, detail=f"{type(exc).__name__}: {exc}") from exc


@app.post("/api/copilot/logout")
async def api_copilot_logout() -> dict[str, Any]:
    try:
        return await copilot.logout_seek()
    except Exception as exc:
        logger.exception("Copilot SEEK logout failed")
        raise HTTPException(status_code=500, detail=f"{type(exc).__name__}: {exc}") from exc


@app.post("/api/jobs/{job_id}/prepare-apply")
async def api_prepare_apply(job_id: int, req: PrepareApplyRequest | None = None) -> dict[str, Any]:
    job = store.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="Job not found")
    if job.get("status") == "blocked":
        raise HTTPException(status_code=403, detail=f"Blocked by employer guardrail: {job.get('blocked_reason')}")

    cfg = config_mgr.load()
    ignore_cd = req.ignore_cooldown if req else False
    recent = store.recent_company_applications(job["company"], cooldown_days=cfg.company_cooldown_days)
    recent_other = [r for r in recent if r["id"] != job_id]
    if recent_other and not ignore_cd:
        return {
            "cooldown_warning": True,
            "recent_applications": recent_other,
            "message": (
                f"You already applied to {job['company']} within the last {cfg.company_cooldown_days} days "
                f"({recent_other[0]['title']}). Confirm override to proceed anyway."
            ),
        }

    pkg = job.get("tailored_package") or {}
    qa_entries = store.list_qa_entries()
    cv_pdf = job.get("cv_pdf_path") or None
    cl_pdf = job.get("cover_letter_pdf_path") or None

    if not cv_pdf:
        # No tailored CV for this job: fall back to the general CV made in You > CV profile.
        general_pdf = tailor_svc.find_general_cv_pdf()
        if general_pdf is not None:
            cv_pdf = str(general_pdf)

    try:
        session = await copilot.prepare_application(
            job=job,
            qa_entries=qa_entries,
            cv_pdf_path=cv_pdf,
            cover_letter_pdf_path=cl_pdf,
            cover_letter_text=pkg.get("cover_letter_body", ""),
            drafted_answers=pkg.get("suggested_screening_answers", {}),
        )
    except Exception as exc:
        logger.exception("Copilot prepare_application failed for job %s", job_id)
        raise HTTPException(status_code=500, detail=f"{type(exc).__name__}: {exc}") from exc
    return {"cooldown_warning": False, "session": session}


@app.post("/api/jobs/{job_id}/mark-applied")
async def api_mark_applied(job_id: int, req: MarkAppliedRequest) -> dict[str, Any]:
    updated = store.mark_applied(
        job_id,
        apply_method=req.apply_method,
        status=req.status.value,
        log_note=req.note,
    )
    if not updated:
        raise HTTPException(status_code=404, detail="Job not found")
    return updated
