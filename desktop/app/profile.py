"""Verified Master Candidate Profile & Secret/API Key storage."""
from __future__ import annotations

import base64
import json
import os
import re
import sys
from pathlib import Path
from typing import Any, Protocol

from .models import CandidateProfile, ExperienceItem, ProjectItem, QABankEntry

CONFIG_DIR = Path(__file__).resolve().parent.parent / "config"
PROFILE_PATH = CONFIG_DIR / "candidate_profile.json"
SECRETS_PATH = CONFIG_DIR / "secrets.json"
ABOUT_ME_PATH = CONFIG_DIR / "about_me.txt"

# The starter profile's stand-in details. They are treated as empty so they never reach a CV.
_SAMPLE_DETAILS = {
    "full_name": "Your Name",
    "phone": "+64 21 000 0000",
    "email": "you@example.com",
    "linkedin": "linkedin.com/in/your-profile",
    "work_rights": "NZ Citizen / Permanent Resident (update as applicable)",
}
_SAMPLE_COMPANIES = ("Example Engineering Ltd", "Example Service Workshop")
_SAMPLE_INSTITUTION = "Your University"


def without_sample_details(profile: CandidateProfile) -> CandidateProfile:
    """The profile with the starter sample's name and contact details blanked."""
    updates = {
        field: ""
        for field, sample in _SAMPLE_DETAILS.items()
        if getattr(profile, field).strip().lower() == sample.lower()
    }
    return profile.model_copy(update=updates) if updates else profile


def require_name(profile: CandidateProfile) -> None:
    """Stops before a CV or cover letter is made without a name on it."""
    if not without_sample_details(profile).full_name.strip():
        raise ValueError("Add your full name in You > CV profile first, so it can go on your CV and cover letter.")


def sample_leftovers(profile: CandidateProfile) -> list[str]:
    """Plain names of the parts of the profile that still hold the starter sample."""
    left: list[str] = []
    clean = without_sample_details(profile)
    for field, label in (
        ("full_name", "your name"),
        ("phone", "phone"),
        ("email", "email"),
        ("linkedin", "LinkedIn"),
        ("work_rights", "work rights"),
    ):
        if getattr(profile, field).strip() and not getattr(clean, field).strip():
            left.append(label)
    if any(e.company.strip() in _SAMPLE_COMPANIES for e in profile.experiences):
        left.append("work experience")
    if any((ed.get("institution") or "").strip() == _SAMPLE_INSTITUTION for ed in profile.education):
        left.append("education")
    return left


