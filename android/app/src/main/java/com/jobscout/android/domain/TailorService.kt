package com.jobscout.android.domain

import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.JobRecord
import com.jobscout.android.model.LLMFitAnalysis
import com.jobscout.android.model.QABankEntry
import com.jobscout.android.model.TailoredApplicationPayload
import com.jobscout.android.model.TailoredExperienceBlock
import com.jobscout.android.model.TailoredProjectBlock
import com.jobscout.android.network.LlmProvider
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

object TailorService {

    private val json = Json { prettyPrint = true; encodeDefaults = true }

    /** Shared with the job chat, so a chat edit doesn't shrink the CV again. */
    val CV_LENGTH_RULES = listOf(
        "The CV may run to TWO A4 pages. Use the space for real detail from the profile, and never pad, repeat or invent to fill it: a shorter CV is right when the profile is short.",
        "List EVERY project in the profile, most relevant to this job first. Give the relevant ones 3-5 full bullets and the others 1-2.",
        "Include every role in the profile that helps, with 3-6 full bullets each. A full bullet says what the candidate did, how and with which tools, and the result if the profile gives one."
    )

    private val FIT_SCHEMA_HINT = """
        {
          "fit_score": 0..100,
          "verdict": "Strong Apply | Worth Applying | Stretch | Skip",
          "role_angle": "string",
          "strengths": ["string"],
          "gaps_and_risks": ["string"],
          "recommended_projects": ["string"],
          "rationale": "string"
        }
    """.trimIndent()

    private val TAILOR_SCHEMA_HINT = """
        {
          "tailored_headline": "string",
          "tailored_summary": "string",
          "selected_experiences": [
            {"experience_id": "string", "role": "string", "company": "string", "location": "string", "dates": "string", "bullets": ["string"]}
          ],
          "selected_projects": [
            {"project_id": "string", "name": "string", "bullets": ["string"]}
          ],
          "tailored_skills": {"Category": "comma-separated items"},
          "section_order": ["section id"],
          "cover_letter_subject": "string",
          "cover_letter_body": "string",
          "suggested_screening_answers": {"Exact question text": "Draft answer"},
          "truth_audit_notes": ["string"]
        }
    """.trimIndent()

    /** Tells the AI how to fill in "section_order". The profile summary always comes first. */
    val SECTION_ORDER_RULE: String
        get() = "\"section_order\" is the order of the CV's sections after the profile summary. " +
            "Use each of these ids exactly once: ${CvTemplate.movable.joinToString(", ") { it.id }}. ${CvTemplate.aiGuidance}"

    suspend fun analyzeFit(
        provider: LlmProvider,
        profile: CandidateProfile,
        job: JobRecord,
        aboutMe: String
    ): LLMFitAnalysis {
        val systemPrompt = "You are a candid, technically sharp Electrical & Electronics Engineering hiring advisor in New Zealand. " +
            "Assess candidate fit strictly against the provided Verified Candidate Profile. " +
            "Do NOT exaggerate or assume unstated experience. Note gaps honestly (e.g., if the job asks for 5+ yrs " +
            "commercial experience, EWRB licence, or specialized tools not in the candidate's profile). " +
            "If the candidate's own notes rule something out (such as hours, pay or type of work), say clearly where this job conflicts with them."

        val userPrompt = buildString {
            appendLine("### VERIFIED CANDIDATE PROFILE (JSON)")
            appendLine(json.encodeToString(profile))
            appendLine()
            append(AboutMe.promptSection(aboutMe))
            appendLine("### TARGET JOB")
            appendLine("Title: ${job.title}")
            appendLine("Company: ${job.company}")
            appendLine("Location: ${job.location}")
            appendLine("Work Type: ${job.workType}")
            appendLine("Salary Label: ${job.salaryLabel.ifBlank { "Not disclosed" }}")
            appendLine("Estimated Band: ${job.salaryEstMin} - ${job.salaryEstMax}")
            appendLine()
            appendLine("Full Job Description:")
            appendLine(job.descriptionText.ifBlank { job.teaser })
        }

        return provider.generateStructured(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            schemaHintJson = FIT_SCHEMA_HINT,
            serializer = LLMFitAnalysis.serializer(),
            temperature = 0.2
        )
    }

