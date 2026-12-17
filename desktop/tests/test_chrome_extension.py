"""The Chrome extension (chrome-extension/) may send the SEEK ad open in Chrome, and nothing more.
Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

import base64
import hashlib
import json
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app import main
from app.config import ConfigManager
from app.models import NormalizedJob
from app.profile import build_default_candidate_profile
from app.scanner import ScannerOrchestrator
from app.scoring import score_job
from app.security import EXTENSION_ORIGIN, EXTENSION_PATHS, may_use_dashboard
from app.storage import JobStore

MANIFEST = Path(__file__).resolve().parents[2] / "chrome-extension" / "manifest.json"
HERE = "http://127.0.0.1:8765"
FROM_EXTENSION = {"Origin": EXTENSION_ORIGIN}

AD_HTML = (
    "<p>We build test gear for hospitals.</p>"
    "<h3>What you'll do</h3><ul><li>Calibrate and repair instruments</li><li>Write test reports</li></ul>"
    "<p>Apply with your CV.</p><script>alert(1)</script>"
)


def page(**changes):
    """A job as the extension reads it from a SEEK page."""
    job = {
        "url": "https://www.seek.co.nz/job/81234567?type=standard&ref=search-standalone",
        "title": "  Electronics Technician ",
        "company": "Kiwi Instruments",
        "location": "Penrose, Auckland (Hybrid)",
        "work_type": "Full time",
        "salary_label": "$70,000 – $80,000 per year",
        "classifications": ["Electrical/Electronic Engineering (Engineering)"],
        "description_html": AD_HTML,
        "description_text": "We build test gear for hospitals. Calibrate and repair instruments.",
    }
    job.update(changes)
    return job


def extension_id_from_key(key_b64: str) -> str:
    """How Chrome turns a manifest "key" into the extension's id."""
    digest = hashlib.sha256(base64.b64decode(key_b64)).hexdigest()[:32]
    return "".join(chr(ord("a") + int(c, 16)) for c in digest)


def test_the_pinned_id_matches_the_extension_manifest():
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    assert EXTENSION_ORIGIN == f"chrome-extension://{extension_id_from_key(manifest['key'])}"


def test_the_extension_asks_for_no_standing_access_to_websites():
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    assert set(manifest["permissions"]) == {"activeTab", "scripting"}
    assert set(manifest["host_permissions"]) == {"http://127.0.0.1/*", "http://localhost/*"}
    assert "content_scripts" not in manifest


@pytest.mark.parametrize(
    "host, origin, path, allowed",
    [
        ("127.0.0.1:8765", EXTENSION_ORIGIN, "/api/jobs/from-browser", True),
        ("localhost:8765", EXTENSION_ORIGIN, "/api/jobs/from-browser", True),
        ("127.0.0.1:8765", EXTENSION_ORIGIN, "/api/profile", False),  # only sending a job
        ("127.0.0.1:8765", EXTENSION_ORIGIN, "/api/llm/settings", False),
        ("127.0.0.1:8765", "chrome-extension://abcdefghijklmnopabcdefghijklmnop", "/api/jobs/from-browser", False),
        ("127.0.0.1:8765", "https://nz.seek.com", "/api/jobs/from-browser", False),  # SEEK's own page
        ("evil.example:8765", EXTENSION_ORIGIN, "/api/jobs/from-browser", False),
        ("127.0.0.1:8765", None, "/api/jobs/from-browser", True),  # the dashboard itself, or a script on this PC
    ],
)
def test_who_may_send_a_job(host, origin, path, allowed):
    assert may_use_dashboard(host, origin, path) is allowed


def test_the_extension_may_call_one_address_only():
    assert EXTENSION_PATHS == {"/api/jobs/from-browser"}
    client = TestClient(main.app, base_url=HERE, client=("127.0.0.1", 50000))
    assert client.get("/api/sources", headers=FROM_EXTENSION).status_code == 403
    assert client.get("/api/profile", headers=FROM_EXTENSION).status_code == 403


@pytest.fixture
def desk(tmp_path, monkeypatch):
    store = JobStore(tmp_path / "jobs.db")
    config_mgr = ConfigManager(tmp_path / "config.json")
    monkeypatch.setattr(main, "store", store)
    monkeypatch.setattr(main, "config_mgr", config_mgr)
    monkeypatch.setattr(main, "orchestrator", ScannerOrchestrator(store=store, config_mgr=config_mgr))
    client = TestClient(main.app, base_url=HERE, client=("127.0.0.1", 50000))
    return client, store, config_mgr


