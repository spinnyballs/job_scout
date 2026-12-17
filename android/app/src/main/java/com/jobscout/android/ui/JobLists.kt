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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextAlign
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
import com.jobscout.android.model.SearchQueryConfig
import com.jobscout.android.ui.theme.JobScoutTheme
import com.jobscout.android.ui.theme.scoreColor
import com.jobscout.android.ui.theme.stageTint

/** Shared bits every job list needs: tailoring state and what each card's actions do. */
class JobListCallbacks(
    val onSelectJob: (JobRecord) -> Unit,
    val onSwipeStatus: (JobRecord, JobStatus) -> Unit,
    val onEnqueueTailor: (Long) -> Unit,
    val onResetTailored: (Long) -> Unit
)

data class TailorState(
    val queue: Set<Long> = emptySet(),
    val activeId: Long? = null,
    val progress: TailorProgress? = null
) {
    private val waiting get() = queue.filter { it != activeId }
    fun progressFor(id: Long) = progress?.takeIf { it.jobId == id }
    fun isActive(id: Long) = id == activeId || progress?.jobId == id
    fun queuePosition(id: Long) = waiting.indexOf(id) + 1
}

/**
 * Inbox: new jobs to triage, best match first. Each card has Skip and Shortlist (also as
 * swipes). Scanning shows in a slim card with Stop, so triage carries on during a scan.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(
    jobs: List<JobRecord>,
    scanProgress: ScanProgress,
    savedSearches: List<SearchQueryConfig>,
    onOpenSearch: (SearchQueryConfig) -> Unit,
    searchText: String,
    tailor: TailorState,
    callbacks: JobListCallbacks,
    pendingPastePrefill: ManualPastePrefill? = null,
    onConsumePastePrefill: () -> Unit = {},
    onSearchChange: (String) -> Unit,
    onRunScan: () -> Unit,
    onStopScan: () -> Unit,
    onAddJob: (AddJobRequest) -> Unit,
    listState: LazyListState = rememberLazyListState()
) {
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var addSheetText by rememberSaveable { mutableStateOf("") }
    var addSheetUrl by rememberSaveable { mutableStateOf("") }
    var pendingResetJob by remember { mutableStateOf<JobRecord?>(null) }
    var showHidden by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(pendingPastePrefill) {
        pendingPastePrefill?.let { prefill ->
            addSheetText = prefill.jdText
            addSheetUrl = prefill.url
            showAddSheet = true
            onConsumePastePrefill()
        }
    }

    val newJobs = jobs.filter { it.status == JobStatus.DISCOVERED }
    val hidden = jobs.filter { it.status == JobStatus.BLOCKED }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SearchField(searchText, onSearchChange, Modifier.weight(1f))
            FilledTonalButton(
                onClick = {
                    addSheetText = ""
                    addSheetUrl = ""
                    showAddSheet = true
                },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add job")
            }
        }

        ScanCard(scanProgress, savedSearches, onRunScan, onStopScan, onOpenSearch)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (newJobs.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        title = if (searchText.isBlank()) "You're all caught up" else "No new jobs match \"$searchText\"",
                        body = "Open a search on SEEK and share the jobs you like to Job Scout, or add a job from a link or a pasted ad."
                    )
                }
            }
            items(newJobs, key = { "inbox_${it.id}" }) { job ->
                JobListItem(job, tailor, callbacks, onRequestReset = { pendingResetJob = job })
            }
            if (hidden.isNotEmpty()) {
                item(key = "hidden_header") {
                    GroupHeader(
                        title = "Hidden by your filters",
                        count = hidden.size,
                        dot = JobScoutTheme.colors.stageClosed.content,
                        expanded = showHidden,
                        onToggle = { showHidden = !showHidden }
                    )
                }
                if (showHidden) {
                    items(hidden, key = { "hidden_${it.id}" }) { job ->
                        JobListItem(job, tailor, callbacks, onRequestReset = { pendingResetJob = job })
                    }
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
    pendingResetJob?.let { job ->
        ResetTailoredDialog(job, onConfirm = { callbacks.onResetTailored(job.id) }, onDismiss = { pendingResetJob = null })
    }
}

private data class PipelineGroup(
    val key: String,
    val title: String,
    val statuses: Set<JobStatus>,
    val collapsedByDefault: Boolean = false
)

private val PipelineGroups = listOf(
    PipelineGroup("tailor", "To tailor", setOf(JobStatus.SHORTLISTED)),
    PipelineGroup("ready", "Ready to apply", setOf(JobStatus.TAILORED)),
    PipelineGroup("waiting", "Waiting to hear back", setOf(JobStatus.APPLIED)),
    PipelineGroup("interview", "Interviewing", setOf(JobStatus.INTERVIEW)),
    PipelineGroup("closed", "Closed", setOf(JobStatus.NO_REPLY, JobStatus.REJECTED), collapsedByDefault = true),
    PipelineGroup("skipped", "Skipped", setOf(JobStatus.SKIPPED), collapsedByDefault = true)
)

/** Applications waiting this long get a follow-up nudge. */
private const val FOLLOW_UP_AFTER_DAYS = 14

