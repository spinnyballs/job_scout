"""The page design for CVs and cover letters.

The styles, fonts and list of CV sections live in ``shared/cv_template`` at the top of the
repository, where the Android app reads them too, so both produce the same pages. The
section-order rules here match ``CvTemplate.kt`` on Android.
"""
from __future__ import annotations

import base64
import json
import re
import shutil
from functools import lru_cache
from pathlib import Path

TEMPLATE_DIR = Path(__file__).resolve().parents[2] / "shared" / "cv_template"
# Saved previews load the fonts from this folder beside the job folders, which keeps each
# preview small. The copy sent to the PDF printer has the fonts inside it instead.
LINKED_FONTS_DIRNAME = "_fonts"

_FONT_URL_RE = re.compile(r'url\("(fonts/[^"]+)"\)')


def _text(name: str) -> str:
    path = TEMPLATE_DIR / name
    try:
        return path.read_text(encoding="utf-8")
    except OSError as exc:
        raise RuntimeError(
            f"The CV design file {path} is missing. Job Scout needs the shared/cv_template folder "
            "that sits beside the desktop folder."
        ) from exc


@lru_cache(maxsize=None)
def _sections() -> tuple[dict, ...]:
    return tuple(json.loads(_text("sections.json"))["sections"])


@lru_cache(maxsize=None)
def ai_guidance() -> str:
    return json.loads(_text("sections.json")).get("ai_guidance", "")


def default_order() -> list[str]:
    """Every section a CV can have, in the standard order."""
    return [s["id"] for s in _sections()]


def movable_ids() -> list[str]:
    """The sections whose place the AI or the person chooses."""
    return [s["id"] for s in _sections() if not s.get("pinned")]


def title(section_id: str) -> str:
    return next((s["title"] for s in _sections() if s["id"] == section_id), section_id)


def sections_for_client() -> list[dict]:
    return [{"id": s["id"], "title": s["title"], "pinned": bool(s.get("pinned"))} for s in _sections()]


def _known(ids: list[str]) -> list[str]:
    known = set(default_order())
    out: list[str] = []
    for raw in ids or []:
        sid = str(raw).strip().lower()
        if sid in known and sid not in out:
            out.append(sid)
    return out


def _pinned_first(ids: list[str]) -> list[str]:
    pinned = [s["id"] for s in _sections() if s.get("pinned")]
    return pinned + [i for i in ids if i not in pinned]


def order_from_ai(ids: list[str]) -> list[str]:
    """The order to save from what the AI returned: sections it made up or repeated are
    dropped, and required ones it left out are added in the standard order."""
    chosen = _known(ids)
    missing = [s["id"] for s in _sections() if s.get("required", True) and s["id"] not in chosen]
    return _pinned_first(chosen + missing)


def order_for_page(ids: list[str]) -> list[str]:
    """The order to lay a page out in. A draft with no order gets the standard one. A section
    missing from a saved order was hidden on purpose, so it stays off the page."""
    chosen = _known(ids)
    return _pinned_first(chosen) if chosen else default_order()


def section_order_rule() -> str:
    """Tells the AI how to fill in "section_order". The profile summary always comes first."""
    return (
        '"section_order" is the order of the CV\'s sections after the profile summary. '
        f"Use each of these ids exactly once: {', '.join(movable_ids())}. {ai_guidance()}"
    )


@lru_cache(maxsize=None)
def _base_css(inline_fonts: bool) -> str:
    css = _text("base.css")
    if inline_fonts:
        def embed(m: re.Match[str]) -> str:
            data = base64.b64encode((TEMPLATE_DIR / m.group(1)).read_bytes()).decode("ascii")
            return f"url(data:font/ttf;base64,{data})"

        return _FONT_URL_RE.sub(embed, css)
    return _FONT_URL_RE.sub(lambda m: f'url("../{LINKED_FONTS_DIRNAME}/{Path(m.group(1)).name}")', css)


def cv_css(*, inline_fonts: bool = True) -> str:
    return _base_css(inline_fonts) + "\n" + _text("cv.css")


def cover_letter_css(*, inline_fonts: bool = True) -> str:
    return _base_css(inline_fonts) + "\n" + _text("cover_letter.css")


def install_linked_fonts(artifacts_root: Path) -> None:
    """Copy the fonts beside the job folders so saved previews can load them."""
    target = artifacts_root / LINKED_FONTS_DIRNAME
    target.mkdir(parents=True, exist_ok=True)
    for src in (TEMPLATE_DIR / "fonts").glob("*.ttf"):
        dst = target / src.name
        if not dst.exists() or dst.stat().st_size != src.stat().st_size:
            shutil.copyfile(src, dst)
