package com.jobscout.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jobscout.android.model.JobRecord
import com.jobscout.android.model.JobStatus
import com.jobscout.android.model.ManualPastePrefill
import com.jobscout.android.model.ScanProgress
import com.jobscout.android.ui.theme.JobScoutTheme
import com.jobscout.android.ui.theme.scoreColor
import com.jobscout.android.ui.theme.stageTint

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobsScreen(
    jobs: List<JobRecord>,
    scanProgress: ScanProgress,
    searchText: String,
    statusFilter: String?,
    tailorQueue: Set<Long>,
    activeTailorId: Long?,
    tailorProgress: TailorProgress? = null,
    pendingPastePrefill: ManualPastePrefill? = null,
    onConsumePastePrefill: () -> Unit = {},
    onSearchChange: (String) -> Unit,
    onStatusFilterChange: (String?) -> Unit,
    onRunScan: () -> Unit,
    onAddJob: (AddJobRequest) -> Unit,
    onSelectJob: (JobRecord) -> Unit,
    onSwipeStatus: (JobRecord, JobStatus) -> Unit,
    onEnqueueTailor: (Long) -> Unit,
    onResetTailored: (Long) -> Unit,
    // Hoisted by the caller so the scroll position survives this screen
    // leaving composition (opening a job's detail page, switching tabs).
    listState: LazyListState = rememberLazyListState()
) {
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var addSheetText by rememberSaveable { mutableStateOf("") }
    var addSheetUrl by rememberSaveable { mutableStateOf("") }
    var pendingResetJob by remember { mutableStateOf<JobRecord?>(null) }

    LaunchedEffect(pendingPastePrefill) {
        pendingPastePrefill?.let { prefill ->
            addSheetText = prefill.jdText
            addSheetUrl = prefill.url
            showAddSheet = true
            onConsumePastePrefill()
        }
    }

    fun openAddSheet() {
        addSheetText = ""
        addSheetUrl = ""
        showAddSheet = true
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Search + Actions Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = searchText,
                onValueChange = onSearchChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("Search") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true
            )
            FilledTonalButton(
                onClick = { openAddSheet() },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add")
            }
            Button(
                onClick = onRunScan,
                enabled = !scanProgress.isRunning,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (scanProgress.isRunning) "..." else "Scan")
            }
        }

        // Live Scan Progress
        if (scanProgress.isRunning || scanProgress.stage == "done" || scanProgress.stage == "error") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = scanProgress.message,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    if (scanProgress.isRunning) {
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        // Status Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val filters = listOf(
                null to "All (${jobs.size})",
                "discovered" to "New",
                "shortlisted" to "Shortlisted",
                "tailored" to "Tailored",
                "applied" to "Applied",
                "interview" to "Interview",
                "no_reply,rejected" to "No Reply / Closed",
                "skipped" to "Skipped",
                "blocked" to "Blocked"
            )
            filters.forEach { (key, label) ->
                FilterChip(
                    selected = statusFilter == key,
                    onClick = { onStatusFilterChange(key) },
                    label = { Text(label) }
                )
            }
        }

        if (jobs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Text("No jobs in this view", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Tap Scan to fetch new SEEK roles, or Add to bring in a SEEK link or a job ad from any other site.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val waiting = tailorQueue.filter { it != activeTailorId }
                items(jobs, key = { "${statusFilter ?: "all"}_${it.id}" }) { job ->
                    SwipeableJobItem(
                        job = job,
                        activeProgress = tailorProgress?.takeIf { it.jobId == job.id },
                        isActiveTailoring = job.id == activeTailorId || tailorProgress?.jobId == job.id,
                        queuePosition = waiting.indexOf(job.id) + 1,
                        onClick = { onSelectJob(job) },
                        onSwipeStatus = { newStatus -> onSwipeStatus(job, newStatus) },
                        onEnqueueTailor = { onEnqueueTailor(job.id) },
                        onRequestResetTailored = { pendingResetJob = job }
                    )
                }
            }
        }
    }

    if (showAddSheet) {
        AddJobSheet(
            initialText = addSheetText,
            initialUrl = addSheetUrl,
            onDismiss = { showAddSheet = false },
            onSubmit = { request ->
                showAddSheet = false
                onAddJob(request)
            }
        )
    }

    pendingResetJob?.let { targetJob ->
        AlertDialog(
            onDismissRequest = { pendingResetJob = null },
            title = { Text("Delete tailored documents?") },
            text = {
                Text(
                    "This deletes the tailored text and both PDFs for \"${targetJob.title}\" and moves it back to Shortlisted. Making them again uses another AI call."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onResetTailored(targetJob.id)
                        pendingResetJob = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingResetJob = null }) { Text("Cancel") }
            }
        )
    }
}

