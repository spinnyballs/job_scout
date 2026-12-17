package com.jobscout.android.domain

import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.TailoredApplicationPayload
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProfileDetailsTest {

    private val json = Json { ignoreUnknownKeys = true }

    /** The profile a new install starts with. */
    private val bundled: CandidateProfile =
        json.decodeFromString(File("src/main/assets/candidate_profile.json").readText())

    private val mine = bundled.copy(fullName = "Sam Taylor", phone = "021 555 0123", email = "", linkedin = "")

    private fun letter(body: String) = json.decodeFromString<TailoredApplicationPayload>(
        """{"tailored_headline":"Test Engineer","tailored_summary":"s","selected_experiences":[],"selected_projects":[],
           "tailored_skills":{},"cover_letter_subject":"","cover_letter_body":${Json.encodeToString(kotlinx.serialization.serializer<String>(), body)}}"""
    )

    @Test
    fun sampleContactDetailsCountAsEmpty() {
        val p = bundled.withoutSampleDetails()
        assertEquals(listOf("", "", "", ""), listOf(p.fullName, p.phone, p.email, p.linkedin))
    }

    @Test
    fun realDetailsAreKept() {
        assertEquals(mine, mine.withoutSampleDetails())
    }

    @Test
    fun documentsNeedAName() {
        assertThrows(IllegalStateException::class.java) { bundled.withoutSampleDetails().requireName() }
        mine.requireName()
    }

    @Test
    fun cvShowsTheNameAndSkipsEmptyContactDetails() {
        val html = TailorService.renderCvHtml(mine, letter("x"))
        assertTrue("<h1>Sam Taylor</h1>" in html)
        assertTrue("<b>Phone:</b> 021 555 0123" in html)
        assertFalse("Email:" in html)
        assertFalse("LinkedIn:" in html)
    }

    @Test
    fun coverLetterIsSignedOnceWithTheName() {
        val html = TailorService.renderCoverLetterHtml(mine, letter("Dear Team,\n\nHello.\n\nKind regards,\nSam Taylor"), "Role", "Acme")
        assertEquals(1, Regex("Sam Taylor</div>").findAll(html).count())
        assertTrue("<h1>Sam Taylor</h1>" in html)
    }

    @Test
    fun lettersWrittenBeforeTheNameWasSetLoseThePlaceholder() {
        for (signOff in listOf("Kind regards,\nYour Name", "Kind regards, Your Name", "Kind regards,\n[Your Name]", "Kind regards, [Your Name]")) {
            val html = TailorService.renderCoverLetterHtml(mine, letter("Dear Team,\n\nHello.\n\n$signOff"), "Role", "Acme")
            assertFalse(signOff, "Your Name" in html)
            assertEquals(signOff, 1, Regex("Kind regards").findAll(html).count())
        }
    }

    @Test
    fun aPersonalSiteShowsOnBothDocumentsOnlyWhenSet() {
        val withSite = mine.copy(website = "samtaylor.nz")
        assertTrue("<b>Web:</b> samtaylor.nz" in TailorService.renderCvHtml(withSite, letter("x")))
        assertTrue("<b>Web:</b> samtaylor.nz" in TailorService.renderCoverLetterHtml(withSite, letter("x"), "Role", "Acme"))
        assertFalse("Web:" in TailorService.renderCvHtml(mine, letter("x")))
        assertEquals("", bundled.website)
    }
}
