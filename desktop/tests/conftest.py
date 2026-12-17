"""Shared pieces for the desktop tests. Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

import pytest

from app.models import ExperienceItem, ProjectItem
from app.profile import build_default_candidate_profile


@pytest.fixture
def profile():
    """A filled-in profile for a made-up person."""
    return build_default_candidate_profile().model_copy(
        update={
            "full_name": "Alex Tane",
            "headline": "Electronics Technician",
            "phone": "021 555 0123",
            "email": "alex@example.org",
            "location": "Auckland",
            "linkedin": "",
            "website": "a&b.nz",
            "work_rights": "NZ Citizen",
            "education": [{"degree": "BE (Hons)", "institution": "AUT", "dates": "2022 to 2025", "details": ""}],
            "experiences": [
                ExperienceItem(
                    id="e1",
                    role="Test Technician",
                    company="Kiwi Instruments",
                    location="Auckland",
                    dates="2025 to now",
                    bullets=["Ran calibration tests."],
                )
            ],
            "projects": [
                ProjectItem(id="p1", name="Power monitor", bullets=["Built it."]),
                ProjectItem(id="p2", name="Robot arm", bullets=["Wired it."]),
            ],
            "additional_projects": ["Test fixture controller"],
            "skills": {"Testing": ["Calibration", "Fault finding"]},
        }
    )
