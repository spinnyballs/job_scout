"""Tests for Phone Wi-Fi Sync pairing, tokens and LAN restrictions.

Run from desktop/:  python -m pytest tests
"""
from __future__ import annotations

import json

import pytest
from fastapi.testclient import TestClient

from app import main
from app.phone_sync import PAIRING_MAX_ATTEMPTS, PairingError, PhoneSyncAuth, is_loopback_host, read_sync_enabled

LOCAL = ("127.0.0.1", 50000)
LAN = ("192.168.1.23", 50000)


class FakeClock:
    def __init__(self) -> None:
        self.t = 1000.0

    def __call__(self) -> float:
        return self.t


@pytest.fixture
def auth(tmp_path):
    return PhoneSyncAuth(path=tmp_path / "phone_sync.json", clock=FakeClock())


@pytest.fixture
def app_auth(tmp_path, monkeypatch):
    a = PhoneSyncAuth(path=tmp_path / "phone_sync.json")
    monkeypatch.setattr(main, "phone_sync", a)

    async def no_expiry_check(**_kwargs):
        return {}

    monkeypatch.setattr(main.orchestrator, "check_and_prune_expired_jobs", no_expiry_check)
    monkeypatch.setattr(main.profile_mgr, "save", lambda _p: None)
    monkeypatch.setattr(main.store, "sync_phone_jobs", lambda _jobs: {"upserted": 0, "marked_applied_on_desktop": 0})
    return a


def client(addr):
    # The dashboard only answers requests addressed to this computer, so say so like a browser would.
    return TestClient(main.app, base_url="http://127.0.0.1:8765", client=addr)


# --- PhoneSyncAuth ---------------------------------------------------------


def test_disabled_by_default_and_refuses_pairing(auth):
    assert auth.enabled is False
    with pytest.raises(PairingError):
        auth.start_pairing()


def test_pairing_issues_token_once_and_stores_only_hash(auth, tmp_path):
    auth.set_enabled(True)
    code = auth.start_pairing()["code"]
    assert len(code) == 6 and code.isdigit()

    res = auth.complete_pairing(code, "Pixel 8")
    token = res["token"]
    assert len(token) >= 40
    assert auth.verify_token(token)["name"] == "Pixel 8"
    assert auth.verify_token("nope") is None
    assert auth.verify_token("") is None

    # Code is single-use.
    with pytest.raises(PairingError):
        auth.complete_pairing(code, "Other")

    on_disk = (tmp_path / "phone_sync.json").read_text()
    assert token not in on_disk
    assert json.loads(on_disk)["enabled"] is True


def test_code_accepts_spaces_and_dashes(auth):
    auth.set_enabled(True)
    code = auth.start_pairing()["code"]
    spaced = f"{code[:3]} {code[3:]}"
    assert auth.complete_pairing(spaced)["token"]


def test_code_expires(auth):
    auth.set_enabled(True)
    code = auth.start_pairing()["code"]
    auth._clock.t += 301
    with pytest.raises(PairingError):
        auth.complete_pairing(code)
    assert auth.pairing_status() == {"active": False}


def test_code_burns_after_too_many_wrong_guesses(auth):
    auth.set_enabled(True)
    code = auth.start_pairing()["code"]
    wrong = "000000" if code != "000000" else "111111"
    for _ in range(PAIRING_MAX_ATTEMPTS):
        with pytest.raises(PairingError):
            auth.complete_pairing(wrong)
    with pytest.raises(PairingError):
        auth.complete_pairing(code)


def test_revoke_and_disable(auth, tmp_path):
    auth.set_enabled(True)
    token = auth.complete_pairing(auth.start_pairing()["code"])["token"]
    device_id = auth.list_devices()[0]["id"]
    assert "token_sha256" not in auth.list_devices()[0]
    assert auth.revoke_device(device_id) is True
    assert auth.verify_token(token) is None

    auth.start_pairing()
    auth.set_enabled(False)
    assert auth.pairing_status() == {"active": False}
    assert read_sync_enabled(tmp_path / "phone_sync.json") is False


