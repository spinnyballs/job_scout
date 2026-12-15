package com.jobscout.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.jobscout.android.ui.JobScoutApp
import com.jobscout.android.ui.MainViewModel
import com.jobscout.android.ui.theme.JobScoutTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    // Scans and AI tailoring run in the background with a progress notification. Without
    // this permission (Android 13+) they still run, the notification is just hidden.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only handle the launch intent on a fresh start. On rotation or process
        // restore the Activity gets the same intent again, and re-handling it would
        // re-import the shared job or reopen the paste dialog. A relaunch from
        // Recents also replays the original share intent, so skip that too.
        val launchedFromHistory =
            ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState == null && !launchedFromHistory) {
            handleShareIntent(intent)
        }
        if (savedInstanceState == null) askForNotificationPermission()

        setContent {
            JobScoutTheme {
                JobScoutApp(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun askForNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
            if ("seek." in sharedText.lowercase() || Regex("^\\s*\\d{6,12}\\s*$").containsMatchIn(sharedText) || Regex("/job/\\d{6,12}").containsMatchIn(sharedText)) {
                vm.importJobUrl(sharedText, probeSalary = true)
            } else {
                val urlMatch = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(sharedText)
                val foundUrl = urlMatch?.value?.trimEnd('.', ',', ')', ']') ?: ""
                val strippedJd = if (foundUrl.isNotBlank() && sharedText.equals(foundUrl, ignoreCase = true)) {
                    ""
                } else {
                    sharedText
                }
                vm.requestPasteJdPrefill(url = foundUrl, jdText = strippedJd)
            }
        }
    }
}
