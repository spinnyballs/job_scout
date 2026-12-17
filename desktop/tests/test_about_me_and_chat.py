"""About me notes and the per-job chat. Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

import pytest
from fastapi.testclient import TestClient

from app import main, tailor
from app.draft_chat import DraftChatReply, DraftChatStore, build_prompt
from app.models import NormalizedJob, ScoreBreakdown
from app.profile import AboutMe
from app.storage import JobStore
from app.tailor import ApplicationTailorService, general_cv_payload



def make_job(store, title="Test Technician", company="Acme Test Co") -> dict:
    """Save one job in `store` and return it."""
    job = NormalizedJob(
        source="manual",
        external_id=f"{company}-{title}",
        url="",
        title=title,
        company=company,
        location="Auckland",
        description_text="Calibration and fault finding on electronic test gear.",
    )
    job_id, _ = store.upsert_job(job, ScoreBreakdown(score=60))
    return store.get_job(job_id)


def test_notes_are_added_once_and_capped():
    text = AboutMe.add("", "I prefer hands-on work.")
    assert AboutMe.note_count(text) == 1
    assert AboutMe.add(text, "i prefer hands-on work") == text  # same note, different case
    full = "x" * AboutMe.MAX_CHARS
    assert AboutMe.add(full, "One more note.") == full


def test_a_note_is_only_offered_when_new_short_and_not_turned_down():
    assert AboutMe.suggestion_to_show("No night shifts.", "", []) == "No night shifts."
    assert AboutMe.suggestion_to_show("No night shifts.", "No night shifts.", []) is None
    assert AboutMe.suggestion_to_show("No night shifts.", "", ["No night shifts."]) is None
    assert AboutMe.suggestion_to_show("null", "", []) is None
    assert AboutMe.suggestion_to_show("y" * (AboutMe.MAX_NOTE_CHARS + 1), "", []) is None


def test_about_me_is_saved_to_its_own_file(tmp_path):
    store = AboutMe(tmp_path / "about_me.txt")
    assert store.load() == ""
    store.save("  I can't work nights.\r\nKeep letters plain.  ")
    assert store.load() == "I can't work nights.\nKeep letters plain."


def test_reply_changes_only_the_parts_it_returns(profile):
    before = general_cv_payload(profile).model_copy(update={"cover_letter_body": "Old letter."})
    reply = DraftChatReply(reply="Done", cover_letter_body="New letter.", section_order=["skills", "experience"])
    after, changed = reply.apply_to(before)
    assert changed == ["Cover letter", "Section order"]
    assert after.cover_letter_body == "New letter."
    assert after.section_order == ["profile", "skills", "experience"]  # what was left out is hidden
    assert after.selected_projects == before.selected_projects

    same, nothing = DraftChatReply(reply="Just an answer").apply_to(before)
    assert same is before and nothing == []


def test_prompt_carries_notes_and_says_when_there_is_no_draft(profile):
    system, user = build_prompt(profile, {"title": "Tester", "company": "Acme"}, None, [], "Hi", "No night shifts.")
    assert "no draft yet" in system and "No night shifts." in user and "CANDIDATE'S NEW MESSAGE\nHi" in user


class FakeProvider:
    def __init__(self, reply: DraftChatReply) -> None:
        self.reply = reply

    def current_model_name(self) -> str:
        return "gemini-2.5-flash"

    async def generate_structured(self, **_):
        return self.reply


@pytest.fixture
def desk(tmp_path, monkeypatch, profile):
    """The dashboard wired to scratch storage, with one tailored job and no real AI or PDF printing."""
    store = JobStore(tmp_path / "jobs.db")
    monkeypatch.setattr(main, "store", store)
    monkeypatch.setattr(main, "chat_store", DraftChatStore(tmp_path / "chats"))
    monkeypatch.setattr(main, "about_me_store", AboutMe(tmp_path / "about_me.txt"))
    monkeypatch.setattr(main, "tailor_svc", ApplicationTailorService(tmp_path / "artifacts"))
    monkeypatch.setattr(main.profile_mgr, "load", lambda: profile)
    monkeypatch.setattr(main, "_cleared_chats", {})

    async def fake_pdf(_html, pdf):
        pdf.write_bytes(b"%PDF-1.4")
        return None

    monkeypatch.setattr(tailor, "render_html_to_pdf", fake_pdf)
    job = make_job(store)
    client = TestClient(main.app, base_url="http://127.0.0.1:8765", client=("127.0.0.1", 50000))

    def use_reply(reply: DraftChatReply) -> None:
        monkeypatch.setattr(main, "get_llm_provider", lambda *_a, **_k: FakeProvider(reply))

    use_reply(DraftChatReply(reply="Hello"))
    return client, store, job, use_reply


def give_draft(client, store, job, profile):
    import asyncio

    draft = general_cv_payload(profile).model_copy(update={"cover_letter_body": "Old letter."})
    return asyncio.run(main._save_draft(job, draft))


def test_chat_changes_the_draft_and_the_change_can_be_undone(desk, profile):
    client, store, job, use_reply = desk
    give_draft(client, store, job, profile)
    use_reply(DraftChatReply(reply="Shortened it.", cover_letter_body="New letter.", remember_note="I like short letters."))

    sent = client.post(f"/api/jobs/{job['id']}/chat", json={"message": "Make the letter shorter"}).json()
    assert sent["job"]["tailored_package"]["cover_letter_body"] == "New letter."
    ai = sent["messages"][-1]
    assert ai["changed"] == ["Cover letter"] and ai["can_undo"] is True
    assert ai["note_suggestion"] == "I like short letters." and ai["note_choice"] == "pending"
    assert "previous_draft" not in ai
    assert ai["cost_label"].startswith("Cost: ")

    undone = client.post(f"/api/jobs/{job['id']}/chat/{ai['id']}/undo").json()
    assert undone["job"]["tailored_package"]["cover_letter_body"] == "Old letter."
    assert undone["messages"][-1]["undone"] is True and undone["messages"][-1]["can_undo"] is False
    assert client.post(f"/api/jobs/{job['id']}/chat/{ai['id']}/undo").status_code == 409


def test_a_note_is_saved_only_when_the_person_says_so(desk, profile):
    client, store, job, use_reply = desk
    use_reply(DraftChatReply(reply="Noted.", remember_note="No night shifts."))
    ai = client.post(f"/api/jobs/{job['id']}/chat", json={"message": "I can't do nights"}).json()["messages"][-1]
    assert main.about_me_store.load() == ""  # offered, not saved

    saved = client.post(f"/api/jobs/{job['id']}/chat/{ai['id']}/note", json={"save": True}).json()
    assert saved["messages"][-1]["note_choice"] == "saved"
    assert "No night shifts." in main.about_me_store.load()


def test_without_a_draft_the_chat_only_answers(desk):
    client, _store, job, use_reply = desk
    use_reply(DraftChatReply(reply="Lead with testing.", cover_letter_body="Should be ignored."))
    out = client.post(f"/api/jobs/{job['id']}/chat", json={"message": "What should I lead with?"}).json()
    assert out["has_draft"] is False and out["messages"][-1]["changed"] == []
    assert out["job"]["tailored_package"] is None


def test_a_failed_reply_is_kept_as_a_failed_message(desk):
    client, _store, job, _use = desk

    class Broken(FakeProvider):
        async def generate_structured(self, **_):
            raise RuntimeError("503 overloaded")

    main.get_llm_provider = lambda *_a, **_k: Broken(DraftChatReply())  # the fixture restores it
    out = client.post(f"/api/jobs/{job['id']}/chat", json={"message": "Hi"}).json()
    assert out["messages"][-1]["failed"] is True and "503" in out["messages"][-1]["text"]


def test_clearing_the_chat_can_be_undone(desk):
    client, _store, job, _use = desk
    client.post(f"/api/jobs/{job['id']}/chat", json={"message": "Hi"})
    cleared = client.delete(f"/api/jobs/{job['id']}/chat").json()
    assert cleared["messages"] == [] and cleared["can_restore"] is True
    assert len(client.post(f"/api/jobs/{job['id']}/chat/restore").json()["messages"]) == 2


def test_hand_edits_and_section_order_are_saved(desk, profile):
    client, store, job, _use = desk
    give_draft(client, store, job, profile)
    out = client.put(
        f"/api/jobs/{job['id']}/draft",
        json={"cover_letter_body": "Edited by hand.", "section_order": ["skills", "bogus", "experience"]},
    ).json()
    pkg = out["job"]["tailored_package"]
    assert pkg["cover_letter_body"] == "Edited by hand."
    assert pkg["section_order"] == ["profile", "skills", "experience"]
    assert out["job"]["cv_pdf_path"].endswith("_CV.pdf") and pkg["pdf_error"] is None
    back = client.put(f"/api/jobs/{job['id']}/draft", json={"section_order": []}).json()
    assert back["job"]["tailored_package"]["section_order"] == []


def test_tailoring_needs_a_real_name_first(desk, monkeypatch):
    client, _store, job, _use = desk
    from app.profile import build_default_candidate_profile

    monkeypatch.setattr(main.profile_mgr, "load", build_default_candidate_profile)
    res = client.post("/api/tailor-queue/enqueue", json={"job_ids": [job["id"]]})
    assert res.status_code == 400 and "full name" in res.json()["detail"]