/** A swipe on a job card. Each one also appears as a button and a TalkBack action. */
private data class SwipeSpec(
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val run: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableJobItem(
    job: JobRecord,
    activeProgress: TailorProgress?,
    isActiveTailoring: Boolean,
    queuePosition: Int,
    onClick: () -> Unit,
    onSwipeStatus: (JobStatus) -> Unit,
    onEnqueueTailor: () -> Unit,
    onRequestResetTailored: () -> Unit
) {
    // Swipe actions follow the job's own pipeline status, not the selected
    // filter, so the "All" view never moves a job backwards.
    val status = job.status
    val swipe = JobScoutTheme.colors
    val currentOnSwipeStatus by rememberUpdatedState(onSwipeStatus)
    val currentOnEnqueueTailor by rememberUpdatedState(onEnqueueTailor)
    val currentOnRequestResetTailored by rememberUpdatedState(onRequestResetTailored)
    val tailorBusy = isActiveTailoring || queuePosition > 0

    val startSpec: SwipeSpec?
    val endSpec: SwipeSpec?
    when (status) {
        JobStatus.DISCOVERED -> {
            startSpec = SwipeSpec("Shortlist", Icons.Default.Star, swipe.swipeForward) { currentOnSwipeStatus(JobStatus.SHORTLISTED) }
            endSpec = SwipeSpec("Skip", Icons.Default.Close, swipe.swipeDismiss) { currentOnSwipeStatus(JobStatus.SKIPPED) }
        }
        JobStatus.SHORTLISTED -> {
            startSpec = if (tailorBusy) null else SwipeSpec("Tailor", Icons.Default.AutoAwesome, swipe.swipeProgress) { currentOnEnqueueTailor() }
            endSpec = SwipeSpec("Skip", Icons.Default.Close, swipe.swipeDismiss) { currentOnSwipeStatus(JobStatus.SKIPPED) }
        }
        JobStatus.TAILORED -> {
            startSpec = SwipeSpec("Mark applied", Icons.Default.DoneAll, swipe.swipeForward) { currentOnSwipeStatus(JobStatus.APPLIED) }
            endSpec = if (tailorBusy) null else SwipeSpec("Reset PDFs", Icons.Default.DeleteSweep, swipe.swipeCaution) { currentOnRequestResetTailored() }
        }
        JobStatus.APPLIED -> {
            startSpec = SwipeSpec("Interview", Icons.Default.Check, swipe.swipeProgress) { currentOnSwipeStatus(JobStatus.INTERVIEW) }
            endSpec = SwipeSpec("No reply", Icons.Default.Close, swipe.swipeNeutral) { currentOnSwipeStatus(JobStatus.NO_REPLY) }
        }
        JobStatus.INTERVIEW -> {
            startSpec = null
            endSpec = SwipeSpec("Not selected", Icons.Default.Close, swipe.swipeDismiss) { currentOnSwipeStatus(JobStatus.REJECTED) }
        }
        else -> {
            startSpec = null
            endSpec = null
        }
    }

    val card = @Composable {
        JobCard(
            job = job,
            activeProgress = activeProgress,
            isActiveTailoring = isActiveTailoring,
            queuePosition = queuePosition,
            primaryAction = startSpec,
            secondaryAction = endSpec,
            onClick = onClick
        )
    }

    if (startSpec == null && endSpec == null) {
        card()
        return
    }

    val currentStart by rememberUpdatedState(startSpec)
    val currentEnd by rememberUpdatedState(endSpec)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> currentStart?.run?.invoke()
                SwipeToDismissBoxValue.EndToStart -> currentEnd?.run?.invoke()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            false
        }
    )

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = startSpec != null,
        enableDismissFromEndToStart = endSpec != null,
        backgroundContent = {
            val direction = dismissState.dismissDirection
            val spec = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> startSpec
                SwipeToDismissBoxValue.EndToStart -> endSpec
                SwipeToDismissBoxValue.Settled -> null
            }
            val bgColor = spec?.color ?: Color.Transparent
            val alignment = if (direction == SwipeToDismissBoxValue.StartToEnd) {
                Alignment.CenterStart
            } else {
                Alignment.CenterEnd
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CardDefaults.shape)
                    .background(bgColor.copy(alpha = 0.88f))
                    .padding(horizontal = 20.dp),
                contentAlignment = alignment
            ) {
                if (spec != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (direction == SwipeToDismissBoxValue.StartToEnd) {
                            Icon(spec.icon, contentDescription = null, tint = Color.White)
                            Text(spec.label, color = Color.White, fontWeight = FontWeight.Bold)
                        } else {
                            Text(spec.label, color = Color.White, fontWeight = FontWeight.Bold)
                            Icon(spec.icon, contentDescription = null, tint = Color.White)
                        }
                    }
                }
            }
        }
    ) {
        card()
    }
}

