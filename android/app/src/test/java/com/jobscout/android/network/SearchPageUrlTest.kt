package com.jobscout.android.network

import com.jobscout.android.model.SearchQueryConfig
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchPageUrlTest {

    @Test
    fun opensTheSameSearchOnTheNzSite() {
        val q = SearchQueryConfig(
            name = "Test",
            keywords = "\"test engineer\" OR R&D",
            where = "All Auckland",
            dateRangeDays = 14
        )
        val url = SeekClient.searchPageUrl("seek_nz", q).toHttpUrl()
        assertEquals("nz.seek.com", url.host)
        assertEquals("/jobs", url.encodedPath)
        assertEquals("\"test engineer\" OR R&D", url.queryParameter("keywords"))
        assertEquals("All Auckland", url.queryParameter("where"))
        assertEquals("14", url.queryParameter("daterange"))
        assertNull(url.queryParameter("salaryrange"))
    }

    @Test
    fun keepsSalaryAndUsesTheAuSite() {
        val q = SearchQueryConfig(name = "Test", keywords = "pcb", where = "", salaryMin = 80000, dateRangeDays = null)
        val url = SeekClient.searchPageUrl("seek_au", q).toHttpUrl()
        assertEquals("www.seek.com.au", url.host)
        assertEquals("80000-999999", url.queryParameter("salaryrange"))
        assertEquals("annual", url.queryParameter("salarytype"))
        assertNull(url.queryParameter("where"))
        assertNull(url.queryParameter("daterange"))
    }

    @Test
    fun aLinkSharedFromTheResultsPageImports() {
        val shared = "https://nz.seek.com/job/96320759?type=standard&ref=search-standalone&origin=cardTitle#sol=83a9143f95e578be"
        assertEquals("seek_nz" to "96320759", SeekClient.parseSeekUrlOrId(shared))
    }
}