def build_default_candidate_profile() -> CandidateProfile:
    """Starter placeholder profile — customize via Master Profile in the UI."""
    return CandidateProfile(
        full_name="Your Name",
        headline="Engineering Graduate | Hardware, Embedded & Software Systems",
        phone="+64 21 000 0000",
        email="you@example.com",
        location="Auckland, New Zealand",
        linkedin="linkedin.com/in/your-profile",
        work_rights="NZ Citizen / Permanent Resident (update as applicable)",
        languages="English",
        base_summary=(
            "Engineering graduate with hands-on experience designing, prototyping, testing, and documenting "
            "electronic hardware, embedded firmware, and automated test tooling."
        ),
        education=[
            {
                "degree": "Bachelor of Engineering (Honours)",
                "institution": "Your University",
                "dates": "2022–2025",
                "details": "Focus: Embedded systems, electronics, control systems, and software",
            }
        ],
        experiences=[
            ExperienceItem(
                id="exp_1",
                role="Test & Engineering Technician",
                company="Example Engineering Ltd",
                location="Auckland",
                dates="2025 – Present",
                tags=["testing", "calibration", "validation", "hardware", "documentation"],
                bullets=[
                    "Assemble, configure, and run functional and calibration verification tests on electro-mechanical systems.",
                    "Perform board-level fault diagnostics and maintain clear production test documentation.",
                ],
            ),
            ExperienceItem(
                id="exp_2",
                role="Electronics Repair Technician",
                company="Example Service Workshop",
                location="Auckland",
                dates="2022 – 2024",
                tags=["repair", "pcb", "soldering", "diagnostics"],
                bullets=[
                    "Diagnosed and repaired consumer and industrial electronics down to component level using multimeter, oscilloscope, and SMD rework.",
                ],
            ),
        ],
        projects=[
            ProjectItem(
                id="proj_1",
                name="Wi-Fi Power & Telemetry Monitor",
                tags=["embedded", "esp32", "c++", "iot", "telemetry"],
                bullets=[
                    "Built an ESP32-based power monitor sampling voltage/current sensors and streaming metrics to a local web dashboard.",
                ],
            ),
            ProjectItem(
                id="proj_2",
                name="Custom DC-DC Converter & PCB",
                tags=["power_electronics", "altium", "pcb", "control"],
                bullets=[
                    "Designed a multi-layer schematic and PCB layout in Altium Designer with closed-loop microcontroller regulation.",
                ],
            ),
        ],
        additional_projects=[
            "Automated test fixture controller",
        ],
        skills={
            "Hardware & Testing": [
                "Prototype bring-up & validation",
                "PCB-level fault diagnosis",
                "SMT/through-hole soldering & rework",
            ],
            "EDA & Simulation": [
                "Altium Designer",
                "LTspice",
            ],
            "Embedded & Software": [
                "C",
                "C++",
                "Python",
                "ESP32",
            ],
        },
        strict_truth_rules=[
            "NEVER invent degrees, employers, dates, certifications, licences, or software/hardware tools not in this profile.",
            "NEVER inflate experience durations or seniority.",
            "You MAY reorder experiences/projects and adjust wording to highlight relevant authentic experience.",
            "If the job requires a skill the candidate does not have, explicitly note the gap in truth_audit_notes instead of claiming it.",
        ],
    )


def default_qa_bank_entries() -> list[QABankEntry]:
    return [
        QABankEntry(
            canonical_key="work_rights_nz",
            question_pattern="right to work in New Zealand / citizenship / visa status",
            answer="I have unrestricted work rights in New Zealand (no sponsorship required).",
            category="work_rights",
            notes="Update with your exact visa or citizenship details.",
        ),
        QABankEntry(
            canonical_key="work_rights_au",
            question_pattern="right to work in Australia",
            answer="Update with your Australian work rights status.",
            category="work_rights",
        ),
        QABankEntry(
            canonical_key="drivers_licence",
            question_pattern="NZ driver's licence / full licence / own transport",
            answer="Yes, I hold a full clean driver's licence.",
            category="logistics",
            notes="Update if needed.",
        ),
        QABankEntry(
            canonical_key="notice_period",
            question_pattern="notice period / availability to start",
            answer="2–4 weeks notice.",
            category="logistics",
            notes="Verify against your employment agreement.",
        ),
        QABankEntry(
            canonical_key="salary_expectation_nz",
            question_pattern="salary expectation (annual NZD)",
            answer="$75,000 – $95,000 NZD base depending on scope and total package.",
            category="salary",
            notes="Adjust per role.",
        ),
        QABankEntry(
            canonical_key="police_clearance",
            question_pattern="criminal convictions / background & security clearance check",
            answer="Yes — clean record and eligible for standard background vetting.",
            category="work_rights",
        ),
    ]


class ProfileManager:
    def __init__(self, path: Path | str = PROFILE_PATH) -> None:
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        if not self.path.exists():
            self.save(build_default_candidate_profile())

    def load(self) -> CandidateProfile:
        return CandidateProfile.model_validate_json(self.path.read_text(encoding="utf-8"))

    def save(self, profile: CandidateProfile) -> CandidateProfile:
        self.path.write_text(profile.model_dump_json(indent=2), encoding="utf-8")
        return profile