/**
 * Pipeline: every job you're acting on, grouped by stage in plain words. Each card shows its
 * next step as a button. Applications waiting 14+ days are flagged for a follow-up.
 */
@Composable
fun PipelineScreen(
    jobs: List<JobRecord>,
    searchText: String,
    tailor: TailorState,
    callbacks: JobListCallbacks,
    onSearchChange: (String) -> Unit,
    listState: LazyListState = rememberLazyListState()
) {
    var pendingResetJob by remember { mutableStateOf<JobRecord?>(null) }
    val defaultCollapsed = remember { PipelineGroups.filter { it.collapsedByDefault }.map { it.key } }
    var collapsed by rememberSaveable { mutableStateOf(defaultCollapsed) }

    Column(modifier = Modifier.fillMaxSize()) {
        SearchField(
            searchText,
            onSearchChange,
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (jobs.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        title = if (searchText.isBlank()) "Nothing in your pipeline yet" else "Nothing matches \"$searchText\"",
                        body = "Shortlist jobs from your Inbox and they'll show up here, grouped by stage."
                    )
                }
            }
            PipelineGroups.forEach { group ->
                val groupJobs = jobs.filter { it.status in group.statuses }.let { list ->
                    if (group.key == "waiting") {
                        list.sortedByDescending { daysWaiting(it) ?: 0 }
                    } else {
                        list.sortedByDescending { it.statusUpdatedAt }
                    }
                }
                if (groupJobs.isEmpty()) return@forEach
                val isCollapsed = group.key in collapsed
                item(key = "header_${group.key}") {
                    GroupHeader(
                        title = group.title,
                        count = groupJobs.size,
                        dot = stageTint(group.statuses.first()).content,
                        expanded = !isCollapsed,
                        onToggle = {
                            collapsed = if (isCollapsed) collapsed - group.key else collapsed + group.key
                        }
                    )
                }
                if (!isCollapsed) {
                    items(groupJobs, key = { "pipeline_${it.id}" }) { job ->
                        val waited = if (job.status == JobStatus.APPLIED) daysWaiting(job) else null
                        JobListItem(
                            job, tailor, callbacks,
                            onRequestReset = { pendingResetJob = job },
                            followUpDays = waited?.takeIf { it >= FOLLOW_UP_AFTER_DAYS }
                        )
                    }
                }
            }
        }
    }

    pendingResetJob?.let { job ->
        ResetTailoredDialog(job, onConfirm = { callbacks.onResetTailored(job.id) }, onDismiss = { pendingResetJob = null })
    }
}

