package com.jobscout.android.domain

/** How a finished scan is reported: [stage] is "done" or "error". */
data class ScanOutcome(val stage: String, val message: String)

/**
 * Turns a finished scan's counts into what the user sees. A scan that couldn't load
 * anything is an error, so it never looks like SEEK simply had no matching jobs.
 */
fun scanOutcome(
    queriesTotal: Int,
    queriesFailed: Int,
    blocked: Boolean,
    fetched: Int,
    newJobs: Int,
    firstError: String?
): ScanOutcome {
    val done = "Done: $newJobs new jobs ($fetched scanned)"
    return when {
        queriesTotal == 0 ->
            ScanOutcome("error", "No searches are turned on, so there was nothing to scan.")
        blocked && fetched == 0 ->
            ScanOutcome("error", "SEEK is blocking this app's searches, so no jobs could be loaded. Open a search on SEEK below instead, then share the jobs you like to Job Scout.")
        blocked ->
            ScanOutcome("done", "$done. SEEK then blocked the remaining searches.")
        queriesFailed >= queriesTotal && fetched == 0 ->
            ScanOutcome("error", "Scan failed: ${firstError ?: "no search could be loaded"}")
        queriesFailed > 0 ->
            ScanOutcome("done", "$done. $queriesFailed of $queriesTotal searches failed.")
        else -> ScanOutcome("done", done)
    }
}
