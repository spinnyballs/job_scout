# Job Scout for Chrome

Sends the SEEK job ad you have open in Chrome to the Job Scout dashboard on the same computer, with one click.

The desktop scanner asks SEEK for jobs itself, and SEEK can turn those requests away. This extension doesn't ask SEEK for anything: Chrome has already loaded the ad for you, so the extension reads it off the page and hands it to Job Scout.

## Install (once per PC)

1. Get this repository onto the PC (the same copy you start Job Scout from is fine).
2. In Chrome, open `chrome://extensions`.
3. Turn on **Developer mode** (top right).
4. Click **Load unpacked** and pick the `chrome-extension` folder.
5. Optional: click the puzzle piece in Chrome's toolbar and pin **Job Scout** so its button is always showing.

After pulling a newer version, open `chrome://extensions` and click the reload arrow on Job Scout.

## Use

1. Start Job Scout as usual (`Start Job Scout.bat`).
2. Open a job ad on SEEK (nz.seek.com or seek.com.au). The ad open beside search results works too.
3. Click the Job Scout button. The job is saved straight away and lands in **Pipeline, To tailor**, scored by your match rules.
4. From the popup you can open the job in Job Scout, or start writing its CV and cover letter.

Sending a job that is already in Job Scout updates it with the ad on screen and leaves its stage alone.

## What it can reach

- **Websites:** only the tab you click the button on, only at that moment (Chrome's `activeTab`). It does nothing on pages you don't click it on, and it refuses anything that isn't a SEEK job ad.
- **Job Scout:** only `http://127.0.0.1:8765`, and Job Scout accepts one thing from it: a job ad sent to `/api/jobs/from-browser`. Every other part of the dashboard (your profile, API keys, settings) still answers only to the dashboard page itself. See `desktop/app/security.py`.

The `key` in `manifest.json` fixes the extension's id at `komoaimjgilkapehlbkblcclcbfmhhhl` on every PC, which is how Job Scout recognises it. Don't remove it, or Job Scout will turn the extension away.

## If SEEK changes its page

The extension looks for the parts of the page SEEK labels for its own testing (`data-automation="job-detail-title"`, `"advertiser-name"`, `"jobAdDetails"` and so on), and falls back to the page's schema.org JobPosting data. If both go missing, the popup says it couldn't find the ad; until `read-seek-job.js` is updated, copy the ad text and use **Add job, Paste** in Job Scout.
