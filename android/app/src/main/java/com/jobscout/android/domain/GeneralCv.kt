package com.jobscout.android.domain

import android.content.Context
import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.pdf.WebViewPdfRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A CV for no particular job: everything in the profile, in the person's own words, with no
 * AI call. It uses the same page design as the tailored CVs.
 */
class GeneralCv(
    private val dir: File,
    private val render: suspend (html: String, out: File) -> Unit,
    private val copyToDownloads: (File) -> Unit
) {
    constructor(context: Context) : this(
        dir = File(context.applicationContext.filesDir, "artifacts/general_cv"),
        render = { html, out -> WebViewPdfRenderer.renderHtmlToPdf(context.applicationContext, html, out) },
        copyToDownloads = { WebViewPdfRenderer.copyToDownloads(context.applicationContext, it, it.name) }
    )

    /** The saved PDF, built again first if the profile or the page design has changed since. */
    suspend fun upToDatePdf(profile: CandidateProfile): File {
        profile.requireName()
        val html = TailorService.renderCvHtml(profile, TailorService.generalPackage(profile))
        val pdf = File(dir, "${TailorService.slugify(profile.fullName)}_CV.pdf")
        // What the PDF was built from. Written last, so a build that stopped halfway is redone.
        val builtFrom = File(dir, "built_from.html")

        val current = withContext(Dispatchers.IO) { pdf.exists() && builtFrom.exists() && builtFrom.readText() == html }
        if (current) return pdf

        withContext(Dispatchers.IO) {
            dir.deleteRecursively()
            dir.mkdirs()
        }
        render(html, pdf)
        withContext(Dispatchers.IO) {
            copyToDownloads(pdf)
            builtFrom.writeText(html)
        }
        return pdf
    }
}
