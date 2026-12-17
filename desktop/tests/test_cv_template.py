"""Section-order rules shared with the Android app. Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

from app import cv_template


def test_standard_order_starts_with_the_profile():
    assert cv_template.default_order()[0] == "profile"
    assert "profile" not in cv_template.movable_ids()


def test_ai_order_drops_unknown_and_repeated_and_adds_missing():
    order = cv_template.order_from_ai(["Skills", "skills", "hobbies", "projects"])
    assert order[:3] == ["profile", "skills", "projects"]
    assert sorted(order) == sorted(cv_template.default_order())


def test_page_order_keeps_hidden_sections_hidden():
    assert cv_template.order_for_page(["experience", "profile"]) == ["profile", "experience"]


def test_empty_or_unusable_order_means_standard():
    assert cv_template.order_for_page([]) == cv_template.default_order()
    assert cv_template.order_for_page(["nonsense"]) == cv_template.default_order()


def test_fonts_are_present_for_both_kinds_of_page():
    assert "@font-face" in cv_template.cv_css(inline_fonts=False)
    assert "base64," in cv_template.cover_letter_css(inline_fonts=True)