def send(client, **changes):
    return client.post("/api/jobs/from-browser", json=page(**changes), headers=FROM_EXTENSION)


def test_a_new_job_is_saved_without_asking_seek(desk, monkeypatch):
    client, store, _ = desk

    def no_network(*_a, **_k):
        raise AssertionError("must not call SEEK")

    monkeypatch.setattr("app.scanner.get_adapter", no_network)
    res = send(client)
    assert res.status_code == 200, res.text
    body = res.json()
    assert body["created"] is True
    assert body["job"]["status"] == "shortlisted"
    assert body["open_path"] == f"/#pipeline/job/{body['job']['id']}"

    job = store.get_job(body["job"]["id"])
    assert job["source"] == "seek_nz" and job["external_id"] == "81234567"
    assert job["url"] == "https://nz.seek.com/job/81234567"
    assert job["title"] == "Electronics Technician"
    assert job["location"] == "Penrose, Auckland"
    assert job["work_arrangement"] == "Hybrid"
    assert (job["salary_est_min"], job["salary_est_max"]) == (70000, 80000)
    assert "Manual Link" in job["matched_queries"]
    assert "<script" not in job["description_html"]
    assert "• Calibrate and repair instruments" in job["description_text"]


def test_sending_a_scanned_job_again_updates_it_and_keeps_the_rest(desk):
    client, store, config_mgr = desk
    scanned = NormalizedJob(
        source="seek_au",
        external_id="81234567",
        url="https://www.seek.com.au/job/81234567",
        title="Electronics Technician",
        company="Kiwi Instruments",
        location="Sydney NSW",
        bullet_points=["Great team"],
        salary_est_min=90000,
        salary_est_max=95000,
        matched_queries=["Electronics"],
    )
    row_id, _ = store.upsert_job(scanned, score_job(scanned, config_mgr.load()))
    store.update_job_triage(row_id, status="applied")

    res = send(client, url="https://www.seek.com.au/electronics-jobs?jobId=81234567", salary_label="", location="")
    assert res.status_code == 200, res.text
    assert res.json()["created"] is False
    job = store.get_job(row_id)
    assert job["status"] == "applied"  # where the user had put it
    assert job["location"] == "Sydney NSW"
    assert job["bullet_points"] == ["Great team"]
    assert (job["salary_est_min"], job["salary_est_max"]) == (90000, 95000)
    assert set(job["matched_queries"]) == {"Electronics", "Manual Link"}
    assert "Calibrate and repair" in job["description_text"]


@pytest.mark.parametrize(
    "changes, message",
    [
        ({"url": "https://www.linkedin.com/jobs/view/81234567"}, "isn't on SEEK"),
        ({"url": "https://nz.seek.com/jobs?keywords=technician"}, "job number"),
        ({"title": "  "}, "job title"),
        ({"description_html": "", "description_text": "Short."}, "job description"),
    ],
)
def test_pages_that_are_not_a_seek_ad_are_refused(desk, changes, message):
    client, store, _ = desk
    res = send(client, **changes)
    assert res.status_code == 400
    assert message in res.json()["detail"]
    assert store.get_stats()["total"] == 0


def test_a_blocked_employer_stays_in_the_inbox(desk):
    client, _, config_mgr = desk
    cfg = config_mgr.load()
    cfg.blocked_companies = ["Kiwi Instruments"]
    config_mgr.save(cfg)
    body = send(client, tailor=True).json()
    assert body["job"]["status"] == "blocked"
    assert body["open_path"].startswith("/#inbox/job/")
    assert body["tailor_queued"] is False and "blocked" in body["tailor_error"]


def test_tailoring_waits_for_a_name_and_an_ai_provider(desk, monkeypatch, profile):
    client, _, _ = desk
    monkeypatch.setattr(main.profile_mgr, "load", build_default_candidate_profile)
    body = send(client, tailor=True).json()
    assert body["job"]["status"] == "shortlisted"  # still saved
    assert body["tailor_queued"] is False and body["tailor_error"]

    queued: list[list[int]] = []

    def enqueue(ids, extra_angle=""):
        queued.append(ids)
        return {"active_ids": [], "queued_ids": ids, "added": len(ids)}

    monkeypatch.setattr(main.profile_mgr, "load", lambda: profile)
    monkeypatch.setattr(main, "get_llm_provider", lambda *_a, **_k: object())
    monkeypatch.setattr(main.tailor_queue, "enqueue", enqueue)
    body = send(client, tailor=True).json()
    assert body["tailor_queued"] is True and body["tailor_error"] is None
    assert queued == [[body["job"]["id"]]]
