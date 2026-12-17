package com.jobscout.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.jobscout.android.domain.CostEstimator
import com.jobscout.android.domain.DraftChatMessage
import com.jobscout.android.domain.NoteChoice

/** Everything the job page needs to show the CV / cover letter chat. */
data class DraftChatUi(
    val messages: List<DraftChatMessage> = emptyList(),
    val sending: Boolean = false,
    val costHint: String? = null,
    val onSend: (String) -> Unit = {},
    val onUndo: (Long) -> Unit = {},
    val onClear: () -> Unit = {},
    /** Saves (true) or turns down (false) the About me note offered by a message. */
    val onAnswerNote: (Long, Boolean) -> Unit = { _, _ -> }
)

private val NoDraftSuggestions = listOf(
    "What should I emphasise for this job?",
    "What's my weakest point for this job?"
)

private val Suggestions = listOf(
    "Make the cover letter less formal",
    "Stress my hands-on hardware work",
    "Shorten the summary",
    "What's my weakest point for this job?"
)

/**
 * A small chat on the Application tab for steering the tailored CV and cover letter with the
 * person's own AI provider. Replies can rewrite parts of the draft; the latest change has Undo.
 */
@Composable
fun DraftChatSection(chat: DraftChatUi, hasDraft: Boolean, jobId: Long) {
    var input by rememberSaveable(jobId) { mutableStateOf("") }
    val latestChangeId = chat.messages.lastOrNull { it.changed.isNotEmpty() && !it.undone }?.id

    fun send(text: String) {
        if (text.isBlank() || chat.sending) return
        chat.onSend(text)
        input = ""
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "Talk it through with AI",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() }
            )
            if (chat.messages.isNotEmpty()) {
                TextButton(onClick = chat.onClear, enabled = !chat.sending) { Text("Clear") }
            }
        }
        Text(
            if (hasDraft) {
                "Ask for changes, like \"stress my Python work\" or \"make it less formal\". Changes go straight into the draft, and you can undo the latest one."
            } else {
                "No draft yet. Ask what to emphasise, then tailor the CV and cover letter. After that, the chat can edit them."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        chat.messages.forEach { m ->
            ChatBubble(
                message = m,
                canUndo = m.id == latestChangeId && m.previousDraft != null && !chat.sending,
                onUndo = { chat.onUndo(m.id) }
            )
            m.noteSuggestion?.let { note -> NoteOffer(note, m.noteChoice) { save -> chat.onAnswerNote(m.id, save) } }
        }

        if (chat.sending) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Thinking…", style = MaterialTheme.typography.bodySmall)
            }
        }

        if (chat.messages.isEmpty() && !chat.sending) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (if (hasDraft) Suggestions else NoDraftSuggestions).forEach { s ->
                    SuggestionChip(onClick = { input = s }, label = { Text(s) })
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("Message") },
                modifier = Modifier.weight(1f),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Send
                ),
                keyboardActions = KeyboardActions(onSend = { send(input) })
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = { send(input) },
                enabled = input.isNotBlank() && !chat.sending
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
            }
        }
        chat.costHint?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Asks whether to keep a preference from the chat in About me, so every job's chat knows it. */
@Composable
private fun NoteOffer(note: String, choice: NoteChoice, onAnswer: (Boolean) -> Unit) {
    when (choice) {
        NoteChoice.DECLINED -> return
        NoteChoice.SAVED -> Text(
            "Saved to About me: \"$note\"",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        NoteChoice.PENDING -> Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp))
                .padding(12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val color = MaterialTheme.colorScheme.onSecondaryContainer
            Text("Remember this for every job?", style = MaterialTheme.typography.labelLarge, color = color)
            Text("\"$note\"", style = MaterialTheme.typography.bodyMedium, color = color)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { onAnswer(true) }) { Text("Save") }
                TextButton(onClick = { onAnswer(false) }) { Text("No thanks") }
            }
        }
    }
}

@Composable
private fun ChatBubble(message: DraftChatMessage, canUndo: Boolean, onUndo: () -> Unit) {
    val mine = message.fromUser
    val container = when {
        message.failed -> MaterialTheme.colorScheme.errorContainer
        mine -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val content = when {
        message.failed -> MaterialTheme.colorScheme.onErrorContainer
        mine -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .background(
                    container,
                    RoundedCornerShape(
                        topStart = 16.dp,
                        topEnd = 16.dp,
                        bottomStart = if (mine) 16.dp else 4.dp,
                        bottomEnd = if (mine) 4.dp else 16.dp
                    )
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(message.text, style = MaterialTheme.typography.bodyMedium, color = content)
            if (message.changed.isNotEmpty()) {
                Text(
                    (if (message.undone) "Undone: " else "Changed: ") + message.changed.joinToString(", "),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = content
                )
            }
            val cost = CostEstimator.format(message.estCostUsd)
            if (!mine && !message.failed && (cost != null || message.estTokens != null)) {
                Text(
                    cost?.let { "Cost: $it" } ?: "About ${message.estTokens} tokens",
                    style = MaterialTheme.typography.labelSmall,
                    color = content.copy(alpha = 0.7f)
                )
            }
            if (canUndo) {
                TextButton(onClick = onUndo, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp)) {
                    Text("Undo this change")
                }
            }
        }
    }
}
