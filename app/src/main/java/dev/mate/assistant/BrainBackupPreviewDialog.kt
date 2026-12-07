package dev.mate.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mate.memory.BrainBackupGroup
import java.text.DateFormat
import java.util.Date

@Composable
internal fun BrainBackupPreviewDialog(preview: BrainBackupPreview, onCancel: () -> Unit,
    onApply: (Set<BrainBackupGroup>, Set<BrainBackupGroup>) -> Unit) {
    var selected by remember(preview) { mutableStateOf(BrainBackupGroup.entries.filterTo(mutableSetOf()) { group ->
        !group.sensitive && group.sections.any { preview.incoming(it) > 0 }
    }.toSet()) }
    var confirmed by remember(preview) { mutableStateOf(false) }
    val restricted = selected.filterTo(mutableSetOf()) { it.sensitive }
    val exported = remember(preview) { DateFormat.getDateTimeInstance().format(Date(preview.snapshot.exportedAtMs)) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Preview backup restore") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Backup v${preview.snapshot.version} · $exported", style = MaterialTheme.typography.labelMedium)
                Text("Choose the groups you want to replace. The table shows removals and additions before you apply them.", style = MaterialTheme.typography.bodySmall)
                BrainBackupGroup.entries.forEach { group ->
                    val hasData = group.sections.any { preview.incoming(it) > 0 || preview.existing(it) > 0 }
                    if (hasData) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = group in selected, onCheckedChange = { checked ->
                            selected = if (checked) selected + group else selected - group
                            confirmed = false
                        })
                        Column(Modifier.weight(1f)) {
                            Text(group.label, style = MaterialTheme.typography.bodyMedium)
                            group.sections.forEach { section ->
                                val before = preview.existing(section)
                                val incoming = preview.incoming(section)
                                if (before != 0 || incoming != 0) {
                                    val scope = if (group.sections.size > 1) "${label(section)} · " else ""
                                    Text("${scope}remove $before · add $incoming", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                if (restricted.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Restored trust rules and Quiet Guard entries are disabled. Standing missions are paused.", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = confirmed, onCheckedChange = { confirmed = it })
                        Text("I confirm replacement of the selected restricted groups.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Manage device permissions, scheduled commands and API keys separately in Mate.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { Button(enabled = selected.isNotEmpty() && (restricted.isEmpty() || confirmed),
            onClick = { onApply(selected, restricted) }) { Text("Restore selected") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}

private fun label(section: String) = when (section) {
    "memories" -> "Indexed memories"
    "entities" -> "Entities"
    "commitments" -> "Commitments"
    else -> section
}
