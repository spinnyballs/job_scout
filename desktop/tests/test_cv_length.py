"""The CV may run to two pages and lists every project. Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

import asyncio

from app.models import ProjectItem, TailoredApplicationPayload, TailoredProjectBlock
from app.profile import build_default_candidate_profile
from app.tailor import ApplicationTailorService, with_all_projects

PROFILE = build_default_candidate_profile().model_copy(
    update={
        "full_name": "Alex Tane",
        "projects": [
            ProjectItem(id="p1", name="Power monitor", bullets=["Built it."]),
            ProjectItem(id="p2", name="DC-DC converter", bullets=["Designed it."]),
            ProjectItem(id="p3", name="Robot arm", bullets=["Wired it."]),
        ]
    }
)


def test_missing_projects_follow_the_ai_picks_without_repeats():
    picks = [
        TailoredProjectBlock(project_id="p3", name="Robot arm", bullets=["Tailored."]),
        TailoredProjectBlock(project_id="", name="power  Monitor", bullets=["a"]),
    ]
    result = with_all_projects(picks, PROFILE)
    assert [p.name for p in result] == ["Robot arm", "power  Monitor", "DC-DC converter"]
    assert result[2].bullets == ["Designed it."]


def test_generation_allows_two_pages_and_keeps_every_project(tmp_path, monkeypatch):
    seen = {}

    class Provider:
        def current_model_name(self):
            return "fake"

        async def generate_structured(self, *, system_prompt, **_):
            seen["system"] = system_prompt
            return TailoredApplicationPayload()

    async def render(self, *, payload, **_):
        return payload

    monkeypatch.setattr(ApplicationTailorService, "render_artifacts_from_payload", render)
    payload = asyncio.run(
        ApplicationTailorService(tmp_path).generate_tailored_package(Provider(), PROFILE, {"title": "T"}, [])
    )
    assert "TWO A4 pages" in seen["system"] and "ONE A4 page" not in seen["system"]
    assert len(payload.selected_projects) == 3
