"""Only the dashboard page on this computer may use the dashboard. Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

import pytest
from fastapi.testclient import TestClient

from app import main
from app.profile import SecretsManager
from app.security import is_dashboard_request

LOCAL = ("127.0.0.1", 50000)
HERE = "http://127.0.0.1:8765"


@pytest.mark.parametrize(
    "host, origin, allowed",
    [
        ("127.0.0.1:8765", None, True),
        ("localhost:8765", "http://localhost:8765", True),
        ("[::1]:8765", "http://[::1]:8765", True),
        ("127.0.0.1:8765", "https://evil.example", False),  # another website's page
        ("127.0.0.1:8765", "null", False),  # a sandboxed page or local file
        ("evil.example:8765", None, False),  # a domain pointed at this computer
        ("127.0.0.1.evil.example", None, False),
        (None, None, False),
    ],
)
def test_who_counts_as_the_dashboard(host, origin, allowed):
    assert is_dashboard_request(host, origin) is allowed


def test_other_websites_cannot_call_the_dashboard():
    here = TestClient(main.app, base_url=HERE, client=LOCAL)
    assert here.get("/api/sources").status_code == 200
    assert here.get("/api/sources", headers={"Origin": HERE}).status_code == 200
    assert here.get("/api/sources", headers={"Origin": "https://evil.example"}).status_code == 403
    rebound = TestClient(main.app, base_url="http://evil.example:8765", client=LOCAL)
    assert rebound.get("/api/sources").status_code == 403


class FakeProtector:
    PREFIX = "fake:"

    def protect(self, value: str) -> str:
        return self.PREFIX + value[::-1]

    def unprotect(self, sealed: str) -> str:
        return sealed[len(self.PREFIX):][::-1]


def test_keys_are_sealed_on_disk_and_old_plain_keys_are_upgraded(tmp_path):
    path = tmp_path / "secrets.json"
    path.write_text('{"GEMINI_API_KEY": "plain-old-key-1234"}', encoding="utf-8")
    mgr = SecretsManager(path, protector=FakeProtector())
    assert mgr.encrypts is True
    assert mgr.get_key("GEMINI_API_KEY") == "plain-old-key-1234"
    assert "plain-old-key-1234" not in path.read_text(encoding="utf-8")  # upgraded on first read

    mgr.set_keys({"DEEPSEEK_API_KEY": "another-key-5678"})
    on_disk = path.read_text(encoding="utf-8")
    assert "another-key-5678" not in on_disk
    assert mgr.get_key("DEEPSEEK_API_KEY") == "another-key-5678"
    assert mgr.status(["DEEPSEEK_API_KEY"])["DEEPSEEK_API_KEY"]["masked"] == "...5678"


def test_without_a_protector_keys_still_work(tmp_path):
    mgr = SecretsManager(tmp_path / "secrets.json", protector=None)
    mgr.set_keys({"GEMINI_API_KEY": "key-abcdef"})
    assert mgr.encrypts is False
    assert mgr.get_key("GEMINI_API_KEY") == "key-abcdef"
