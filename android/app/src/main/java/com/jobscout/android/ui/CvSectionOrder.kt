package com.jobscout.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jobscout.android.domain.CvTemplate

/** Shows the order of the CV's sections for one job and lets the person change it. */
@Composable
internal fun CvSectionOrderRow(order: List<String>, enabled: Boolean, onChange: (List<String>) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val onPage = CvTemplate.orderForPage(order)

    Column {
        Text(
            "CV sections: " + onPage.joinToString(", ") { CvTemplate.title(it) },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = { editing = true }, enabled = enabled, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text("Change CV sections")
        }
    }

    if (editing) {
        CvSectionOrderDialog(
            current = onPage,
            onSave = {
                editing = false
                onChange(it)
            },
            onDismiss = { editing = false }
        )
    }
}

@Composable
private fun CvSectionOrderDialog(current: List<String>, onSave: (List<String>) -> Unit, onDismiss: () -> Unit) {
    val movable = CvTemplate.movable.map { it.id }
    // The sections on the CV, top to bottom. The rest are listed below them, unticked.
    var shown by rememberSaveable { mutableStateOf(current.filter { it in movable }) }
    val hidden = movable.filterNot { it in shown }
    val pinned = CvTemplate.sections.filter { it.pinned }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("CV sections for this job") },
        text = {
            Column {
                Text(
                    pinned.joinToString(", ") { it.title } + " always comes first. Untick a section to leave it off this CV.",
                    style = MaterialTheme.typography.bodySmall
                )
                (shown + hidden).forEach { id ->
                    val title = CvTemplate.title(id)
                    val on = id in shown
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(checked = on, onCheckedChange = { shown = if (it) shown + id else shown - id })
                        Text(title, modifier = Modifier.weight(1f))
                        IconButton(onClick = { shown = CvTemplate.moved(shown, id, up = true) }, enabled = on && shown.first() != id) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move $title up")
                        }
                        IconButton(onClick = { shown = CvTemplate.moved(shown, id, up = false) }, enabled = on && shown.last() != id) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move $title down")
                        }
                    }
                }
                TextButton(onClick = { shown = movable }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("Use the standard order")
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(pinned.map { it.id } + shown) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