/** Days since the job was marked applied (or last moved, for older records). */
private fun daysWaiting(job: JobRecord): Long? {
    val since = job.appliedAt?.takeIf { it.isNotBlank() } ?: job.statusUpdatedAt.takeIf { it.isNotBlank() } ?: return null
    val instant = runCatching { java.time.Instant.parse(since) }.getOrNull() ?: return null
    return java.time.Duration.between(instant, java.time.Instant.now()).toDays().takeIf { it >= 0 }
}

@Composable
private fun JobListItem(
    job: JobRecord,
    tailor: TailorState,
    callbacks: JobListCallbacks,
    onRequestReset: () -> Unit,
    followUpDays: Long? = null
) {
    SwipeableJobItem(
        job = job,
        activeProgress = tailor.progressFor(job.id),
        isActiveTailoring = tailor.isActive(job.id),
        queuePosition = tailor.queuePosition(job.id),
        followUpDays = followUpDays,
        onClick = { callbacks.onSelectJob(job) },
        onSwipeStatus = { newStatus -> callbacks.onSwipeStatus(job, newStatus) },
        onEnqueueTailor = { callbacks.onEnqueueTailor(job.id) },
        onRequestResetTailored = onRequestReset
    )
}

@Composable
private fun SearchField(text: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        modifier = modifier,
        placeholder = { Text("Search jobs", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (text.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(28.dp)
    )
}

/**
 * Scan button, or live scan progress with Stop. Below it, each saved search opens on SEEK
 * itself, which works even when SEEK refuses the app's own scan.
 */
@Composable
private fun ScanCard(
    scan: ScanProgress,
    savedSearches: List<SearchQueryConfig>,
    onRunScan: () -> Unit,
    onStopScan: () -> Unit,
    onOpenSearch: (SearchQueryConfig) -> Unit
) {
    val showResult = !scan.isRunning && (scan.stage == "done" || scan.stage == "error")
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when {
                        scan.isRunning -> scan.message
                        showResult -> scan.message
                        else -> "Look for new jobs on SEEK"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (showResult && scan.stage == "error") MaterialTheme.colorScheme.error else Color.Unspecified,
                    maxLines = if (showResult) 5 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                if (scan.isRunning) {
                    TextButton(onClick = onStopScan) { Text("Stop") }
                } else {
                    TextButton(onClick = onRunScan) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scan")
                    }
                }
            }
            if (scan.isRunning) {
                val fraction = if (scan.queriesTotal > 0 && scan.stage == "searching") {
                    scan.queriesDone.toFloat() / scan.queriesTotal
                } else {
                    null
                }
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(end = 8.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(end = 8.dp))
                }
            }
            if (savedSearches.isNotEmpty()) {
                Text(
                    "Or open a search on SEEK and share jobs to Job Scout",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    savedSearches.forEach { query ->
                        AssistChip(
                            onClick = { onOpenSearch(query) },
                            label = { Text(query.name) },
                            leadingIcon = {
                                Icon(
                                    Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(AssistChipDefaults.IconSize)
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(title: String, count: Int, dot: Color, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClickLabel = if (expanded) "Collapse" else "Expand", onClick = onToggle)
            .padding(horizontal = 4.dp)
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(10.dp).background(dot, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(
            "$title ($count)",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        Icon(
            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EmptyState(title: String, body: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ResetTailoredDialog(job: JobRecord, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete tailored documents?") },
        text = {
            Text("This deletes the tailored text and both PDFs for \"${job.title}\" and moves it back to Shortlisted. Making them again uses another AI call.")
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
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
    followUpDays: Long? = null,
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
            followUpDays = followUpDays,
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
    followUpDays: Long?,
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
            if (followUpDays != null) {
                Spacer(Modifier.height(8.dp))
                val tint = JobScoutTheme.colors.stageShortlisted
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .background(tint.container, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = tint.content, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Applied $followUpDays days ago. Worth a follow-up?",
                        style = MaterialTheme.typography.labelMedium,
                        color = tint.content
                    )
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

