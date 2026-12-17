package com.jobscout.android.work

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jobscout.android.data.ConfigRepository
import com.jobscout.android.domain.JobScanner
import com.jobscout.android.model.ScanProgress
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs a job scan outside the UI so Android doesn't stop it when the app goes to the
 * background. Shows an ongoing notification while it runs and reports [ScanProgress]
 * through WorkManager progress, which the UI observes with [scanProgressOf].
 */
class ScanWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    private var lastNotifiedAt = 0L

    override suspend fun getForegroundInfo(): ForegroundInfo =
        WorkNotifications.progressInfo(
            applicationContext, WorkNotifications.ID_SCAN_PROGRESS,
            "Scanning for jobs", "Starting scan..."
        )

    override suspend fun doWork(): Result {
        startForeground(ScanProgress(isRunning = true, stage = "searching", message = "Starting scan..."))

        val cfg = ConfigRepository(applicationContext).loadConfig()
        val maxProbes = inputData.getInt(KEY_MAX_PROBES, 6)
        val final = JobScanner(applicationContext).run(cfg, maxProbes) { p ->
            setProgress(p.toData())
            updateNotification(p)
        }

        WorkNotifications.showScanResult(applicationContext, final.message, failed = final.stage == "error")
        // A failed scan still "succeeds" as work: the error is in the output for the UI to show.
        return Result.success(
            Data.Builder()
                .putAll(final.toData())
                .putLong(KEY_FINISHED_AT, System.currentTimeMillis())
                .build()
        )
    }

    /**
     * Promotes the work to a foreground service so it can run past the normal limits.
     * Android 12+ can refuse this if the app is already in the background; the scan
     * then carries on as an expedited job without the notification.
     */
    private suspend fun startForeground(p: ScanProgress) {
        try {
            setForeground(notificationFor(p))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun updateNotification(p: ScanProgress) {
        val now = SystemClock.elapsedRealtime()
        // Android drops notification updates sent faster than a few per second.
        if (now - lastNotifiedAt < NOTIFY_INTERVAL_MS && p.isRunning) return
        lastNotifiedAt = now
        startForeground(p)
    }

    private fun notificationFor(p: ScanProgress): ForegroundInfo {
        val bar = when (p.stage) {
            "searching" -> p.queriesDone to p.queriesTotal
            else -> null
        }
        return WorkNotifications.progressInfo(
            applicationContext,
            WorkNotifications.ID_SCAN_PROGRESS,
            title = "Scanning for jobs · ${p.newJobs} new",
            text = p.message,
            progress = bar,
            cancelIntent = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        )
    }

    companion object {
        const val UNIQUE_NAME = "job_scan"
        private const val KEY_MAX_PROBES = "max_probes"
        private const val NOTIFY_INTERVAL_MS = 1_000L

        private const val KEY_RUNNING = "running"
        private const val KEY_STAGE = "stage"
        private const val KEY_MESSAGE = "message"
        private const val KEY_QUERIES_DONE = "queries_done"
        private const val KEY_QUERIES_TOTAL = "queries_total"
        private const val KEY_FETCHED = "fetched"
        private const val KEY_NEW = "new_jobs"
        private const val KEY_DETAILS = "details_done"
        private const val KEY_SALARIES = "salaries_done"
        private const val KEY_ERRORS = "errors"
        private const val KEY_FINISHED_AT = "finished_at"

        /** Starts a scan unless one is already running (replaces the old in-memory scan lock). */
        fun enqueue(context: Context, maxAutoSalaryProbes: Int) {
            val request = OneTimeWorkRequestBuilder<ScanWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(workDataOf(KEY_MAX_PROBES to maxAutoSalaryProbes))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
        }

        /** WorkManager data is capped at 10 KB, so only the last few errors are kept. */
        private fun ScanProgress.toData(): Data = workDataOf(
            KEY_RUNNING to isRunning,
            KEY_STAGE to stage,
            KEY_MESSAGE to message.take(300),
            KEY_QUERIES_DONE to queriesDone,
            KEY_QUERIES_TOTAL to queriesTotal,
            KEY_FETCHED to fetched,
            KEY_NEW to newJobs,
            KEY_DETAILS to detailsDone,
            KEY_SALARIES to salariesDone,
            KEY_ERRORS to errors.takeLast(10).map { it.take(200) }.toTypedArray()
        )

        private fun Data.toScanProgress(): ScanProgress = ScanProgress(
            isRunning = getBoolean(KEY_RUNNING, false),
            stage = getString(KEY_STAGE) ?: "idle",
            message = getString(KEY_MESSAGE) ?: "Ready",
            queriesDone = getInt(KEY_QUERIES_DONE, 0),
            queriesTotal = getInt(KEY_QUERIES_TOTAL, 0),
            fetched = getInt(KEY_FETCHED, 0),
            newJobs = getInt(KEY_NEW, 0),
            detailsDone = getInt(KEY_DETAILS, 0),
            salariesDone = getInt(KEY_SALARIES, 0),
            errors = getStringArray(KEY_ERRORS)?.toList().orEmpty()
        )

        /** When a finished scan ended (wall clock ms), or null if it is still running. */
        fun finishedAt(info: WorkInfo): Long? =
            info.outputData.getLong(KEY_FINISHED_AT, 0L).takeIf { info.state.isFinished && it > 0L }

        /** Maps the scan's WorkInfo to what the jobs screen shows. */
        fun scanProgressOf(info: WorkInfo): ScanProgress = when (info.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ScanProgress(
                isRunning = true,
                stage = "searching",
                message = if (info.runAttemptCount > 0) "Scan paused by Android, resuming soon..." else "Starting scan..."
            )
            WorkInfo.State.RUNNING -> {
                val p = info.progress
                if (p.keyValueMap.isEmpty()) {
                    ScanProgress(isRunning = true, stage = "searching", message = "Starting scan...")
                } else {
                    p.toScanProgress().copy(isRunning = true)
                }
            }
            WorkInfo.State.SUCCEEDED -> info.outputData.toScanProgress().copy(isRunning = false)
            WorkInfo.State.FAILED -> ScanProgress(stage = "error", message = "Scan failed")
            WorkInfo.State.CANCELLED -> ScanProgress(stage = "error", message = "Scan stopped")
        }
    }
}
