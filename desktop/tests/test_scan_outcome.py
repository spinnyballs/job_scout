"""A scan that SEEK refuses must be reported as a failure, not as "0 new".

Run from desktop/:  python -m pytest tests
"""
from __future__ import annotations

import asyncio

import httpx

from app import scanner
from app.models import ScannerConfig, SearchQueryConfig
from app.sources.seek import SeekNZAdapter
from app.storage import JobStore


class FakeConfig:
    def __init__(self, count: int) -> None:
        self.cfg = ScannerConfig(
            request_delay_ms=0,
            queries=[SearchQueryConfig(name=f"q{i}", keywords="x", max_pages=1) for i in range(count)],
        )

    def load(self) -> ScannerConfig:
        return self.cfg


def run(tmp_path, monkeypatch, status: int, queries: int = 3):
    calls: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(str(request.url))
        return httpx.Response(status, json={"data": [], "totalCount": 0})

    def adapter(*_a, **_k):
        a = SeekNZAdapter(request_delay_ms=0)
        a._client = httpx.AsyncClient(transport=httpx.MockTransport(handler))
        return a

    monkeypatch.setattr(scanner, "get_adapter", adapter)
    orch = scanner.ScannerOrchestrator(JobStore(tmp_path / "jobs.db"), FakeConfig(queries))
    asyncio.run(orch.run_scan())
    return orch.state, calls


def test_blocked_scan_is_an_error_and_stops_asking(tmp_path, monkeypatch):
    state, calls = run(tmp_path, monkeypatch, 403)
    assert state.stage == "error"
    assert "SEEK is blocking" in state.message
    assert len(calls) == 1


def test_every_search_failing_is_an_error(tmp_path, monkeypatch):
    state, calls = run(tmp_path, monkeypatch, 500)
    assert state.stage == "error"
    assert "500" in state.message
    assert len(calls) == 3


def test_genuinely_empty_scan_is_done(tmp_path, monkeypatch):
    state, _ = run(tmp_path, monkeypatch, 200)
    assert state.stage == "done"
    assert "0 new" in state.message


def test_outcome_of_the_last_scan_is_kept_for_the_inbox(tmp_path):
    from datetime import datetime, timezone

    from app.models import ScanRunSummary

    store = JobStore(tmp_path / "jobs.db")
    run_id = store.create_scan_run("seek_nz")
    summary = ScanRunSummary(run_id=run_id, started_at=datetime.now(timezone.utc), source="seek_nz")
    store.finish_scan_run(summary, outcome_stage="error", outcome_message="SEEK is blocking this app's searches.")
    last = store.get_stats()["last_run"]
    assert last["outcome_stage"] == "error" and "blocking" in last["outcome_message"]
