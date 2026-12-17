package com.jobscout.android.ui

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument

private object Routes {
    const val INBOX = "inbox"
    const val PIPELINE = "pipeline"
    const val YOU = "you"
    const val YOU_PAGE = "you/{page}"
    const val JOB = "job/{id}?tab={tab}"

    fun job(id: Long, tab: Int = 0) = "job/$id?tab=$tab"
    fun you(page: YouPage) = "you/${page.name}"
}

internal enum class TopTab(val route: String, val label: String, val icon: ImageVector) {
    INBOX(Routes.INBOX, "Inbox", Icons.Default.Inbox),
    PIPELINE(Routes.PIPELINE, "Pipeline", Icons.Default.ViewAgenda),
    YOU(Routes.YOU, "You", Icons.Default.Person)
}

private fun tabOf(route: String?): TopTab? = when {
    route == null -> null
    route == Routes.INBOX -> TopTab.INBOX
    route == Routes.PIPELINE -> TopTab.PIPELINE
    route.startsWith(Routes.YOU) -> TopTab.YOU
    else -> null
}

private fun NavHostController.isOnJob(id: Long? = null): Boolean {
    val entry = currentBackStackEntry ?: return false
    if (entry.destination.route != Routes.JOB) return false
    return id == null || entry.arguments?.getLong("id") == id
}

/** Opens a job's page, replacing any job page already open so Back returns to the list. */
private fun NavHostController.openJob(id: Long, tab: Int = 0) {
    navigate(Routes.job(id, tab)) {
        launchSingleTop = true
        popUpTo(Routes.JOB) { inclusive = true }
    }
}