@Composable
private fun JobCard(
    job: JobRecord,
    activeProgress: TailorProgress?,
    isActiveTailoring: Boolean,
    queuePosition: Int,
    primaryAction: SwipeSpec?,
    secondaryAction: SwipeSpec?,
    onClick: () -> Unit
) {
    val scoreTint = scoreColor(job.score)
    val salaryText = job.salaryLabel.ifBlank {
        if (job.salaryEstMin != null) "~$${job.salaryEstMin / 1000}k–$${(job.salaryEstMax ?: job.salaryEstMin) / 1000}k"
        else if (job.source == "manual") "Salary unlisted"
        else "Salary unprobed"
    }
    val subLine = listOfNotNull(
        job.company.takeIf { it.isNotBlank() },
        job.location.takeIf { it.isNotBlank() }
    ).joinToString(" · ").ifBlank { "Details pending" }

    val swipeActions = listOfNotNull(primaryAction, secondaryAction)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Open job", onClick = onClick)
            .semantics {
                // The same actions as the swipes, for TalkBack and switch access.
                customActions = swipeActions.map { action ->
                    CustomAccessibilityAction(action.label) { action.run(); true }
                }
            },
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = job.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Surface(
                    color = scoreTint.copy(alpha = 0.14f),
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = "${job.score}",
                        color = scoreTint,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = subLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = salaryText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (job.isExpired) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.extraSmall
                        ) {
                            Text(
                                text = "Expired",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (job.syncedFromDesktop) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.extraSmall
                        ) {
                            Text(
                                text = "From PC",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (job.source == "manual") {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = MaterialTheme.shapes.extraSmall
                        ) {
                            Text(
                                text = "Pasted",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (!isActiveTailoring && queuePosition == 0 && job.cvPdfPath != null) {
                        AssistChip(
                            onClick = onClick,
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            },
                            label = { Text("PDFs ready") }
                        )
                    }
                    val stage = stageTint(job.status)
                    Surface(
                        color = stage.container,
                        shape = MaterialTheme.shapes.extraSmall
                    ) {
                        Text(
                            text = job.status.displayLabel(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = stage.content,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            if (activeProgress != null) {
                Spacer(Modifier.height(10.dp))
                GenerationProgress(progress = activeProgress)
            } else if (isActiveTailoring) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (queuePosition > 0) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.HourglassTop,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Waiting to tailor (${ordinal(queuePosition)} in line)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (swipeActions.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    secondaryAction?.let { action ->
                        TextButton(onClick = action.run) { Text(action.label) }
                    }
                    primaryAction?.let { action ->
                        FilledTonalButton(onClick = action.run) {
                            Icon(action.icon, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(action.label)
                        }
                    }
                }
            }
        }
    }
}

