"""CLI entry point for running scans or launching the local web dashboard."""
from __future__ import annotations

import argparse
import asyncio
import os
import socket
import webbrowser
from threading import Timer

import uvicorn

from app.config import ConfigManager
from app.phone_sync import is_loopback_host, read_sync_enabled
from app.scanner import ScannerOrchestrator
from app.storage import JobStore


async def _run_cli_scan(source: str | None, probes: int) -> None:
    store = JobStore()
    cfg = ConfigManager()
    orch = ScannerOrchestrator(store=store, config_mgr=cfg)
    print("Starting scan...")
    summary = await orch.run_scan(source_id=source, max_auto_salary_probes=probes)
    if orch.state.stage == "error":
        print(orch.state.message)
    print(
        f"Done! Scanned {summary.total_fetched} listings across {summary.queries_run} queries -> "
        f"{summary.new_jobs} new, {summary.updated_jobs} updated, {summary.blocked_jobs} blocked, "
        f"{summary.details_fetched} full JDs archived, {summary.salaries_probed} hidden salaries estimated."
    )
    if summary.errors:
        print("Warnings/Errors:")
        for err in summary.errors:
            print(f"  - {err}")

    top = store.list_jobs(min_score=45, limit=10)
    if top:
        print("\nTop Matches:")
        for j in top:
            sal = j["salary_label"] or (
                f"~${j['salary_est_min']//1000}k-${j['salary_est_max']//1000}k"
                if j.get("salary_est_min")
                else "unprobed"
            )
            print(f"  [{j['score']:>3}] {j['title']} @ {j['company']} ({j['location']}) | {sal}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Job Scout — Multi-board job scanner & dashboard")
    sub = parser.add_subparsers(dest="cmd")

    serve_p = sub.add_parser("serve", help="Start the local web dashboard")
    serve_p.add_argument(
        "--host",
        default=None,
        help="Bind address. Default: 127.0.0.1, or 0.0.0.0 when Phone Sync is turned on in the dashboard.",
    )
    serve_p.add_argument("--port", type=int, default=8765)
    serve_p.add_argument("--open", action="store_true", help="Open dashboard directly inside the copilot browser")
    serve_p.add_argument("--system-browser", action="store_true", help="Open in default OS browser instead of unified copilot browser")

    scan_p = sub.add_parser("scan", help="Run a headless scan into SQLite")
    scan_p.add_argument("--source", default=None, help="Board ID (e.g., seek_nz, seek_au)")
    scan_p.add_argument("--probes", type=int, default=6, help="Max top jobs to auto-probe hidden salary")

    args = parser.parse_args()
    cmd = args.cmd or "serve"

    if cmd == "scan":
        asyncio.run(_run_cli_scan(args.source, args.probes))
    else:
        sync_enabled = read_sync_enabled()
        host = getattr(args, "host", None) or ("0.0.0.0" if sync_enabled else "127.0.0.1")
        port = getattr(args, "port", 8765)
        check_host = "127.0.0.1" if host in ("0.0.0.0", "::") else host
        url = f"http://{check_host}:{port}"
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.settimeout(0.5)
            if sock.connect_ex((check_host, port)) == 0:
                print(
                    f"\n[i] Job Scout is already running on {url}.\n"
                    f"    Opening dashboard in your browser..."
                )
                if getattr(args, "open", False):
                    webbrowser.open(url)
                return
        if getattr(args, "open", False):
            if getattr(args, "system_browser", False):
                Timer(1.0, lambda: webbrowser.open(url)).start()
            else:
                os.environ["JOB_SCOUT_OPEN_COPILOT_BROWSER"] = "1"
                os.environ["JOB_SCOUT_URL"] = url
        os.environ["JOB_SCOUT_BIND_HOST"] = host
        if not is_loopback_host(host):
            print(f"Dashboard running at {url} (listening on {host}:{port}; paired phones can sync over Wi-Fi)")
        else:
            print(f"Dashboard running at {url} (this computer only; turn on Phone Sync in the dashboard to sync over Wi-Fi)")
        uvicorn.run("app.main:app", host=host, port=port, reload=False)


if __name__ == "__main__":
    main()
