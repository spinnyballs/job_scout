package com.jobscout.android.domain

import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.JobRecord
import com.jobscout.android.model.TailoredApplicationPayload
import com.jobscout.android.model.TailoredExperienceBlock
import com.jobscout.android.model.TailoredProjectBlock
import com.jobscout.android.network.LlmProvider
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What the person chose when a chat reply offered a note for About me. */
@Serializable
enum class NoteChoice { PENDING, SAVED, DECLINED }

/** One message in a job's CV / cover letter chat. Saved per job, see [com.jobscout.android.data.DraftChatStore]. */
@Serializable
data class DraftChatMessage(
    val id: Long,
    @SerialName("from_user") val fromUser: Boolean,
    val text: String,
    /** Plain names of the parts this reply changed, e.g. "Cover letter". Empty if it only answered. */
    val changed: List<String> = emptyList(),
    /** The draft as it was before this reply changed it, so the change can be undone. */
    @SerialName("previous_draft") val previousDraft: TailoredApplicationPayload? = null,
    val undone: Boolean = false,
    val failed: Boolean = false,
    /** A lasting preference the AI offered to remember for every job. Only saved if the person says so. */
    @SerialName("note_suggestion") val noteSuggestion: String? = null,
    @SerialName("note_choice") val noteChoice: NoteChoice = NoteChoice.PENDING,
    @SerialName("est_cost_usd") val estCostUsd: Double? = null,
    @SerialName("est_tokens") val estTokens: Int? = null,
    val model: String? = null
)

/**
 * What the AI sends back: a short reply, plus the full new text of any part of the draft
 * the person asked to change. Parts left null are unchanged.
 */
@Serializable
data class DraftChatReply(
    val reply: String = "",
    @SerialName("tailored_headline") val tailoredHeadline: String? = null,
    @SerialName("tailored_summary") val tailoredSummary: String? = null,
    @SerialName("selected_experiences") val selectedExperiences: List<TailoredExperienceBlock>? = null,
    @SerialName("selected_projects") val selectedProjects: List<TailoredProjectBlock>? = null,
    @SerialName("tailored_skills") val tailoredSkills: Map<String, String>? = null,
    @SerialName("section_order") val sectionOrder: List<String>? = null,
    @SerialName("cover_letter_subject") val coverLetterSubject: String? = null,
    @SerialName("cover_letter_body") val coverLetterBody: String? = null,
    @SerialName("suggested_screening_answers") val suggestedScreeningAnswers: Map<String, String>? = null,
    @SerialName("remember_note") val rememberNote: String? = null
) {
    /** Applies the changed parts to [draft]; returns the new draft and the names of what changed. */
    fun applyTo(draft: TailoredApplicationPayload): Pair<TailoredApplicationPayload, List<String>> {
        val changed = mutableListOf<String>()
        var d = draft
        tailoredHeadline?.takeIf { it.isNotBlank() && it != d.tailoredHeadline }?.let { d = d.copy(tailoredHeadline = it); changed += "Headline" }
        tailoredSummary?.takeIf { it.isNotBlank() && it != d.tailoredSummary }?.let { d = d.copy(tailoredSummary = it); changed += "Summary" }
        selectedExperiences?.takeIf { it.isNotEmpty() && it != d.selectedExperiences }?.let { d = d.copy(selectedExperiences = it); changed += "Experience" }
        selectedProjects?.takeIf { it.isNotEmpty() && it != d.selectedProjects }?.let { d = d.copy(selectedProjects = it); changed += "Projects" }
        tailoredSkills?.takeIf { it.isNotEmpty() && it != d.tailoredSkills }?.let { d = d.copy(tailoredSkills = it); changed += "Skills" }
        // The person asked for this order in the chat, so a section they dropped stays dropped.
        sectionOrder?.takeIf { it.isNotEmpty() }?.let(CvTemplate::orderForPage)
            ?.takeIf { it != CvTemplate.orderForPage(d.sectionOrder) }?.let { d = d.copy(sectionOrder = it); changed += "Section order" }
        coverLetterSubject?.takeIf { it.isNotBlank() && it != d.coverLetterSubject }?.let { d = d.copy(coverLetterSubject = it); changed += "Cover letter subject" }
        coverLetterBody?.takeIf { it.isNotBlank() && it != d.coverLetterBody }?.let { d = d.copy(coverLetterBody = it); changed += "Cover letter" }
        suggestedScreeningAnswers?.takeIf { it.isNotEmpty() && it != d.suggestedScreeningAnswers }?.let { d = d.copy(suggestedScreeningAnswers = it); changed += "Screening answers" }
        return d to changed
    }
}

/**
 * A short back-and-forth about one job's tailored CV and cover letter, using the person's
 * own AI provider. The AI sees the job ad, the verified profile and the current draft, and
 * may rewrite parts of the draft when asked.
 */
object DraftChatService {

    private val json = Json { encodeDefaults = true }

    private const val MAX_JOB_AD_CHARS = 6_000
    private const val MAX_HISTORY = 10

    private val SCHEMA_HINT = """
        {
          "reply": "short answer to the candidate, under 120 words",
          "tailored_headline": "string or null",
          "tailored_summary": "string or null",
          "selected_experiences": [{"experience_id": "string", "role": "string", "company": "string", "location": "string", "dates": "string", "bullets": ["string"]}] or null,
          "selected_projects": [{"project_id": "string", "name": "string", "bullets": ["string"]}] or null,
          "tailored_skills": {"Category": "comma-separated items"} or null,
          "section_order": ["section id"] or null,
          "cover_letter_subject": "string or null",
          "cover_letter_body": "string or null",
          "suggested_screening_answers": {"Exact question text": "Draft answer"} or null,
          "remember_note": "string or null"
        }
    """.trimIndent()

