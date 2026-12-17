package com.jobscout.android.domain

import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.TailoredApplicationPayload
import com.jobscout.android.network.LlmProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CvPageTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val profile: CandidateProfile =
        json.decodeFromString<CandidateProfile>(File("src/main/assets/candidate_profile.json").readText())
            .copy(fullName = "Sam Taylor", phone = "021 555 0123", email = "", linkedin = "", website = "")

    private fun cv(order: List<String> = emptyList()) = TailorService.generalPackage(profile).copy(sectionOrder = order)

    /** The section headings on the page, top to bottom. */
    private fun headings(html: String) = Regex("<h2><span>(.*?)</span></h2>").findAll(html).map { it.groupValues[1] }.toList()

    @Test
    fun aCvWithNoChosenOrderUsesTheStandardOne() {
        assertEquals(listOf("Profile", "Experience", "Education", "Projects", "Skills"), headings(TailorService.renderCvHtml(profile, cv())))
    }

    @Test
    fun sectionsAppearInTheChosenOrder() {
        val html = TailorService.renderCvHtml(profile, cv(listOf("profile", "skills", "projects", "experience", "education")))
        assertEquals(listOf("Profile", "Skills", "Projects", "Experience", "Education"), headings(html))
    }

    @Test
    fun aSectionLeftOutOfTheOrderIsNotOnThePage() {
        val html = TailorService.renderCvHtml(profile, cv(listOf("profile", "skills", "experience")))
        assertEquals(listOf("Profile", "Skills", "Experience"), headings(html))
        assertFalse(profile.projects.first().name in html)
    }

    @Test
    fun aSectionWithNothingInItIsLeftOut() {
        val html = TailorService.renderCvHtml(profile.copy(education = emptyList()), cv().copy(selectedExperiences = emptyList()))
        assertEquals(listOf("Profile", "Projects", "Skills"), headings(html))
    }

    @Test
    fun theHeaderLabelsEachContactDetailAndSkipsEmptyOnes() {
        val html = TailorService.renderCvHtml(profile, cv())
        assertTrue("<h1>Sam Taylor</h1>" in html)
        assertTrue("<div><b>Phone:</b> 021 555 0123</div>" in html)
        assertTrue("<div><b>Location:</b> Auckland, New Zealand</div>" in html)
        listOf("Email:", "LinkedIn:", "Web:").forEach { assertFalse(it, it in html) }
    }

    @Test
    fun workRightsAndLanguagesShowOnlyWhenFilledIn() {
        val html = TailorService.renderCvHtml(profile.copy(languages = " "), cv())
        assertTrue("<b>Work rights:</b>" in html)
        assertFalse("Languages:" in html)
        assertFalse("class=\"strip\"" in TailorService.renderCvHtml(profile.copy(languages = "", workRights = ""), cv()))
    }

    @Test
    fun eachSkillCategoryIsOneRunOfTextNotATable() {
        // A table beside the left column of headings made text extractors read the page out of order.
        val html = TailorService.renderCvHtml(profile, cv())
        assertTrue("<div class=\"skill\"><b>Hardware &amp; Testing:</b> " in html)
        assertFalse("<table" in html)
    }

    @Test
    fun thePageNeedsNoOtherFiles() {
        for (html in listOf(TailorService.renderCvHtml(profile, cv()), TailorService.renderCoverLetterHtml(profile, cv(), "Role", "Acme"))) {
            assertTrue("data:font/ttf;base64," in html)
            assertFalse(Regex("(src|href)=|url\\((?!data:)").containsMatchIn(html))
        }
    }

    private class FakeProvider(val answer: String) : LlmProvider {
        var system = ""
        override val providerId = "fake"
        override val displayName = "Fake"
        override fun currentModelName() = "fake"
        override suspend fun <T> generateStructured(
            systemPrompt: String, userPrompt: String, schemaHintJson: String, serializer: KSerializer<T>, temperature: Double
        ): T {
            system = systemPrompt
            return Json { ignoreUnknownKeys = true }.decodeFromString(serializer, answer)
        }
    }

    private fun tailored(order: String): Pair<FakeProvider, TailoredApplicationPayload> {
        val provider = FakeProvider("""{"tailored_headline":"h","tailored_summary":"s","section_order":$order}""")
        return provider to runBlocking { TailorService.generateTailoredPackage(provider, profile, testJob(), emptyList(), "") }
    }

    @Test
    fun theAiIsAskedToOrderTheSectionsForTheJob() {
        val (provider, _) = tailored("[]")
        assertTrue("section_order" in provider.system)
        assertTrue("experience, education, projects, skills" in provider.system)
    }

    @Test
    fun theOrderTheAiReturnsIsCheckedBeforeItIsSaved() {
        assertEquals(listOf("profile", "skills", "experience", "education", "projects"), tailored("""["skills","hobbies"]""").second.sectionOrder)
    }

    @Test
    fun theGeneralCvKeepsTheStandardOrder() {
        assertEquals(emptyList<String>(), TailorService.generalPackage(profile).sectionOrder)
    }

    @Test
    fun theChatCanChangeTheOrderAndSaysSo() {
        val draft = cv(listOf("profile", "experience", "education", "projects", "skills"))
        val (changed, names) = DraftChatReply(sectionOrder = listOf("skills", "experience", "hobbies")).applyTo(draft)
        assertEquals(listOf("profile", "skills", "experience"), changed.sectionOrder)
        assertEquals(listOf("Section order"), names)
        assertEquals(emptyList<String>(), DraftChatReply(sectionOrder = draft.sectionOrder).applyTo(draft).second)
    }
}
