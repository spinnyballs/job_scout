package com.jobscout.android.ui

import android.content.Intent
import android.net.Uri
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import com.jobscout.android.domain.ManualJobParser
import com.jobscout.android.domain.TailorStep
import com.jobscout.android.model.JobRecord
import com.jobscout.android.model.JobStatus
import com.jobscout.android.ui.theme.JobScoutTheme
import com.jobscout.android.ui.theme.scoreColor
import com.jobscout.android.ui.theme.stageTint
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

private enum class DetailTab(val label: String) { OVERVIEW("Overview"), APPLICATION("Application"), JOB_AD("Job ad") }

/** Stages shown on the tracker, in order. Closed stages are shown as a note under it. */
private val TrackerStages = listOf(JobStatus.SHORTLISTED, JobStatus.TAILORED, JobStatus.APPLIED, JobStatus.INTERVIEW)

/** Every stage the Move to menu offers, in pipeline order. */
private val MoveToStages = listOf(
    JobStatus.DISCOVERED,
    JobStatus.SHORTLISTED,
    JobStatus.TAILORED,
    JobStatus.APPLIED,
    JobStatus.INTERVIEW,
    JobStatus.NO_REPLY,
    JobStatus.REJECTED,
    JobStatus.SKIPPED
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobDetailScreen(
    job: JobRecord,
    snackbarHostState: SnackbarHostState,
    tailorProgress: TailorProgress?,
    queuePosition: Int,
    onBack: () -> Unit,
    onProbeSalary: (Long) -> Unit,
    onAnalyzeFit: (Long) -> Unit,
    onTailorAndPdf: (Long, String) -> Unit,
    onRenderSavedPdfs: (Long) -> Unit,
    onCvSectionOrderChange: (Long, List<String>) -> Unit,
    onOpenPdf: (String) -> Unit,
    onStatusChange: (JobRecord, JobStatus) -> Unit,
    onStopTailor: (Long) -> Unit,
    onResetTailored: (Long) -> Unit,
    activityStrip: @Composable () -> Unit = {},
    draftChat: DraftChatUi = DraftChatUi(),
    initialTabIndex: Int = 0
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var extraAngle by rememberSaveable(job.id) { mutableStateOf("") }
    var tab by rememberSaveable(job.id) { mutableStateOf(DetailTab.entries[initialTabIndex]) }
    var showMenu by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    val isGenerating = tailorProgress != null
    val isQueued = queuePosition > 0

    fun openPosting() {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(job.url)))
        }.onFailure {
            scope.launch { snackbarHostState.showSnackbar("Could not open ${job.url}") }
        }
    }

    fun startTailor() {
        tab = DetailTab.APPLICATION
        onTailorAndPdf(job.id, extraAngle)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    title = {},
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        if (job.url.isNotBlank()) {
                            IconButton(onClick = { openPosting() }) {
                                Icon(
                                    Icons.Default.OpenInBrowser,
                                    contentDescription = if (job.source == "manual") "Open posting" else "Open on SEEK"
                                )
                            }
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (job.llmFit == null) "Check AI fit" else "Check AI fit again") },
                                    onClick = {
                                        showMenu = false
                                        onAnalyzeFit(job.id)
                                    }
                                )
                                if (job.source != "manual") {
                                    DropdownMenuItem(
                                        text = { Text("Estimate hidden salary") },
                                        onClick = {
                                            showMenu = false
                                            onProbeSalary(job.id)
                                        }
                                    )
                                }
                                if (job.tailoredPackage != null || job.cvPdfPath != null) {
                                    DropdownMenuItem(
                                        text = { Text("Delete tailored CV and cover letter") },
                                        enabled = !isGenerating && !isQueued,
                                        onClick = {
                                            showMenu = false
                                            confirmReset = true
                                        }
                                    )
                                }
                            }
                        }
                    }
                )
                activityStrip()
            }
        },
        bottomBar = {
            DetailActionBar(
                job = job,
                isBusy = isGenerating || isQueued,
                onMoveTo = { onStatusChange(job, it) },
                onTailor = { startTailor() },
                onBuildPdfs = {
                    tab = DetailTab.APPLICATION
                    onRenderSavedPdfs(job.id)
                },
                onOpenPdf = onOpenPdf
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            DetailHeader(job)
            ScoreTiles(
                job = job,
                onAnalyzeFit = { onAnalyzeFit(job.id) },
                onProbeSalary = { onProbeSalary(job.id) },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)
            )
            StageTracker(
                status = job.status,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp)
            )
            Spacer(Modifier.height(12.dp))
            TabRow(selectedTabIndex = tab.ordinal) {
                DetailTab.entries.forEach { t ->
                    Tab(
                        selected = tab == t,
                        onClick = { tab = t },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(t.label)
                                // A dot on Application while its documents are being made.
                                if (t == DetailTab.APPLICATION && (isGenerating || isQueued) && tab != t) {
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        Modifier
                                            .size(6.dp)
                                            .background(MaterialTheme.colorScheme.primary, CircleShape)
                                    )
                                }
                            }
                        }
                    )
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (tab) {
                    DetailTab.OVERVIEW -> OverviewTab(job, onAnalyzeFit = { onAnalyzeFit(job.id) })
                    DetailTab.APPLICATION -> ApplicationTab(
                        job = job,
                        extraAngle = extraAngle,
                        onAngleChange = { extraAngle = it },
                        tailorProgress = tailorProgress,
                        queuePosition = queuePosition,
                        onTailor = { startTailor() },
                        onRenderSavedPdfs = { onRenderSavedPdfs(job.id) },
                        onCvSectionOrderChange = { onCvSectionOrderChange(job.id, it) },
                        onOpenPdf = onOpenPdf,
                        onStop = { onStopTailor(job.id) },
                        draftChat = draftChat
                    )
                    DetailTab.JOB_AD -> JobAdTab(job, onOpenPosting = { openPosting() })
                }
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Delete tailored documents?") },
            text = {
                Text("This deletes the tailored text and both PDFs for \"${job.title}\" and moves it back to Shortlisted. Making them again uses another AI call.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmReset = false
                        onResetTailored(job.id)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun DetailHeader(job: JobRecord) {
    val meta = listOfNotNull(
        job.location.takeIf { it.isNotBlank() },
        job.workArrangement.takeIf { it.isNotBlank() },
        job.workType.takeIf { it.isNotBlank() },
        postedAgo(job.postedAt)
    ).joinToString(" · ")
    Column(
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (job.company.isNotBlank()) {
            Text(
                job.company,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            job.title.ifBlank { "Untitled role" },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        if (meta.isNotBlank()) {
            Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ScoreTiles(
    job: JobRecord,
    onAnalyzeFit: () -> Unit,
    onProbeSalary: () -> Unit,
    modifier: Modifier = Modifier
) {
    val salary = compactSalary(job)
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ScoreTile(
            label = "Rule match",
            value = "${job.score}",
            valueColor = scoreColor(job.score),
            modifier = Modifier.weight(1f)
        )
        val fit = job.llmFit
        if (fit != null) {
            ScoreTile(
                label = "AI fit",
                value = "${fit.fitScore}",
                valueColor = scoreColor(fit.fitScore),
                suffix = fit.verdict.lowercase().take(14),
                modifier = Modifier.weight(1f)
            )
        } else {
            ScoreTile(
                label = "AI fit",
                value = "Check",
                valueColor = MaterialTheme.colorScheme.primary,
                onClick = onAnalyzeFit,
                onClickLabel = "Check AI fit",
                small = true,
                modifier = Modifier.weight(1f)
            )
        }
        if (salary == null && job.source != "manual") {
            ScoreTile(
                label = "Salary",
                value = "Estimate",
                valueColor = MaterialTheme.colorScheme.primary,
                onClick = onProbeSalary,
                onClickLabel = "Estimate hidden salary",
                small = true,
                modifier = Modifier.weight(1f)
            )
        } else {
            ScoreTile(
                label = "Salary",
                value = salary ?: "Not listed",
                valueColor = MaterialTheme.colorScheme.onSurface,
                small = true,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ScoreTile(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
    suffix: String? = null,
    small: Boolean = false,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .heightIn(min = 72.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                value,
                style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                maxLines = if (small) 2 else 1,
                overflow = TextOverflow.Ellipsis
            )
            if (suffix != null) {
                Text(
                    " $suffix",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun StageTracker(status: JobStatus, modifier: Modifier = Modifier) {
    val reached = when (status) {
        JobStatus.SHORTLISTED -> 0
        JobStatus.TAILORED -> 1
        JobStatus.APPLIED, JobStatus.NO_REPLY, JobStatus.REJECTED -> 2
        JobStatus.INTERVIEW -> 3
        else -> -1
    }
    val closedNote = when (status) {
        JobStatus.DISCOVERED -> "New: not shortlisted yet"
        JobStatus.NO_REPLY -> "Closed: no reply"
        JobStatus.REJECTED -> "Closed: not selected"
        JobStatus.SKIPPED -> "Skipped"
        JobStatus.BLOCKED -> "Blocked by your filters"
        else -> null
    }
    val line = MaterialTheme.colorScheme.outlineVariant
    val description = buildString {
        append("Stage: ${status.displayLabel()}")
        if (reached >= 0) append(", step ${reached + 1} of ${TrackerStages.size}")
    }
    Column(
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackerStages.forEachIndexed { i, st ->
                val tint = stageTint(st)
                val done = i <= reached
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .then(
                            if (done) Modifier.background(tint.content, CircleShape)
                            else Modifier.border(2.dp, line, CircleShape)
                        )
                )
                if (i < TrackerStages.lastIndex) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(2.dp)
                            .background(if (i < reached) stageTint(TrackerStages[i + 1]).content else line)
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TrackerStages.forEachIndexed { i, st ->
                val current = i == reached
                Text(
                    st.displayLabel(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (current) stageTint(st).content else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (closedNote != null) {
            Text(closedNote, style = MaterialTheme.typography.labelMedium, color = stageTint(status).content)
        }
    }
}

@Composable
private fun OverviewTab(job: JobRecord, onAnalyzeFit: () -> Unit) {
    if (job.isExpired) {
        NoticeCard(
            title = "Listing expired",
            body = "This posting has closed on SEEK. It's kept because it's in your pipeline.",
            container = MaterialTheme.colorScheme.errorContainer,
            content = MaterialTheme.colorScheme.onErrorContainer
        )
    }
    if (!job.blockedReason.isNullOrBlank()) {
        val overridden = job.status.isProtectedPipeline
        NoticeCard(
            title = if (overridden) "Filter warning (you kept it anyway)" else "Hidden by your filters",
            body = job.blockedReason,
            container = if (overridden) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
            content = if (overridden) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer
        )
    }

    val bd = job.scoreBreakdown
    if (bd != null && (bd.matchedPositive.isNotEmpty() || bd.matchedNegative.isNotEmpty())) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Why it matched")
            val good = JobScoutTheme.colors.stageInterview
            val bad = Tintish(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                bd.matchedPositive.forEach { MatchChip("+ $it", good.container, good.content) }
                bd.matchedNegative.forEach { MatchChip("− $it", bad.container, bad.content) }
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val fit = job.llmFit
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = JobScoutTheme.colors.stageTailored.content,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (fit == null) "AI fit" else "AI fit: ${fit.roleAngle.ifBlank { fit.verdict }}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() }
                )
            }
            if (fit == null) {
                Text(
                    "Ask the AI how well your profile fits this job and which projects to lead with. Uses one AI call.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilledTonalButton(onClick = onAnalyzeFit) { Text("Check fit") }
            } else {
                Text("${fit.fitScore}/100 · ${fit.verdict}", style = MaterialTheme.typography.labelLarge)
                if (fit.rationale.isNotBlank()) {
                    Text(fit.rationale, style = MaterialTheme.typography.bodyMedium)
                }
                var expanded by rememberSaveable(job.id) { mutableStateOf(false) }
                if (fit.strengths.isNotEmpty() || fit.gapsAndRisks.isNotEmpty() || fit.recommendedProjects.isNotEmpty()) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text(if (expanded) "Hide strengths and gaps" else "See strengths and gaps")
                        Icon(
                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (expanded) {
                    BulletList("Strengths", fit.strengths)
                    BulletList("Gaps and risks", fit.gapsAndRisks)
                    BulletList("Projects to lead with", fit.recommendedProjects)
                }
            }
        }
    }

    val origin = remember(job.id, job.url, job.matchedQueries) {
        if (job.source == "manual") {
            val domain = ManualJobParser.extractUrlDomain(job.url)
                .ifBlank { job.matchedQueries.firstOrNull { it != "Manual JD" }.orEmpty() }
            if (domain.isNotBlank()) "Pasted from $domain" else "Pasted job ad"
        } else {
            job.matchedQueries.takeIf { it.isNotEmpty() }?.let { "Found by: ${it.joinToString(", ")}" }
        }
    }
    val extra = listOfNotNull(origin, if (job.syncedFromDesktop) "Synced from your PC" else null)
    if (extra.isNotEmpty()) {
        Text(
            extra.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ApplicationTab(
    job: JobRecord,
    extraAngle: String,
    onAngleChange: (String) -> Unit,
    tailorProgress: TailorProgress?,
    queuePosition: Int,
    onTailor: () -> Unit,
    onRenderSavedPdfs: () -> Unit,
    onCvSectionOrderChange: (List<String>) -> Unit,
    onOpenPdf: (String) -> Unit,
    onStop: () -> Unit,
    draftChat: DraftChatUi
) {
    val clipboard = LocalClipboardManager.current
    val busy = tailorProgress != null || queuePosition > 0

    if (tailorProgress != null) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (tailorProgress.usesAi) "Making your CV and cover letter" else "Rebuilding your PDFs",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                GenerationProgress(progress = tailorProgress)
                if (tailorProgress.usesAi && tailorProgress.step == TailorStep.WRITING) {
                    Text(
                        "The AI step usually takes under a minute. You can leave this page; progress stays at the top of the app.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                TextButton(onClick = onStop, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Stop") }
            }
        }
    } else if (queuePosition > 0) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Waiting in line (${ordinal(queuePosition)}). It starts when the job ahead finishes.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onStop) { Text("Remove") }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Tailored CV and cover letter")
        OutlinedTextField(
            value = extraAngle,
            onValueChange = onAngleChange,
            label = { Text("What to emphasise (optional)") },
            placeholder = { Text("e.g. PCB rework and calibration") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !busy
        )
        Button(onClick = onTailor, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (job.tailoredPackage == null) "Tailor CV & cover letter" else "Write again with AI")
        }
        Text(
            "Uses one AI call on your API key, then builds A4 PDFs on the phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (job.tailoredPackage != null || job.cvPdfPath != null || job.coverLetterPdfPath != null) {
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Documents")
            if (job.cvPdfPath != null || job.coverLetterPdfPath != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    job.cvPdfPath?.let { path ->
                        OutlinedButton(onClick = { onOpenPdf(path) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("CV")
                        }
                    }
                    job.coverLetterPdfPath?.let { path ->
                        OutlinedButton(onClick = { onOpenPdf(path) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cover letter")
                        }
                    }
                }
            }
            if (job.tailoredPackage != null) {
                val missingPdfs = job.cvPdfPath == null || job.coverLetterPdfPath == null
                if (missingPdfs) {
                    FilledTonalButton(onClick = onRenderSavedPdfs, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Build PDFs (no AI call)")
                    }
                } else {
                    TextButton(onClick = onRenderSavedPdfs, enabled = !busy, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text("Rebuild PDFs (no AI call)")
                    }
                }
                CvSectionOrderRow(order = job.tailoredPackage.sectionOrder, enabled = !busy, onChange = onCvSectionOrderChange)
            }
        }
    }

    HorizontalDivider()
    DraftChatSection(chat = draftChat, hasDraft = job.tailoredPackage != null, jobId = job.id)

    job.tailoredPackage?.let { pkg ->
        if (pkg.coverLetterBody.isNotBlank()) {
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Cover letter text", modifier = Modifier.weight(1f))
                TextButton(onClick = { clipboard.setText(AnnotatedString(pkg.coverLetterBody)) }) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy")
                }
            }
            Text(pkg.coverLetterBody, style = MaterialTheme.typography.bodyMedium)
        }
        if (pkg.suggestedScreeningAnswers.isNotEmpty()) {
            HorizontalDivider()
            SectionTitle("Drafted screening answers")
            pkg.suggestedScreeningAnswers.forEach { (q, a) ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(q, style = MaterialTheme.typography.labelLarge)
                    Text(a, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun JobAdTab(job: JobRecord, onOpenPosting: () -> Unit) {
    if (job.bulletPoints.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            job.bulletPoints.forEach { bp ->
                Text("• $bp", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
        }
        HorizontalDivider()
    }
    if (job.descriptionHtml.isNotBlank()) {
        val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
        val linkColor = MaterialTheme.colorScheme.primary.toArgb()
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                TextView(ctx).apply {
                    textSize = 14f
                    setLineSpacing(4f, 1.18f)
                    setTextIsSelectable(true)
                    movementMethod = LinkMovementMethod.getInstance()
                }
            },
            update = { tv ->
                tv.setTextColor(textColor)
                tv.setLinkTextColor(linkColor)
                tv.text = HtmlCompat.fromHtml(job.descriptionHtml, HtmlCompat.FROM_HTML_MODE_LEGACY).trimEnd()
            }
        )
    } else {
        Text(
            job.descriptionText.ifBlank { job.teaser.ifBlank { "No description saved for this job." } },
            style = MaterialTheme.typography.bodyMedium
        )
    }
    if (job.url.isNotBlank()) {
        OutlinedButton(onClick = onOpenPosting) {
            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (job.source == "manual") "Open original posting" else "Open on SEEK")
        }
    }
}

/** Move to menu plus one primary action for the job's current stage. */
@Composable
private fun DetailActionBar(
    job: JobRecord,
    isBusy: Boolean,
    onMoveTo: (JobStatus) -> Unit,
    onTailor: () -> Unit,
    onBuildPdfs: () -> Unit,
    onOpenPdf: (String) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                OutlinedButton(onClick = { menuOpen = true }, modifier = Modifier.height(48.dp)) {
                    Text("Move to")
                    Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    MoveToStages.forEach { st ->
                        val current = st == job.status
                        DropdownMenuItem(
                            text = { Text(st.displayLabel()) },
                            leadingIcon = {
                                if (current) Icon(Icons.Default.Check, contentDescription = "Current stage")
                                else Box(Modifier.size(12.dp).background(stageTint(st).content, CircleShape))
                            },
                            enabled = !current,
                            onClick = {
                                menuOpen = false
                                onMoveTo(st)
                            }
                        )
                    }
                }
            }
            val primary: Pair<String, () -> Unit>? = when (job.status) {
                JobStatus.DISCOVERED -> "Shortlist" to { onMoveTo(JobStatus.SHORTLISTED) }
                JobStatus.SHORTLISTED ->
                    (if (isBusy) "Tailoring…" else "Tailor CV & cover letter") to onTailor
                JobStatus.TAILORED ->
                    if (job.tailoredPackage != null && (job.cvPdfPath == null || job.coverLetterPdfPath == null)) {
                        (if (isBusy) "Building PDFs…" else "Build PDFs") to onBuildPdfs
                    } else {
                        "Mark applied" to { onMoveTo(JobStatus.APPLIED) }
                    }
                JobStatus.APPLIED -> "Got an interview" to { onMoveTo(JobStatus.INTERVIEW) }
                JobStatus.INTERVIEW -> job.cvPdfPath?.let { path -> "Open CV" to { onOpenPdf(path) } }
                JobStatus.NO_REPLY, JobStatus.REJECTED, JobStatus.SKIPPED, JobStatus.BLOCKED ->
                    "Shortlist again" to { onMoveTo(JobStatus.SHORTLISTED) }
            }
            if (primary != null) {
                val usesQueue = job.status == JobStatus.SHORTLISTED ||
                    (job.status == JobStatus.TAILORED && primary.first.startsWith("Build"))
                Button(
                    onClick = primary.second,
                    enabled = !(usesQueue && isBusy),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    if (job.status == JobStatus.SHORTLISTED) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(primary.first, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.semantics { heading() }
    )
}

@Composable
private fun NoticeCard(title: String, body: String, container: Color, content: Color) {
    Surface(shape = RoundedCornerShape(14.dp), color = container, contentColor = content, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private data class Tintish(val container: Color, val content: Color)

@Composable
private fun MatchChip(text: String, container: Color, content: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = content,
        modifier = Modifier
            .background(container, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 5.dp)
    )
}

@Composable
private fun BulletList(title: String, items: List<String>) {
    if (items.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        items.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
    }
}

/** Short salary for the tile: "$105–120k", "$95k+", or the ad's own label. */
private fun compactSalary(job: JobRecord): String? {
    val min = job.salaryEstMin
    val max = job.salaryEstMax
    if (job.salaryLabel.isBlank() && min != null) {
        return if (max != null && max != min) "$${min / 1000}–${max / 1000}k" else "$${min / 1000}k"
    }
    return job.salaryLabel.ifBlank { null }
}

private fun postedAgo(iso: String?): String? {
    if (iso.isNullOrBlank()) return null
    val posted = runCatching { Instant.parse(iso) }.getOrNull() ?: return null
    val days = Duration.between(posted, Instant.now()).toDays()
    return when {
        days < 0 -> null
        days == 0L -> "posted today"
        days == 1L -> "posted yesterday"
        days < 60 -> "posted $days days ago"
        else -> "posted ${days / 30} months ago"
    }
}

internal fun ordinal(n: Int): String {
    val suffix = if (n % 100 in 11..13) "th" else when (n % 10) {
        1 -> "st"
        2 -> "nd"
        3 -> "rd"
        else -> "th"
    }
    return "$n$suffix"
}