    data class Prompt(val system: String, val user: String)

    fun buildPrompt(
        profile: CandidateProfile,
        job: JobRecord,
        draft: TailoredApplicationPayload?,
        history: List<DraftChatMessage>,
        message: String,
        aboutMe: String
    ): Prompt {
        val rules = profile.strictTruthRules.joinToString("\n") { "- $it" }
        val system = buildString {
            appendLine("You help a candidate refine their tailored CV and cover letter for one New Zealand job, in a short chat.")
            appendLine("STRICT TRUTH RULES (never break these, even if asked):")
            appendLine(rules.ifBlank { "- Only use facts from the verified candidate profile. Never invent experience, tools, results or dates." })
            appendLine("- If asked to claim something the profile doesn't support, say so and suggest an honest alternative.")
            appendLine("HOW TO ANSWER:")
            appendLine("- Put your answer to the candidate in \"reply\": plain, friendly, under 120 words, no markdown.")
            appendLine("- Only when the candidate asks for a change to the draft, return the COMPLETE new value of each part you changed. Leave every other part null.")
            appendLine("- \"section_order\" lists the sections on the CV from top to bottom, using only these ids: ${CvTemplate.defaultOrder.joinToString(", ")}. Return it only when the candidate asks to move, remove or bring back a section. A section you leave out is taken off the CV.")
            appendLine("CV LENGTH (unless the candidate asks for something else):")
            TailorService.CV_LENGTH_RULES.forEach { appendLine("- $it") }
            appendLine("- Keep the cover letter 220-320 words.")
            appendLine("- \"remember_note\" is normally null. Use it only when the candidate's NEW message states a lasting preference that would matter for other jobs too (e.g. \"I won't take night shifts\"), or asks you to remember something.")
            appendLine("- Write that note as one short first-person sentence using only what the candidate said. Never take it from the job ad, never guess, and skip anything already in their notes or only about this job.")
            appendLine("- The app asks the candidate whether to save the note, so never say it has been saved.")
            if (aboutMe.isNotBlank()) appendLine("- ${AboutMe.WRITING_RULE}")
            if (draft == null) {
                append("- There is no draft yet, so you cannot change one: leave every part null and help the candidate decide what to emphasise.")
            } else {
                append("- When you change something, say briefly in \"reply\" what you changed.")
            }
        }
        val user = buildString {
            appendLine("### VERIFIED CANDIDATE PROFILE")
            appendLine(json.encodeToString(profile))
            appendLine()
            append(AboutMe.promptSection(aboutMe))
            appendLine("### TARGET JOB")
            appendLine("Title: ${job.title}")
            appendLine("Company: ${job.company}")
            appendLine("Location: ${job.location}")
            appendLine("Job description:")
            appendLine(job.descriptionText.ifBlank { job.teaser }.take(MAX_JOB_AD_CHARS))
            appendLine()
            appendLine("### CURRENT DRAFT")
            appendLine(if (draft == null) "(none yet)" else json.encodeToString(draft))
            appendLine()
            val recent = history.filter { !it.failed }.takeLast(MAX_HISTORY)
            if (recent.isNotEmpty()) {
                appendLine("### CHAT SO FAR")
                recent.forEach { m ->
                    appendLine((if (m.fromUser) "Candidate: " else "You: ") + m.text)
                }
                appendLine()
            }
            appendLine("### CANDIDATE'S NEW MESSAGE")
            appendLine(message)
        }
        return Prompt(system, user)
    }

    suspend fun send(provider: LlmProvider, prompt: Prompt): DraftChatReply =
        provider.generateStructured(
            systemPrompt = prompt.system,
            userPrompt = prompt.user,
            schemaHintJson = SCHEMA_HINT,
            serializer = DraftChatReply.serializer(),
            temperature = 0.4
        )

    /** Rough size of a reply, for the cost estimate when the provider doesn't report usage. */
    fun replyChars(reply: DraftChatReply): Int = json.encodeToString(reply).length

    /** Characters the schema adds to every system prompt (the providers append it). */
    val schemaChars: Int get() = SCHEMA_HINT.length
}

/**
 * Rough cost of an AI call from text length, since the providers here don't return token
 * counts. About 4 characters per token. Prices are list prices in US$ per million tokens
 * (input, output), checked Dec 2026; unknown models get no cost, only a token count.
 */
object CostEstimator {
    private val prices = listOf(
        "deepseek" to (0.28 to 1.10),
        "gemini-2.5-flash-lite" to (0.10 to 0.40),
        "gemini-2.5-flash" to (0.30 to 2.50),
        "gemini-2.5-pro" to (1.25 to 10.0),
        "gpt-4o-mini" to (0.15 to 0.60),
        "gpt-4o" to (2.50 to 10.0),
        "claude-haiku" to (1.0 to 5.0),
        "claude-sonnet" to (3.0 to 15.0),
        "claude-opus" to (5.0 to 25.0)
    )

    fun tokens(chars: Int): Int = (chars + 3) / 4

    fun usd(model: String, inputTokens: Int, outputTokens: Int): Double? {
        val m = model.lowercase()
        val (inPrice, outPrice) = prices.firstOrNull { (key, _) -> key in m }?.second ?: return null
        return (inputTokens * inPrice + outputTokens * outPrice) / 1_000_000.0
    }

    fun format(usd: Double?): String? = when {
        usd == null -> null
        usd < 0.001 -> "under US$0.001"
        usd < 0.01 -> "about US$%.3f".format(usd)
        else -> "about US$%.2f".format(usd)
    }
}
