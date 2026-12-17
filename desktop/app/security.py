"""Checks that a request to the dashboard really comes from the dashboard page on this computer.

The dashboard has no login: it trusts whoever can reach it. Listening on 127.0.0.1 keeps
other computers out, but not other websites open in the same browser, which can still send
requests to http://127.0.0.1:8765. Two headers that a web page cannot forge stop that:

- ``Origin`` names the site whose page sent the request. Another site's page shows its own name.
- ``Host`` names the address the browser thinks it is talking to. A site that points its own
  domain at 127.0.0.1 (DNS rebinding) shows that domain, not this computer.

One more sender is let in, for one thing only: the Job Scout Chrome extension
(``chrome-extension/`` in this repository) may send the SEEK job ad open in Chrome. Chrome
stamps its requests with ``Origin: chrome-extension://<its id>``, which no web page can send.
The id is pinned by the ``key`` in the extension's manifest, so it is the same on every PC.
"""
from __future__ import annotations

from urllib.parse import urlsplit

from .phone_sync import is_loopback_host

# The id Chrome gives the extension in chrome-extension/, fixed by the "key" in its manifest.json.
# tests/test_chrome_extension.py checks that the two still agree.
EXTENSION_ID = "komoaimjgilkapehlbkblcclcbfmhhhl"
EXTENSION_ORIGIN = f"chrome-extension://{EXTENSION_ID}"

# The only addresses the extension may call. Everything else stays dashboard-only.
EXTENSION_PATHS = frozenset({"/api/jobs/from-browser"})


def _hostname(host_header: str) -> str:
    """The name part of a Host header value: 'localhost:8765' -> 'localhost', '[::1]:8765' -> '::1'."""
    try:
        return (urlsplit(f"//{host_header.strip()}").hostname or "").lower()
    except ValueError:
        return ""


def is_this_computer(host_header: str | None) -> bool:
    return bool(host_header) and is_loopback_host(_hostname(host_header or ""))


def is_dashboard_request(host_header: str | None, origin_header: str | None) -> bool:
    """True when the request was addressed to this computer and, if a page sent it, by the dashboard's own page."""
    if not is_this_computer(host_header):
        return False
    if origin_header is None:
        # Typed addresses, same-site page loads and command-line tools send no Origin.
        return True
    try:
        origin = urlsplit(origin_header.strip())
    except ValueError:
        return False
    return origin.scheme in ("http", "https") and is_loopback_host((origin.hostname or "").lower())


def is_extension_request(host_header: str | None, origin_header: str | None, path: str) -> bool:
    """True when the Job Scout extension sent the request, to this computer, to one of the addresses it may use."""
    return (
        is_this_computer(host_header)
        and (origin_header or "").strip() == EXTENSION_ORIGIN
        and path in EXTENSION_PATHS
    )


def may_use_dashboard(host_header: str | None, origin_header: str | None, path: str) -> bool:
    """The dashboard page may call anything; the extension may only send a job."""
    return is_dashboard_request(host_header, origin_header) or is_extension_request(host_header, origin_header, path)
