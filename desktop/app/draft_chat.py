"""A short back-and-forth about one job's tailored CV and cover letter.

The AI sees the job ad, the verified profile, the person's About me notes and the current
draft, and may rewrite parts of the draft when asked. Chats are kept per job. This mirrors
the Android app's DraftChatService so both behave the same way.
"""
from __future__ import annotations

import json
import time
from pathlib import Path
from typing import Any

from pydantic import BaseModel, Field, field_validator

from . import cv_template
from .models import (
    CandidateProfile,
    TailoredApplicationPayload,
    TailoredExperienceBlock,
    TailoredProjectBlock,
)
from .profile import AboutMe
from .tailor import _CV_LENGTH_RULES

DEFAULT_CHAT_DIR = Path(__file__).resolve().parent.parent / "data" / "draft_chats"

MAX_JOB_AD_CHARS = 6_000
MAX_HISTORY = 10
# A reply that rewrites the cover letter is about 600 tokens; a plain answer far less.
TYPICAL_REPLY_TOKENS = 600


class DraftChatMessage(BaseModel):
    id: int
    from_user: bool
    text: str
    # Plain names of the parts this reply changed, e.g. "Cover letter". Empty if it only answered.
    changed: list[str] = Field(default_factory=list)
    # The draft as it was before this reply changed it, so the change can be undone.
    previous_draft: dict[str, Any] | None = None
    undone: bool = False
    failed: bool = False
    # A lasting preference the AI offered to remember for every job. Only saved if the person says so.
    note_suggestion: str | None = None
    note_choice: str = "pending"  # pending | saved | declined
    est_cost_usd: float | None = None
    est_tokens: int | None = None
    model: str | None = None

    def for_client(self) -> dict[str, Any]:
        data = self.model_dump(exclude={"previous_draft"})
        data["can_undo"] = self.previous_draft is not None and bool(self.changed) and not self.undone
        return data


class DraftChatReply(BaseModel):
    """What the AI sends back: a short reply, plus the full new text of any part it was asked to change."""

    reply: str = ""
    tailored_headline: str | None = None
    tailored_summary: str | None = None
    selected_experiences: list[TailoredExperienceBlock] | None = None
    selected_projects: list[TailoredProjectBlock] | None = None
    tailored_skills: dict[str, str] | None = None
    cover_letter_subject: str | None = None
    cover_letter_body: str | None = None
    suggested_screening_answers: dict[str, str] | None = None
    section_order: list[str] | None = None
    remember_note: str | None = None

    @field_validator("section_order", mode="before")
    @classmethod
    def _id_list(cls, v: Any) -> list[str] | None:
        return [str(x) for x in v if x is not None] if isinstance(v, list) else None

    @field_validator("reply", mode="before")
    @classmethod
    def _reply_str(cls, v: Any) -> str:
        return "" if v is None else str(v)

    @field_validator("tailored_skills", "suggested_screening_answers", mode="before")
    @classmethod
    def _str_dict(cls, v: Any) -> dict[str, str] | None:
        if not isinstance(v, dict):
            return None
        out: dict[str, str] = {}
        for k, val in v.items():
            if isinstance(val, list):
                out[str(k)] = ", ".join(str(x) for x in val if x is not None)
            elif val is not None:
                out[str(k)] = str(val)
        return out

    def apply_to(self, draft: TailoredApplicationPayload) -> tuple[TailoredApplicationPayload, list[str]]:
        """Apply the changed parts to `draft`; returns the new draft and the names of what changed."""
        updates: dict[str, Any] = {}
        changed: list[str] = []

        def text(field: str, label: str) -> None:
            new = getattr(self, field)
            if new and new.strip() and new != getattr(draft, field):
                updates[field] = new
                changed.append(label)

        def collection(field: str, label: str) -> None:
            new = getattr(self, field)
            if new and new != getattr(draft, field):
                updates[field] = new
                changed.append(label)

        text("tailored_headline", "Headline")
        text("tailored_summary", "Summary")
        collection("selected_experiences", "Experience")
        collection("selected_projects", "Projects")
        collection("tailored_skills", "Skills")
        text("cover_letter_subject", "Cover letter subject")
        text("cover_letter_body", "Cover letter")
        collection("suggested_screening_answers", "Screening answers")
        # The person asked for this order in the chat, so a section they dropped stays dropped.
        if self.section_order:
            order = cv_template.order_for_page(self.section_order)
            if order != cv_template.order_for_page(draft.section_order):
                updates["section_order"] = order
                changed.append("Section order")
        return (draft.model_copy(update=updates) if updates else draft), changed


