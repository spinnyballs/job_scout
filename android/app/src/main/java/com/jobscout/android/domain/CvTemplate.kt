package com.jobscout.android.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * The page design for CVs and cover letters. The styles, fonts and list of CV sections live
 * in `shared/cv_template` at the top of the repository, where the desktop app reads them
 * too, and are packaged with this app as resources.
 */
object CvTemplate {

    @Serializable
    data class Section(
        val id: String,
        val title: String,
        /** Always at the top of the page, whatever order is asked for. */
        val pinned: Boolean = false,
        /** The AI may move it but not leave it out. The person still can. */
        val required: Boolean = true
    )

    @Serializable
    private data class SectionList(
        val sections: List<Section>,
        @SerialName("ai_guidance") val aiGuidance: String = ""
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val sectionList: SectionList by lazy { json.decodeFromString(SectionList.serializer(), text("sections.json")) }

    /** Every section a CV can have, in the standard order. */
    val sections: List<Section> get() = sectionList.sections

    val defaultOrder: List<String> get() = sections.map { it.id }

    /** The sections whose place the AI or the person chooses. */
    val movable: List<Section> get() = sections.filterNot { it.pinned }

    /** How the AI should choose the order for a job, in the words both apps use. */
    val aiGuidance: String get() = sectionList.aiGuidance

    fun title(id: String): String = sections.firstOrNull { it.id == id }?.title ?: id

    /** The CV stylesheet, with its fonts inside it. */
    val cvCss: String by lazy { withFonts(text("base.css")) + "\n" + text("cv.css") }

    /** The cover letter stylesheet, with its fonts inside it. */
    val coverLetterCss: String by lazy { withFonts(text("base.css")) + "\n" + text("cover_letter.css") }

    /**
     * The order to save from what the AI returned: sections it made up or repeated are
     * dropped, and required ones it left out are added in the standard order.
     */
    fun orderFromAi(ids: List<String>): List<String> {
        val chosen = known(ids)
        return pinnedFirst(chosen + sections.filter { it.required && it.id !in chosen }.map { it.id })
    }

    /**
     * The order to lay a page out in. A draft with no order gets the standard one. A section
     * missing from a saved order was hidden on purpose, so it stays off the page.
     */
    fun orderForPage(ids: List<String>): List<String> {
        val chosen = known(ids)
        return if (chosen.isEmpty()) defaultOrder else pinnedFirst(chosen)
    }

    /** [order] with [id] moved one place up or down. Unchanged if it is already at that end. */
    fun moved(order: List<String>, id: String, up: Boolean): List<String> {
        val from = order.indexOf(id)
        val to = if (up) from - 1 else from + 1
        if (from < 0 || to !in order.indices) return order
        return order.toMutableList().apply { add(to, removeAt(from)) }
    }

    private fun known(ids: List<String>): List<String> {
        val all = defaultOrder.toSet()
        return ids.map { it.trim().lowercase() }.filter { it in all }.distinct()
    }

    private fun pinnedFirst(ids: List<String>): List<String> {
        val pinned = sections.filter { it.pinned }.map { it.id }
        return pinned + ids.filterNot { it in pinned }
    }

    /** Replaces each `url("fonts/…")` with the font file itself, so the page needs no other files. */
    private fun withFonts(css: String): String =
        Regex("""url\("(fonts/[^"]+)"\)""").replace(css) { m ->
            "url(data:font/ttf;base64,${Base64.getEncoder().encodeToString(bytes(m.groupValues[1]))})"
        }

    private fun text(name: String): String = bytes(name).toString(Charsets.UTF_8)

    private fun bytes(name: String): ByteArray =
        checkNotNull(CvTemplate::class.java.getResourceAsStream("/cv_template/$name")) {
            "the CV design file cv_template/$name is missing from the app"
        }.use { it.readBytes() }
}
