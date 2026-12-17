"""Contact details on the CV and cover letter. Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

from app.profile import build_default_candidate_profile
from app.tailor import contact_line


def test_website_is_shown_and_empty_details_are_left_out():
    p = build_default_candidate_profile().model_copy(
        update={"phone": "021 555 0123", "email": "", "location": "Auckland", "linkedin": "", "website": "a&b.nz"}
    )
    assert contact_line(p) == "021 555 0123 · Auckland · a&amp;b.nz"


def test_website_is_optional_in_saved_profiles():
    data = build_default_candidate_profile().model_dump()
    data.pop("website")
    assert type(build_default_candidate_profile()).model_validate(data).website == ""
