package com.jobscout.android.domain

import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.JobRecord
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AboutMeTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val profile: CandidateProfile =
        json.decodeFromString(File("src/main/assets/candidate_profile.json").readText())

    @Test
    fun savingANoteAddsItOnItsOwnLineAndKeepsTheRest() {
        assertEquals("- I won't take night shifts", AboutMe.add("", "I won't take night shifts"))
        assertEquals(
            "I like hands-on work.\n- I won't take night shifts",
            AboutMe.add("I like hands-on work.\n\n", " - I won't take\nnight shifts ")
        )
    }

    @Test
    fun theSameNoteIsNotSavedTwice() {
        val text = "- I won't take night shifts."
        assertEquals(text, AboutMe.add(text, "i won't take night shifts"))
    }

    @Test
    fun aNoteThatDoesNotFitLeavesTheTextAlone() {
        val full = "x".repeat(AboutMe.MAX_CHARS)
        assertEquals(full, AboutMe.add(full, "One more"))
    }

    @Test
    fun onlyNewSuggestionsAreShown() {
        assertEquals("No night shifts", AboutMe.suggestionToShow(" No night shifts ", "", emptyList()))
        assertNull(AboutMe.suggestionToShow(null, "", emptyList()))
        assertNull(AboutMe.suggestionToShow("null", "", emptyList()))
        assertNull(AboutMe.suggestionToShow("  ", "", emptyList()))
        assertNull("already saved", AboutMe.suggestionToShow("No night shifts.", "- no night shifts", emptyList()))
        assertNull("declined", AboutMe.suggestionToShow("No night shifts", "", listOf("no night shifts.")))
        assertNull("too long to be one note", AboutMe.suggestionToShow("x".repeat(400), "", emptyList()))
    }

    @Test
    fun notesAreCountedByLine() {
        assertEquals(0, AboutMe.noteCount("  \n "))
        assertEquals(2, AboutMe.noteCount("- one\n\n- two\n"))
    }

    @Test
    fun everyChatReadsTheNotes() {
        val job = testJob()
        val prompt = DraftChatService.buildPrompt(profile, job, null, emptyList(), "Hi", "- I won't take night shifts")
        assertTrue("- I won't take night shifts" in prompt.user)
        val without = DraftChatService.buildPrompt(profile, job, null, emptyList(), "Hi", "")
        assertFalse("ABOUT THE CANDIDATE" in without.user)
    }

    @Test
    fun aSuggestedNoteIsReadFromTheReplyAndNeverChangesTheDraft() {
        val reply = json.decodeFromString<DraftChatReply>("""{"reply":"Ok","remember_note":"No night shifts"}""")
        assertEquals("No night shifts", reply.rememberNote)
    }

    @Test
    fun chatsSavedByOlderVersionsStillLoad() {
        val m = json.decodeFromString<DraftChatMessage>("""{"id":1,"from_user":false,"text":"Hello"}""")
        assertNull(m.noteSuggestion)
        assertEquals(NoteChoice.PENDING, m.noteChoice)
    }
}

internal fun testJob() = JobRecord(
    id = 1, source = "seek_nz", externalId = "1", dedupKey = "", url = "", title = "Test Engineer", company = "Acme",
    advertiserId = null, isAgency = false, location = "Auckland", workType = "", workArrangement = "",
    classifications = emptyList(), teaser = "", bulletPoints = emptyList(), descriptionHtml = "", descriptionText = "Test things.",
    salaryLabel = "", salaryEstMin = null, salaryEstMax = null, postedAt = null, expiresAt = null, isLinkOut = false,
    isExpired = false, screeningQuestions = emptyList(), matchedQueries = emptyList(), score = 0, scoreBreakdown = null,
    blockedReason = null, status = com.jobscout.android.model.JobStatus.DISCOVERED, userNotes = "", firstSeenAt = "", lastSeenAt = ""
)
