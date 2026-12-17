package com.jobscout.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanOutcomeTest {

    private fun outcome(
        total: Int = 5,
        failed: Int = 0,
        blocked: Boolean = false,
        fetched: Int = 0,
        new: Int = 0,
        firstError: String? = null
    ) = scanOutcome(total, failed, blocked, fetched, new, firstError)

    @Test
    fun blockedScanIsAnErrorNotZeroJobs() {
        val o = outcome(failed = 1, blocked = true, firstError = "SEEK search HTTP 403")
        assertEquals("error", o.stage)
        assertTrue(o.message, "SEEK is blocking" in o.message)
        assertFalse(o.message, "0 new" in o.message)
    }

    @Test
    fun everySearchFailingIsAnErrorWithTheReason() {
        val o = outcome(total = 2, failed = 2, firstError = "Unable to resolve host")
        assertEquals("error", o.stage)
        assertTrue(o.message, "Unable to resolve host" in o.message)
    }

    @Test
    fun jobsLoadedBeforeABlockAreStillReported() {
        val o = outcome(failed = 1, blocked = true, fetched = 22, new = 4)
        assertEquals("done", o.stage)
        assertTrue(o.message, "4 new jobs" in o.message && "blocked" in o.message)
    }

    @Test
    fun someSearchesFailingIsMentioned() {
        val o = outcome(failed = 2, fetched = 30, new = 3)
        assertEquals("done", o.stage)
        assertTrue(o.message, "2 of 5 searches failed" in o.message)
    }

    @Test
    fun noEnabledSearchesIsExplained() {
        val o = outcome(total = 0)
        assertEquals("error", o.stage)
        assertTrue(o.message, "No searches are turned on" in o.message)
    }

    @Test
    fun genuineEmptyResultIsStillDone() {
        val o = outcome()
        assertEquals("done", o.stage)
        assertEquals("Done: 0 new jobs (0 scanned)", o.message)
    }
}
