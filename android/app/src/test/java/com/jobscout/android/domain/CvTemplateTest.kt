package com.jobscout.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CvTemplateTest {

    private val standard = listOf("profile", "experience", "education", "projects", "skills")

    @Test
    fun theStandardOrderComesFromTheSharedSectionList() {
        assertEquals(standard, CvTemplate.defaultOrder)
        assertEquals("Experience", CvTemplate.title("experience"))
    }

    @Test
    fun theAiMayReorderTheSections() {
        assertEquals(
            listOf("profile", "skills", "experience", "projects", "education"),
            CvTemplate.orderFromAi(listOf("skills", "experience", "projects", "education"))
        )
    }

    @Test
    fun theProfileStaysFirstWhereverTheAiPutsIt() {
        assertEquals(
            listOf("profile", "skills", "experience", "education", "projects"),
            CvTemplate.orderFromAi(listOf("skills", "experience", "education", "projects", "profile"))
        )
    }

    @Test
    fun sectionsTheAiInventsOrRepeatsAreDropped() {
        assertEquals(
            listOf("profile", "skills", "projects", "experience", "education"),
            CvTemplate.orderFromAi(listOf(" Skills", "hobbies", "skills", "projects", "experience", "education"))
        )
    }

    @Test
    fun sectionsTheAiLeavesOutAreAddedInTheStandardOrder() {
        assertEquals(listOf("profile", "skills", "experience", "education", "projects"), CvTemplate.orderFromAi(listOf("skills")))
        assertEquals(standard, CvTemplate.orderFromAi(emptyList()))
    }

    @Test
    fun aDraftWithNoOrderUsesTheStandardOne() {
        assertEquals(standard, CvTemplate.orderForPage(emptyList()))
    }

    @Test
    fun sectionsThePersonHidStayHidden() {
        assertEquals(listOf("profile", "skills", "experience"), CvTemplate.orderForPage(listOf("skills", "experience", "profile", "skills", "x")))
    }

    @Test
    fun aSectionMovesOnePlaceAndStopsAtTheEnds() {
        val order = listOf("experience", "education", "skills")
        assertEquals(listOf("education", "experience", "skills"), CvTemplate.moved(order, "education", up = true))
        assertEquals(listOf("experience", "skills", "education"), CvTemplate.moved(order, "education", up = false))
        assertEquals(order, CvTemplate.moved(order, "experience", up = true))
        assertEquals(order, CvTemplate.moved(order, "skills", up = false))
        assertEquals(order, CvTemplate.moved(order, "projects", up = true))
    }

    @Test
    fun theStylesCarryTheirFontsInsideThem() {
        for (css in listOf(CvTemplate.cvCss, CvTemplate.coverLetterCss)) {
            assertFalse("url(\"fonts/" in css)
            assertEquals(7, Regex("url\\(data:font/ttf;base64,").findAll(css).count())
        }
        assertTrue("grid-template-columns" in CvTemplate.cvCss)
        assertTrue(".salutation" in CvTemplate.coverLetterCss)
    }
}
