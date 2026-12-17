"""Tests for the pairing QR code the dashboard shows for the phone to scan.

Run from desktop/:  python -m pytest tests
"""
from __future__ import annotations

from urllib.parse import parse_qs, urlsplit

import pytest
from fastapi.testclient import TestClient

from app import main
from app.pairing_qr import pairing_qr_payload, pairing_qr_svg
from app.phone_sync import PhoneSyncAuth

LOCAL = ("127.0.0.1", 50000)
LAN = ("192.168.1.23", 50000)


@pytest.fixture
def app_auth(tmp_path, monkeypatch):
    a = PhoneSyncAuth(path=tmp_path / "phone_sync.json")
    monkeypatch.setattr(main, "phone_sync", a)
    monkeypatch.setattr(main, "_detect_lan_ips", lambda: ["192.168.1.50", "10.0.0.2"])
    return a


def client(addr):
    return TestClient(main.app, base_url="http://127.0.0.1:8765", client=addr)


def test_payload_lists_every_address_and_the_code():
    payload = pairing_qr_payload("012345", ["192.168.1.50", " 10.0.0.2 ", ""], 8765)
    assert payload == "jobscout://pair?v=1&code=012345&port=8765&hosts=192.168.1.50,10.0.0.2"
    parts = urlsplit(payload)
    assert (parts.scheme, parts.netloc) == ("jobscout", "pair")
    query = parse_qs(parts.query)
    assert query["code"] == ["012345"]  # the leading zero survives
    assert query["hosts"] == ["192.168.1.50,10.0.0.2"]


def test_svg_is_dark_on_light_with_a_viewbox():
    svg = pairing_qr_svg(pairing_qr_payload("123456", ["192.168.1.50"], 8765))
    assert svg.startswith("<svg")
    assert "viewBox" in svg and 'fill="#fff"' in svg and 'stroke="#000"' in svg
    assert "123456" not in svg  # the code is only in the drawing, not readable text


def test_qr_needs_an_active_pairing_code(app_auth):
    app_auth.set_enabled(True)
    c = client(LOCAL)
    assert c.get("/api/sync/pairing/qr").status_code == 404

    code = c.post("/api/sync/pairing/start").json()["code"]
    res = c.get("/api/sync/pairing/qr")
    assert res.status_code == 200
    body = res.json()
    assert body["code"] == code
    assert body["payload"] == f"jobscout://pair?v=1&code={code}&port=8765&hosts=192.168.1.50,10.0.0.2"
    assert body["svg"].startswith("<svg")

    # Once the phone has used the code, the QR code goes away with it.
    assert client(LAN).post("/api/sync/pair", json={"code": code, "device_name": "Pixel"}).status_code == 200
    assert c.get("/api/sync/pairing/qr").status_code == 404


def test_qr_is_not_served_to_the_lan(app_auth):
    app_auth.set_enabled(True)
    client(LOCAL).post("/api/sync/pairing/start")
    assert client(LAN).get("/api/sync/pairing/qr").status_code == 403


def test_qr_without_a_network_says_so(app_auth, monkeypatch):
    monkeypatch.setattr(main, "_detect_lan_ips", lambda: [])
    app_auth.set_enabled(True)
    client(LOCAL).post("/api/sync/pairing/start")
    res = client(LOCAL).get("/api/sync/pairing/qr")
    assert res.status_code == 409
    assert "network" in res.json()["detail"]
