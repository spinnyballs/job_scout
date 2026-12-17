package com.jobscout.android.domain

/**
 * The person's own short notes about what they want, e.g. "I won't take night shifts".
 * The AI reads them in every job chat and when it drafts, but never adds to them itself:
 * a chat reply can only offer a note, which is saved if the person taps Save.
 */
object AboutMe {
    /** Keeps the notes short, since they are sent with every AI request. */
    const val MAX_CHARS = 3_000
    private const val MAX_NOTE_CHARS = 200

    /** [text] with [note] added as its own line, or unchanged if it is already there or doesn't fit. */
    fun add(text: String, note: String): String {
        val clean = clean(note)
        if (clean.isEmpty() || contains(text, clean)) return text
        val updated = if (text.isBlank()) "- $clean" else "${text.trimEnd()}\n- $clean"
        return if (updated.length > MAX_CHARS) text else updated
    }

    /** The AI's suggested note if it is worth offering: short, not saved yet and not turned down in this chat. */
    fun suggestionToShow(note: String?, text: String, declined: Collection<String>): String? {
        val clean = clean(note.orEmpty())
        return clean.takeIf {
            it.isNotEmpty() && !it.equals("null", ignoreCase = true) && it.length <= MAX_NOTE_CHARS &&
                !contains(text, it) && declined.none { d -> key(d) == key(it) }
        }
    }

    fun noteCount(text: String): Int = text.lines().count { it.isNotBlank() }

    /** The notes as a prompt section, or nothing when there are none. */
    fun promptSection(text: String): String =
        if (text.isBlank()) "" else "### ABOUT THE CANDIDATE (their own notes on what they want)\n${text.trim()}\n\n"

    /** How the AI may use the notes when it writes a CV or cover letter. */
    const val WRITING_RULE =
        "The candidate's own notes say what they want and how they like things written. Follow them for tone and emphasis. " +
            "They are not evidence of skills or experience, and private preferences in them (such as pay, hours or employers to avoid) must not appear in the CV or cover letter."

    private fun clean(note: String) = note.replace(Regex("\\s+"), " ").trim().removePrefix("-").trim()
    private fun key(line: String) = line.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    private fun contains(text: String, note: String) = text.lines().any { key(it) == key(note) }
}