class AboutMe:
    """The person's own short notes about what they want, e.g. "I won't take night shifts".

    The AI reads them in every job chat, the fit check and when it drafts, but never adds to
    them itself: a chat reply can only offer a note, which is saved if the person says so.
    """

    MAX_CHARS = 3000  # kept short because the notes go out with every AI request
    MAX_NOTE_CHARS = 200

    WRITING_RULE = (
        "The candidate's own notes say what they want and how they like things written. Follow them for tone and "
        "emphasis. They are not evidence of skills or experience, and private preferences in them (such as pay, "
        "hours or employers to avoid) must not appear in the CV or cover letter."
    )

    def __init__(self, path: Path | str = ABOUT_ME_PATH) -> None:
        self.path = Path(path)

    def load(self) -> str:
        try:
            return self.path.read_text(encoding="utf-8")[: self.MAX_CHARS]
        except OSError:
            return ""

    def save(self, text: str) -> str:
        cleaned = (text or "").replace("\r\n", "\n").strip()[: self.MAX_CHARS]
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.path.write_text(cleaned, encoding="utf-8")
        return cleaned

    @staticmethod
    def _clean(note: str) -> str:
        return re.sub(r"\s+", " ", note or "").strip().removeprefix("-").strip()

    @staticmethod
    def _key(line: str) -> str:
        return re.sub(r"[\W_]+", " ", line.lower()).strip()

    @classmethod
    def _contains(cls, text: str, note: str) -> bool:
        return any(cls._key(line) == cls._key(note) for line in text.splitlines())

    @classmethod
    def add(cls, text: str, note: str) -> str:
        """`text` with `note` added as its own line, or unchanged if it is already there or doesn't fit."""
        clean = cls._clean(note)
        if not clean or cls._contains(text, clean):
            return text
        updated = f"- {clean}" if not text.strip() else f"{text.rstrip()}\n- {clean}"
        return text if len(updated) > cls.MAX_CHARS else updated

    @classmethod
    def suggestion_to_show(cls, note: str | None, text: str, declined: list[str]) -> str | None:
        """The AI's suggested note if it is worth offering: short, not saved yet, not turned down in this chat."""
        clean = cls._clean(note or "")
        if not clean or clean.lower() == "null" or len(clean) > cls.MAX_NOTE_CHARS:
            return None
        if cls._contains(text, clean) or any(cls._key(d) == cls._key(clean) for d in declined):
            return None
        return clean

    @staticmethod
    def note_count(text: str) -> int:
        return sum(1 for line in text.splitlines() if line.strip())

    @staticmethod
    def prompt_section(text: str) -> str:
        """The notes as a prompt section, or nothing when there are none."""
        if not text.strip():
            return ""
        return f"### ABOUT THE CANDIDATE (their own notes on what they want)\n{text.strip()}\n\n"


class SecretProtector(Protocol):
    """Encrypts API keys before they are written to disk."""

    def protect(self, value: str) -> str: ...

    def unprotect(self, stored: str) -> str: ...


class WindowsDpapiProtector:
    """Encrypts with Windows DPAPI, so only the same Windows account on this PC can read the keys."""

    PREFIX = "dpapi:"

    @staticmethod
    def _crypt(data: bytes, *, protect: bool) -> bytes:
        import ctypes
        from ctypes import wintypes

        class Blob(ctypes.Structure):
            _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

        crypt32 = ctypes.windll.crypt32  # type: ignore[attr-defined]
        kernel32 = ctypes.windll.kernel32  # type: ignore[attr-defined]
        kernel32.LocalFree.argtypes = [ctypes.c_void_p]
        kernel32.LocalFree.restype = ctypes.c_void_p
        fn = crypt32.CryptProtectData if protect else crypt32.CryptUnprotectData
        fn.argtypes = [
            ctypes.POINTER(Blob), ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p,
            ctypes.c_void_p, wintypes.DWORD, ctypes.POINTER(Blob),
        ]
        fn.restype = wintypes.BOOL

        buf = ctypes.create_string_buffer(data, len(data))
        blob_in = Blob(len(data), ctypes.cast(buf, ctypes.POINTER(ctypes.c_char)))
        blob_out = Blob()
        if not fn(ctypes.byref(blob_in), None, None, None, None, 0, ctypes.byref(blob_out)):
            raise OSError("Windows could not encrypt or decrypt the API key.")
        try:
            return ctypes.string_at(blob_out.pbData, blob_out.cbData)
        finally:
            kernel32.LocalFree(ctypes.cast(blob_out.pbData, ctypes.c_void_p))

    def protect(self, value: str) -> str:
        sealed = self._crypt(value.encode("utf-8"), protect=True)
        return self.PREFIX + base64.b64encode(sealed).decode("ascii")

    def unprotect(self, stored: str) -> str:
        if not stored.startswith(self.PREFIX):
            return stored
        raw = base64.b64decode(stored[len(self.PREFIX):])
        return self._crypt(raw, protect=False).decode("utf-8")


