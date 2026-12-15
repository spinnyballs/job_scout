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

    override suspend fun getForegroundInfo(): ForegroundInfo = notification("Writing tailored CV & cover letter...")

    override suspend fun doWork(): Result {
        setProgress(workDataOf(KEY_STAGE to STAGE_LLM))
        startForeground("Writing tailored CV & cover letter...")

        val outcome = TailorRunner(applicationContext).tailor(
            jobId = jobId,
            extraAngle = inputData.getString(KEY_ANGLE).orEmpty(),
            requestedAt = Instant.ofEpochMilli(inputData.getLong(KEY_REQUESTED_AT, 0L)),
            isRetry = runAttemptCount > 0
        ) {
            setProgress(workDataOf(KEY_STAGE to STAGE_PDF))
            startForeground("Building PDFs...")
        }

        WorkNotifications.showTailorResult(applicationContext, jobId, outcome.message)
        return Result.success(
            workDataOf(
                KEY_MESSAGE to outcome.message.take(500),
                KEY_JOB_ID to jobId
            )
        )
    }

    /** See [ScanWorker]: Android 12+ can refuse a foreground start from the background. */
    private suspend fun startForeground(text: String) {
        try {
            setForeground(notification(text))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun notification(text: String): ForegroundInfo =
        WorkNotifications.progressInfo(
            applicationContext,
            WorkNotifications.ID_TAILOR_PROGRESS,
            title = "AI tailoring: ${jobTitle.take(40)}".trimEnd(' ', ':'),
            text = text
        )

    companion object {
        /** All tailoring requests share one chain so they run one after another. */
        private const val UNIQUE_QUEUE = "tailor_queue"
        const val TAG = "tailor"
        private const val TAG_JOB_PREFIX = "tailor_job_"

        private const val KEY_JOB_ID = "job_id"
        private const val KEY_JOB_TITLE = "job_title"
        private const val KEY_ANGLE = "extra_angle"
        private const val KEY_REQUESTED_AT = "requested_at"
        private const val KEY_STAGE = "stage"
        private const val KEY_MESSAGE = "message"

        const val STAGE_LLM = "llm"
        const val STAGE_PDF = "pdf"

        fun enqueue(context: Context, jobId: Long, jobTitle: String, extraAngle: String) {
            val request = OneTimeWorkRequestBuilder<TailorWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(TAG)
                .addTag("$TAG_JOB_PREFIX$jobId")
                .setInputData(
                    workDataOf(
                        KEY_JOB_ID to jobId,
                        KEY_JOB_TITLE to jobTitle.take(120),
                        // Data is capped at 10 KB in total.
                        KEY_ANGLE to extraAngle.take(4_000),
                        KEY_REQUESTED_AT to System.currentTimeMillis()
                    )
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        /** The job a tailoring request is for, from its tags (input data isn't in WorkInfo). */
        fun jobIdOf(info: WorkInfo): Long? =
            info.tags.firstOrNull { it.startsWith(TAG_JOB_PREFIX) }
                ?.removePrefix(TAG_JOB_PREFIX)?.toLongOrNull()

        fun stageOf(info: WorkInfo): String? = info.progress.getString(KEY_STAGE)

        fun messageOf(info: WorkInfo): String? = info.outputData.getString(KEY_MESSAGE)
    }
}
