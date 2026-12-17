package com.jobscout.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jobscout.android.domain.AboutMe
import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.QABankEntry
import com.jobscout.android.model.ScannerConfig

/** The pages reachable from the You tab. */
enum class YouPage { PROFILE, ABOUT_ME, ANSWERS, AI, SEARCHES, BLOCKED, SYNC }

/**
 * You tab: one place for everything about the person and how the app works, as rows that
 * open their own page. Each row says what is set now, so most visits need no tap.
 */
@Composable
fun YouScreen(
    profile: CandidateProfile,
    config: ScannerConfig,
    answerCount: Int,
    aboutMe: String,
    desktopPaired: Boolean,
    lastSyncSummary: String?,
    onOpen: (YouPage) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(
                profile.fullName.ifBlank { "Your profile" },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
            if (profile.headline.isNotBlank()) {
                Text(
                    profile.headline,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        RowGroup("For applications") {
            YouRow(
                icon = Icons.Default.Description,
                title = "CV profile",
                summary = profileSummary(profile),
                onClick = { onOpen(YouPage.PROFILE) }
            )
            HorizontalDivider(modifier = Modifier.padding(start = 56.dp))
            YouRow(
                icon = Icons.Default.Person,
                title = "About me",
                summary = when (val notes = AboutMe.noteCount(aboutMe)) {
                    0 -> "Tell the AI what you want in a job"
                    else -> plural(notes, "note the AI reads", "notes the AI reads")
                },
                onClick = { onOpen(YouPage.ABOUT_ME) }
            )
            HorizontalDivider(modifier = Modifier.padding(start = 56.dp))
            YouRow(
                icon = Icons.Default.Forum,
                title = "Answer bank",
                summary = when (answerCount) {
                    0 -> "Saved answers to common screening questions"
                    1 -> "1 saved answer"
                    else -> "$answerCount saved answers"
                },
                onClick = { onOpen(YouPage.ANSWERS) }
            )
        }

        RowGroup("Finding jobs") {
            val enabled = config.queries.count { it.enabled }
            YouRow(
                icon = Icons.Default.Search,
                title = "Job searches",
                summary = when {
                    config.queries.isEmpty() -> "No searches yet"
                    enabled == config.queries.size -> plural(config.queries.size, "search", "searches")
                    else -> "${plural(config.queries.size, "search", "searches")}, $enabled on"
                },
                onClick = { onOpen(YouPage.SEARCHES) }
            )
            HorizontalDivider(modifier = Modifier.padding(start = 56.dp))
            val blocked = config.blockedCompanies.size + config.blockedKeywordsInCompany.size
            YouRow(
                icon = Icons.Default.Block,
                title = "Blocked employers",
                summary = if (blocked == 0) "None blocked" else "$blocked blocked",
                onClick = { onOpen(YouPage.BLOCKED) }
            )
        }

        RowGroup("App") {
            YouRow(
                icon = Icons.Default.Psychology,
                title = "AI provider",
                summary = providerSummary(config),
                onClick = { onOpen(YouPage.AI) }
            )
            HorizontalDivider(modifier = Modifier.padding(start = 56.dp))
            YouRow(
                icon = Icons.Default.Sync,
                title = "Desktop sync",
                summary = when {
                    !desktopPaired -> "Not paired"
                    lastSyncSummary.isNullOrBlank() -> "Paired"
                    else -> "Paired · $lastSyncSummary"
                },
                onClick = { onOpen(YouPage.SYNC) }
            )
        }
    }
}

private fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

private fun profileSummary(profile: CandidateProfile): String {
    val parts = buildList {
        if (profile.experiences.isNotEmpty()) add(plural(profile.experiences.size, "role", "roles"))
        if (profile.projects.isNotEmpty()) add(plural(profile.projects.size, "project", "projects"))
        val skills = profile.skills.values.sumOf { it.size }
        if (skills > 0) add(plural(skills, "skill", "skills"))
    }
    return if (parts.isEmpty()) "Add your experience, projects and skills" else parts.joinToString(", ")
}

internal fun providerSummary(config: ScannerConfig): String {
    val llm = config.llm
    return when (llm.activeProvider) {
        "deepseek" -> "DeepSeek · ${llm.deepseekModel}"
        "gemini" -> "Gemini · ${llm.geminiModel}"
        "openai" -> "OpenAI-compatible · ${llm.openaiModel}"
        "anthropic" -> "Claude · ${llm.anthropicModel}"
        else -> llm.customPresets.firstOrNull { it.id == llm.activeProvider }?.label ?: llm.activeProvider
    }
}

@Composable
private fun RowGroup(title: String, content: @Composable () -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp)
            .semantics { heading() }
    )
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        content()
    }
}

