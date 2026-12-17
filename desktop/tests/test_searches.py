"""Saved-search links that open SEEK. Run from desktop/:  python -m pytest tests"""
from __future__ import annotations

from urllib.parse import parse_qs, urlsplit

from app.models import SearchQueryConfig
from app.sources.seek import search_page_url


def test_search_opens_the_matching_seek_page():
    url = search_page_url("seek_nz", SearchQueryConfig(name="A", keywords="test technician OR pcb", where="All Auckland"))
    parts = urlsplit(url)
    assert parts.netloc == "nz.seek.com" and parts.path == "/jobs"
    assert parse_qs(parts.query)["keywords"] == ["test technician OR pcb"]
    assert parse_qs(parts.query)["where"] == ["All Auckland"]


def test_unknown_board_has_no_link():
    assert not search_page_url("some_other_board", SearchQueryConfig(name="A", keywords="x"))