    suspend fun generateTailoredPackage(
        provider: LlmProvider,
        profile: CandidateProfile,
        job: JobRecord,
        qaEntries: List<QABankEntry>,
        aboutMe: String,
        extraAngle: String = ""
    ): TailoredApplicationPayload {
        val rulesBlock = profile.strictTruthRules.joinToString("\n") { "- $it" }
        val systemPrompt = buildString {
            appendLine("You are crafting a precision-tailored engineering CV, cover letter, and screening-question draft for a New Zealand engineering role.")
            appendLine("STRICT ANTI-HALLUCINATION RULES:")
            appendLine(rulesBlock)
            CV_LENGTH_RULES.forEach { appendLine("- $it") }
            if (aboutMe.isNotBlank()) appendLine("- ${AboutMe.WRITING_RULE}")
            appendLine("- $SECTION_ORDER_RULE")
            append("- Cover letter must be crisp, human, specific to the employer's actual product/domain, and 220–320 words.")
        }

        val qaSummary = qaEntries.map {
            mapOf("key" to it.canonicalKey, "pattern" to it.questionPattern, "answer" to it.answer)
        }

        val userPrompt = buildString {
            appendLine("### VERIFIED CANDIDATE PROFILE")
            appendLine(json.encodeToString(profile))
            appendLine()
            append(AboutMe.promptSection(aboutMe))
            appendLine("### CANONICAL SCREENING Q&A MEMORY BANK")
            appendLine(json.encodeToString(qaSummary))
            appendLine()
            appendLine("### TARGET JOB")
            appendLine("Title: ${job.title}")
            appendLine("Company: ${job.company}")
            appendLine("Location: ${job.location}")
            appendLine("Screening Questions on Form: ${json.encodeToString(job.screeningQuestions)}")
            appendLine("Candidate Guidance / Angle: ${extraAngle.ifBlank { "Emphasize best authentic overlap with this role." }}")
            appendLine()
            appendLine("Job Description:")
            appendLine(job.descriptionText.ifBlank { job.teaser })
        }

        return provider.generateStructured(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            schemaHintJson = TAILOR_SCHEMA_HINT,
            serializer = TailoredApplicationPayload.serializer(),
            temperature = 0.25
        ).let {
            it.copy(
                selectedProjects = withAllProjects(it.selectedProjects, profile),
                sectionOrder = CvTemplate.orderFromAi(it.sectionOrder)
            )
        }
    }

    /**
     * The AI's chosen projects, then any from the profile it left out with their own bullets,
     * so every project is always on the CV.
     */
    fun withAllProjects(picked: List<TailoredProjectBlock>, profile: CandidateProfile): List<TailoredProjectBlock> {
        fun key(name: String) = name.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        val ids = picked.map { it.projectId }.toSet()
        val names = picked.map { key(it.name) }.toSet()
        return picked + profile.projects
            .filter { it.id !in ids && key(it.name) !in names }
            .map { TailoredProjectBlock(projectId = it.id, name = it.name, bullets = it.bullets) }
    }

    /** The whole profile as it is written, for a CV that isn't aimed at one job. */
    fun generalPackage(profile: CandidateProfile) = TailoredApplicationPayload(
        tailoredHeadline = profile.headline,
        tailoredSummary = profile.baseSummary,
        selectedExperiences = profile.experiences.map {
            TailoredExperienceBlock(it.id, it.role, it.company, it.location, it.dates, it.bullets)
        },
        selectedProjects = withAllProjects(emptyList(), profile),
        tailoredSkills = profile.skills.mapValues { (_, items) -> items.joinToString(", ") }
    )

    private val AUDIT_SCHEMA_HINT = """
        {
          "overall_feedback": "2-3 sentence candid assessment of profile completeness",
          "missing_skills_from_projects": ["Tool or skill already evident in projects/experience but missing from skills list"],
          "market_gap_suggestions": ["Skill/tool/keyword frequently requested in target jobs that candidate should add ONLY if they actually have it"],
          "bullet_improvements": ["Specific suggestion to quantify or clarify a bullet"],
          "suggested_bio_tweak": "Optional sharper 3-4 sentence base summary/bio"
        }
    """.trimIndent()