def build_prompt(
    profile: CandidateProfile,
    job: dict[str, Any],
    draft: TailoredApplicationPayload | None,
    history: list[DraftChatMessage],
    message: str,
    about_me: str,
) -> tuple[str, str]:
    """Returns (system prompt, user prompt)."""
    rules = "\n".join(f"- {r}" for r in profile.strict_truth_rules) or (
        "- Only use facts from the verified candidate profile. Never invent experience, tools, results or dates."
    )
    system = (
        "You help a candidate refine their tailored CV and cover letter for one New Zealand job, in a short chat.\n"
        "STRICT TRUTH RULES (never break these, even if asked):\n"
        f"{rules}\n"
        "- If asked to claim something the profile doesn't support, say so and suggest an honest alternative.\n"
        "HOW TO ANSWER:\n"
        '- Put your answer to the candidate in "reply": plain, friendly, under 120 words, no markdown.\n'
        "- Only when the candidate asks for a change to the draft, return the COMPLETE new value of each part "
        "you changed. Leave every other part null.\n"
        "CV LENGTH (unless the candidate asks for something else):\n"
        f"{_CV_LENGTH_RULES}"
        "- Keep the cover letter 220-320 words.\n"
        f'- "section_order" lists the sections on the CV from top to bottom, using only these ids: '
        f"{', '.join(cv_template.default_order())}. Return it only when the candidate asks to move, remove or "
        "bring back a section. A section you leave out is taken off the CV.\n"
        '- "remember_note" is normally null. Use it only when the candidate\'s NEW message states a lasting '
        'preference that would matter for other jobs too (e.g. "I won\'t take night shifts"), or asks you to '
        "remember something.\n"
        "- Write that note as one short first-person sentence using only what the candidate said. Never take it "
        "from the job ad, never guess, and skip anything already in their notes or only about this job.\n"
        "- The app asks the candidate whether to save the note, so never say it has been saved.\n"
    )
    if about_me.strip():
        system += f"- {AboutMe.WRITING_RULE}\n"
    if draft is None:
        system += (
            "- There is no draft yet, so you cannot change one: leave every part null and help the candidate "
            "decide what to emphasise."
        )
    else:
        system += '- When you change something, say briefly in "reply" what you changed.'

    job_ad = (job.get("description_text") or job.get("teaser") or "")[:MAX_JOB_AD_CHARS]
    user = (
        f"### VERIFIED CANDIDATE PROFILE\n{profile.model_dump_json()}\n\n"
        f"{AboutMe.prompt_section(about_me)}"
        f"### TARGET JOB\n"
        f"Title: {job.get('title')}\n"
        f"Company: {job.get('company')}\n"
        f"Location: {job.get('location')}\n"
        f"Job description:\n{job_ad}\n\n"
        f"### CURRENT DRAFT\n{'(none yet)' if draft is None else draft.model_dump_json()}\n\n"
    )
    recent = [m for m in history if not m.failed][-MAX_HISTORY:]
    if recent:
        user += "### CHAT SO FAR\n"
        user += "".join(f"{'Candidate' if m.from_user else 'You'}: {m.text}\n" for m in recent)
        user += "\n"
    user += f"### CANDIDATE'S NEW MESSAGE\n{message}\n"
    return system, user


# Rough cost of an AI call from text length, since the providers here don't return token
# counts. About 4 characters per token. Prices are list prices in US$ per million tokens
# (input, output), checked Dec 2026; unknown models get no cost, only a token count.
_PRICES: tuple[tuple[str, tuple[float, float]], ...] = (
    ("deepseek", (0.28, 1.10)),
    ("gemini-2.5-flash-lite", (0.10, 0.40)),
    ("gemini-2.5-flash", (0.30, 2.50)),
    ("gemini-2.5-pro", (1.25, 10.0)),
    ("gpt-4o-mini", (0.15, 0.60)),
    ("gpt-4o", (2.50, 10.0)),
    ("claude-haiku", (1.0, 5.0)),
    ("claude-sonnet", (3.0, 15.0)),
    ("claude-opus", (5.0, 25.0)),
)


def estimate_tokens(chars: int) -> int:
    return (chars + 3) // 4


def estimate_usd(model: str, input_tokens: int, output_tokens: int) -> float | None:
    m = (model or "").lower()
    for key, (in_price, out_price) in _PRICES:
        if key in m:
            return (input_tokens * in_price + output_tokens * out_price) / 1_000_000.0
    return None


def format_usd(usd: float | None) -> str | None:
    if usd is None:
        return None
    if usd < 0.001:
        return "under US$0.001"
    if usd < 0.01:
        return f"about US${usd:.3f}"
    return f"about US${usd:.2f}"


def cost_hint(model: str, system: str, user: str, schema_chars: int) -> str:
    """A rough cost for the next chat message on this job, from the size of what will be sent."""
    in_tokens = estimate_tokens(len(system) + len(user) + schema_chars)
    cost = format_usd(estimate_usd(model, in_tokens, TYPICAL_REPLY_TOKENS))
    if cost:
        return f"Each message costs {cost} on {model}"
    return f"Each message sends about {in_tokens // 1000 + 1}k tokens to {model}"


def new_message_id(after: list[DraftChatMessage]) -> int:
    """A millisecond id that is always higher than the ones already in the chat."""
    last = max((m.id for m in after), default=0)
    return max(int(time.time() * 1000), last + 1)


class DraftChatStore:
    """One JSON file per job, at data/draft_chats/job_<id>.json."""

    def __init__(self, root: Path | str = DEFAULT_CHAT_DIR) -> None:
        self.root = Path(root)

    def _path(self, job_id: int) -> Path:
        return self.root / f"job_{int(job_id)}.json"

    def load(self, job_id: int) -> list[DraftChatMessage]:
        try:
            raw = json.loads(self._path(job_id).read_text(encoding="utf-8"))
            return [DraftChatMessage.model_validate(m) for m in raw]
        except (OSError, ValueError):
            return []

    def save(self, job_id: int, messages: list[DraftChatMessage]) -> None:
        path = self._path(job_id)
        if not messages:
            path.unlink(missing_ok=True)
            return
        self.root.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps([m.model_dump() for m in messages], indent=1), encoding="utf-8")
