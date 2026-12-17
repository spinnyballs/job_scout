// Runs inside the SEEK tab, only when you click the Job Scout button (chrome.scripting.executeScript).
// Reads the job ad the page is showing and hands it back to the popup. It changes nothing on the page.
// The value of the last expression is what the popup receives.
(() => {
  const byAutomation = (name) => document.querySelector(`[data-automation="${name}"]`);
  const oneLine = (el) => (el ? el.innerText || el.textContent || "" : "").replace(/\s+/g, " ").trim();

  // Many job sites also describe the ad as schema.org JobPosting data. Used where SEEK's own
  // labelled parts of the page are missing, for example after SEEK changes its layout.
  let posting = null;
  for (const script of document.querySelectorAll('script[type="application/ld+json"]')) {
    try {
      const items = [].concat(JSON.parse(script.textContent)).flatMap((d) => (d && d["@graph"]) || [d]);
      posting = items.find((d) => d && [].concat(d["@type"]).includes("JobPosting")) || posting;
    } catch (e) {
      // Not JSON this reader can use.
    }
  }
  const p = posting || {};
  const postingPlace = [].concat(p.jobLocation || []).map((l) => {
    const a = (l && l.address) || {};
    return [a.addressLocality, a.addressRegion].filter(Boolean).join(", ");
  }).filter(Boolean)[0] || "";
  const postingCompany = (p.hiringOrganization && p.hiringOrganization.name) || "";

  const ad = byAutomation("jobAdDetails");
  const classification = oneLine(byAutomation("job-detail-classifications"));

  return {
    url: location.href,
    title: oneLine(byAutomation("job-detail-title")) || String(p.title || "").trim(),
    company: oneLine(byAutomation("advertiser-name")) || String(postingCompany).trim(),
    location: oneLine(byAutomation("job-detail-location")) || postingPlace,
    work_type: oneLine(byAutomation("job-detail-work-type")) || [].concat(p.employmentType || []).join(", "),
    salary_label: oneLine(byAutomation("job-detail-salary")),
    classifications: classification ? [classification] : [],
    description_html: ad ? ad.innerHTML : String(p.description || ""),
    description_text: ad ? ad.innerText || ad.textContent || "" : "",
  };
})();