    suspend fun auditProfile(
        provider: LlmProvider,
        profile: CandidateProfile,
        recentJobs: List<JobRecord>
    ): com.jobscout.android.model.ProfileAuditSuggestions {
        val systemPrompt = "You are a candid Electrical & Electronics Engineering career advisor in New Zealand. " +
            "Review the candidate's Master Profile (bio, experiences, projects, and skills) against their recent target jobs. " +
            "Identify skills/tools they already used in projects or work that are missing from their Skills section, " +
            "surface common target-job keywords they might have forgotten to list (only suggest adding if they genuinely have them), " +
            "and recommend specific bullet improvements."

        val jobSnippets = recentJobs.take(15).joinToString("\n") { j ->
            "- ${j.title} @ ${j.company} (Score ${j.score}): ${j.descriptionText.take(350).replace('\n', ' ')}"
        }

        val userPrompt = buildString {
            appendLine("### CANDIDATE MASTER PROFILE (JSON)")
            appendLine(json.encodeToString(profile))
            appendLine()
            if (jobSnippets.isNotBlank()) {
                appendLine("### RECENT TARGET JOBS ON SEEK")
                appendLine(jobSnippets)
            }
        }

        return provider.generateStructured(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            schemaHintJson = AUDIT_SCHEMA_HINT,
            serializer = com.jobscout.android.model.ProfileAuditSuggestions.serializer(),
            temperature = 0.25
        )
    }

    private val EXTRACT_JD_SCHEMA_HINT = """
        {
          "title": "string",
          "company": "string",
          "location": "string",
          "work_type": "string",
          "work_arrangement": "string",
          "salary_label": "string",
          "salary_est_min": 90000,
          "salary_est_max": 110000,
          "bullet_points": ["string"],
          "screening_questions": ["string"]
        }
    """.trimIndent()

    suspend fun extractJdMetadata(
        provider: LlmProvider,
        cleanText: String,
        url: String = ""
    ): com.jobscout.android.model.ExtractedJDMetadata {
        val systemPrompt = "Extract structured metadata from the pasted job posting. " +
            "Only extract values explicitly present in the text; leave missing fields empty or null."
        val userPrompt = "URL: ${url.trim().ifBlank { "N/A" }}\n\nJOB POSTING TEXT:\n${cleanText.take(8000)}"
        return provider.generateStructured(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            schemaHintJson = EXTRACT_JD_SCHEMA_HINT,
            serializer = com.jobscout.android.model.ExtractedJDMetadata.serializer(),
            temperature = 0.1
        )
    }

    fun slugify(text: String): String =
        text.replace(Regex("[^a-zA-Z0-9]+"), "_").trim('_').take(48).ifEmpty { "role" }

