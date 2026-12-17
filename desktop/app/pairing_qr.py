"""The QR code the dashboard shows while a phone pairs.

The phone app scans it (You > Desktop sync > Scan QR code) instead of having the address and
the 6-digit code typed in. It holds a ``jobscout://pair`` link, for example:

    jobscout://pair?v=1&code=123456&port=8765&hosts=192.168.1.50,10.0.0.2

``hosts`` lists every address this computer has on the local network, best guess first. The
phone tries each in turn and keeps the first one that answers. The phone side reads this in
``android/app/src/main/java/com/jobscout/android/network/PairingQr.kt``; change both together.
"""
from __future__ import annotations

import io
from urllib.parse import quote

PAIRING_QR_PREFIX = "jobscout://pair"
PAIRING_QR_VERSION = 1


class QrUnavailable(Exception):
    """Raised when the QR library isn't installed (Job Scout wasn't started through its launcher)."""


def pairing_qr_payload(code: str, hosts: list[str], port: int) -> str:
    host_list = ",".join(h.strip() for h in hosts if h and h.strip())
    return (
        f"{PAIRING_QR_PREFIX}?v={PAIRING_QR_VERSION}"
        f"&code={quote(str(code), safe='')}"
        f"&port={int(port)}"
        f"&hosts={quote(host_list, safe=',.:')}"
    )


def pairing_qr_svg(payload: str) -> str:
    """The QR code as an SVG drawing: black on white with the quiet border scanners need."""
    try:
        import segno
    except ImportError as exc:  # pragma: no cover - only without the launcher's packages
        raise QrUnavailable(
            "The QR code needs the 'segno' package. Close Job Scout and start it again to install it."
        ) from exc
    qr = segno.make(payload, error="m", micro=False)
    out = io.BytesIO()
    qr.save(
        out,
        kind="svg",
        border=4,
        xmldecl=False,
        omitsize=True,  # viewBox only, so the page sets the size
        dark="#000",
        light="#fff",
        title="QR code for pairing your phone",
    )
    return out.getvalue().decode("utf-8")
