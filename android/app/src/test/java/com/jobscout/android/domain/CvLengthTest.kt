package com.jobscout.android.domain

import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.ProjectItem
import com.jobscout.android.model.TailoredApplicationPayload
import com.jobscout.android.model.TailoredProjectBlock
import com.jobscout.android.network.LlmProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CvLengthTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val profile: CandidateProfile =
        json.decodeFromString<CandidateProfile>(File("src/main/assets/candidate_profile.json").readText()).copy(
            projects = listOf(
                ProjectItem("p1", "Power monitor", bullets = listOf("Built it.")),
                ProjectItem("p2", "DC-DC converter", bullets = listOf("Designed it.")),
                ProjectItem("p3", "Robot arm", bullets = listOf("Wired it."))
            )
        )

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

    private fun generate(projects: String): Pair<FakeProvider, TailoredApplicationPayload> {
        val provider = FakeProvider("""{"tailored_headline":"h","tailored_summary":"s","selected_projects":$projects}""")
        return provider to runBlocking {
            TailorService.generateTailoredPackage(provider, profile, testJob(), emptyList(), "")
        }
    }

    @Test
    fun theCvMayRunToTwoPages() {
        val (provider, _) = generate("[]")
        assertFalse("ONE A4 page" in provider.system)
        assertTrue("TWO A4 pages" in provider.system)
        val chat = DraftChatService.buildPrompt(profile, testJob(), null, emptyList(), "Hi", "").system
        assertFalse("one A4 page" in chat)
        assertTrue("TWO A4 pages" in chat)
    }

    @Test
    fun projectsTheAiLeavesOutAreAddedAfterItsOwnPicks() {
        val (_, cv) = generate("""[{"project_id":"p3","name":"Robot arm","bullets":["Tailored."]}]""")
        assertEquals(listOf("Robot arm", "Power monitor", "DC-DC converter"), cv.selectedProjects.map { it.name })
        assertEquals(listOf("Tailored."), cv.selectedProjects[0].bullets)
        assertEquals(listOf("Built it."), cv.selectedProjects[1].bullets)
    }

    @Test
    fun aProjectIsNotRepeatedWhenTheAiChangesItsIdOrName() {
        val picks = listOf(
            TailoredProjectBlock("p1", "Power Monitor (ESP32)", listOf("a")),
            TailoredProjectBlock("", "dc-dc  Converter", listOf("b"))
        )
        assertEquals(
            listOf("Power Monitor (ESP32)", "dc-dc  Converter", "Robot arm"),
            TailorService.withAllProjects(picks, profile).map { it.name }
        )
    }
}