    private fun esc(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    /** The start of a page: the stylesheet, then the name, headline and contact details. */
    private fun pageStart(profile: CandidateProfile, kind: String, css: String, headline: String): String {
        val contact = listOf(
            "Phone" to profile.phone, "Email" to profile.email, "Location" to profile.location,
            "LinkedIn" to profile.linkedin, "Web" to profile.website
        ).filter { it.second.isNotBlank() }
            .joinToString("\n") { (label, value) -> "    <div><b>$label:</b> ${esc(value.trim())}</div>" }
        return """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<title>${esc(profile.fullName)} - $kind</title>
<style>
$css
</style>
</head>
<body>
<header>
  <div>
    <h1>${esc(profile.fullName)}</h1>
${if (headline.isNotBlank()) "    <div class=\"headline\">${esc(headline.trim())}</div>" else ""}
  </div>
  <div class="contact">
$contact
  </div>
</header>"""
    }

    private fun bulletList(bullets: List<String>): String {
        val items = bullets.filter { it.isNotBlank() }
        return if (items.isEmpty()) "" else "<ul>${items.joinToString("") { "<li>${esc(it)}</li>" }}</ul>"
    }

    /**
     * The CV as one HTML page. The sections are separate blocks laid out in the order saved
     * with the draft; a block with nothing in it is left out.
     */
    fun renderCvHtml(profile: CandidateProfile, tailored: TailoredApplicationPayload): String {
        val experience = tailored.selectedExperiences.joinToString("\n") { exp ->
            val org = listOf(exp.company, exp.location).filter { it.isNotBlank() }.joinToString(", ") { esc(it) }
            """<div class="entry">
  <div class="head"><div><span class="role">${esc(exp.role)}</span>${if (org.isNotEmpty()) ", <span class=\"org\">$org</span>" else ""}</div><div class="dates">${esc(exp.dates)}</div></div>
  ${bulletList(exp.bullets)}
</div>"""
        }

        val education = profile.education.filter { ed -> ed.values.any { it.isNotBlank() } }.joinToString("\n") { ed ->
            fun line(key: String, cls: String) =
                ed[key]?.takeIf { it.isNotBlank() }?.let { "\n  <div class=\"$cls\">${esc(it)}</div>" } ?: ""
            """<div class="entry">
  <div class="head"><div class="role">${esc(ed["degree"] ?: "")}</div><div class="dates">${esc(ed["dates"] ?: "")}</div></div>${line("institution", "org")}${line("details", "sub")}
</div>"""
        }

        val otherProjects = profile.additionalProjects.filter { it.isNotBlank() }
        val projects = (
            tailored.selectedProjects.map { proj ->
                """<div class="entry">
  <div class="role">${esc(proj.name)}</div>
  ${bulletList(proj.bullets)}
</div>"""
            } + if (otherProjects.isEmpty()) emptyList() else listOf(
                "<div class=\"entry sub\"><b>Other projects:</b> ${esc(otherProjects.joinToString(", "))}</div>"
            )
            ).joinToString("\n")

        val skillRows = tailored.tailoredSkills.entries.filter { it.value.isNotBlank() }
            .joinToString("\n") { (cat, value) -> "  <tr><td class=\"k\">${esc(cat)}</td><td>${esc(value)}</td></tr>" }

        val blocks = mapOf(
            "profile" to if (tailored.tailoredSummary.isBlank()) "" else "<p>${esc(tailored.tailoredSummary)}</p>",
            "experience" to experience,
            "education" to education,
            "projects" to projects,
            "skills" to if (skillRows.isEmpty()) "" else "<table>\n$skillRows\n</table>"
        )
        val sections = CvTemplate.orderForPage(tailored.sectionOrder).mapNotNull { id ->
            val block = blocks[id].orEmpty()
            if (block.isBlank()) null
            else "<section>\n<h2><span>${esc(CvTemplate.title(id))}</span></h2>\n<div class=\"body\">\n$block\n</div>\n</section>"
        }.joinToString("\n\n")

        val strip = listOf("Work rights" to profile.workRights, "Languages" to profile.languages)
            .filter { it.second.isNotBlank() }
            .joinToString("") { (label, value) -> "<span><b>$label:</b> ${esc(value.trim())}</span>" }

        return """${pageStart(profile, "CV", CvTemplate.cvCss, tailored.tailoredHeadline)}
${if (strip.isNotEmpty()) "<div class=\"strip\">$strip</div>" else ""}

$sections
</body>
</html>"""
    }

    private val CLOSING_PREFIX_RE = Regex(
        "^(?:(?:kind|warm|best|many)\\s+(?:regards|wishes)|regards|yours\\s+(?:sincerely|faithfully|truly)|sincerely|respectfully|thanks(?:\\s+again)?)[,!.]*",
        RegexOption.IGNORE_CASE
    )

    private fun splitCoverLetterSections(bodyText: String, fullName: String): Triple<String, List<String>, String> {
        val raw = bodyText.replace("\r\n", "\n").trim()
        if (raw.isEmpty()) return Triple("Dear Hiring Manager,", emptyList(), "Kind regards,")

        val paragraphs = raw.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        var salutation = "Dear Hiring Manager,"
        var closing = "Kind regards,"

        if (paragraphs.isNotEmpty()) {
            val firstLines = paragraphs[0].split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (firstLines.isNotEmpty() && Regex("^(?:dear|hi|hello|to\\s+(?:whom|the))\\b.{0,80}$", RegexOption.IGNORE_CASE).matches(firstLines[0])) {
                salutation = firstLines[0].trimEnd(',', ':', '.') + ","
                if (firstLines.size > 1) {
                    paragraphs[0] = firstLines.drop(1).joinToString(" ")
                } else {
                    paragraphs.removeAt(0)
                }
            }
        }

        val nameNorm = fullName.trim().replace(Regex("\\s+"), " ").lowercase()
        // Letters written before the name was filled in are signed with a placeholder.
        val signedNames = setOf(nameNorm, "your name", "name")
        while (paragraphs.isNotEmpty()) {
            val tailLines = paragraphs.last().split("\n").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            if (tailLines.isEmpty()) {
                paragraphs.removeAt(paragraphs.lastIndex)
                continue
            }
            var changed = false
            while (tailLines.isNotEmpty()) {
                val last = tailLines.last()
                val lastNorm = last.lowercase().replace(Regex("[^a-z0-9 ]+"), "").trim()
                if (lastNorm in signedNames ||
                    Regex("^\\+?\\d[\\d\\s\\-()]{6,}$").matches(last) || ("@" in last && last.length < 60 && " " !in last)
                ) {
                    tailLines.removeAt(tailLines.lastIndex)
                    changed = true
                    continue
                }
                val mClose = CLOSING_PREFIX_RE.find(last)
                if (mClose != null && mClose.range.first == 0) {
                    val after = last.substring(mClose.range.last + 1).trim(' ', ',', '.', '!', '-', '\t')
                    val afterNorm = after.lowercase().replace(Regex("[^a-z0-9 ]+"), "").trim()
                    if (after.isEmpty() || afterNorm in signedNames) {
                        closing = mClose.value.trim(' ', ',', '.', '!').replaceFirstChar { it.uppercaseChar() } + ","
                        tailLines.removeAt(tailLines.lastIndex)
                        changed = true
                        continue
                    }
                }
                break
            }
            if (tailLines.isEmpty()) {
                paragraphs.removeAt(paragraphs.lastIndex)
                continue
            }
            if (changed) paragraphs[paragraphs.lastIndex] = tailLines.joinToString(" ")
            break
        }

        val cleaned = paragraphs.map { it.replace(Regex("\\s*\\n\\s*"), " ").trim() }.filter { it.isNotEmpty() }
        return Triple(salutation, cleaned, closing)
    }

    fun renderCoverLetterHtml(
        profile: CandidateProfile,
        tailored: TailoredApplicationPayload,
        jobTitle: String,
        company: String
    ): String {
        val (salutation, paragraphs, closing) = splitCoverLetterSections(tailored.coverLetterBody, profile.fullName)
        val bodyHtml = paragraphs.joinToString("\n") { "<p>${esc(it)}</p>" }
        val cleanCompany = if (company.length > 4 && company == company.uppercase()) {
            company.lowercase().split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
        } else company.trim()

        var subj = tailored.coverLetterSubject.trim()
        subj = when {
            subj.isEmpty() -> "Application: $jobTitle — $cleanCompany"
            !Regex("^(?:application|re)\\b", RegexOption.IGNORE_CASE).containsMatchIn(subj) -> "Re: $subj"
            else -> subj
        }
        val subtitle = tailored.tailoredHeadline.ifBlank { profile.headline }.trim()
        val today = LocalDate.now()
        val monthName = today.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        val dateStr = "${today.dayOfMonth} $monthName ${today.year}"

        return """${pageStart(profile, "Cover Letter", CvTemplate.coverLetterCss, subtitle)}
<div class="date">${esc(dateStr)}</div>
<div class="subject">${esc(subj)}</div>
<div class="salutation">${esc(salutation)}</div>
$bodyHtml
<div class="signoff">
  <div>${esc(closing)}</div>
  <div class="sig-name">${esc(profile.fullName)}</div>
</div>
</body>
</html>"""
    }
}
