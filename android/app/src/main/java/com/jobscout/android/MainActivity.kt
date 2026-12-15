package com.jobscout.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jobscout.android.ui.AddJobRequest
import com.jobscout.android.ui.ActivityStrip
import com.jobscout.android.ui.DraftChatUi
import androidx.core.content.ContextCompat
import com.jobscout.android.ui.JobDetailScreen
import com.jobscout.android.ui.JobsScreen
import com.jobscout.android.ui.MainViewModel
import com.jobscout.android.ui.ProfileScreen
import com.jobscout.android.ui.SettingsScreen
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JobScoutApp(vm: MainViewModel) {
    val jobs by vm.jobs.collectAsState()
    val selectedJob by vm.selectedJob.collectAsState()
    val scanProgress by vm.scanProgress.collectAsState()
    val config by vm.config.collectAsState()
    val profile by vm.profile.collectAsState()
    val profileAudit by vm.profileAudit.collectAsState()
    val searchText by vm.searchText.collectAsState()
    val statusFilter by vm.statusFilter.collectAsState()
    val busyMessage by vm.busyMessage.collectAsState()
    val toastMessage by vm.toastMessage.collectAsState()
    val tailorQueue by vm.tailorQueue.collectAsState()
    val activeTailorId by vm.activeTailorId.collectAsState()
    val undoOffer by vm.undoOffer.collectAsState()
    val tailorProgress by vm.tailorProgress.collectAsState()
    val draftChats by vm.draftChats.collectAsState()
    val draftChatSending by vm.draftChatSending.collectAsState()
    val desktopSyncUrl by vm.desktopSyncUrl.collectAsState()
    val lastSyncSummary by vm.lastSyncSummary.collectAsState()
    val desktopPaired by vm.desktopPaired.collectAsState()
    val pendingPastePrefill by vm.pendingPastePrefill.collectAsState()

    var currentTab by rememberSaveable { mutableIntStateOf(0) }
    // Lives above the list/detail switch so going back to the list keeps the
    // previous scroll position instead of jumping to the top.
    val jobsListState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

    BackHandler {
        when {
            selectedJob != null -> vm.selectJob(null)
            currentTab != 0 -> currentTab = 0
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs <= 2000L) {
                    (context as? Activity)?.finish()
                } else {
                    lastBackPressMs = now
                    Toast.makeText(context, "Press back again to exit", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(selectedJob?.id, currentTab) {
        snackbarHostState.currentSnackbarData?.dismiss()
    }

    LaunchedEffect(pendingPastePrefill) {
        if (pendingPastePrefill != null) {
            vm.selectJob(null)
            currentTab = 0
        }
    }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            vm.clearToast()
            snackbarHostState.showSnackbar(
                message = it,
                duration = if (it.contains("failed", ignoreCase = true)) SnackbarDuration.Long else SnackbarDuration.Short
            )
        }
    }

    LaunchedEffect(undoOffer) {
        undoOffer?.let { offer ->
            val result = snackbarHostState.showSnackbar(
                message = offer.label,
                actionLabel = "Undo",
                duration = SnackbarDuration.Long
            )
            if (result == SnackbarResult.ActionPerformed) {
                vm.undoLastSwipe()
            } else {
                vm.clearUndo(offer)
            }
        }
    }

    val waitingCount = tailorQueue.count { it != activeTailorId }
    val activityStrip = @Composable {
        ActivityStrip(
            busyMessage = busyMessage,
            onCancelBusy = { vm.cancelBusyWork() },
            tailorProgress = tailorProgress,
            queuedCount = waitingCount,
            onStopTailor = { vm.stopTailor(it) },
            onOpenJob = { id ->
                // Already on that job's page: nothing to open.
                if (selectedJob?.id != id) {
                    jobs.firstOrNull { it.id == id }?.let { vm.selectJob(it) } ?: vm.selectJobById(id)
                }
            }
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (selectedJob != null) {
            val job = selectedJob!!
            val waiting = tailorQueue.filter { it != activeTailorId }
            LaunchedEffect(job.id) { vm.loadDraftChat(job.id) }
            val chatMessages = draftChats[job.id].orEmpty()
            val chatCostHint = remember(job.id, job.tailoredPackage, chatMessages.size, config.llm) {
                vm.draftChatCostHint(job)
            }
            JobDetailScreen(
                job = job,
                snackbarHostState = snackbarHostState,
                tailorProgress = tailorProgress?.takeIf { it.jobId == job.id },
                queuePosition = waiting.indexOf(job.id) + 1,
                onBack = { vm.selectJob(null) },
                onProbeSalary = { vm.probeSalary(it) },
                onAnalyzeFit = { vm.analyzeFit(it) },
                onTailorAndPdf = { id, angle -> vm.tailorAndRenderPdf(id, angle) },
                onRenderSavedPdfs = { vm.renderPdfsFromSavedPackage(it) },
                onOpenPdf = { vm.sharePdf(it) },
                onStatusChange = { j, status -> vm.changeStatus(j, status) },
                onStopTailor = { vm.stopTailor(it) },
                onResetTailored = { vm.resetTailoredToShortlisted(it) },
                activityStrip = activityStrip,
                draftChat = DraftChatUi(
                    messages = chatMessages,
                    sending = job.id in draftChatSending,
                    costHint = chatCostHint,
                    onSend = { vm.sendDraftChat(job.id, it) },
                    onUndo = { vm.undoDraftChatChange(job.id, it) },
                    onClear = { vm.clearDraftChat(job.id) }
                )
            )
        } else {
            Scaffold(
                topBar = {
                    Column {
                        TopAppBar(
                            title = {
                                Text(
                                    when (currentTab) {
                                        0 -> "Job Scout"
                                        1 -> "My profile"
                                        else -> "Settings & AI"
                                    }
                                )
                            }
                        )
                        activityStrip()
                    }
                },
                bottomBar = {
                    NavigationBar {
                        NavigationBarItem(
                            selected = currentTab == 0,
                            onClick = { currentTab = 0 },
                            icon = { Icon(Icons.Default.Work, contentDescription = null) },
                            label = { Text("Jobs") }
                        )
                        NavigationBarItem(
                            selected = currentTab == 1,
                            onClick = { currentTab = 1 },
                            icon = { Icon(Icons.Default.Person, contentDescription = null) },
                            label = { Text("Profile") }
                        )
                        NavigationBarItem(
                            selected = currentTab == 2,
                            onClick = { currentTab = 2 },
                            icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                            label = { Text("Settings") }
                        )
                    }
                },
                snackbarHost = { SnackbarHost(snackbarHostState) }
            ) { padding ->
                Box(modifier = Modifier.padding(padding).fillMaxSize()) {
                    when (currentTab) {
                        0 -> JobsScreen(
                            jobs = jobs,
                            scanProgress = scanProgress,
                            searchText = searchText,
                            statusFilter = statusFilter,
                            tailorQueue = tailorQueue,
                            activeTailorId = activeTailorId,
                            tailorProgress = tailorProgress,
                            pendingPastePrefill = pendingPastePrefill,
                            onConsumePastePrefill = { vm.clearPasteJdPrefill() },
                            onSearchChange = { vm.setSearchText(it) },
                            onStatusFilterChange = { vm.setStatusFilter(it) },
                            onRunScan = { vm.runScan() },
                            onAddJob = { request ->
                                when (request) {
                                    is AddJobRequest.SeekLink -> vm.importJobUrl(
                                        rawUrl = request.reference,
                                        probeSalary = request.estimateSalary,
                                        andTailor = request.andTailor,
                                        extraAngle = request.tailoringHint
                                    )
                                    is AddJobRequest.PastedAd -> vm.importPastedJob(
                                        descriptionText = request.text,
                                        title = request.title,
                                        company = request.company,
                                        location = request.location,
                                        workType = request.workType,
                                        salaryLabel = request.salary,
                                        url = request.url,
                                        screeningQuestionsRaw = request.screeningQuestions,
                                        useAiExtract = request.useAi,
                                        andTailor = request.andTailor,
                                        extraAngle = request.tailoringHint
                                    )
                                }
                            },
                            onSelectJob = { vm.selectJob(it) },
                            onSwipeStatus = { job, status -> vm.swipeStatusChange(job, status) },
                            onEnqueueTailor = { vm.enqueueTailor(it) },
                            onResetTailored = { vm.resetTailoredToShortlisted(it) },
                            listState = jobsListState
                        )
                        1 -> ProfileScreen(
                            profile = profile,
                            auditSuggestions = profileAudit,
                            onSaveProfile = { vm.saveProfile(it) },
                            onDeleteFromProfile = { updated, label -> vm.deleteFromProfile(updated, label) },
                            onRunAiAudit = { vm.auditProfileWithAi() }
                        )
                        else -> SettingsScreen(
                            config = config,
                            configRepo = vm.configRepo,
                            desktopSyncUrl = desktopSyncUrl,
                            lastSyncSummary = lastSyncSummary,
                            desktopPaired = desktopPaired,
                            onSyncWithDesktop = { url, code -> vm.syncWithDesktop(url, code) },
                            onPullProfileFromDesktop = { url, code -> vm.pullProfileFromDesktop(url, code) },
                            onSaveLlmConfig = { vm.updateLlmConfig(it) },
                            onSaveApiKey = { k, v -> vm.saveApiKey(k, v) },
                            onAddCustomPreset = { l, u, m, kn, kv -> vm.addCustomProviderPreset(l, u, m, kn, kv) },
                            onToggleQuery = { vm.toggleQueryEnabled(it) },
                            onAddQuery = { vm.addSearchQuery(it) },
                            onUpdateQuery = { i, q -> vm.updateSearchQuery(i, q) },
                            onDeleteQuery = { vm.deleteSearchQuery(it) },
                            onAddBlockedCompany = { vm.addBlockedCompany(it) },
                            onRemoveBlockedCompany = { vm.removeBlockedCompany(it) },
                            onRescoreAll = { vm.rescoreAllJobs() }
                        )
                    }
                }
            }
        }
    }
}
