package com.jobscout.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Works out whether text typed or shared into the app is a SEEK link or a pasted job ad. */
internal object JobInput {
    private val seekJobUrl =
        Regex("https?://\\S*seek\\.\\S*?/job/\\d{6,12}\\S*", RegexOption.IGNORE_CASE)
    private val bareId = Regex("^\\d{6,12}$")
    private val anyUrl = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    /** The SEEK link or job ID to fetch, or null when the text should be treated as a pasted ad. */
    fun seekReference(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (bareId.matches(t)) return t
        if (t.none { it.isWhitespace() } && "seek." in t.lowercase()) return t
        // The SEEK app shares "<title> <link>", so a short text with a SEEK job link is a link too.
        if (t.length <= 400) seekJobUrl.find(t)?.let { return cleanUrl(it.value) }
        return null
    }

    fun firstUrl(text: String): String? = anyUrl.find(text)?.value?.let(::cleanUrl)

    private fun cleanUrl(url: String) = url.trimEnd('.', ',', ')', ']')
}

/** What the person typed into the add-job sheet, ready to import. */
sealed interface AddJobRequest {
    val andTailor: Boolean
    val tailoringHint: String

    data class SeekLink(
        val reference: String,
        val estimateSalary: Boolean,
        override val andTailor: Boolean,
        override val tailoringHint: String
    ) : AddJobRequest

    data class PastedAd(
        val text: String,
        val title: String,
        val company: String,
        val location: String,
        val workType: String,
        val salary: String,
        val url: String,
        val screeningQuestions: String,
        val useAi: Boolean,
        override val andTailor: Boolean,
        override val tailoringHint: String
    ) : AddJobRequest
}

private const val MIN_AD_LENGTH = 20

/**
 * Bottom sheet for adding a job: one field takes either a SEEK link/ID or a pasted job ad,
 * and the sheet says which it found. Opened from the Jobs screen and by Share.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddJobSheet(
    initialText: String,
    initialUrl: String,
    onDismiss: () -> Unit,
    onSubmit: (AddJobRequest) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var text by rememberSaveable { mutableStateOf(initialText) }
    var estimateSalary by rememberSaveable { mutableStateOf(true) }
    var showDetails by rememberSaveable { mutableStateOf(initialUrl.isNotBlank()) }
    var title by rememberSaveable { mutableStateOf("") }
    var company by rememberSaveable { mutableStateOf("") }
    var location by rememberSaveable { mutableStateOf("") }
    var salary by rememberSaveable { mutableStateOf("") }
    var workType by rememberSaveable { mutableStateOf("") }
    var postingUrl by rememberSaveable { mutableStateOf(initialUrl) }
    var questions by rememberSaveable { mutableStateOf("") }
    var useAi by rememberSaveable { mutableStateOf(true) }
    var tailoringHint by rememberSaveable { mutableStateOf("") }

    val seekReference = JobInput.seekReference(text)
    val trimmed = text.trim()
    val foundUrl = JobInput.firstUrl(trimmed)
    val isOnlyAUrl = foundUrl != null && trimmed.equals(foundUrl, ignoreCase = true)
    val isPastedAd = seekReference == null && trimmed.length >= MIN_AD_LENGTH && !isOnlyAUrl
    val canSubmit = seekReference != null || isPastedAd

    fun submit(andTailor: Boolean) {
        val request = when {
            seekReference != null -> AddJobRequest.SeekLink(
                reference = seekReference,
                estimateSalary = estimateSalary,
                andTailor = andTailor,
                tailoringHint = tailoringHint.trim()
            )
            isPastedAd -> AddJobRequest.PastedAd(
                text = trimmed,
                title = title,
                company = company,
                location = location,
                workType = workType,
                salary = salary,
                url = postingUrl.trim().ifBlank { foundUrl.orEmpty() },
                screeningQuestions = questions,
                useAi = useAi,
                andTailor = andTailor,
                tailoringHint = tailoringHint.trim()
            )
            else -> return
        }
        onSubmit(request)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Add a job", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("SEEK link or job ad") },
                placeholder = { Text("Paste a SEEK link, a SEEK job number, or the full text of any job ad") },
                minLines = 5,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth()
            )

            when {
                seekReference != null -> DetectionNote(
                    icon = Icons.Default.CheckCircle,
                    title = "SEEK job",
                    body = "The ad, company details and listed salary will be fetched from SEEK."
                )
                isPastedAd -> DetectionNote(
                    icon = Icons.Default.CheckCircle,
                    title = "Pasted job ad",
                    body = "Any title, company, location or salary you leave blank is filled in from the text."
                )
                isOnlyAUrl -> DetectionNote(
                    icon = Icons.Default.Info,
                    title = "Only SEEK links can be fetched",
                    body = "For other sites, paste the ad's text as well. The link is kept with the job."
                )
            }

            if (seekReference != null) {
                CheckRow(
                    checked = estimateSalary,
                    onCheckedChange = { estimateSalary = it },
                    label = "Estimate the salary if SEEK hides it"
                )
            }

            if (seekReference == null) {
                TextButton(
                    onClick = { showDetails = !showDetails },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Details (optional)", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Title, company, location, salary, link, screening questions",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        if (showDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null
                    )
                }
                if (showDetails) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("Title") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = company,
                            onValueChange = { company = it },
                            label = { Text("Company") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = location,
                            onValueChange = { location = it },
                            label = { Text("Location") },
                            placeholder = { Text("Auckland") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = salary,
                            onValueChange = { salary = it },
                            label = { Text("Salary") },
                            placeholder = { Text("$90k–$110k") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = workType,
                        onValueChange = { workType = it },
                        label = { Text("Work type") },
                        placeholder = { Text("Full time") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = postingUrl,
                        onValueChange = { postingUrl = it },
                        label = { Text("Link to the ad") },
                        placeholder = { Text("https://www.linkedin.com/jobs/…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = questions,
                        onValueChange = { questions = it },
                        label = { Text("Screening questions, one per line") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    CheckRow(
                        checked = useAi,
                        onCheckedChange = { useAi = it },
                        label = "Use AI to fill in missing details"
                    )
                }
            }

            OutlinedTextField(
                value = tailoringHint,
                onValueChange = { tailoringHint = it },
                label = { Text("Tailoring hint (optional)") },
                placeholder = { Text("e.g. lead with PCB bring-up and embedded C") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { submit(andTailor = false) },
                    enabled = canSubmit,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) { Text("Add") }
                Button(
                    onClick = { submit(andTailor = true) },
                    enabled = canSubmit,
                    modifier = Modifier
                        .weight(1.4f)
                        .heightIn(min = 48.dp)
                ) { Text("Add & tailor") }
            }
        }
    }
}

@Composable
private fun DetectionNote(icon: ImageVector, title: String, body: String) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp)
            )
            Column {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

@Composable
private fun CheckRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