/**
 * The app shell: Inbox / Pipeline / You tabs with a bottom bar, and the job page as its
 * own screen above them. Back follows the screens; on Inbox it asks for a second press.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobScoutApp(vm: MainViewModel) {
    val inboxJobs by vm.inboxJobs.collectAsState()
    val pipelineJobs by vm.pipelineJobs.collectAsState()
    val selectedJob by vm.selectedJob.collectAsState()
    val scanProgress by vm.scanProgress.collectAsState()
    val config by vm.config.collectAsState()
    val profile by vm.profile.collectAsState()
    val profileAudit by vm.profileAudit.collectAsState()
    val generalCvBuilding by vm.generalCvBuilding.collectAsState()
    val qaEntries by vm.qaEntries.collectAsState()
    val searchText by vm.searchText.collectAsState()
    val busyMessage by vm.busyMessage.collectAsState()
    val toastMessage by vm.toastMessage.collectAsState()
    val tailorQueue by vm.tailorQueue.collectAsState()
    val activeTailorId by vm.activeTailorId.collectAsState()
    val undoOffer by vm.undoOffer.collectAsState()
    val tailorProgress by vm.tailorProgress.collectAsState()
    val draftChats by vm.draftChats.collectAsState()
    val aboutMe by vm.aboutMe.collectAsState()
    val draftChatSending by vm.draftChatSending.collectAsState()
    val desktopSyncUrl by vm.desktopSyncUrl.collectAsState()
    val lastSyncSummary by vm.lastSyncSummary.collectAsState()
    val desktopPaired by vm.desktopPaired.collectAsState()
    val pendingPastePrefill by vm.pendingPastePrefill.collectAsState()

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val currentTab = tabOf(currentRoute)

    // Held here so the lists keep their scroll position while a job page is open.
    val inboxListState = rememberLazyListState()
    val pipelineListState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

    BackHandler(enabled = currentRoute == Routes.INBOX) {
        val now = System.currentTimeMillis()
        if (now - lastBackPressMs <= 2000L) {
            (context as? Activity)?.finish()
        } else {
            lastBackPressMs = now
            Toast.makeText(context, "Press back again to exit", Toast.LENGTH_SHORT).show()
        }
    }

    // The view model opens jobs itself too (e.g. after adding one), so follow it.
    LaunchedEffect(selectedJob?.id) {
        val id = selectedJob?.id ?: return@LaunchedEffect
        if (!navController.isOnJob(id)) navController.openJob(id)
    }
    // Leaving the job page for a list or the You tab lets go of the open job.
    LaunchedEffect(currentRoute) {
        if (currentRoute != null && currentRoute != Routes.JOB) vm.selectJob(null)
    }

    LaunchedEffect(pendingPastePrefill) {
        if (pendingPastePrefill != null && currentRoute != Routes.INBOX) {
            navController.navigate(Routes.INBOX) {
                popUpTo(navController.graph.findStartDestination().id)
                launchSingleTop = true
            }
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

    val tailor = TailorState(queue = tailorQueue, activeId = activeTailorId, progress = tailorProgress)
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
                if (!navController.isOnJob(id)) {
                    vm.selectJobById(id)
                    navController.openJob(id, tab = 1)
                }
            }
        )
    }
    val listCallbacks = JobListCallbacks(
        onSelectJob = { job ->
            vm.selectJob(job)
            navController.openJob(job.id)
        },
        onSwipeStatus = { job, status -> vm.swipeStatusChange(job, status) },
        onEnqueueTailor = { vm.enqueueTailor(it) },
        onResetTailored = { vm.resetTailoredToShortlisted(it) }
    )
    val newJobCount = inboxJobs.count { it.status == com.jobscout.android.model.JobStatus.DISCOVERED }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (currentTab != null) {
                AppBottomBar(selected = currentTab, newJobCount = newJobCount) { tab ->
                    if (currentTab == tab) {
                        // Tapping the open tab goes back to its first page.
                        navController.popBackStack(tab.route, inclusive = false)
                    } else {
                        navController.navigate(tab.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                }
            }
        },
        // The job page shows snackbars in its own host, above its action bar.
        snackbarHost = { if (currentRoute != Routes.JOB) SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .fillMaxSize()
        ) {
            NavHost(navController = navController, startDestination = Routes.INBOX) {
                composable(Routes.INBOX) {
                    PageScaffold(title = "Inbox", activityStrip = activityStrip) {
                        InboxScreen(
                            jobs = inboxJobs,
                            scanProgress = scanProgress,
                            savedSearches = config.queries.filter { it.enabled },
                            onOpenSearch = { vm.openSearchOnSeek(it) },
                            searchText = searchText,
                            tailor = tailor,
                            callbacks = listCallbacks,
                            pendingPastePrefill = pendingPastePrefill,
                            onConsumePastePrefill = { vm.clearPasteJdPrefill() },
                            onSearchChange = { vm.setSearchText(it) },
                            onRunScan = { vm.runScan() },
                            onStopScan = { vm.stopScan() },
                            onAddJob = { request -> addJob(vm, request) },
                            listState = inboxListState
                        )
                    }
                }
                composable(Routes.PIPELINE) {
                    PageScaffold(title = "Pipeline", activityStrip = activityStrip) {
                        PipelineScreen(
                            jobs = pipelineJobs,
                            searchText = searchText,
                            tailor = tailor,
                            callbacks = listCallbacks,
                            onSearchChange = { vm.setSearchText(it) },
                            listState = pipelineListState
                        )
                    }
                }
                composable(Routes.YOU) {
                    PageScaffold(title = "You", activityStrip = activityStrip) {
                        YouScreen(
                            profile = profile,
                            config = config,
                            answerCount = qaEntries.size,
                            aboutMe = aboutMe,
                            desktopPaired = desktopPaired,
                            lastSyncSummary = lastSyncSummary,
                            onOpen = { navController.navigate(Routes.you(it)) }
                        )
                    }
                }
                composable(
                    Routes.YOU_PAGE,
                    arguments = listOf(navArgument("page") { type = NavType.StringType })
                ) { entry ->
                    val page = entry.arguments?.getString("page")
                        ?.let { name -> YouPage.entries.firstOrNull { it.name == name } }
                        ?: YouPage.PROFILE
                    PageScaffold(
                        title = youPageTitle(page),
                        activityStrip = activityStrip,
                        onBack = { navController.popBackStack() }
                    ) {
                        when (page) {
                            YouPage.PROFILE -> ProfileScreen(
                                profile = profile,
                                auditSuggestions = profileAudit,
                                onSaveProfile = { vm.saveProfile(it) },
                                onDeleteFromProfile = { updated, label -> vm.deleteFromProfile(updated, label) },
                                onRunAiAudit = { vm.auditProfileWithAi() },
                                generalCvBuilding = generalCvBuilding,
                                onOpenGeneralCv = { share -> vm.openGeneralCv(share) }
                            )
                            YouPage.ABOUT_ME -> AboutMeScreen(saved = aboutMe, onSave = { vm.saveAboutMe(it) })
                            YouPage.ANSWERS -> AnswerBankScreen(
                                entries = qaEntries,
                                onSave = { vm.saveQaEntry(it) },
                                onDelete = { vm.deleteQaEntry(it) }
                            )
                            else -> SettingsScreen(
                                config = config,
                                configRepo = vm.configRepo,
                                desktopSyncUrl = desktopSyncUrl,
                                lastSyncSummary = lastSyncSummary,
                                desktopPaired = desktopPaired,
                                onSyncWithDesktop = { url, code -> vm.syncWithDesktop(url, code) },
                                onPullProfileFromDesktop = { url, code -> vm.pullProfileFromDesktop(url, code) },
                                onScanPairingQr = {
                                    QrScanner.scanPairingQr(
                                        context = context,
                                        onNotice = vm::showSyncNotice,
                                        onScanned = vm::pairWithDesktopFromQr,
                                        onProblem = vm::showSyncNotice
                                    )
                                },
                                onSaveLlmConfig = { vm.updateLlmConfig(it) },
                                onSaveApiKey = { k, v -> vm.saveApiKey(k, v) },
                                onAddCustomPreset = { l, u, m, kn, kv -> vm.addCustomProviderPreset(l, u, m, kn, kv) },
                                onToggleQuery = { vm.toggleQueryEnabled(it) },
                                onAddQuery = { vm.addSearchQuery(it) },
                                onUpdateQuery = { i, q -> vm.updateSearchQuery(i, q) },
                                onDeleteQuery = { vm.deleteSearchQuery(it) },
                                onAddBlockedCompany = { vm.addBlockedCompany(it) },
                                onRemoveBlockedCompany = { vm.removeBlockedCompany(it) },
                                onRescoreAll = { vm.rescoreAllJobs() },
                                section = when (page) {
                                    YouPage.AI -> SettingsSection.AI
                                    YouPage.SEARCHES -> SettingsSection.SEARCHES
                                    YouPage.BLOCKED -> SettingsSection.BLOCKED
                                    else -> SettingsSection.SYNC
                                }
                            )
                        }
                    }
                }
                composable(
                    Routes.JOB,
                    arguments = listOf(
                        navArgument("id") { type = NavType.LongType },
                        navArgument("tab") { type = NavType.IntType; defaultValue = 0 }
                    )
                ) { entry ->
                    val id = entry.arguments?.getLong("id") ?: return@composable
                    val tab = entry.arguments?.getInt("tab") ?: 0
                    // Also covers a restored back stack, where only the id survived.
                    LaunchedEffect(id) {
                        if (vm.selectedJob.value?.id != id) vm.selectJobById(id)
                    }
                    val job = selectedJob?.takeIf { it.id == id }
                    if (job == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        return@composable
                    }
                    val waiting = tailorQueue.filter { it != activeTailorId }
                    LaunchedEffect(job.id) { vm.loadDraftChat(job.id) }
                    val chatMessages = draftChats[job.id].orEmpty()
                    val chatCostHint = remember(job.id, job.tailoredPackage, chatMessages.size, config.llm, aboutMe) {
                        vm.draftChatCostHint(job)
                    }
                    JobDetailScreen(
                        job = job,
                        snackbarHostState = snackbarHostState,
                        tailorProgress = tailorProgress?.takeIf { it.jobId == job.id },
                        queuePosition = waiting.indexOf(job.id) + 1,
                        onBack = { navController.popBackStack() },
                        onProbeSalary = { vm.probeSalary(it) },
                        onAnalyzeFit = { vm.analyzeFit(it) },
                        onTailorAndPdf = { jobId, angle -> vm.tailorAndRenderPdf(jobId, angle) },
                        onRenderSavedPdfs = { vm.renderPdfsFromSavedPackage(it) },
                        onCvSectionOrderChange = { jobId, order -> vm.setCvSectionOrder(jobId, order) },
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
                            onClear = { vm.clearDraftChat(job.id) },
                            onAnswerNote = { messageId, save -> vm.answerNoteSuggestion(job.id, messageId, save) }
                        ),
                        initialTabIndex = tab
                    )
                }
            }
        }
    }
}

private fun youPageTitle(page: YouPage) = when (page) {
    YouPage.PROFILE -> "CV profile"
    YouPage.ABOUT_ME -> "About me"
    YouPage.ANSWERS -> "Answer bank"
    YouPage.AI -> "AI provider"
    YouPage.SEARCHES -> "Job searches"
    YouPage.BLOCKED -> "Blocked employers"
    YouPage.SYNC -> "Desktop sync"
}

private fun addJob(vm: MainViewModel, request: AddJobRequest) {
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
}

/** A page's top bar (with the activity strip under it) and its content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PageScaffold(
    title: String,
    activityStrip: @Composable () -> Unit,
    onBack: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(title) },
                    navigationIcon = {
                        if (onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        }
                    }
                )
                activityStrip()
            }
        }
    ) { inner ->
        Box(
            modifier = Modifier
                .padding(inner)
                .consumeWindowInsets(inner)
                .fillMaxSize()
        ) {
            content()
        }
    }
}

@Composable
internal fun AppBottomBar(selected: TopTab?, newJobCount: Int, onSelect: (TopTab) -> Unit) {
    NavigationBar {
        TopTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = selected == tab,
                onClick = { onSelect(tab) },
                icon = {
                    if (tab == TopTab.INBOX && newJobCount > 0) {
                        BadgedBox(badge = { Badge { Text(if (newJobCount > 99) "99+" else "$newJobCount") } }) {
                            Icon(tab.icon, contentDescription = null)
                        }
                    } else {
                        Icon(tab.icon, contentDescription = null)
                    }
                },
                label = { Text(tab.label) }
            )
        }
    }
}