@Composable
private fun YouRow(icon: ImageVector, title: String, summary: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** About me: free-form notes on what the person wants, read by the AI in every job chat and draft. */
@Composable
fun AboutMeScreen(saved: String, onSave: (String) -> Unit) {
    var text by rememberSaveable(saved) { mutableStateOf(saved) }
    val dirty = text.trim() != saved.trim()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "The AI reads these notes in every job chat, when it checks your fit and when it writes your CV and cover letter. " +
                "Chats can suggest a note, but nothing is added unless you tap Save.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(AboutMe.MAX_CHARS) },
            label = { Text("Your notes, one per line") },
            placeholder = { Text("- I won't take night shifts\n- I prefer small teams\n- Keep my cover letters informal") },
            supportingText = { Text("${text.length} of ${AboutMe.MAX_CHARS} characters") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            minLines = 8,
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = { onSave(text) }, enabled = dirty, modifier = Modifier.fillMaxWidth()) {
            Text(if (dirty) "Save" else "Saved ✓")
        }
        Text(
            "Your notes are saved on this phone and aren't synced to the desktop app. They are sent to the AI provider you chose, like your CV profile.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Answer bank: saved answers to screening questions, grouped by category. Tailoring uses
 * them to draft answers, so they are worth keeping accurate.
 */
@Composable
fun AnswerBankScreen(
    entries: List<QABankEntry>,
    onSave: (QABankEntry) -> Unit,
    onDelete: (QABankEntry) -> Unit
) {
    var editing by remember { mutableStateOf<QABankEntry?>(null) }
    val groups = remember(entries) { entries.groupBy { it.category.ifBlank { "general" } }.toSortedMap() }

    Box(modifier = Modifier.fillMaxSize()) {
        if (entries.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("No saved answers yet", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Save answers to questions employers often ask, like notice period or visa status. " +
                        "Tailoring uses them to fill in screening questions.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                groups.forEach { (category, items) ->
                    item(key = "header_$category") {
                        Text(
                            categoryLabel(category),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(start = 8.dp, top = 12.dp, bottom = 2.dp)
                                .semantics { heading() }
                        )
                    }
                    items(items, key = { it.id ?: it.canonicalKey }) { entry ->
                        AnswerCard(entry, onClick = { editing = entry })
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { editing = QABankEntry(canonicalKey = "", questionPattern = "", answer = "") },
            icon = { Icon(Icons.Default.Add, contentDescription = null) },
            text = { Text("Add answer") },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        )
    }

    editing?.let { entry ->
        AnswerDialog(
            entry = entry,
            categories = groups.keys.toList(),
            takenKeys = entries.mapNotNull { e -> e.canonicalKey.takeIf { e.id != entry.id } }.toSet(),
            onSave = {
                onSave(it)
                editing = null
            },
            onDelete = if (entry.id != null) {
                {
                    onDelete(entry)
                    editing = null
                }
            } else null,
            onDismiss = { editing = null }
        )
    }
}

private fun categoryLabel(category: String): String =
    category.replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
private fun AnswerCard(entry: QABankEntry, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Edit answer", onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                entry.questionPattern.ifBlank { entry.canonicalKey },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                entry.answer.ifBlank { "No answer yet" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun AnswerDialog(
    entry: QABankEntry,
    categories: List<String>,
    takenKeys: Set<String>,
    onSave: (QABankEntry) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    var question by rememberSaveable { mutableStateOf(entry.questionPattern) }
    var answer by rememberSaveable { mutableStateOf(entry.answer) }
    var category by rememberSaveable { mutableStateOf(entry.category.ifBlank { "general" }) }
    var notes by rememberSaveable { mutableStateOf(entry.notes) }
    var confirmDelete by remember { mutableStateOf(false) }
    val canSave = question.isNotBlank() && answer.isNotBlank()
    val suggestions = (categories + listOf("general", "eligibility", "availability", "salary", "experience"))
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .distinct()

    if (confirmDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this answer?") },
            text = { Text("You can undo this for a few seconds afterwards.") },
            confirmButton = { TextButton(onClick = onDelete) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (entry.id == null) "New answer" else "Edit answer") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it },
                    label = { Text("Question") },
                    placeholder = { Text("e.g. What is your notice period?") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = answer,
                    onValueChange = { answer = it },
                    label = { Text("Your answer") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Category", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    suggestions.forEach { option ->
                        FilterChip(
                            selected = category.trim().lowercase() == option,
                            onClick = { category = option },
                            label = { Text(categoryLabel(option)) }
                        )
                    }
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes (optional, not sent to employers)") },
                    modifier = Modifier.fillMaxWidth()
                )
                if (onDelete != null) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Delete answer", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    val key = entry.canonicalKey.ifBlank { uniqueKey(question, takenKeys) }
                    onSave(
                        entry.copy(
                            canonicalKey = key,
                            questionPattern = question.trim(),
                            answer = answer.trim(),
                            category = category.trim().lowercase().ifBlank { "general" },
                            notes = notes.trim()
                        )
                    )
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** A stable key from the question text, e.g. "notice_period", made unique among [taken]. */
private fun uniqueKey(question: String, taken: Set<String>): String {
    val stop = setOf("what", "is", "your", "are", "you", "do", "have", "the", "a", "an", "of", "to", "in", "how", "many")
    val words = question.lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter { it.isNotBlank() && it !in stop }
        .take(4)
    val base = words.joinToString("_").ifBlank { "answer" }
    if (base !in taken) return base
    var n = 2
    while ("${base}_$n" in taken) n++
    return "${base}_$n"
}
