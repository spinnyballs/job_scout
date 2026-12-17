package com.jobscout.android.domain

import android.content.Context
import com.jobscout.android.data.AboutMeStore
import com.jobscout.android.data.ConfigRepository
import com.jobscout.android.data.JobDatabase
import com.jobscout.android.data.JobStore
import com.jobscout.android.model.JobRecord
import com.jobscout.android.model.TailoredApplicationPayload
import com.jobscout.android.network.LlmProviderRegistry
import com.jobscout.android.pdf.WebViewPdfRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/** The stages of making a tailored CV and cover letter, shown as progress in the app. */
enum class TailorStep { WRITING, BUILDING_CV, BUILDING_COVER_LETTER, SAVING }

/**
 * AI tailoring for one job: one paid LLM call for the tailored CV and cover letter text,
 * then local A4 PDF rendering. Runs inside [com.jobscout.android.work.TailorWorker].
 */
class TailorRunner(context: Context) {

    private val app = context.applicationContext
    private val configRepo = ConfigRepository(app)

    private suspend fun <T> onDb(block: JobDatabase.() -> T): T = JobStore.use(app, block)

    sealed interface Outcome {
        val message: String

        /** Text saved and PDFs built. */
        data class Done(override val message: String) : Outcome

        /** The paid text is saved, but the PDFs could not be built. */
        data class TextOnly(override val message: String) : Outcome

        data class Failed(override val message: String) : Outcome
    }

    /**
     * @param requestedAt when the user asked for this run. If the work is re-run after
     * Android stopped it and the text was already saved since then, the saved text is
     * reused instead of paying for the LLM call again.
     * @param onTextSaved called once the tailored text is in the database, before PDFs.
     */
    suspend fun tailor(
        jobId: Long,
        extraAngle: String,
        requestedAt: Instant,
        isRetry: Boolean,
        onTextSaved: suspend (JobRecord) -> Unit = {},
        onStep: suspend (TailorStep) -> Unit = {}
    ): Outcome {
        val rec = onDb { getJob(jobId) } ?: return Outcome.Failed("Tailoring failed: job not found")
        var savedPayload = false
        return try {
            val savedSinceRequest = rec.tailoredPackage != null &&
                runCatching { !Instant.parse(rec.statusUpdatedAt).isBefore(requestedAt) }.getOrDefault(false)

            val (payload, modelName) = if (isRetry && savedSinceRequest) {
                rec.tailoredPackage!! to (rec.tailoredModelUsed ?: "saved")
            } else {
                val provider = LlmProviderRegistry.create(configRepo.loadConfig().llm, configRepo)
                val profile = configRepo.loadProfile()
                profile.requireName() // before paying for the AI call
                val qa = onDb { listQaEntries() }
                val generated = TailorService.generateTailoredPackage(provider, profile, rec, qa, AboutMeStore(app).load(), extraAngle)
                val model = provider.currentModelName()

                // Phase 1: Immediately persist the tailored JSON in SQLite BEFORE rendering PDFs
                // so a WebView or background interruption never loses a billed LLM response.
                // NonCancellable: pressing Stop right as the AI answers must not drop paid text.
                withContext(NonCancellable) {
                    onDb {
                        saveTailoredPackage(
                            jobId = jobId,
                            payload = generated,
                            modelUsed = model,
                            cvPdfPath = rec.cvPdfPath,
                            clPdfPath = rec.coverLetterPdfPath
                        )
                    }
                }
                generated to model
            }
            savedPayload = true
            onTextSaved(rec)

            // Phase 2: Render A4 PDFs locally from the saved payload
            renderPdfs(rec, payload, modelName, onStep)
            Outcome.Done("Tailored PDFs saved to Downloads/JobScout: ${rec.title}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (savedPayload) {
                Outcome.TextOnly(
                    "Tailored text saved! PDF render interrupted (${e.message}) — tap 'Build PDFs (No AI Call)'."
                )
            } else {
                Outcome.Failed("Tailoring failed (${rec.title.take(22)}): ${e.message}")
            }
        }
    }

    /** Builds the CV and cover letter PDFs from tailored text, with no AI call. */
    suspend fun renderPdfs(
        rec: JobRecord,
        payload: TailoredApplicationPayload,
        modelUsed: String,
        onStep: suspend (TailorStep) -> Unit = {}
    ) {
        val profile = configRepo.loadProfile()
        profile.requireName()
        val outDir = File(app.filesDir, "artifacts/${artifactFolderName(rec)}")
        withContext(Dispatchers.IO) { outDir.mkdirs() }

        val baseName = "${TailorService.slugify(profile.fullName)}_${TailorService.slugify(rec.company)}_${TailorService.slugify(rec.title)}"
        val cvFileName = "${baseName}_CV.pdf"
        val clFileName = "${baseName}_Cover_Letter.pdf"

        val cvHtml = TailorService.renderCvHtml(profile, payload)
        val clHtml = TailorService.renderCoverLetterHtml(profile, payload, rec.title, rec.company)

        val cvPdf = File(outDir, cvFileName)
        val clPdf = File(outDir, clFileName)

        onStep(TailorStep.BUILDING_CV)
        WebViewPdfRenderer.renderHtmlToPdf(app, cvHtml, cvPdf)
        onStep(TailorStep.BUILDING_COVER_LETTER)
        WebViewPdfRenderer.renderHtmlToPdf(app, clHtml, clPdf)

        onStep(TailorStep.SAVING)
        withContext(Dispatchers.IO) {
            WebViewPdfRenderer.copyToDownloads(app, cvPdf, cvFileName)
            WebViewPdfRenderer.copyToDownloads(app, clPdf, clFileName)
        }

        onDb {
            saveTailoredPackage(
                jobId = rec.id,
                payload = payload,
                modelUsed = modelUsed,
                cvPdfPath = cvPdf.absolutePath,
                clPdfPath = clPdf.absolutePath
            )
        }
    }

    companion object {
        fun artifactFolderName(rec: JobRecord) =
            "job_${rec.id}_${TailorService.slugify(rec.company)}_${TailorService.slugify(rec.title)}"
    }
}
