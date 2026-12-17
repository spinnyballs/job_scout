"""The CV and cover letter pages. Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

import asyncio

import pytest

from app import cv_template, tailor
from app.models import TailoredApplicationPayload, TailoredExperienceBlock, TailoredProjectBlock
from app.profile import build_default_candidate_profile, require_name, sample_leftovers, without_sample_details
from app.tailor import ApplicationTailorService, general_cv_payload, render_cover_letter_html, render_cv_html


def draft(profile, **changes) -> TailoredApplicationPayload:
    return general_cv_payload(profile).model_copy(update=changes)


def test_website_is_shown_and_empty_details_are_left_out(profile):
    page = render_cv_html(profile, draft(profile), inline_fonts=False)
    assert "<b>Web:</b> a&amp;b.nz" in page
    assert "<b>Phone:</b> 021 555 0123" in page
    assert "LinkedIn" not in page  # empty, so no label either


def test_website_is_optional_in_saved_profiles():
    data = build_default_candidate_profile().model_dump()
    data.pop("website")
    assert type(build_default_candidate_profile()).model_validate(data).website == ""


def test_sample_details_never_reach_a_cv():
    sample = build_default_candidate_profile()
    assert sample_leftovers(sample)
    clean = without_sample_details(sample)
    assert clean.full_name == "" and clean.email == "" and clean.phone == ""
    with pytest.raises(ValueError, match="full name"):
        require_name(sample)


def test_filled_in_profile_has_no_leftovers(profile):
    assert sample_leftovers(profile) == []
    require_name(profile)


def test_sections_follow_the_saved_order(profile):
    page = render_cv_html(
        profile, draft(profile, section_order=["profile", "skills", "projects", "experience", "education"]), inline_fonts=False
    )
    places = [page.index(f">{cv_template.title(s)}<") for s in ("profile", "skills", "projects", "experience", "education")]
    assert places == sorted(places)


def test_a_section_left_out_of_the_order_is_hidden(profile):
    page = render_cv_html(profile, draft(profile, section_order=["profile", "experience", "skills"]), inline_fonts=False)
    assert "Kiwi Instruments" in page
    assert "Power monitor" not in page and "AUT" not in page


def test_general_cv_lists_the_whole_profile(profile):
    payload = general_cv_payload(profile)
    assert [e.company for e in payload.selected_experiences] == ["Kiwi Instruments"]
    assert [p.name for p in payload.selected_projects] == ["Power monitor", "Robot arm"]
    assert payload.section_order == []  # standard order
    page = render_cv_html(profile, payload, inline_fonts=False)
    assert "Test fixture controller" in page and "Calibration" in page


def test_saved_preview_links_fonts_and_print_copy_carries_them(profile):
    linked = render_cv_html(profile, draft(profile), inline_fonts=False)
    inlined = render_cv_html(profile, draft(profile), inline_fonts=True)
    assert "../_fonts/" in linked and "base64," not in linked
    assert "base64," in inlined and len(inlined) > 20 * len(linked)


def test_cover_letter_escapes_text(profile):
    page = render_cover_letter_html(
        profile,
        draft(profile, cover_letter_subject="Re: <Tester>", cover_letter_body="Dear team,\n\nI like R&D."),
        job_title="Tester",
        company="Acme",
        inline_fonts=False,
    )
    assert "&lt;Tester&gt;" in page and "R&amp;D" in page and "<Tester>" not in page


def test_missing_pdf_is_reported_not_hidden(profile, tmp_path, monkeypatch):
    async def no_browser(_html, _pdf):
        return tailor.NO_BROWSER_MESSAGE

    monkeypatch.setattr(tailor, "render_html_to_pdf", no_browser)
    steps = []
    result = asyncio.run(
        ApplicationTailorService(tmp_path).render_artifacts_from_payload(
            profile=profile,
            payload=draft(profile),
            job={"id": 7, "title": "Tester", "company": "Acme"},
            on_step=lambda n, label: steps.append(n),
        )
    )
    assert result["pdf_error"] == tailor.NO_BROWSER_MESSAGE
    assert result["cv_pdf_path"] is None and result["cover_letter_pdf_path"] is None
    assert (tmp_path / "_fonts").is_dir()
    assert steps == [2, 3]
    saved = list((tmp_path).glob("job_7_*/*.html"))
    assert len(saved) == 2 and not any(p.name.endswith(".print.html") for p in saved)


def test_general_cv_is_built_without_ai(profile, tmp_path, monkeypatch):
    async def fake_pdf(_html, pdf):
        pdf.write_bytes(b"%PDF-1.4")
        return None

    monkeypatch.setattr(tailor, "render_html_to_pdf", fake_pdf)
    svc = ApplicationTailorService(tmp_path)
    assert svc.find_general_cv_pdf() is None
    result = asyncio.run(svc.render_general_cv(profile))
    assert result["pdf_error"] is None
    assert svc.find_general_cv_pdf() is not None
    with pytest.raises(ValueError, match="full name"):
        asyncio.run(svc.render_general_cv(build_default_candidate_profile()))


def test_tailoring_keeps_a_valid_section_order(profile, tmp_path, monkeypatch):
    seen = {}

    class Provider:
        def current_model_name(self):
            return "fake"

        async def generate_structured(self, *, system_prompt, user_prompt, **_):
            seen["system"], seen["user"] = system_prompt, user_prompt
            return TailoredApplicationPayload(
                selected_experiences=[TailoredExperienceBlock(role="Test Technician", company="Kiwi Instruments")],
                selected_projects=[TailoredProjectBlock(project_id="p1", name="Power monitor")],
                section_order=["skills", "skills", "hobbies", "experience"],
            )

    async def render(self, *, payload, **_):
        return payload

    monkeypatch.setattr(ApplicationTailorService, "render_artifacts_from_payload", render)
    payload = asyncio.run(
        ApplicationTailorService(tmp_path).generate_tailored_package(
            Provider(), profile, {"title": "T"}, [], about_me="I prefer hands-on work."
        )
    )
    assert payload.section_order == ["profile", "skills", "experience", "education", "projects"]
    assert "section_order" in seen["system"]
    assert "I prefer hands-on work." in seen["user"]


def test_each_skill_category_is_one_row_of_text_not_a_table(profile):
    # A table beside the heading column made text extraction print the next heading inside the skills.
    payload = draft(profile, tailored_skills={"Tools": "Altium, KiCad", "Empty": "  "})
    page = render_cv_html(profile, payload, inline_fonts=False)
    assert '<div class="skill"><b>Tools:</b> Altium, KiCad</div>' in page
    assert "Empty" not in page
    assert "<table" not in page and "<td" not in page
