# Job Scout — Desktop Dashboard & Apply Copilot

FastAPI web dashboard built around a board-agnostic adapter interface with **SEEK New Zealand (`seek_nz`)** and **SEEK Australia (`seek_au`)** active out of the box, plus plugin slots ready for Trade Me Jobs, LinkedIn, and direct ATS portals.

## Quick Start

1. Create a virtual environment and install dependencies:

```powershell
cd desktop
python -m venv .venv
.\.venv\Scripts\activate
pip install -r requirements.txt
playwright install chromium
```

2. (Optional) Copy starter templates or let the app create them on first launch:

```powershell
copy config\candidate_profile.example.json config\candidate_profile.json
copy config\scanner_config.example.json config\scanner_config.json
```

3. Double-click **`start_dashboard.bat`**, or run from PowerShell:

```powershell
.\.venv\Scripts\python.exe cli.py serve --open
```

Dashboard URL: `http://127.0.0.1:8765`

To run a headless scan from CLI (e.g. for Task Scheduler):

```powershell
.\.venv\Scripts\python.exe cli.py scan --source seek_nz --probes 8
```

## The dashboard

The page follows the Android app: the same three tabs, colours and wording.

- **Inbox:** new jobs with Skip and Shortlist, a card for running a scan, and a button for each saved search that opens it on SEEK. **Add job** takes one or more SEEK links, or pasted ad text. Jobs your filters blocked sit under "Hidden by your filters".
- **Pipeline:** your jobs grouped as To tailor, Ready to apply, Waiting to hear back, Interviewing, Closed and Skipped.
- **Job page:** rule match, AI fit and salary; a stage tracker; Overview, Application and Job ad tabs; **Move to** for any stage. Moves and deletes show an Undo.
- **Application tab:** write the CV and cover letter with AI (progress shows as step 1 to 3 with a timer and a Stop button), open the PDFs, edit the text or the order of the CV's sections by hand, and talk changes through with AI. Each AI change can be undone.
- **You:** CV profile (details, experience, education, projects, skills, a general CV not aimed at one job), About me notes the AI reads for every job, Answer bank, job searches, blocked employers, match rules, AI provider, phone sync and SEEK sign-in.

## How it works

- **SEEK search and archive (`app/sources/seek.py`):** pulls search listings, saves the full ad, tells Quick Apply from external application pages, and reads the employer's screening questions. When SEEK refuses the search, the scan says so plainly instead of reporting zero jobs.
- **Salary estimate:** narrows SEEK's salary filter to find the range an employer entered but hid.
- **Match rules and blocked employers (`config/scanner_config.json`):** edited under You. Saving scores every job again.
- **AI fit, CVs and cover letters (`app/tailor.py`):** uses Gemini, DeepSeek, Anthropic or any OpenAI-compatible service. Up to three jobs are written at a time.
- **CV design (`../shared/cv_template`):** the page styles, fonts and section list are shared with the Android app, so a CV looks the same from either. PDFs are printed with Edge, Chrome or Chromium if one is installed (set `JOB_SCOUT_BROWSER` to point at another), otherwise with Playwright's Chromium. If no PDF can be made, the job page says why.
- **Chat (`app/draft_chat.py`):** one chat per job, kept in `data/draft_chats/`.
- **Apply helper (`app/apply_copilot.py`):** attaches the PDFs, pastes the cover letter, fills screening questions from the Answer bank, and stops before Submit.

## Privacy and safety

- The dashboard answers only requests addressed to this computer and sent by its own page. Other websites open in your browser cannot call it.
- API keys are stored in `config/secrets.json`. On Windows they are encrypted for your Windows account (DPAPI); on macOS and Linux the file is readable only by your user.
- Sample details from the starter profile are never put on a CV, and a CV is not written until your real name is filled in.
- Job ads are shown with their formatting only: scripts, images and forms in an ad are removed.

## Phone Wi-Fi Sync

Job Scout listens on `127.0.0.1` only, so nothing else on your network can reach it, until you turn on phone sync.

1. In the dashboard, open **You → Phone sync**, tick **Let my phone sync with this computer**, then restart Job Scout. It now listens on your LAN.
2. Click **Show QR code**. A QR code and a 6-digit code appear. The code lasts 5 minutes, works once, and is cancelled after 5 wrong tries.
3. In the Android app (You → Desktop sync), tap **Scan QR code** and point the camera at the screen. The phone tries each address in the QR code and pairs with the first one that answers. Without a camera, type one of the addresses shown and the code instead, then sync. Either way the phone stores a device token and sends it on every sync after that.

The QR code holds `jobscout://pair?v=1&code=<code>&port=<port>&hosts=<ip>,<ip>` and is drawn by the `segno` package (`app/pairing_qr.py`). The phone reads it in `network/PairingQr.kt`, and scans with Google Play services' code scanner, so the app needs no camera permission.

Even with sync on, other devices can only call the two phone sync endpoints; the dashboard, profile, API keys and generated CVs stay reachable from this computer only. Remove a phone on the same page to revoke its token. `python cli.py serve --host <addr>` still overrides the bind address.

Traffic is plain HTTP on your LAN, so pair and sync on a network you trust (home Wi-Fi, not public hotspots).

About me notes are not synced yet: the phone and this computer each keep their own.

## Tests

```powershell
cd desktop
pip install pytest
python -m pytest tests
```