def test_state_survives_reload(tmp_path):
    path = tmp_path / "phone_sync.json"
    a = PhoneSyncAuth(path=path)
    a.set_enabled(True)
    token = a.complete_pairing(a.start_pairing()["code"], "Phone")["token"]
    b = PhoneSyncAuth(path=path)
    assert b.enabled is True
    assert b.verify_token(token) is not None


def test_read_sync_enabled_handles_missing_and_bad_files(tmp_path):
    assert read_sync_enabled(tmp_path / "missing.json") is False
    bad = tmp_path / "bad.json"
    bad.write_text("{not json")
    assert read_sync_enabled(bad) is False


@pytest.mark.parametrize(
    "host,expected",
    [("127.0.0.1", True), ("::1", True), ("localhost", True), ("192.168.1.5", False), ("0.0.0.0", False), (None, False), ("testclient", False)],
)
def test_is_loopback_host(host, expected):
    assert is_loopback_host(host) is expected


# --- HTTP layer ------------------------------------------------------------


def test_lan_clients_cannot_reach_dashboard_or_settings(app_auth):
    lan = client(LAN)
    for path in ("/", "/api/profile", "/api/llm/settings", "/api/config", "/api/sync/info"):
        assert lan.get(path).status_code == 403, path
    assert lan.post("/api/sync/enable", json={"enabled": True}).status_code == 403
    assert lan.post("/api/sync/pairing/start").status_code == 403
    assert app_auth.enabled is False


def test_full_pairing_and_sync_flow_over_lan(app_auth):
    local, lan = client(LOCAL), client(LAN)

    # Off: phone can't pair or sync.
    assert lan.post("/api/sync/pair", json={"code": "123456"}).status_code == 403
    assert lan.post("/api/sync/phone", json={"jobs": []}).status_code == 403

    assert local.post("/api/sync/enable", json={"enabled": True}).json()["enabled"] is True
    code = local.post("/api/sync/pairing/start").json()["code"]
    info = local.get("/api/sync/info").json()
    assert info["enabled"] is True and info["pairing"]["active"] is True

    # No token / wrong token.
    r = lan.post("/api/sync/phone", json={"jobs": []})
    assert r.status_code == 401
    assert lan.post("/api/sync/phone", json={"jobs": []}, headers={"Authorization": "Bearer wrong"}).status_code == 401

    # Wrong code, then right code.
    assert lan.post("/api/sync/pair", json={"code": "999999" if code != "999999" else "888888"}).status_code == 401
    paired = lan.post("/api/sync/pair", json={"code": code, "device_name": "Pixel"}).json()
    token = paired["token"]

    r = lan.post("/api/sync/phone", json={"jobs": []}, headers={"Authorization": f"Bearer {token}"})
    assert r.status_code == 200, r.text
    assert r.json()["ok"] is True

    devices = local.get("/api/sync/info").json()["devices"]
    assert [d["name"] for d in devices] == ["Pixel"]
    assert devices[0]["last_seen_at"]

    # Revoke.
    assert local.delete(f"/api/sync/devices/{devices[0]['id']}").status_code == 200
    assert lan.post("/api/sync/phone", json={"jobs": []}, headers={"Authorization": f"Bearer {token}"}).status_code == 401


def test_turning_sync_off_blocks_paired_phone(app_auth):
    local, lan = client(LOCAL), client(LAN)
    local.post("/api/sync/enable", json={"enabled": True})
    code = local.post("/api/sync/pairing/start").json()["code"]
    token = lan.post("/api/sync/pair", json={"code": code}).json()["token"]
    local.post("/api/sync/enable", json={"enabled": False})
    r = lan.post("/api/sync/phone", json={"jobs": []}, headers={"Authorization": f"Bearer {token}"})
    assert r.status_code == 403


def test_local_sync_also_needs_token(app_auth):
    # The Android emulator reaches the host through 10.0.2.2, which arrives as loopback.
    local = client(LOCAL)
    local.post("/api/sync/enable", json={"enabled": True})
    assert local.post("/api/sync/phone", json={"jobs": []}).status_code == 401
