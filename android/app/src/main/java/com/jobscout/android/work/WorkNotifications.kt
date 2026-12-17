package com.jobscout.android.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.jobscout.android.MainActivity

/** Notifications for scans and AI tailoring that run in the background. */
internal object WorkNotifications {

    private const val CHANNEL_PROGRESS = "background_work"
    private const val CHANNEL_RESULTS = "background_results"

    const val ID_SCAN_PROGRESS = 1001
    const val ID_TAILOR_PROGRESS = 1002
    const val ID_SCAN_RESULT = 1101
    private const val ID_TAILOR_RESULT_BASE = 2000

    private fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Scans & tailoring in progress", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shown while a job scan or AI tailoring is running" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULTS, "Scan & tailoring results", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Shown when a scan or AI tailoring finishes" }
        )
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * The ongoing notification that keeps a worker alive as a foreground service.
     * [progress] is (done, total); null shows an indeterminate bar.
     */
    fun progressInfo(
        context: Context,
        notificationId: Int,
        title: String,
        text: String,
        progress: Pair<Int, Int>? = null,
        cancelIntent: PendingIntent? = null
    ): ForegroundInfo {
        ensureChannels(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent(context))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (progress == null || progress.second <= 0) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(progress.second, progress.first.coerceAtMost(progress.second), false)
        }
        if (cancelIntent != null) {
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", cancelIntent)
        }
        val notification = builder.build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    fun showScanResult(context: Context, text: String, failed: Boolean) =
        showResult(context, ID_SCAN_RESULT, if (failed) "Job scan failed" else "Job scan finished", text)

    fun showTailorResult(context: Context, jobId: Long, text: String) =
        showResult(context, ID_TAILOR_RESULT_BASE + (jobId % 100_000).toInt(), "AI tailoring finished", text)

    private fun showResult(context: Context, id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }
}