def default_secret_protector() -> SecretProtector | None:
    return WindowsDpapiProtector() if sys.platform == "win32" else None


class SecretsManager:
    """Stores API keys locally in config/secrets.json (gitignored).

    On Windows each key is encrypted for the signed-in Windows account before it is written.
    Elsewhere the file is readable only by its owner. Keys saved by an older version in
    plain text are encrypted the next time the file is read.
    """

    def __init__(self, path: Path | str = SECRETS_PATH, protector: SecretProtector | None | str = "default") -> None:
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._protector: SecretProtector | None = (
            default_secret_protector() if protector == "default" else protector  # type: ignore[assignment]
        )

    @property
    def encrypts(self) -> bool:
        return self._protector is not None

    def _seal(self, value: str) -> str:
        """The value as it should be stored: encrypted when that works, otherwise as it is."""
        if self._protector is None:
            return value
        try:
            sealed = self._protector.protect(value)
            if self._protector.unprotect(sealed) == value:
                return sealed
        except Exception:
            pass
        return value

    def _is_sealed(self, stored: str) -> bool:
        return self._protector is not None and stored.startswith(getattr(self._protector, "PREFIX", "\0"))

    def _write(self, stored: dict[str, str]) -> None:
        self.path.write_text(json.dumps(stored, indent=2), encoding="utf-8")
        if os.name != "nt":
            try:
                os.chmod(self.path, 0o600)
            except OSError:
                pass

    def _read_all(self) -> dict[str, str]:
        if not self.path.exists():
            return {}
        try:
            data = json.loads(self.path.read_text(encoding="utf-8"))
            stored = {str(k): str(v) for k, v in data.items() if v}
        except Exception:
            return {}

        out: dict[str, str] = {}
        needs_upgrade = False
        for name, raw in stored.items():
            if self._is_sealed(raw):
                try:
                    out[name] = self._protector.unprotect(raw)  # type: ignore[union-attr]
                except Exception:
                    # Encrypted for another Windows account or PC: treat as not set.
                    continue
            else:
                out[name] = raw
                needs_upgrade = needs_upgrade or self._protector is not None
        if needs_upgrade:
            try:
                self._write({**stored, **{k: self._seal(v) for k, v in out.items()}})
            except OSError:
                pass
        return out

    def get_key(self, env_name: str) -> str:
        from_env = os.environ.get(env_name, "").strip()
        if from_env:
            return from_env
        return self._read_all().get(env_name, "").strip()

    def set_keys(self, updates: dict[str, str]) -> None:
        data = self._read_all()
        for k, v in updates.items():
            cleaned = (v or "").strip()
            if cleaned:
                data[k] = cleaned
            elif k in data and v == "":
                del data[k]
        self._write({k: self._seal(v) for k, v in data.items()})

    def status(self, env_names: list[str]) -> dict[str, dict[str, Any]]:
        stored = self._read_all()
        out: dict[str, dict[str, Any]] = {}
        for name in env_names:
            val = os.environ.get(name, "").strip() or stored.get(name, "").strip()
            masked = f"...{val[-4:]}" if len(val) >= 6 else ("set" if val else "")
            out[name] = {
                "configured": bool(val),
                "source": "env" if os.environ.get(name, "").strip() else ("secrets.json" if stored.get(name) else "none"),
                "masked": masked,
            }
        return out
