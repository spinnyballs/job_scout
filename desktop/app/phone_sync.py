"""Pairing and token checks for Phone Wi-Fi Sync.

Flow:
  1. The user turns phone sync on in the dashboard. Job Scout then listens on the LAN
     after its next start (it binds to 127.0.0.1 while sync is off).
  2. The dashboard asks for a short-lived 6-digit pairing code and shows it.
  3. The phone sends that code once to ``POST /api/sync/pair`` and gets back a long random
     device token, which it stores and sends as ``Authorization: Bearer <token>`` on every sync.

Only a SHA-256 hash of each device token is stored on disk, so reading the state file
does not give you a working token. Pairing codes live in memory only.
"""
from __future__ import annotations

import hashlib
import hmac
import ipaddress
import json
import os
import secrets
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

DEFAULT_STATE_PATH = Path(__file__).resolve().parent.parent / "data" / "phone_sync.json"

PAIRING_CODE_TTL_SECONDS = 300
PAIRING_MAX_ATTEMPTS = 5
MAX_DEVICE_NAME_LEN = 60


class PairingError(Exception):
    """Raised when a pairing code is missing, wrong, expired or used up."""


def _now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def _hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def is_loopback_host(host: str | None) -> bool:
    """True when ``host`` (a client address or bind address) is this machine only."""
    if not host:
        return False
    if host == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


def read_sync_enabled(path: Path = DEFAULT_STATE_PATH) -> bool:
    """Cheap read used by the CLI to choose the bind address before the app is imported."""
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return False
    return bool(isinstance(data, dict) and data.get("enabled"))


class PhoneSyncAuth:
    def __init__(self, path: Path = DEFAULT_STATE_PATH, clock=time.monotonic) -> None:
        self._path = path
        self._clock = clock
        self._lock = threading.Lock()
        self._state = self._load()
        self._code: str | None = None
        self._code_expires_at: float = 0.0
        self._attempts_left: int = 0

    # --- persistence -------------------------------------------------------

    def _load(self) -> dict[str, Any]:
        try:
            data = json.loads(self._path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            data = {}
        if not isinstance(data, dict):
            data = {}
        devices = data.get("devices")
        return {
            "enabled": bool(data.get("enabled", False)),
            "devices": [d for d in devices if isinstance(d, dict) and d.get("token_sha256")]
            if isinstance(devices, list)
            else [],
        }

    def _save(self) -> None:
        self._path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self._path.with_suffix(".tmp")
        tmp.write_text(json.dumps(self._state, indent=2), encoding="utf-8")
        try:
            os.chmod(tmp, 0o600)
        except OSError:
            pass
        os.replace(tmp, self._path)

    # --- enable / disable --------------------------------------------------

    @property
    def enabled(self) -> bool:
        return self._state["enabled"]

    def set_enabled(self, enabled: bool) -> None:
        with self._lock:
            self._state["enabled"] = bool(enabled)
            if not enabled:
                self._clear_code()
            self._save()

    # --- pairing codes -----------------------------------------------------

    def _clear_code(self) -> None:
        self._code = None
        self._code_expires_at = 0.0
        self._attempts_left = 0

    def _active_code(self) -> str | None:
        if self._code and self._clock() < self._code_expires_at and self._attempts_left > 0:
            return self._code
        self._clear_code()
        return None

    def start_pairing(self) -> dict[str, Any]:
        with self._lock:
            if not self._state["enabled"]:
                raise PairingError("Phone sync is turned off.")
            self._code = f"{secrets.randbelow(1_000_000):06d}"
            self._code_expires_at = self._clock() + PAIRING_CODE_TTL_SECONDS
            self._attempts_left = PAIRING_MAX_ATTEMPTS
            return {"code": self._code, "expires_in": PAIRING_CODE_TTL_SECONDS}

    def cancel_pairing(self) -> None:
        with self._lock:
            self._clear_code()

    def pairing_status(self) -> dict[str, Any]:
        with self._lock:
            code = self._active_code()
            if not code:
                return {"active": False}
            return {
                "active": True,
                "code": code,
                "expires_in": max(0, int(self._code_expires_at - self._clock())),
            }

    def complete_pairing(self, code: str, device_name: str = "") -> dict[str, Any]:
        """Swap a valid pairing code for a new device token. The code works once."""
        with self._lock:
            if not self._state["enabled"]:
                raise PairingError("Phone sync is turned off on Desktop.")
            active = self._active_code()
            if not active:
                raise PairingError("No pairing code is active. On your PC open You > Phone sync and choose Show QR code.")
            cleaned = "".join(ch for ch in str(code or "") if ch.isdigit())
            if not hmac.compare_digest(cleaned.encode(), active.encode()):
                self._attempts_left -= 1
                if self._attempts_left <= 0:
                    self._clear_code()
                    raise PairingError("Too many wrong codes. On your PC choose Show QR code again.")
                raise PairingError("Wrong pairing code.")

            self._clear_code()
            token = secrets.token_urlsafe(32)
            name = (device_name or "").strip()[:MAX_DEVICE_NAME_LEN] or "Android phone"
            device = {
                "id": secrets.token_hex(6),
                "name": name,
                "token_sha256": _hash_token(token),
                "paired_at": _now_iso(),
                "last_seen_at": None,
            }
            self._state["devices"].append(device)
            self._save()
            return {"token": token, "device_id": device["id"], "device_name": name}

    # --- tokens ------------------------------------------------------------

    def verify_token(self, token: str | None) -> dict[str, Any] | None:
        if not token:
            return None
        digest = _hash_token(token)
        with self._lock:
            match = None
            for device in self._state["devices"]:
                if hmac.compare_digest(device["token_sha256"], digest):
                    match = device
            if match is None:
                return None
            match["last_seen_at"] = _now_iso()
            self._save()
            return {k: v for k, v in match.items() if k != "token_sha256"}

    def list_devices(self) -> list[dict[str, Any]]:
        with self._lock:
            return [{k: v for k, v in d.items() if k != "token_sha256"} for d in self._state["devices"]]

    def revoke_device(self, device_id: str) -> bool:
        with self._lock:
            before = len(self._state["devices"])
            self._state["devices"] = [d for d in self._state["devices"] if d.get("id") != device_id]
            changed = len(self._state["devices"]) != before
            if changed:
                self._save()
            return changed
