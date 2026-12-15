package com.jobscout.android.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jobscout.android.domain.TailorRunner
import com.jobscout.android.domain.TailorStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs AI tailoring for one job outside the UI, so a paid LLM call isn't cut off when the
 * app goes to the background. Requests run one at a time, in the order they were queued.
 *
 * Always returns success, with the outcome message in the output: in a WorkManager chain a
 * failed request would also fail every request queued behind it.
 */
class TailorWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    private val jobId get() = inputData.getLong(KEY_JOB_ID, -1L)
    private val jobTitle get() = inputData.getString(KEY_JOB_TITLE).orEmpty()

    override suspend fun getForegroundInfo(): ForegroundInfo = notification(TailorStep.WRITING)

    override suspend fun doWork(): Result {
        val startedAt = System.currentTimeMillis()
        suspend fun report(step: TailorStep) {
            setProgress(
                workDataOf(
                    KEY_STAGE to stageName(step),
                    KEY_STARTED_AT to startedAt,
                    KEY_STAGE_STARTED_AT to System.currentTimeMillis()
                )
            )
            startForeground(step)
        }

        try {
            report(TailorStep.WRITING)
            val outcome = TailorRunner(applicationContext).tailor(
                jobId = jobId,
                extraAngle = inputData.getString(KEY_ANGLE).orEmpty(),
                requestedAt = Instant.ofEpochMilli(inputData.getLong(KEY_REQUESTED_AT, 0L)),
                isRetry = runAttemptCount > 0,
                onStep = { report(it) }
            )

            WorkNotifications.showTailorResult(applicationContext, jobId, outcome.message)
            return Result.success(
                workDataOf(
                    KEY_MESSAGE to outcome.message.take(500),
                    KEY_JOB_ID to jobId
                )
            )
        } finally {
            if (!isStopped) forgetRequest(applicationContext, jobId)
        }
    }

    /** See [ScanWorker]: Android 12+ can refuse a foreground start from the background. */
    private suspend fun startForeground(step: TailorStep) {
        try {
            setForeground(notification(step))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun notification(step: TailorStep): ForegroundInfo {
        val (number, text) = when (step) {
            TailorStep.WRITING -> 1 to "Step 1 of 3: writing CV and cover letter with AI"
            TailorStep.BUILDING_CV -> 2 to "Step 2 of 3: building the CV PDF"
            TailorStep.BUILDING_COVER_LETTER -> 3 to "Step 3 of 3: building the cover letter PDF"
            TailorStep.SAVING -> 3 to "Step 3 of 3: saving PDFs to Downloads"
        }
        return WorkNotifications.progressInfo(
            applicationContext,
            WorkNotifications.ID_TAILOR_PROGRESS,
            title = "Tailoring: ${jobTitle.take(40)}".trimEnd(' ', ':'),
            text = text,
            // The AI step has no real progress, so it shows as indeterminate.
            progress = if (step == TailorStep.WRITING) null else (number - 1) to 3
        )
    }

    /** What a running request reports while it works, for the in-app progress. */
    data class Progress(val step: TailorStep, val startedAtMs: Long, val stageStartedAtMs: Long)

    /** A queued request, kept on disk so Stop can re-queue the requests behind it. */
    private data class Request(val jobId: Long, val title: String, val angle: String, val requestedAt: Long)

    companion object {
        /** All tailoring requests share one chain so they run one after another. */
        private const val UNIQUE_QUEUE = "tailor_queue"
        const val TAG = "tailor"
        private const val TAG_JOB_PREFIX = "tailor_job_"
        private const val PREFS = "tailor_requests"

        private const val KEY_JOB_ID = "job_id"
        private const val KEY_JOB_TITLE = "job_title"
        private const val KEY_ANGLE = "extra_angle"
        private const val KEY_REQUESTED_AT = "requested_at"
        private const val KEY_STAGE = "stage"
        private const val KEY_STARTED_AT = "started_at"
        private const val KEY_STAGE_STARTED_AT = "stage_started_at"
        private const val KEY_MESSAGE = "message"

        const val STAGE_LLM = "llm"
        const val STAGE_PDF = "pdf"
        private const val STAGE_PDF_COVER_LETTER = "pdf_cover_letter"
        private const val STAGE_SAVING = "saving"

        private fun stageName(step: TailorStep) = when (step) {
            TailorStep.WRITING -> STAGE_LLM
            TailorStep.BUILDING_CV -> STAGE_PDF
            TailorStep.BUILDING_COVER_LETTER -> STAGE_PDF_COVER_LETTER
            TailorStep.SAVING -> STAGE_SAVING
        }

        fun enqueue(context: Context, jobId: Long, jobTitle: String, extraAngle: String) =
            enqueue(context, Request(jobId, jobTitle.take(120), extraAngle.take(4_000), System.currentTimeMillis()))

        private fun enqueue(context: Context, request: Request) {
            rememberRequest(context, request)
            val work = OneTimeWorkRequestBuilder<TailorWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(TAG)
                .addTag("$TAG_JOB_PREFIX${request.jobId}")
                .setInputData(
                    workDataOf(
                        KEY_JOB_ID to request.jobId,
                        KEY_JOB_TITLE to request.title,
                        // Data is capped at 10 KB in total.
                        KEY_ANGLE to request.angle,
                        KEY_REQUESTED_AT to request.requestedAt
                    )
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, work)
        }

        /**
         * Stops tailoring for [jobId], whether it is running or still waiting. In a WorkManager
         * chain, cancelling a request also cancels every request behind it, so those are
         * queued again in their original order.
         */
        suspend fun stop(context: Context, jobId: Long) = withContext(Dispatchers.IO) {
            val wm = WorkManager.getInstance(context)
            val pending = wm.getWorkInfosByTag(TAG).get().filter { !it.state.isFinished }
            val target = pending.firstOrNull { jobIdOf(it) == jobId } ?: return@withContext
            val targetRequest = loadRequest(context, jobId)
            val behind = pending
                .mapNotNull { jobIdOf(it) }
                .filter { it != jobId }
                .distinct()
                .mapNotNull { loadRequest(context, it) }
                .filter { targetRequest == null || it.requestedAt > targetRequest.requestedAt }
                .sortedBy { it.requestedAt }

            if (target.state == WorkInfo.State.RUNNING) {
                // Nothing runs ahead of the running request, so restart the chain from scratch.
                wm.cancelUniqueWork(UNIQUE_QUEUE).result.get()
            } else {
                wm.cancelAllWorkByTag("$TAG_JOB_PREFIX$jobId").result.get()
            }
            forgetRequest(context, jobId)
            // Keep the original request times so a retry still reuses text saved after them.
            behind.forEach { enqueue(context, it) }
        }

        private fun rememberRequest(context: Context, r: Request) {
            val json = JSONObject()
                .put("title", r.title)
                .put("angle", r.angle)
                .put("requested_at", r.requestedAt)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(r.jobId.toString(), json.toString())
                .apply()
        }

        private fun loadRequest(context: Context, jobId: Long): Request? {
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(jobId.toString(), null) ?: return null
            return runCatching {
                val o = JSONObject(raw)
                Request(jobId, o.optString("title"), o.optString("angle"), o.optLong("requested_at"))
            }.getOrNull()
        }

        private fun forgetRequest(context: Context, jobId: Long) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(jobId.toString())
                .apply()
        }

        /** The job a tailoring request is for, from its tags (input data isn't in WorkInfo). */
        fun jobIdOf(info: WorkInfo): Long? =
            info.tags.firstOrNull { it.startsWith(TAG_JOB_PREFIX) }
                ?.removePrefix(TAG_JOB_PREFIX)?.toLongOrNull()

        fun stageOf(info: WorkInfo): String? = info.progress.getString(KEY_STAGE)

        /** Step and timing of a running request, or null before it has reported any. */
        fun progressOf(info: WorkInfo): Progress? {
            if (info.state != WorkInfo.State.RUNNING) return null
            val step = when (stageOf(info)) {
                STAGE_LLM -> TailorStep.WRITING
                STAGE_PDF -> TailorStep.BUILDING_CV
                STAGE_PDF_COVER_LETTER -> TailorStep.BUILDING_COVER_LETTER
                STAGE_SAVING -> TailorStep.SAVING
                else -> return null
            }
            val now = System.currentTimeMillis()
            return Progress(
                step = step,
                startedAtMs = info.progress.getLong(KEY_STARTED_AT, now),
                stageStartedAtMs = info.progress.getLong(KEY_STAGE_STARTED_AT, now)
            )
        }

        fun messageOf(info: WorkInfo): String? = info.outputData.getString(KEY_MESSAGE)
    }
}
