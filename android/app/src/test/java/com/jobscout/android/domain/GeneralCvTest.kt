package com.jobscout.android.domain

import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.ProjectItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GeneralCvTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val sample: CandidateProfile =
        Json { ignoreUnknownKeys = true }.decodeFromString(File("src/main/assets/candidate_profile.json").readText())
    private val profile = sample.copy(fullName = "Sam Taylor")

    private val rendered = mutableListOf<String>()
    private val copied = mutableListOf<String>()

    private fun generalCv(render: suspend (String, File) -> Unit = { html, out -> rendered += html; out.writeText("pdf") }) =
        GeneralCv(File(tmp.root, "general"), render) { copied += it.name }

    @Test
    fun itHoldsEverythingInTheProfileInItsOwnWords() {
        runBlocking { generalCv().upToDatePdf(profile) }
        val html = rendered.single()
        val expected = listOf(profile.headline, profile.baseSummary) +
            profile.experiences.flatMap { listOf(it.role, it.company) + it.bullets } +
            profile.projects.flatMap { listOf(it.name) + it.bullets } +
            profile.additionalProjects + profile.skills.flatMap { (cat, items) -> listOf(cat) + items } +
            profile.education.map { it.getValue("degree") }
        expected.forEach { assertTrue(it, it.replace("&", "&amp;") in html) }
    }

    @Test
    fun itIsReusedUntilTheProfileChanges() = runBlocking {
        val first = generalCv().upToDatePdf(profile)
        assertEquals("Sam_Taylor_CV.pdf", first.name)
        generalCv().upToDatePdf(profile)
        assertEquals(1, rendered.size)

        generalCv().upToDatePdf(profile.copy(projects = profile.projects + ProjectItem("p9", "Robot arm")))
        assertEquals(2, rendered.size)
        assertTrue("Robot arm" in rendered.last())
        assertEquals(2, copied.size)
    }

    @Test
    fun aNewNameLeavesNoOldCvBehind() = runBlocking {
        val old = generalCv().upToDatePdf(profile)
        val new = generalCv().upToDatePdf(profile.copy(fullName = "Sam Lee"))
        assertFalse(old.exists())
        assertTrue(new.exists())
    }

    @Test
    fun aFailedBuildIsNotHandedOutNextTime() {
        val broken = generalCv { _, out -> out.writeText("half"); error("stopped") }
        assertThrows(IllegalStateException::class.java) { runBlocking { broken.upToDatePdf(profile) } }
        assertEquals("pdf", runBlocking { generalCv().upToDatePdf(profile) }.readText())
    }

    @Test
    fun itNeedsAName() {
        assertThrows(IllegalStateException::class.java) { runBlocking { generalCv().upToDatePdf(profile.copy(fullName = "")) } }
        assertTrue(rendered.isEmpty())
    }

    @Test
    fun entriesLeftFromTheSampleAreNamed() {
        assertEquals(
            listOf("Example Engineering Ltd", "Example Service Workshop", "Your University", sample.workRights),
            sample.sampleEntries()
        )
        assertTrue(sample.copy(experiences = emptyList(), education = emptyList(), workRights = "NZ Citizen").sampleEntries().isEmpty())
    }
}
