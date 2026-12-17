# CV page design

The look of the CV and cover letter, shared by the Android app and the desktop app so both
produce the same pages.

| File | What it holds |
| --- | --- |
| `base.css` | Fonts, colours and the header (name, headline, contact details). Used by both documents. |
| `cv.css` | The CV page: section tabs in a left column, entries, the skills table. |
| `cover_letter.css` | The cover letter page. |
| `sections.json` | The sections a CV can have, in the standard order, and the guidance the AI gets for ordering them. |
| `fonts/` | IBM Plex Sans, Sans Condensed and Mono, unmodified, under the SIL Open Font License (`fonts/OFL.txt`). |

## How an app uses it

1. Read `base.css` and replace each `url("fonts/<file>")` with
   `url(data:font/ttf;base64,<the file's bytes>)`. The page then needs no other files, which
   matters because the fonts must be there the moment the PDF is made.
2. Put that, followed by `cv.css` or `cover_letter.css`, in the page's `<style>`.
3. Build the markup below and print it to A4 PDF with background graphics on. Both apps use a
   Chromium-based renderer: Android's WebView on the phone, headless Chromium on the desktop.

The Android side is `CvTemplate.kt` (loading, section order rules) and `TailorService.kt`
(`renderCvHtml`, `renderCoverLetterHtml`).

## Markup

```html
<header>
  <div>
    <h1>Full name</h1>
    <div class="headline">Headline</div>
  </div>
  <div class="contact">
    <div><b>Phone:</b> …</div>          <!-- one row per detail that is filled in -->
  </div>
</header>
<div class="strip"><span><b>Work rights:</b> …</span><span><b>Languages:</b> …</span></div>

<section>                                <!-- one per section, in the saved order -->
  <h2><span>Experience</span></h2>
  <div class="body">
    <div class="entry">
      <div class="head"><div><span class="role">Role</span>, <span class="org">Company, City</span></div><div class="dates">2025 – Present</div></div>
      <ul><li>…</li></ul>
    </div>
  </div>
</section>
```

Inside `.body`: Profile is one `<p>`; Education entries add `<div class="org">` and
`<div class="sub">` lines; Projects entries are `<div class="role">` plus a list, then
`<div class="entry sub"><b>Other projects:</b> …</div>`; Skills is one
`<div class="skill"><b>Category:</b> items</div>` per category. A section with nothing in it
is left out.

The cover letter is the same `<header>`, then `.date`, `.subject`, `.salutation`, one `<p>`
per paragraph and `.signoff` holding the closing line and `.sig-name`.

## Section order

Each tailored draft carries `section_order`: the ids of the sections on that CV, top to
bottom. The rules, which both apps should apply the same way:

- From the AI: drop ids that are not in `sections.json` or are repeated, add any `required`
  section it left out (in the standard order), and put `pinned` sections first.
- From the person (the job page or the chat): the same, except a section they left out stays
  off the page.
- An empty `section_order` means the standard order. The general CV always uses it.

To add a section, add it to `sections.json` and give both apps a block that renders it.
Set `"required": false` to let the AI leave it off a CV.

## Keeping the text readable by software

Applicant tracking systems copy the text out of the PDF, and many work from where the text
sits on the page. Three rules keep each heading ahead of its own content:

- Keep the heading tab and the first line of content on the same baseline (`.body` padding
  in `cv.css`).
- No tables or wide gaps between items on one line. Skills were a table at first; next to the
  heading column it made `pdftotext` print the next heading in the middle of the skills.
- Ligatures stay off (`base.css`), or "fi" can come out as one odd character.

To check a change, build the CV in several section orders and run `pdftotext file.pdf -`,
`pdftotext -raw file.pdf -` and pdfminer (`pdf2txt.py file.pdf`) over each PDF. With this
layout the first two read every order correctly. pdfminer lists "Profile" and the next
heading together, ahead of their text, when the section after the profile is a short one
(Skills or Education). That comes from the headings having a column of their own.
