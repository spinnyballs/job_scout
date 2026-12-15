package com.jobscout.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.exp

/** The stages of making a tailored CV and cover letter. */
enum class TailorStep { WRITING, BUILDING_CV, BUILDING_COVER_LETTER, SAVING }

/**
 * Progress of the CV / cover letter job that is running now.
 *
 * @param usesAi false when only rebuilding PDFs from saved text, which skips the AI step.
 */
data class TailorProgress(
    val jobId: Long,
    val jobTitle: String,
    val company: String,
    val step: TailorStep,
    val usesAi: Boolean,
    val startedAtMs: Long,
    val stepStartedAtMs: Long
) {
    val stepCount: Int get() = if (usesAi) 3 else 2

    val stepNumber: Int
        get() = when (step) {
            TailorStep.WRITING -> 1
            TailorStep.BUILDING_CV -> if (usesAi) 2 else 1
            TailorStep.BUILDING_COVER_LETTER, TailorStep.SAVING -> if (usesAi) 3 else 2
        }

    val stepLabel: String
        get() = when (step) {
            TailorStep.WRITING -> "Writing CV and cover letter with AI"
            TailorStep.BUILDING_CV -> "Building the CV PDF"
            TailorStep.BUILDING_COVER_LETTER -> "Building the cover letter PDF"
            TailorStep.SAVING -> "Saving PDFs to Downloads"
        }

    /**
     * Overall progress from 0 to 1. The AI call has no progress of its own, so its share of
     * the bar fills slowly over time and never completes until the answer arrives.
     */
    fun fraction(nowMs: Long): Float {
        val t = (nowMs - stepStartedAtMs).coerceAtLeast(0L).toDouble()
        fun creep(from: Float, to: Float, tauMs: Double) = from + (to - from) * (1 - exp(-t / tauMs)).toFloat()
        return if (usesAi) {
            when (step) {
                TailorStep.WRITING -> creep(0.03f, 0.68f, 30_000.0)
                TailorStep.BUILDING_CV -> creep(0.70f, 0.82f, 4_000.0)
                TailorStep.BUILDING_COVER_LETTER -> creep(0.83f, 0.94f, 4_000.0)
                TailorStep.SAVING -> creep(0.95f, 0.99f, 1_500.0)
            }
        } else {
            when (step) {
                TailorStep.WRITING, TailorStep.BUILDING_CV -> creep(0.05f, 0.45f, 4_000.0)
                TailorStep.BUILDING_COVER_LETTER -> creep(0.50f, 0.90f, 4_000.0)
                TailorStep.SAVING -> creep(0.92f, 0.99f, 1_500.0)
            }
        }
    }
}

/** An undoable change. Compared by identity so the same words twice still show twice. */
class UndoOffer(val label: String)

/** The current time, ticking twice a second while [running]. */
@Composable
fun rememberTickingNow(running: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) {
        while (running) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    return now
}

fun formatElapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/**
 * "Step 1 of 3 · Writing CV and cover letter with AI · 0:14" over a progress bar.
 * Used on job cards, the job page and the activity strip.
 */
@Composable
fun GenerationProgress(
    progress: TailorProgress,
    modifier: Modifier = Modifier,
    showTitle: Boolean = false
) {
    val now = rememberTickingNow(running = true)
    val target = progress.fraction(now)
    val animated by animateFloatAsState(target, animationSpec = tween(450), label = "tailorProgress")
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showTitle) {
            Text(
                text = "Tailoring: ${progress.jobTitle}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Only the step is announced; the ticking timer would flood TalkBack.
            Text(
                text = "Step ${progress.stepNumber} of ${progress.stepCount} · ${progress.stepLabel}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            Text(
                text = formatElapsed(now - progress.startedAtMs),
                style = MaterialTheme.typography.bodySmall,
                color = LocalContentColor.current.copy(alpha = 0.75f),
                modifier = Modifier
                    .padding(start = 8.dp)
                    .clearAndSetSemantics { }
            )
        }
        LinearProgressIndicator(
            progress = { animated },
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics {
                    contentDescription = "${(animated * 100).toInt()} percent"
                }
        )
    }
}

/**
 * A strip under the top bar for long tasks, so they stay visible without covering anything:
 * CV / cover letter generation (with steps, a progress bar and Stop) and other one-off tasks
 * such as importing a job or syncing (with Cancel).
 */
@Composable
fun ActivityStrip(
    busyMessage: String?,
    onCancelBusy: () -> Unit,
    tailorProgress: TailorProgress?,
    queuedCount: Int,
    onStopTailor: (Long) -> Unit,
    onOpenJob: ((Long) -> Unit)?,
    modifier: Modifier = Modifier
) {
    if (busyMessage == null && tailorProgress == null) return
    Column(modifier = modifier.fillMaxWidth()) {
        tailorProgress?.let { p ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onOpenJob != null) Modifier.clickable(onClickLabel = "Open job") { onOpenJob(p.jobId) }
                        else Modifier
                    )
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        GenerationProgress(progress = p, showTitle = true)
                        if (queuedCount > 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "$queuedCount more waiting",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                    TextButton(onClick = { onStopTailor(p.jobId) }) { Text("Stop") }
                }
            }
        }
        busyMessage?.let { message ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onCancelBusy) { Text("Cancel") }
                    }
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}
